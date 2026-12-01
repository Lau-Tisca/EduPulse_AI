package com.edupulse.retrievalpost.controller;

import com.edupulse.retrievalpost.answer.AnswerGenerator;
import com.edupulse.retrievalpost.answer.AnswerService;
import com.edupulse.retrievalpost.dto.AnswerResponse;
import com.edupulse.retrievalpost.dto.ContextResponse;
import com.edupulse.retrievalpost.dto.QueryRequest;
import com.edupulse.retrievalpost.dto.RerankResponse;
import com.edupulse.retrievalpost.pipeline.RetrievalPipeline;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Post-retrieval endpoints (via gateway prefix {@code /retrieval-post}):
 * <ul>
 *   <li>{@code POST /rerank} — vector search for the top {@code APP_RERANK_TOP_N} candidates, Cohere rerank to
 *       {@code APP_RERANK_TOP_K}.</li>
 *   <li>{@code POST /context} — the above plus neighbor stitching within {@code APP_TOKEN_BUDGET}.</li>
 *   <li>{@code POST /answer} — the above plus a grounded answer with mandatory citations, or exactly
 *       {@code "I don’t know."} when the context is not relevant enough.</li>
 * </ul>
 */
@RestController
public class RetrievalController {

    private static final Logger log = LoggerFactory.getLogger(RetrievalController.class);

    private final RetrievalPipeline pipeline;
    private final AnswerService answerService;
    private final AnswerGenerator answerGenerator;

    public RetrievalController(RetrievalPipeline pipeline, AnswerService answerService,
                               AnswerGenerator answerGenerator) {
        this.pipeline = pipeline;
        this.answerService = answerService;
        this.answerGenerator = answerGenerator;
    }

    @PostMapping(path = "/rerank", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public RerankResponse rerank(@RequestBody(required = false) QueryRequest request) {
        String query = QueryValidator.validate(request);
        Map<String, String> filters = QueryValidator.filters(request);
        log.info("Rerank request received: queryLength={}, filters={}", query.length(), filters.keySet());
        return RerankResponse.of(pipeline.rerank(query, filters));
    }

    @PostMapping(path = "/context", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ContextResponse context(@RequestBody(required = false) QueryRequest request) {
        String query = QueryValidator.validate(request);
        Map<String, String> filters = QueryValidator.filters(request);
        log.info("Context request received: queryLength={}, filters={}", query.length(), filters.keySet());
        return ContextResponse.of(pipeline.context(query, filters));
    }

    @PostMapping(path = "/answer", consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE)
    public AnswerResponse answer(@RequestBody(required = false) QueryRequest request) {
        String query = QueryValidator.validate(request);
        Map<String, String> filters = QueryValidator.filters(request);
        log.info("Answer request received: queryLength={}, filters={}", query.length(), filters.keySet());
        return AnswerResponse.of(answerService.answer(query, filters), answerGenerator.modelName());
    }
}
