package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class CitationExtractorTest {

    private final CitationExtractor extractor = new CitationExtractor();

    @Test
    void collectsDistinctValidIdsInOrderOfFirstAppearance() {
        CitationExtractor.Extraction result = extractor.extract(
                "RBAC uses Roles [2]. RoleBindings grant them [1][2]. Pods run containers [3].", 3);

        assertThat(result.citedIds()).containsExactly(2, 1, 3);
        assertThat(result.invalidMarkers()).isZero();
        assertThat(result.text()).isEqualTo("RBAC uses Roles [2]. RoleBindings grant them [1][2]. Pods run containers [3].");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "Pods share a network [1, 2].|Pods share a network [1][2].",
            "Pods share a network [1,2].|Pods share a network [1][2].",
            "Pods share a network [2 ,1].|Pods share a network [2][1].",
    })
    void normalizesGroupedMarkers(String input, String expected) {
        assertThat(extractor.extract(input, 2).text()).isEqualTo(expected);
    }

    @Test
    void removesMarkersThatPointToNoSource() {
        CitationExtractor.Extraction result = extractor.extract("Etcd stores state [7]. Pods [1, 9] run.", 2);

        assertThat(result.citedIds()).containsExactly(1);
        assertThat(result.invalidMarkers()).isEqualTo(2);
        assertThat(result.text()).isEqualTo("Etcd stores state. Pods [1] run.");
    }

    @Test
    void zeroIsNotAValidSourceId() {
        CitationExtractor.Extraction result = extractor.extract("Something [0].", 3);

        assertThat(result.citedIds()).isEmpty();
        assertThat(result.invalidMarkers()).isEqualTo(1);
    }

    @Test
    void answerWithoutMarkersHasNoCitations() {
        CitationExtractor.Extraction result = extractor.extract("Kubernetes orchestrates containers.", 3);

        assertThat(result.citedIds()).isEmpty();
        assertThat(result.text()).isEqualTo("Kubernetes orchestrates containers.");
    }

    @Test
    void ignoresNonCitationBrackets() {
        CitationExtractor.Extraction result = extractor.extract("Use kubectl get pods [-o wide] [2].", 2);

        assertThat(result.citedIds()).containsExactly(2);
        assertThat(result.text()).isEqualTo("Use kubectl get pods [-o wide] [2].");
    }

    @Test
    void blankAnswerYieldsEmptyExtraction() {
        assertThat(extractor.extract("  ", 3).citedIds()).isEmpty();
        assertThat(extractor.extract(null, 3).text()).isEmpty();
    }

    @Test
    void adversarialInputIsProcessedQuickly() {
        String hostile = "[1" + ", 1".repeat(5000) + "x ".repeat(2000) + "[" + "1,".repeat(4000);

        assertTimeoutPreemptively(Duration.ofMillis(200), () -> extractor.extract(hostile, 3));
    }
}
