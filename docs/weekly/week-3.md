# Weekly Sync — Week 3 (Nov 30 – Dec 6, 2026)

**Sprint Focus:** End-to-end integration (`ingest -> pgvector -> retrieval-pre -> retrieval-post`) through `api-gateway`, evaluation harness on the golden set, parameter calibration, and demo preparation (demo: Dec 8).

---

## Laurențiu (PM & Architect) — Branch: `feat/week3-gateway-hardening`
- **Done:**
  - Reviewed and merged teammate PRs into `main`: Alex's Week 2 PR (#9, `feat/retrieval-pre`) and Antonio's Week 3 PRs (#10 evaluation harness, #11 `retrieval-pre -> retrieval-post` E2E integration).
  - Verified full unified E2E Postman collection (`postman/edupulse-rag.postman_collection.json`) passing with zero placeholders; moved `Evaluation Harness — Golden Set Run` to the end of Folder 3 so its ~90+ Gemini calls do not exhaust Free Tier RPM quotas before the E2E requests.
  - **API Gateway Security & Hardening (`api-gateway`):**
    - Implemented WebFlux `ApiKeyAuthWebFilter` + `PublicRouteMatcher` + `GatewaySecurityProperties`: enforces constant-time SHA-256 `X-API-Key` verification across all proxied routes and gateway-local endpoints (`/actuator/info`), fails closed with `401 Unauthorized` JSON (`WWW-Authenticate: ApiKey`) when missing/mismatched/unconfigured, and strips `X-API-Key` before forwarding downstream.
    - Enforced strict public route bypasses (blocking path traversal / encoded slash / dot-segment tricks): `GET /actuator/health` (`liveness`/`readiness`), `GET /{service}/actuator/health`, and `POST /ingest-dynamic/ingest/dynamic/webhook` (authenticated downstream via `X-Hub-Signature-256` HMAC).
    - Disabled `spring.cloud.gateway.server.webflux.discovery.locator.enabled=false` so only the 4 explicit RAG routes are exposed (unknown service IDs such as `/eureka-server/**` return `404`).
    - Implemented `SecurityHeadersWebFilter` (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`, `Cache-Control: no-store`, `Permissions-Policy`) and `CorrelationAndAuditWebFilter` (validating/generating CRLF-safe `X-Correlation-Id`, propagating downstream, and logging structured `gateway_audit` lines).
    - Made gateway upstream timeouts configurable (`APP_GATEWAY_CONNECT_TIMEOUT_MS=5000`, `APP_GATEWAY_RESPONSE_TIMEOUT=10m`) so full golden-set evaluation runs paced with `APP_EVAL_DELAY_MS=6000` complete without timing out.
  - **Infrastructure & Environment Alignment (`docker-compose.yml`, `.env.example`):**
    - Added fail-fast `GATEWAY_API_KEY` and gateway config env vars to `docker-compose.yml` and `.env.example`.
    - Fixed missing `retrieval-pre` container env passthroughs (`APP_RETRIEVAL_TOP_K_PER_QUERY`, `APP_RERANK_TOP_N`, `APP_RRF_K`) in `docker-compose.yml`.
    - Kept agreed baseline calibration parameters (`512/64` chunking, `2500` token budget, `0.65` / `0.30` thresholds) intact and respected module ownership boundaries (leaving `retrieval-post` threshold tuning to Antonio).
  - **Postman, Exported JSON Test Reports & Demo Prep:**
    - Updated `postman/edupulse-rag.postman_collection.json` and `postman/edupulse-local.postman_environment.json` with collection-level `X-API-Key` auth (`{{gatewayApiKey}}`), `noauth` overrides on public health and HMAC webhook requests, and 3 new Gateway Security negative tests (`401` missing key, `401` invalid key, `404` unknown service prefix).
    - Added `JsonTestReportListener` to `api-gateway`, `ingest-static`, and `ingest-dynamic` (matching `retrieval-post`'s exported JSON test reports).
    - Documented gateway security in `api-gateway/SPEC.md`, updated root `README.md`, and created `docs/demo-runbook.md` for the Dec 8 final demo.
  - **Tests:** `mvn -B -o test -pl api-gateway,ingest-static,ingest-dynamic` → `api-gateway` `49/49` (including startup validation rejecting empty/placeholder/`< 16`-char `GATEWAY_API_KEY`), `ingest-static` `21/21`, `ingest-dynamic` `103/103` passing (`0` failed, `0` skipped) with JSON reports exported under `*/target/test-reports/*-tests.json`.
- **In Progress:**
  - Live Docker Compose verification of `feat/week3-gateway-hardening` (`GATEWAY_API_KEY` in local `.env` + unified Postman/Newman run) and PR merge into `main`.
- **Blockers:**
  - None.

---

## Alex — Branch: `feat/retrieval-pre`
- **Done:**
  - **Week 2 PR (#9) merged:** Story 3 is complete in `main` (Tasks 1–4: safe filters, ReDoS-safe normalization, acronym expansion, multi-query + RRF via `POST /query/expand`). Issue #4 is closed, and issue #7 (Folder 2) is closed together with Antonio's Folder 3. Copilot review fixes are included: `source` keeps commas (always `EQ`), and the query is trimmed before normalization.
  - **Exported JSON test reports (professor's Week 1 feedback):** added `JsonTestReportListener` to `retrieval-pre`, the last module without it. `mvn test -pl retrieval-pre` writes `retrieval-pre/target/test-reports/retrieval-pre-tests.json`, now also listed in `docs/demo-runbook.md`.
  - **Edge cases — missing acronyms:**
    - `acronyms.yml` grew from 8 to 26 entries, chosen from the 4 indexed PDFs (only acronyms whose long form also appears in the corpus): `CSI`, `COSI`, `PV`, `mTLS`, `CA`, `IAM`, `KMS`, `MFA`, `SSO`, `CVE`, `OWASP`, `CI`, `SAST`, `DAST`, `SCA`, `SBOM`, `RTO`, `RPO`.
    - Left out on purpose: `AWS`, `VPC`, `CNCF`, `NIST` (their long form appears 0 times in the corpus) and `CD` (it would also match the `cd` command).
    - Plurals: `PVCs`, `SBOMs`, `CVEs` now expand. This only applies when the acronym is in capitals followed by a lower-case `s`, so `cas` and `pods` are untouched.
    - Golden-set check: 2 in-scope questions get a new expansion (`security-007` with `CI`, `aws-003` with `KMS`). Both still retrieve their relevant page at rank 1, so retrieval-post's calibration is unaffected.
  - **Edge cases — multi-query:** measured live, Gemini returns 3 variants in 0.5–0.7 s. The first call after startup, and about 1 call in 5 afterwards, exceeds the agreed 1500 ms. The fallback then searches the single expanded query and the request still succeeds. The demo runbook now includes a warm-up step.
  - **E2E through the secured `api-gateway` (Docker, 7/7 healthy, `X-API-Key`):**
    - No key or a wrong key → `401`; `/actuator/health` stays public.
    - All 11 Folder 2 requests return the expected status (`/filters/validate`, `/query/normalize`, `/query/expand`).
    - Acronym query → 4 fused queries, 20 RRF candidates.
    - `doc_id` filter → only `kubectl-quick-reference` chunks, all `is_latest=true`.
  - **Demo prep (Part C):** rehearsed live through the gateway and extended Part C of `docs/demo-runbook.md` (what to show in the `/query/expand` response, `doc_id` filter, warm-up, fallback explanation).
  - **Tests:** `mvn test -pl retrieval-pre` → `131/131` passing (new acronym, plural and `cd` tests), JSON report exported.
- **In Progress:**
  - PR `feat/retrieval-pre` → `main` with the Week 3 changes, waiting for Laurențiu's review.
- **Blockers:**
  - None.

---

## Antonio — Branch: `feat/retrieval-post`
- **Done:**
  - **Story 4 — Task 4 (Evaluation harness):**
    - New endpoint `POST /retrieval-post/eval/run`. It runs every question of `classpath:eval/golden-set.json` through the same path as `/answer` (vector search → Cohere rerank → neighbor stitching → relevance gate → cited answer) and returns one report.
    - **Metrics:**
      - `recallAt5` and `mrr`: page-level, computed on the top-5 reranked chunks of the in-scope questions.
      - `faithfulness`: an LLM judge (`gemini-3.5-flash-lite`) lists the claims of every non-refused answer and marks each as supported or not by the stitched passages. The score (supported / claims) is computed in code.
      - Also reported: `hitRateAt5`, `inScopeAnswerRate`, `outOfScopeRefusalAccuracy` (exact `"I don’t know."`), `topicCoverage` and `rerankFallbacks`.
    - **Gates:** `Recall@5 >= 0.80`, `MRR >= 0.70`, `Faithfulness >= 0.90`. `passed` is `true` only when all three pass and no question failed.
    - **Failure handling:**
      - Answer and judge calls are retried once (Gemini sometimes fails transiently); a question that still fails is recorded with its error and the run continues.
      - A judge failure is reported as `judgeError` and that answer is left out of `faithfulness`.
      - `400` for unknown `questionIds`, `409` while another run is in progress, `500` if the golden set cannot be loaded.
    - `questionIds` runs a subset (quick demo/smoke runs).
    - `APP_EVAL_DELAY_MS` (default `0`) spaces the questions out for a rate-limited Cohere trial key.
    - Unit tests added for the success and failure paths of the loader, metrics, judge, service and controller; the module suite passes with `mvn test -pl retrieval-post`.
  - **Live evaluation run** through `api-gateway` on the Docker stack (385 chunks, 4 PDFs, 38 golden questions, 169 s): all gates pass, `passed = true`.
    - `Recall@5 = 1.00`, `MRR = 0.90`, `Faithfulness = 1.00` (28/28 answers judged).
    - 28/28 in-scope answered, 10/10 out-of-scope refused with exact `"I don’t know."`, `0` errors.
    - 3 transient Gemini failures were recovered by the retry. 8 questions hit the Cohere trial rate limit (`429`) and used vector order, so `MRR` is lower than the `0.96` measured with full reranking in Week 2.
    - The numbers are optimistic: the golden set was written from the indexed pages.
  - **Unified Postman collection (#7, Folder 3):** replaced the evaluation placeholder with 2 live requests: unknown question id (`400`) and the full golden-set run asserting the three gates, `errors == 0` and `10/10` exact refusals.
  - **Week 3 E2E integration (`retrieval-pre` → `retrieval-post`):**
    - `/rerank`, `/context`, `/answer` and `/eval/run` take their candidates from `POST /retrieval-pre/query/expand` (normalization, acronym expansion, multi-query, RRF). Alex's response is used as-is; no change in `retrieval-pre`.
    - The retrieval-pre instance is found through Eureka. RRF order is kept, and the best cosine score is kept for the vector gate.
    - Optional `filters` are passed through to retrieval-pre.
    - Each response has a `retrieval` block: `source`, `expandedQuery`, `retrievalQueries`, `multiQueryFallback`.
    - **Fallback:**
      - A `400` from retrieval-pre is passed on as `400`.
      - If retrieval-pre is unreachable and no filters were sent, `retrieval-post` falls back to direct vector search (`RETRIEVAL_PRE_UNAVAILABLE`; internal details only in the log).
      - With filters, the request gets `503` instead of ignoring them.
      - Connect timeout is capped at 1 s.
    - New variables: `APP_RETRIEVAL_PRE_ENABLED`, `APP_RETRIEVAL_PRE_SERVICE_ID`, `APP_RETRIEVAL_PRE_URL`, `APP_RETRIEVAL_PRE_TIMEOUT_MS` (`ENABLED`, `SERVICE_ID` and `TIMEOUT_MS` passed in `docker-compose.yml`, `retrieval-post` block; `URL` is for local runs only).
    - Verified live through `api-gateway`:
      - acronym query: `K8s` → `Kubernetes`, 4 fused queries, cited answer;
      - `doc_id` filter: only that document cited;
      - unknown filter: `400` with retrieval-pre's message;
      - retrieval-pre stopped: unfiltered request falls back in 3.3 s, filtered request gets `503`.
  - **Evaluation on the full system** (38 questions, 257 s): `Recall@5 = 0.98`, `MRR = 0.95` (was `0.90` with direct vector search), `Faithfulness = 1.00`, 27/28 in-scope answered, 10/10 out-of-scope refused, 0 vector-search fallbacks, `passed = true`.
  - **Unified Postman collection, Folder 3:** replaced the E2E placeholder with 3 live requests (acronym query via retrieval-pre, `doc_id` filter, invalid filter `400`). No placeholders remain in the collection.
  - **PR #10 Copilot review fixes (merged into `main`):** the judge rejects claims without text, the golden-set loader validates every relevance label (doc id and pages >= 1), and `docker-compose.yml` passes `APP_EVAL_DELAY_MS` to `retrieval-post`. With the Cohere trial key, `APP_EVAL_DELAY_MS=6000` in `.env` avoids the `429` fallbacks.
  - **PR #11 Copilot review fixes:**
    - `docker-compose.yml` passes `APP_RETRIEVAL_PRE_SERVICE_ID` to `retrieval-post`, and `.env.example` documents it.
    - The retrieval-pre candidate log reports the highest cosine score (`maxVectorScore`) instead of the first candidate's score (RRF order is not score order).
    - **Page filter applied to neighbor stitching:** filters are now also passed to neighbor stitching. With a `page` filter, only neighbors on a requested page are stitched, so `/context`, `/answer` and their citations stay inside the filter. `doc_id`, `version`, `source` and `is_latest` are the same for every chunk of a document version, so neighbors already satisfied them.
    - Flagged but not changed: the "missing load balancer" finding. `spring-cloud-starter-loadbalancer` already comes in through `spring-cloud-starter-netflix-eureka-client` (checked with `mvn dependency:tree`).
    - Tests added for each fix; the module suite passes (`mvn test -pl retrieval-post`, 192 tests). PR #11 merged into `main`.
  - **Reviewed and approved PR #12** (gateway hardening). Asked for the teammate note to say "add the new block to your existing `.env`" instead of "replace `.env`", and pointed out the `curl` examples without `X-API-Key` in the ingest SPECs.
  - **Gateway API key on the `retrieval-post` side:** the `curl` examples in `retrieval-post/SPEC.md` send `X-API-Key: $GATEWAY_API_KEY`, and the module Postman collection uses collection-level `X-API-Key: {{gatewayApiKey}}` auth (`noauth` on the public health check).
  - **Prompt tuning (why 1 in-scope question was refused):** `kubectl-002` was refused as `UNCITED` because the model answered with one correct sentence (`kubectl scale --replicas=3 rs/foo`) but no `[n]` marker. Rule 1 of the system prompt now also covers one-sentence and command answers, with an example. Live on the two kubectl questions, refusals went from 4 of 6 answers to 0 of 10. The citation check is unchanged, and the `UNCITED` warning now logs the start of the raw answer (line breaks escaped).
  - **Threshold calibration data in the eval report:** every question now reports `bestRerankScore` and `fallbackVectorScore`, and the report has `scoreSeparation` (lowest in-scope vs highest out-of-scope score and the margin, for both gates).
  - **Final evaluation run** (through the `X-API-Key` gateway, 38 questions, `APP_EVAL_DELAY_MS=6000`, 346 s): `Recall@5 = 1.00`, `MRR = 0.96`, `Faithfulness = 1.00`, 28/28 in-scope answered, 10/10 out-of-scope refused with exact `"I don’t know."`, 0 errors, 0 Cohere fallbacks, `passed = true`.
    - Rerank gate: in-scope `>= 0.501`, out-of-scope `<= 0.148`. `APP_RERANK_SCORE_THRESHOLD=0.30` stays.
    - Vector gate (only used when Cohere falls back), exact fallback score: in-scope `>= 0.662`, out-of-scope `<= 0.549`. `0.65` separates them with a `0.012` margin on the in-scope side; `0.60` would leave about `0.05` on both sides. Decision: `APP_SIMILARITY_THRESHOLD` stays at the agreed `0.65` for now.
  - **Demo section for `retrieval-post`:** checked Part D of `docs/demo-runbook.md` live through the gateway: acronym query (`K8s` → `Kubernetes`, cited answer on page 7), `doc_id` filter (only that document cited), near-domain EC2 question → `"I don’t know."` with `BELOW_THRESHOLD` and `llmCalled: false`.
  - **PR #13 Copilot review fixes:**
    - The log escaping also covers Unicode line/paragraph separators (U+2028/U+2029) and C1 controls such as NEL, which `\p{Cntrl}` missed.
    - The vector calibration score is now exact: `RerankService` computes `fallbackVectorScore`, the best cosine among the first top-K candidates in retrieval (RRF) order, i.e. what the fallback gate compares, also when Cohere succeeded. Copilot suggested using only fallback questions; that would leave no calibration data on runs without fallbacks, so the score itself was made exact instead. Re-run: same gates, in-scope `>= 0.662`, out-of-scope `<= 0.549`.
  - Tests added for the new report fields, the prompt rule, the log escaping and the fallback score; the module suite passes (`mvn test -pl retrieval-post`, 200 tests).
  - **PR #13 merged:** the Week 3 tuning (`feat/retrieval-post`) was approved by Laurențiu and merged into `main`. Story 4 is complete in `main` (Tasks 1–4).
- **In Progress:**
  - None. Next: present the `retrieval-post` part (Part D of `docs/demo-runbook.md`) at the Dec 8 demo.
- **Blockers:**
  - None.
