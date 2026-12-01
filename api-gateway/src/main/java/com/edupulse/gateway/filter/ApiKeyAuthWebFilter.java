package com.edupulse.gateway.filter;

import com.edupulse.gateway.config.GatewaySecurityProperties;
import com.edupulse.gateway.security.PublicRouteMatcher;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enforces constant-time {@code X-API-Key} authentication at the API Gateway edge across
 * all proxied routes and gateway-local endpoints (such as {@code /actuator/info}).
 * <ul>
 *   <li>Public health endpoints ({@code GET /actuator/health}, {@code GET /{service}/actuator/health})
 *       and {@code POST /ingest-dynamic/ingest/dynamic/webhook} (verified downstream via HMAC-SHA256)
 *       bypass API-Key verification.</li>
 *   <li>All other endpoints require a matching API key; fails closed with {@code 401 Unauthorized}
 *       when {@code GATEWAY_API_KEY} is missing or mismatched.</li>
 *   <li>Strips the API key header before forwarding to downstream services so credentials are never leaked.</li>
 * </ul>
 */
@Component
public class ApiKeyAuthWebFilter implements WebFilter, Ordered {

    private final GatewaySecurityProperties properties;
    private final JsonMapper jsonMapper;

    public ApiKeyAuthWebFilter(GatewaySecurityProperties properties) {
        this.properties = properties;
        this.jsonMapper = JsonMapper.builder().build();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpMethod method = exchange.getRequest().getMethod();
        String rawPath = exchange.getRequest().getURI().getRawPath();
        String appPath = exchange.getRequest().getPath().pathWithinApplication().value();
        String headerName = properties.getHeaderName();

        PublicRouteMatcher.AuthMode authMode = PublicRouteMatcher.routeAuthMode(method, rawPath, appPath);
        if (authMode != PublicRouteMatcher.AuthMode.PROTECTED) {
            exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, authMode.name());
            return chain.filter(stripApiKeyHeader(exchange, headerName));
        }

        if (!properties.isEnabled()) {
            exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, "AUTH_DISABLED");
            return chain.filter(stripApiKeyHeader(exchange, headerName));
        }

        String configuredKey = properties.getApiKey();
        if (configuredKey == null || configuredKey.isBlank()) {
            exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, "MISCONFIGURED_EMPTY_KEY");
            return writeUnauthorized(exchange, "Gateway authentication is not configured");
        }

        String providedKey = exchange.getRequest().getHeaders().getFirst(headerName);
        if (providedKey == null || providedKey.isBlank()) {
            exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, "MISSING_API_KEY");
            return writeUnauthorized(exchange, "Missing or invalid API key");
        }

        if (!constantTimeEquals(configuredKey, providedKey)) {
            exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, "INVALID_API_KEY");
            return writeUnauthorized(exchange, "Missing or invalid API key");
        }

        exchange.getAttributes().put(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR, "API_KEY_VALID");
        return chain.filter(stripApiKeyHeader(exchange, headerName));
    }

    private static ServerWebExchange stripApiKeyHeader(ServerWebExchange exchange, String headerName) {
        if (!exchange.getRequest().getHeaders().containsHeader(headerName)) {
            return exchange;
        }
        return exchange.mutate()
                .request(request -> request.headers(headers -> headers.remove(headerName)))
                .build();
    }

    /**
     * Compares SHA-256 digests of both secrets using {@link MessageDigest#isEqual}
     * so neither content nor length leaks via timing differences.
     */
    static boolean constantTimeEquals(String expected, String provided) {
        byte[] expectedDigest = sha256(expected);
        byte[] providedDigest = sha256(provided);
        return MessageDigest.isEqual(expectedDigest, providedDigest);
    }

    private static byte[] sha256(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return md.digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private Mono<Void> writeUnauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "ApiKey");

        Object correlationId = exchange.getAttributes().get(CorrelationAndAuditWebFilter.CORRELATION_ID_ATTR);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("timestamp", Instant.now().toString());
        body.put("status", HttpStatus.UNAUTHORIZED.value());
        body.put("error", HttpStatus.UNAUTHORIZED.getReasonPhrase());
        body.put("message", message);
        body.put("path", exchange.getRequest().getPath().pathWithinApplication().value());
        body.put("correlationId", correlationId);

        byte[] payload = jsonMapper.writeValueAsBytes(body);
        DataBuffer buffer = response.bufferFactory().wrap(payload);
        return response.writeWith(Mono.just(buffer));
    }
}
