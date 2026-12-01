package com.edupulse.retrievalpost.retrieval;

import com.edupulse.retrievalpost.config.RetrievalPreProperties;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.LoadBalancerClient;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

/**
 * Calls {@code retrieval-pre}'s {@code POST /query/expand} (filters → normalization → acronym expansion →
 * multi-query → RRF fusion). The instance is found through Eureka ({@code APP_RETRIEVAL_PRE_SERVICE_ID}) unless a
 * direct {@code APP_RETRIEVAL_PRE_URL} is configured.
 * <ul>
 *   <li>{@code 400} from retrieval-pre → {@link RetrievalPreRejectedException} (invalid client input).</li>
 *   <li>Anything else that goes wrong → {@link RetrievalPreUnavailableException}.</li>
 * </ul>
 */
@Component
public class RetrievalPreClient {

    private static final Logger log = LoggerFactory.getLogger(RetrievalPreClient.class);

    static final String EXPAND_PATH = "/query/expand";
    private static final int MAX_DETAIL_CHARS = 300;

    private final RestClient restClient;
    private final ObjectProvider<LoadBalancerClient> loadBalancer;
    private final RetrievalPreProperties properties;

    public RetrievalPreClient(@Qualifier("retrievalPreRestClient") RestClient restClient,
                              ObjectProvider<LoadBalancerClient> loadBalancer,
                              RetrievalPreProperties properties) {
        this.restClient = restClient;
        this.loadBalancer = loadBalancer;
        this.properties = properties;
    }

    public ExpandResponse expand(String query, Map<String, String> filters) {
        String url = baseUrl() + EXPAND_PATH;
        long startedAt = System.nanoTime();
        ExpandResponse response;
        try {
            response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new ExpandRequest(query, filters == null || filters.isEmpty() ? null : filters))
                    .retrieve()
                    .body(ExpandResponse.class);
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 400) {
                throw new RetrievalPreRejectedException(detailOf(ex));
            }
            throw new RetrievalPreUnavailableException(
                    "retrieval-pre returned HTTP " + ex.getStatusCode().value(), ex);
        } catch (RestClientException ex) {
            throw new RetrievalPreUnavailableException("retrieval-pre call failed: " + ex.getMessage(), ex);
        }
        if (response == null || response.results() == null) {
            throw new RetrievalPreUnavailableException("retrieval-pre returned no results list");
        }
        log.info("retrieval-pre candidates received: results={}, queries={}, multiQueryFallback={}, latencyMs={}",
                response.results().size(),
                response.retrievalQueries() == null ? 0 : response.retrievalQueries().size(),
                response.multiQueryFallback(), (System.nanoTime() - startedAt) / 1_000_000);
        return response;
    }

    private String baseUrl() {
        if (properties.hasDirectUrl()) {
            return properties.url();
        }
        LoadBalancerClient client = loadBalancer.getIfAvailable();
        if (client == null) {
            throw new RetrievalPreUnavailableException("No load balancer available to find " + properties.serviceId());
        }
        ServiceInstance instance;
        try {
            instance = client.choose(properties.serviceId());
        } catch (RuntimeException ex) {
            throw new RetrievalPreUnavailableException("Service discovery failed for " + properties.serviceId(), ex);
        }
        if (instance == null) {
            throw new RetrievalPreUnavailableException("No " + properties.serviceId() + " instance registered");
        }
        String uri = instance.getUri().toString();
        return uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
    }

    /**
     * retrieval-pre answers {@code 400} with {@code {"message": "...", "validFields": [...]}}; an RFC 9457
     * {@code detail} is accepted too. Control characters are removed before the text is passed on.
     */
    private static String detailOf(RestClientResponseException ex) {
        String detail = null;
        try {
            Map<?, ?> body = ex.getResponseBodyAs(Map.class);
            if (body != null) {
                Object text = body.get("detail") instanceof String ? body.get("detail") : body.get("message");
                detail = text instanceof String s ? s : null;
            }
        } catch (RuntimeException ignored) {
            // not a JSON object; the generic message below is used
        }
        if (detail == null || detail.isBlank()) {
            return "retrieval-pre rejected the request";
        }
        detail = detail.replaceAll("\\p{Cntrl}", " ").trim();
        return detail.length() <= MAX_DETAIL_CHARS ? detail : detail.substring(0, MAX_DETAIL_CHARS - 3) + "...";
    }

    /** Body of {@code POST /query/expand}; {@code filters} uses the fields of retrieval-pre's /filters/validate. */
    record ExpandRequest(String query, Map<String, String> filters) {
    }

    /** The parts of retrieval-pre's expand response that retrieval-post uses. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ExpandResponse(
            String expandedQuery,
            List<String> variants,
            Boolean multiQueryFallback,
            List<String> retrievalQueries,
            List<Candidate> results
    ) {
    }

    /** One RRF-fused chunk; {@code vectorScore} is its best cosine similarity across the searched queries. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Candidate(
            String id,
            String text,
            Map<String, Object> metadata,
            Double rrfScore,
            Double vectorScore,
            Integer matchedQueries
    ) {
    }
}
