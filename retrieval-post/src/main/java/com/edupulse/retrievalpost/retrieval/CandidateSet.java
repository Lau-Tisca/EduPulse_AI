package com.edupulse.retrievalpost.retrieval;

import java.util.List;
import org.springframework.ai.document.Document;

/**
 * Rerank candidates for one query plus how they were obtained.
 *
 * @param documents          candidates in source order (RRF order or descending cosine similarity); each
 *                           {@link Document#getScore()} is a cosine similarity, so the vector relevance gate keeps
 *                           its scale
 * @param source             where the candidates came from
 * @param fallbackReason     {@code RETRIEVAL_PRE_UNAVAILABLE} when retrieval-pre could not be used; {@code null}
 *                           when it was, or when it is disabled
 * @param expandedQuery      retrieval-pre's normalized + acronym-expanded query ({@code null} for vector search)
 * @param retrievalQueries   queries retrieval-pre searched and fused (expanded query + variants)
 * @param multiQueryFallback {@code true} when retrieval-pre fell back to the single expanded query
 */
public record CandidateSet(
        List<Document> documents,
        CandidateSource source,
        String fallbackReason,
        String expandedQuery,
        List<String> retrievalQueries,
        Boolean multiQueryFallback
) {

    public CandidateSet {
        documents = documents == null ? List.of() : List.copyOf(documents);
        retrievalQueries = retrievalQueries == null ? List.of() : List.copyOf(retrievalQueries);
    }

    static CandidateSet vectorSearch(List<Document> documents, String fallbackReason) {
        return new CandidateSet(documents, CandidateSource.VECTOR_SEARCH, fallbackReason, null, List.of(), null);
    }
}
