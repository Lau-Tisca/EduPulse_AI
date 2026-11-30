package com.edupulse.retrievalpost.controller;

import com.edupulse.retrievalpost.dto.EvalRunRequest;
import com.edupulse.retrievalpost.eval.EvaluationReport;
import com.edupulse.retrievalpost.eval.EvaluationService;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Evaluation harness endpoint (Story 4 — Task 4), via gateway {@code POST /retrieval-post/eval/run}. Runs the golden
 * set (or the requested {@code questionIds}) synchronously and returns Recall@5, MRR, Faithfulness and the gate
 * results.
 */
@RestController
public class EvaluationController {

    private static final Logger log = LoggerFactory.getLogger(EvaluationController.class);

    private final EvaluationService evaluationService;

    public EvaluationController(EvaluationService evaluationService) {
        this.evaluationService = evaluationService;
    }

    @PostMapping(path = "/eval/run", produces = MediaType.APPLICATION_JSON_VALUE)
    public EvaluationReport run(@RequestBody(required = false) EvalRunRequest request) {
        List<String> questionIds = request == null ? null : request.questionIds();
        log.info("Evaluation run requested: questionIds={}", questionIds == null ? "all" : questionIds.size());
        return evaluationService.run(questionIds);
    }
}
