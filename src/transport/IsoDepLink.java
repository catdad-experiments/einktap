package com.example.einktap.transport;

import android.nfc.tech.IsoDep;

import java.io.IOException;

/** A {@link Link} over an ISO-DEP (ISO 14443-4) tag. */
public final class IsoDepLink implements Link {
    private final IsoDep tag;

    public IsoDepLink(IsoDep tag) throws IOException {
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
