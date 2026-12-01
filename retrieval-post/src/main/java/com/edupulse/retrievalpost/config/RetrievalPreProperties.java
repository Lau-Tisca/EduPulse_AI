package com.edupulse.retrievalpost.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Where {@code retrieval-post} gets its rerank candidates from: {@code retrieval-pre}'s {@code POST /query/expand}
 * (filters → normalization → acronym expansion → multi-query → RRF), mapped from {@code APP_RETRIEVAL_PRE_*}.
 *
 * @param enabled   {@code false} skips retrieval-pre and searches pgvector directly (pre-Week 3 behaviour)
 * @param serviceId Eureka service id used to find a retrieval-pre instance
 * @param url       optional direct base URL (e.g. {@code http://localhost:8083}); when set, Eureka is not used
 * @param timeoutMs read timeout of the {@code /query/expand} call (the connect timeout is capped at 1 s)
 */
@ConfigurationProperties(prefix = "app.retrieval-pre")
public record RetrievalPreProperties(
        Boolean enabled,
        String serviceId,
        String url,
        int timeoutMs
) {

    private static final Logger log = LoggerFactory.getLogger(RetrievalPreProperties.class);

    public static final String DEFAULT_SERVICE_ID = "retrieval-pre";
    public static final int DEFAULT_TIMEOUT_MS = 8000;

    public RetrievalPreProperties {
        if (enabled == null) {
            enabled = Boolean.TRUE;
        }
        if (serviceId == null || serviceId.isBlank()) {
            serviceId = DEFAULT_SERVICE_ID;
        }
        url = url == null ? "" : url.trim();
        if (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        if (timeoutMs <= 0) {
            log.warn("Invalid APP_RETRIEVAL_PRE_TIMEOUT_MS={}; using default {}", timeoutMs, DEFAULT_TIMEOUT_MS);
            timeoutMs = DEFAULT_TIMEOUT_MS;
        }
    }

    public static RetrievalPreProperties defaults() {
        return new RetrievalPreProperties(true, DEFAULT_SERVICE_ID, "", DEFAULT_TIMEOUT_MS);
    }

    public boolean hasDirectUrl() {
        return !url.isEmpty();
    }
}
