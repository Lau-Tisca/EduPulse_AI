package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;
import org.junit.jupiter.api.Test;

class CitationTest {

    private static final StitchedPassage PASSAGE = new StitchedPassage(1, "kubectl", 1, "kubectl.pdf",
            List.of(6, 7, 8), List.of(6, 7, 8, 9), List.of(7, 9), 0.7, 0.6, 900, "text");

    private static RankedChunk hit(int rank, String docId, int version, int chunkIndex, Integer page) {
        return new RankedChunk(rank, "id", docId, version, docId + ".pdf", page, chunkIndex, "t", 0.5, 0.5);
    }

    @Test
    void usesPageAndChunkOfTheBestRankedHitInThePassage() {
        Citation citation = Citation.of(2, PASSAGE, List.of(
                hit(1, "other", 1, 7, 99),    // same chunk index, different document
                hit(2, "kubectl", 1, 9, 8),
                hit(3, "kubectl", 1, 7, 7)));

        assertThat(citation.id()).isEqualTo(2);
        assertThat(citation.chunkIndex()).isEqualTo(9);
        assertThat(citation.page()).isEqualTo(8);
        assertThat(citation.pages()).containsExactly(6, 7, 8);
        assertThat(citation.chunkIndexes()).containsExactly(6, 7, 8, 9);
    }

    @Test
    void fallsBackToPassageBoundsWhenNoHitMatches() {
        Citation citation = Citation.of(1, PASSAGE, List.of(hit(1, "kubectl", 2, 7, 70)));

        assertThat(citation.chunkIndex()).isEqualTo(7);
        assertThat(citation.page()).isEqualTo(6);
    }

    @Test
    void toleratesMissingListsAndPages() {
        StitchedPassage bare = new StitchedPassage(1, "d", 1, "d.pdf", null, null, null, null, null, 0, "t");

        Citation citation = Citation.of(1, bare, null);

        assertThat(citation.page()).isNull();
        assertThat(citation.chunkIndex()).isNull();
        assertThat(citation.pages()).isEmpty();
    }
}
