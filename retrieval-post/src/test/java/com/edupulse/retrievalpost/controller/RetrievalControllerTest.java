package com.edupulse.retrievalpost.controller;

import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.edupulse.retrievalpost.answer.AnswerGenerationException;
import com.edupulse.retrievalpost.answer.AnswerGenerator;
import com.edupulse.retrievalpost.answer.AnswerResult;
import com.edupulse.retrievalpost.answer.AnswerService;
import com.edupulse.retrievalpost.answer.Citation;
import com.edupulse.retrievalpost.answer.RefusalReason;
import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.answer.RelevanceGate.ScoreType;
import com.edupulse.retrievalpost.exception.CandidateRetrievalException;
import com.edupulse.retrievalpost.exception.GlobalExceptionHandler;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import com.edupulse.retrievalpost.pipeline.PipelineResult;
import com.edupulse.retrievalpost.pipeline.RetrievalPipeline;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.rerank.RerankFallbackReason;
import com.edupulse.retrievalpost.rerank.RerankResult;
import com.edupulse.retrievalpost.retrieval.CandidateSource;
import com.edupulse.retrievalpost.retrieval.RetrievalInfo;
import com.edupulse.retrievalpost.stitch.StitchedContext;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class RetrievalControllerTest {

    private static final RankedChunk HIT =
            new RankedChunk(1, "a", "k8s-arch", 1, "k8s-arch.pdf", 3, 12, "pod text", 0.80, 0.93);

    private static final StitchedContext CONTEXT = new StitchedContext(
            List.of(new StitchedPassage(1, "k8s", 1, "k8s.pdf", List.of(2, 3), List.of(4, 5, 6), List.of(5),
                    0.9, 0.8, 900, "stitched text")),
            900, 2500, 0, true);

    private RetrievalPipeline pipeline;
    private AnswerService answerService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        pipeline = mock(RetrievalPipeline.class);
        answerService = mock(AnswerService.class);
        AnswerGenerator generator = mock(AnswerGenerator.class);
        when(generator.modelName()).thenReturn("gemini-3.5-flash-lite");
        mockMvc = MockMvcBuilders
                .standaloneSetup(new RetrievalController(pipeline, answerService, generator))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    void rerankReturnsChunksWithCitationMetadataAndScores() throws Exception {
        when(pipeline.rerank("What is a Pod?", Map.of())).thenReturn(new PipelineResult("What is a Pod?", 20,
                new RerankResult(List.of(HIT), true, null, "rerank-v3.5", 120), null));

        mockMvc.perform(post("/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"  What is a Pod?  \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.query").value("What is a Pod?"))
                .andExpect(jsonPath("$.reranked").value(true))
                .andExpect(jsonPath("$.fallbackReason").doesNotExist())
                .andExpect(jsonPath("$.model").value("rerank-v3.5"))
                .andExpect(jsonPath("$.candidates").value(20))
                .andExpect(jsonPath("$.results.length()").value(1))
                .andExpect(jsonPath("$.results[0].rank").value(1))
                .andExpect(jsonPath("$.results[0].docId").value("k8s-arch"))
                .andExpect(jsonPath("$.results[0].source").value("k8s-arch.pdf"))
                .andExpect(jsonPath("$.results[0].page").value(3))
                .andExpect(jsonPath("$.results[0].chunkIndex").value(12))
                .andExpect(jsonPath("$.results[0].vectorScore").value(0.80))
                .andExpect(jsonPath("$.results[0].rerankScore").value(0.93));
    }

    @Test
    void rerankReportsFallbackReason() throws Exception {
        RankedChunk fallbackHit = new RankedChunk(1, "a", "d", 1, "d.pdf", 1, 0, "t", 0.7, null);
        when(pipeline.rerank(anyString(), anyMap())).thenReturn(new PipelineResult("q", 20,
                new RerankResult(List.of(fallbackHit), false, RerankFallbackReason.MISSING_API_KEY, "rerank-v3.5", 2),
                null));

        mockMvc.perform(post("/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"q\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reranked").value(false))
                .andExpect(jsonPath("$.fallbackReason").value("MISSING_API_KEY"))
                .andExpect(jsonPath("$.results[0].rerankScore").doesNotExist());
    }

    @Test
    void contextReturnsStitchedPassagesWithBudgetInfo() throws Exception {
        StitchedContext context = new StitchedContext(
                List.of(new StitchedPassage(1, "k8s", 1, "k8s.pdf", List.of(2, 3), List.of(4, 5, 6), List.of(5),
                        0.9, 0.8, 900, "stitched text")),
                900, 2500, 0, true);
        when(pipeline.context("What is a Pod?", Map.of())).thenReturn(new PipelineResult("What is a Pod?", 20,
                new RerankResult(List.of(HIT), true, null, "rerank-v3.5", 100), context));

        mockMvc.perform(post("/context")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What is a Pod?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reranked").value(true))
                .andExpect(jsonPath("$.candidates").value(20))
                .andExpect(jsonPath("$.tokenBudget").value(2500))
                .andExpect(jsonPath("$.totalTokens").value(900))
                .andExpect(jsonPath("$.droppedHits").value(0))
                .andExpect(jsonPath("$.neighborsAvailable").value(true))
                .andExpect(jsonPath("$.passages[0].chunkIndexes.length()").value(3))
                .andExpect(jsonPath("$.passages[0].anchorChunkIndexes[0]").value(5))
                .andExpect(jsonPath("$.passages[0].pages[1]").value(3))
                .andExpect(jsonPath("$.passages[0].text").value("stitched text"));
    }

    @Test
    void answerReturnsCitedAnswerWithRelevanceAndContextSummary() throws Exception {
        PipelineResult retrieved = new PipelineResult("What is a Pod?", 20,
                new RerankResult(List.of(HIT), true, null, "rerank-v3.5", 100), CONTEXT);
        Citation citation = new Citation(1, "k8s", 1, "k8s.pdf", 2, 5, List.of(2, 3), List.of(4, 5, 6));
        when(answerService.answer("What is a Pod?", Map.of())).thenReturn(new AnswerResult("What is a Pod?",
                "A Pod is the smallest deployable unit [1].", false, null, List.of(citation),
                new Relevance(0.9, ScoreType.RERANK, 0.30, true), retrieved, true, 640));

        mockMvc.perform(post("/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What is a Pod?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("A Pod is the smallest deployable unit [1]."))
                .andExpect(jsonPath("$.refused").value(false))
                .andExpect(jsonPath("$.refusalReason").doesNotExist())
                .andExpect(jsonPath("$.citations[0].id").value(1))
                .andExpect(jsonPath("$.citations[0].source").value("k8s.pdf"))
                .andExpect(jsonPath("$.citations[0].page").value(2))
                .andExpect(jsonPath("$.citations[0].chunkIndex").value(5))
                .andExpect(jsonPath("$.citations[0].chunkIndexes.length()").value(3))
                .andExpect(jsonPath("$.relevance.scoreType").value("RERANK"))
                .andExpect(jsonPath("$.relevance.threshold").value(0.30))
                .andExpect(jsonPath("$.llmCalled").value(true))
                .andExpect(jsonPath("$.llmModel").value("gemini-3.5-flash-lite"))
                .andExpect(jsonPath("$.passages").value(1))
                .andExpect(jsonPath("$.contextTokens").value(900))
                .andExpect(jsonPath("$.tokenBudget").value(2500));
    }

    @Test
    void answerReturnsExactRefusalString() throws Exception {
        PipelineResult retrieved = new PipelineResult("cookie recipe", 20,
                new RerankResult(List.of(HIT), true, null, "rerank-v3.5", 100), CONTEXT);
        when(answerService.answer(anyString(), anyMap())).thenReturn(new AnswerResult("cookie recipe", "I don’t know.",
                true, RefusalReason.BELOW_THRESHOLD, List.of(),
                new Relevance(0.04, ScoreType.RERANK, 0.30, false), retrieved, false, 300));

        mockMvc.perform(post("/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"cookie recipe\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.answer").value("I don’t know."))
                .andExpect(jsonPath("$.refused").value(true))
                .andExpect(jsonPath("$.refusalReason").value("BELOW_THRESHOLD"))
                .andExpect(jsonPath("$.citations.length()").value(0))
                .andExpect(jsonPath("$.llmCalled").value(false));
    }

    @Test
    void returns503WhenAnswerGenerationFails() throws Exception {
        when(answerService.answer(anyString(), anyMap())).thenThrow(new AnswerGenerationException("boom"));

        mockMvc.perform(post("/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What is a Pod?\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Answer generation is temporarily unavailable"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/rerank", "/context", "/answer"})
    void rejectsBlankQueryWith400(String path) throws Exception {
        mockMvc.perform(post(path)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("query must not be blank"));

        verifyNoInteractions(pipeline, answerService);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"query\":", "not json"})
    void rejectsMissingQueryOrMalformedJsonWith400(String body) throws Exception {
        mockMvc.perform(post("/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(pipeline, answerService);
    }

    @Test
    void rejectsTooLongQueryWith400() throws Exception {
        String longQuery = "k".repeat(QueryValidator.MAX_QUERY_LENGTH + 1);

        mockMvc.perform(post("/context")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"" + longQuery + "\"}"))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(pipeline, answerService);
    }

    @Test
    void returns503WhenVectorSearchFails() throws Exception {
        when(pipeline.context(anyString(), anyMap()))
                .thenThrow(new CandidateRetrievalException("Vector search failed", new IllegalStateException()));

        mockMvc.perform(post("/context")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What is a Pod?\"}"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Candidate retrieval is temporarily unavailable"));
    }

    @Test
    void answerForwardsFiltersAndReportsTheCandidateSource() throws Exception {
        RetrievalInfo retrieval = new RetrievalInfo(CandidateSource.RETRIEVAL_PRE, null,
                "roll back K8s (Kubernetes) deployments", List.of("roll back K8s (Kubernetes) deployments", "undo"),
                false);
        PipelineResult retrieved = new PipelineResult("roll back K8s deployments", 20,
                new RerankResult(List.of(HIT), true, null, "rerank-v3.5", 100), CONTEXT, retrieval);
        when(answerService.answer("roll back K8s deployments", Map.of("doc_id", "kubectl-quick-reference")))
                .thenReturn(new AnswerResult("roll back K8s deployments", "Use kubectl rollout undo [1].", false, null,
                        List.of(), new Relevance(0.9, ScoreType.RERANK, 0.30, true), retrieved, true, 900));

        mockMvc.perform(post("/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"roll back K8s deployments\","
                                + "\"filters\":{\"doc_id\":\"kubectl-quick-reference\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.retrieval.source").value("RETRIEVAL_PRE"))
                .andExpect(jsonPath("$.retrieval.expandedQuery").value("roll back K8s (Kubernetes) deployments"))
                .andExpect(jsonPath("$.retrieval.retrievalQueries.length()").value(2))
                .andExpect(jsonPath("$.retrieval.multiQueryFallback").value(false));
    }

    @Test
    void rejectsBlankFilterValuesWith400() throws Exception {
        mockMvc.perform(post("/answer")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"What is a Pod?\",\"filters\":{\"doc_id\":\" \"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("filters must not contain blank field names or values"));

        verifyNoInteractions(pipeline, answerService);
    }

    @Test
    void filtersRejectedByRetrievalPreAre400() throws Exception {
        when(pipeline.rerank(anyString(), anyMap()))
                .thenThrow(new InvalidQueryException("Unknown filter field: password"));

        mockMvc.perform(post("/rerank")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"q\",\"filters\":{\"password\":\"x\"}}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown filter field: password"));
    }
}
