package com.edupulse.retrievalpost.answer;

import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.pipeline.PipelineResult;
import java.util.List;

/**
 * Outcome of {@link AnswerService#answer(String)}.
 *
 * @param answer        grounded answer with inline {@code [n]} markers, or exactly {@code "I don’t know."}
 * @param refused       {@code true} when {@code answer} is the refusal string
 * @param refusalReason why the answer was refused; {@code null} when answered
 * @param citations     sources referenced by the markers in {@code answer} (empty when refused)
 * @param relevance     score/threshold decision made before generation
 * @param pipeline      retrieval, rerank and stitched context the answer was built from
 * @param llmCalled     {@code false} when the gate refused before calling the model
 */
public record AnswerResult(
        String query,
        String answer,
        boolean refused,
        RefusalReason refusalReason,
        List<Citation> citations,
        Relevance relevance,
        PipelineResult pipeline,
        boolean llmCalled,
        long latencyMs
) {
}
