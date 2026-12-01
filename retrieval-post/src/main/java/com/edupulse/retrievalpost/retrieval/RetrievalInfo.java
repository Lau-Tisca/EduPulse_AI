package com.edupulse.retrievalpost.retrieval;

import java.util.List;

/**
 * How the rerank candidates of a response were obtained; returned as {@code retrieval} by {@code /rerank},
 * {@code /context} and {@code /answer}.
 *
 * @param source             {@code RETRIEVAL_PRE} or {@code VECTOR_SEARCH}
 * @param fallbackReason     {@code RETRIEVAL_PRE_UNAVAILABLE} when retrieval-pre could not be used ({@code null}
 *                           when it was, or when it is disabled); details are only logged
 * @param expandedQuery      normalized + acronym-expanded query searched by retrieval-pre
 * @param retrievalQueries   every query retrieval-pre searched and fused with RRF
 * @param multiQueryFallback {@code true} when retrieval-pre could not generate variants and used one query
 */
public record RetrievalInfo(
        CandidateSource source,
        String fallbackReason,
        String expandedQuery,
        List<String> retrievalQueries,
        Boolean multiQueryFallback
) {

    public RetrievalInfo {
        retrievalQueries = retrievalQueries == null ? List.of() : List.copyOf(retrievalQueries);
    }
}
