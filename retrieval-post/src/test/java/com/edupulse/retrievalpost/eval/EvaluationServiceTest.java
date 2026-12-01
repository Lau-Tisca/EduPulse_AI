package com.edupulse.retrievalpost.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.edupulse.retrievalpost.answer.AnswerGenerationException;
import com.edupulse.retrievalpost.answer.AnswerService;
import com.edupulse.retrievalpost.answer.RefusalReason;
import com.edupulse.retrievalpost.exception.CandidateRetrievalException;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

class EvaluationServiceTest {

    private static final String ROLLBACK = "How do I roll back a deployment?";
    private static final String SCALE = "How do I scale a deployment?";
    private static final String COOKIES = "What is the recipe for chocolate chip cookies?";

    private AnswerService answerService;
    private FaithfulnessJudge judge;
    private EvaluationService service;

    @BeforeEach
    void setUp() {
        answerService = mock(AnswerService.class);
        judge = mock(FaithfulnessJudge.class);
        GoldenSetLoader loader = new GoldenSetLoader(new DefaultResourceLoader(), "classpath:eval/test-golden-set.json");
        service = new EvaluationService(loader, answerService, judge, 0, 0);
    }

    private static RankedChunk hit(int rank, int page) {
        return new RankedChunk(rank, "c" + rank, "kubectl-quick-reference", 1, "kubectl.pdf", page, rank, "t",
                0.7, 0.8);
    }

    @Test
    void computesRetrievalFaithfulnessAndRefusalMetricsAndPassesTheGates() {
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.answered(ROLLBACK,
                "Use kubectl rollout undo [1].", true, hit(1, 7), hit(2, 8)));
        when(answerService.answer(SCALE)).thenReturn(AnswerFixtures.answered(SCALE,
                "Use kubectl scale [1].", true, hit(1, 3), hit(2, 9), hit(3, 10)));
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.refused(COOKIES,
                RefusalReason.BELOW_THRESHOLD, hit(1, 2)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(2, 2, List.of()))
                .thenReturn(new FaithfulnessJudge.Verdict(4, 3, List.of("unsupported claim")));

        EvaluationReport report = service.run(null);

        assertThat(report.goldenSet()).isEqualTo("classpath:eval/test-golden-set.json");
        assertThat(report.goldenSetVersion()).isEqualTo(7);
        assertThat(report.totalQuestions()).isEqualTo(3);
        assertThat(report.inScopeQuestions()).isEqualTo(2);
        assertThat(report.outOfScopeQuestions()).isEqualTo(1);
        assertThat(report.errors()).isZero();
        assertThat(report.rerankFallbacks()).isZero();
        // in-001: page 7 at rank 1 → recall 1, RR 1; in-002: pages 9 and 10 at ranks 2-3 → recall 1, RR 0.5
        assertThat(report.recallAt5()).isEqualTo(1.0);
        assertThat(report.hitRateAt5()).isEqualTo(1.0);
        assertThat(report.mrr()).isEqualTo(0.75);
        // (2/2 + 3/4) / 2 judged answers; the refusal is not judged
        assertThat(report.faithfulness()).isEqualTo(0.875);
        assertThat(report.judgedAnswers()).isEqualTo(2);
        assertThat(report.inScopeAnswerRate()).isEqualTo(1.0);
        assertThat(report.outOfScopeRefusalAccuracy()).isEqualTo(1.0);
        // in-001 mentions 1 of 2 topics ("rollout undo"), in-002 mentions its only topic
        assertThat(report.topicCoverage()).isEqualTo(0.75);
        assertThat(report.gates().get("recallAt5").passed()).isTrue();
        assertThat(report.gates().get("mrr").passed()).isTrue();
        assertThat(report.gates().get("faithfulness").target()).isEqualTo(0.90);
        assertThat(report.gates().get("faithfulness").passed()).isFalse();
        assertThat(report.passed()).isFalse();

        QuestionResult scale = report.questions().get(1);
        assertThat(scale.firstRelevantRank()).isEqualTo(2);
        assertThat(scale.unsupportedClaims()).containsExactly("unsupported claim");
        QuestionResult cookies = report.questions().get(2);
        assertThat(cookies.correctOutcome()).isTrue();
        assertThat(cookies.recallAt5()).isNull();
        assertThat(cookies.faithfulness()).isNull();
        verify(judge, never()).judge(eq(COOKIES), anyString(), anyList());
    }

    @Test
    void allGatesPassWhenEveryClaimIsSupported() {
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.answered(ROLLBACK,
                "Use kubectl rollout undo with --to-revision [1].", true, hit(1, 7)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(List.of("in-001"));

        assertThat(report.totalQuestions()).isEqualTo(1);
        assertThat(report.outOfScopeRefusalAccuracy()).isNull();
        assertThat(report.topicCoverage()).isEqualTo(1.0);
        assertThat(report.passed()).isTrue();
    }

    @Test
    void answeredOutOfScopeAndRefusedInScopeQuestionsAreWrongOutcomes() {
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.refused(ROLLBACK,
                RefusalReason.BELOW_THRESHOLD, hit(1, 50)));
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.answered(COOKIES,
                "Mix flour and chocolate [1].", false, hit(1, 2)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 0, List.of("Mix flour and chocolate")));

        EvaluationReport report = service.run(List.of("in-001", "oos-001"));

        assertThat(report.inScopeAnswerRate()).isZero();
        assertThat(report.outOfScopeRefusalAccuracy()).isZero();
        assertThat(report.recallAt5()).isZero();
        assertThat(report.mrr()).isZero();
        assertThat(report.faithfulness()).isZero();
        assertThat(report.rerankFallbacks()).isEqualTo(1);
        assertThat(report.passed()).isFalse();
    }

    private static RankedChunk scored(int rank, int page, Double vectorScore, Double rerankScore) {
        return new RankedChunk(rank, "s" + rank, "kubectl-quick-reference", 1, "kubectl.pdf", page, rank, "t",
                vectorScore, rerankScore);
    }

    @Test
    void vectorCalibrationUsesTheFallbackGateScoreNotTheCosineOfTheRerankedChunks() {
        // reranked top-K holds a 0.88 cosine, but a fallback would keep the first top-K in RRF order (best 0.62)
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.answeredWithFallbackScore(ROLLBACK,
                "Use kubectl rollout undo [1].", 0.62, scored(1, 7, 0.88, 0.75)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(List.of("in-001"));

        QuestionResult rollback = report.questions().getFirst();
        assertThat(rollback.reranked()).isTrue();
        assertThat(rollback.bestRerankScore()).isEqualTo(0.75);
        assertThat(rollback.fallbackVectorScore()).isEqualTo(0.62);
        assertThat(report.scoreSeparation().get("vector").inScopeMin()).isEqualTo(0.62);
    }

    @Test
    void reportsBestGateScoresPerQuestionAndTheirInScopeVsOutOfScopeSeparation() {
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.answered(ROLLBACK,
                "Use kubectl rollout undo [1].", true, scored(1, 7, 0.71, 0.62), scored(2, 8, 0.74, 0.40)));
        when(answerService.answer(SCALE)).thenReturn(AnswerFixtures.answered(SCALE,
                "Use kubectl scale [1].", true, scored(1, 3, 0.58, 0.55)));
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.refused(COOKIES,
                RefusalReason.BELOW_THRESHOLD, scored(1, 2, 0.46, 0.05)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(null);

        QuestionResult rollback = report.questions().getFirst();
        assertThat(rollback.bestRerankScore()).isEqualTo(0.62);
        assertThat(rollback.fallbackVectorScore()).isEqualTo(0.74);

        EvaluationReport.ScoreSeparation rerank = report.scoreSeparation().get("rerank");
        assertThat(rerank.inScopeMin()).isEqualTo(0.55);
        assertThat(rerank.outOfScopeMax()).isEqualTo(0.05);
        assertThat(rerank.margin()).isEqualTo(0.50);
        assertThat(rerank.inScope()).isEqualTo(2);
        assertThat(rerank.outOfScope()).isEqualTo(1);
        // in-002's best cosine 0.58 is the lowest in-scope one
        EvaluationReport.ScoreSeparation vector = report.scoreSeparation().get("vector");
        assertThat(vector.inScopeMin()).isEqualTo(0.58);
        assertThat(vector.outOfScopeMax()).isEqualTo(0.46);
        assertThat(vector.margin()).isEqualTo(0.12);
    }

    @Test
    void rerankFallbackAndFailedQuestionsLeaveTheRerankSeparationWithoutAMargin() {
        when(answerService.answer(ROLLBACK)).thenThrow(new CandidateRetrievalException("pgvector down",
                new RuntimeException()));
        when(answerService.answer(SCALE)).thenReturn(AnswerFixtures.answered(SCALE,
                "Use kubectl scale [1].", false, scored(1, 3, 0.70, null)));
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.refused(COOKIES,
                RefusalReason.BELOW_THRESHOLD, scored(1, 2, 0.45, 0.04)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(null);

        QuestionResult failed = report.questions().getFirst();
        assertThat(failed.bestRerankScore()).isNull();
        assertThat(failed.fallbackVectorScore()).isNull();
        QuestionResult scale = report.questions().get(1);
        assertThat(scale.reranked()).isFalse();
        assertThat(scale.bestRerankScore()).isNull();

        EvaluationReport.ScoreSeparation rerank = report.scoreSeparation().get("rerank");
        assertThat(rerank.inScopeMin()).isNull();
        assertThat(rerank.outOfScopeMax()).isEqualTo(0.04);
        assertThat(rerank.margin()).isNull();
        assertThat(rerank.inScope()).isZero();
        EvaluationReport.ScoreSeparation vector = report.scoreSeparation().get("vector");
        assertThat(vector.margin()).isEqualTo(0.25);
        assertThat(vector.inScope()).isEqualTo(1);
    }

    @Test
    void failingQuestionIsRecordedAndTheRunContinuesButFails() {
        when(answerService.answer(ROLLBACK)).thenThrow(new CandidateRetrievalException("pgvector down",
                new RuntimeException()));
        when(answerService.answer(SCALE)).thenReturn(AnswerFixtures.answered(SCALE,
                "Use kubectl scale [1].", true, hit(1, 9), hit(2, 10)));
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.refused(COOKIES,
                RefusalReason.BELOW_THRESHOLD, hit(1, 2)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(null);

        assertThat(report.errors()).isEqualTo(1);
        assertThat(report.questions().getFirst().error()).contains("CandidateRetrievalException", "pgvector down");
        verify(answerService, times(2)).answer(ROLLBACK);
        assertThat(report.questions().getFirst().recallAt5()).isNull();
        // metrics come from the questions that ran; the gates pass but the error fails the run
        assertThat(report.recallAt5()).isEqualTo(1.0);
        assertThat(report.gates().values()).allMatch(EvaluationReport.Gate::passed);
        assertThat(report.passed()).isFalse();
    }

    @Test
    void transientAnswerAndJudgeFailuresAreRetriedOnce() {
        when(answerService.answer(ROLLBACK))
                .thenThrow(new AnswerGenerationException("Chat model call failed"))
                .thenReturn(AnswerFixtures.answered(ROLLBACK, "Use kubectl rollout undo [1].", true, hit(1, 7)));
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenThrow(new FaithfulnessJudgeException("Faithfulness judge call failed: 503"))
                .thenReturn(new FaithfulnessJudge.Verdict(1, 1, List.of()));

        EvaluationReport report = service.run(List.of("in-001"));

        assertThat(report.errors()).isZero();
        assertThat(report.judgeErrors()).isZero();
        assertThat(report.faithfulness()).isEqualTo(1.0);
        verify(answerService, times(2)).answer(ROLLBACK);
        verify(judge, times(2)).judge(anyString(), anyString(), anyList());
    }

    @Test
    void judgeFailureLeavesTheAnswerOutOfFaithfulness() {
        when(answerService.answer(ROLLBACK)).thenReturn(AnswerFixtures.answered(ROLLBACK,
                "Use kubectl rollout undo [1].", true, hit(1, 7)));
        when(answerService.answer(SCALE)).thenReturn(AnswerFixtures.answered(SCALE,
                "Use kubectl scale [1].", true, hit(1, 9)));
        // both attempts for in-001 fail, in-002 is judged
        when(judge.judge(anyString(), anyString(), anyList()))
                .thenThrow(new FaithfulnessJudgeException("Faithfulness judge returned invalid JSON"))
                .thenThrow(new FaithfulnessJudgeException("Faithfulness judge returned invalid JSON"))
                .thenReturn(new FaithfulnessJudge.Verdict(2, 2, List.of()));

        EvaluationReport report = service.run(List.of("in-001", "in-002"));

        assertThat(report.judgeErrors()).isEqualTo(1);
        assertThat(report.judgedAnswers()).isEqualTo(1);
        assertThat(report.faithfulness()).isEqualTo(1.0);
        assertThat(report.questions().getFirst().judgeError()).contains("invalid JSON");
        assertThat(report.errors()).isZero();
    }

    @Test
    void noJudgedAnswerMeansTheFaithfulnessGateFails() {
        when(answerService.answer(COOKIES)).thenReturn(AnswerFixtures.refused(COOKIES,
                RefusalReason.BELOW_THRESHOLD, hit(1, 2)));

        EvaluationReport report = service.run(List.of("oos-001"));

        assertThat(report.faithfulness()).isNull();
        assertThat(report.recallAt5()).isNull();
        assertThat(report.gates().get("faithfulness").passed()).isFalse();
        assertThat(report.passed()).isFalse();
    }

    @Test
    void unknownOrBlankQuestionIdsAreRejectedBeforeAnyCall() {
        assertThatThrownBy(() -> service.run(List.of("in-001", "nope-404")))
                .isInstanceOf(InvalidQueryException.class)
                .hasMessageContaining("nope-404");
        assertThatThrownBy(() -> service.run(List.of(" ")))
                .isInstanceOf(InvalidQueryException.class);
        verify(answerService, never()).answer(any());
    }

    @Test
    void secondRunWhileOneIsInProgressIsRejected() {
        AtomicReference<Throwable> nested = new AtomicReference<>();
        when(answerService.answer(ROLLBACK)).thenAnswer(invocation -> {
            try {
                service.run(null);
            } catch (Throwable ex) {
                nested.set(ex);
            }
            return AnswerFixtures.refused(ROLLBACK, RefusalReason.BELOW_THRESHOLD, hit(1, 7));
        });

        service.run(List.of("in-001"));

        assertThat(nested.get()).isInstanceOf(EvaluationInProgressException.class);
        // the lock is released afterwards
        when(answerService.answer(ROLLBACK)).thenReturn(
                AnswerFixtures.refused(ROLLBACK, RefusalReason.BELOW_THRESHOLD, hit(1, 7)));
        assertThat(service.run(List.of("in-001")).totalQuestions()).isEqualTo(1);
    }

    @Test
    void topicCoverageIsCaseInsensitiveAndNullWithoutTopics() {
        assertThat(EvaluationService.topicCoverage(List.of("Rollout Undo", "history"), "kubectl rollout undo [1]."))
                .isEqualTo(0.5);
        assertThat(EvaluationService.topicCoverage(List.of(), "anything")).isNull();
    }

    @Test
    void goldenSetFailurePropagates() {
        EvaluationService broken = new EvaluationService(
                new GoldenSetLoader(new DefaultResourceLoader(), "classpath:eval/missing.json"),
                answerService, judge, 0, 0);

        assertThatThrownBy(() -> broken.run(null)).isInstanceOf(GoldenSetException.class);
        // the lock is released after a failure too
        assertThatThrownBy(() -> broken.run(null)).isInstanceOf(GoldenSetException.class);
    }
}
