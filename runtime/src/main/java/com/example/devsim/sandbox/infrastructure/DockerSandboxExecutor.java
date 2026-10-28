package com.example.devsim.sandbox.infrastructure;

import com.example.devsim.sandbox.domain.SandboxExecutor;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.model.Frame;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * {@link SandboxExecutor} over the Docker Engine exec API. The command argv is wrapped
 * in the container-side {@code timeout} binary so a hard timeout kills the process and
 * yields a deterministic exit code (124 → TIMEOUT upstream). Output is bounded and
 * flagged when truncated.
 */
public class DockerSandboxExecutor implements SandboxExecutor {

    private final DockerClient docker;
    private final String container;

    DockerSandboxExecutor(DockerClient docker, String container) {
        this.docker = docker;
        this.container = container;
    }

    @Override
    public ExecResult exec(List<String> argv, Duration timeout, long maxBytes) throws SandboxException {
        if (argv == null || argv.isEmpty()) {
            throw new SandboxException("Empty argv rejected");
        }
        long seconds = Math.max(1, timeout.toSeconds());
        List<String> wrapped = new ArrayList<>(List.of("timeout", "-k", "1", String.valueOf(seconds)));
        wrapped.addAll(argv);

        Instant start = Instant.now();
        try {
            String execId = docker.execCreateCmd(container)
                    .withCmd(wrapped.toArray(String[]::new))
                    .withAttachStdout(true)
                    .withAttachStderr(true)
                    .withTty(false)
                    .exec()
                    .getId();

            ByteArrayOutputStream stdout = new BoundedStream(maxBytes);
            ByteArrayOutputStream stderr = new BoundedStream(maxBytes);
            CountDownLatch done = new CountDownLatch(1);

            ResultCallback.Adapter<Frame> callback = new ResultCallback.Adapter<>() {
                @Override
                public void onNext(Frame frame) {
                    byte[] payload = frame.getPayload();
                    if (payload == null) return;
                    switch (frame.getStreamType()) {
                        case STDOUT -> stdout.write(payload, 0, payload.length);
                        case STDERR -> stderr.write(payload, 0, payload.length);
                        default -> { /* raw/stdin ignored */ }
                    }
                }

                @Override
                public void onComplete() {
                    done.countDown();
                }

                @Override
                public void onError(Throwable error) {
                    done.countDown();
                }
            };

            docker.execStartCmd(execId).withDetach(false).withTty(false).exec(callback);
            boolean finished;
            try {
                finished = done.await(seconds + 10, TimeUnit.SECONDS);
            } finally {
                callback.close();
            }
            if (!finished) {
                throw new SandboxException("exec did not finish within deadline");
            }

            Long exitCode = docker.inspectExecCmd(execId).exec().getExitCodeLong();
            boolean truncated = ((BoundedStream) stdout).truncated() || ((BoundedStream) stderr).truncated();
            return new ExecResult(
                    exitCode == null ? -1 : exitCode.intValue(),
                    stdout.toString(StandardCharsets.UTF_8),
                    stderr.toString(StandardCharsets.UTF_8),
                    truncated,
                    Duration.between(start, Instant.now()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SandboxException("Interrupted while executing", e);
        } catch (SandboxException e) {
            throw e;
        } catch (Exception e) {
            throw new SandboxException("Docker exec failed: " + e.getMessage(), e);
        }
    }

    /** Stops appending beyond the byte cap and remembers that truncation happened. */
    private static final class BoundedStream extends ByteArrayOutputStream {

        private final long maxBytes;
        private boolean truncated;

        BoundedStream(long maxBytes) {
            this.maxBytes = maxBytes;
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            long remaining = maxBytes - size();
            if (remaining <= 0) {
                truncated = true;
                return;
            }
            if (len > remaining) {
                truncated = true;
                len = (int) remaining;
            }
            super.write(b, off, len);
        }

        boolean truncated() {
            return truncated;
        }
    }
}
