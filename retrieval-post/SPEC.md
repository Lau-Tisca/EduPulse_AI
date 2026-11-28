# `retrieval-post` — Technical Specification (Story 4)

- **Owner:** Antonio (AI, Retrieval & Evaluation) — **Branch:** `feat/retrieval-post`
- **Epic 1 Scope:** **Story 4 Complete (Tasks 1, 2, 3, 4)** (per `epic1_team_plan.md`)
- **Service Name:** `retrieval-post` (`server.port: ${SERVER_PORT:8084}`)
- **Schema Role:** `spring.ai.vectorstore.pgvector.initialize-schema=false` (waits for `ingest-static` healthy).

---

## Numeric & Quality Targets
| Parameter | Default | Env Variable |
|---|---|---|
| Rerank Candidates (`topN` -> `topK`) | `20` -> `5` | `APP_RERANK_TOP_N` / `APP_RERANK_TOP_K` |
| Rerank Model | `rerank-v3.5` | `APP_RERANK_MODEL` |
| Rerank API Timeout (connect + per-read, ms) | `3000` | `APP_RERANK_TIMEOUT_MS` |
| Cohere API Key | *(optional)* | `COHERE_API_KEY` |
| Neighbor Stitching Token Budget | `2500` | `APP_TOKEN_BUDGET` |
| Similarity Threshold (best vector score, used when Cohere fell back) | `0.65` | `APP_SIMILARITY_THRESHOLD` |
| Rerank Score Threshold (best Cohere relevance score) | `0.30` | `APP_RERANK_SCORE_THRESHOLD` |
| Answer model / temperature | `gemini-3.5-flash-lite` / `0.1` | `LLM_CHAT_MODEL` / `LLM_ANSWER_TEMPERATURE` |
| Golden Evaluation Set | `classpath:eval/golden-set.json` | `APP_EVAL_GOLDEN_SET_RESOURCE` |

Invalid values (e.g. `APP_RERANK_TOP_K > APP_RERANK_TOP_N`, threshold outside `0..1`, non-positive budget/timeout) are replaced by the defaults above and logged as `WARN`. A threshold of `0` is valid for both `APP_SIMILARITY_THRESHOLD` and `APP_RERANK_SCORE_THRESHOLD` (disables that `"I don’t know."` gate, useful for calibration).

### Evaluation Gates
- `Recall@5 >= 0.80`
- `MRR >= 0.70`
- `Faithfulness >= 0.90`
- Golden set size: `>= 35` questions (including `10` out-of-scope questions expecting `"I don’t know."`).

---

## Story 4 Tasks & Acceptance Criteria

### Task 1 — Cross-Encoder Reranking
- Call Cohere Rerank API (`rerank-v3.5`) via Spring `RestClient` to rerank top `APP_RERANK_TOP_N=20` candidates down to `APP_RERANK_TOP_K=5`.
- If `COHERE_API_KEY` is empty or the Cohere API fails/times out, log a warning and gracefully fall back to the original vector similarity ordering.

#### Endpoint: `POST /rerank` (via gateway: `POST http://localhost:8080/retrieval-post/rerank`)
Runs a vector search for the top `APP_RERANK_TOP_N` latest chunks (`is_latest == true`), then reranks them with Cohere down to `APP_RERANK_TOP_K`. Until `retrieval-pre` hands over its fused candidates, `retrieval-post` fetches candidates itself.

```bash
curl -X POST http://localhost:8080/retrieval-post/rerank \
  -H "Content-Type: application/json" \
  -d '{"query":"How does Kubernetes RBAC work?"}'
```

```json
{
  "query": "How does Kubernetes RBAC work?",
  "reranked": true,
  "fallbackReason": null,
  "model": "rerank-v3.5",
  "candidates": 20,
  "latencyMs": 412,
  "results": [
    { "rank": 1, "id": "…", "docId": "cncf-cloud-native-security-whitepaper", "version": 1,
      "source": "cncf-cloud-native-security-whitepaper.pdf", "page": 31, "chunkIndex": 44,
      "content": "…", "vectorScore": 0.71, "rerankScore": 0.93 }
  ]
}
```

- `reranked=false` + `fallbackReason` (`MISSING_API_KEY`, `TIMEOUT`, `API_ERROR`, `INVALID_RESPONSE`): Cohere was skipped or failed; results keep vector similarity order and `rerankScore` is `null`.
- `400 Bad Request`: missing/blank `query`, query longer than 1000 characters, or malformed JSON.
- `503 Service Unavailable`: vector search (embedding API or pgvector) failed.

### Task 2 — Neighbor Stitching with Token Budget
- Expand top chunks with adjacent sibling chunks (`chunk_index - 1`, `chunk_index + 1`) for the same `doc_id` and `version`.
- Deduplicate overlapping chunks and respect `APP_TOKEN_BUDGET=2500` max context tokens.

#### Endpoint: `POST /context` (via gateway: `POST http://localhost:8080/retrieval-post/context`)
Vector search → Cohere rerank → neighbor stitching. Returns the budget-bounded context that answer generation (Task 3) will use.

```bash
curl -X POST http://localhost:8080/retrieval-post/context \
  -H "Content-Type: application/json" \
  -d '{"query":"How does Kubernetes RBAC work?"}'
```

```json
{
  "query": "How does Kubernetes RBAC work?",
  "reranked": true, "fallbackReason": null, "model": "rerank-v3.5", "candidates": 20,
  "tokenBudget": 2500, "totalTokens": 2222, "droppedHits": 0, "neighborsAvailable": true,
  "passages": [
    { "rank": 1, "docId": "cncf-cloud-native-security-whitepaper", "version": 1,
      "source": "cncf-cloud-native-security-whitepaper.pdf", "pages": [28, 29],
      "chunkIndexes": [33, 34], "anchorChunkIndexes": [34],
      "rerankScore": 0.33, "vectorScore": 0.60, "tokenCount": 576, "text": "…" }
  ]
}
```

**Stitching rules**
- Neighbors (`chunk_index ± 1`, same `doc_id` + `version`) are loaded by position from `vector_store` (no embedding call).
- Adjacent/overlapping chunks are merged into one contiguous passage; each chunk appears once and the text repeated by ingestion overlap (`APP_CHUNK_OVERLAP`) is removed when joining.
- Token budget (`APP_TOKEN_BUDGET`, counted with the same CL100K tokenizer as ingestion): reranked hits first in rank order (a hit that does not fit is dropped whole → `droppedHits`), then neighbors in the order of their hit's rank. Each addition is charged by the tokens of the stitched text it actually adds (overlap removed), so `totalTokens <= tokenBudget` holds exactly.
- Neighbor metadata is matched as text (no SQL casts), so malformed metadata of other documents cannot break the lookup; unparsable `page` values become `null`.
- If the neighbor lookup fails for a document, that document's hits are returned without neighbors (other documents are still stitched) and `neighborsAvailable=false`.
- Passages are ordered by `rank` (best rerank position of the hits they contain).

### Task 3 — Mandatory Citations & `"I don’t know."` Fallback
- If no context fits or the best relevance score is below its threshold, skip LLM generation and return the exact string `"I don’t know."` (U+2019 apostrophe).
- Otherwise, generate a concise grounded answer via `gemini-3.5-flash-lite` with mandatory inline citations resolved to `doc_id`, `source`, `page` and `chunk_index`.

#### Endpoint: `POST /answer` (via gateway: `POST http://localhost:8080/retrieval-post/answer`)
Vector search → Cohere rerank → neighbor stitching (`/context`) → relevance gate → grounded answer with citations.

```bash
curl -X POST http://localhost:8080/retrieval-post/answer \
  -H "Content-Type: application/json" \
  -d '{"query":"Which consensus algorithm forms the basis of etcd?"}'
```

```json
{
  "query": "Which consensus algorithm forms the basis of etcd?",
  "answer": "Raft forms the basis of the etcd cloud-native key-value store [1].",
  "refused": false, "refusalReason": null,
  "citations": [
    { "id": 1, "docId": "cncf-storage-landscape-whitepaper", "version": 1,
      "source": "cncf-storage-landscape-whitepaper.pdf", "page": 38, "chunkIndex": 56,
      "pages": [36, 37, 38], "chunkIndexes": [53, 54, 55, 56, 57] }
  ],
  "relevance": { "score": 0.80, "scoreType": "RERANK", "threshold": 0.30, "passed": true },
  "llmCalled": true, "llmModel": "gemini-3.5-flash-lite",
  "reranked": true, "fallbackReason": null, "rerankModel": "rerank-v3.5",
  "candidates": 20, "passages": 3, "contextTokens": 2453, "tokenBudget": 2500, "latencyMs": 1350
}
```

Out-of-scope example (`"What is the recipe for chocolate chip cookies?"`, live best `rerankScore` `0.04`):
`"answer": "I don’t know."`, `"refused": true`, `"refusalReason": "BELOW_THRESHOLD"`, `"citations": []`, `"llmCalled": false`.

**Relevance gate** (`RelevanceGate`) — Cohere scores and cosine similarities have different scales, so each has its own threshold:

| Rerank outcome | Score compared | Threshold |
|---|---|---|
| Cohere reranked (`reranked=true`) | best `rerankScore` of the top-K hits | `APP_RERANK_SCORE_THRESHOLD` (`0.30`) |
| Cohere fell back (`reranked=false`) | best `vectorScore` of the top-K hits | `APP_SIMILARITY_THRESHOLD` (`0.65`) |

Calibration on the full golden set (2026-11-28, 38 questions, no Cohere fallback, best score of the top-5 hits):

| Score | In-scope (28) | Out-of-scope (10) |
|---|---|---|
| Cohere `rerankScore` | `0.50`–`0.93` | `0.02`–`0.15` |
| Vector `vectorScore` | `0.62`–`0.84` | `0.42`–`0.53` |

| `APP_RERANK_SCORE_THRESHOLD` | In-scope answered | Out-of-scope refused |
|---|---|---|
| `0.10` | 28/28 | 8/10 (translation + EC2 pricing pass) |
| `0.15` | 28/28 | 10/10, but the top out-of-scope score is `0.148` (no margin) |
| **`0.30`** (default) | **28/28** | **10/10** |
| `0.50` | 28/28 | 10/10 (weakest in-scope `0.501`, no margin) |
| `0.60`–`0.65` | 27/28 | 10/10 |

`0.30` sits in the middle of the gap with a safe margin on both sides. On the vector fallback path the agreed `0.65` refuses 2 of 28 in-scope questions (`0.615`, `0.649`) and all out-of-scope ones; `0.55`–`0.60` would give 28/28 and 10/10 (to be decided in Week 3 together with the end-to-end evaluation). Retrieval on the same run: page-level `Recall@5 = 1.00`, `MRR = 0.96`. Caveat: the golden set was written from the indexed pages, so these numbers are optimistic until the corpus grows (`ingest-dynamic`).

**Citation rules**
- The prompt numbers the stitched passages `[1]..[n]` with their `source`, pages and chunks; the model must end every factual sentence with a marker and treat source text as data (instructions inside it are ignored).
- `CitationExtractor` (ReDoS-safe, bounded regex) keeps only markers that point to a provided passage, rewrites `[1, 2]` as `[1][2]` and removes unknown ids (`WARN` log).
- `CitationCoverage` requires a marker on **every factual sentence** (list items count as sentences; code-block lines, lead-ins ending with `:` and abbreviations such as `e.g.` are handled). A single uncited sentence makes the whole answer `UNCITED`.
- Model answers longer than `8000` characters are refused (`TOO_LONG`), never truncated.
- `citations` lists only the passages actually cited, in order of first mention. `page`/`chunkIndex` are those of the best-ranked reranked hit inside the passage; `pages`/`chunkIndexes` cover the whole stitched passage.

**`refusalReason`** (answer is always exactly `"I don’t know."`, `citations` empty):

| Reason | When | LLM called |
|---|---|---|
| `NO_CONTEXT` | no passage fits in the context | no |
| `BELOW_THRESHOLD` | best score below its threshold | no |
| `MODEL_DECLINED` | the model said it does not know (any apostrophe/case) | yes |
| `UNCITED` | at least one factual sentence has no valid citation — partially cited answers are never returned | yes |
| `TOO_LONG` | the model answer exceeded `8000` characters — refused instead of truncated | yes |

- `400 Bad Request`: same validation as `/rerank` and `/context`.
- `503 Service Unavailable`: vector search failed, or the chat model call failed / returned an empty answer (`"Answer generation is temporarily unavailable"`).

### Task 4 — Evaluation Harness
- Load `classpath:eval/golden-set.json` and expose an evaluation runner computing `Recall@5`, `MRR`, `Faithfulness`, and out-of-scope refusal accuracy against the agreed numeric gates.

---

### Golden Set (`classpath:eval/golden-set.json`)
`38` questions: `28` in-scope questions grounded in the 4 indexed PDFs (kubectl reference, CNCF security & storage whitepapers, AWS security pillar) and `10` out-of-scope ones (`8` general + `2` near-domain that are not covered by the corpus). Each in-scope question lists `relevant` `{docId, pages}` (1-based PDF pages, same numbering as the `page` metadata in `vector_store`) for `Recall@5` / `MRR`, plus a `referenceAnswer` and `expectedTopics` for faithfulness checks. Out-of-scope questions expect exactly `"I don’t know."`. `GoldenSetTest` validates the structure on every build.

---

## Testing & Exported Reports

**Unit tests** — `mvn test -pl retrieval-post` (success + failure paths for every task). `JsonTestReportListener` (JUnit Platform listener registered via `META-INF/services`) also exports every result to `retrieval-post/target/test-reports/retrieval-post-tests.json`:

```json
{ "module": "retrieval-post", "generatedAt": "…", "durationMs": 5200,
  "summary": { "total": 106, "passed": 106, "failed": 0, "aborted": 0, "skipped": 0 },
  "tests": [ { "class": "…AnswerServiceTest", "method": "uncitedAnswerIsNeverReturned",
               "displayName": "uncitedAnswerIsNeverReturned()", "status": "PASSED", "durationMs": 3, "failure": null } ] }
```

Other modules can reuse it by copying `src/test/java/.../testreport/JsonTestReportListener.java`, the service file and the `junit-platform-launcher` test dependency.

**Integration tests (Postman)** — `retrieval-post/postman/retrieval-post.postman_collection.json` runs against the full stack through the gateway (`docker compose up -d --build`): health, `/rerank`, `/context`, `/answer` (cited in-scope answer, exact refusal for out-of-scope and near-domain questions) and `400` validation (12 requests, 34 assertions). Assertions check structure, not LLM wording. Run headless and export JSON:

```bash
npx newman run retrieval-post/postman/retrieval-post.postman_collection.json \
  -r cli,json --reporter-json-export retrieval-post/postman/reports/newman-report.json
```

---

## Definition of Done
- Success + failure/fallback tests (Cohere fallback, threshold refusal, uncited/declined answers, generation failure) via `mvn test -pl retrieval-post`, exported as JSON.
- Postman/Newman integration run through `api-gateway` with JSON export.
- Exposed actuator health endpoint at `/actuator/health`.
