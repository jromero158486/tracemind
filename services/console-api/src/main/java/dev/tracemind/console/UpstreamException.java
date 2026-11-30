package dev.tracemind.console;

/** A monitoring backend failure with a public response message. Keep internal URLs in the cause. */
class UpstreamException extends RuntimeException {

    private final String upstream;
    private final boolean timeout;

    UpstreamException(String upstream, boolean timeout, String message, Throwable cause) {
        super(message, cause);
        this.upstream = upstream;
        this.timeout = timeout;
    }

    String upstream() {
        return upstream;
    }

    boolean timeout() {
        return timeout;
    }
}
