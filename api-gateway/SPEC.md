# `api-gateway` — Technical Specification (Edge Security & Routing)

- **Owner:** Laurențiu (PM & Architect) — **Branch:** `feat/week3-gateway-hardening`
- **Service Name:** `api-gateway` (`server.port: ${SERVER_PORT:8080}`)
- **Exposure:** Sole public host port (`8080:8080`) in `docker-compose.yml`. All four RAG microservices expose no host ports and are reachable exclusively through `api-gateway`.
- **Service Discovery:** Resolves downstream services (`lb://ingest-static`, `lb://ingest-dynamic`, `lb://retrieval-pre`, `lb://retrieval-post`) via Eureka (`eureka-server` on `127.0.0.1:8761`).

---

## Configuration & Numeric Targets

| Parameter | Default | Env Variable |
|---|---|---|
| Server Port | `8080` | `SERVER_PORT` |
| Eureka Registry URI | `http://localhost:8761/eureka/` | `EUREKA_URI` |
| API-Key Auth Enabled | `true` | `APP_GATEWAY_AUTH_ENABLED` |
| Gateway API Key | *(required in Compose)* | `GATEWAY_API_KEY` |
| API Key Request Header | `X-API-Key` | `APP_GATEWAY_API_KEY_HEADER` |
| Upstream Connect Timeout | `5000` ms | `APP_GATEWAY_CONNECT_TIMEOUT_MS` |
| Upstream Response Timeout | `10m` | `APP_GATEWAY_RESPONSE_TIMEOUT` |
| Eureka Discovery Locator | `false` *(hardcoded)* | — |

> **Fail-Fast & Fail-Closed:** `docker-compose.yml` fails fast at startup if `GATEWAY_API_KEY` is missing or empty. In addition, `GatewaySecurityProperties.validateOnStartup()` throws `IllegalStateException` at Spring startup (including local IntelliJ runs) whenever `APP_GATEWAY_AUTH_ENABLED=true` and `GATEWAY_API_KEY` is empty, shorter than `16` characters, or a known placeholder (`your_gateway_api_key`, `changeme`, etc.). Generate a key with `openssl rand -hex 32`.

### Optional Route URI Overrides
For local non-Eureka runs or integration tests, each route target can be overridden via environment variables (all default to Eureka `lb://` URIs): `APP_GATEWAY_INGEST_STATIC_URI`, `APP_GATEWAY_INGEST_DYNAMIC_URI`, `APP_GATEWAY_RETRIEVAL_PRE_URI`, `APP_GATEWAY_RETRIEVAL_POST_URI`.

---

## Routing & Public vs. Protected Matrix

`spring.cloud.gateway.server.webflux.discovery.locator.enabled` is explicitly set to **`false`** so only the 4 curated explicit routes exist (unknown Eureka service IDs such as `/eureka-server/**` return `404 Not Found`):

| Route ID | Gateway Path Predicate | Upstream Target | Filter |
|---|---|---|---|
| `ingest-static` | `/ingest-static/**` | `lb://ingest-static` | `StripPrefix=1` |
| `ingest-dynamic` | `/ingest-dynamic/**` | `lb://ingest-dynamic` | `StripPrefix=1` |
| `retrieval-pre` | `/retrieval-pre/**` | `lb://retrieval-pre` | `StripPrefix=1` |
| `retrieval-post` | `/retrieval-post/**` | `lb://retrieval-post` | `StripPrefix=1` |

### Authentication Rules (`ApiKeyAuthWebFilter` + `PublicRouteMatcher`)

Implemented as Spring WebFlux `WebFilter`s (not merely `GlobalFilter`s) so security applies uniformly to **both** proxied routes **and** gateway-local endpoints (e.g., `/actuator/info`):

| Endpoint | Method | Gateway Auth | Reason |
|---|---|---|---|
| `/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness` | `GET` | Public (`noauth`) | Docker healthchecks & probes |
| `/{service}/actuator/health` (`ingest-static`, `ingest-dynamic`, `retrieval-pre`, `retrieval-post`) | `GET` | Public (`noauth`) | Health monitoring via gateway |
| `/ingest-dynamic/ingest/dynamic/webhook` | `POST` | Public (`noauth`) | Authenticated downstream via `X-Hub-Signature-256` HMAC-SHA256 |
| `/actuator/info` & all other routes (`/ingest-static/ingest/static`, `/ingest-static/ingest/static/upload`, `/ingest-dynamic/ingest/dynamic/url`, `/ingest-dynamic/ingest/dynamic/versions/**`, `/retrieval-pre/**`, `/retrieval-post/**`) | Any | **Required (`X-API-Key`)** | Edge protection |

### Hardening Controls
1. **Constant-Time Key Verification:** Compares SHA-256 digests of the configured and provided keys using `MessageDigest.isEqual(...)` so neither key bytes nor key length leak via timing side-channels.
2. **Strict Path Traversal & Ambiguity Guard:** `PublicRouteMatcher` inspects both raw URI path and normalized application path and never matches paths containing `..`, `//`, `\`, `;`, `\0`, `%2e`, `%2f`, `%5c`, or `%00`.
3. **Credential Stripping:** `X-API-Key` is stripped from the mutated downstream request before forwarding so internal microservices never receive or accidentally log the gateway secret.
4. **Hardened Response Headers (`SecurityHeadersWebFilter`):** Attaches `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, and `Permissions-Policy: geolocation=(), microphone=(), camera=()` to every response (including `401` and `404`).
5. **Correlation ID & Structured Audit Logging (`CorrelationAndAuditWebFilter`):** Validates incoming `X-Correlation-Id` against `^[A-Za-z0-9._-]{1,64}$` (preventing CRLF/log injection) or generates a UUID, echoes it on responses, propagates it downstream, and logs `gateway_audit correlationId=... method=... path=... status=... auth=... durationMs=... clientIp=...` on completion (never logging secrets).
6. **10-Minute Configurable Response Timeout:** Supports long-running golden-set evaluation runs (`POST /retrieval-post/eval/run`) even when paced with `APP_EVAL_DELAY_MS=6000`.

---

## API Examples

### Unauthenticated Protected Request (`401 Unauthorized`)
```bash
curl -i -X POST http://localhost:8080/retrieval-post/answer \
  -H "Content-Type: application/json" \
  -d '{"query":"How does Kubernetes RBAC work?"}'
```

### Authenticated Request (`200 OK`)
```bash
curl -X POST http://localhost:8080/retrieval-post/answer \
  -H "Content-Type: application/json" \
  -H "X-API-Key: $GATEWAY_API_KEY" \
  -d '{"query":"Hi, can you please tell me how to roll back a K8s deployment with kubectl?"}'
```

### Public Webhook Request (HMAC-SHA256 Only, No `X-API-Key`)
```bash
BODY='{"url":"https://github.com/kubernetes/website/blob/main/content/en/docs/concepts/overview/_index.md","docId":"k8s-overview"}'
SIG="sha256=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$VENDOR_WEBHOOK_SECRET" -hex | awk '{print $2}')"

curl -X POST http://localhost:8080/ingest-dynamic/ingest/dynamic/webhook \
  -H "Content-Type: application/json" \
  -H "X-Hub-Signature-256: $SIG" \
  -d "$BODY"
```

---

## Testing & Exported Reports
- Run module tests: `mvn test -pl api-gateway`
- Covers `GatewaySecurityPropertiesTest`, `PublicRouteMatcherTest`, `ApiKeyAuthWebFilterTest`, `CorrelationAndAuditWebFilterTest`, `GatewaySecurityIntegrationTest` (full Netty WebFlux + stub upstream integration), and `ApiGatewayApplicationTests`.
- Exports JSON report via `JsonTestReportListener` to `api-gateway/target/test-reports/api-gateway-tests.json`.
