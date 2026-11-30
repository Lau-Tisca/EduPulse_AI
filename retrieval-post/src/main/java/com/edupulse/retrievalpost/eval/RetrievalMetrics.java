package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.rerank.RankedChunk;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Page-level retrieval metrics for one golden question. A retrieved chunk is relevant when its {@code doc_id} and
 * {@code page} metadata match one of the labelled {@code (docId, page)} pairs.
 * <ul>
 *   <li>{@code recall@k} = labelled pairs found among the top-k chunks / labelled pairs.</li>
 *   <li>{@code reciprocal rank} = 1 / position of the first relevant chunk in the top-k, {@code 0} when none.</li>
 * </ul>
 */
public final class RetrievalMetrics {

    public static final int K = 5;

    private RetrievalMetrics() {
    }

    public record Score(double recall, double reciprocalRank, Integer firstRelevantRank) {
    }

    public static Score score(List<GoldenSet.Relevant> relevant, List<RankedChunk> ranked, int k) {
        Set<String> labelled = new HashSet<>();
        for (GoldenSet.Relevant r : relevant) {
            for (Integer page : r.pages()) {
                labelled.add(key(r.docId(), page));
            }
        }
        if (labelled.isEmpty()) {
            throw new IllegalArgumentException("relevant pages must not be empty");
        }

        Set<String> found = new HashSet<>();
        Integer firstRelevantRank = null;
        List<RankedChunk> top = ranked.subList(0, Math.min(k, ranked.size()));
        for (int i = 0; i < top.size(); i++) {
            RankedChunk chunk = top.get(i);
            if (chunk.docId() == null || chunk.page() == null) {
                continue;
            }
            String key = key(chunk.docId(), chunk.page());
            if (labelled.contains(key)) {
                found.add(key);
                if (firstRelevantRank == null) {
                    firstRelevantRank = i + 1;
                }
            }
        }
        double recall = (double) found.size() / labelled.size();
        double reciprocalRank = firstRelevantRank == null ? 0.0 : 1.0 / firstRelevantRank;
        return new Score(recall, reciprocalRank, firstRelevantRank);
    }

    private static String key(String docId, int page) {
        return docId + '#' + page;
    }
}
