package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CitationCoverageTest {

    private final CitationCoverage coverage = new CitationCoverage();

    @ParameterizedTest
    @ValueSource(strings = {
            "RBAC uses Roles [1]. RoleBindings grant them [2].",
            "RBAC uses Roles [1][2]. RoleBindings grant them [2]!",
            "RBAC uses Roles. [1] RoleBindings grant them. [2]",
            "Use seccomp filters, e.g. to block syscalls [1]. Tools such as Falco, etc. help too [2].",
            "Run `kubectl rollout undo deployment/frontend` [1].",
            "Erasure coding uses 6+4 fragments, i.e. 10 in total [1].",
            "You can use the following commands:\n- `kubectl cordon my-node` marks it unschedulable [1]\n- `kubectl drain my-node` evicts pods [1]",
            "The phases are:\n1. Develop [1]\n2. Distribute [1]",
            "Roll back with [1]:\n```\nkubectl rollout undo deployment/frontend\n```\nThis restores the previous revision [1].",
    })
    void fullyCitedAnswersHaveNoUncitedSentences(String answer) {
        assertThat(coverage.uncitedSentences(answer)).isEmpty();
    }

    @Test
    void reportsEverySentenceWithoutMarker() {
        assertThat(coverage.uncitedSentences(
                "RBAC uses Roles [1]. It was invented in 1992. RoleBindings grant them [2]. Admins love it!"))
                .containsExactly("It was invented in 1992.", "Admins love it!");
    }

    @Test
    void uncitedListItemIsReported() {
        assertThat(coverage.uncitedSentences("Steps:\n- cordon the node [1]\n- reboot the machine"))
                .containsExactly("reboot the machine");
    }

    @Test
    void answerWithoutAnyMarkerIsFullyUncited() {
        assertThat(coverage.uncitedSentences("Kubernetes orchestrates containers.")).hasSize(1);
    }

    @Test
    void blankAnswerHasNothingToCheck() {
        assertThat(coverage.uncitedSentences("  ")).isEmpty();
        assertThat(coverage.uncitedSentences(null)).isEmpty();
    }

    @Test
    void adversarialInputIsProcessedQuickly() {
        String hostile = "[1]".repeat(3000) + " e.g.".repeat(1000) + "- 1. ".repeat(500) + ". ".repeat(2000);

        assertTimeoutPreemptively(Duration.ofMillis(300), () -> coverage.uncitedSentences(hostile));
    }
}
