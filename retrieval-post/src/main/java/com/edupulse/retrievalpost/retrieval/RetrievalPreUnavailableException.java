package com.edupulse.retrievalpost.retrieval;

/**
 * retrieval-pre could not be reached or did not return a usable answer (no instance in Eureka, timeout, 5xx,
 * unreadable body). {@link CandidateRetriever} falls back to a direct vector search when no filters were sent.
 */
public class RetrievalPreUnavailableException extends RuntimeException {

    public RetrievalPreUnavailableException(String message) {
        super(message);
    }

    public RetrievalPreUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
