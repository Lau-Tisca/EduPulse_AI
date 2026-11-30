package com.edupulse.retrievalpre.multiquery;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class MultiQueryExpanderTest {

    private static final String QUERY = "how does HPA scale pods";

    // ---------- Success flows ----------

    @Test
    void returnsTheGeneratedVariants() {
        MultiQueryExpander expander = new MultiQueryExpander(
                (q, n) -> List.of("HPA scaling of pods", "horizontal pod autoscaler behaviour", "autoscale pods with HPA"),
                3, 1500);

        MultiQueryExpander.Expansion result = expander.expand(QUERY);

        assertThat(result.fallback()).isFalse();
        assertThat(result.variants()).containsExactly(
                "HPA scaling of pods", "horizontal pod autoscaler behaviour", "autoscale pods with HPA");
    }

    @Test
    void cleansNumberingQuotesBlanksAndDuplicates() {
        MultiQueryExpander expander = new MultiQueryExpander(
                (q, n) -> List.of("1. HPA scaling", "", "2) \"pod autoscaling\"", "- HPA scaling", QUERY, "* scale out"),
                3, 1500);

        assertThat(expander.expand(QUERY).variants())
                .containsExactly("HPA scaling", "pod autoscaling", "scale out");
    }

    @Test
    void keepsAtMostTheConfiguredNumberOfVariants() {
        MultiQueryExpander expander = new MultiQueryExpander(
                (q, n) -> List.of("a", "b", "c", "d", "e"), 3, 1500);

        assertThat(expander.expand(QUERY).variants()).hasSize(3);
    }

    @Test
    void asksTheGeneratorForTheConfiguredCount() {
        int[] asked = new int[1];
        new MultiQueryExpander((q, n) -> {
            asked[0] = n;
            return List.of("x");
        }, 3, 1500).expand(QUERY);

        assertThat(asked[0]).isEqualTo(3);
    }

    // ---------- Failure / fallback flows ----------

    @Test
    void timeoutFallsBackToTheSingleQuery() {
        MultiQueryExpander expander = new MultiQueryExpander((q, n) -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return List.of("too late");
        }, 3, 100);

        long start = System.nanoTime();
        MultiQueryExpander.Expansion result = expander.expand(QUERY);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(result.fallback()).isTrue();
        assertThat(result.variants()).containsExactly(QUERY);
        assertThat(elapsedMs).isLessThan(1000);
    }

    @Test
    void llmErrorFallsBackToTheSingleQuery() {
        MultiQueryExpander expander = new MultiQueryExpander(
                (q, n) -> { throw new IllegalStateException("429 quota exceeded"); }, 3, 1500);

        MultiQueryExpander.Expansion result = expander.expand(QUERY);

        assertThat(result.fallback()).isTrue();
        assertThat(result.variants()).containsExactly(QUERY);
    }

    @Test
    void emptyOrUselessAnswerFallsBack() {
        assertThat(new MultiQueryExpander((q, n) -> List.of(), 3, 1500).expand(QUERY).fallback()).isTrue();
        assertThat(new MultiQueryExpander((q, n) -> null, 3, 1500).expand(QUERY).fallback()).isTrue();
        assertThat(new MultiQueryExpander((q, n) -> List.of("  ", QUERY.toUpperCase()), 3, 1500)
                .expand(QUERY).fallback()).isTrue();
    }

    @Test
    void zeroVariantsDisablesTheLlmCall() {
        MultiQueryExpander expander = new MultiQueryExpander(
                (q, n) -> { throw new AssertionError("must not be called"); }, 0, 1500);

        assertThat(expander.expand(QUERY).variants()).containsExactly(QUERY);
    }
}
