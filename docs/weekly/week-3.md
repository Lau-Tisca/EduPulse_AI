# Weekly Sync — Week 3 (Nov 30 – Dec 6, 2026)

**Sprint Focus:** End-to-end integration (`ingest -> pgvector -> retrieval-pre -> retrieval-post`) through `api-gateway`, evaluation harness on the golden set, parameter calibration, and demo preparation (demo: Dec 8).

---

## Laurențiu (PM & Architect)
- **Done:**
- **In Progress:**
- **Blockers:**

---

## Alex — Branch: `feat/retrieval-pre`
- **Done:**
- **In Progress:**
- **Blockers:**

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
    - Tests added for each fix; the module suite passes (`mvn test -pl retrieval-post`, 192 tests).
- **In Progress:**
  - Threshold tuning: vector fallback threshold `0.65` vs `0.55`–`0.60`. Also find out why 1 in-scope question is refused in the full-system run (27/28).
  - Demo section for `retrieval-post`.
  - PR #11 waiting for Laurențiu's review.
- **Blockers:**
  - None.
