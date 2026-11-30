package dev.tracemind.console;

class TraceNotFoundException extends RuntimeException {

    TraceNotFoundException(String traceId) {
        super("Trace " + traceId + " was not found in Jaeger (it may have been evicted from in-memory storage)");
    }
}
