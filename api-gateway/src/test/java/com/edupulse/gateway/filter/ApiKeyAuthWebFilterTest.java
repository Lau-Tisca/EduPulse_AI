package com.edupulse.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import com.edupulse.gateway.config.GatewaySecurityProperties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

class ApiKeyAuthWebFilterTest {

    private static GatewaySecurityProperties enabledProps(String key) {
        GatewaySecurityProperties props = new GatewaySecurityProperties();
        props.setEnabled(true);
        props.setApiKey(key);
        props.setHeaderName("X-API-Key");
        return props;
    }

    @Test
    void validApiKeyPassesAndStripsHeaderBeforeForwarding() {
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(enabledProps("super-secret-key"));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/retrieval-post/answer")
                        .header("X-API-Key", "super-secret-key")
                        .build());

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        WebFilterChain chain = ex -> {
            forwarded.set(ex);
            return Mono.empty();
        };

        filter.filter(exchange, chain).block();

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwarded.get().getRequest().getHeaders().getFirst("X-API-Key")).isNull();
        assertThat(exchange.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("API_KEY_VALID");
    }

    @Test
    void missingApiKeyReturns401JsonAndBlocksChain() {
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(enabledProps("super-secret-key"));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/retrieval-post/answer").build());
        exchange.getAttributes().put(CorrelationAndAuditWebFilter.CORRELATION_ID_ATTR, "corr-123");

        AtomicBoolean chainCalled = new AtomicBoolean(false);
        filter.filter(exchange, ex -> {
            chainCalled.set(true);
            return Mono.empty();
        }).block();

        assertThat(chainCalled.get()).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getHeaders().getFirst(HttpHeaders.WWW_AUTHENTICATE)).isEqualTo("ApiKey");
        assertThat(exchange.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("MISSING_API_KEY");
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(body).contains("\"status\":401", "\"correlationId\":\"corr-123\"", "Missing or invalid API key");
        assertThat(body).doesNotContain("super-secret-key");
    }

    @Test
    void wrongApiKeyReturns401AndBlocksChain() {
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(enabledProps("super-secret-key"));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/ingest-static/ingest/static")
                        .header("X-API-Key", "wrong-key")
                        .build());

        AtomicBoolean chainCalled = new AtomicBoolean(false);
        filter.filter(exchange, ex -> {
            chainCalled.set(true);
            return Mono.empty();
        }).block();

        assertThat(chainCalled.get()).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("INVALID_API_KEY");
    }

    @Test
    void emptyConfiguredKeyFailsClosedWith401() {
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(enabledProps("   "));
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/retrieval-pre/query/expand")
                        .header("X-API-Key", "anything")
                        .build());

        AtomicBoolean chainCalled = new AtomicBoolean(false);
        filter.filter(exchange, ex -> {
            chainCalled.set(true);
            return Mono.empty();
        }).block();

        assertThat(chainCalled.get()).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("MISCONFIGURED_EMPTY_KEY");
    }

    @Test
    void webhookAndHealthBypassAuthAndStripStrayKeyHeader() {
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(enabledProps("super-secret-key"));

        MockServerWebExchange webhook = MockServerWebExchange.from(
                MockServerHttpRequest.post("/ingest-dynamic/ingest/dynamic/webhook")
                        .header("X-Hub-Signature-256", "sha256=abc")
                        .header("X-API-Key", "stray")
                        .build());
        AtomicReference<ServerWebExchange> forwardedWebhook = new AtomicReference<>();
        filter.filter(webhook, ex -> {
            forwardedWebhook.set(ex);
            return Mono.empty();
        }).block();

        assertThat(forwardedWebhook.get()).isNotNull();
        assertThat(forwardedWebhook.get().getRequest().getHeaders().getFirst("X-Hub-Signature-256"))
                .isEqualTo("sha256=abc");
        assertThat(forwardedWebhook.get().getRequest().getHeaders().getFirst("X-API-Key")).isNull();
        assertThat(webhook.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("PUBLIC_WEBHOOK_HMAC");

        MockServerWebExchange health = MockServerWebExchange.from(
                MockServerHttpRequest.get("/retrieval-post/actuator/health").build());
        AtomicBoolean healthForwarded = new AtomicBoolean(false);
        filter.filter(health, ex -> {
            healthForwarded.set(true);
            return Mono.empty();
        }).block();
        assertThat(healthForwarded.get()).isTrue();
        assertThat(health.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("PUBLIC_HEALTH");
    }

    @Test
    void authDisabledAllowsProtectedRoute() {
        GatewaySecurityProperties props = enabledProps("");
        props.setEnabled(false);
        ApiKeyAuthWebFilter filter = new ApiKeyAuthWebFilter(props);

        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/retrieval-pre/filters/validate").build());
        AtomicBoolean forwarded = new AtomicBoolean(false);
        filter.filter(exchange, ex -> {
            forwarded.set(true);
            return Mono.empty();
        }).block();

        assertThat(forwarded.get()).isTrue();
        assertThat(exchange.getAttributes().get(CorrelationAndAuditWebFilter.AUTH_OUTCOME_ATTR))
                .isEqualTo("AUTH_DISABLED");
    }
}
