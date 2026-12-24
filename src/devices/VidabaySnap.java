package com.example.einktap.devices;

import android.nfc.Tag;
import android.nfc.tech.IsoDep;

import com.example.einktap.image.EinkImage;
import com.example.einktap.image.Palette;
import com.example.einktap.transport.IsoDepLink;
import com.example.einktap.transport.Link;
import com.example.einktap.util.Util;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * VidaBay Snap NFC e-paper magnet: 400x400, black/white/red/yellow, Fudan
 * ISO 14443-4 front end driven with vendor APDUs over ISO-DEP.
 *
 * <p>Every command is a payload wrapped in {@code 00 4A 00 00 Lc}. The first
 * two response bytes are dropped; after that byte 5 is the status (0 = ok) and
 * data starts at byte 6. Image data goes in 180-byte chunks with an 8-bit sum,
 * and the tag answers each chunk with the index it wants next. The panel is
 * powered by the NFC field, so the phone has to stay on the tag through the
 * ~20 s refresh.
 *
 * <p>Protocol reference: the vendor SDK ({@code com.enqi.album_screen_sdk})
 * as ported by the Magic ePaper app.
 */
public final class VidabaySnap implements EinkDevice {
    private static final DeviceProfile PROFILE =
            new DeviceProfile("VidaBay Snap", 400, 400, Palette.BWRY);

    private static final int WIDTH = 400;
    private static final int HEIGHT = 400;

    /** Image bytes per chunk; the chunk adds one checksum byte. */
    private static final int CHUNK_DATA = 180;

    /** Wire codes for our palette order: white, black, red, yellow. */
    private static final int[] CODES = {1, 0, 3, 2};

    private static final int COMMAND_TIMEOUT = 3000;
    /** The refresh takes ~20 s; the tag keeps the poll open until it is done. */
    private static final int REFRESH_TIMEOUT = 25000;
    private static final int POLL_INTERVAL = 100;
    /** Brief poll answers without a status before we decide the panel is not refreshing. */
    private static final int MAX_EMPTY_POLLS = 20;
    /** Firmware after this version expects an end marker for the last chunk. */
    private static final int END_MARKER_FIRMWARE = 500;
    /**
     * Device info byte that also asks for the end marker (SN3H-G models), per
     * MagPaper; the vendor iOS SDK reads the same byte as the protocol version.
     */
    private static final int MODEL_FLAG = 4;
    /** Where the session token starts in the device info answer (MagPaper: bytes 28..31). */
    private static final int TOKEN_OFFSET = 28;
    /** Device info byte with compression, flip and scan bits, per the vendor iOS SDK. */
    private static final int LAYOUT = 25;

    private volatile String lastLog = "";

    /** The tag log of the last send, kept after a success too: the tag may still not refresh. */
    public String lastLog() {
        return lastLog;
    }

    @Override
    public DeviceProfile profile() {
        return PROFILE;
    }

    @Override
    public Link open(Tag tag) throws IOException {
        IsoDep isoDep = IsoDep.get(tag);
        return isoDep == null ? null : new IsoDepLink(isoDep);
    }

    /** Reads the model, firmware and id with query commands only; nothing is written. */
    @Override
    public String tagInfo(Link link) throws IOException {
        link.setTimeout(COMMAND_TIMEOUT);
        byte[] probe = send(link, frame(new byte[]{0x00, 0x00, 0x00, 0x00, 0x01}));
        if (probe.length > 3 && probe[2] == 0x26 && probe[3] == 0x52) {
            return "Other VidaBay protocol variant (2652)";
        }
        byte[] info = send(link, frame(new byte[]{0x00, 0x4A, 0x01, 0x00}));
        if (info.length < TOKEN_OFFSET + 4) {
            return "Not a VidaBay tag: short device info (" + info.length + " bytes)";
        }
        byte[] token = Arrays.copyOfRange(info, TOKEN_OFFSET, TOKEN_OFFSET + 4);
        // The vendor app reads the id as answer[4] - 1 bytes from offset 6.
        byte[] hw = send(link, frame(new byte[]{0x00, 0x4A, 0x01, 0x09, 0x00}, token));
        int idLength = hw.length > 4 ? Math.min((hw[4] & 0xFF) - 1, hw.length - 6) : 0;
        String id = idLength > 0 ? Util.hex(Arrays.copyOfRange(hw, 6, 6 + idLength)) : "?";
        // Probe byte 5 is the tag's cipher, per the vendor app; it is not used for images.
        String cipher = probe.length > 5 ? (probe[5] == 0 ? "AES" : probe[5] == 1 ? "SM4"
                : String.format("cipher %02X", probe[5])) : "?";
        String summary = "VidaBay " + new String(info, 6, 14).trim()
                + "\nfirmware " + firmwareVersion(info) + ", " + u16(info, 21) + "x"
                + u16(info, 23) + ", protocol " + info[MODEL_FLAG] + ", " + cipher
                + "\nid " + id;
        // Last, so a confused tag cannot hide the VidaBay answers above. Le = 00
        // asks for the data: the bare 00 D1 00 00 got a plain 90 00 from a Snap.
        // The busy query (F0 DE) made a Snap drop the link, so it is not sent.
        return summary + "\nFudan config " + fudanQuery(link,
                new byte[]{0x00, (byte) 0xD1, 0x00, 0x00, 0x00});
    }

    /**
     * Sends a read command of Fudan's standard NFC e-paper set (as used by
     * TapMora and Good Display tags), raw rather than in the 00 4A wrapper,
     * to see whether the tag speaks it under the VidaBay layer.
     *
     * <p>An SN3H-G-31-V100 Snap does: it answers the config with the app id of
     * Good Display's four-color tags, set up for a 416x240 screen. The rest of
     * that layer is unusable there: the busy query (F0 DE) and a second image
     * packet (F0 D2) reset the tag, and the refresh (F0 D4) does nothing alone
     * and resets the tag after a VidaBay transfer.
     */
    private static String fudanQuery(Link link, byte[] apdu) {
        byte[] answer;
        try {
            answer = link.transceive(apdu);
        } catch (IOException e) {
            return e.getClass().getSimpleName();
        }
        if (answer.length < 2) {
            return "short answer " + Util.hex(answer);
        }
        int sw = (answer[answer.length - 2] & 0xFF) << 8 | (answer[answer.length - 1] & 0xFF);
        byte[] data = Arrays.copyOf(answer, answer.length - 2);
        return String.format("SW %04X (%s)", sw, statusWord(sw))
                + (data.length > 0 ? " + " + data.length + " bytes" + fudanConfig(data)
                        + "\nraw " + Util.hex(data) : "");
    }

    /**
     * Decodes the TLV answer to Fudan's config command (00 D1 00 00), with the
     * field meanings Pic2Ink uses for TapMora and Good Display tags.
     */
    private static String fudanConfig(byte[] tlv) {
        StringBuilder text = new StringBuilder();
        int i = 0;
        while (i + 2 <= tlv.length) {
            int tag = tlv[i] & 0xFF;
            int length = tlv[i + 1] & 0xFF;
            if (i + 2 + length > tlv.length) {
                text.append("\n  truncated at ").append(i);
                break;
            }
            byte[] v = Arrays.copyOfRange(tlv, i + 2, i + 2 + length);
            text.append(String.format("\n  %02X: ", tag));
            if (tag == 0xA0 && length == 7) {
                // Width and height as reported: a four-color panel doubles the
                // height for its 2-bit pixels (a 200x200 one says 200x400), and
                // its color code can still read as the black/white one.
                text.append(String.format("screen maker %02X, color code %02X, %dx%d reported",
                        v[0] & 0xFF, v[2] & 0xFF, u16(v, 5), u16(v, 3)));
            } else if (tag == 0xA1 && length >= 2) {
                text.append(v[0] == 1 ? "horizontal" : "vertical")
                        .append(String.format(" scan, color control %02X", v[1] & 0xFF));
            } else if (tag == 0xB1 && length >= 1) {
                text.append(v[0] & 0xFF).append(" images");
            } else if (tag == 0xB2 && length >= 1) {
                text.append(v[0] & 0xFF).append(" KB user data");
            } else if (tag == 0xB3 && length >= 1) {
                text.append(v[0] != 0 ? "battery" : "no battery");
            } else if (tag == 0xC0) {
                text.append("app id ").append(Util.hex(v));
            } else if (tag == 0xC1) {
                text.append("uid ").append(Util.hex(v));
            } else if (tag == 0xD1 && length >= 2) {
                text.append(v[0] != 0 ? "compression" : "no compression")
                        .append(String.format(", system version %02X", v[1] & 0xFF));
            } else {
                text.append(Util.hex(v));
            }
            i += 2 + length;
        }
        return text.toString();
    }

    /** Common ISO 7816 status words, to read the Fudan query answers at a glance. */
    private static String statusWord(int sw) {
        switch (sw) {
            case 0x9000: return "OK";
            case 0x6D00: return "command not supported";
            case 0x6E00: return "class not supported";
            case 0x6700: return "wrong length";
            case 0x6A86: return "wrong parameters";
            case 0x6982: return "security not satisfied";
            case 0x6985: return "conditions not satisfied";
            default: return "other";
        }
    }

    /** Sends the image; a failure carries the tag's raw answers so it can be diagnosed. */
    @Override
    public void send(Link link, EinkImage image, TransferListener listener) throws IOException {
        StringBuilder log = new StringBuilder();
        long start = System.currentTimeMillis();
        try {
            send(link, image, listener, log);
            log.append(String.format("\ndone after %.1f s",
                    (System.currentTimeMillis() - start) / 1000.0));
            lastLog = log.toString();
        } catch (IOException e) {
            log.append(String.format("\nfailed after %.1f s",
                    (System.currentTimeMillis() - start) / 1000.0));
            lastLog = log.toString();
            throw new IOException(e.getMessage() + "\n\n--- tag log ---" + log, e);
        }
    }

    private void send(Link link, EinkImage image, TransferListener listener, StringBuilder log)
            throws IOException {
        link.setTimeout(COMMAND_TIMEOUT);

        byte[] probe = send(link, frame(new byte[]{0x00, 0x00, 0x00, 0x00, 0x01}));
        log.append("\nprobe: ").append(Util.hex(probe));
        if (probe.length > 3 && probe[2] == 0x26 && probe[3] == 0x52) {
            throw new IOException("Other VidaBay protocol variant (2652)");
        }

        byte[] info = send(link, frame(new byte[]{0x00, 0x4A, 0x01, 0x00}));
        log.append("\ninfo: ").append(Util.hex(info));
        if (info.length >= 20) {
            log.append("\nmodel: ").append(new String(info, 6, 14).trim());
        }
        if (info.length < TOKEN_OFFSET + 4) {
            throw new IOException("Short device info (" + info.length + " bytes)");
        }
        log.append("\nprotocol ").append(info[MODEL_FLAG]);
        // Byte 25, decoded as the iOS SDK does: compression, flip mode, hi-def scan.
        int layout = info[LAYOUT] & 0xFF;
        log.append(String.format("\nlayout %02X: compress %d, flip %d, hi-def %d",
                layout, layout & 3, (layout >> 2) & 3, (layout >> 4) & 3));
        int width = u16(info, 21);
        int height = u16(info, 23);
        if (width != WIDTH || height != HEIGHT) {
            throw new IOException("Display is " + width + "x" + height
                    + ", expected " + WIDTH + "x" + HEIGHT);
        }
        // The token sits at a fixed offset: some phones also return the tag's
        // trailing 90 00 status word, so the last 4 bytes are not always it.
        byte[] token = Arrays.copyOfRange(info, TOKEN_OFFSET, TOKEN_OFFSET + 4);
        log.append("\ntoken: ").append(Util.hex(token));

        log.append("\nhw: ").append(Util.hex(
                send(link, frame(new byte[]{0x00, 0x4A, 0x01, 0x09, 0x00}, token))));
        log.append("\nsession: ").append(Util.hex(
                send(link, frame(new byte[]{0x00, 0x4A, 0x09, 0x00, 0x00, (byte) 0xFF}, token))));

        List<byte[]> chunks = chunks(encode(image));
        int count = chunks.size();
        byte[] started = send(link, frame(
                new byte[]{0x00, 0x4A, 0x09, 0x01, 0x02, (byte) (count >> 8), (byte) count},
                token));
        log.append("\nstart: ").append(Util.hex(started));
        int next = nextIndex(started);

        // The tag answers each chunk with the index it wants next, so a chunk
        // it did not take is simply sent again.
        int budget = count * 3;
        int sent = 0;
        byte[] answer = new byte[0];
        while (next <= count) {
            if (next < 1 || budget-- == 0) {
                throw new IOException("Display asked for chunk " + next + " of " + count);
            }
            answer = send(link, chunkPayload(next, chunks.get(next - 1)));
            sent++;
            next = nextIndex(answer);
            if (listener != null) {
                listener.onProgress(90 * Math.max(0, next - 1) / count,
                        "Writing " + Math.min(next - 1, count) + "/" + count);
            }
        }

        log.append("\nchunks: ").append(count).append(" in ").append(sent).append(" sends")
                .append("\nlast chunk answer: ").append(Util.hex(answer));

        boolean endMarker = needsEndMarker(info);
        String tagState = "firmware " + firmwareVersion(info) + ", flag " + info[MODEL_FLAG]
                + ", end marker " + (endMarker ? "sent" : "not sent");
        if (endMarker) {
            int end = count + 1;
            byte[] payload = new byte[6 + 182];
            System.arraycopy(
                    new byte[]{0x00, 0x4A, 0x09, 0x02, (byte) (end >> 8), (byte) end},
                    0, payload, 0, 6);
            log.append("\nend: ").append(Util.hex(send(link, payload)));
        }
        log.append('\n').append(tagState);

        if (listener != null) {
            listener.onProgress(95, "Hold the phone on the tag");
        }
        // The vendor app pauses briefly before polling; without it the tag
        // drops the link when it answers a long refresh.
        Util.sleep(100);
        waitRefresh(link, token, tagState, log);
        if (listener != null) {
            listener.onProgress(100, "Done");
        }
    }

    /**
     * Packs the image into the panel format: 2 bits per pixel, 4 pixels per
     * byte, and the image rotated a quarter turn - wire column c is upright row
     * c, scanned from the right edge to the left. Every column starts on a
     * fresh byte, first pixel in the high bits.
     */
    private static byte[] encode(EinkImage image) {
        int width = image.width();
        int height = image.height();
        int bytesPerColumn = (width + 3) / 4;
        byte[] data = new byte[height * bytesPerColumn];
        for (int row = 0; row < height; row++) {
            for (int i = 0; i < width; i++) {
                int code = CODES[image.pixel(width - 1 - i, row)];
                data[row * bytesPerColumn + (i >> 2)] |= code << (6 - 2 * (i & 3));
            }
        }
        return data;
    }

    /** Splits the data into chunks: 180 image bytes (last padded with 0xFF) and their sum. */
    private static List<byte[]> chunks(byte[] data) {
        int count = (data.length + CHUNK_DATA - 1) / CHUNK_DATA;
        List<byte[]> chunks = new ArrayList<>(count);
        for (int n = 0; n < count; n++) {
            byte[] chunk = new byte[CHUNK_DATA + 1];
            Arrays.fill(chunk, 0, CHUNK_DATA, (byte) 0xFF);
            int start = n * CHUNK_DATA;
            System.arraycopy(data, start, chunk, 0, Math.min(CHUNK_DATA, data.length - start));
            int sum = 0;
            for (int i = 0; i < CHUNK_DATA; i++) {
                sum += chunk[i] & 0xFF;
            }
            chunk[CHUNK_DATA] = (byte) sum;
            chunks.add(chunk);
        }
        return chunks;
    }

    /** Header, the chunk, and one trailing 0x00 the tag expects after it. */
    private static byte[] chunkPayload(int index, byte[] chunk) {
        byte[] payload = new byte[6 + chunk.length + 1];
        payload[0] = 0x00;
        payload[1] = 0x4A;
        payload[2] = 0x09;
        payload[3] = 0x02;
        payload[4] = (byte) (index >> 8);
        payload[5] = (byte) index;
        System.arraycopy(chunk, 0, payload, 6, chunk.length);
        return payload;
    }

    /**
     * Asks the tag for the refresh result. It keeps the exchange open until
     * the panel is done, so this is one long poll - and if the tag loses the
     * field the exchange fails at once instead of us pretending it is busy.
     */
    private static void waitRefresh(Link link, byte[] token, String tagState, StringBuilder log)
            throws IOException {
        link.setTimeout(REFRESH_TIMEOUT);
        byte[] poll = frame(new byte[]{0x00, 0x4A, 0x05, 0x00}, token);
        long refreshStart = System.currentTimeMillis();
        for (int empty = 0; empty <= MAX_EMPTY_POLLS; empty++) {
            long start = System.currentTimeMillis();
            byte[] answer;
            try {
                answer = send(link, poll);
            } catch (IOException e) {
                // How long the poll lasted, and Android's own reason, tell a
                // weak field from a phone that gives up on the long exchange.
                long now = System.currentTimeMillis();
                log.append(String.format("\npoll %d at %.1f s: %s", empty + 1,
                        (start - refreshStart) / 1000.0, e.getClass().getSimpleName()));
                String detail = String.format("\npoll %d after %.1f s (%.1f s refreshing): %s: %s"
                                + "\ntimeout %d ms (asked %d), %s",
                        empty + 1, (now - start) / 1000.0, (now - refreshStart) / 1000.0,
                        e.getClass().getSimpleName(), e.getMessage(),
                        link.getTimeout(), REFRESH_TIMEOUT, tagState);
                if (now - start >= REFRESH_TIMEOUT - 500) {
                    // The tag stayed powered for the whole poll but never
                    // reported a result: the panel did not refresh.
                    throw new IOException("Refresh not confirmed - the display may not have"
                            + " refreshed. Move the phone on the tag and try again" + detail);
                }
                throw new IOException("Lost the tag - the display may not have refreshed."
                        + " Hold the phone on it and try again" + detail);
            }
            // Every answer is logged: the iOS SDK treats the brief ones as meaningful.
            log.append(String.format("\npoll %d at %.1f s, answered in %.1f s: %s", empty + 1,
                    (start - refreshStart) / 1000.0, (System.currentTimeMillis() - start) / 1000.0,
                    Util.hex(Arrays.copyOf(answer, Math.min(answer.length, 8)))));
            if (answer.length > 5 && answer[2] == 0x09 && answer[3] == 0x03) {
                if (answer[5] == 0x00) {
                    return;
                }
                throw new IOException(String.format("Display reported a refresh error (status %02X)",
                        answer[5]));
            }
            // A brief answer without a status: the tag is there, ask again.
            Util.sleep(POLL_INTERVAL);
        }
        throw new IOException("Display is not refreshing - move the phone on the tag and try again");
    }

    /** Wraps a payload in the vendor APDU and returns the answer without its first two bytes. */
    private static byte[] send(Link link, byte[] payload) throws IOException {
        byte[] apdu = new byte[5 + payload.length];
        apdu[0] = 0x00;
        apdu[1] = 0x4A;
        apdu[4] = (byte) payload.length;
        System.arraycopy(payload, 0, apdu, 5, payload.length);
        byte[] answer = link.transceive(apdu);
        if (answer.length < 2) {
            throw new IOException("Short answer (" + answer.length + " bytes)");
        }
        return Arrays.copyOfRange(answer, 2, answer.length);
    }

    /** A 32-byte command: the header, zero padding, then the token at the end. */
    private static byte[] frame(byte[] head) {
        return frame(head, new byte[0]);
    }

    private static byte[] frame(byte[] head, byte[] token) {
        byte[] frame = new byte[32];
        System.arraycopy(head, 0, frame, 0, head.length);
        System.arraycopy(token, 0, frame, 32 - token.length, token.length);
        return frame;
    }

    private static int nextIndex(byte[] answer) throws IOException {
        if (answer.length < 8 || answer[5] != 0x00) {
            throw new IOException("Unexpected chunk answer");
        }
        return u16(answer, 6);
    }

    /**
     * The vendor app sends the end marker by version only; MagPaper also sends
     * it when the model flag is 1 or 2 (SN3H-G), so do both.
     */
    private static boolean needsEndMarker(byte[] info) {
        int flag = info[MODEL_FLAG];
        return flag == 1 || flag == 2 || firmwareVersion(info) > END_MARKER_FIRMWARE;
    }

    /** Number after the last '-' of the version string, e.g. "SN3G-31-V103" is 103. */
    private static int firmwareVersion(byte[] info) {
        String version = new String(info, 6, 14).replace("V", "").replace(" ", "");
        try {
            return Integer.parseInt(version.substring(version.lastIndexOf('-') + 1));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static int u16(byte[] data, int offset) {
        return (data[offset] & 0xFF) << 8 | (data[offset + 1] & 0xFF);
    }
}
