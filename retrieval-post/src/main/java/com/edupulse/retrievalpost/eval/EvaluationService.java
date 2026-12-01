package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.answer.AnswerResult;
import com.edupulse.retrievalpost.answer.AnswerService;
import com.edupulse.retrievalpost.config.RetrievalPostProperties;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Evaluation harness (Story 4 — Task 4): runs every golden question through the same path as {@code POST /answer}
 * (retrieval-pre multi-query + RRF candidates → Cohere rerank → neighbor stitching → relevance gate → cited answer)
 * and scores it.
 * <ul>
 *   <li>Retrieval (in-scope): page-level {@code Recall@5} and reciprocal rank of the top-5 reranked chunks.</li>
 *   <li>Faithfulness (every non-refused answer): share of claims supported by the stitched passages, judged by
 *       {@link FaithfulnessJudge}.</li>
 *   <li>Refusals: in-scope questions should be answered; out-of-scope ones must get exactly
 *       {@code "I don’t know."}.</li>
 * </ul>
 * Answer and judge calls are retried once on failure; a question that still fails is recorded with its error and
 * the run continues. Only one run may execute at a time.
 */
@Service
public class EvaluationService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationService.class);

    static final int MAX_QUESTION_IDS = 100;
    /** Each answer and each judge call is tried at most twice: Gemini sometimes fails transiently (503/429). */
    static final int MAX_ATTEMPTS = 2;
    static final long DEFAULT_RETRY_BACKOFF_MS = 2000;

    private final GoldenSetLoader loader;
    private final AnswerService answerService;
    private final FaithfulnessJudge judge;
    private final long delayMs;
    private final long retryBackoffMs;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Autowired
    public EvaluationService(GoldenSetLoader loader, AnswerService answerService, FaithfulnessJudge judge,
                             RetrievalPostProperties properties) {
        this(loader, answerService, judge, properties.eval().delayMs(), DEFAULT_RETRY_BACKOFF_MS);
    }

    EvaluationService(GoldenSetLoader loader, AnswerService answerService, FaithfulnessJudge judge, long delayMs,
                      long retryBackoffMs) {
        this.loader = loader;
        this.answerService = answerService;
        this.judge = judge;
        this.delayMs = delayMs;
        this.retryBackoffMs = retryBackoffMs;
    }

    /**
     * @param questionIds golden question ids to run; {@code null} or empty runs the whole golden set
     * @throws InvalidQueryException          when an id is blank or not in the golden set
     * @throws EvaluationInProgressException  when another run has not finished yet
     * @throws GoldenSetException             when the golden set cannot be loaded
     */
    public EvaluationReport run(Collection<String> questionIds) {
        if (!running.compareAndSet(false, true)) {
            log.warn("Evaluation run rejected: another run is in progress");
            throw new EvaluationInProgressException();
        }
        try {
            return doRun(questionIds);
        } finally {
            running.set(false);
        }
    }

    private EvaluationReport doRun(Collection<String> questionIds) {
        Instant startedAt = Instant.now();
        long started = System.nanoTime();
        GoldenSet goldenSet = loader.load();
        List<GoldenSet.Question> selected = select(goldenSet, questionIds);
        log.info("Evaluation run started: goldenSet={}, questions={}, delayMs={}",
                loader.location(), selected.size(), delayMs);

        List<QuestionResult> results = new ArrayList<>(selected.size());
        for (int i = 0; i < selected.size(); i++) {
            if (i > 0) {
                pause();
            }
            results.add(evaluate(selected.get(i)));
        }

        EvaluationReport report = EvaluationReport.summarize(loader.location(), goldenSet.version(),
                startedAt.toString(), elapsedMs(started), results);
        log.info("Evaluation run finished: questions={}, errors={}, rerankFallbacks={}, vectorSearchCandidates={}, "
                        + "recallAt5={}, mrr={}, faithfulness={}, outOfScopeRefusalAccuracy={}, passed={}, "
                        + "durationMs={}",
                report.totalQuestions(), report.errors(), report.rerankFallbacks(),
                report.vectorSearchCandidates(), report.recallAt5(),
                report.mrr(), report.faithfulness(), report.outOfScopeRefusalAccuracy(), report.passed(),
                report.durationMs());
        return report;
    }

    private static List<GoldenSet.Question> select(GoldenSet goldenSet, Collection<String> questionIds) {
        if (questionIds == null || questionIds.isEmpty()) {
            return goldenSet.questions();
        }
        if (questionIds.size() > MAX_QUESTION_IDS) {
            throw new InvalidQueryException("questionIds must contain at most " + MAX_QUESTION_IDS + " ids");
        }
        Set<String> wanted = new LinkedHashSet<>();
        for (String id : questionIds) {
            if (id == null || id.isBlank()) {
                throw new InvalidQueryException("questionIds must not contain blank ids");
            }
            wanted.add(id.trim());
        }
        List<GoldenSet.Question> selected = goldenSet.questions().stream()
                .filter(q -> wanted.contains(q.id()))
                .toList();
        if (selected.size() != wanted.size()) {
            Set<String> unknown = new LinkedHashSet<>(wanted);
            selected.forEach(q -> unknown.remove(q.id()));
            throw new InvalidQueryException("Unknown golden question id(s): " + abbreviate(String.join(", ", unknown)));
        }
        return selected;
    }

    QuestionResult evaluate(GoldenSet.Question question) {
        long started = System.nanoTime();
        AnswerResult result;
        try {
            result = withRetry("answer", question.id(), () -> answerService.answer(question.question()));
        } catch (RuntimeException ex) {
            log.warn("Evaluation question failed: id={}, error={}", question.id(), ex.toString());
            return QuestionResult.failed(question, ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                    elapsedMs(started));
        }

        List<RankedChunk> ranked = result.pipeline().rerank().results();
        Double recall = null;
        Double reciprocalRank = null;
        Integer firstRelevantRank = null;
        if (question.inScope()) {
            RetrievalMetrics.Score score = RetrievalMetrics.score(question.relevant(), ranked, RetrievalMetrics.K);
            recall = EvaluationReport.round(score.recall());
            reciprocalRank = EvaluationReport.round(score.reciprocalRank());
            firstRelevantRank = score.firstRelevantRank();
        }

        Double faithfulness = null;
        Integer claims = null;
        List<String> unsupported = List.of();
        String judgeError = null;
        if (!result.refused()) {
            List<StitchedPassage> passages = result.pipeline().context().passages();
            try {
                FaithfulnessJudge.Verdict verdict = withRetry("judge", question.id(),
                        () -> judge.judge(question.question(), result.answer(), passages));
                faithfulness = EvaluationReport.round(verdict.score());
                claims = verdict.claims();
                unsupported = verdict.unsupported();
            } catch (FaithfulnessJudgeException ex) {
                log.warn("Faithfulness judge failed: id={}, error={}", question.id(), ex.getMessage());
                judgeError = ex.getMessage();
            }
        }

        boolean correctOutcome = question.inScope()
                ? !result.refused()
                : result.refused() && AnswerService.I_DONT_KNOW.equals(result.answer());
        Double topicCoverage = question.inScope() && !result.refused()
                ? EvaluationReport.round(topicCoverage(question.expectedTopics(), result.answer()))
                : null;

        Double bestRerankScore = EvaluationReport.round(best(ranked, RankedChunk::rerankScore));
        Double fallbackVectorScore = EvaluationReport.round(result.pipeline().rerank().fallbackVectorScore());

        long latencyMs = elapsedMs(started);
        log.info("Evaluation question done: id={}, inScope={}, refused={}, reason={}, recallAt5={}, "
                        + "firstRelevantRank={}, faithfulness={}, reranked={}, bestRerankScore={}, "
                        + "fallbackVectorScore={}, source={}, latencyMs={}",
                question.id(), question.inScope(), result.refused(), result.refusalReason(), recall,
                firstRelevantRank, faithfulness, result.pipeline().rerank().reranked(), bestRerankScore,
                fallbackVectorScore,
                result.pipeline().retrieval() == null ? null : result.pipeline().retrieval().source(), latencyMs);
        return new QuestionResult(question.id(), question.inScope(), question.category(), result.answer(),
                result.refused(), result.refusalReason(), correctOutcome, recall, reciprocalRank, firstRelevantRank,
                faithfulness, claims, unsupported, topicCoverage, result.pipeline().rerank().reranked(),
                bestRerankScore, fallbackVectorScore,
                result.pipeline().retrieval() == null ? null : result.pipeline().retrieval().source(), latencyMs,
                judgeError, null);
    }

    /** Highest non-null score among the ranked chunks; {@code null} when none carries that score. */
    static Double best(List<RankedChunk> ranked, Function<RankedChunk, Double> score) {
        return ranked.stream().map(score).filter(Objects::nonNull).max(Double::compare).orElse(null);
    }

    /** Share of expected topics mentioned in the answer (case-insensitive); {@code null} when none are listed. */
    static Double topicCoverage(List<String> expectedTopics, String answer) {
        List<String> topics = expectedTopics.stream().filter(t -> t != null && !t.isBlank()).toList();
        if (topics.isEmpty()) {
            return null;
        }
        String text = answer.toLowerCase(Locale.ROOT);
        long mentioned = topics.stream().filter(t -> text.contains(t.trim().toLowerCase(Locale.ROOT))).count();
        return (double) mentioned / topics.size();
    }

    /** Runs {@code call} up to {@link #MAX_ATTEMPTS} times, rethrowing the last failure. */
    private <T> T withRetry(String step, String questionId, Supplier<T> call) {
        for (int attempt = 1; ; attempt++) {
            try {
                return call.get();
            } catch (RuntimeException ex) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw ex;
                }
                log.warn("Evaluation {} failed, retrying in {} ms: id={}, attempt={}/{}, error={}",
                        step, retryBackoffMs, questionId, attempt, MAX_ATTEMPTS, ex.toString());
                sleep(retryBackoffMs);
            }
        }
    }

    private void pause() {
        sleep(delayMs);
    }

    private static void sleep(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Evaluation run interrupted", ex);
        }
    }

    private static String abbreviate(String text) {
        return text.length() <= 200 ? text : text.substring(0, 197) + "...";
    }

    private static long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }
}
