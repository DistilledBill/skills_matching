# How the answer cache key is built

The answer cache stores each of Jev's answers in `.cache/<jobId>/<key>.json`. The key comes from one line in [`AnswerCache.key`](../src/main/java/com/example/resumescreening/typesafe/AnswerCache.java):

```java
byte[] json = canonical.writeValueAsBytes(
        canonical.convertValue(request, Object.class));
```

This line turns a `SystemOneRequest` into a **canonical byte string**: the same JSON bytes every time for the same logical request. The next line hashes those bytes with SHA-256 to make the key. The line runs in two steps, inside out.

## Step 1: `convertValue(request, Object.class)` turns records into plain maps

- Jackson serializes the request in memory and reads it back as generic Java objects, not as `SystemOneRequest`. Every JSON object becomes a `Map`, every array a `List`, and values become strings, numbers and booleans.
- The `SystemOneRequest` record, each `Question` record and the `NoulCriteria` record all become maps.
- Jackson annotations still apply, because this goes through serialization. For example, `@JsonProperty("true")` and `@JsonInclude(NON_NULL)` on the question records still shape the output.

## Step 2: `writeValueAsBytes(...)` writes compact JSON with every key sorted

- `canonical` is the app's normal `JsonMapper` with `SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS` turned on (set in the `AnswerCache` constructor), so every map's entries are written in alphabetical key order.
- The output is compact UTF-8 bytes with no whitespace.

## Why the round trip through maps is needed

`ORDER_MAP_ENTRIES_BY_KEYS` sorts the entries of a `Map`, but not the fields of a record. Records are written in declaration order. Converting everything to maps first makes the sort apply at every level of nesting. That's what the code comment ("Round-trip through plain maps so every level of the JSON is key-sorted") refers to.

## What this gives the cache

- **The same request always gets the same key,** however it was built. For example, `questions` is a `LinkedHashMap` filled in spec order, so reordering must-haves or skills changes the order entries are inserted. After sorting, the bytes are identical. That's why reordering is free in the spec editor's cost note. The OpenAI request sends `questions` as a list, so `OpenAiDecisionsClient` sorts them by id before sending (and maps answers back in that order). That keeps reordering free under either model.
- **Any real change gives a different key.** Changing the title, summary, resume text, a question or its levels, a question id or the model changes the bytes, and so the SHA-256. The next screening then asks Jev again.

## What it doesn't normalise

- **List order:** lists keep their order, so reordering a skill's levels does change the key. That's correct, since level order matters to Jev.
- **String contents:** they're used exactly as given. The title, for example, isn't trimmed here. The summary and target level are trimmed earlier, in [`ScreeningService`](../src/main/java/com/example/resumescreening/screening/ScreeningService.java).

## Example

Both of these insertion orders produce the same bytes:

```
{"skill_b":…, "must_a":…}  →  {"must_a":…,"skill_b":…}
{"must_a":…, "skill_b":…}  →  {"must_a":…,"skill_b":…}
```

Then SHA-256 gives 64 hex characters, and the answer is stored as `.cache/<jobId>/<key>.json`.

See also [Cache workflow](cache-workflow.html), an animated walkthrough of how answers are cached and replayed.
