package com.edupulse.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * End-to-end WebFlux integration test verifying API-Key enforcement, public health/webhook bypasses,
 * header stripping, security response headers, correlation ID propagation, and disabled discovery locator.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "eureka.client.enabled=false",
                "app.gateway.auth.enabled=true",
                "app.gateway.auth.api-key=test-gateway-secret-123"
        }
)
class GatewaySecurityIntegrationTest {

    private static final String TEST_API_KEY = "test-gateway-secret-123";

    private static HttpServer stubUpstream;
    private static final AtomicInteger upstreamCalls = new AtomicInteger();
    private static final AtomicReference<String> lastUpstreamPath = new AtomicReference<>();
    private static final AtomicReference<String> lastUpstreamApiKey = new AtomicReference<>();
    private static final AtomicReference<String> lastUpstreamCorrelationId = new AtomicReference<>();
    private static final AtomicReference<String> lastUpstreamHmac = new AtomicReference<>();

    @LocalServerPort
    private int port;

    private final HttpClient httpClient = HttpClient.newHttpClient();

    private static synchronized void ensureStubUpstreamStarted() {
        if (stubUpstream != null) {
            return;
        }
        try {
            stubUpstream = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            stubUpstream.createContext("/", exchange -> {
                upstreamCalls.incrementAndGet();
                lastUpstreamPath.set(exchange.getRequestURI().getPath());
                lastUpstreamApiKey.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
                lastUpstreamCorrelationId.set(exchange.getRequestHeaders().getFirst("X-Correlation-Id"));
                lastUpstreamHmac.set(exchange.getRequestHeaders().getFirst("X-Hub-Signature-256"));

                int status = "/ingest/dynamic/webhook".equals(exchange.getRequestURI().getPath()) ? 202 : 200;
                byte[] responseBody = "{\"status\":\"UP\",\"ok\":true}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, responseBody.length);
                exchange.getResponseBody().write(responseBody);
                exchange.close();
            });
            stubUpstream.start();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start stub upstream HTTP server", ex);
        }
    }

    @AfterAll
    static synchronized void stopStubUpstream() {
        if (stubUpstream != null) {
            stubUpstream.stop(0);
            stubUpstream = null;
        }
    }

    @DynamicPropertySource
    static void overrideRouteUris(DynamicPropertyRegistry registry) {
        ensureStubUpstreamStarted();
        String upstreamUri = "http://127.0.0.1:" + stubUpstream.getAddress().getPort();
        registry.add("APP_GATEWAY_INGEST_DYNAMIC_URI", () -> upstreamUri);
        registry.add("APP_GATEWAY_RETRIEVAL_POST_URI", () -> upstreamUri);
    }

    @BeforeEach
    void resetStubState() {
        upstreamCalls.set(0);
        lastUpstreamPath.set(null);
        lastUpstreamApiKey.set(null);
        lastUpstreamCorrelationId.set(null);
        lastUpstreamHmac.set(null);
    }

    @Test
    void gatewayHealthIsPublicAndReturnsHardenedHeaders() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/actuator/health")).GET().build());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("\"status\":\"UP\"");
        assertSecurityHeaders(response);
        assertThat(response.headers().firstValue("X-Correlation-Id")).isPresent();
    }

    @Test
    void gatewayActuatorInfoRequiresApiKey() throws Exception {
        HttpResponse<String> unauth = send(HttpRequest.newBuilder(uri("/actuator/info")).GET().build());
        assertThat(unauth.statusCode()).isEqualTo(401);
        assertSecurityHeaders(unauth);

        HttpResponse<String> auth = send(HttpRequest.newBuilder(uri("/actuator/info"))
                .header("X-API-Key", TEST_API_KEY)
                .GET()
                .build());
        assertThat(auth.statusCode()).isEqualTo(200);
    }

    @Test
    void protectedRouteRejectsMissingAndInvalidApiKeyBeforeUpstream() throws Exception {
        HttpResponse<String> missing = send(HttpRequest.newBuilder(uri("/retrieval-post/answer"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"query\":\"test\"}"))
                .build());
        assertThat(missing.statusCode()).isEqualTo(401);
        assertThat(missing.body()).contains("Missing or invalid API key");
        assertSecurityHeaders(missing);
        assertThat(upstreamCalls.get()).isZero();

        HttpResponse<String> invalid = send(HttpRequest.newBuilder(uri("/retrieval-post/answer"))
                .header("Content-Type", "application/json")
                .header("X-API-Key", "wrong-secret")
                .POST(HttpRequest.BodyPublishers.ofString("{\"query\":\"test\"}"))
                .build());
        assertThat(invalid.statusCode()).isEqualTo(401);
        assertThat(upstreamCalls.get()).isZero();
    }

    @Test
    void protectedRouteWithValidApiKeyProxiesStripsSecretAndPropagatesCorrelationId() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/retrieval-post/answer"))
                .header("Content-Type", "application/json")
                .header("X-API-Key", TEST_API_KEY)
                .header("X-Correlation-Id", "e2e-trace-42")
                .POST(HttpRequest.BodyPublishers.ofString("{\"query\":\"What is K8s?\"}"))
                .build());

        assertThat(response.statusCode()).isEqualTo(200);
        assertSecurityHeaders(response);
        assertThat(response.headers().firstValue("X-Correlation-Id")).contains("e2e-trace-42");
        assertThat(upstreamCalls.get()).isEqualTo(1);
        assertThat(lastUpstreamPath.get()).isEqualTo("/answer");
        assertThat(lastUpstreamApiKey.get()).isNull();
        assertThat(lastUpstreamCorrelationId.get()).isEqualTo("e2e-trace-42");
    }

    @Test
    void webhookBypassesApiKeyAndForwardsHmacSignatureIntact() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/ingest-dynamic/ingest/dynamic/webhook"))
                .header("Content-Type", "application/json")
                .header("X-Hub-Signature-256", "sha256=deadbeef")
                .POST(HttpRequest.BodyPublishers.ofString("{\"url\":\"https://kubernetes.io/docs/\"}"))
                .build());

        assertThat(response.statusCode()).isEqualTo(202);
        assertSecurityHeaders(response);
        assertThat(upstreamCalls.get()).isEqualTo(1);
        assertThat(lastUpstreamPath.get()).isEqualTo("/ingest/dynamic/webhook");
        assertThat(lastUpstreamHmac.get()).isEqualTo("sha256=deadbeef");
    }

    @Test
    void downstreamHealthBypassesApiKey() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/ingest-dynamic/actuator/health"))
                .GET()
                .build());

        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(upstreamCalls.get()).isEqualTo(1);
        assertThat(lastUpstreamPath.get()).isEqualTo("/actuator/health");
    }

    @Test
    void unknownServicePrefixReturns404BecauseDiscoveryLocatorIsDisabled() throws Exception {
        HttpResponse<String> response = send(HttpRequest.newBuilder(uri("/eureka-server/actuator/health"))
                .header("X-API-Key", TEST_API_KEY)
                .GET()
                .build());

        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(upstreamCalls.get()).isZero();
    }

    private URI uri(String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static void assertSecurityHeaders(HttpResponse<String> response) {
        assertThat(response.headers().firstValue("X-Content-Type-Options")).contains("nosniff");
        assertThat(response.headers().firstValue("X-Frame-Options")).contains("DENY");
        assertThat(response.headers().firstValue("Referrer-Policy")).contains("no-referrer");
        assertThat(response.headers().firstValue("Cache-Control")).contains("no-store");
        assertThat(response.headers().firstValue("Permissions-Policy"))
                .contains("geolocation=(), microphone=(), camera=()");
    }
}
