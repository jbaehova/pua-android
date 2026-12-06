package dev.pua.server;

/** An error the host should show to the agent as is. */
final class RpcError extends Exception {

    final String code;

    RpcError(String code, String message) {
        super(message);
        this.code = code;
    }
}
