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
    /** The model answered without a single valid citation; an uncited answer is never returned. */
    UNCITED
}
