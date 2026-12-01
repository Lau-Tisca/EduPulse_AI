package com.edupulse.retrievalpost.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.edupulse.retrievalpost.eval.EvaluationInProgressException;
import com.edupulse.retrievalpost.eval.EvaluationReport;
import com.edupulse.retrievalpost.eval.EvaluationService;
import com.edupulse.retrievalpost.eval.GoldenSetException;
import com.edupulse.retrievalpost.eval.QuestionResult;
import com.edupulse.retrievalpost.exception.GlobalExceptionHandler;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import com.edupulse.retrievalpost.retrieval.CandidateSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class EvaluationControllerTest {

    private EvaluationService evaluationService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        evaluationService = mock(EvaluationService.class);
        mockMvc = MockMvcBuilders
                .standaloneSetup(new EvaluationController(evaluationService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static EvaluationReport report() {
        Map<String, EvaluationReport.Gate> gates = new LinkedHashMap<>();
        gates.put("recallAt5", new EvaluationReport.Gate(0.80, 0.96, true));
        gates.put("mrr", new EvaluationReport.Gate(0.70, 0.91, true));
        gates.put("faithfulness", new EvaluationReport.Gate(0.90, 0.95, true));
        QuestionResult question = new QuestionResult("kubectl-001", true, null, "Use kubectl rollout undo [1].",
                false, null, true, 1.0, 1.0, 1, 1.0, 2, List.of(), 0.67, true, 0.91, 0.76,
                CandidateSource.RETRIEVAL_PRE, 1200, null, null);
        Map<String, EvaluationReport.ScoreSeparation> separation = new LinkedHashMap<>();
        separation.put("rerank", new EvaluationReport.ScoreSeparation(0.5, 0.15, 0.35, 28, 10));
        separation.put("vector", new EvaluationReport.ScoreSeparation(0.6, 0.47, 0.13, 28, 10));
        return new EvaluationReport("classpath:eval/golden-set.json", 1, "2026-11-30T12:00:00Z", 95000,
                38, 28, 10, 0, 0, 0, 0.96, 1.0, 0.91, 0.95, 28, 0, 1.0, 1.0, 0.8, separation, gates, true,
                List.of(question));
    }

    @Test
    void runsTheWholeGoldenSetWithoutABody() throws Exception {
        when(evaluationService.run(isNull())).thenReturn(report());

        mockMvc.perform(post("/eval/run"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalQuestions").value(38))
                .andExpect(jsonPath("$.recallAt5").value(0.96))
                .andExpect(jsonPath("$.mrr").value(0.91))
                .andExpect(jsonPath("$.faithfulness").value(0.95))
                .andExpect(jsonPath("$.gates.recallAt5.target").value(0.80))
                .andExpect(jsonPath("$.gates.faithfulness.passed").value(true))
                .andExpect(jsonPath("$.passed").value(true))
                .andExpect(jsonPath("$.questions[0].id").value("kubectl-001"))
                .andExpect(jsonPath("$.questions[0].firstRelevantRank").value(1))
                .andExpect(jsonPath("$.questions[0].candidateSource").value("RETRIEVAL_PRE"))
                .andExpect(jsonPath("$.questions[0].bestRerankScore").value(0.91))
                .andExpect(jsonPath("$.scoreSeparation.rerank.margin").value(0.35))
                .andExpect(jsonPath("$.scoreSeparation.vector.outOfScopeMax").value(0.47))
                .andExpect(jsonPath("$.vectorSearchCandidates").value(0));
    }

    @Test
    void runsTheRequestedQuestionIds() throws Exception {
        when(evaluationService.run(List.of("kubectl-001", "oos-001"))).thenReturn(report());

        mockMvc.perform(post("/eval/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"questionIds\":[\"kubectl-001\",\"oos-001\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.passed").value(true));
    }

    @Test
    void unknownQuestionIdIsBadRequest() throws Exception {
        when(evaluationService.run(any())).thenThrow(new InvalidQueryException("Unknown golden question id(s): x"));

        mockMvc.perform(post("/eval/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"questionIds\":[\"x\"]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown golden question id(s): x"));
    }

    @Test
    void malformedBodyIsBadRequest() throws Exception {
        mockMvc.perform(post("/eval/run")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"questionIds\": "))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentRunIsConflict() throws Exception {
        when(evaluationService.run(any())).thenThrow(new EvaluationInProgressException());

        mockMvc.perform(post("/eval/run"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("An evaluation run is already in progress"));
    }

    @Test
    void brokenGoldenSetIsServerErrorWithoutInternals() throws Exception {
        when(evaluationService.run(any())).thenThrow(new GoldenSetException("Golden set not found: classpath:x"));

        mockMvc.perform(post("/eval/run"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Golden set could not be loaded"));
    }
}
