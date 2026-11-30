package com.edupulse.retrievalpost.eval;

/**
 * The golden set is missing, unreadable or malformed; mapped to {@code 500 Internal Server Error}.
 */
public class GoldenSetException extends RuntimeException {

    public GoldenSetException(String message) {
        super(message);
    }

    public GoldenSetException(String message, Throwable cause) {
        super(message, cause);
    }
}
