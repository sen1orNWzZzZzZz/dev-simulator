package com.example.devsim.sandbox.infrastructure;

import com.example.devsim.sandbox.domain.TerminalChannel;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Interactive PTY channel: {@code execCreate(TTY=true, attachStdin)} with a hijacked
 * raw stream. stdin is fed from a queue-backed InputStream; resize maps to execResize.
 * M1 reconnect policy: a dropped channel is closed and a fresh exec is created.
 */
public class DockerTerminalChannel implements TerminalChannel {

    private static final Logger log = LoggerFactory.getLogger(DockerTerminalChannel.class);

    private final DockerClient docker;
    private final String container;
    private final Listener listener;
    private final QueueInputStream stdin = new QueueInputStream();
    private final AtomicBoolean open = new AtomicBoolean(true);

    private volatile String execId;

    public DockerTerminalChannel(DockerClient docker, String container, Listener listener) {
        this.docker = docker;
        this.container = container;
        this.listener = listener;
        start();
    }

    private void start() {
        try {
            execId = docker.execCreateCmd(container)
                    .withCmd("/bin/bash", "-l")
                    .withAttachStdin(true)
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withTty(true)
                    .exec()
                    .getId();

            ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
                @Override
                public void onNext(Frame frame) {
                    if (frame.getPayload() != null) {
                        listener.onOutput(frame.getPayload());
                    }
                }

                @Override
                public void onComplete() {
                    if (open.compareAndSet(true, false)) {
                        listener.onClosed("PTY exited");
                    }
                }

                @Override
                public void onError(Throwable throwable) {
                    if (open.compareAndSet(true, false)) {
                        listener.onClosed("PTY error: " + throwable.getMessage());
                    }
                }
            };
            docker.execStartCmd(execId).withDetach(false).withTty(true).withStdIn(stdin).exec(callback);
        } catch (Exception e) {
            open.set(false);
            listener.onClosed("Failed to open PTY: " + e.getMessage());
        }
    }

    @Override
    public void send(byte[] data) {
        stdin.offer(data);
    }

    @Override
    public void resize(int cols, int rows) {
        String id = execId;
        if (id == null || !open.get()) return;
        try {
            docker.resizeExecCmd(id).withSize(rows, cols).exec();
        } catch (Exception e) {
            log.debug("Resize failed (exec {}): {}", id, e.getMessage());
        }
    }

    @Override
    public void close() {
        if (!open.compareAndSet(true, false)) {
            return;
        }
        stdin.close();
        // The exec ends with bash exiting on EOF; container itself is untouched.
    }

    /** Blocking InputStream fed by WS stdin frames; EOF on close. */
    private static final class QueueInputStream extends InputStream {

        private static final byte[] EOF = new byte[0];

        private final BlockingQueue<byte[]> queue = new LinkedBlockingQueue<>();
        private byte[] current;
        private int offset;
        private boolean closed;

        void offer(byte[] data) {
            if (!closed && data.length > 0) {
                queue.offer(data);
            }
        }

        @Override
        public int read() throws IOException {
            byte[] b = new byte[1];
            int n = read(b, 0, 1);
            return n < 0 ? -1 : b[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            while (current == null || offset >= current.length) {
                if (closed && queue.isEmpty()) {
                    return -1;
                }
                try {
                    current = queue.poll(100, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1;
                }
                if (current == null) {
                    continue;
                }
                offset = 0;
            }
            int n = Math.min(len, current.length - offset);
            System.arraycopy(current, offset, b, off, n);
            offset += n;
            return n;
        }

        @Override
        public void close() {
            closed = true;
            queue.offer(EOF);
        }
    }
}
