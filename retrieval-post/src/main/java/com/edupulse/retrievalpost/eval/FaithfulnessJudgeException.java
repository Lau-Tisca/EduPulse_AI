package com.edupulse.retrievalpost.eval;

/**
 * The faithfulness judge call failed or returned an unusable verdict. The evaluation run continues; the question is
 * counted in {@code judgeErrors} and left out of the {@code faithfulness} average.
 */
public class FaithfulnessJudgeException extends RuntimeException {

    public FaithfulnessJudgeException(String message) {
        super(message);
    }

    public FaithfulnessJudgeException(String message, Throwable cause) {
        super(message, cause);
    }
}
