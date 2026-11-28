package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.answer.RelevanceGate.ScoreType;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.rerank.RerankFallbackReason;
import com.edupulse.retrievalpost.rerank.RerankResult;
import java.util.List;
import org.junit.jupiter.api.Test;

class RelevanceGateTest {

    private final RelevanceGate gate = new RelevanceGate(0.65, 0.15);

    private static RankedChunk chunk(int rank, Double vectorScore, Double rerankScore) {
        return new RankedChunk(rank, "id" + rank, "doc", 1, "doc.pdf", 1, rank, "text", vectorScore, rerankScore);
    }

    private static RerankResult reranked(RankedChunk... chunks) {
        return new RerankResult(List.of(chunks), true, null, "rerank-v3.5", 10);
    }

    private static RerankResult fallback(RankedChunk... chunks) {
        return new RerankResult(List.of(chunks), false, RerankFallbackReason.TIMEOUT, "rerank-v3.5", 10);
    }

    @Test
    void passesOnBestRerankScoreWhenCohereReranked() {
        // vector score is low on purpose: it must not matter when Cohere produced the order
        Relevance relevance = gate.evaluate(reranked(chunk(1, 0.40, 0.33), chunk(2, 0.60, 0.10)));

        assertThat(relevance.passed()).isTrue();
        assertThat(relevance.scoreType()).isEqualTo(ScoreType.RERANK);
        assertThat(relevance.score()).isEqualTo(0.33);
        assertThat(relevance.threshold()).isEqualTo(0.15);
    }

    @Test
    void refusesWhenBestRerankScoreIsBelowThreshold() {
        Relevance relevance = gate.evaluate(reranked(chunk(1, 0.46, 0.04), chunk(2, 0.45, 0.02)));

        assertThat(relevance.passed()).isFalse();
        assertThat(relevance.score()).isEqualTo(0.04);
    }

    @Test
    void usesVectorScoreAndSimilarityThresholdWhenRerankFellBack() {
        Relevance below = gate.evaluate(fallback(chunk(1, 0.60, null)));
        Relevance above = gate.evaluate(fallback(chunk(1, 0.70, null), chunk(2, 0.50, null)));

        assertThat(below.scoreType()).isEqualTo(ScoreType.VECTOR);
        assertThat(below.threshold()).isEqualTo(0.65);
        assertThat(below.passed()).isFalse();
        assertThat(above.passed()).isTrue();
        assertThat(above.score()).isEqualTo(0.70);
    }

    @Test
    void scoreEqualToThresholdPasses() {
        assertThat(gate.evaluate(reranked(chunk(1, 0.5, 0.15))).passed()).isTrue();
    }

    @Test
    void missingScoresOrNoResultsNeverPass() {
        assertThat(gate.evaluate(reranked(chunk(1, 0.9, null))).passed()).isFalse();
        Relevance empty = gate.evaluate(reranked());
        assertThat(empty.passed()).isFalse();
        assertThat(empty.score()).isNull();
    }

    @Test
    void zeroThresholdDisablesTheGate() {
        RelevanceGate disabled = new RelevanceGate(0, 0);

        assertThat(disabled.evaluate(reranked(chunk(1, 0.1, 0.0))).passed()).isTrue();
        assertThat(disabled.evaluate(fallback(chunk(1, null, null))).passed()).isTrue();
    }
}
