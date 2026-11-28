package com.edupulse.retrievalpost.answer;

import com.edupulse.retrievalpost.config.RetrievalPostProperties;
import com.edupulse.retrievalpost.rerank.RerankResult;
import java.util.Objects;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Decides whether the retrieved context is relevant enough to answer at all (Story 4 — Task 3).
 * <p>
 * Cohere relevance scores and cosine similarities live on different scales, so each has its own threshold:
 * <ul>
 *   <li>Cohere reranked the candidates → best {@code rerankScore} vs {@code APP_RERANK_SCORE_THRESHOLD}.</li>
 *   <li>Reranking fell back to vector order → best {@code vectorScore} vs {@code APP_SIMILARITY_THRESHOLD}.</li>
 * </ul>
 * A threshold of {@code 0} disables the gate. Missing scores never pass a non-zero threshold.
 */
@Component
public class RelevanceGate {

    private final double similarityThreshold;
    private final double rerankScoreThreshold;

    @Autowired
    public RelevanceGate(RetrievalPostProperties properties) {
        this(properties.similarityThreshold(), properties.rerankScoreThreshold());
    }

    RelevanceGate(double similarityThreshold, double rerankScoreThreshold) {
        this.similarityThreshold = similarityThreshold;
        this.rerankScoreThreshold = rerankScoreThreshold;
    }

    public Relevance evaluate(RerankResult rerank) {
        boolean useRerankScore = rerank.reranked();
        ScoreType type = useRerankScore ? ScoreType.RERANK : ScoreType.VECTOR;
        double threshold = useRerankScore ? rerankScoreThreshold : similarityThreshold;
        Double best = rerank.results().stream()
                .map(chunk -> useRerankScore ? chunk.rerankScore() : chunk.vectorScore())
                .filter(Objects::nonNull)
                .max(Double::compare)
                .orElse(null);
        boolean passed = threshold == 0 || (best != null && best >= threshold);
        return new Relevance(best, type, threshold, passed);
    }

    /** Which score gated the answer. */
    public enum ScoreType {
        /** Cohere cross-encoder relevance score (0..1). */
        RERANK,
        /** Cosine similarity from the vector search (used when Cohere fell back). */
        VECTOR
    }

    /**
     * @param score     best score among the reranked hits; {@code null} when no hit carried that score
     * @param scoreType which score was compared
     * @param threshold threshold applied to {@code score}
     * @param passed    {@code true} when the context is relevant enough to generate an answer
     */
    public record Relevance(Double score, ScoreType scoreType, double threshold, boolean passed) {
    }
}
