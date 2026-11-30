package com.edupulse.retrievalpost.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

class GoldenSetLoaderTest {

    private static GoldenSet load(String location) {
        return new GoldenSetLoader(new DefaultResourceLoader(), location).load();
    }

    @Test
    void loadsTheRealGoldenSet() {
        GoldenSet goldenSet = load("classpath:eval/golden-set.json");

        assertThat(goldenSet.questions()).hasSizeGreaterThanOrEqualTo(35);
        assertThat(goldenSet.questions().stream().filter(q -> !q.inScope()).count()).isGreaterThanOrEqualTo(10);
        GoldenSet.Question first = goldenSet.questions().getFirst();
        assertThat(first.id()).isEqualTo("kubectl-001");
        assertThat(first.relevant()).extracting(GoldenSet.Relevant::docId).containsExactly("kubectl-quick-reference");
        assertThat(first.expectedTopics()).isNotEmpty();
    }

    @Test
    void loadsOutOfScopeQuestionsWithCategoryAndExpectedAnswer() {
        GoldenSet goldenSet = load("classpath:eval/test-golden-set.json");

        assertThat(goldenSet.version()).isEqualTo(7);
        GoldenSet.Question oos = goldenSet.questions().getLast();
        assertThat(oos.inScope()).isFalse();
        assertThat(oos.category()).isEqualTo("general");
        assertThat(oos.expectedAnswer()).isEqualTo("I don’t know.");
        assertThat(oos.relevant()).isEmpty();
    }

    @Test
    void missingResourceFails() {
        assertThatThrownBy(() -> load("classpath:eval/does-not-exist.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("not found");
    }

    @Test
    void malformedJsonFails() {
        assertThatThrownBy(() -> load("classpath:eval/malformed-golden-set.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("not valid JSON");
    }

    @Test
    void inScopeQuestionWithoutRelevantPagesFails() {
        assertThatThrownBy(() -> load("classpath:eval/no-relevant-golden-set.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("in-001");
    }

    @Test
    void everyRelevanceLabelMustHaveADocIdAndPositivePages() {
        assertThatThrownBy(() -> load("classpath:eval/invalid-label-golden-set.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("invalid relevance label")
                .hasMessageContaining("in-001");
        assertThatThrownBy(() -> load("classpath:eval/non-positive-page-golden-set.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("in-002");
    }

    @Test
    void duplicateIdsFail() {
        assertThatThrownBy(() -> load("classpath:eval/duplicate-id-golden-set.json"))
                .isInstanceOf(GoldenSetException.class)
                .hasMessageContaining("Duplicate");
    }
}
