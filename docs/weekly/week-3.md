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
- **In Progress:**
  - Week 3 E2E request in Folder 3 (`retrieval-pre` → `retrieval-post`): waits for PR #9 (`POST /retrieval-pre/query/expand`) and an agreed candidate contract with Alex.
  - PR #10 Copilot review fixes: the judge rejects claims without text, the golden-set loader validates every relevance label (doc id and pages >= 1), and `docker-compose.yml` now passes `APP_EVAL_DELAY_MS` to `retrieval-post` (one line in the `retrieval-post` block; Laurențiu to confirm). With the Cohere trial key, `APP_EVAL_DELAY_MS=6000` in `.env` avoids the `429` fallbacks.
- **Blockers:**
  - None.
