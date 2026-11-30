package com.edupulse.retrievalpre.fusion;

import static com.edupulse.retrievalpre.fusion.RrfFusionTest.doc;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import com.edupulse.retrievalpre.filter.ValidatedFilter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;

class MultiQueryRetrieverTest {

    private final VectorStore vectorStore = mock(VectorStore.class);
    private final MultiQueryRetriever retriever = new MultiQueryRetriever(vectorStore, 20, 5, 60);
    private final Filter.Expression latestOnly = ValidatedFilter.defaultFilter().toExpression();

    // ---------- Success flows ----------

    @Test
    void searchesEveryQueryWithTheFilterAndFusesResults() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(inv -> {
            SearchRequest r = inv.getArgument(0);
            return r.getQuery().equals("q1")
                    ? List.of(doc("a", 0.9), doc("b", 0.8))
                    : List.of(doc("b", 0.7), doc("c", 0.6));
        });

        List<RrfFusion.FusedDocument> fused = retriever.retrieve(List.of("q1", "q2"), latestOnly);

        assertThat(fused).extracting(f -> f.document().getId()).containsExactly("b", "a", "c");

        ArgumentCaptor<SearchRequest> captor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(vectorStore, times(2)).similaritySearch(captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.getTopK()).isEqualTo(20);
            assertThat(r.getFilterExpression()).isEqualTo(latestOnly);
        });
    }

    @Test
    void fusedResultIsLimitedToFusedTopN() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(
                doc("a", 1), doc("b", 1), doc("c", 1), doc("d", 1), doc("e", 1), doc("f", 1), doc("g", 1)));

        assertThat(retriever.retrieve(List.of("q"), latestOnly)).hasSize(5);
    }

    // ---------- Failure flows ----------

    @Test
    void oneFailingQueryIsSkipped() {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenAnswer(inv -> {
            SearchRequest r = inv.getArgument(0);
            if (r.getQuery().equals("bad")) {
                throw new IllegalStateException("embedding API down");
            }
            return List.of(doc("a", 0.9));
        });

        assertThat(retriever.retrieve(List.of("good", "bad"), latestOnly))
                .extracting(f -> f.document().getId()).containsExactly("a");
    }

    @Test
    void allQueriesFailingThrowsVectorSearchException() {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new IllegalStateException("db down"));

        assertThatThrownBy(() -> retriever.retrieve(List.of("q1", "q2"), latestOnly))
                .isInstanceOf(VectorSearchException.class);
    }

    @Test
    void invalidSettingsAreRejected() {
        assertThatThrownBy(() -> new MultiQueryRetriever(vectorStore, 0, 5, 60))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
