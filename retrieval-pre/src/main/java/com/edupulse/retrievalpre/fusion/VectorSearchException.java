package com.edupulse.retrievalpre.fusion;

/**
 * Thrown when pgvector could not be searched at all. Mapped to HTTP 503.
 */
public class VectorSearchException extends RuntimeException {

    public VectorSearchException(String message) {
        super(message);
    }
}
