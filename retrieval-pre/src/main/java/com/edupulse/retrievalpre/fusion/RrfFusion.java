package com.edupulse.retrievalpre.fusion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.document.Document;

/**
 * Reciprocal Rank Fusion: score(d) = sum over every result list of 1 / (k + rank(d)),
 * with rank starting at 1. Documents found by several queries, or ranked high,
 * end up first. Only ranks are used, so scores from different queries never
 * have to be comparable.
 */
public final class RrfFusion {

    /** The usual constant from the original RRF paper (Cormack et al., 2009). */
    public static final int DEFAULT_K = 60;

    private RrfFusion() {
    }

    public record FusedDocument(Document document, double rrfScore, Double bestVectorScore, int matchedQueries) {
    }

    /**
     * @param rankedLists one ranked list per query (best first)
     * @param k           RRF constant, must be >= 1
     * @param limit       how many fused documents to keep
     */
    public static List<FusedDocument> fuse(List<List<Document>> rankedLists, int k, int limit) {
        if (k < 1) {
            throw new IllegalArgumentException("RRF k must be >= 1, got: " + k);
        }
        // LinkedHashMap keeps first-seen order, used as the final tie-break.
        Map<String, Accumulator> byId = new LinkedHashMap<>();
        for (List<Document> list : rankedLists) {
            if (list == null) {
                continue;
            }
            int rank = 0;
            for (Document doc : list) {
                if (doc == null || doc.getId() == null) {
                    continue;
                }
                rank++;
                Accumulator acc = byId.computeIfAbsent(doc.getId(), id -> new Accumulator(doc));
                acc.add(1.0 / (k + rank), doc.getScore());
            }
        }

        List<Accumulator> all = new ArrayList<>(byId.values());
        // Stable sort: equal RRF scores keep the first-seen order.
        all.sort(Comparator.comparingDouble((Accumulator a) -> a.score).reversed());
        return all.stream()
                .limit(Math.max(0, limit))
                .map(a -> new FusedDocument(a.document, a.score, a.bestVectorScore, a.matches))
                .toList();
    }

    private static final class Accumulator {
        private final Document document;
        private double score;
        private Double bestVectorScore;
        private int matches;

        Accumulator(Document document) {
            this.document = document;
        }

        void add(double contribution, Double vectorScore) {
            score += contribution;
            matches++;
            if (vectorScore != null && (bestVectorScore == null || vectorScore > bestVectorScore)) {
                bestVectorScore = vectorScore;
            }
        }
    }
}
