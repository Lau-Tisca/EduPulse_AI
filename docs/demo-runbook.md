# EduPulse AI — Final Demo Runbook (Epic 1: RAG System)

**Demo Target:** December 8, 2026  
**Domain:** Cloud, DevOps & Kubernetes Knowledge Assistant  
**Stack:** Java 21 · Spring Boot 4.0.7 · Spring Cloud 2025.1.2 · Spring AI 2.0.0 · PostgreSQL (`pgvector`, 1536-dim HNSW) · Google AI Studio (`gemini-embedding-001` + `gemini-3.5-flash-lite`) · Cohere Rerank (`rerank-v3.5`)

---

## 1. Pre-Demo Checklist (5 Minutes Before Demo)

1. Verify `.env` exists (never committed to Git) and replaces all template placeholders with real values for the 4 mandatory secrets + optional Cohere key:
   - `POSTGRES_PASSWORD` *(replace `changeme`)*
   - `LLM_API_KEY` *(replace `your_gemini_key`)*
   - `VENDOR_WEBHOOK_SECRET` *(replace `your_hmac_secret`)*
   - `GATEWAY_API_KEY` *(min 16 chars, non-placeholder; generate with `openssl rand -hex 32`)*
   - `COHERE_API_KEY` *(optional; if empty, reranker logs warning and falls back to vector order)*
   - *(Tip for paced full eval with Cohere trial key)* `APP_EVAL_DELAY_MS=6000`
2. Build & start the 7-container stack:
   ```bash
   docker compose up -d --build
   docker compose ps
   ```
   Confirm all 7 containers (`pgvector`, `eureka-server`, `ingest-static`, `ingest-dynamic`, `retrieval-pre`, `retrieval-post`, `api-gateway`) report **`healthy`**.
3. Open **Eureka Dashboard** (localhost-only): `http://127.0.0.1:8761` — confirm all 5 Spring services (`API-GATEWAY`, `INGEST-STATIC`, `INGEST-DYNAMIC`, `RETRIEVAL-PRE`, `RETRIEVAL-POST`) are `UP`.
4. Import [postman/edupulse-rag.postman_collection.json](../postman/edupulse-rag.postman_collection.json) and [postman/edupulse-local.postman_environment.json](../postman/edupulse-local.postman_environment.json) in Postman, and populate **`gatewayApiKey`** (`GATEWAY_API_KEY`) and **`webhookSecret`** (`VENDOR_WEBHOOK_SECRET`).

---

## 2. Live Demo Flow (10–12 Minutes)

### Part A — Architecture & API Gateway Hardening (Laurențiu, ~2 min)
1. **Network isolation:** Show `docker compose ps` — only `api-gateway` (`8080`) is exposed publicly; `eureka-server` (`127.0.0.1:8761`) and `pgvector` (`127.0.0.1:5433`) bind to localhost only; the 4 RAG microservices expose zero host ports.
2. **Public healthchecks + security headers:** `GET http://localhost:8080/actuator/health` → `200 UP` with `X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Cache-Control: no-store`, and `X-Correlation-Id`.
3. **Edge API-Key enforcement:**
   - Missing or invalid `X-API-Key` on `POST /retrieval-post/answer` → `401 Unauthorized` JSON (`WWW-Authenticate: ApiKey`, `correlationId`).
   - Unknown Eureka service prefix `GET /eureka-server/actuator/health` → `404 Not Found` (`discovery.locator.enabled=false`).

### Part B — Story 1 (`ingest-static`) & Story 2 (`ingest-dynamic`) (Laurențiu, ~3 min)
*(All protected gateway calls in Parts B–D send `X-API-Key: <GATEWAY_API_KEY>`, configured at collection level in Postman.)*
1. **Static PDF ingestion & SHA-256 idempotency:**
   - `POST /ingest-static/ingest/static` with `{"filePath": "kubectl-quick-reference.pdf", "docId": "kubectl-quick-reference"}` or `{}` → returns `INGESTED` (`385` total chunks across the 4 Cloud/K8s PDFs, `512/64` token chunking, 7 metadata keys) on a fresh empty store before `ingest-dynamic`'s 30s watcher (`15s` initial delay) scans `/app/resources`, or `SKIPPED` if the watcher already indexed them during startup warm-up.
   - Re-run immediately → `SKIPPED` (`totalChunksCreated: 0`, zero duplicate vectors).
   - Negative check: `{"filePath": "non-existent-document.pdf"}` → `404 Not Found`.
2. **Dynamic web/GitHub ingestion & `is_latest` versioning:**
   - `POST /ingest-dynamic/ingest/dynamic/url` with `{"url": "https://kubernetes.io/docs/reference/access-authn-authz/rbac/", "docId": "k8s-rbac-official"}` → Jsoup boilerplate stripping + versioned indexing.
   - `GET /ingest-dynamic/ingest/dynamic/versions/k8s-rbac-official` → shows version history & `is_latest=true`.
3. **SSRF guardrails:**
   - `http://169.254.169.254/latest/meta-data/` → `403 Forbidden` (non-HTTPS / cloud metadata IP blocked).
   - `https://example.com/kubernetes/security` → `403 Forbidden` (`APP_INGEST_ALLOWED_DOMAINS` enforced).
4. **HMAC-verified webhook (public bypass at gateway, verified in `ingest-dynamic`):**
   - Invalid `X-Hub-Signature-256` (no `X-API-Key`) → `401 Unauthorized`.
   - Valid `X-Hub-Signature-256` (no `X-API-Key`) → `202 Accepted` + async PostgreSQL retry queue job ID.

### Part C — Story 3 (`retrieval-pre`) (Alex, ~2 min)
1. **Safe metadata filtering (`GET /retrieval-pre/filters/validate`):**
   - Empty filter → defaults to `is_latest=true`.
   - `source=kubectl-quick-reference.pdf&page=3,4&logic=OR` (or `doc_id=kubectl-quick-reference&page=3,4&logic=OR`) → typed `ValidatedFilter`.
   - `password=x` or `logic=XOR` → `400 Bad Request` listing allowlisted fields & operators.
2. **ReDoS-safe normalization (`GET /retrieval-pre/query/normalize`):**
   - `?q=Hi, can you please tell me how HPA works?` → `"how HPA works"`.
3. **External acronyms + Multi-Query + RRF (`POST /retrieval-pre/query/expand`):**
   - Expands `K8s`, `HPA`, `RBAC` from `classpath:acronyms.yml` (26 acronyms, including plurals such as `PVCs`), generates 3 Gemini variants (`1500ms` timeout with fallback), and fuses pgvector results with RRF (`k=60`, top 20).
   - Body: `{"query": "Hi, can you please explain how K8s HPA and RBAC work?", "filters": {"is_latest": "true"}}` (or without `filters`). Show `expandedQuery`, `variants`, `retrievalQueries` (4 queries), and `results[].matchedQueries` (chunks found by several queries rank first).
   - With `{"query": "How do I list pods with kubectl?", "filters": {"doc_id": "kubectl-quick-reference"}}`: only that document is returned, and `isLatestDefaultApplied: true` shows the automatic `is_latest == true`.
   - **Warm up before the demo:** send `/query/expand` once or twice. Gemini usually answers in 0.5–0.7 s, but the first call after startup (and occasionally a later one) exceeds 1500 ms. Then `multiQueryFallback: true` and only 1 query is searched. This is the designed fallback, so if it happens live, point it out rather than retrying.

### Part D — Story 4 (`retrieval-post`) & Full E2E RAG Pipeline (Antonio, ~3 min)
1. **Full E2E query (`POST /retrieval-post/answer`):**
   - `"Hi, can you please tell me how to roll back a K8s deployment with kubectl?"`
   - Show response: `retrieval.source = "RETRIEVAL_PRE"`, `expandedQuery` containing `Kubernetes`, Cohere `rerank-v3.5` top `20 → 5`, neighbor stitching within `2500` tokens, and grounded answer with inline `[1]` citations resolved to `docId`, `source`, `page`, `chunkIndex`.
2. **Filtered E2E query (`POST /retrieval-post/answer` with `{"query": "Which consensus algorithm forms the basis of etcd?", "filters": {"doc_id": "cncf-storage-landscape-whitepaper"}}`):**
   - Citations strictly constrained to the requested document; unknown filter field (`{"query": "What is a Pod?", "filters": {"password": "x"}}`) returns `400 Bad Request`.
3. **Out-of-scope guardrail:**
   - `"What is the recipe for chocolate chip cookies?"` and near-domain `"How much does an Amazon EC2 t3.micro instance cost per hour?"` → exact `"I don’t know."` (`refusalReason: "BELOW_THRESHOLD"`, `llmCalled: false`).
4. **Evaluation Harness (`POST /retrieval-post/eval/run`):**
   - Quick live smoke subset (`{"questionIds":["kubectl-001","oos-001"]}`) or full 38-question golden-set report showing all quality gates met (`Recall@5 >= 0.80`, `MRR >= 0.70`, `Faithfulness >= 0.90`, `10/10` exact out-of-scope refusals, `0` errors).

---

## 3. Reproducible Automated Test & Report Commands

### Full Maven Unit & Integration Test Suite (Exported JSON Reports)
```bash
mvn test
```
Generated JSON test reports (`JsonTestReportListener`):
- `api-gateway/target/test-reports/api-gateway-tests.json`
- `ingest-static/target/test-reports/ingest-static-tests.json`
- `ingest-dynamic/target/test-reports/ingest-dynamic-tests.json`
- `retrieval-pre/target/test-reports/retrieval-pre-tests.json`
- `retrieval-post/target/test-reports/retrieval-post-tests.json`

### Headless Newman Run (Unified E2E Postman Collection)
```bash
npx newman run postman/edupulse-rag.postman_collection.json \
  -e postman/edupulse-local.postman_environment.json \
  --env-var "gatewayApiKey=$GATEWAY_API_KEY" \
  --env-var "webhookSecret=$VENDOR_WEBHOOK_SECRET" \
  --timeout-request 600000 \
  -r cli,json --reporter-json-export postman/reports/edupulse-e2e-report.json
```
*(Pass `--folder "0. Health Checks & Gateway Security"` or `--folder "1. Ingestion (Static & Dynamic)"` for fast targeted demo runs.)*
