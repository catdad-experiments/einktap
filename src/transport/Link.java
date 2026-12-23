package com.example.einktap.transport;

import java.io.Closeable;
import java.io.IOException;

/** A byte-level connection to an e-ink device. */
public interface Link extends Closeable {
    /** Sends bytes to the device and returns its answer. */
    byte[] transceive(byte[] data) throws IOException;

    /** Sets how long the transport waits for an answer, in milliseconds. */
    void setTimeout(int millis) throws IOException;

    /** The timeout the transport actually uses, which may differ from the one set. */
    int getTimeout();
}
