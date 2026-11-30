package com.edupulse.retrievalpost.retrieval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.edupulse.retrievalpost.config.RetrievalPostProperties;
import com.edupulse.retrievalpost.config.RetrievalPreProperties;
import com.edupulse.retrievalpost.exception.CandidateRetrievalException;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

/** Candidate source selection: retrieval-pre first, direct vector search as fallback. */
class CandidateRetrieverPreTest {

    private static final RetrievalPostProperties PROPERTIES = new RetrievalPostProperties(
            new RetrievalPostProperties.Rerank(20, 5, "", "rerank-v3.5", 3000), 2500, 0.65, 0.30, null);
    private static final Map<String, String> FILTERS = Map.of("doc_id", "kubectl-quick-reference");

    private VectorStore vectorStore;
    private RetrievalPreClient preClient;
    private CandidateRetriever retriever;

    @BeforeEach
    void setUp() {
        vectorStore = mock(VectorStore.class);
        preClient = mock(RetrievalPreClient.class);
        retriever = new CandidateRetriever(vectorStore, preClient, PROPERTIES, RetrievalPreProperties.defaults());
    }

    private static RetrievalPreClient.ExpandResponse expanded(RetrievalPreClient.Candidate... candidates) {
        return new RetrievalPreClient.ExpandResponse("roll back K8s (Kubernetes) deployments",
                List.of("undo a rollout"), false,
                List.of("roll back K8s (Kubernetes) deployments", "undo a rollout"), List.of(candidates));
    }

    private static RetrievalPreClient.Candidate candidate(String id, double vectorScore) {
        return new RetrievalPreClient.Candidate(id, "text " + id,
                Map.of("doc_id", "kubectl-quick-reference", "page", 7, "chunk_index", 10), 0.03, vectorScore, 2);
    }

    @Test
    void usesRetrievalPreCandidatesInRrfOrderWithCosineScores() {
        when(preClient.expand("roll back K8s deployments", FILTERS))
                .thenReturn(expanded(candidate("c1", 0.71), candidate("c2", 0.83)));

        CandidateSet set = retriever.retrieve("roll back K8s deployments", FILTERS);

        assertThat(set.source()).isEqualTo(CandidateSource.RETRIEVAL_PRE);
        assertThat(set.fallbackReason()).isNull();
        assertThat(set.expandedQuery()).contains("K8s (Kubernetes)");
        assertThat(set.retrievalQueries()).hasSize(2);
        assertThat(set.multiQueryFallback()).isFalse();
        // RRF order is kept even though c2 has the higher cosine score
        assertThat(set.documents()).extracting(Document::getId).containsExactly("c1", "c2");
        assertThat(set.documents().getFirst().getScore()).isEqualTo(0.71);
        assertThat(set.documents().getFirst().getMetadata()).containsEntry("page", 7);
        verifyNoInteractions(vectorStore);
    }

    @Test
    void unavailableRetrievalPreWithoutFiltersFallsBackToVectorSearch() {
        when(preClient.expand(anyString(), anyMap()))
                .thenThrow(new RetrievalPreUnavailableException("No retrieval-pre instance registered"));
        List<Document> vector = List.of(Document.builder().id("v1").text("pod").score(0.8).build());
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(vector);

        CandidateSet set = retriever.retrieve("What is a Pod?", Map.of());

        assertThat(set.source()).isEqualTo(CandidateSource.VECTOR_SEARCH);
        // a stable code, never the internal error text (it can contain instance addresses)
        assertThat(set.fallbackReason()).isEqualTo(CandidateRetriever.RETRIEVAL_PRE_UNAVAILABLE);
        assertThat(set.documents()).isEqualTo(vector);
    }

    @Test
    void unavailableRetrievalPreWithFiltersFailsInsteadOfIgnoringThem() {
        when(preClient.expand(anyString(), anyMap())).thenThrow(new RetrievalPreUnavailableException("timeout"));

        assertThatThrownBy(() -> retriever.retrieve("q", FILTERS))
                .isInstanceOf(CandidateRetrievalException.class)
                .hasMessageContaining("filters cannot be applied");
        verifyNoInteractions(vectorStore);
    }

    @Test
    void rejectedFiltersBecomeBadRequest() {
        when(preClient.expand(anyString(), anyMap()))
                .thenThrow(new RetrievalPreRejectedException("Unknown filter field: password"));

        assertThatThrownBy(() -> retriever.retrieve("q", Map.of("password", "x")))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessage("Unknown filter field: password");
        verifyNoInteractions(vectorStore);
    }

    @Test
    void disabledRetrievalPreSearchesVectorsAndRejectsFilters() {
        CandidateRetriever disabled = new CandidateRetriever(vectorStore, preClient, PROPERTIES,
                new RetrievalPreProperties(false, null, null, 0));
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of());

        CandidateSet set = disabled.retrieve("q", null);

        assertThat(set.source()).isEqualTo(CandidateSource.VECTOR_SEARCH);
        assertThat(set.fallbackReason()).isNull();
        verify(vectorStore).similaritySearch(any(SearchRequest.class));
        assertThatThrownBy(() -> disabled.retrieve("q", FILTERS)).isInstanceOf(InvalidQueryException.class);
        verifyNoInteractions(preClient);
    }

    @Test
    void candidatesWithoutIdOrTextAreSkippedAndNullMetadataValuesDropped() {
        Map<String, Object> metadata = new HashMap<>();
        metadata.put("doc_id", "d");
        metadata.put("source", null);

        List<Document> documents = CandidateRetriever.toDocuments(List.of(
                new RetrievalPreClient.Candidate("ok", "text", metadata, 0.03, 0.7, 1),
                new RetrievalPreClient.Candidate(" ", "text", Map.of(), 0.02, 0.6, 1),
                new RetrievalPreClient.Candidate("no-text", null, Map.of(), 0.01, 0.5, 1)));

        assertThat(documents).extracting(Document::getId).containsExactly("ok");
        assertThat(documents.getFirst().getMetadata()).containsOnlyKeys("doc_id");
    }

    @Test
    void maxScoreIsTheHighestCosineScoreNotTheFirstInRrfOrder() {
        List<Document> rrfOrdered = List.of(
                Document.builder().id("a").text("t").score(0.61).build(),
                Document.builder().id("b").text("t").build(),
                Document.builder().id("c").text("t").score(0.84).build());

        assertThat(CandidateRetriever.maxScore(rrfOrdered)).isEqualTo(0.84);
    }

    @Test
    void maxScoreIsNullWhenNoDocumentHasAScore() {
        assertThat(CandidateRetriever.maxScore(List.of())).isNull();
        assertThat(CandidateRetriever.maxScore(List.of(Document.builder().id("a").text("t").build()))).isNull();
    }
}
