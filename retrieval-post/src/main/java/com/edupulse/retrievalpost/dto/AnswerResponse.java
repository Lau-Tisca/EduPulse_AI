package com.edupulse.retrievalpost.dto;

import com.edupulse.retrievalpost.answer.AnswerResult;
import com.edupulse.retrievalpost.answer.Citation;
import com.edupulse.retrievalpost.answer.RefusalReason;
import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.rerank.RerankFallbackReason;
import com.edupulse.retrievalpost.rerank.RerankResult;
import com.edupulse.retrievalpost.retrieval.RetrievalInfo;
import com.edupulse.retrievalpost.stitch.StitchedContext;
import java.util.List;

/**
 * Response of {@code POST /answer}: the grounded answer (or exact {@code "I don’t know."}), its citations, the
 * relevance decision and a summary of the retrieval it was built from.
 */
public record AnswerResponse(
        String query,
        String answer,
        boolean refused,
        RefusalReason refusalReason,
        List<Citation> citations,
        Relevance relevance,
        boolean llmCalled,
        String llmModel,
        boolean reranked,
        RerankFallbackReason fallbackReason,
        String rerankModel,
        int candidates,
        int passages,
        int contextTokens,
        int tokenBudget,
        long latencyMs,
        RetrievalInfo retrieval
) {

    public static AnswerResponse of(AnswerResult result, String llmModel) {
        RerankResult rerank = result.pipeline().rerank();
        StitchedContext context = result.pipeline().context();
        return new AnswerResponse(
                result.query(),
                result.answer(),
                result.refused(),
                result.refusalReason(),
                result.citations(),
                result.relevance(),
                result.llmCalled(),
                llmModel,
                rerank.reranked(),
                rerank.fallbackReason(),
                rerank.model(),
                result.pipeline().candidates(),
                context.passages().size(),
                context.totalTokens(),
                context.tokenBudget(),
                result.latencyMs(),
                result.pipeline().retrieval());
    }
}
