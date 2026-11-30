package com.edupulse.retrievalpost.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Externalized configuration for post-retrieval (Story 4) mapped from APP_* environment variables.
 * Invalid values are replaced by the agreed defaults and logged as {@code WARN}, never silently.
 */
@ConfigurationProperties(prefix = "app")
public record RetrievalPostProperties(
        Rerank rerank,
        int tokenBudget,
        double similarityThreshold,
        double rerankScoreThreshold,
        Eval eval
) {

    private static final Logger log = LoggerFactory.getLogger(RetrievalPostProperties.class);

    public static final int DEFAULT_TOKEN_BUDGET = 2500;
    public static final double DEFAULT_SIMILARITY_THRESHOLD = 0.65;
    public static final double DEFAULT_RERANK_SCORE_THRESHOLD = 0.30;

    public RetrievalPostProperties {
        if (rerank == null) {
            rerank = Rerank.defaults();
        }
        if (tokenBudget <= 0) {
            tokenBudget = replaced("APP_TOKEN_BUDGET", tokenBudget, DEFAULT_TOKEN_BUDGET);
        }
        // 0 is valid for both thresholds: it disables the "I don't know." gate (useful while calibrating).
        if (!isUnitInterval(similarityThreshold)) {
            similarityThreshold = replaced("APP_SIMILARITY_THRESHOLD (expected 0..1)",
                    similarityThreshold, DEFAULT_SIMILARITY_THRESHOLD);
        }
        if (!isUnitInterval(rerankScoreThreshold)) {
            rerankScoreThreshold = replaced("APP_RERANK_SCORE_THRESHOLD (expected 0..1)",
                    rerankScoreThreshold, DEFAULT_RERANK_SCORE_THRESHOLD);
        }
        if (eval == null) {
            eval = new Eval(null, 0);
        }
    }

    private static boolean isUnitInterval(double value) {
        return !Double.isNaN(value) && value >= 0 && value <= 1;
    }

    private static <T> T replaced(String name, Object invalid, T fallback) {
        log.warn("Invalid {}={}; using default {}", name, invalid, fallback);
        return fallback;
    }

    /**
     * Cohere cross-encoder reranking settings.
     *
     * @param topN         candidates sent to the reranker
     * @param topK         results kept after reranking
     * @param cohereApiKey optional; when blank the reranker falls back to vector order
     * @param model        pinned Cohere rerank model version
     * @param timeoutMs    connect timeout and per-read socket timeout for the Cohere API call
     */
    public record Rerank(
            int topN,
            int topK,
            String cohereApiKey,
            String model,
            int timeoutMs
    ) {
        public static final int DEFAULT_TOP_N = 20;
        public static final int DEFAULT_TOP_K = 5;
        public static final String DEFAULT_MODEL = "rerank-v3.5";
        public static final int DEFAULT_TIMEOUT_MS = 3000;

        public Rerank {
            if (topN <= 0) {
                topN = replaced("APP_RERANK_TOP_N", topN, DEFAULT_TOP_N);
            }
            if (topK <= 0) {
                topK = replaced("APP_RERANK_TOP_K", topK, DEFAULT_TOP_K);
            }
            if (topK > topN) {
                topK = replaced("APP_RERANK_TOP_K (must be <= APP_RERANK_TOP_N=" + topN + ")", topK, topN);
            }
            cohereApiKey = cohereApiKey == null ? "" : cohereApiKey.trim();
            if (model == null || model.isBlank()) {
                model = DEFAULT_MODEL;
            }
            if (timeoutMs <= 0) {
                timeoutMs = replaced("APP_RERANK_TIMEOUT_MS", timeoutMs, DEFAULT_TIMEOUT_MS);
            }
        }

        static Rerank defaults() {
            return new Rerank(DEFAULT_TOP_N, DEFAULT_TOP_K, "", DEFAULT_MODEL, DEFAULT_TIMEOUT_MS);
        }

        public boolean hasApiKey() {
            return !cohereApiKey.isEmpty();
        }

        @Override
        public String toString() {
            return "Rerank[topN=" + topN + ", topK=" + topK + ", model=" + model
                    + ", timeoutMs=" + timeoutMs + ", cohereApiKey=" + (hasApiKey() ? "***" : "<empty>") + "]";
        }
    }

    /**
     * Evaluation harness settings (Story 4 — Task 4).
     *
     * @param goldenSetResource Spring resource location of the golden set
     * @param delayMs           pause between two golden questions; spaces out Cohere/Gemini calls for rate-limited
     *                          (trial) API keys. {@code 0} runs the questions back to back.
     */
    public record Eval(String goldenSetResource, long delayMs) {
        public static final String DEFAULT_GOLDEN_SET_RESOURCE = "classpath:eval/golden-set.json";
        public static final long MAX_DELAY_MS = 60_000;

        public Eval {
            if (goldenSetResource == null || goldenSetResource.isBlank()) {
                goldenSetResource = DEFAULT_GOLDEN_SET_RESOURCE;
            }
            if (delayMs < 0 || delayMs > MAX_DELAY_MS) {
                delayMs = replaced("APP_EVAL_DELAY_MS (expected 0.." + MAX_DELAY_MS + ")", delayMs, 0L);
            }
        }
    }
}
