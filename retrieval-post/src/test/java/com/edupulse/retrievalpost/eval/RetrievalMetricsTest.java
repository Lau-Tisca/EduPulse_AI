package com.edupulse.retrievalpost.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.edupulse.retrievalpost.rerank.RankedChunk;
import java.util.List;
import org.junit.jupiter.api.Test;

class RetrievalMetricsTest {

    private static RankedChunk chunk(int rank, String docId, Integer page) {
        return new RankedChunk(rank, "id-" + rank, docId, 1, docId + ".pdf", page, rank, "text", 0.7, 0.8);
    }

    private static List<GoldenSet.Relevant> relevant(String docId, Integer... pages) {
        return List.of(new GoldenSet.Relevant(docId, List.of(pages)));
    }

    @Test
    void scoresRecallAndReciprocalRankOfTheFirstRelevantChunk() {
        List<RankedChunk> ranked = List.of(
                chunk(1, "kubectl", 3),
                chunk(2, "kubectl", 9),
                chunk(3, "kubectl", 9),
                chunk(4, "storage", 10));

        RetrievalMetrics.Score score = RetrievalMetrics.score(relevant("kubectl", 9, 10), ranked, 5);

        // page 9 found (twice), page 10 of kubectl not found (page 10 belongs to another document)
        assertThat(score.recall()).isEqualTo(0.5);
        assertThat(score.firstRelevantRank()).isEqualTo(2);
        assertThat(score.reciprocalRank()).isEqualTo(0.5);
    }

    @Test
    void onlyTheTopKChunksCount() {
        List<RankedChunk> ranked = List.of(
                chunk(1, "a", 1), chunk(2, "a", 2), chunk(3, "a", 3), chunk(4, "a", 4), chunk(5, "a", 5),
                chunk(6, "kubectl", 7));

        RetrievalMetrics.Score score = RetrievalMetrics.score(relevant("kubectl", 7), ranked, 5);

        assertThat(score.recall()).isZero();
        assertThat(score.reciprocalRank()).isZero();
        assertThat(score.firstRelevantRank()).isNull();
    }

    @Test
    void chunksWithoutPageMetadataAndEmptyResultsScoreZero() {
        assertThat(RetrievalMetrics.score(relevant("kubectl", 7), List.of(chunk(1, "kubectl", null)), 5).recall())
                .isZero();
        assertThat(RetrievalMetrics.score(relevant("kubectl", 7), List.of(), 5).reciprocalRank()).isZero();
    }

    @Test
    void rejectsQuestionsWithoutRelevantPages() {
        assertThatThrownBy(() -> RetrievalMetrics.score(relevant("kubectl"), List.of(chunk(1, "kubectl", 7)), 5))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
