package com.edupulse.retrievalpost.dto;

import java.util.Map;

/**
 * Body of {@code POST /rerank}, {@code POST /context} and {@code POST /answer}.
 *
 * @param filters optional metadata filters forwarded to retrieval-pre (same fields as its
 *                {@code /filters/validate}, e.g. {@code {"doc_id": "kubectl-quick-reference"}})
 */
public record QueryRequest(String query, Map<String, String> filters) {

    public QueryRequest(String query) {
        this(query, null);
    }
}
