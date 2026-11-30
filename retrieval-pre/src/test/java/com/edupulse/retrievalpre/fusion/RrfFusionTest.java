package com.edupulse.retrievalpre.fusion;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;

public class RrfFusionTest {

    public static Document doc(String id, double score) {
        return Document.builder().id(id).text("text " + id).metadata(Map.of("doc_id", "d")).score(score).build();
    }

    private static List<String> ids(List<RrfFusion.FusedDocument> fused) {
        return fused.stream().map(f -> f.document().getId()).toList();
    }

    // ---------- Success flows ----------

    @Test
    void documentFoundByEveryQueryWinsOverSingleTopHit() {
        List<Document> q1 = List.of(doc("a", 0.9), doc("b", 0.8), doc("c", 0.7));
        List<Document> q2 = List.of(doc("b", 0.85), doc("d", 0.6));
        List<Document> q3 = List.of(doc("e", 0.95), doc("b", 0.7));

        List<RrfFusion.FusedDocument> fused = RrfFusion.fuse(List.of(q1, q2, q3), 60, 10);

        assertThat(fused.get(0).document().getId()).isEqualTo("b");
        assertThat(fused.get(0).matchedQueries()).isEqualTo(3);
        assertThat(fused.get(0).bestVectorScore()).isEqualTo(0.85);
        // b: rank 2 + rank 1 + rank 2
        assertThat(fused.get(0).rrfScore()).isCloseTo(1.0 / 62 + 1.0 / 61 + 1.0 / 62, within(1e-12));
    }

    @Test
    void singleListKeepsItsOriginalOrder() {
        List<Document> only = List.of(doc("a", 0.9), doc("b", 0.8), doc("c", 0.7));

        assertThat(ids(RrfFusion.fuse(List.of(only), 60, 10))).containsExactly("a", "b", "c");
    }

    @Test
    void equalScoresKeepFirstSeenOrder() {
        // a and x are both rank 1 in one list -> same score, a was seen first.
        List<RrfFusion.FusedDocument> fused = RrfFusion.fuse(
                List.of(List.of(doc("a", 0.5)), List.of(doc("x", 0.9))), 60, 10);

        assertThat(ids(fused)).containsExactly("a", "x");
    }

    @Test
    void resultIsLimitedToTopN() {
        List<Document> list = List.of(doc("a", 1), doc("b", 1), doc("c", 1), doc("d", 1));

        assertThat(RrfFusion.fuse(List.of(list), 60, 2)).hasSize(2);
    }

    // ---------- Edge flows ----------

    @Test
    void emptyAndNullListsGiveNoResults() {
        assertThat(RrfFusion.fuse(List.of(), 60, 10)).isEmpty();
        assertThat(RrfFusion.fuse(Arrays.asList(null, List.of()), 60, 10)).isEmpty();
    }

    @Test
    void invalidKIsRejected() {
        assertThatThrownBy(() -> RrfFusion.fuse(List.of(), 0, 10))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
