# `retrieval-pre` — Technical Specification (Story 3)

- **Owner:** Alex — **Branch:** `feat/retrieval-pre`
- **Epic 1 Scope:** **Story 3 Complete (Tasks 1, 2, 3, 4)** (per `epic1_team_plan.md`)
- **Service Name:** `retrieval-pre` (`server.port: ${SERVER_PORT:8083}`)
- **Schema Role:** `spring.ai.vectorstore.pgvector.initialize-schema=false` (waits for `ingest-static` healthy).
- **Gateway Auth:** Every call through `api-gateway` (`:8080`) requires `X-API-Key: <GATEWAY_API_KEY>` (value from `.env`); only `GET /retrieval-pre/actuator/health` is public. `api-gateway` strips `X-API-Key` before forwarding, and internal service-to-service calls from `retrieval-post` over `edupulse-net` reach `retrieval-pre` directly via Eureka without `X-API-Key`.

---

## Numeric & Configuration Targets
| Parameter | Default | Env Variable |
|---|---|---|
| Server Port | `8083` | `SERVER_PORT` |
| PostgreSQL JDBC URL | `jdbc:postgresql://localhost:5432/edupulse` *(Compose: `pgvector:5432`)* | `SPRING_DATASOURCE_URL` |
| PostgreSQL Credentials | `postgres` / *(required in Compose)* | `POSTGRES_USER` / `POSTGRES_PASSWORD` |
| Eureka Registry URI | `http://localhost:8761/eureka/` *(Compose: `eureka-server:8761`)* | `EUREKA_URI` |
| Google AI Studio API Key | *(required in Compose)* | `LLM_API_KEY` |
| Chat / Embedding Models | `gemini-3.5-flash-lite` / `gemini-embedding-001` | `LLM_CHAT_MODEL` / `LLM_EMBEDDING_MODEL` |
| Embedding Dimensions | `1536` | `EMBEDDING_DIMENSIONS` |
| Multi-Query Variants | `3` | `APP_MULTI_QUERY_VARIANTS` |
| Multi-Query Timeout | `1500` ms | `APP_MULTI_QUERY_TIMEOUT_MS` |
| Acronyms Dictionary | `classpath:acronyms.yml` | `APP_ACRONYMS_RESOURCE` |
| pgvector hits per query (before RRF) | `20` | `APP_RETRIEVAL_TOP_K_PER_QUERY` |
| Fused candidates returned | `20` | `APP_RERANK_TOP_N` |
| RRF constant `k` | `60` | `APP_RRF_K` |

---

## Story 3 Tasks & Acceptance Criteria

### Task 1 — Safe Metadata Filtering
- Parse URL filter parameters into a strongly-typed `ValidatedFilter` object (never concatenate raw strings into vector store queries).
- Enforce a strict field whitelist (`doc_id`, `version`, `source`, `page`, `is_latest`) and operator whitelist (`EQ`, `IN`, `AND`, `OR`).
- Return `400 Bad Request` with a clear JSON error listing valid fields and operators when invalid filters are supplied.
- Null/empty filter falls through cleanly to default retrieval (`is_latest=true`).
- Include Postman collection at `retrieval-pre/postman/retrieval-pre-filters.postman_collection.json`.

### Task 2 — Query Normalization
- Ordered pipeline of precompiled (`static final Pattern`), idempotent, ReDoS-safe regex rules.
- Strip polite conversational prefixes (e.g., `"Hi, can you please tell me..."`, `"Could you explain..."`) and trailing question marks/whitespace.
- Preserve and log the raw original query alongside the normalized query via `SLF4J`.
- Parameterized JUnit test suite with `>= 15` test cases plus an adversarial ReDoS input test asserting `< 50 ms` completion.

### Task 3 — External Acronym Expansion
- Load Cloud/DevOps/Kubernetes acronyms from `classpath:acronyms.yml` (`K8s`, `CNI`, `RBAC`, `PVC`, `HPA`, `CRD`, `OCI`, `TLS`, etc.).
- Expand recognized acronyms cleanly without altering unknown tokens.

### Task 4 — Multi-Query Expansion with RRF Fusion
- Generate `APP_MULTI_QUERY_VARIANTS=3` query variants using `gemini-3.5-flash-lite` within `APP_MULTI_QUERY_TIMEOUT_MS=1500` ms (graceful fallback to single normalized query on timeout/error).
- Fuse candidate retrieval results using Reciprocal Rank Fusion (RRF).

---

## Endpoints

All paths below are relative to the service; through `api-gateway` (`:8080`) prefix them with `/retrieval-pre` and include `X-API-Key: <GATEWAY_API_KEY>` (except `GET /retrieval-pre/actuator/health`).

### `GET /filters/validate`
Validates metadata filters sent as URL parameters and returns the parsed `ValidatedFilter`.

| Parameter | Type | Notes |
|---|---|---|
| `doc_id` | text | e.g. `kubectl-quick-reference` (no `.pdf`) |
| `source` | text | file name (e.g. `kubectl-quick-reference.pdf`) or full HTTPS URL from `ingest-dynamic`; max `1024` chars; **always one exact value** (commas are kept, never split) |
| `page` | integer | |
| `version` | integer | |
| `is_latest` | `true` / `false` | |
| `logic` | `AND` (default) / `OR` | how the conditions are combined |

- One value → `EQ`; comma-separated values (`page=3,4`) → `IN` (max `20` values). Exception: `source` is never split, because commas are legal in URLs. To filter several documents, use `doc_id=a,b`.
- No filter (or only `logic`) → default `is_latest == true`.
- Invalid field, value, or logic → `400` with `message`, `validFields`, `validOperators`.

```
GET /retrieval-pre/filters/validate?doc_id=kubectl-quick-reference&page=3,4&logic=OR
X-API-Key: <GATEWAY_API_KEY>

200 {"logic":"OR","conditions":[{"field":"doc_id","operator":"EQ","values":["kubectl-quick-reference"]},
                                {"field":"page","operator":"IN","values":["3","4"]}]}
```

**Conversion to the pgvector filter** (`ValidatedFilter.toExpression()` → Spring AI `Filter.Expression`):
- Values are typed before reaching pgvector's JSONB metadata: `is_latest` → `Boolean`, `page` / `version` → `Integer`, others stay `String` (otherwise `"true"` ≠ `true` and `"2"` ≠ `2` match nothing).
- If the client sets neither `is_latest` nor `version`, the client filter is grouped and wrapped with an outer `AND is_latest == true`, so stale versions from `ingest-dynamic` are excluded:
  `(doc_id == "kubectl-quick-reference" || page IN [3,4]) && is_latest == true`.
  The response of `/filters/validate` still lists only the client's conditions.

### `GET /query/normalize?q=...`
Returns the raw and normalized query.

```
GET /retrieval-pre/query/normalize?q=Hi, can you please tell me how HPA works?
X-API-Key: <GATEWAY_API_KEY>

200 {"raw":"Hi, can you please tell me how HPA works?","normalized":"how HPA works"}
```

- Missing, blank, or longer than `1000` chars (after trimming) → `400` with `message` (same limit as `retrieval-post`'s `QueryValidator`).
- The trimmed query is what gets normalized (`/query/normalize` and `/query/expand`), so leading spaces never cut real query characters; `raw` keeps the original input.

### `POST /query/expand`
Full pre-retrieval pipeline (Tasks 1–4): filters → normalization → acronym expansion → multi-query variants → one pgvector search per query → RRF fusion.

```http
POST /retrieval-pre/query/expand
X-API-Key: <GATEWAY_API_KEY>
Content-Type: application/json

{ "query": "Hi, can you please explain how K8s HPA and RBAC work?",
  "filters": { "doc_id": "kubectl-quick-reference" } }
```
`filters` is optional and uses the same fields and rules as `/filters/validate` (string values, lists comma-separated).

```json
200 {
  "raw": "Hi, can you please explain how K8s HPA and RBAC work?",
  "normalized": "how K8s HPA and RBAC work",
  "expandedQuery": "how K8s (Kubernetes) HPA (HorizontalPodAutoscaler) and RBAC (Role-Based Access Control) work",
  "variants": ["...", "...", "..."],
  "multiQueryFallback": false,
  "retrievalQueries": ["<expandedQuery>", "<variant 1>", "<variant 2>", "<variant 3>"],
  "isLatestDefaultApplied": true,
  "results": [ { "id": "...", "text": "...", "metadata": { "doc_id": "...", "source": "...", "page": 3, "chunk_index": 7, "is_latest": true },
                 "rrfScore": 0.0487, "vectorScore": 0.81, "matchedQueries": 3 } ]
}
```

- **Acronyms (Task 3, `AcronymExpander`):** whole-word, case-insensitive match against `acronyms.yml`. The acronym is kept and the long form added in parentheses (`K8s (Kubernetes)`), so both spellings can match. Unknown words are never changed. Each acronym is expanded once, and not at all if its long form is already in the query, so the expansion is idempotent. A missing or malformed dictionary file fails at startup.
  - Plurals: `PVCs`, `SBOMs`, `CVEs` match `PVC`, `SBOM`, `CVE`, but only when the acronym is written in capitals followed by a lower-case `s`, so ordinary words (`cas`, `pods`) are never treated as plurals.
  - Dictionary (26 entries, Week 3): Kubernetes (`K8s`, `CNI`, `CSI`, `COSI`, `RBAC`, `PV`, `PVC`, `HPA`, `CRD`, `OCI`), security (`TLS`, `mTLS`, `CA`, `IAM`, `KMS`, `MFA`, `SSO`, `CVE`, `OWASP`), DevSecOps (`CI`, `SAST`, `DAST`, `SCA`, `SBOM`), reliability (`RTO`, `RPO`). The Week 3 additions were chosen from the indexed PDFs: only acronyms whose long form also appears in the corpus. `AWS`, `VPC`, `CNCF` and `NIST` have no long form there, and `CD` would match the `cd` command, so they are left out.
- **Variants (Task 4, `MultiQueryExpander`):** `gemini-3.5-flash-lite` is asked for `APP_MULTI_QUERY_VARIANTS` rephrasings of the expanded query. The answer is cleaned: numbering, quotes, blanks, duplicates and copies of the query are removed. On timeout (`APP_MULTI_QUERY_TIMEOUT_MS`), LLM error or no usable variant → `multiQueryFallback=true`, `variants=[expandedQuery]`, and retrieval continues with the single query.
- **RRF (`MultiQueryRetriever` + `RrfFusion`):** the expanded query and each distinct variant are searched in parallel (`APP_RETRIEVAL_TOP_K_PER_QUERY` hits each, same typed filter expression). Then `score(d) = Σ 1 / (k + rank)`, with `k = APP_RRF_K`. The top `APP_RERANK_TOP_N` results are returned (the input size for the `retrieval-post` reranker). Ties keep first-seen order. One failing search is skipped; if all fail → `503`.
- Errors: blank / `> 1000`-char `query` or missing body → `400`; invalid `filters` → `400` (with `validFields`, `validOperators`) before any LLM or vector call; pgvector unavailable → `503`.

Postman:
- Unified collection (recommended through `api-gateway` with `X-API-Key: {{gatewayApiKey}}`): `postman/edupulse-rag.postman_collection.json`, Folder 2 (Tasks 1–4, including `/query/expand`).
- Legacy module collection (Tasks 1–2, pre-gateway-auth): `retrieval-pre/postman/retrieval-pre-filters.postman_collection.json` (has no `X-API-Key` header — use Folder 2 of the unified collection when `APP_GATEWAY_AUTH_ENABLED=true`, or point `baseUrl` directly at a local `http://localhost:8083` run).

---

## Definition of Done
- Success + failure/edge tests for all 4 tasks (`mvn test -pl retrieval-pre`). `JsonTestReportListener` (JUnit Platform listener registered via `META-INF/services`) exports every result to `retrieval-pre/target/test-reports/retrieval-pre-tests.json`.
- Exposed actuator health endpoint at `/actuator/health`.
