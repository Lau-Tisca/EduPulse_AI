package com.edupulse.retrievalpost.answer;

import com.edupulse.retrievalpost.answer.RelevanceGate.Relevance;
import com.edupulse.retrievalpost.pipeline.PipelineResult;
import com.edupulse.retrievalpost.pipeline.RetrievalPipeline;
import com.edupulse.retrievalpost.stitch.StitchedPassage;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Grounded answer generation with mandatory citations (Story 4 — Task 3).
 * <ol>
 *   <li>Retrieve, rerank and stitch the context ({@link RetrievalPipeline#context(String)}).</li>
 *   <li>Relevance gate: no context or best score below threshold → exact {@code "I don’t know."}, no LLM call.</li>
 *   <li>Generate with numbered sources; keep only valid {@code [n]} markers.</li>
 *   <li>An answer without a single valid citation, or a model refusal, becomes exact {@code "I don’t know."}.</li>
 * </ol>
 */
@Service
public class AnswerService {

    /** Exact refusal string required by the spec (typographic apostrophe U+2019). */
    public static final String I_DONT_KNOW = "I don’t know.";

    private static final Logger log = LoggerFactory.getLogger(AnswerService.class);

    private final RetrievalPipeline pipeline;
    private final RelevanceGate relevanceGate;
    private final AnswerPromptBuilder promptBuilder;
    private final AnswerGenerator generator;
    private final CitationExtractor citationExtractor;

    public AnswerService(RetrievalPipeline pipeline,
                         RelevanceGate relevanceGate,
                         AnswerPromptBuilder promptBuilder,
                         AnswerGenerator generator,
                         CitationExtractor citationExtractor) {
        this.pipeline = pipeline;
        this.relevanceGate = relevanceGate;
        this.promptBuilder = promptBuilder;
        this.generator = generator;
        this.citationExtractor = citationExtractor;
    }

    public AnswerResult answer(String query) {
        long startedAt = System.nanoTime();
        PipelineResult retrieved = pipeline.context(query);
        List<StitchedPassage> passages = retrieved.context().passages();
        Relevance relevance = relevanceGate.evaluate(retrieved.rerank());

        if (passages.isEmpty()) {
            return refuse(query, RefusalReason.NO_CONTEXT, relevance, retrieved, false, startedAt);
        }
        if (!relevance.passed()) {
            return refuse(query, RefusalReason.BELOW_THRESHOLD, relevance, retrieved, false, startedAt);
        }

        String raw = generator.generate(promptBuilder.build(query, passages));
        CitationExtractor.Extraction extraction = citationExtractor.extract(raw, passages.size());
        if (extraction.invalidMarkers() > 0) {
            log.warn("Removed {} citation marker(s) pointing to no source (sources={})",
                    extraction.invalidMarkers(), passages.size());
        }
        if (isRefusal(extraction.text())) {
            return refuse(query, RefusalReason.MODEL_DECLINED, relevance, retrieved, true, startedAt);
        }
        if (extraction.citedIds().isEmpty()) {
            log.warn("Model answer had no valid citation; returning refusal instead (answerChars={})", raw.length());
            return refuse(query, RefusalReason.UNCITED, relevance, retrieved, true, startedAt);
        }

        List<Citation> citations = extraction.citedIds().stream()
                .map(id -> Citation.of(id, passages.get(id - 1), retrieved.rerank().results()))
                .toList();
        long latencyMs = elapsedMs(startedAt);
        log.info("Answer returned: citations={}, sources={}, scoreType={}, score={}, threshold={}, latencyMs={}",
                citations.size(), passages.size(), relevance.scoreType(), relevance.score(),
                relevance.threshold(), latencyMs);
        return new AnswerResult(query, extraction.text(), false, null, citations, relevance, retrieved, true,
                latencyMs);
    }

    private static AnswerResult refuse(String query, RefusalReason reason, Relevance relevance,
                                       PipelineResult retrieved, boolean llmCalled, long startedAt) {
        long latencyMs = elapsedMs(startedAt);
        log.info("Answer refused: reason={}, scoreType={}, score={}, threshold={}, llmCalled={}, latencyMs={}",
                reason, relevance.scoreType(), relevance.score(), relevance.threshold(), llmCalled, latencyMs);
        return new AnswerResult(query, I_DONT_KNOW, true, reason, List.of(), relevance, retrieved, llmCalled,
                latencyMs);
    }

    /** Recognizes the model's refusal regardless of apostrophe style, case or trailing markers/punctuation. */
    static boolean isRefusal(String text) {
        String normalized = text.replaceAll("\\[\\d{1,3}]", "")
                .replace('’', '\'').replace('‘', '\'').replace('`', '\'').replace('´', '\'')
                .trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("i don't know") || normalized.startsWith("i do not know");
    }

    private static long elapsedMs(long startedAt) {
        return (System.nanoTime() - startedAt) / 1_000_000;
    }
}
