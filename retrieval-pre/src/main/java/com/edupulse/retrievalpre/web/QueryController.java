package com.edupulse.retrievalpre.web;

import java.util.Map;

import com.edupulse.retrievalpre.normalize.QueryNormalizer;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Endpoint to try the query normalization.
 * Through the gateway: GET /retrieval-pre/query/normalize?q=Hi, can you explain HPA?
 */
@RestController
public class QueryController {

    // Same limit as QueryValidator in retrieval-post.
    static final int MAX_QUERY_LENGTH = QueryValidator.MAX_QUERY_LENGTH;

    private final QueryNormalizer queryNormalizer;

    public QueryController(QueryNormalizer queryNormalizer) {
        this.queryNormalizer = queryNormalizer;
    }

    // "q" is required: if it is missing, Spring answers 400 Bad Request by itself.
    // Blank or too long -> InvalidQueryException -> 400 (FilterExceptionHandler).
    @GetMapping("/query/normalize")
    public Map<String, String> normalize(@RequestParam("q") String q) {
        QueryValidator.validate("q", q);
        // The limit was checked on the trimmed text, so normalize the trimmed text too:
        // otherwise leading spaces would make the normalizer cut real query characters.
        return Map.of(
                "raw", q,
                "normalized", queryNormalizer.normalize(q.trim()));
    }
}
