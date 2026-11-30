package com.edupulse.retrievalpre.fusion;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Runs one pgvector search per query (in parallel), then fuses the ranked lists with RRF.
 * A failing query is skipped; if every query fails, {@link VectorSearchException} is thrown.
 */
@Component
public class MultiQueryRetriever {

    private static final Logger log = LoggerFactory.getLogger(MultiQueryRetriever.class);

    private final VectorStore vectorStore;
    private final int topKPerQuery;
    private final int fusedTopN;
    private final int rrfK;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public MultiQueryRetriever(VectorStore vectorStore,
                               @Value("${app.retrieval.top-k-per-query:20}") int topKPerQuery,
                               @Value("${app.retrieval.fused-top-n:20}") int fusedTopN,
                               @Value("${app.retrieval.rrf-k:60}") int rrfK) {
        if (topKPerQuery < 1 || fusedTopN < 1 || rrfK < 1) {
            throw new IllegalArgumentException("top-k-per-query, fused-top-n and rrf-k must all be >= 1");
        }
        this.vectorStore = vectorStore;
        this.topKPerQuery = topKPerQuery;
        this.fusedTopN = fusedTopN;
        this.rrfK = rrfK;
    }

    public List<RrfFusion.FusedDocument> retrieve(List<String> queries, Filter.Expression filter) {
        long startedAt = System.nanoTime();
        List<CompletableFuture<List<Document>>> searches = queries.stream()
                .map(q -> CompletableFuture.supplyAsync(() -> search(q, filter), executor))
                .toList();

        List<List<Document>> rankedLists = new ArrayList<>();
        int failures = 0;
        for (int i = 0; i < searches.size(); i++) {
            try {
                rankedLists.add(searches.get(i).join());
            } catch (RuntimeException e) {
                failures++;
                log.warn("Vector search failed for query #{}: {}", i + 1, String.valueOf(e.getCause()));
            }
        }
        if (rankedLists.isEmpty()) {
            throw new VectorSearchException("Vector search failed for all " + queries.size() + " queries");
        }

        List<RrfFusion.FusedDocument> fused = RrfFusion.fuse(rankedLists, rrfK, fusedTopN);
        log.info("RRF fusion done: queries={}, failedQueries={}, fused={}, latencyMs={}",
                queries.size(), failures, fused.size(), (System.nanoTime() - startedAt) / 1_000_000);
        return fused;
    }

    private List<Document> search(String query, Filter.Expression filter) {
        List<Document> docs = vectorStore.similaritySearch(SearchRequest.builder()
                .query(query)
                .topK(topKPerQuery)
                .similarityThresholdAll()
                .filterExpression(filter)
                .build());
        return docs == null ? List.of() : docs;
    }
}
