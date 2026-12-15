# How the answer cache key is built

The answer cache stores each of the model's answers in `<cache-dir>/<jobId>/<key>.json`: `.cache/` for Jev (TypeSafe) and `.cache-openai/` for gpt-6-luna (OpenAI). Only the active provider's folder (`screening.provider`) is read or written. The key comes from one line in [`AnswerCache.key`](../src/main/java/com/example/resumescreening/assess/AnswerCache.java):

```java
byte[] json = canonical.writeValueAsBytes(
        canonical.convertValue(request, Object.class));
```

`request` is `assessor.wireRequest(...)`: the exact body the active model would be sent. For Jev that is a `SystemOneRequest` record (model, state, questions keyed by id). For OpenAI it is a nested `Map` (model, an `input` holding the field note and the state, and a `questions` list). This line turns it into a **canonical byte string**: the same JSON bytes every time for the same logical request. The next line hashes those bytes with SHA-256 to make the key. The line runs in two steps, inside out.

## What is hashed, per model

| | Jev (`TypeSafeClient`) | gpt-6-luna (`OpenAiDecisionsClient`) |
|---|---|---|
| Wire request | `SystemOneRequest` record | nested `Map` and `List`s |
| Model | `model`: `typesafe.model` (`jev-latest`) | `model`: `openai.model` (`gpt-6-luna`) |
| State `{job, resume}` | `state` | `input[0].content[1].data` (`input_json`) |
| Field note | none | `input[0].content[0].text` (`input_text`), the same in every request |
| Questions | map keyed by id (`must_<id>`, `skill_<id>`) | list sorted by id, with no ids or names |
| Question ids | in the key | not sent: only the order they sort into is in the key |
| Cache folder | `.cache/<jobId>/` | `.cache-openai/<jobId>/` |

Weights and thresholds are in neither. The same `AnswerCache.key` hashes both, so the rules below apply to both.

## Step 1: `convertValue(request, Object.class)` turns records into plain maps

- Jackson serializes the request in memory and reads it back as generic Java objects, not as the original types. Every JSON object becomes a `Map`, every array a `List`, and values become strings, numbers and booleans.
- For Jev, the `SystemOneRequest` record, each `Question` record and the `NoulCriteria` record all become maps. OpenAI's wire request is already made of maps and lists, so this step changes nothing in it.
- Jackson annotations still apply, because this goes through serialization. For example, `@JsonProperty("true")` and `@JsonInclude(NON_NULL)` on the question records still shape the output.

## Step 2: `writeValueAsBytes(...)` writes compact JSON with every key sorted

- `canonical` is the app's normal `JsonMapper` with `SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS` turned on (set in the `AnswerCache` constructor), so every map's entries are written in alphabetical key order.
- The output is compact UTF-8 bytes with no whitespace.

## Why the round trip through maps is needed

`ORDER_MAP_ENTRIES_BY_KEYS` sorts the entries of every `Map`, at any depth, but not the fields of a record. Records are written in declaration order: `state, model, questions` for `SystemOneRequest`, and `type, instructions, criteria` for a question. Converting the records to maps first makes the sort apply to them too, so every level of nesting is sorted. That's what the code comment ("Round-trip through plain maps so every level of the JSON is key-sorted") refers to.

## What this gives the cache

- **The same request always gets the same key,** however it was built. For example, `questions` is a `LinkedHashMap` filled in spec order, so reordering must-haves or skills changes the order entries are inserted. After sorting, the bytes are identical. That's why reordering is free in the spec editor's cost note. The OpenAI request sends `questions` as a list, so `OpenAiDecisionsClient` sorts them by id before sending (and maps answers back in that order). That keeps reordering free under either model.
- **Any real change gives a different key.** Changing the title, target level, summary, resume text, a question or its levels, or the model changes the bytes, and so the SHA-256. The next screening then asks the model again. Under OpenAI the field note (`OpenAiDecisionsClient.FIELD_REFERENCE_NOTE`) is part of every request too, so rewording it changes every OpenAI key.
- **Question ids differ between the models.** Under Jev an id is a map key, so renaming one changes the key. Under OpenAI ids are not sent, so renaming one changes the key only if it moves the question to a different place in the id order. If it doesn't, the cached answers still match by position. The spec editor's cost note treats any id change as paid, which is the safe side for both.
- **Jev's keys must never change,** so the existing `.cache/` keeps replaying. `TypeSafeClientTest#cacheKeyUnchanged` pins the SHA-256 of a fixed request. That is why `SystemOneRequest`, `Question` and `Answer` keep their field names and Jackson annotations.

## What it doesn't normalise

- **List order:** lists keep their order, so reordering a skill's levels does change the key. That's correct, since level order matters to the model. The OpenAI request is mostly lists (`input`, its `content` parts, `questions`, each score's `levels`), so `OpenAiDecisionsClient` builds them in a fixed order: the field note before the state, and the questions sorted by id.
- **String contents:** they're used exactly as given. The title, for example, isn't trimmed here. The summary and target level are trimmed earlier, in [`ScreeningService`](../src/main/java/com/example/resumescreening/screening/ScreeningService.java).

## Example

For Jev, both of these insertion orders produce the same bytes, because the key sorts the map:

```
{"skill_b":…, "must_a":…}  →  {"must_a":…,"skill_b":…}
{"must_a":…, "skill_b":…}  →  {"must_a":…,"skill_b":…}
```

For gpt-6-luna, the key can't sort a list, so the client sorts the questions by id before building the request. The ids themselves are then dropped:

```
spec order skill_b, must_a  →  [{must_a's question}, {skill_b's question}]
spec order must_a, skill_b  →  [{must_a's question}, {skill_b's question}]
```

Then SHA-256 gives 64 hex characters, and the answer is stored as `.cache/<jobId>/<key>.json` (`.cache-openai/<jobId>/<key>.json` under OpenAI).

See also [Cache workflow](cache-workflow.html), an animated walkthrough of how answers are cached and replayed.
