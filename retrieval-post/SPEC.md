# `retrieval-post` — Technical Specification (Story 4)

- **Owner:** Antonio (AI, Retrieval & Evaluation) — **Branch:** `feat/retrieval-post`
- **Epic 1 Scope:** **Story 4 Complete (Tasks 1, 2, 3, 4)** (per `epic1_team_plan.md`)
- **Service Name:** `retrieval-post` (`server.port: ${SERVER_PORT:8084}`)
- **Schema Role:** `spring.ai.vectorstore.pgvector.initialize-schema=false` (waits for `ingest-static` healthy).
- **Gateway auth:** every call through `api-gateway` needs `X-API-Key: <GATEWAY_API_KEY>` (value from `.env`); only `GET /retrieval-post/actuator/health` is public. The gateway removes the header before forwarding, so `retrieval-post` itself never sees it.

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
| Google AI Studio API Key | *(required in Compose)* | `LLM_API_KEY` |
| Embedding Model / Dimensions *(direct vector fallback)* | `gemini-embedding-001` / `1536` | `LLM_EMBEDDING_MODEL` / `EMBEDDING_DIMENSIONS` |
| Golden Evaluation Set | `classpath:eval/golden-set.json` | `APP_EVAL_GOLDEN_SET_RESOURCE` |
| Pause between golden questions (ms, `0..60000`) | `0` | `APP_EVAL_DELAY_MS` |
| Candidates from retrieval-pre (`false` = direct vector search) | `true` | `APP_RETRIEVAL_PRE_ENABLED` |
| retrieval-pre Eureka service id | `retrieval-pre` | `APP_RETRIEVAL_PRE_SERVICE_ID` |
| retrieval-pre direct URL (skips Eureka, e.g. `http://localhost:8083`) | *(empty)* | `APP_RETRIEVAL_PRE_URL` |
| retrieval-pre read timeout (connect timeout capped at `1000`) | `8000` | `APP_RETRIEVAL_PRE_TIMEOUT_MS` |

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
Gets the top `APP_RERANK_TOP_N` candidates from `retrieval-pre` (see *Week 3 — Candidates from retrieval-pre* below), then reranks them with Cohere down to `APP_RERANK_TOP_K`. If retrieval-pre is disabled or unavailable, `retrieval-post` searches pgvector itself (latest versions only, `is_latest == true`).

```bash
curl -X POST http://localhost:8080/retrieval-post/rerank \
  -H "X-API-Key: $GATEWAY_API_KEY" \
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

### Week 3 — Candidates from retrieval-pre (end-to-end integration)
`/rerank`, `/context`, `/answer` and `/eval/run` take their candidates from `retrieval-pre` `POST /query/expand`: metadata filters → normalization → acronym expansion → multi-query variants → one pgvector search per query → RRF fusion (top `APP_RERANK_TOP_N`).

- **Discovery:** the instance is found through Eureka (`APP_RETRIEVAL_PRE_SERVICE_ID`, client-side load balancing). `APP_RETRIEVAL_PRE_URL` skips Eureka (local runs).
- **Ordering and scores:**
  - RRF order is kept as the candidate order.
  - Each candidate's score is its best cosine similarity across the fused queries, so the vector relevance gate (`APP_SIMILARITY_THRESHOLD`) keeps its scale when Cohere falls back.
  - Cohere reranks against the user's query, not the expanded one.
- **Optional filters:** every endpoint accepts `filters` next to `query`, with the same fields and rules as retrieval-pre's `/filters/validate`:

```bash
curl -X POST http://localhost:8080/retrieval-post/answer \
  -H "X-API-Key: $GATEWAY_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"query":"Which consensus algorithm forms the basis of etcd?","filters":{"doc_id":"cncf-storage-landscape-whitepaper"}}'
```

- **Responses** carry a `retrieval` block:

```json
"retrieval": {
  "source": "RETRIEVAL_PRE", "fallbackReason": null,
  "expandedQuery": "how to roll back a K8s (Kubernetes) deployment with kubectl",
  "retrievalQueries": ["how to roll back a K8s (Kubernetes) deployment with kubectl", "kubectl rollout undo deployment", "…"],
  "multiQueryFallback": false
}
```

- **Fallback rules:**

| Situation | Result |
|---|---|
| retrieval-pre answers | `source = RETRIEVAL_PRE` |
| retrieval-pre returns `400` (e.g. unknown filter field) | `400` with retrieval-pre's message, no fallback |
| retrieval-pre unreachable (no Eureka instance, timeout, `5xx`), **no filters** | direct vector search: `source = VECTOR_SEARCH`, `fallbackReason = RETRIEVAL_PRE_UNAVAILABLE` (details only in the log) |
| retrieval-pre unreachable, **filters sent** | `503` (`"Candidate retrieval is temporarily unavailable"`): filters are never silently ignored |
| `APP_RETRIEVAL_PRE_ENABLED=false` | direct vector search; a request with `filters` gets `400` |

- **Behaviour seen live:**
  - Right after `retrieval-post` starts, it may not see retrieval-pre in Eureka for about 30 s. Unfiltered requests fall back during that time.
  - A stopped retrieval-pre container costs at most the `1 s` connect timeout before the fallback (measured: 3.3 s total answer latency).
- `400` validation: `filters` must have at most 20 entries, without blank names or values. Fields, operators and values are validated by retrieval-pre.

### Task 2 — Neighbor Stitching with Token Budget
- Expand top chunks with adjacent sibling chunks (`chunk_index - 1`, `chunk_index + 1`) for the same `doc_id` and `version`.
- Deduplicate overlapping chunks and respect `APP_TOKEN_BUDGET=2500` max context tokens.

#### Endpoint: `POST /context` (via gateway: `POST http://localhost:8080/retrieval-post/context`)
Vector search → Cohere rerank → neighbor stitching. Returns the budget-bounded context that answer generation (Task 3) will use.

```bash
curl -X POST http://localhost:8080/retrieval-post/context \
  -H "X-API-Key: $GATEWAY_API_KEY" \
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
- Request `filters` also apply to neighbors. `doc_id`, `version`, `source` and `is_latest` are the same for every chunk of a document version, so neighbors always satisfy them. `page` differs per chunk: with a `page` filter only neighbors on one of the requested pages (and with a known page) are stitched, so `/context`, `/answer` and their citations never include pages outside the filter. Under `logic=OR` this is stricter than the filter itself, never looser.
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
  -H "X-API-Key: $GATEWAY_API_KEY" \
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

#### Endpoint: `POST /eval/run` (via gateway: `POST http://localhost:8080/retrieval-post/eval/run`)
Runs every golden question through exactly the same path as `POST /answer` (vector search → Cohere rerank → neighbor stitching → relevance gate → cited answer), scores it, and returns the report synchronously. The body is optional: `{}` (or no body) runs the whole set, `{"questionIds": [...]}` runs a subset.

```bash
curl -X POST http://localhost:8080/retrieval-post/eval/run -H "X-API-Key: $GATEWAY_API_KEY" -H "Content-Type: application/json" -d '{}'

# quick smoke run on two questions
curl -X POST http://localhost:8080/retrieval-post/eval/run -H "X-API-Key: $GATEWAY_API_KEY" -H "Content-Type: application/json" -d '{"questionIds":["kubectl-001","oos-001"]}'
```

```json
{
  "goldenSet": "classpath:eval/golden-set.json", "goldenSetVersion": 1,
  "startedAt": "2026-11-30T16:41:56Z", "durationMs": 169277,
  "totalQuestions": 38, "inScopeQuestions": 28, "outOfScopeQuestions": 10,
  "errors": 0, "rerankFallbacks": 8, "vectorSearchCandidates": 0,
  "recallAt5": 1.0, "hitRateAt5": 1.0, "mrr": 0.9018,
  "faithfulness": 1.0, "judgedAnswers": 28, "judgeErrors": 0,
  "inScopeAnswerRate": 1.0, "outOfScopeRefusalAccuracy": 1.0, "topicCoverage": 0.7887,
  "scoreSeparation": {
    "rerank": { "inScopeMin": 0.50, "outOfScopeMax": 0.15, "margin": 0.35, "inScope": 28, "outOfScope": 10 },
    "vector": { "inScopeMin": 0.60, "outOfScopeMax": 0.47, "margin": 0.13, "inScope": 28, "outOfScope": 10 }
  },
  "gates": {
    "recallAt5":    { "target": 0.80, "actual": 1.0,    "passed": true },
    "mrr":          { "target": 0.70, "actual": 0.9018, "passed": true },
    "faithfulness": { "target": 0.90, "actual": 1.0,    "passed": true }
  },
  "passed": true,
  "questions": [
    { "id": "kubectl-001", "inScope": true, "category": null,
      "answer": "Use `kubectl rollout undo deployment/<name>` [1]. …", "refused": false, "refusalReason": null,
      "correctOutcome": true, "recallAt5": 1.0, "reciprocalRank": 1.0, "firstRelevantRank": 1,
      "faithfulness": 1.0, "claims": 3, "unsupportedClaims": [], "topicCoverage": 0.67,
      "reranked": true, "bestRerankScore": 0.91, "fallbackVectorScore": 0.76, "candidateSource": "RETRIEVAL_PRE",
      "latencyMs": 2100, "judgeError": null, "error": null }
  ]
}
```
*(Top-level numbers from the first live run below; the `questions[]` entry is shortened.)*

**Final Week 3 run (2026-12-01, after PR #12: through the `X-API-Key`-protected gateway, candidates from retrieval-pre, 385 chunks / 4 PDFs, Cohere trial key, `APP_EVAL_DELAY_MS=6000`, citation prompt tuned):**

| Metric | Result | Target |
|---|---|---|
| `Recall@5` | `1.00` (hit rate `1.00`) | `>= 0.80` ✅ |
| `MRR` | `0.96` | `>= 0.70` ✅ |
| `Faithfulness` | `1.00` (28/28 answers judged, 0 judge errors) | `>= 0.90` ✅ |
| In-scope answered | `28/28` | — |
| Out-of-scope refused with exact `"I don’t know."` | `10/10` (all `BELOW_THRESHOLD`, no LLM call) | — |
| `topicCoverage` | `0.78` | — |

- `errors = 0`, `rerankFallbacks = 0` (the `6 s` pause keeps Cohere under the trial rate limit), `vectorSearchCandidates = 0`, `passed = true`, `346 s` (under the gateway's `10m` timeout).
- Compared with the 2026-11-30 run: the `kubectl-002` `UNCITED` refusal is gone (prompt tuning below) and `MRR` went from `0.95` to `0.96` with no Cohere fallbacks.

#### Week 3 prompt tuning — one-sentence command answers
`kubectl-002` ("scale a ReplicaSet named foo") and sometimes `kubectl-001` were refused as `UNCITED`: the model answered correctly in one sentence (``You can scale … using `kubectl scale --replicas=3 rs/foo`.``) but left out the `[n]` marker, so the citation check refused the answer. Rule 1 of the system prompt now says that one-sentence and command answers need a marker too, with an example (``Run `kubectl get pods` to list the pods [2].``). Measured live on the two questions: before, 4 of 6 answers were refused; after, 10 of 10 were answered with a citation. The citation check itself is unchanged (no uncited answer is ever returned). The `UNCITED` warning now logs the start of the raw answer (line breaks escaped) to make such cases visible.

#### Week 3 threshold calibration (`scoreSeparation`, re-run on 2026-12-01 with the exact fallback score)

| Gate score | Lowest in-scope | Highest out-of-scope | Margin | Threshold | Result on the 38 questions |
|---|---|---|---|---|---|
| Cohere `rerank` (`APP_RERANK_SCORE_THRESHOLD`) | `0.501` (`kubectl-005`) | `0.148` (`oos-010`) | `0.35` | `0.30` | 28/28 answered, 10/10 refused; `0.30` sits near the middle of the gap |
| Cosine `vector` (`APP_SIMILARITY_THRESHOLD`, only when Cohere falls back) | `0.662` (`security-006`) | `0.549` (`oos-010`) | `0.11` | `0.65` (kept) | 28/28 answered, 10/10 refused; `security-006` passes by only `0.012` |

- Any vector threshold from `0.55` to `0.66` separates the two groups on this run. `0.65` stays (agreed value, the cautious side); `0.60` would leave about `0.05` on both sides if fallback refusals of in-scope questions show up later.
- `fallbackVectorScore` is computed in `RerankService` from the first top-K candidates in retrieval order, exactly the chunks a Cohere fallback keeps (with retrieval-pre that is RRF order, not cosine order), so the vector row is the score the fallback gate would really compare, measured on every question even though no Cohere fallback happened. (The first calibration of the day used the best cosine among the Cohere-reranked chunks, an approximation: in-scope min `0.651`, out-of-scope max `0.545`.)
- Re-run metrics: identical gates (`Recall@5 1.00`, `MRR 0.96`, `Faithfulness 1.00`, 28/28, 10/10, `passed = true`, 346 s). The first 3 questions ran right after a `retrieval-post` restart, before it saw retrieval-pre in Eureka, and used direct vector search (`vectorSearchCandidates = 3`, the documented fallback); their scores are not the minima.
- The rerank gate decides almost every request (0 fallbacks with `APP_EVAL_DELAY_MS=6000`), so the vector threshold only matters when Cohere is down or rate-limited.

**Live run on the full system (2026-11-30, Week 3 E2E: candidates from retrieval-pre, 385 chunks / 4 PDFs, Cohere trial key, `APP_EVAL_DELAY_MS=0`):**

| Metric | Result | Target |
|---|---|---|
| `Recall@5` | `0.98` | `>= 0.80` ✅ |
| `MRR` | `0.95` | `>= 0.70` ✅ |
| `Faithfulness` | `1.00` (26 answers judged, 1 judge error) | `>= 0.90` ✅ |
| In-scope answered | `27/28` | — |
| Out-of-scope refused with exact `"I don’t know."` | `10/10` | — |
| `topicCoverage` | `0.80` | — |

- `errors = 0`, `vectorSearchCandidates = 0` (every question used retrieval-pre), `passed = true`, `257 s`.
- `MRR` rose from `0.90` to `0.95` compared with direct vector search, with a similar number of Cohere `429` fallbacks (7 vs 8).
- Deviations:
  - `kubectl-002` was refused as `UNCITED`: the model wrote one sentence without a marker.
  - `security-002` found one of its two labelled pages (recall `0.5`), on a question where Cohere had fallen back.
- The run takes over 4 minutes now that every question also gets multi-query variants. Keep it under the gateway's `10m` response timeout (`APP_GATEWAY_RESPONSE_TIMEOUT`), or run a subset with `questionIds`.

**First live run (2026-11-30, before the E2E integration: direct vector search, `APP_EVAL_DELAY_MS=0`):**

| Metric | Result | Target |
|---|---|---|
| `Recall@5` | `1.00` | `>= 0.80` ✅ |
| `MRR` | `0.90` | `>= 0.70` ✅ |
| `Faithfulness` | `1.00` (28/28 answers judged) | `>= 0.90` ✅ |
| In-scope answered | `28/28` | — |
| Out-of-scope refused with exact `"I don’t know."` | `10/10` | — |
| `topicCoverage` | `0.79` | — |

`errors = 0`, `passed = true`, `169 s`. 3 transient Gemini failures were recovered by the retry. 8 questions hit the Cohere trial rate limit (`429`) and used vector order, which is why `MRR` is lower than the `0.96` measured with full reranking on 2026-11-28. Caveat: the golden set was written from the indexed pages, so the numbers are optimistic until the corpus grows.

**Metrics**

| Metric | Computed on | Definition |
|---|---|---|
| `recallAt5` (gate `>= 0.80`) | in-scope questions | page-level: labelled `(docId, page)` pairs found among the top-5 reranked chunks / labelled pairs, averaged |
| `hitRateAt5` | in-scope questions | share of questions with at least one relevant chunk in the top 5 |
| `mrr` (gate `>= 0.70`) | in-scope questions | mean of `1 / rank` of the first relevant chunk in the top 5 (`0` when none) |
| `faithfulness` (gate `>= 0.90`) | every non-refused answer | LLM judge (`gemini-3.5-flash-lite`, `GeminiFaithfulnessJudge`) splits the answer into atomic claims and marks each as supported or not by the stitched passages the answer was generated from; score = supported / claims, averaged |
| `inScopeAnswerRate` | in-scope questions | answered instead of refused |
| `outOfScopeRefusalAccuracy` | out-of-scope questions | answered with exactly `"I don’t know."` |
| `topicCoverage` | answered in-scope questions | share of `expectedTopics` mentioned in the answer (case-insensitive) |
| `questions[].bestRerankScore` / `fallbackVectorScore` | every question that ran | best Cohere relevance score among the top-K chunks (`null` when Cohere fell back), compared with `APP_RERANK_SCORE_THRESHOLD`; and best cosine among the first top-K candidates in retrieval (RRF) order, i.e. exactly what the gate compares with `APP_SIMILARITY_THRESHOLD` when Cohere falls back. `fallbackVectorScore` is also computed when Cohere succeeded, so runs without fallbacks still calibrate the fallback threshold |
| `scoreSeparation.rerank` / `.vector` | questions carrying that score | `inScopeMin` (lowest in-scope best score), `outOfScopeMax` (highest out-of-scope best score) and `margin = inScopeMin - outOfScopeMax`; a positive margin means any threshold in `(outOfScopeMax, inScopeMin]` answers every in-scope and refuses every out-of-scope question. Used to calibrate both thresholds |

- A chunk is relevant when its `doc_id` and `page` metadata match a labelled pair, the same 1-based page numbering as `vector_store`.
- `passed` is `true` only when all three gates pass **and** `errors == 0`.
- Refused answers are not judged (a refusal states no facts). A system that refuses everything would score `faithfulness = null`, so the gate fails; `inScopeAnswerRate` makes over-refusal visible anyway.
- The judge returns `{"claims":[{"claim":"…","supported":true}]}`; the score is computed in code, so the model never has to count. Sources, question and answer are sent as delimited data and instructions inside them are ignored.
- **Failure handling:**
  - Every answer and every judge call is retried once after `2 s`, because Gemini sometimes fails transiently (`503`/`429`).
  - A question whose retrieval or generation still fails is recorded with `error` (`errors` counter) and the run continues; it is left out of the averages and makes `passed=false`.
  - A judge failure that persists (call error, invalid JSON, no claims) is recorded as `judgeError` (`judgeErrors` counter); that answer is left out of `faithfulness`. The raw judge output is logged at `WARN` when it cannot be parsed.
  - `rerankFallbacks` counts questions where Cohere fell back to vector order (e.g. trial-key rate limit `~10 req/min`). Set `APP_EVAL_DELAY_MS=6000` to space the calls.
- **Cost & time:** about one embedding, one Cohere call and one Gemini answer per question, plus one judge call per answered question plus retrieval-pre's variant generation and per-variant embeddings (about 4–5 min for the full set). Keep the run (about `APP_EVAL_DELAY_MS × questions` plus 4–5 min) under the gateway's `10m` response timeout (`APP_GATEWAY_RESPONSE_TIMEOUT`), or run a subset with `questionIds`.
- Errors:
  - `400 Bad Request`: unknown or blank id in `questionIds`, more than 100 ids, or malformed JSON (checked before any model call).
  - `409 Conflict`: another evaluation run is still in progress (only one at a time, because every run makes dozens of paid calls).
  - `500 Internal Server Error`: the golden set is missing or malformed (`"Golden set could not be loaded"`).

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
  --env-var "gatewayApiKey=$GATEWAY_API_KEY" \
  -r cli,json --reporter-json-export retrieval-post/postman/reports/newman-report.json
```

The unified collection `postman/edupulse-rag.postman_collection.json` (Folder 3) also covers the evaluation harness: an unknown `questionIds` entry (`400`) and the full golden-set run asserting `Recall@5 >= 0.80`, `MRR >= 0.70`, `Faithfulness >= 0.90`, `errors == 0` and exact refusals for every out-of-scope question. The full run takes minutes (about `346 s` when paced with `APP_EVAL_DELAY_MS=6000`), so give Newman a request timeout matching `APP_GATEWAY_RESPONSE_TIMEOUT=10m` (e.g. `--timeout-request 600000`).

---

## Definition of Done
- Success + failure/fallback tests (Cohere fallback, threshold refusal, uncited/declined answers, generation failure) via `mvn test -pl retrieval-post`, exported as JSON.
- Postman/Newman integration run through `api-gateway` with JSON export.
- Exposed actuator health endpoint at `/actuator/health`.
