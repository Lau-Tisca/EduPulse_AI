package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.retrieval.CandidateSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Result of one golden-set evaluation run (Story 4 — Task 4). Averages are rounded to 4 decimals and are
 * {@code null} when no question contributed to them.
 *
 * @param totalQuestions            questions evaluated in this run (all, or the requested {@code questionIds})
 * @param errors                    questions that failed (retrieval or generation error); they make the run fail
 * @param rerankFallbacks           questions where Cohere fell back to vector order (e.g. trial-key rate limit)
 * @param vectorSearchCandidates    questions whose candidates came from direct vector search instead of
 *                                  retrieval-pre (0 expected while retrieval-pre is enabled and up)
 * @param recallAt5                 mean page-level Recall@5 over in-scope questions
 * @param hitRateAt5                share of in-scope questions with at least one relevant chunk in the top 5
 * @param mrr                       mean reciprocal rank over in-scope questions
 * @param faithfulness              mean share of supported claims over judged (non-refused) answers
 * @param inScopeAnswerRate         in-scope questions answered instead of refused
 * @param outOfScopeRefusalAccuracy out-of-scope questions answered with exactly {@code "I don’t know."}
 * @param topicCoverage             mean share of expected topics mentioned by answered in-scope questions
 * @param gates                     agreed targets ({@code Recall@5 >= 0.80}, {@code MRR >= 0.70},
 *                                  {@code Faithfulness >= 0.90}) with the measured value
 * @param passed                    every gate passed and no question failed
 */
public record EvaluationReport(
        String goldenSet,
        int goldenSetVersion,
        String startedAt,
        long durationMs,
        int totalQuestions,
        int inScopeQuestions,
        int outOfScopeQuestions,
        int errors,
        int rerankFallbacks,
        int vectorSearchCandidates,
        Double recallAt5,
        Double hitRateAt5,
        Double mrr,
        Double faithfulness,
        int judgedAnswers,
        int judgeErrors,
        Double inScopeAnswerRate,
        Double outOfScopeRefusalAccuracy,
        Double topicCoverage,
        Map<String, Gate> gates,
        boolean passed,
        List<QuestionResult> questions
) {

    public static final double RECALL_AT_5_TARGET = 0.80;
    public static final double MRR_TARGET = 0.70;
    public static final double FAITHFULNESS_TARGET = 0.90;

    /** One agreed quality gate: {@code passed} when {@code actual >= target}. */
    public record Gate(double target, Double actual, boolean passed) {
        static Gate of(double target, Double actual) {
            return new Gate(target, actual, actual != null && actual >= target);
        }
    }

    static EvaluationReport summarize(String goldenSet, int goldenSetVersion, String startedAt, long durationMs,
                                      List<QuestionResult> results) {
        List<QuestionResult> ok = results.stream().filter(r -> !r.failed()).toList();
        List<QuestionResult> inScope = ok.stream().filter(QuestionResult::inScope).toList();
        List<QuestionResult> outOfScope = ok.stream().filter(r -> !r.inScope()).toList();

        Double recallAt5 = mean(inScope, QuestionResult::recallAt5);
        Double mrr = mean(inScope, QuestionResult::reciprocalRank);
        Double faithfulness = mean(ok, QuestionResult::faithfulness);

        Map<String, Gate> gates = new LinkedHashMap<>();
        gates.put("recallAt5", Gate.of(RECALL_AT_5_TARGET, recallAt5));
        gates.put("mrr", Gate.of(MRR_TARGET, mrr));
        gates.put("faithfulness", Gate.of(FAITHFULNESS_TARGET, faithfulness));

        int errors = results.size() - ok.size();
        boolean passed = errors == 0 && gates.values().stream().allMatch(Gate::passed);

        return new EvaluationReport(
                goldenSet,
                goldenSetVersion,
                startedAt,
                durationMs,
                results.size(),
                (int) results.stream().filter(QuestionResult::inScope).count(),
                (int) results.stream().filter(r -> !r.inScope()).count(),
                errors,
                (int) ok.stream().filter(r -> Boolean.FALSE.equals(r.reranked())).count(),
                (int) ok.stream().filter(r -> r.candidateSource() == CandidateSource.VECTOR_SEARCH).count(),
                recallAt5,
                share(inScope, r -> r.firstRelevantRank() != null),
                mrr,
                faithfulness,
                (int) ok.stream().filter(r -> r.faithfulness() != null).count(),
                (int) ok.stream().filter(r -> r.judgeError() != null).count(),
                share(inScope, r -> Boolean.TRUE.equals(r.correctOutcome())),
                share(outOfScope, r -> Boolean.TRUE.equals(r.correctOutcome())),
                mean(inScope, QuestionResult::topicCoverage),
                gates,
                passed,
                List.copyOf(results));
    }

    private static Double mean(List<QuestionResult> results, Function<QuestionResult, Double> metric) {
        List<Double> values = results.stream().map(metric).filter(Objects::nonNull).toList();
        if (values.isEmpty()) {
            return null;
        }
        return round(values.stream().mapToDouble(Double::doubleValue).sum() / values.size());
    }

    private static Double share(List<QuestionResult> results, Predicate<QuestionResult> condition) {
        if (results.isEmpty()) {
            return null;
        }
        return round((double) results.stream().filter(condition).count() / results.size());
    }

    static Double round(Double value) {
        return value == null ? null : BigDecimal.valueOf(value).setScale(4, RoundingMode.HALF_UP).doubleValue();
    }
}
