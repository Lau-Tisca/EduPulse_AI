package com.edupulse.retrievalpost.config;

import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * Dedicated {@link RestClient} for {@code retrieval-pre}. The instance URL is resolved per call
 * ({@link com.edupulse.retrievalpost.retrieval.RetrievalPreClient}), so this client is not load-balanced and the
 * Cohere / Gemini clients are left untouched.
 */
@Configuration
public class RetrievalPreClientConfig {

    /**
     * A stopped container does not refuse connections, so a long connect timeout would delay the vector-search
     * fallback by the whole timeout. Connecting inside the Docker network or on localhost takes milliseconds.
     */
    static final int MAX_CONNECT_TIMEOUT_MS = 1000;

    @Bean
    public RestClient retrievalPreRestClient(RetrievalPreProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Duration.ofMillis(Math.min(properties.timeoutMs(), MAX_CONNECT_TIMEOUT_MS)));
        requestFactory.setReadTimeout(Duration.ofMillis(properties.timeoutMs()));

        return RestClient.builder()
                .requestFactory(requestFactory)
                .defaultHeader("Accept", MediaType.APPLICATION_JSON_VALUE)
                .build();
    }
}
