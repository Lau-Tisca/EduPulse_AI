package com.edupulse.retrievalpre.web;

import java.util.List;
import java.util.Map;

import com.edupulse.retrievalpre.fusion.RrfFusion;
import com.edupulse.retrievalpre.pipeline.PreRetrievalService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Full pre-retrieval pipeline (Story 3, Tasks 1-4).
 * Through the gateway: POST /retrieval-pre/query/expand
 *
 * Request:  {"query": "Hi, how do K8s HPA and RBAC work?", "filters": {"doc_id": "kubectl-quick-reference"}}
 * Response: raw/normalized/expanded query, LLM variants, and the RRF-fused candidates from pgvector.
 */
@RestController
public class ExpandController {

    private final PreRetrievalService service;

    public ExpandController(PreRetrievalService service) {
        this.service = service;
    }

    /** {@code filters} uses the same fields as GET /filters/validate (values as strings, lists comma-separated). */
    public record ExpandRequest(String query, Map<String, String> filters) {
    }

    public record Candidate(String id, String text, Map<String, Object> metadata,
                            double rrfScore, Double vectorScore, int matchedQueries) {
    }

    public record ExpandResponse(String raw,
                                 String normalized,
                                 String expandedQuery,
                                 List<String> variants,
                                 boolean multiQueryFallback,
                                 List<String> retrievalQueries,
                                 boolean isLatestDefaultApplied,
                                 List<Candidate> results) {
    }

    @PostMapping("/query/expand")
    public ExpandResponse expand(@RequestBody(required = false) ExpandRequest request) {
        String query = request == null ? null : request.query();
        QueryValidator.validate("query", query);

        PreRetrievalService.Result r = service.process(query, request.filters());

        List<Candidate> candidates = r.results().stream().map(ExpandController::toCandidate).toList();
        return new ExpandResponse(r.raw(), r.normalized(), r.expandedQuery(), r.variants(),
                r.multiQueryFallback(), r.retrievalQueries(), r.isLatestDefaultApplied(), candidates);
    }

    private static Candidate toCandidate(RrfFusion.FusedDocument f) {
        return new Candidate(f.document().getId(), f.document().getText(), f.document().getMetadata(),
                f.rrfScore(), f.bestVectorScore(), f.matchedQueries());
    }
}
