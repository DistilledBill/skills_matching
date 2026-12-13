---
name: openai-decisions
description: >
  OpenAI's Decisions API (POST /v1/decisions, model gpt-6-luna): typed
  predicate, score and choice answers with probabilities instead of text. Use
  when changing OpenAiDecisionsClient or its tests, mapping this project's
  questions onto the Decisions wire format, or designing questions for
  gpt-6-luna. The API is newer than most training data: read the live docs
  first and don't guess the wire format.
---

# OpenAI Decisions API (gpt-6-luna)

This project can screen with Jev (TypeSafe) or gpt-6-luna, chosen by
`screening.provider`. Both sit behind `assess/Assessor`; the OpenAI side is
`openai/OpenAiDecisionsClient`. Policy, caching and ranking don't know which
model answered.

## Read the live docs first

The docs are the source of truth. Read them before editing the client.

- Guide: https://developers.openai.com/api/docs/guides/decisions
- Reference (Markdown): https://developers.openai.com/api/reference/resources/decisions/methods/create/index.md

If they can't be reached, say so and keep to the facts below. Don't invent
version-dependent details.

## Cheat sheet (re-checked against the live docs 2026-12-12)

Request:

- `POST https://api.openai.com/v1/decisions`, `Authorization: Bearer $OPENAI_API_KEY`.
- Fields: `model` (`gpt-6-luna`, the only model; no dated snapshot or alias),
  `input` (shared evidence for every question), `questions` (1 to 400).
  Optional: `prompt_cache_key` (max 64 chars), `prompt_cache_options`,
  `safety_identifier` (max 128 chars).
- `input` is a string (max 10,485,760) or a list of items (max 131,072):
  - `user` messages: `input_text`, `input_image` and `input_json` parts.
  - `developer`/`system` messages: `input_text` only (system is treated as
    developer).
  - `assistant` messages: `output_text` and `refusal` parts. Function and
    custom-tool call and output items are also accepted.
  - Not supported: files (`file_id`), audio and item references. PDFs aren't
    mentioned; treat them as unsupported (this project sends PDFBox text).
- `input_json` (`{type, data}`): at most 256 KiB of compact UTF-8 JSON, 32
  levels deep and 10,000 values.
- A question's `instructions` is a string (max 1,048,576) or a list of 1 to
  16,384 parts. The reference schema allows **`input_text`, `input_image` and
  `input_json`** parts there, with no message wrapper or `role`. The guide only
  shows text and images in instructions. Cache breakpoints aren't allowed in
  instructions. This project sends a plain string (see gotchas).
- `name` is optional in the schema. The guide says: "Give each question a
  unique `name` to identify its answer; the API echoes that name in the
  response." This project sends none.

Question types:

- `predicate {type, name?, instructions}` returns `probability`, "an estimate
  from 0 to 1 that the condition is true".
- `score {…, levels:[{label, description?}]}` takes 2 to 10 levels, lowest
  first. It returns `score` (the probability-weighted average of level
  indices, so it can fall between levels), `confidence` and
  `probabilities[{value, label, probability}]` (`value` is the 0-based index).
- `choice {…, choices:[{value, description?}]}` takes 2 to 255 unique values,
  each a string or a boolean (`"true"` and `true` are different values). It
  returns `choice`, `confidence` and `probabilities[{value, probability}]`, with
  **no `label`**. This project doesn't use it.
- `refusal {type, name}` can come back for any single question; `name` is
  `null` when the question was unnamed. It is an answer, not an HTTP error, and
  the other questions are still answered. What triggers one isn't documented.

Response:

- `answers[]` "in question order" (reference only; the guide doesn't say),
  `model`, and `usage`: `input_tokens`, `input_tokens_details {cached_tokens,
  cache_write_tokens}` (both already counted in `input_tokens`),
  `output_tokens`, `output_tokens_details {reasoning_tokens}`, `total_tokens`.
  Every response cached by this project so far reports 0 output, reasoning,
  cached and cache-write tokens.

Prompt caching:

- By default there is an implicit breakpoint at the end of shared `input`. The
  reusable prefix must be at least 1,024 tokens, and question content
  (including question images) is outside it and never counts.
- `prompt_cache_options.mode` is `implicit` (default) or `explicit`; explicit
  uses `prompt_cache_breakpoint: {"mode": "explicit"}` on `input_text` or
  `input_image` parts in `input` (up to four per request), and a request with
  none marked isn't cached. `ttl` is only `30m`.
- Here the shared input is mostly the resume, which differs per request, so
  OpenAI's prompt cache doesn't help; the project's `AnswerCache` does.

Pricing (per 1M tokens):

- Uncached input $0.10, cached input $0.01. The guide says "Output tokens are
  not charged" and "These rates apply to `/v1/decisions`". The general pricing
  page lists gpt-6-luna output at $0.50 and has no Decisions exception. The
  docs don't resolve this. It costs nothing so far, because responses report 0
  output tokens. `OpenAiDecisionsClient` logs a warning when a fresh (not
  cached) response reports any, so a billing change gets noticed.

**Not documented:** what `confidence` means, any calibration claim, a seed or
determinism, model versions, context-window size, supported languages, HTTP
error statuses, and retry guidance. Don't fill these gaps from memory.

## Jev to Decisions mapping

| This project | Jev | Decisions |
| --- | --- | --- |
| must-have | Noul (`noul`) | `predicate` (`probability`) |
| skill | Score (`score`, `confidence`, `legend`, `probabilities`) | `score` with levels labelled `level <i>` and the level text as `description` |
| not used | Choice | `choice` (`probabilities` have no `label`) |
| declined | n/a | `refusal` |

## Project gotchas

- **Answers are matched by order.** No `name` is sent, which keeps the rule that
  question ids never reach the model. The reference says answers come back in
  question order; the guide page is silent on it. A count mismatch throws
  `AssessmentException` (502). Questions are sent sorted by id, because list
  order is part of the cache key and reordering the spec must stay free.
- **Parse strictly, cache only good answers.** A missing or non-numeric
  `probability`, `score` or `confidence` throws; it never becomes 0. A response
  is cached only after it parses and holds no refusal, so a refusal is asked
  again on the next screening.
- **Instructions are one string:** the question text, then for must-haves a
  `requirement: <text>` line, then `True if:` and `False if:` lines. This is
  the project's choice, not an API limit: the schema also takes `input_json`
  parts in `instructions`, so a must-have could carry `{requirement}` as JSON,
  as Jev's structured instructions do. Switching would change every OpenAI
  cache key and re-ask every resume, so weigh that before doing it.
- **Refusals become `Answer.Refusal`.** `ScreeningPolicy` sends that candidate to
  REVIEW with `declined: <Label>`, stores `null`, and counts 0 in the composite.
- **Retries:** `HttpRetry` is shared with TypeSafe and retries 429, 500, 502,
  503, 504, 529 and connection errors. The Decisions docs list no error
  statuses and give no retry guidance, so the whole set is our choice, not the
  API's. No retry on other 4xx.
- **`confidence` may not share Jev's scale.** Retune `min_confidence` in the
  What-if panel after a real run; it's free.
- **`questions` aren't prompt-cached**, so anything repeated per question is
  paid for every time.

## Field references

Jev resolves backticked state paths in question text (`` `resume` ``,
`` `job.summary` ``). Decisions has no such syntax: every question sees all of
`input`, and the only documented way to give one question its own evidence is
its `instructions` (text, images or `input_json`). The guide says: "Put
evidence that all questions share in `input`."
This project bridges the gap with `FIELD_REFERENCE_NOTE`, an `input_text` part
placed before the state JSON. It is a convention the model is asked to follow,
not something the API enforces. The note is part of the request, so rewording
it changes every OpenAI cache key.

Don't copy `input` data into each question to emulate scoping: it repeats the
resume in every question, and questions aren't cached. Check the live docs for
a native scoping feature before changing this.

## Verify without paying

- `OpenAiDecisionsClientTest` uses `MockRestServiceServer`. Assert the strict
  wire JSON: the field note first, then the state JSON, then questions with no
  names.
- For a manual run, point `openai.base-url` at a local stub.
- `GET /api/screenings/model` and the preview's `wire` field show what is
  active and exactly what would be sent. Neither calls the API.
