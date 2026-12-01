package com.edupulse.retrievalpost.eval;

import com.edupulse.retrievalpost.answer.AnswerResult;
import com.edupulse.retrievalpost.answer.AnswerService;
import com.edupulse.retrievalpost.answer.RefusalReason;
import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.answer.RelevanceGate.ScoreType;
import com.edupulse.retrievalpost.pipeline.PipelineResult;
import com.edupulse.retrievalpost.rerank.RankedChunk;
import com.edupulse.retrievalpost.rerank.RerankFallbackReason;
import com.edupulse.retrievalpost.rerank.RerankResult;
import com.edupulse.retrievalpost.stitch.StitchedContext;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;

/** Builds {@link AnswerResult}s as returned by {@code AnswerService} for evaluation tests. */
final class AnswerFixtures {

    private static final StitchedPassage PASSAGE = new StitchedPassage(1, "kubectl-quick-reference", 1,
            "kubectl.pdf", List.of(7), List.of(10), List.of(10), 0.9, 0.8, 100, "kubectl rollout undo ...");

    private AnswerFixtures() {
    }

    static AnswerResult answered(String query, String answer, boolean reranked, RankedChunk... hits) {
        return new AnswerResult(query, answer, false, null, List.of(), relevance(reranked),
                pipeline(query, reranked, hits), true, 900);
    }

    /** Answer whose rerank step reports {@code fallbackVectorScore} explicitly (it can differ from the hits). */
    static AnswerResult answeredWithFallbackScore(String query, String answer, Double fallbackVectorScore,
                                                  RankedChunk... hits) {
        RerankResult rerank = new RerankResult(List.of(hits), true, null, "rerank-v3.5", 40, fallbackVectorScore);
        return new AnswerResult(query, answer, false, null, List.of(), relevance(true),
                new PipelineResult(query, 20, rerank, new StitchedContext(List.of(PASSAGE), 100, 2500, 0, true)),
                true, 900);
    }

    static AnswerResult refused(String query, RefusalReason reason, RankedChunk... hits) {
        return new AnswerResult(query, AnswerService.I_DONT_KNOW, true, reason, List.of(), relevance(true),
                pipeline(query, true, hits), false, 300);
    }

    private static Relevance relevance(boolean reranked) {
        return new Relevance(0.8, reranked ? ScoreType.RERANK : ScoreType.VECTOR, reranked ? 0.30 : 0.65, true);
    }

    private static PipelineResult pipeline(String query, boolean reranked, RankedChunk... hits) {
        RerankResult rerank = new RerankResult(List.of(hits), reranked,
                reranked ? null : RerankFallbackReason.API_ERROR, "rerank-v3.5", 40);
        return new PipelineResult(query, 20, rerank,
                new StitchedContext(List.of(PASSAGE), 100, 2500, 0, true));
    }
}
