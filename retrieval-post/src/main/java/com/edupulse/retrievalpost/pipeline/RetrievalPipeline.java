package com.edupulse.retrievalpost.pipeline;

import com.edupulse.retrievalpost.rerank.RerankResult;
import com.edupulse.retrievalpost.rerank.RerankService;
import com.edupulse.retrievalpost.retrieval.CandidateRetriever;
import com.edupulse.retrievalpost.retrieval.CandidateSet;
import com.edupulse.retrievalpost.retrieval.RetrievalInfo;
import com.edupulse.retrievalpost.stitch.NeighborStitchingService;
import com.edupulse.retrievalpost.stitch.StitchedContext;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Single place that orchestrates post-retrieval: candidates (retrieval-pre multi-query + RRF, or direct vector
 * search as fallback) → Cohere rerank → (optionally) neighbor stitching. Controllers stay thin.
 */
@Service
public class RetrievalPipeline {

    private static final Logger log = LoggerFactory.getLogger(RetrievalPipeline.class);

    private final CandidateRetriever candidateRetriever;
    private final RerankService rerankService;
    private final NeighborStitchingService stitchingService;

    public RetrievalPipeline(CandidateRetriever candidateRetriever,
                             RerankService rerankService,
                             NeighborStitchingService stitchingService) {
        this.candidateRetriever = candidateRetriever;
        this.rerankService = rerankService;
        this.stitchingService = stitchingService;
    }

    /**
     * Candidates + rerank (Task 1). The user query (not the expanded one from retrieval-pre) is sent to Cohere.
     *
     * @param filters optional metadata filters, applied by retrieval-pre
     */
    public PipelineResult rerank(String query, Map<String, String> filters) {
        CandidateSet candidates = candidateRetriever.retrieve(query, filters);
        RerankResult rerank = rerankService.rerank(query, candidates.documents());
        RetrievalInfo retrieval = new RetrievalInfo(candidates.source(), candidates.fallbackReason(),
                candidates.expandedQuery(), candidates.retrievalQueries(), candidates.multiQueryFallback());
        return new PipelineResult(query, candidates.documents().size(), rerank, null, retrieval);
    }

    public PipelineResult rerank(String query) {
        return rerank(query, Map.of());
    }

    /**
     * Candidates + rerank + neighbor stitching within the token budget (Tasks 1–2). The filters also constrain the
     * stitched neighbors, so the context never contains chunks outside them (e.g. other pages).
     */
    public PipelineResult context(String query, Map<String, String> filters) {
        long startedAt = System.nanoTime();
        PipelineResult reranked = rerank(query, filters);
        StitchedContext context = stitchingService.stitch(reranked.rerank().results(), filters);
        log.info("Context pipeline completed: source={}, candidates={}, reranked={}, passages={}, totalTokens={}, "
                        + "latencyMs={}", reranked.retrieval().source(), reranked.candidates(),
                reranked.rerank().reranked(), context.passages().size(), context.totalTokens(),
                (System.nanoTime() - startedAt) / 1_000_000);
        return new PipelineResult(query, reranked.candidates(), reranked.rerank(), context, reranked.retrieval());
    }

    public PipelineResult context(String query) {
        return context(query, Map.of());
    }
}
