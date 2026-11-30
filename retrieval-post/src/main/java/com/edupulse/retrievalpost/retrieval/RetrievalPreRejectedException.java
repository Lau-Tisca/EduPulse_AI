package com.edupulse.retrievalpost.retrieval;

/**
 * retrieval-pre rejected the request with {@code 400 Bad Request} (e.g. an unknown filter field or operator).
 * The client input is invalid, so the error is passed on as {@code 400} instead of falling back.
 */
public class RetrievalPreRejectedException extends RuntimeException {

    public RetrievalPreRejectedException(String detail) {
        super(detail);
    }
}
