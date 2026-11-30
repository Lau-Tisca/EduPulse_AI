package com.edupulse.retrievalpost.retrieval;

import com.edupulse.retrievalpost.config.RetrievalPostProperties;
import com.edupulse.retrievalpost.config.RetrievalPreProperties;
import com.edupulse.retrievalpost.exception.CandidateRetrievalException;
import com.edupulse.retrievalpost.exception.InvalidQueryException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.filter.FilterExpressionBuilder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Supplies the rerank candidates for a query.
 * <ol>
 *   <li>Default: {@code retrieval-pre} {@code POST /query/expand} — metadata filters, normalization, acronym
 *       expansion, multi-query variants and RRF fusion (top {@code APP_RERANK_TOP_N}).</li>
 *   <li>Fallback when retrieval-pre is disabled ({@code APP_RETRIEVAL_PRE_ENABLED=false}) or unavailable and the
 *       client sent no filters: direct pgvector search for the raw query, latest versions only
 *       ({@code is_latest == true}), ordered by descending cosine similarity.</li>
 * </ol>
 * Filters are only understood by retrieval-pre, so a request with filters fails ({@code 503}) instead of silently
 * ignoring them; a {@code 400} from retrieval-pre is passed on as {@code 400}.
 */
@Component
public class CandidateRetriever {

    private static final Logger log = LoggerFactory.getLogger(CandidateRetriever.class);
    private static final Filter.Expression LATEST_ONLY = new FilterExpressionBuilder().eq("is_latest", true).build();

    /** {@code retrieval.fallbackReason} when retrieval-pre could not be used. */
    public static final String RETRIEVAL_PRE_UNAVAILABLE = "RETRIEVAL_PRE_UNAVAILABLE";

    private final VectorStore vectorStore;
    private final RetrievalPreClient retrievalPreClient;
    private final boolean retrievalPreEnabled;
    private final int topN;

    @Autowired
    public CandidateRetriever(VectorStore vectorStore, RetrievalPreClient retrievalPreClient,
                              RetrievalPostProperties properties, RetrievalPreProperties preProperties) {
        this.vectorStore = vectorStore;
        this.retrievalPreClient = retrievalPreClient;
        this.retrievalPreEnabled = preProperties.enabled();
        this.topN = properties.rerank().topN();
    }

    /** Vector search only (retrieval-pre disabled). */
    public CandidateRetriever(VectorStore vectorStore, RetrievalPostProperties properties) {
        this(vectorStore, null, properties, new RetrievalPreProperties(false, null, null, 0));
    }

    /**
     * @param filters optional metadata filters in retrieval-pre's {@code /filters/validate} format
     * @throws InvalidQueryException       retrieval-pre rejected the filters, or filters were sent while
     *                                     retrieval-pre is disabled
     * @throws CandidateRetrievalException no candidate source is available
     */
    public CandidateSet retrieve(String query, Map<String, String> filters) {
        boolean hasFilters = filters != null && !filters.isEmpty();
        if (!retrievalPreEnabled) {
            if (hasFilters) {
                throw new InvalidQueryException("filters need retrieval-pre, which is disabled (APP_RETRIEVAL_PRE_ENABLED)");
            }
            return CandidateSet.vectorSearch(vectorSearch(query), null);
        }

        RetrievalPreClient.ExpandResponse expanded;
        try {
            expanded = retrievalPreClient.expand(query, filters);
        } catch (RetrievalPreRejectedException ex) {
            log.info("retrieval-pre rejected the request: {}", ex.getMessage());
            throw new InvalidQueryException(ex.getMessage());
        } catch (RetrievalPreUnavailableException ex) {
            if (hasFilters) {
                throw new CandidateRetrievalException(
                        "retrieval-pre is unavailable and filters cannot be applied without it", ex);
            }
            // the details (instance address, error) stay in the log; clients only see a stable code
            log.warn("retrieval-pre unavailable, falling back to direct vector search: {}", ex.getMessage());
            return CandidateSet.vectorSearch(vectorSearch(query), RETRIEVAL_PRE_UNAVAILABLE);
        }

        List<Document> documents = toDocuments(expanded.results());
        log.info("Candidates from retrieval-pre: candidates={}, queries={}, multiQueryFallback={}, maxVectorScore={}",
                documents.size(), expanded.retrievalQueries() == null ? 0 : expanded.retrievalQueries().size(),
                expanded.multiQueryFallback(), maxScore(documents));
        return new CandidateSet(documents, CandidateSource.RETRIEVAL_PRE, null, expanded.expandedQuery(),
                expanded.retrievalQueries(), expanded.multiQueryFallback());
    }

    /** Candidates without metadata filters (equivalent to {@code retrieve(query, Map.of())}). */
    public CandidateSet retrieve(String query) {
        return retrieve(query, Map.of());
    }

    /** Direct pgvector search: top {@code APP_RERANK_TOP_N} latest chunks for the raw query. */
    public List<Document> vectorSearch(String query) {
        SearchRequest request = SearchRequest.builder()
                .query(query)
                .topK(topN)
                .similarityThresholdAll()
                .filterExpression(LATEST_ONLY)
                .build();

        long startedAt = System.nanoTime();
        List<Document> candidates;
        try {
            candidates = vectorStore.similaritySearch(request);
        } catch (RuntimeException ex) {
            throw new CandidateRetrievalException("Vector search failed: " + ex.getMessage(), ex);
        }
        if (candidates == null) {
            candidates = List.of();
        }
        long latencyMs = (System.nanoTime() - startedAt) / 1_000_000;
        log.info("Vector candidates retrieved: topN={}, found={}, topScore={}, latencyMs={}",
                topN, candidates.size(), candidates.isEmpty() ? null : candidates.getFirst().getScore(), latencyMs);
        return candidates;
    }

    /**
     * Highest non-null score among the documents, or {@code null} if none has one. RRF order is not score order,
     * so the first document's score is not necessarily the best.
     */
    static Double maxScore(List<Document> documents) {
        return documents.stream()
                .map(Document::getScore)
                .filter(Objects::nonNull)
                .max(Double::compare)
                .orElse(null);
    }

    /**
     * RRF order is kept. Each document's score is the candidate's best cosine similarity, so the vector relevance
     * gate ({@code APP_SIMILARITY_THRESHOLD}) keeps its scale when Cohere falls back. Candidates without id or text
     * are skipped; null metadata values are dropped (Spring AI documents do not accept them).
     */
    static List<Document> toDocuments(List<RetrievalPreClient.Candidate> candidates) {
        List<Document> documents = new ArrayList<>(candidates.size());
        int skipped = 0;
        for (RetrievalPreClient.Candidate candidate : candidates) {
            if (candidate == null || candidate.id() == null || candidate.id().isBlank()
                    || candidate.text() == null || candidate.text().isBlank()) {
                skipped++;
                continue;
            }
            Map<String, Object> metadata = new HashMap<>();
            if (candidate.metadata() != null) {
                candidate.metadata().forEach((key, value) -> {
                    if (key != null && value != null) {
                        metadata.put(key, value);
                    }
                });
            }
            documents.add(Document.builder()
                    .id(candidate.id())
                    .text(candidate.text())
                    .metadata(metadata)
                    .score(candidate.vectorScore())
                    .build());
        }
        if (skipped > 0) {
            log.warn("Skipped {} retrieval-pre candidate(s) without id or text", skipped);
        }
        return documents;
    }
}
