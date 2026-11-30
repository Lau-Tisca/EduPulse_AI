# Weekly Sync — Week 2 (2026-11-27)

**Sprint Focus:** Dynamic ingestion & versioning (`ingest-dynamic` Story 2 Tasks 1–3), acronym expansion & multi-query RRF (`retrieval-pre` Story 3 Tasks 3–4), citations, `"I don’t know."` guardrail & golden set (`retrieval-post` Story 4 Task 3), plus cross-module metadata contract alignment.

---

## Laurențiu (PM & Architect) — Branch: `feat/ingest-dynamic`
- **Done:**
  - **Story 2 — Task 1 (`ingest-dynamic` web, remote PDF & GitHub ingestion + SSRF protection):**
    - Implemented `SsrfGuard` + testable `DnsResolver`: enforces HTTPS-only on port 443, rejects embedded credentials, validates `APP_INGEST_ALLOWED_DOMAINS` (exact + subdomain match), and pre-resolves DNS to block loopback (`127/8`, `::1`), RFC 1918 private (`10/8`, `172.16/12`, `192.168/16`), link-local/cloud metadata (`169.254/16`, `fe80::/10`), CGNAT (`100.64/10`), IPv6 ULA (`fc00::/7`), multicast, IPv4-mapped/IPv4-compatible (`::ffff:0:0/96`, `::/96`), NAT64 (`64:ff9b::/96`, `64:ff9b:1::/48`), 6to4 (`2002::/16`), Teredo (`2001::/32`), documentation, and discard ranges.
    - Implemented `GitHubUrlNormalizer` (auto-rewriting `github.com/.../blob/...` → `raw.githubusercontent.com/...` while preserving userinfo/non-443 ports for SSRF rejection) and `RemoteContentFetcher` (Apache HttpClient 5 pinned-IP DNS transport preventing DNS rebinding TOCTOU, automatic redirects disabled with hop-by-hop SSRF re-validation up to 5 hops, overall `APP_INGEST_TIMEOUT_MS` deadline across connect/redirects/body reads, and streaming `APP_INGEST_MAX_BYTES` ceiling).
    - Implemented Jsoup `HtmlContentParser` (boilerplate removal preserving literal `\n` in code blocks and table cell spacing), `MarkdownContentParser` (frontmatter/comment cleanup), `PdfDocumentParser` (PagePdf + Tika fallback), and `POST /ingest/dynamic/url`.
  - **Story 2 — Task 2 (`is_latest` document versioning):**
    - Implemented `JdbcDocumentVersionRepository` + `DynamicIngestService`: writes all 7 metadata keys (`doc_id`, `version`, `source`, `page`, `chunk_index`, `checksum`, `is_latest`), fixes `StructureAwareChunker` tail-token preservation (`chunkSize - chunkOverlap`) in both `ingest-dynamic` and `ingest-static`, validates `docId` format/length, uses striped locking, writes new versions initially with `is_latest=false`, executes an atomic `@Transactional` cutover fenced by `claim_token` flipping prior chunks to `is_latest=false` and new chunks to `is_latest=true` (rolling back if zero target chunks are promoted), rolls back only failed version rows on error, returns `409 Conflict` (`IngestionConflictException`) on active claim contention, enforces a 15-minute stale `CLAIMED` lease TTL on both re-claims and startup recovery, cleans up unactivated partial chunks, adds symmetric cross-service claim guards between `ingest-static` and `ingest-dynamic` (`hasActiveStaticClaim` / `hasActiveDynamicClaim` + `hasActiveIndexedVersion`), and exposes `GET /ingest/dynamic/versions/{docId}`.
  - **Story 2 — Task 3 (30s file watcher & HMAC webhook with PG retry queue):**
    - Implemented `ResourceDirectoryWatcher` (`@Scheduled` 30s) synced against `vector_store` with symlink rejection, canonical `toRealPath()` containment checks, bounded local file streaming (`APP_INGEST_MAX_BYTES`), same-stem/sanitized `doc_id` collision prevention, and per-file failure tracking (permanent parse/oversize errors skipped until modified; transient errors exponentially backed off `60s → 30m`).
    - Implemented `HmacSignatureVerifier` (constant-time `X-Hub-Signature-256` verification → `401` on invalid/missing), bounded 1 MB webhook body reading (`413` on overflow), `WebhookPayloadParser` (custom JSON + GitHub push payloads with slash-branch support, path-traversal rejection, and 100-target cap), `JdbcWebhookRetryRepository` (`webhook_retry_queue` table with `lease_token` fencing, 15-minute stale `PROCESSING` recovery on both claim and startup, and PostgreSQL partial indexes for due/processing polls), `WebhookProcessingService` (async dispatch resilient to executor queue saturation + exponential backoff retry including `409` claim conflicts + `DEAD_LETTER`), and `POST /ingest/dynamic/webhook` (`202 Accepted`).
  - Completed pre-merge security, Copilot, and peer-review hardening on `feat/ingest-dynamic`, updated `ingest-dynamic/SPEC.md`, and verified automated tests (`mvn -B -o test -pl ingest-static,ingest-dynamic` → `ingest-static` & `ingest-dynamic` `103/103` passing with `0` skipped on both Windows and Linux Docker).
  - Completed live Docker Compose smoke test through `api-gateway` (`:8080`): verified health `UP`, SSRF `403` blocks (cloud metadata & disallowed domain), validation `400`, real `kubernetes.io` HTML redirect + Jsoup scraping, GitHub `/blob/` → `raw.githubusercontent.com` auto-rewrite, checksum idempotency (`SKIPPED`), atomic `is_latest` versioning (`v1` `is_latest=false` + `v2` `is_latest=true` verified via `GET /versions/{docId}` and `pgvector`), HMAC `401`/`202` + async `webhook_retry_queue` `COMPLETED`, and 30s file watcher skipping the 4 unchanged `ingest-static` PDFs (`385` chunks untouched).
  - Reviewed and merged Antonio's Week 2 PR (#6, `feat/retrieval-post` — Story 4 Task 3 & golden set), merged PR #5 (`feat/ingest-dynamic`) into `main`, and opened a GitHub alignment issue for Alex (`retrieval-pre` JSON metadata typing, outer `AND is_latest == true`, Postman & query validation).
- **In Progress:**
  - Review Alex's Week 2 PR (`feat/retrieval-pre`) once submitted.
  - Prepare Week 3 end-to-end integration and `api-gateway` security.
- **Blockers:**
  - None.

---

## Cross-Module Audit & Alignment Notes (PM Review of Week 1 PRs)
- **`retrieval-pre` (Alex) — Action items for Week 2 PR:**
  1. Convert `ValidatedFilter` string values for `is_latest` (`Boolean`), `version` (`Integer`), and `page` (`Integer`) before constructing Spring AI `Filter.Expression` against `pgvector` JSON metadata.
  2. Decide whether non-empty filter requests that omit both `is_latest` and `version` should auto-append `is_latest=true` so historical versions created by `ingest-dynamic` aren't mixed into results.
  3. Update `retrieval-pre/postman/retrieval-pre-filters.postman_collection.json` (`source=kubectl-quick-reference` → `doc_id=kubectl-quick-reference` or `source=kubectl-quick-reference.pdf`).
  4. Review `MAX_VALUE_LENGTH=200` / comma-splitting in `FilterParser` for longer `ingest-dynamic` HTTPS `source` URLs, align blank/overlong query validation in `QueryController` with `400 Bad Request`, and document `/filters/validate` & `/query/normalize` in `retrieval-pre/SPEC.md`.
- **`retrieval-post` (Antonio) — Alignment confirmed:**
  1. `ingest-dynamic` emits all 7 metadata keys (`doc_id`, `version`, `source`, `page`, `chunk_index`, `checksum`, `is_latest`) so `NeighborStitchingService` and Task 3 citations work seamlessly on dynamically ingested web/GitHub/PDF documents.
  2. Once `ingest-dynamic` indexes official Kubernetes docs, re-evaluate `APP_SIMILARITY_THRESHOLD` and `APP_TOKEN_BUDGET` during Week 3 calibration.

---

## Alex — Branch: `feat/retrieval-pre`
- **Done:**
  - **PM alignment issue (pgvector & versioning):**
    - `ValidatedFilter.toExpression()` builds the Spring AI `Filter.Expression` with typed values (`is_latest` → `Boolean`, `page` / `version` → `Integer`).
    - When neither `is_latest` nor `version` is given, the grouped client filter is wrapped with an outer `AND is_latest == true` (`logic=OR` stays `(a || b) && is_latest == true`). Verified against `PgVectorFilterExpressionConverter`.
    - `FilterParser.MAX_VALUE_LENGTH` raised `200` → `1024` for `ingest-dynamic` HTTPS `source` URLs.
    - `GET /query/normalize` returns `400` on blank or `> 1000`-char `q` (same limit as `retrieval-post`).
    - Postman: `source=kubectl-quick-reference` → `doc_id=kubectl-quick-reference`, plus blank and too-long `q` requests. `/filters/validate` and `/query/normalize` documented in `retrieval-pre/SPEC.md`.
    - `mvn test -pl retrieval-pre` → `74/74` passing.
  - **Story 3 — Task 3 (external acronym expansion):** `AcronymExpander` loads `classpath:acronyms.yml` (`APP_ACRONYMS_RESOURCE`) with SnakeYAML `SafeConstructor` and fails at startup if the file is missing or malformed. It does whole-word, case-insensitive, ReDoS-safe matching (`K8s` → `K8s (Kubernetes)`), leaves unknown tokens untouched, and is idempotent.
  - **Story 3 — Task 4 (multi-query + RRF):**
    - `MultiQueryExpander` asks Gemini for `3` variants within `1500 ms`, cleans the answer, and falls back to the single query on timeout, error or an empty answer.
    - `MultiQueryRetriever` runs parallel pgvector searches with the typed filter expression and skips a failing query (`503` if all fail).
    - `RrfFusion` uses `k=60` and returns the top `APP_RERANK_TOP_N=20` candidates.
    - New endpoint `POST /query/expand` runs the full Story 3 pipeline.
  - **Unified Postman collection (issue #7, Folder 2):** replaced the Story 3 Tasks 3–4 placeholder with 4 live `/query/expand` requests:
    - acronyms + multi-query + RRF;
    - `doc_id` filter + default `is_latest`;
    - blank query `400`;
    - invalid filter `400`.
  - `mvn test -pl retrieval-pre` → `115/115` passing. New success/failure tests for the acronym expander, multi-query timeout/fallback, RRF, retriever and `/query/expand`.
- **In Progress:** Live run of Folder 2 (`/query/expand`) through `api-gateway` on the Docker stack; agree the `retrieval-pre` → `retrieval-post` candidate contract with Antonio for Week 3 E2E.
- **Blockers:** None reported.

---

## Antonio — Branch: `feat/retrieval-post`
- **Done:**
  - **Story 4 — Task 3 (Mandatory citations & `"I don’t know."` fallback), merged in PR #6:**
    - New endpoint `POST /retrieval-post/answer`: vector search → Cohere rerank → neighbor stitching (`/context`) → relevance gate → grounded answer generated with `gemini-3.5-flash-lite` (`LLM_ANSWER_TEMPERATURE=0.1`).
    - **Mandatory citations:**
      - The prompt numbers the stitched passages `[1]..[n]`, and every factual sentence must end with a marker.
      - `CitationExtractor` (ReDoS-safe, bounded regex) keeps only markers that point to provided passages.
      - `CitationCoverage` requires a marker on **every** factual sentence; a partially cited answer is never returned.
      - `citations[]` resolves each marker to `docId`, `source`, `page`, `chunkIndex` (page and chunk of the best-ranked hit) plus the stitched `pages` / `chunkIndexes`.
    - **Exact `"I don’t know."`** with a `refusalReason`:
      - `NO_CONTEXT` / `BELOW_THRESHOLD`: the LLM is not called.
      - `MODEL_DECLINED`: the model said it does not know.
      - `UNCITED`: at least one sentence has no valid citation.
      - `TOO_LONG`: the answer exceeds 8000 chars; it is refused, never truncated.
      - Errors: `400` on invalid input, `503` if vector search or the LLM call fails.
    - **Relevance gate with separate thresholds,** because Cohere and cosine scores use different scales:
      - `APP_RERANK_SCORE_THRESHOLD=0.30` (new) gates the best Cohere score.
      - The agreed `APP_SIMILARITY_THRESHOLD=0.65` gates the best vector score, only when Cohere falls back.
  - **Threshold calibration on all 38 golden questions (live, no Cohere fallback):**
    - Score ranges:
      - In-scope: Cohere `0.50`–`0.93`, vector `0.62`–`0.84`.
      - Out-of-scope: Cohere `0.02`–`0.15`, vector `0.42`–`0.53`.
    - `0.15` had no margin (best out-of-scope score `0.148`); `0.30` → 28/28 in-scope pass the gate, 10/10 out-of-scope refused.
    - Correction to the Week 1 note: `0.65` is **not** too high for vector scores. The low Week 1 RBAC sample (`0.60`) came from a topic the corpus barely covers, not from the threshold.
    - Page-level retrieval on the same run: `Recall@5 = 1.00`, `MRR = 0.96`. Optimistic, because the questions were written from the indexed pages.
    - Live `/answer` run: 26/28 in-scope answered with citations, 10/10 out-of-scope refused (`BELOW_THRESHOLD`, no LLM call).
  - **Golden set** `classpath:eval/golden-set.json`:
    - 38 questions: 28 in-scope, grounded in the 4 indexed PDFs, and 10 out-of-scope (8 general + 2 near-domain: Terraform install, EC2 pricing).
    - In-scope entries carry `relevant {docId, pages}` (pages verified against `vector_store` metadata), `referenceAnswer` and `expectedTopics`.
    - `GoldenSetTest` validates the structure on every build.
  - **Exported test reports** (professor's feedback from Week 1):
    - `JsonTestReportListener` (JUnit Platform listener) writes every result to `retrieval-post/target/test-reports/retrieval-post-tests.json`; other modules can copy it.
    - Postman collection `retrieval-post/postman/retrieval-post.postman_collection.json`: 12 requests and 34 assertions through `api-gateway` (health, `/rerank`, `/context`, `/answer` cited and refused cases, `400` validation). Runs headless with `npx newman ... -r cli,json` and exports JSON.
  - **Tests:** `mvn test -pl retrieval-post` → `125/125` passing; Newman `34/34` passing on the live Docker stack.
  - **Reviews:**
    - Addressed Copilot's review on PR #6: per-sentence citation coverage, `TOO_LONG` instead of truncation, `expectedTopics` validation.
    - Reviewed Laurențiu's PR #5 (`ingest-dynamic`). Found 3 important issues; all were fixed before merge and verified locally (`ingest-static` 21/21, `ingest-dynamic` 102/102):
      - a static ↔ watcher v1 race duplicating chunks;
      - the watcher retrying failing files every 30 s with no backoff;
      - the final chunk losing up to 64 tail tokens.
- **In Progress / To Do (Week 3):**
  - **Task 4 — Evaluation harness:**
    - Runner over `golden-set.json` reporting `Recall@5`, `MRR`, `Faithfulness` and out-of-scope refusal accuracy against the gates (`>= 0.80` / `>= 0.70` / `>= 0.90`), exported as JSON.
    - Calls must be paced for the Cohere trial limit (~10 req/min).
  - **Prompt tuning:** the 2 in-scope refusals (`kubectl-002`, `kubectl-006`) were command-only answers without any `[n]` marker.
  - **Re-calibrate thresholds after `ingest-dynamic` adds kubernetes.io docs** (the corpus changes, so the scores will too). Decide `APP_SIMILARITY_THRESHOLD`: vector `0.65` refuses 2/28 in-scope questions (`0.615`, `0.649`), while `0.55`–`0.60` would score 28/28 and 10/10.
  - **Agree the candidate contract with Alex** (`retrieval-pre` fused candidates → `retrieval-post`) for end-to-end integration through `api-gateway`.
- **Blockers / Risks:**
  - The Cohere trial key rate-limits bursts (~10 req/min); when it trips, reranking falls back to vector order and the vector threshold applies.
  - The golden set covers only the 4 static PDFs; questions should be extended once the official Kubernetes docs are ingested.
