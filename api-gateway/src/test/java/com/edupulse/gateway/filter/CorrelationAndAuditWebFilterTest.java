package com.edupulse.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class CorrelationAndAuditWebFilterTest {

    private final CorrelationAndAuditWebFilter filter = new CorrelationAndAuditWebFilter();

    @Test
    void preservesValidIncomingCorrelationId() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health")
                        .header(CorrelationAndAuditWebFilter.CORRELATION_ID_HEADER, "demo-trace_01.a")
                        .build());

        AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
        filter.filter(exchange, ex -> {
            forwarded.set(ex);
            return Mono.empty();
        }).block();

        assertThat(exchange.getResponse().getHeaders().getFirst(CorrelationAndAuditWebFilter.CORRELATION_ID_HEADER))
                .isEqualTo("demo-trace_01.a");
        assertThat(forwarded.get().getRequest().getHeaders().getFirst(CorrelationAndAuditWebFilter.CORRELATION_ID_HEADER))
                .isEqualTo("demo-trace_01.a");
    }

    @Test
    void generatesUuidWhenMissingOrUnsafeCorrelationIdProvided() {
        String missing = CorrelationAndAuditWebFilter.resolveCorrelationId(null);
        String crlf = CorrelationAndAuditWebFilter.resolveCorrelationId("bad\r\ninjected");
        String spaces = CorrelationAndAuditWebFilter.resolveCorrelationId("bad header value");
        String tooLong = CorrelationAndAuditWebFilter.resolveCorrelationId("a".repeat(65));

        assertThat(missing).matches("^[0-9a-f-]{36}$");
        assertThat(crlf).matches("^[0-9a-f-]{36}$");
        assertThat(spaces).matches("^[0-9a-f-]{36}$");
        assertThat(tooLong).matches("^[0-9a-f-]{36}$");
    }
}
