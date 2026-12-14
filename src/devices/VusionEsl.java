package com.example.einktap.devices;

import android.nfc.Tag;
import android.nfc.tech.NfcA;

import com.example.einktap.image.EinkImage;
import com.example.einktap.image.Palette;
import com.example.einktap.transport.Link;
import com.example.einktap.transport.NfcLink;
import com.example.einktap.util.Util;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Vusion shelf label running the open CC2510 firmware: black/white/red
 * panel, NXP NT3H2111 NFC front end.
 *
 * <p>The protocol is the same for the whole family; each instance carries
 * the panel's native size (see the firmware's board.h). Images are sent over
 * the NTAG SRAM pass-through as 64-byte frames (BEGIN, DATA..., END). See the
 * firmware's PROTOCOL.md.
 */
public final class VusionEsl implements EinkDevice, OtaDevice, TextDevice {
    /** 4.2" GL340: 400x300 BWR, panel scanned as-is. */
    public static final VusionEsl VUSION_42_GL340 = new VusionEsl(
            new DeviceProfile("Vusion 4.2 BWR GL340", 400, 300, Palette.BWR));
    /** 2.6" GU440: 152x296 BWR native panel (mounted at 90 degrees in the case). */
    public static final VusionEsl VUSION_26_GU440 = new VusionEsl(
            new DeviceProfile("Vusion 2.6 BWR GU440", 152, 296, Palette.BWR));

    private static final int FRAME_SIZE = 64;
    private static final int DATA_PER_FRAME = 60;

    /** CC2510 application area: pages 2..30, loaded at 0x0800. */
    public static final int MAX_FIRMWARE = 0x7400;

    private static final int FORMAT_IMAGE = 1;
    private static final int FORMAT_FIRMWARE = 3;

    private static final int FRAME_BEGIN = 0x01;
    private static final int FRAME_DATA = 0x02;
    private static final int FRAME_END = 0x03;

    private static final int XS_READY = 0x01;

    private static final int BLACK = 0xFF000000;
    private static final int RED = 0xFFFF0000;

    private final DeviceProfile profile;

    private VusionEsl(DeviceProfile profile) {
        this.profile = profile;
    }

    @Override
    public DeviceProfile profile() {
        return profile;
    }

    @Override
    public Link open(Tag tag) throws IOException {
        NfcA nfcA = NfcA.get(tag);
        return nfcA == null ? null : new NfcLink(nfcA);
    }

    /** Reads the NTAG session registers (NFC page 0xEC, 16 bytes). */
    public byte[] readSession(Link link) throws IOException {
        byte[] session = link.transceive(new byte[]{0x30, (byte) 0xEC});
        if (session.length < 7) {
            throw new IOException("Short session answer (" + session.length + " bytes)");
        }
        return session;
    }

    @Override
    public String tagInfo(Link link) throws IOException {
        byte[] session = readSession(link);
        return "NTAG session " + Util.hex(session) + "\n" + describeSession(session);
    }

    /** Short human-readable form of {@link #readSession}. */
    public static String describeSession(byte[] session) {
        if (session.length < 7) {
            return "unexpected session answer (" + session.length + " bytes)";
        }
        boolean passThrough = (session[0] & 0x40) != 0;
        boolean sramUnread = (session[6] & 0x10) != 0;
        return "pass-through=" + passThrough
                + " status=0x" + String.format("%02X", session[1])
                + " sram-unread=" + sramUnread;
    }

    /** Two 1-bit planes, black then red, width/8 bytes per row, MSB is the left pixel. */
    public byte[] encode(EinkImage image) {
        int width = profile.width();
        int height = profile.height();
        int rowBytes = width / 8;
        int plane = rowBytes * height;
        byte[] payload = new byte[plane * 2];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int index = y * rowBytes + (x >> 3);
                int bit = 0x80 >> (x & 7);
                int color = image.palette().colors[image.pixel(x, y)];
                if (color == BLACK) {
                    payload[index] |= bit;
                } else if (color == RED) {
                    payload[plane + index] |= bit;
                }
            }
        }
        return payload;
    }

    /**
     * PackBits: runs of 3 or more equal bytes become [257-run, byte], everything
     * else is a literal block [count-1, bytes...]. Runs and blocks are at most 128.
     */
    public static byte[] packBits(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int i = 0;
        while (i < data.length) {
            int run = 1;
            while (i + run < data.length && run < 128 && data[i + run] == data[i]) {
                run++;
            }
            if (run >= 3) {
                out.write(257 - run);
                out.write(data[i]);
                i += run;
                continue;
            }
            int j = i;
            while (j < data.length && j - i < 128) {
                if (j + 2 < data.length && data[j] == data[j + 1]
                        && data[j + 1] == data[j + 2]) {
                    break;
                }
                j++;
            }
            out.write(j - i - 1);
            out.write(data, i, j - i);
            i = j;
        }
        return out.toByteArray();
    }

    /** BEGIN, DATA frames for the PackBits stream and END - for an image payload. */
    public List<byte[]> frames(byte[] payload) {
        return frames(payload, profile.width(), profile.height(), FORMAT_IMAGE, 0);
    }

    /** Frames for a raw CC2510 application binary (loaded at 0x0800). */
    public List<byte[]> firmwareFrames(byte[] firmware) {
        return frames(firmware, 0, 0, FORMAT_FIRMWARE, crc16(firmware));
    }

    private static List<byte[]> frames(byte[] payload, int width, int height,
                                       int format, int crc) {
        byte[] stream = packBits(payload);
        List<byte[]> frames = new ArrayList<>();
        frames.add(begin(width, height, format, payload.length));
        for (int offset = 0, seq = 0; offset < stream.length; offset += DATA_PER_FRAME, seq++) {
            int length = Math.min(DATA_PER_FRAME, stream.length - offset);
            frames.add(data(seq, stream, offset, length));
        }
        frames.add(end(crc));
        return frames;
    }

    private static byte[] begin(int width, int height, int format, int length) {
        byte[] frame = new byte[FRAME_SIZE];
        frame[0] = FRAME_BEGIN;
        frame[1] = 0x01; // protocol version
        frame[2] = (byte) width;
        frame[3] = (byte) (width >> 8);
        frame[4] = (byte) height;
        frame[5] = (byte) (height >> 8);
        frame[6] = (byte) format;
        frame[7] = (byte) length;
        frame[8] = (byte) (length >> 8);
        frame[9] = (byte) (length >> 16);
        frame[10] = (byte) (length >> 24);
        return frame;
    }

    private static byte[] data(int seq, byte[] payload, int offset, int length) {
        byte[] frame = new byte[FRAME_SIZE];
        frame[0] = FRAME_DATA;
        frame[1] = (byte) seq;
        frame[2] = (byte) (seq >> 8);
        frame[3] = (byte) length;
        System.arraycopy(payload, offset, frame, 4, length);
        return frame;
    }

    private static byte[] end(int crc) {
        byte[] frame = new byte[FRAME_SIZE];
        frame[0] = FRAME_END;
        frame[1] = (byte) crc;
        frame[2] = (byte) (crc >> 8);
        return frame;
    }

    /** CC2510 hardware CRC-16 (poly 0x8005, init 0xFFFF, MSB-first), for OTA binaries. */
    public static int crc16(byte[] data) {
        int crc = 0xFFFF;
        for (byte value : data) {
            crc ^= (value & 0xFF) << 8;
            for (int bit = 0; bit < 8; bit++) {
                crc = (crc & 0x8000) != 0
                        ? ((crc << 1) ^ 0x8005) & 0xFFFF
                        : (crc << 1) & 0xFFFF;
            }
        }
        return crc;
    }

    @Override
    public void send(Link link, EinkImage image, TransferListener listener) throws IOException {
        transfer(link, frames(encode(image)), listener);
    }

    @Override
    public int maxFirmwareSize() {
        return MAX_FIRMWARE;
    }

    @Override
    public String markupHint() {
        return "# title, - list item, ! red line, ~ pixel font";
    }

    @Override
    public void sendFirmware(Link link, byte[] firmware, TransferListener listener)
            throws IOException {
        if (firmware.length == 0 || firmware.length > MAX_FIRMWARE) {
            throw new IOException("Firmware must be 1.." + MAX_FIRMWARE + " bytes");
        }
        transfer(link, firmwareFrames(firmware), listener);
    }

    private void transfer(Link link, List<byte[]> frames, TransferListener listener)
            throws IOException {
        waitReady(link);
        for (int i = 0; i < frames.size(); i++) {
            writeFrame(link, frames.get(i));
            waitConsumed(link);
            if (listener != null && (i % 10 == 0 || i == frames.size() - 1)) {
                listener.onProgress(100 * (i + 1) / frames.size(),
                        "Writing " + (i + 1) + "/" + frames.size());
            }
        }
        // The whole payload arrived; the label may power off or reboot now, so
        // there is nothing more to confirm - only a mailbox error still fails.
        confirm(link);
        if (listener != null) {
            listener.onProgress(100, "Sent");
        }
    }

    /**
     * Best-effort error check after the last frame: the label may power off or
     * reboot at any moment, so only a mailbox error still fails the transfer.
     */
    private void confirm(Link link) throws IOException {
        long deadline = System.currentTimeMillis() + 1000;
        while (System.currentTimeMillis() < deadline) {
            byte[] session;
            try {
                session = readSession(link);
            } catch (IOException e) {
                return; // rebooted or gone; the payload was already delivered
            }
            checkError(session);
            Util.sleep(100);
        }
    }

    /** FAST_WRITE into the 64-byte SRAM window (NTAG pages 0xF0..0xFF). */
    private static void writeFrame(Link link, byte[] frame) throws IOException {
        byte[] command = new byte[3 + FRAME_SIZE];
        command[0] = (byte) 0xA6;
        command[1] = (byte) 0xF0;
        command[2] = (byte) 0xFF;
        System.arraycopy(frame, 0, command, 3, FRAME_SIZE);
        link.transceive(command);
    }

    private void waitReady(Link link) throws IOException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            byte[] session = readSession(link);
            checkError(session);
            if ((session[0] & 0x40) != 0 && session[1] == XS_READY) {
                return;
            }
            Util.sleep(50);
        }
        throw new IOException("Label not ready");
    }

    private void waitConsumed(Link link) throws IOException {
        long deadline = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < deadline) {
            byte[] session = readSession(link);
            checkError(session);
            if ((session[6] & 0x10) == 0) {
                return;
            }
            Util.sleep(50);
        }
        throw new IOException("Label stopped responding");
    }

    private static void checkError(byte[] session) throws IOException {
        int status = session[1];
        if (status >= 0xE1 && status <= 0xE5) {
            throw new IOException("Label error 0x" + String.format("%02X", status));
        }
    }
}
