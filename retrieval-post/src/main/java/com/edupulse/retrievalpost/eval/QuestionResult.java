package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.answer.RefusalReason;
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
        long latencyMs,
        String judgeError,
        String error
) {

    static QuestionResult failed(GoldenSet.Question question, String error, long latencyMs) {
        return new QuestionResult(question.id(), question.inScope(), question.category(), null, null, null, null,
                null, null, null, null, null, List.of(), null, null, latencyMs, null, error);
    }

    boolean failed() {
        return error != null;
    }
}
