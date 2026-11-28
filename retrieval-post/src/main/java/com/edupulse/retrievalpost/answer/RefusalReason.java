package com.edupulse.retrievalpost.answer;

/**
 * Why an answer was replaced by the exact string {@code "I don’t know."}.
 */
public enum RefusalReason {
    /** Retrieval returned no passage that fits in the context. The model is not called. */
    NO_CONTEXT,
    /** Best relevance score is below the configured threshold. The model is not called. */
    BELOW_THRESHOLD,
    /** The model itself said the sources do not contain the answer. */
    MODEL_DECLINED,
    /**
     * At least one factual sentence of the model answer has no valid citation (or the answer has none at all);
     * a partially uncited answer is never returned.
     */
    UNCITED,
    /** The model answer exceeded the maximum length; it is refused instead of being truncated. */
    TOO_LONG
}
