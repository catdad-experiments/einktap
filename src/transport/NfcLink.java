package com.example.einktap.transport;

import android.nfc.tech.NfcA;

import java.io.IOException;

/** A {@link Link} over a raw NFC-A tag. */
public final class NfcLink implements Link {
    private final NfcA tag;

    public NfcLink(NfcA tag) throws IOException {
        this.tag = tag;
        tag.connect();
    }

    @Override
    public byte[] transceive(byte[] data) throws IOException {
        return tag.transceive(data);
    }

    @Override
    public void setTimeout(int millis) throws IOException {
        tag.setTimeout(millis);
    }

    @Override
    public int getTimeout() {
        return tag.getTimeout();
    }

    @Override
    public void close() throws IOException {
        tag.close();
    }
}
