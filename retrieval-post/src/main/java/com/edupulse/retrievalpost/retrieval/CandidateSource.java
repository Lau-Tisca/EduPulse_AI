package com.edupulse.retrievalpost.retrieval;

/**
 * Where the rerank candidates of a query came from.
 */
public enum CandidateSource {
    /** {@code retrieval-pre} {@code /query/expand}: normalization, acronyms, multi-query and RRF fusion. */
    RETRIEVAL_PRE,
    /** Direct pgvector search for the raw query (retrieval-pre disabled or unavailable). */
    VECTOR_SEARCH
}
