# `retrieval-pre` — Technical Specification (Story 3)

- **Owner:** Alex — **Branch:** `feat/retrieval-pre`
- **Epic 1 Scope:** **Story 3 Complete (Tasks 1, 2, 3, 4)** (per `epic1_team_plan.md`)
- **Service Name:** `retrieval-pre` (`server.port: ${SERVER_PORT:8083}`)
- **Schema Role:** `spring.ai.vectorstore.pgvector.initialize-schema=false` (waits for `ingest-static` healthy).

---

## Numeric & Configuration Targets
| Parameter | Default | Env Variable |
|---|---|---|
| Embedding Dimensions | `1536` | `EMBEDDING_DIMENSIONS` |
| Multi-Query Variants | `3` | `APP_MULTI_QUERY_VARIANTS` |
| Multi-Query Timeout | `1500` ms | `APP_MULTI_QUERY_TIMEOUT_MS` |
| Acronyms Dictionary | `classpath:acronyms.yml` | `APP_ACRONYMS_RESOURCE` |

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

All paths below are relative to the service; through `api-gateway` (`:8080`) prefix them with `/retrieval-pre`.

### `GET /filters/validate`
Validates metadata filters sent as URL parameters and returns the parsed `ValidatedFilter`.

| Parameter | Type | Notes |
|---|---|---|
| `doc_id` | text | e.g. `kubectl-quick-reference` (no `.pdf`) |
| `source` | text | file name (e.g. `kubectl-quick-reference.pdf`) or full HTTPS URL from `ingest-dynamic`; max `1024` chars per value |
| `page` | integer | |
| `version` | integer | |
| `is_latest` | `true` / `false` | |
| `logic` | `AND` (default) / `OR` | how the conditions are combined |

- One value → `EQ`; comma-separated values (`page=3,4`) → `IN` (max `20` values).
- No filter (or only `logic`) → default `is_latest == true`.
- Invalid field, value, or logic → `400` with `message`, `validFields`, `validOperators`.

```
GET /retrieval-pre/filters/validate?doc_id=kubectl-quick-reference&page=3,4&logic=OR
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
200 {"raw":"Hi, can you please tell me how HPA works?","normalized":"how HPA works"}
```

- Missing, blank, or longer than `1000` chars (after trimming) → `400` with `message` (same limit as `retrieval-post`'s `QueryValidator`).

Postman: `retrieval-pre/postman/retrieval-pre-filters.postman_collection.json`.

---

## Definition of Done
- Success + failure/edge tests for all 4 tasks (`mvn test -pl retrieval-pre`).
- Exposed actuator health endpoint at `/actuator/health`.
