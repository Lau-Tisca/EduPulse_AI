package com.edupulse.retrievalpost.answer;

/**
 * The chat model call failed or returned an empty answer.
 */
public class AnswerGenerationException extends RuntimeException {

    public AnswerGenerationException(String message) {
        super(message);
    }

    public AnswerGenerationException(String message, Throwable cause) {
        super(message, cause);
    }
}
