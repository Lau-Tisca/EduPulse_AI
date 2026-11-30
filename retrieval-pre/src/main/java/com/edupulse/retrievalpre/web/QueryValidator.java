package com.edupulse.retrievalpre.web;

/**
 * Shared query checks (same limits as QueryValidator in retrieval-post).
 */
final class QueryValidator {

    static final int MAX_QUERY_LENGTH = 1000;

    private QueryValidator() {
    }

    /** @throws InvalidQueryException when the query is missing, blank or too long */
    static void validate(String name, String query) {
        if (query == null || query.isBlank()) {
            throw new InvalidQueryException(name + " must not be blank");
        }
        if (query.trim().length() > MAX_QUERY_LENGTH) {
            throw new InvalidQueryException(name + " must be at most " + MAX_QUERY_LENGTH + " characters");
        }
    }
}
