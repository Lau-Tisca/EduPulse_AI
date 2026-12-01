package com.edupulse.gateway.filter;

import java.net.InetSocketAddress;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Runs at highest precedence across ALL gateway requests (both proxied routes and
 * gateway-local endpoints such as {@code /actuator/**}) to:
 * <ol>
 *   <li>Validate or generate a safe {@code X-Correlation-Id} header (preventing CRLF/log injection).</li>
 *   <li>Propagate {@code X-Correlation-Id} to downstream microservices and echo it in the HTTP response.</li>
 *   <li>Emit a structured SLF4J audit log entry for every request (including 401 rejections and upstream failures).</li>
 * </ol>
 */
@Component
public class CorrelationAndAuditWebFilter implements WebFilter, Ordered {

    public static final String CORRELATION_ID_HEADER = "X-Correlation-Id";
    public static final String CORRELATION_ID_ATTR = "edupulse.correlationId";
    public static final String AUTH_OUTCOME_ATTR = "edupulse.authOutcome";

    private static final Logger log = LoggerFactory.getLogger(CorrelationAndAuditWebFilter.class);
    private static final Pattern SAFE_CORRELATION_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");
    private static final int MAX_LOGGED_PATH_LENGTH = 256;

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        long startNanos = System.nanoTime();
        String correlationId = resolveCorrelationId(
                exchange.getRequest().getHeaders().getFirst(CORRELATION_ID_HEADER));

        exchange.getAttributes().put(CORRELATION_ID_ATTR, correlationId);
        exchange.getResponse().getHeaders().set(CORRELATION_ID_HEADER, correlationId);

        ServerWebExchange mutated = exchange.mutate()
                .request(request -> request.headers(headers -> headers.set(CORRELATION_ID_HEADER, correlationId)))
                .build();

        return chain.filter(mutated)
                .doFinally(signal -> logAudit(mutated, correlationId, startNanos));
    }

    static String resolveCorrelationId(String incoming) {
        if (incoming != null && SAFE_CORRELATION_ID.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString();
    }

    private void logAudit(ServerWebExchange exchange, String correlationId, long startNanos) {
        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        int status = statusCode != null ? statusCode.value() : 0;
        String method = exchange.getRequest().getMethod() != null
                ? exchange.getRequest().getMethod().name()
                : "UNKNOWN";
        String path = sanitizeForLog(exchange.getRequest().getPath().pathWithinApplication().value());
        String authOutcome = String.valueOf(
                exchange.getAttributes().getOrDefault(AUTH_OUTCOME_ATTR, "UNKNOWN"));
        String clientIp = extractClientIp(exchange);

        if (status == 401 || status == 403 || status >= 500) {
            log.warn("gateway_audit correlationId={} method={} path={} status={} auth={} durationMs={} clientIp={}",
                    correlationId, method, path, status, authOutcome, durationMs, clientIp);
        } else {
            log.info("gateway_audit correlationId={} method={} path={} status={} auth={} durationMs={} clientIp={}",
                    correlationId, method, path, status, authOutcome, durationMs, clientIp);
        }
    }

    private static String extractClientIp(ServerWebExchange exchange) {
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }

    private static String sanitizeForLog(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(value.length(), MAX_LOGGED_PATH_LENGTH));
        for (int i = 0; i < value.length() && sb.length() < MAX_LOGGED_PATH_LENGTH; i++) {
            char c = value.charAt(i);
            if (c >= 0x20 && c != 0x7F) {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.toString();
    }
}
