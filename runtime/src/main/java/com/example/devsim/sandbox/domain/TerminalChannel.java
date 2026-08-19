package com.example.devsim.sandbox.domain;

import java.io.Closeable;
import java.util.function.Consumer;

/**
 * One interactive PTY channel into the workspace container.
 * Output arrives on {@code onOutput}; the channel forwards resize and stdin.
 */
public interface TerminalChannel extends Closeable {

    void send(byte[] data);

    void resize(int cols, int rows);

    @Override
    void close();

    interface Listener {
        void onOutput(byte[] data);

        void onClosed(String reason);
    }
}
