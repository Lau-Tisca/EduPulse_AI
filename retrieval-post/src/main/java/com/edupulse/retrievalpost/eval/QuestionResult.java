package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.answer.RefusalReason;
import com.edupulse.retrievalpost.retrieval.CandidateSource;
import java.util.List;

/**
 * Evaluation outcome for one golden question. Metric fields that do not apply are {@code null}: retrieval metrics
 * for out-of-scope questions, faithfulness for refused answers, everything when the question failed ({@code error}).
 *
 * @param correctOutcome    in-scope: answered (not refused); out-of-scope: refused with exactly {@code "I don’t know."}
 * @param recallAt5         page-level recall of the top-5 reranked chunks (in-scope only)
 * @param reciprocalRank    1 / rank of the first relevant chunk in the top 5, {@code 0} when none (in-scope only)
 * @param firstRelevantRank rank of the first relevant chunk, {@code null} when none in the top 5
 * @param faithfulness      supported claims / claims, judged by the LLM (non-refused answers only)
 * @param claims            claims found by the judge
 * @param unsupportedClaims claims the judge could not find in the passages
 * @param topicCoverage     share of {@code expectedTopics} mentioned in the answer (answered in-scope only)
 * @param reranked          {@code false} when Cohere fell back to vector order for this question
 * @param bestRerankScore   best Cohere relevance score among the top-K chunks ({@code null} when Cohere fell back);
 *                          the relevance gate compares it with {@code APP_RERANK_SCORE_THRESHOLD}
 * @param fallbackVectorScore best cosine similarity among the first top-K candidates in retrieval order: the score
 *                          the relevance gate compares with {@code APP_SIMILARITY_THRESHOLD} when Cohere fell back
 *                          (exact), or would compare had it fallen back (when Cohere succeeded)
 * @param candidateSource   {@code RETRIEVAL_PRE} (multi-query + RRF) or {@code VECTOR_SEARCH} (fallback)
 * @param judgeError        why the faithfulness judge failed; the answer is then left out of {@code faithfulness}
 * @param error             why the question could not be answered at all (retrieval or generation failure)
 */
public record QuestionResult(
        String id,
        boolean inScope,
        String category,
        String answer,
        Boolean refused,
        RefusalReason refusalReason,
        Boolean correctOutcome,
        Double recallAt5,
        Double reciprocalRank,
        Integer firstRelevantRank,
        Double faithfulness,
        Integer claims,
        List<String> unsupportedClaims,
        Double topicCoverage,
        Boolean reranked,
        Double bestRerankScore,
        Double fallbackVectorScore,
        CandidateSource candidateSource,
        long latencyMs,
        String judgeError,
        String error
) {

    static QuestionResult failed(GoldenSet.Question question, String error, long latencyMs) {
        return new QuestionResult(question.id(), question.inScope(), question.category(), null, null, null, null,
                null, null, null, null, null, List.of(), null, null, null, null, null, latencyMs, null, error);
    }

    boolean failed() {
        return error != null;
    }
}
