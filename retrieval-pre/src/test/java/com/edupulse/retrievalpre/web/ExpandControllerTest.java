package com.edupulse.retrievalpre.web;

import static com.edupulse.retrievalpre.fusion.RrfFusionTest.doc;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;

import com.edupulse.retrievalpre.acronym.AcronymExpander;
import com.edupulse.retrievalpre.filter.FilterParser;
import com.edupulse.retrievalpre.fusion.MultiQueryRetriever;
import com.edupulse.retrievalpre.multiquery.MultiQueryExpander;
import com.edupulse.retrievalpre.multiquery.QueryVariantGenerator;
import com.edupulse.retrievalpre.normalize.QueryNormalizer;
import com.edupulse.retrievalpre.pipeline.PreRetrievalService;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * End-to-end test of POST /query/expand with the real pipeline; only Gemini and pgvector are faked.
 */
class ExpandControllerTest {

    private final VectorStore vectorStore = mock(VectorStore.class);

    private MockMvc mvc(QueryVariantGenerator generator) {
        PreRetrievalService service = new PreRetrievalService(
                new FilterParser(),
                new QueryNormalizer(),
                new AcronymExpander(new DefaultResourceLoader(), "classpath:acronyms.yml"),
                new MultiQueryExpander(generator, 3, 1500),
                new MultiQueryRetriever(vectorStore, 20, 20, 60));
        return MockMvcBuilders.standaloneSetup(new ExpandController(service))
                .setControllerAdvice(new FilterExceptionHandler())
                .build();
    }

    private static final QueryVariantGenerator THREE_VARIANTS =
            (q, n) -> List.of("variant one", "variant two", "variant three");

    // ---------- Success flows ----------

    @Test
    void runsTheWholePipeline() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class)))
                .thenReturn(List.of(doc("a", 0.9), doc("b", 0.8)));

        mvc(THREE_VARIANTS).perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"query": "Hi, can you please explain how K8s HPA and RBAC work?",
                                 "filters": {"is_latest": "true"}}"""))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.normalized").value("how K8s HPA and RBAC work"))
                .andExpect(jsonPath("$.expandedQuery").value(containsString("K8s (Kubernetes)")))
                .andExpect(jsonPath("$.expandedQuery").value(containsString("HorizontalPodAutoscaler")))
                .andExpect(jsonPath("$.expandedQuery").value(containsString("Role-Based Access Control")))
                .andExpect(jsonPath("$.variants", hasSize(3)))
                .andExpect(jsonPath("$.multiQueryFallback").value(false))
                .andExpect(jsonPath("$.retrievalQueries", hasSize(4)))
                .andExpect(jsonPath("$.isLatestDefaultApplied").value(false))
                .andExpect(jsonPath("$.results", hasSize(2)))
                .andExpect(jsonPath("$.results[0].id").value("a"))
                .andExpect(jsonPath("$.results[0].matchedQueries").value(4))
                .andExpect(jsonPath("$.results[0].metadata.doc_id").value("d"));
    }

    @Test
    void llmFailureStillReturnsResultsWithFallback() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc("a", 0.9)));

        mvc((q, n) -> { throw new IllegalStateException("LLM down"); })
                .perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"what is a pod\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.multiQueryFallback").value(true))
                .andExpect(jsonPath("$.variants", hasSize(1)))
                .andExpect(jsonPath("$.retrievalQueries", hasSize(1)))
                .andExpect(jsonPath("$.isLatestDefaultApplied").value(true))
                .andExpect(jsonPath("$.results", hasSize(1)));
    }

    @Test
    void leadingSpacesDoNotCutTheQuery() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenReturn(List.of(doc("a", 0.9)));
        String text = "b".repeat(1000);

        mvc(THREE_VARIANTS).perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"" + " ".repeat(600) + text + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.normalized").value(text));
    }

    // ---------- Failure flows ----------

    @Test
    void blankQueryReturns400() throws Exception {
        mvc(THREE_VARIANTS).perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("query must not be blank"));
        verify(vectorStore, never()).similaritySearch(any(SearchRequest.class));
    }

    @Test
    void missingBodyReturns400() throws Exception {
        mvc(THREE_VARIANTS).perform(post("/query/expand").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest());
    }

    @Test
    void invalidFilterReturns400BeforeAnySearch() throws Exception {
        mvc(THREE_VARIANTS).perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"what is a pod\", \"filters\": {\"password\": \"x\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validFields").isArray());
        verify(vectorStore, never()).similaritySearch(any(SearchRequest.class));
    }

    @Test
    void vectorStoreDownReturns503() throws Exception {
        when(vectorStore.similaritySearch(any(SearchRequest.class))).thenThrow(new IllegalStateException("db down"));

        mvc(THREE_VARIANTS).perform(post("/query/expand")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\": \"what is a pod\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));
    }
}
