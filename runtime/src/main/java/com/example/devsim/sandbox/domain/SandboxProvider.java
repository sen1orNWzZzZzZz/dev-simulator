package com.example.devsim.sandbox.domain;

/**
 * SandboxProvider SPI (docs §3.5). Isolates the Docker Desktop implementation so a
 * remote / K8s provider can replace it without touching Runtime.
 */
public interface SandboxProvider {

    String providerName();

    SandboxHandle provision(ProvisionRequest request) throws SandboxProvisionException;

    /** Creates a restricted executor bound to the sandbox's workspace container. */
    SandboxExecutor executor(SandboxHandle handle);

    TerminalChannel openTerminal(SandboxHandle handle, TerminalChannel.Listener listener)
            throws SandboxProvisionException;

    SandboxStatus inspect(SandboxHandle handle);

    /** Destroys exactly the resources in the manifest; idempotent. */
    void destroy(SandboxHandle handle);

    enum SandboxStatus { REQUESTED, CREATING, READY, STOPPED, ERROR, DESTROYED }

    class SandboxProvisionException extends Exception {
        public SandboxProvisionException(String message) {
            super(message);
        }

        public SandboxProvisionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
