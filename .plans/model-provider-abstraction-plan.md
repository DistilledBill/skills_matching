# Plan: pluggable assessment model (TypeSafe Jev or OpenAI gpt-6-luna)

## Context
Screening is hard-wired to TypeSafe Jev: `ScreeningService` → `TypeSafeClient` → `POST /v1/systemone`, with Jev's wire types (`SystemOneRequest`, `SystemOneResponse`, `Question`, `Answer`) used everywhere from `ScreeningPolicy` to the preview endpoint and the frontend. OpenAI now has a comparable typed-assessment API, the Decisions API with `gpt-6-luna`. Its question types map closely onto Jev's: `predicate` ≈ Noul and `score` ≈ Score. The goal is one config setting that picks the model. Everything else stays the same: questions from the job spec, policy, ranking, caching, and what-if tuning.

Decisions already made with the user:
- **Switching:** startup config only, one model active at a time, and the UI shows which one.
- **Refusals:** an OpenAI `refusal` sends the candidate to **REVIEW** with a reason. The refused value is blank and adds 0 to the composite. `policy.ts` mirrors this.
- **Confidence:** use OpenAI's own `confidence` field as is. `min_confidence` may need retuning, which the What-if panel can do for free.
- **Field references:** both models get the same question text. Jev's backticked paths (`` `resume` ``, `` `job.summary` ``) have no counterpart in the Decisions API, so the OpenAI request starts its shared input with a short note explaining the convention (see section 2). The model follows the note by convention; the API doesn't enforce it. Paths are **not** resolved in code to copy values into each question, because that would repeat the whole resume in every question, and `questions` aren't prompt-cached.

Hard constraint: **existing TypeSafe cache keys must not change**, so the current `.cache/` keeps replaying for free.

## OpenAI Decisions API facts (guide + reference, read 2026-12-11)
- **Endpoint:** `POST https://api.openai.com/v1/decisions`, with `Authorization: Bearer $OPENAI_API_KEY`.
- **Request:** `model` (`gpt-6-luna` is the only model), `input` (a string or messages; a user message can carry `input_json` parts, up to 256 KiB and 32 levels deep), and `questions` (1 to 400, answered **in order**).
  - `predicate {type, name?, instructions}` → `probability`.
  - `score {…, levels:[{label, description?}] 2–10, lowest first}` → `score` (the probability-weighted mean level index), `confidence`, and `probabilities[{value, label, probability}]`.
  - `refusal {type, name}` can come back for any single question. It is not an HTTP error.
- **Response:** `answers[]`, `model`, and `usage`.
- **Pricing:** input costs $0.10 per 1M tokens, and output is free.
- **Not documented:** error and retry statuses, a seed, and what `confidence` means.
- **No field references:** there is no backtick path, JSONPath, selector or template syntax in `instructions`. Every question sees all of `input` equally. The only documented way to scope a question is to put content in that question's own `instructions`. The guide's examples refer to input data in plain words ("the ticket", "the order evidence") that happen to match the JSON keys. So Jev's "a question points at the paths it names; other fields are context" has no API-level equivalent.

## Design

### 1. A neutral `assess` package (`src/main/java/.../assess/`)
- `Assessor` is an interface. It has `Provider provider()` and `String model()`.
  - `Object wireRequest(AssessmentRequest)` is pure and builds the exact body sent, for the preview and for cache keys.
  - `Assessment evaluate(String jobId, AssessmentRequest)` does the cache lookup, then HTTP, then parsing.
- `AssessmentRequest(Object state, Map<String, Question> questions)` is neutral, has no model, and is built by `ScreeningService`.
- **Move** `Question` and `Answer` from `typesafe/` to `assess/`, keeping their Jackson annotations, so the JSON is byte-identical and TypeSafe keys don't change. Add `Answer.Refusal()` (`"refusal"`).
- **Rename** `SystemOneResponse` to `assess/Assessment(String model, Map<String, Answer> answers, Usage usage)`. Jev's JSON parses straight into it, as today.
- **Generalize the exceptions:**
  - `typesafe/MissingApiKeyException` moves to `assess/` and takes a provider-specific message, for example `OPENAI_API_KEY is not set…`. It still maps to 503.
  - `TypeSafeException` becomes `assess/AssessmentException` (502, with `upstreamStatus`).
  - Update `web/ApiExceptionHandler.java` to match.
- **Add `assess/HttpRetry`:** extract the semaphore, the retry set (429/500/502/503/504/529 plus connection errors), and the exponential backoff with jitter from `TypeSafeClient.post`/`sleep`, so both assessors share one copy. `ClaudeClient` stays as it is.

### 2. Two implementations
- **`typesafe/TypeSafeClient implements Assessor`**
  - `wireRequest` gives `new SystemOneRequest(state, props.model(), questions)`, which is the same as today.
  - `evaluate` keeps its current flow, now through `HttpRetry`.
  - `SystemOneRequest` stays in `typesafe/`.
- **New `openai/OpenAiDecisionsClient implements Assessor`**
  - `wireRequest` builds `{model, input:[{role:"user", content:[<field note>, {type:"input_json", data: state}]}], questions:[…]}`.
  - **Field note:** an `input_text` part before the JSON, held as a constant `FIELD_REFERENCE_NOTE` in `OpenAiDecisionsClient`. It reads: "Questions refer to fields of this JSON by backticked path, such as `` `resume` `` or `` `job.summary` ``. Answer each question from the fields it names; treat other fields as background." The note is part of the request, so it's in the cache key: rewording it later re-asks every OpenAI question, the same way editing `summary` does today.
  - **Noul → `predicate`:** `instructions` = `[input_text: question + "\nTrue if: …\nFalse if: …", input_json: {requirement}]`. The `question` key is taken from the instruction map, and the remaining keys go into the JSON part.
  - **Score → `score`:** `levels` = `[{label:"level <i>", description:<level text>}]`.
  - **No `name` is sent.** Answers are matched to question ids by order, which keeps the rule that ids are never sent to the model. If the count doesn't match, it throws `AssessmentException`.
  - **Parse:**
    - `predicate` → `Answer.Noul(probability)`.
    - `score` → `Answer.Score(score, confidence, legend{i: text}, probabilities{i: p})`.
    - `refusal` → `Answer.Refusal()`.
  - It caches the raw OpenAI body, and reparses it against the request's question order when read back.
- **New `config/OpenAiProperties`** (`openai.*`): `api-key ${OPENAI_API_KEY:}`, `base-url https://api.openai.com`, `model gpt-6-luna`, `max-concurrent 8`, `max-attempts 4`, `initial-backoff 500ms`, `timeout 60s`, `cache-dir .cache-openai`. Add `openAiRestClientBuilder` to `config/HttpClientConfig.java`.

### 3. Selection and caching
- **New `config/ScreeningProperties(Provider provider)`:** `screening.provider: ${SCREENING_PROVIDER:typesafe}`, where `enum Provider {TYPESAFE, OPENAI}`. An invalid value fails at startup with Spring's binding error, the same way invalid specs do.
- **New `config/AssessConfig`:**
  - `@Bean AnswerCache` points at the **active provider's** `cache-dir`: `.cache` for TypeSafe (unchanged) and `.cache-openai` for OpenAI. The two never mix, and count and clear per job keep working.
  - `@Bean Assessor` builds the matching client.
- **`typesafe/AnswerCache`:**
  - It stops being a `@Component` tied to `TypeSafeProperties`.
  - Its constructor becomes `(Path root, JsonMapper)`, and `key(Object request)` becomes generic.
  - Move it to `assess/`.
- **`screening/ScreeningService`:**
  - Depends on `Assessor` and `AnswerCache`.
  - `request(job, resume)` returns `AssessmentRequest`, and `wireRequest(job, resume)` delegates to the assessor.
  - `isCached` uses `cache.key(assessor.wireRequest(r))`.
- **`screening/CacheMigration`:** builds keys through `assessor.wireRequest`. Legacy flat files only exist under `.cache`, so with OpenAI active it simply finds none.
- **`.gitignore`:** add `.cache-openai/`. **`.env.example`:** add `OPENAI_API_KEY=` and `SCREENING_PROVIDER=typesafe`.

### 4. Policy: refusals → REVIEW
- **`screening/ScreeningPolicy.decide(name, job, Assessment)`:**
  - A refused must-have stores `null`, sets REVIEW, and adds the reason `declined: <Label>`.
  - A refused skill stores a `null` score and confidence, adds 0 to the composite (its weight stays in the total), sets REVIEW, and adds the reason `declined: <Label>`.
- **Nullable values:** `CandidateResult` maps can now hold `null`. `CsvWriter` writes a blank cell for them.
- **Frontend:** in `frontend/src/policy.ts` and the `api.ts` types, use `number | null`. Tables show "—".

### 5. API and UI
- **New `GET /api/screenings/model`** returns `{provider, model, enabled}`, like `AssistController`'s status. The frontend fetches it once.
- **Preview** (`ScreeningController.preview`/`previewText`) returns `{provider, model, state, questions, wire}` in place of `SystemOneRequest`.
  - `PreviewPanel.tsx` still renders the neutral `noul`/`score` cards.
  - It adds an "Exact request sent" `<details>` holding `wire`.
- **Wording:** replace the hard-coded "Jev"/"TypeSafe" text with the active model's name. That covers `ErrorBox.tsx`, which should show the server's `detail` and not fixed TypeSafe text, plus `ScreenPage`, `ResultsPage`, `EditJobPage`, `ClearCache`, `PreviewPanel`, `JobsPage`, `WhatIfPanel` and `index.html`.

### 6. Tests (none call a real API)
- **Swap the mocks:** replace `@MockitoBean TypeSafeClient` with `@MockitoBean Assessor` in `ScreeningApiTest`, `WebAppApiTest`, `CacheMigrationTest`, `JobApiTest`, `ResumeApiTest` and `AssistApiTest`.
- **Add `TestAnswers.stub(assessor)`:** it sets `provider` and `model` (`jev-latest`), and makes `wireRequest` return its argument, so keys differ per resume.
- **`TestAnswers`** builds `Assessment`.
- **Update the constructors** in `TypeSafeClientTest` and `AnswerCacheTest`.
- **New `TypeSafeClientTest#cacheKeyUnchanged`:** pins the SHA-256 of a fixed request, computed **before** the refactor.
- **New `OpenAiDecisionsClientTest`** (`MockRestServiceServer`), covering:
  - strict wire JSON, with the field note as the first `input` content part, ahead of the state JSON;
  - mapping answers to ids by order;
  - a count mismatch → 502;
  - refusal parsing;
  - retries on 429/5xx;
  - no retry on 4xx;
  - a missing key → `MissingApiKeyException`;
  - a cache hit with no key.
- **New `AssessConfigTest`:**
  - `screening.provider=openai` boots, and the preview has `model == gpt-6-luna` with `wire.questions[*].type` set to `predicate` or `score`.
  - A bad provider fails at startup.
- **`ScreeningPolicyTest` and `policy.test.ts`:** one refused must-have and one refused skill each give REVIEW.
- **Fix the frontend tests** that assert Jev/TypeSafe text.
- **Test properties:** add `openai.cache-dir=target/test-cache-openai`.

### 7. Docs
- **`CLAUDE.md`:** cover the `Assessor` abstraction, `screening.provider`, the per-provider cache dirs, the test mocks, the refusal policy, and the field note (backticked paths are enforced by Jev but only a convention for OpenAI).
- **`README.md`:** add the config.
- **`docs/jev-resume-screening.{md,html}`:** add a short "Using OpenAI gpt-6-luna instead" section covering the question mapping, field references (Jev targets backticked paths; gpt-6-luna sees all input and follows the field note by convention), refusals and confidence retuning. Keep lines at 70 characters or fewer.
- **`docs/job-spec-guide.{md,html}`:** where the guide says a question "points at" the paths it names in backticks, and that `target_level` is "context only", add one sentence: with OpenAI active this is a convention the model is asked to follow, not something the API enforces. If that text is in section 3 or 7, keep `src/main/resources/assist/spec-writing-rules.md` in step.
- **`docs/screening-workflow.html`:** update `NODES`/`EDGES` to show `Assessor` → TypeSafe or OpenAI.
- **`docs/cache-workflow.html`** (still uncommitted): update for the per-provider cache dirs.

### 8. Skill: `.claude/skills/openai-decisions/SKILL.md` (lean, about 80 lines, modeled on `.claude/skills/typesafe-ai/SKILL.md`)
This is worth having because the API is newer than my training data. Without it, future sessions would guess the wire format. It would hold:
- When to use it: touching `OpenAiDecisionsClient` or designing questions for gpt-6-luna.
- "Read the live docs first", with the guide and reference URLs.
- A request and response cheat sheet.
- A Jev ↔ Decisions mapping table: Noul/predicate, Score/score, and choice.
- Project gotchas: answers are matched by order with no names sent, refusals, the `input_json` limits, undefined `confidence`, undocumented retry statuses, and questions not being prompt-cached.
- **Field references:** Jev resolves backticked state paths in question text, and Decisions has no equivalent; every question sees all of `input`. This project bridges the gap with `FIELD_REFERENCE_NOTE`. Don't add per-question copies of `input` data to emulate scoping, because they repeat the resume in every question and aren't cached. Check the live docs for a native scoping feature before changing this.
- How to verify: `MockRestServiceServer`, or a local stub through `openai.base-url`.

## Implementation order
1. Pin the current TypeSafe cache key in a test, then do the `assess/` package move and renames. All existing tests should pass with no behavior change.
2. `HttpRetry` extraction, `ScreeningProperties`, `AssessConfig`, and the generic `AnswerCache`.
3. `OpenAiProperties` and `OpenAiDecisionsClient`, with their tests.
4. Refusal policy in Java and TypeScript.
5. Status endpoint, preview shape and frontend wording.
6. Docs, then the skill.

## Verification
- Run `./mvnw test` (backend and frontend) and `cd frontend && npx tsc --noEmit`.
- **Cache keys unchanged:** start with `SCREENING_PROVIDER=typesafe` and screen backend candidates A–D. Every result should come from `.cache` (shown as "cached"), with no TypeSafe calls in the log, and the ranking should match the recorded 2026-09-24 numbers (for example candidate_a composite 0.906).
- **OpenAI run:** set `SCREENING_PROVIDER=openai` and `OPENAI_API_KEY`, then restart.
  - The UI should show "gpt-6-luna", and Preview → "Exact request sent" should show the field note first in `input`, then the state JSON, then `predicate`/`score` questions with no names.
  - Compare the two models on the questions where scoping matters most: must-haves, which name only `` `resume` ``, and `domain_relevance`, the only question that names `` `job.summary` ``. If gpt-6-luna's must-have answers look swayed by the job summary, revisit the note's wording.
  - Screen A–D, check that `.cache-openai/senior_backend_engineer/` fills, and compare the ranking against Jev.
  - Look at the confidence values and retune `min_confidence` in What-if if they sit on a different scale.
- **Missing key:** with no `OPENAI_API_KEY`, screening should return 503 with an OpenAI-specific message, and the UI should show that message.
