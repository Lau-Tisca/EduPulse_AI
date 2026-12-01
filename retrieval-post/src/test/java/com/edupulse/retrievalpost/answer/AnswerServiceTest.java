package com.edupulse.retrievalpost.answer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.edupulse.retrievalpost.pipeline.PipelineResult;
import com.edupulse.retrievalpost.pipeline.RetrievalPipeline;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.rerank.RerankFallbackReason;
import com.edupulse.retrievalpost.rerank.RerankResult;
import com.edupulse.retrievalpost.stitch.StitchedContext;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AnswerServiceTest {

    private static final String QUERY = "How does Kubernetes RBAC work?";

    private static final StitchedPassage RBAC = new StitchedPassage(1, "cncf-security", 1, "cncf-security.pdf",
            List.of(28, 29), List.of(33, 34), List.of(34), 0.33, 0.60, 500, "RBAC regulates access ...");
    private static final StitchedPassage ROLES = new StitchedPassage(2, "kubectl-ref", 1, "kubectl-ref.pdf",
            List.of(4), List.of(10), List.of(10), 0.20, 0.55, 300, "kubectl create role ...");

    private RetrievalPipeline pipeline;
    private AnswerGenerator generator;
    private AnswerService service;

    @BeforeEach
    void setUp() {
        pipeline = mock(RetrievalPipeline.class);
        generator = mock(AnswerGenerator.class);
        service = new AnswerService(pipeline, new RelevanceGate(0.65, 0.30), new AnswerPromptBuilder(), generator,
                new CitationExtractor(), new CitationCoverage());
    }

    private void retrieval(boolean reranked, Double rerankScore, Double vectorScore, StitchedPassage... passages) {
        RankedChunk hit = new RankedChunk(1, "a", "cncf-security", 1, "cncf-security.pdf", 29, 34, "t",
                vectorScore, rerankScore);
        RerankResult rerank = new RerankResult(List.of(hit), reranked,
                reranked ? null : RerankFallbackReason.API_ERROR, "rerank-v3.5", 50);
        int tokens = java.util.Arrays.stream(passages).mapToInt(StitchedPassage::tokenCount).sum();
        when(pipeline.context(QUERY, Map.of())).thenReturn(new PipelineResult(QUERY, 20, rerank,
                new StitchedContext(List.of(passages), tokens, 2500, 0, true)));
    }

    @Test
    void returnsAnswerWithCitationsResolvedToSourcePageAndChunk() {
        retrieval(true, 0.33, 0.60, RBAC, ROLES);
        when(generator.generate(any())).thenReturn(
                "RBAC regulates access to resources based on roles [1]. Roles are created with kubectl [2, 1].");

        AnswerResult result = service.answer(QUERY);

        assertThat(result.refused()).isFalse();
        assertThat(result.refusalReason()).isNull();
        assertThat(result.llmCalled()).isTrue();
        assertThat(result.answer()).isEqualTo(
                "RBAC regulates access to resources based on roles [1]. Roles are created with kubectl [2][1].");
        assertThat(result.citations()).extracting(Citation::id).containsExactly(1, 2);
        Citation first = result.citations().getFirst();
        assertThat(first.source()).isEqualTo("cncf-security.pdf");
        assertThat(first.docId()).isEqualTo("cncf-security");
        // page of the reranked hit (chunk 34 on page 29), not the first page of the stitched passage
        assertThat(first.page()).isEqualTo(29);
        assertThat(first.chunkIndex()).isEqualTo(34);
        assertThat(first.pages()).containsExactly(28, 29);
        assertThat(first.chunkIndexes()).containsExactly(33, 34);
        assertThat(result.relevance().scoreType()).isEqualTo(RelevanceGate.ScoreType.RERANK);
    }

    @Test
    void onlyCitedSourcesAreReturned() {
        retrieval(true, 0.33, 0.60, RBAC, ROLES);
        when(generator.generate(any())).thenReturn("Roles are created with kubectl [2].");

        AnswerResult result = service.answer(QUERY);

        assertThat(result.citations()).extracting(Citation::source).containsExactly("kubectl-ref.pdf");
    }

    @Test
    void belowThresholdReturnsExactRefusalWithoutCallingTheModel() {
        retrieval(true, 0.04, 0.46, RBAC);

        AnswerResult result = service.answer(QUERY);

        assertThat(result.answer()).isEqualTo("I don’t know.");
        assertThat(result.answer()).isEqualTo(AnswerService.I_DONT_KNOW);
        assertThat(result.refused()).isTrue();
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.BELOW_THRESHOLD);
        assertThat(result.citations()).isEmpty();
        assertThat(result.llmCalled()).isFalse();
        verify(generator, never()).generate(any());
    }

    @Test
    void vectorScoreBelowSimilarityThresholdRefusesWhenRerankFellBack() {
        retrieval(false, null, 0.60, RBAC);

        AnswerResult result = service.answer(QUERY);

        assertThat(result.refusalReason()).isEqualTo(RefusalReason.BELOW_THRESHOLD);
        assertThat(result.relevance().scoreType()).isEqualTo(RelevanceGate.ScoreType.VECTOR);
        verify(generator, never()).generate(any());
    }

    @Test
    void noContextReturnsExactRefusalWithoutCallingTheModel() {
        retrieval(true, 0.90, 0.80);

        AnswerResult result = service.answer(QUERY);

        assertThat(result.answer()).isEqualTo(AnswerService.I_DONT_KNOW);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.NO_CONTEXT);
        verify(generator, never()).generate(any());
    }

    @ParameterizedTest
    @ValueSource(strings = {"I don’t know.", "I don't know.", "i don't know", "I do not know.", "I don't know. [1]"})
    void modelRefusalIsNormalizedToTheExactString(String modelOutput) {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenReturn(modelOutput);

        AnswerResult result = service.answer(QUERY);

        assertThat(result.answer()).isEqualTo("I don’t know.");
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.MODEL_DECLINED);
        assertThat(result.citations()).isEmpty();
        assertThat(result.llmCalled()).isTrue();
    }

    @Test
    void uncitedAnswerIsNeverReturned() {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenReturn("RBAC regulates access based on roles.");

        AnswerResult result = service.answer(QUERY);

        assertThat(result.answer()).isEqualTo(AnswerService.I_DONT_KNOW);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.UNCITED);
    }

    @Test
    void answerCitingOnlyUnknownSourcesIsRefused() {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenReturn("RBAC regulates access [4].");

        AnswerResult result = service.answer(QUERY);

        assertThat(result.refusalReason()).isEqualTo(RefusalReason.UNCITED);
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void partiallyUncitedAnswerIsRefused() {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenReturn(
                "RBAC regulates access to resources [1]. It was invented in 1992 by a famous researcher.");

        AnswerResult result = service.answer(QUERY);

        assertThat(result.answer()).isEqualTo(AnswerService.I_DONT_KNOW);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.UNCITED);
        assertThat(result.citations()).isEmpty();
    }

    @Test
    void sentenceWhoseOnlyMarkerIsInvalidMakesTheAnswerUncited() {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenReturn("RBAC regulates access [1]. Roles live in etcd [5].");

        assertThat(service.answer(QUERY).refusalReason()).isEqualTo(RefusalReason.UNCITED);
    }

    @Test
    void overLongAnswerIsRefusedInsteadOfTruncated() {
        retrieval(true, 0.33, 0.60, RBAC);
        String longAnswer = "RBAC regulates access to resources [1]. ".repeat(250);
        when(generator.generate(any())).thenReturn(longAnswer);

        AnswerResult result = service.answer(QUERY);

        assertThat(longAnswer.length()).isGreaterThan(CitationExtractor.MAX_ANSWER_CHARS);
        assertThat(result.answer()).isEqualTo(AnswerService.I_DONT_KNOW);
        assertThat(result.refusalReason()).isEqualTo(RefusalReason.TOO_LONG);
        assertThat(result.llmCalled()).isTrue();
    }

    @Test
    void answerAtTheLengthLimitIsAccepted() {
        retrieval(true, 0.33, 0.60, RBAC);
        String sentence = "RBAC regulates access to resources [1]. ";
        String answer = sentence.repeat(CitationExtractor.MAX_ANSWER_CHARS / sentence.length()).strip();
        when(generator.generate(any())).thenReturn(answer);

        AnswerResult result = service.answer(QUERY);

        assertThat(result.refused()).isFalse();
        assertThat(result.citations()).hasSize(1);
    }

    @Test
    void generationFailurePropagates() {
        retrieval(true, 0.33, 0.60, RBAC);
        when(generator.generate(any())).thenThrow(new AnswerGenerationException("down"));

        assertThatThrownBy(() -> service.answer(QUERY)).isInstanceOf(AnswerGenerationException.class);
    }

    @Test
    void abbreviateKeepsShortModelTextOnOneLogLine() {
        assertThat(AnswerService.abbreviate("Run `kubectl scale`.\nForged line\r\u0007"))
                .isEqualTo("Run `kubectl scale`.\\nForged line\\r?");
    }

    @Test
    void abbreviateEscapesUnicodeLineSeparatorsAndC1Controls() {
        // U+2028 / U+2029 / U+0085 are line terminators for many log viewers but not ASCII \p{Cntrl}
        assertThat(AnswerService.abbreviate("a b c\u0085d"))
                .isEqualTo("a?b?c?d")
                .doesNotContain(" ", " ", "\u0085");
    }

    @Test
    void abbreviateShortensLongModelText() {
        String abbreviated = AnswerService.abbreviate("x".repeat(500));

        assertThat(abbreviated).hasSize(120).endsWith("...");
    }
}
