package com.edupulse.retrievalpost.controller;

import com.edupulse.retrievalpost.dto.QueryRequest;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import java.util.Map;

/**
 * Shared request validation for retrieval-post endpoints.
 */
final class QueryValidator {

    static final int MAX_QUERY_LENGTH = 1000;
    static final int MAX_FILTERS = 20;

    private QueryValidator() {
    }

    /**
     * @return the trimmed query
     * @throws InvalidQueryException when the query is missing, blank or longer than {@link #MAX_QUERY_LENGTH}
     */
    static String validate(QueryRequest request) {
        if (request == null || request.query() == null || request.query().isBlank()) {
            throw new InvalidQueryException("query must not be blank");
        }
        String query = request.query().trim();
        if (query.length() > MAX_QUERY_LENGTH) {
            throw new InvalidQueryException("query must be at most " + MAX_QUERY_LENGTH + " characters");
        }
        return query;
    }

    /**
     * Basic shape checks only; retrieval-pre validates fields, operators and values.
     *
     * @return the filters, or an empty map when none were sent
     */
    static Map<String, String> filters(QueryRequest request) {
        if (request == null || request.filters() == null || request.filters().isEmpty()) {
            return Map.of();
        }
        if (request.filters().size() > MAX_FILTERS) {
            throw new InvalidQueryException("filters must contain at most " + MAX_FILTERS + " fields");
        }
        for (Map.Entry<String, String> filter : request.filters().entrySet()) {
            if (filter.getKey() == null || filter.getKey().isBlank()
                    || filter.getValue() == null || filter.getValue().isBlank()) {
                throw new InvalidQueryException("filters must not contain blank field names or values");
            }
        }
        return Map.copyOf(request.filters());
    }
}
