package com.edupulse.retrievalpost.answer;

import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A source cited by an answer through an inline marker {@code [id]}.
 *
 * @param id           marker number used in the answer text ({@code [1]}, {@code [2]}, …)
 * @param page         page of the best-ranked reranked hit in the passage (falls back to the passage's first page)
 * @param chunkIndex   chunk index of that hit (falls back to the passage's first anchor / chunk)
 * @param pages        every page the passage covers (hit + stitched neighbors)
 * @param chunkIndexes every chunk the passage covers (hit + stitched neighbors)
 */
public record Citation(
        int id,
        String docId,
        Integer version,
        String source,
        Integer page,
        Integer chunkIndex,
        List<Integer> pages,
        List<Integer> chunkIndexes
) {

    /**
     * @param hits reranked hits the passage was stitched from; used to report the exact page of the cited hit
     *             instead of the first page of the stitched passage
     */
    static Citation of(int id, StitchedPassage passage, List<RankedChunk> hits) {
        List<Integer> pages = orEmpty(passage.pages());
        List<Integer> chunks = orEmpty(passage.chunkIndexes());
        List<Integer> anchors = orEmpty(passage.anchorChunkIndexes());

        Optional<RankedChunk> bestHit = orEmpty(hits).stream()
                .filter(hit -> Objects.equals(hit.docId(), passage.docId())
                        && Objects.equals(hit.version(), passage.version())
                        && hit.chunkIndex() != null && anchors.contains(hit.chunkIndex()))
                .min(Comparator.comparingInt(RankedChunk::rank));

        Integer chunkIndex = bestHit.map(RankedChunk::chunkIndex)
                .orElse(!anchors.isEmpty() ? anchors.getFirst() : (!chunks.isEmpty() ? chunks.getFirst() : null));
        Integer page = bestHit.map(RankedChunk::page)
                .orElse(pages.isEmpty() ? null : pages.getFirst());
        return new Citation(id, passage.docId(), passage.version(), passage.source(), page, chunkIndex, pages, chunks);
    }

    private static <T> List<T> orEmpty(List<T> values) {
        return values == null ? List.of() : values;
    }
}
