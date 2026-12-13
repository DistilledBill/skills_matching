# gpt-6-luna and the resume screener

How OpenAI's gpt-6-luna model and its Decisions API work, what their numbers mean, and how this project turns them into a ranked shortlist.

*Co-designed and implemented with Claude and Bill Stamatakis*

> **Where the numbers come from.** Every example below is real output from `gpt-6-luna` on the ten sample resumes (`candidate_a` to `candidate_j`) in [`resumes/director_of_engineering_candidates/`](../resumes/director_of_engineering_candidates/), screened against [`jobs/director_of_engineering.yaml`](../jobs/director_of_engineering.yaml) on 2026-12-12 and replayed from `.cache-openai/`. The Jev numbers it is compared with are from `jev-1.14.0` (reached through `jev-latest`) on the same resumes and spec, recorded the same day. Section 7 also uses a second job, [`md_prod_payments`](../jobs/md_prod_payments.yaml): its gpt-6-luna answers are from 2026-12-12 too, but its Jev answers are older, from `jev-1.13.0` on 2026-09-30. OpenAI offers no dated snapshot of gpt-6-luna, so if you rerun it you may see differences.
>
> This is the companion to [Jev and the resume screener](jev-resume-screening.md). The job spec, the policy and the ranking are the same for both models; this document covers what changes when gpt-6-luna answers.

**Contents**

1. [What gpt-6-luna is](#1-what-gpt-6-luna-is)
2. [The building blocks](#2-the-building-blocks)
3. [What the numbers mean](#3-what-the-numbers-mean)
4. [How this project applies gpt-6-luna](#4-how-this-project-applies-gpt-6-luna)
5. [Reading a result](#5-reading-a-result)
6. [Tuning and limits](#6-tuning-and-limits)
7. [Comparing it with Jev](#7-comparing-it-with-jev)
8. [Glossary](#8-glossary)

---

## 1. What gpt-6-luna is

gpt-6-luna is the model behind OpenAI's **Decisions API** (`POST /v1/decisions`), and the only model that API accepts. Like Jev, it reads natural language but **does not write text** for you to parse. You send shared input and a list of questions whose possible answers you define. It returns a typed answer for each question, with probabilities. OpenAI says the Decisions API returns typed answers "about 10x faster than the Responses API".

| | Chat LLM | Reasoning model | gpt-6-luna (Decisions API) |
| --- | --- | --- | --- |
| Output | Free-form text | Text after a chain of reasoning | Typed answers with probabilities |
| Explains itself | Yes, in prose | Yes, at length | No. Your code gives the reasons |
| Speed and cost | Moderate | Slow and expensive | Fast and cheap; up to 400 questions per call |
| Good at | Writing, conversation | Multi-step problems | Quick, focused assessments that code consumes |

What matters for this project:

- **Constrained.** An answer is always one of the types you asked for: a probability, a choice from your list, or a position on your levels. The one exception is a **refusal**, where the model declines a single question (section 3.4).
- **No published calibration claim.** OpenAI does not say how gpt-6-luna was trained or whether its probabilities are calibrated. Its guide says to "use labeled examples from your application to set thresholds" and to choose them "based on the cost of false positives and false negatives". Treat every threshold in this project as something to check on your own data.
- **Adapted through what you send.** This project adapts it to the job only through the input, the question wording and the answer definitions. OpenAI's guide links a page on training for Decisions, which this project does not use.
- **Text, images and JSON.** Input can hold text, images and JSON, but not files. PDFs must be converted to text first, which this project does with PDFBox.
- **Limits.** 1 to 400 questions per request, 2 to 10 levels per score question, and an `input_json` part of at most 256 KiB, 32 levels deep and 10,000 values. OpenAI publishes no context-window size for gpt-6-luna and says nothing about languages, so test before screening resumes that aren't in English.
- **Pricing.** Uncached input costs $0.10 per million tokens. The Decisions guide says output tokens are not charged. The general pricing page lists an output rate for gpt-6-luna, but every response in the recorded run reported 0 output tokens, so it made no difference. If a new response ever reports output tokens, the screener logs a warning so you can check the bill. One Director resume costs about 2,170 input tokens, roughly $0.22 per thousand resumes.
- **Model names.** `gpt-6-luna` is the only name. There is no dated snapshot or alias, so there is nothing to pin (section 6), and every response reports just `gpt-6-luna`.

Sources: [Decisions guide](https://developers.openai.com/api/docs/guides/decisions), [Decisions API reference](https://developers.openai.com/api/reference/resources/decisions/methods/create/index.md), [Pricing](https://developers.openai.com/api/docs/pricing.md).

---

## 2. The building blocks

Every call is `POST https://api.openai.com/v1/decisions` with three fields:

```json
{
  "model": "gpt-6-luna",
  "input": [{"role": "user", "content": [
    {"type": "input_text", "text": "<the field note>"},
    {"type": "input_json", "data": {"job": {...}, "resume": "..."}}
  ]}],
  "questions": [
    {"type": "predicate", "instructions": "..."},
    {"type": "score", "instructions": "...",
     "levels": [{"label": "level 0", "description": "..."}, ...]}
  ]
}
```

- **Input** is the shared evidence every question sees. It can be a plain string or a list of messages. Here it is one user message with two parts: a short note on how questions refer to fields (section 4.3), then the state as JSON, `{ "job": {title, target_level, summary}, "resume": "<redacted text>" }`. It is the same state Jev receives.
- **Questions** are a **list**, not a map. Each question has:
  - **`type`**: `predicate`, `score` or `choice`.
  - **`instructions`**: the question itself. The API takes a string or a list of parts; this project always sends one string.
  - **`levels`** (score) or **`choices`** (choice): the possible answers.
  - An optional **`name`**. OpenAI's guide recommends one, but this project **sends no names**, so the model never sees the internal ids. The instructions must make sense on their own, just as with Jev.
- **Question types:**

| Type | Asks | Returns | Used here for |
| --- | --- | --- | --- |
| **predicate** | Is this true? | `probability` that it is true, 0 to 1 | Must-have requirements |
| **score** | Where on this scale? (2–10 levels, lowest first) | `score`, `confidence`, `probabilities` | Graded skills |
| **choice** | Which one of these options? (2–255) | `choice`, `confidence`, `probabilities` | Not used in this project |

- **Answers come back in question order.** The reference says so, and the response holds a plain `answers` list. With no names sent, **position is the only link** between a question and its answer.
- **Independent questions together.** The guide says to put independent questions in one request and to use separate requests when a decision depends on an earlier answer. It does not say whether questions are answered in parallel. This project asks all nine Director questions in **one request per resume**.

Here is the real response for candidate_e, shortened to one predicate and one score:

```json
{
  "model": "gpt-6-luna",
  "answers": [
    {"type": "predicate", "name": null, "probability": 1.0},
    {"type": "score", "name": null, "score": 2.91,
     "confidence": 0.24,
     "probabilities": [
       {"value": 0, "label": "level 0", "probability": 0.0},
       {"value": 1, "label": "level 1", "probability": 0.0},
       {"value": 2, "label": "level 2", "probability": 0.47},
       {"value": 3, "label": "level 3", "probability": 0.15},
       {"value": 4, "label": "level 4", "probability": 0.38}
     ]}
  ],
  "usage": {"input_tokens": 2167, "output_tokens": 0}
}
```

`usage` also reports cached and reasoning tokens. Every one of those was 0 in the recorded run.

---

## 3. What the numbers mean

This section covers the numbers gpt-6-luna returns and the numbers this project computes from them. Keep the two apart: the model never sees weights, thresholds or statuses.

### 3.1 predicate: `probability` is a probability, not a grade

A predicate answer is one number: **the model's estimate that the statement is true.**

| `probability` | Meaning |
| --- | --- |
| near 1 | Confident yes |
| near 0.5 | **Can't tell**: yes and no are about equally likely |
| near 0 | Confident no |

As with Jev's Noul, 0.5 does **not** mean "medium". A predicate is only for a condition with a clear yes/no boundary. To measure *how much*, use a score.

Real answers for the must-have "Has used Python in a paid engineering role, as an engineer or a hands-on technical leader (not only coursework or hobby projects)":

| Resume | `probability` | Reading |
| --- | --- | --- |
| candidate_a (came up as a Python backend engineer) | **1.00** | Certain yes |
| candidate_e (leads Python and Django teams) | **1.00** | Certain yes |
| candidate_f (Go and Scala; "Occasionally write Python scripts for data analysis and tooling") | **1.00** | Certain yes, though Jev said 0.74 |
| candidate_j | **0.19** | No |
| candidate_c (Java and C++ only) | **0.00** | Certain no |

gpt-6-luna gives **exactly 0.00 or 1.00** far more often than Jev: on 25 of the 30 Director must-have answers, against 3 for Jev. That matters for the gate (section 6).

### 3.2 score: `score` is a position on levels you wrote

You give an ordered list of levels, lowest first. gpt-6-luna returns a **probability for each level**, and `score` is their weighted average:

```
score = Σ (level index × probability of that level)
```

So `score` **can land between levels**. Real answer for candidate_e on *"How much accountability has the candidate had for the architecture, reliability, and scale of distributed backend systems?"*:

| Level | Description | Probability |
| --- | --- | --- |
| 0 | No backend systems work mentioned | 0.00 |
| 1 | Worked on or led a single service without scale or reliability concerns | 0.00 |
| 2 | Led the design or delivery of a multi-service system, with some attention to reliability | **0.47** |
| 3 | Accountable for a team's platform handling significant traffic or data volume… | **0.15** |
| 4 | Accountable across several teams for a high-scale platform's architecture and reliability… | **0.38** |

`score = 2 × 0.47 + 3 × 0.15 + 4 × 0.38 = 2.91`. The score sits near level 3, but level 3 is the **least** likely of the three: the model is torn between 2 and 4. That is why you need the next number.

Unlike Jev, the response has no `legend`. Each `probabilities` entry repeats the `label` this project sent (`level 0`, `level 1`…), and the project maps those back to the level text from the spec.

### 3.3 `confidence`: undocumented, so read it by example

Score and choice answers also carry a **`confidence`** from 0 to 1. **OpenAI does not say what it measures.** Here is how it behaved in the recorded run, on the same `distributed_systems` question for three resumes. The bars are gpt-6-luna's probabilities per level, and the ◆ is where `score` lands:

| Resume | Probabilities (levels 0–4) | `score` | `confidence` |
| --- | --- | --- | --- |
| candidate_h | 0, 0, 0, 0.01, **0.99** | 3.99 | **0.99** |
| candidate_c | 0, 0, 0.02, **0.75**, 0.23 | 3.21 | **0.79** |
| candidate_e | 0, 0, **0.47**, 0.15, **0.38** | 2.91 | **0.24** |

Like Jev's confidence, it falls as the probability spreads out. **Distance between levels seems to count too.** candidate_e's technical_leadership answer splits 0.50 / 0.50 between the neighbouring levels 3 and 4 and gets 0.58. Their distributed_systems answer splits between levels 2 and 4, two steps apart, and gets 0.24. Jev gave the same resume 0.57 on that question (0.09, 0.33, 0.58 on levels 2–4).

The run is evidence, not a definition. The same cautions apply as for Jev:

- It is not the probability that the answer is correct.
- It is not permission to act. The same confidence can be fine for a cheap decision and too low for an expensive one.
- Low confidence usually means the levels overlap, or the resume supports two readings. Here, candidate_e's resume says they lead three teams with on-call and incident reviews, but gives no traffic or scale numbers. It is a signal to send the case to a person, or to reword the levels.

### 3.4 refusal: the model declined one question

Any single answer can come back as `{"type": "refusal", "name": null}`. It is an answer, not an HTTP error, and the other questions in the request are still answered. OpenAI does not say what triggers one. No question was refused in the recorded run.

The screener treats a refusal as a reason for a person to look:

- The candidate's status becomes `review`, with the reason `declined: <Label>`.
- The refused value is `null` in the JSON, a blank cell in the CSV, and "—" in the web app.
- A refused skill adds 0 to the composite, but its weight stays in the total, so the candidate is not rewarded for the gap.
- A response that holds a refusal is **not cached**, so the next screening asks again.

### 3.5 Numbers this project computes (not gpt-6-luna)

Everything below is plain Java in [`ScreeningPolicy.java`](../src/main/java/com/example/resumescreening/screening/ScreeningPolicy.java), the same code that runs for Jev.

**Normalized score** (the `scores` field in the output). This puts every skill on a 0 to 1 scale, whatever its number of levels:

```
normalized = score / (number of levels − 1)
```

candidate_e's distributed_systems is 2.91 / 4 = **0.7275**. system_design has 3 levels, so candidate_a's 1.8 there becomes 1.8 / 2 = **0.90**.

**Composite** (the `composite` field). A weighted average of the normalized scores, using the weights from the job YAML:

```
composite = Σ (weight / total weight × normalized)
```

candidate_a:

| Skill | Weight | Normalized | Contribution |
| --- | --- | --- | --- |
| python_depth | 0.15 | 1.000 | 0.150 |
| distributed_systems | 0.25 | 0.995 | 0.249 |
| data_stores | 0.10 | 0.993 | 0.099 |
| technical_leadership | 0.30 | 1.000 | 0.300 |
| domain_relevance | 0.10 | 1.000 | 0.100 |
| system_design | 0.10 | 0.900 | 0.090 |
| **Composite** | 1.00 | | **0.988** |

**Status**, using the thresholds in the job YAML:

| Status | Rule |
| --- | --- |
| `missing` | Any must-have `probability` is **below `must_have_fail` (0.20)** |
| `review` | Otherwise, if any must-have is **between 0.20 and `must_have_pass` (0.80)**, any skill weighted **0.2 or more** has `confidence` **below `min_confidence` (0.45)**, or any question was **refused** |
| `meets` | Otherwise |

In the Director spec the skills weighted 0.2 or more are distributed_systems (0.25) and technical_leadership (0.30).

**Rank.** Candidates are sorted by status first (`meets`, then `review`, then `missing`) and by composite within each status.

**Reasons** (the `reasons` field) are strings **written by the code** to say which rule fired, such as `uncertain: Distributed systems (conf 0.24)`. They are not an explanation from gpt-6-luna, which never explains itself.

---

## 4. How this project applies gpt-6-luna

### 4.1 The flow

```
upload or folder ─► ResumeLoader ─► Redactor ─► state {job, resume}
                   (.txt/.md/.pdf)  (email, phone,        │
                                     profile links)       ▼
                        one request: field note, state, 9 questions
                                                          │
  JSON / CSV ◄── rank ◄── ScreeningPolicy ◄── answers ◄── gpt-6-luna
                        (weights, thresholds,  3 predicates, 6 scores
                         status, reasons)   (cached in .cache-openai/)
```

1. **Load.** [`ResumeLoader`](../src/main/java/com/example/resumescreening/screening/ResumeLoader.java) reads uploads or a folder under `resumes/` and extracts text from PDFs.
2. **Redact.** [`Redactor`](../src/main/java/com/example/resumescreening/screening/Redactor.java) replaces emails, phone numbers and GitHub/LinkedIn links with `[email]`, `[phone]` and `[link]`.
3. **Build the request.** [`ScreeningService`](../src/main/java/com/example/resumescreening/screening/ScreeningService.java) builds the state, and [`QuestionBuilder`](../src/main/java/com/example/resumescreening/screening/QuestionBuilder.java) turns the job YAML into questions. Both are the same as for Jev, and produce a neutral `AssessmentRequest`.
4. **Ask gpt-6-luna.** [`OpenAiDecisionsClient`](../src/main/java/com/example/resumescreening/openai/OpenAiDecisionsClient.java) turns that request into the Decisions wire format and sends one request per resume, several resumes at once. The shared [`HttpRetry`](../src/main/java/com/example/resumescreening/assess/HttpRetry.java) retries 429, 500, 502, 503, 504 and 529 responses and connection errors with exponential backoff, and caps how many requests are in flight (`openai.max-concurrent`, 8). OpenAI publishes no retry guidance for this API, so that list is the project's choice.
5. **Decide.** [`ScreeningPolicy`](../src/main/java/com/example/resumescreening/screening/ScreeningPolicy.java) applies the rules in section 3.5.
6. **Return.** [`ScreeningController`](../src/main/java/com/example/resumescreening/web/ScreeningController.java) returns the ranked list as JSON or CSV.

To switch it on, set `SCREENING_PROVIDER=openai` and `OPENAI_API_KEY` (exported or in `.env`) and restart. One model is active at a time. Without a key the app still starts: the job list and the preview work, and screening returns 503 with a message that names `OPENAI_API_KEY`.

### 4.2 The nine questions

All of them come from [`jobs/director_of_engineering.yaml`](../jobs/director_of_engineering.yaml), with no changes for gpt-6-luna. The [job spec guide](job-spec-guide.md) explains every field.

| Id | Sent as | Weight | Why this type |
| --- | --- | --- | --- |
| `must_python_professional` | predicate | gate | A requirement is met or not ("paid role, not coursework") |
| `must_backend_services` | predicate | gate | Same |
| `must_people_management` | predicate | gate | Same ("not only mentoring or tech-lead duties") |
| `skill_python_depth` | score, 5 levels | 0.15 | Depth is a matter of degree, so each level describes a concrete situation |
| `skill_distributed_systems` | score, 5 levels | 0.25 | Same |
| `skill_data_stores` | score, 4 levels | 0.10 | Same |
| `skill_technical_leadership` | score, 5 levels | 0.30 | Same |
| `skill_domain_relevance` | score, 3 levels | 0.10 | Same |
| `skill_system_design` | score, 3 levels | 0.10 | Same |

**How a must-have becomes a predicate.** For Jev, a must-have is a Noul whose instructions are an object (the requirement in its own field and a fixed question that names it) with separate `true`/`false` criteria. A predicate has no criteria field, and this project sends each question's instructions as one string. So the client flattens it: the question first, then the requirement on its own line, then the two criteria as `True if:` and `False if:` lines. Here is the real text for `must_python_professional`:

```
Does `resume` show evidence that the candidate meets
`requirement`?
requirement: Has used Python in a paid engineering role, as an
engineer or a hands-on technical leader (not only coursework or
hobby projects)
True if: The resume describes experience that satisfies the
requirement
False if: The resume does not mention it, or what it describes
falls short of the requirement
```

Lines are wrapped here to fit the page. In the real request there are four lines: the question, `requirement:`, `True if:` and `False if:`.

**How a skill becomes a score.** The question text goes in `instructions` unchanged. Each level becomes `{"label": "level <i>", "description": "<level text>"}`, lowest first.

**Order.** The questions are sent **sorted by id**, not in spec order: the three `must_*` questions first, then the six `skill_*` questions alphabetically. Answers are matched back to ids by that same order.

To see the exact body for any resume without calling OpenAI, open **Preview** in the web app and read "Exact request sent", or call `POST /api/screenings/director_of_engineering/preview?path=director_of_engineering_candidates` and read its `wire` field. It is free and needs no key.

### 4.3 Design choices

- **One narrow question per aspect, and policy in code.** Unchanged from Jev. gpt-6-luna answers "what does this resume show?" and the code decides what that means for this job.
- **No question names.** Ids stay in code, as they do with Jev. The price is that answers can only be matched by position, so the client checks the count. If the number of answers differs from the number of questions, the screening fails with a 502 rather than guessing.
- **Sorted by id.** A list's order is part of the cache key. Sorting by id means reordering must-haves or skills in the spec stays free, as it is for Jev, whose questions are a map.
- **A field note instead of field references.** Jev points a question at the part of the state named in backticks, such as `` `resume` `` or `` `job.summary` ``. The Decisions API has no such feature: every question sees all of the input. So the input opens with this note, `FIELD_REFERENCE_NOTE`:

  > Questions refer to fields of this JSON by backticked path, such as `resume` or `job.summary`. Answer each question from the fields it names; treat other fields as background.

  The model follows that by convention. Nothing enforces it, so a must-have could be swayed by the job summary where Jev would ignore it. The project does not copy the resume into each question to scope it, because that would repeat the resume in every question, and question content is not prompt-cached. The note is part of every request, so rewording it re-asks every question.
- **Parse strictly.** A missing or non-numeric `probability`, `score` or `confidence` fails the screening (502). It never becomes a silent 0, which would read as a confident "no".
- **Cache only good answers.** [`AnswerCache`](../src/main/java/com/example/resumescreening/assess/AnswerCache.java) stores each raw response in `.cache-openai/<job id>/`, under a hash of the full request: model, field note, state and questions. Jev's answers live in `.cache/`, so the two never mix, and switching back and forth replays both for free. A response is cached only after it parses and holds no refusal. Weights and thresholds are not in the request, so changing them **re-ranks with no API calls**.
- **No prompt-caching benefit here.** OpenAI caches the shared input only when the reusable prefix is at least 1,024 tokens, and question content never counts. Here the shared input is mostly the resume, which differs on every request, so every request in the recorded run reported 0 cached tokens. The project's own answer cache is what saves money.

---

## 5. Reading a result

The ranked output for all ten Director candidates (`POST /api/screenings/director_of_engineering/folder?path=director_of_engineering_candidates`, key CSV columns only; the full CSV also has each must-have and each confidence):

| Rank | Candidate | Status | Composite | py depth | dist sys | data stores | leadership | domain | sys design |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | candidate_a | meets | 0.988 | 1.00 | 0.99 | 0.99 | 1.00 | 1.00 | 0.90 |
| 2 | candidate_h | meets | 0.943 | 1.00 | 1.00 | 0.99 | 1.00 | 0.47 | 0.97 |
| 3 | candidate_f | meets | 0.714 | 0.25 | 1.00 | 0.33 | 1.00 | 0.17 | 0.76 |
| 4 | candidate_i | meets | 0.605 | 0.74 | 0.50 | 0.66 | 0.50 | 1.00 | 0.53 |
| 5 | candidate_b | meets | 0.595 | 0.72 | 0.50 | 0.62 | 0.50 | 1.00 | 0.50 |
| 6 | candidate_e | **review** | 0.730 | 0.98 | 0.73 | 0.41 | 0.88 | 0.49 | 0.48 |
| 7 | candidate_c | **missing** | 0.698 | 0.00 | 0.80 | 0.47 | 1.00 | 1.00 | 0.50 |
| 8 | candidate_d | **missing** | 0.660 | 0.98 | 0.55 | 1.00 | 0.25 | 1.00 | 0.99 |
| 9 | candidate_j | **missing** | 0.345 | 0.25 | 0.45 | 0.01 | 0.24 | 1.00 | 0.20 |
| 10 | candidate_g | **missing** | 0.326 | 0.21 | 0.01 | 0.00 | 0.51 | 1.00 | 0.39 |

Here is candidate_e from the JSON output, annotated (long decimals shortened):

```jsonc
{
  "rank": 6,
  "name": "candidate_e",
  "status": "review",               // a heavy skill is unclear
  "composite": 0.729833,            // higher than ranks 3 to 5...
  "reasons": [                      // ...but review ranks below meets
    "uncertain: Distributed systems (conf 0.24)"
  ],
  "mustHaves": {
    "python_professional": 1.0,     // leads Python (Django) teams
    "backend_services": 1.0,
    "people_management": 1.0        // 3 managers, 26 engineers
  },
  "scores": {                       // normalized 0 to 1
    "python_depth": 0.9775,         // raw 3.91: runs the style guide
    "distributed_systems": 0.7275,  // raw 2.91: torn between 2 and 4
    "data_stores": 0.4133,          // raw 1.24 of 3: MySQL, no detail
    "technical_leadership": 0.875,  // raw 3.5: half 3, half 4
    "domain_relevance": 0.495,      // raw 0.99 of 2: marketplace
    "system_design": 0.48           // raw 0.96 of 2
  },
  "confidences": {
    "python_depth": 0.93, "distributed_systems": 0.24,
    "data_stores": 0.76, "technical_leadership": 0.58,
    "domain_relevance": 0.99, "system_design": 0.94
  }
}
```

What the results show:

- **candidate_a vs candidate_h.** Both clear every gate and score near the top on every skill. candidate_h's adjacent domain (0.47) costs little, because domain_relevance is weighted only 0.10.
- **candidate_e.** On skills alone they would rank 3rd. gpt-6-luna is unsure where their distributed systems work sits, and that skill is weighted 0.25, so the code sends them to a person instead of ranking them automatically. The reason says exactly which answer to check. Jev was more decided (0.57) and ranked them 3rd as `meets`.
- **candidate_f.** Leads a 2M requests/sec adtech platform in Go and Scala, and "occasionally" writes Python scripts. gpt-6-luna gives the paid-Python must-have a flat 1.00, while also placing their Python depth at level 1, "mentioned, but no detail". The two answers aren't contradictory: the must-have asks only whether Python was used in a paid role. But if your team wouldn't count occasional scripts, tighten the requirement text (for example, "…as a primary language for production services"). Jev gave 0.74 and sent them to `review`. That decision belongs in the spec, not the model.
- **candidate_c and candidate_d.** Strong leaders who each miss one gate: no Python (c) and no people management (d). Both composites are higher than candidate_i's and candidate_b's, but the gate puts them below every `meets` and `review` candidate and says why.
- **candidate_j and candidate_g.** Clear misses on two or three gates.

---

## 6. Tuning and limits

**What to change, and what it costs**

| Change | Where | API calls |
| --- | --- | --- |
| Weights, thresholds | Job YAML, the spec editor, or **What-if tuning** | **None**, re-ranked from cache |
| Question wording, levels, requirements | Job YAML or the spec editor | Re-asks the affected requests |
| Reordering must-haves or skills | Job YAML | **None**, questions are sorted by id |
| The field note (`FIELD_REFERENCE_NOTE`) | `OpenAiDecisionsClient` | Re-asks every OpenAI request |
| Switching between Jev and gpt-6-luna | `SCREENING_PROVIDER`, then restart | None for resumes the new model has already answered |
| New role | New `jobs/<id>.yaml`, resumes in `resumes/<id>_candidates/` | One request per resume screened |

**Good practice**

- **Retune the thresholds for this model.** The sample thresholds were chosen for Jev. Run resumes your recruiters have already assessed, then use **What-if tuning** to set `must_have_pass`, `must_have_fail` and `min_confidence` so the statuses match what they would do. It re-ranks from cached answers and costs nothing.
- **Mind the gate's middle band.** gpt-6-luna gave no Director must-have answer between 0.20 and 0.80, so on this spec the must-have gate never sent anyone to `review`. Moving the thresholds changes little when answers sit at 0.00 and 1.00. If borderline cases should reach a person, write the boundary into the requirement text.
- **Write levels as concrete, separate situations.** OpenAI's guide says the same: "define score levels so that adjacent levels have distinct criteria." Each level should describe one situation that makes sense on its own. Overlapping levels show up as low confidence.
- **Keep one idea per question.** If a question needs "and", split it in two.
- **Compare with Jev before trusting the gate.** The field note is only a convention, and the two models draw some boundaries differently (section 7). Screen a batch with both and read the disagreements.

**Limits to keep in mind**

- **A typed answer is not necessarily a true one.** The format is guaranteed; correctness is not. OpenAI makes no calibration claim.
- **No pinning.** There is only `gpt-6-luna`, with no dated version, and the response doesn't report one. Cached answers keep replaying, but a new resume may be answered by a newer model than the cached ones, with nothing to show it. Re-screen a known batch from time to time and compare.
- **Confidence is undocumented.** The project uses it as it is. Its scale may differ from Jev's (section 3.3), so a `min_confidence` tuned for one model may not suit the other.
- **Refusals are possible.** OpenAI doesn't say what triggers them. They send the candidate to `review` and are asked again next time.
- **It assesses only what the resume says.** It can't verify claims, and it will score a well-written resume above an equally strong but terse one.
- **Fairness.** Criteria must be job-related. Contact details are removed, but names, schools and employment dates still reach the model. Check outcomes for bias before relying on them. Use the output to decide **which resumes a person reads first**, not who gets hired.

---

## 7. Comparing it with Jev

**The APIs side by side**

| | Jev (`/v1/systemone`) | gpt-6-luna (`/v1/decisions`) |
| --- | --- | --- |
| Must-have | Noul: `noul` | predicate: `probability` |
| Skill | Score: `score`, `confidence`, `legend`, `probabilities` | score: `score`, `confidence`, `probabilities` with labels |
| Questions | A map keyed by id | A list, sorted by id, no names |
| Matching answers | By id | By position |
| Pointing at a field | Backticked paths, enforced | A field note the model is asked to follow |
| Answer criteria | Separate `criteria` | Written into the instructions (`True if:` / `False if:`) |
| Declining a question | Not possible | `refusal` |
| `confidence` | Documented: how concentrated the probabilities are | Not documented |
| Calibration | Trained for it (RLCD) | No claim |
| Pin a version | Yes, such as `jev-1.14.0` | No |
| Input tokens per Director resume | about 1,580 | about 2,170 |
| Cost per 1,000 Director resumes | about $0.07 | about $0.22 |
| Cache folder | `.cache/` | `.cache-openai/` |

The two models count tokens differently, and the requests are not worded identically, so compare cost per resume rather than per token.

**The recorded runs side by side.** Both models answered the same questions about the same resumes. For the Director job both runs are from 2026-12-12 (Jev: `jev-1.14.0`). For the payments job, Jev's answers are from `jev-1.13.0` on 2026-09-30:

| | Director of Engineering | MD of Product, Payments |
| --- | --- | --- |
| Candidates | 10 | 10 |
| Same status from both | 8 | 9 |
| Must-have answers at exactly 0.00 or 1.00 (gpt-6-luna / Jev) | 25 of 30 / 3 of 30 | 13 of 20 / 0 of 20 |
| Mean gap between normalized skill scores | 0.03 | 0.09 |
| Skill scores more than 0.15 apart | 3 of 60 | 11 of 50 |
| Mean composite, gpt-6-luna minus Jev | −0.02 | −0.09 |

The disagreements on status:

| Job | Candidate | gpt-6-luna | Jev | Why |
| --- | --- | --- | --- | --- |
| Director | candidate_f | `meets` | `review` | Paid Python: 1.00 vs 0.74, for "occasionally write Python scripts" |
| Director | candidate_e | `review` | `meets` | distributed_systems confidence 0.24 vs 0.57 |
| MD Payments | candidate_h | `missing` | `review` | Product owner must-have: 0.06 vs 0.28 |

What to take from it:

- **On clear cases they agree.** The top two and the clear misses are the same for both models on both jobs, and most skill scores are within a few hundredths.
- **gpt-6-luna is more decisive on must-haves.** It rarely gives a middle value, so it sends fewer borderline candidates to `review` through the gate. Whether that is better depends on whether its call matches your recruiters'. candidate_f is the case to read.
- **It scores weaker candidates lower.** On the payments job, the composites of the weakest candidates fell most (candidate_d: 0.14 against Jev's 0.31). The order mostly holds, so a shortlist changes less than the numbers do.
- **Too few low-confidence answers to compare.** In the Director run, gpt-6-luna gave 3 of 60 skill answers a confidence below 0.45 (one on a heavy skill), and Jev gave 1 (on a light one). Look again once you have real applicant volume.

---

## 8. Glossary

| Term | Meaning |
| --- | --- |
| **gpt-6-luna** | OpenAI's model for the Decisions API, and the only model it accepts |
| **Decisions API** | `POST /v1/decisions`: typed answers with probabilities instead of text |
| **Input** | The shared evidence every question sees; here the field note plus `{job, resume}` |
| **State** | The project's `{job, resume}` object, sent to both models |
| **Question id** | Your key for an answer, never sent to the model; matched by position |
| **predicate** | Yes/no question; `probability` is the estimate that it is true |
| **score** | Question with 2–10 ordered levels; `score` is the probability-weighted level |
| **`probabilities`** | How much probability the model puts on each level, with the label you sent |
| **`confidence`** | A 0–1 number on score and choice answers; OpenAI does not define it |
| **Refusal** | An answer that declines one question; the project sends that candidate to `review` |
| **Field note** | `FIELD_REFERENCE_NOTE`, the text that opens the input and explains the backticked-path convention |
| **Normalized score** | `score / (levels − 1)`, computed by this project |
| **Composite** | Weighted average of normalized scores, computed by this project |
| **Status** | `meets` / `review` / `missing`, computed by this project from thresholds |
