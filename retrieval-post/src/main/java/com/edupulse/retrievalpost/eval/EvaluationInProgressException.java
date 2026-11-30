package com.edupulse.retrievalpost.eval;

/**
 * Another evaluation run is still in progress; mapped to {@code 409 Conflict}. Only one run at a time is allowed
 * because each run makes dozens of paid Gemini and Cohere calls.
 */
public class EvaluationInProgressException extends RuntimeException {

    public EvaluationInProgressException() {
        super("An evaluation run is already in progress");
    }
}
