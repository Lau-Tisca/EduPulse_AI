package com.edupulse.retrievalpost.rerank;

import java.util.List;
import java.util.Objects;

/**
 * Outcome of a rerank pass.
 *
 * @param results             top-K chunks in final order
 * @param reranked            {@code true} when Cohere produced the order, {@code false} on vector-order fallback
 * @param fallbackReason      why reranking fell back; {@code null} when reranked or when there were no candidates
 * @param model               Cohere model used (or configured) for reranking
 * @param latencyMs           time spent in the rerank step, including fallback handling
 * @param fallbackVectorScore best cosine similarity among the first top-K candidates in retrieval order: exactly
 *                            the score the relevance gate compares with {@code APP_SIMILARITY_THRESHOLD} when
 *                            Cohere falls back. Also computed when Cohere succeeded, so the evaluation harness can
 *                            calibrate the fallback threshold on runs without fallbacks. {@code null} when no
 *                            candidate carries a score.
 */
public record RerankResult(
        List<RankedChunk> results,
        boolean reranked,
        RerankFallbackReason fallbackReason,
        String model,
        long latencyMs,
        Double fallbackVectorScore
) {

    /** Result whose fallback score is the best vector score among {@code results} (exact on the fallback path). */
    public RerankResult(List<RankedChunk> results, boolean reranked, RerankFallbackReason fallbackReason,
                        String model, long latencyMs) {
        this(results, reranked, fallbackReason, model, latencyMs, bestVectorScore(results));
    }

    private static Double bestVectorScore(List<RankedChunk> results) {
        return results == null ? null : results.stream()
                .map(RankedChunk::vectorScore)
                .filter(Objects::nonNull)
                .max(Double::compare)
                .orElse(null);
    }
}
