# Spike: how jev could help Juice

9 December 2026. Exploration only; nothing here is implemented in the app.

## Verdict

Jev is a good fit for one narrow job in Juice and a poor fit for the rest. It can only pick from options, score, and answer yes/no with a probability. It cannot write text. Juice's cloud calls today are mostly text writing (clean titles, steps, reminder text, coach chat, personas), so jev cannot replace Groq. Where it does fit is the part Juice deliberately took away from the LLM: **deciding a card's type**, plus **checking what Groq wrote**.

The recommendation is to not build anything into the app yet. First run the eval script in this folder with a jev key on captures the rules have never seen. Nothing here was measured: the sandbox the spike ran in could not reach `api.typesafe.ai` and there was no key, so every accuracy and speed claim below is TypeSafe's own or reasoning from the code.

## What jev is

Source: the [announcement post](https://typesafe.ai/blog/introducing-system-one-models-and-jev) and [docs.typesafe.ai](https://docs.typesafe.ai/).

- A "System One" model from TypeSafe AI, in early access. You send a `state` (text or JSON) and a map of typed questions to `POST https://api.typesafe.ai/v1/systemone`. All questions are answered in parallel in one response.
- Four question types: **Choice** (one of up to 255 named options, with a probability per option), **Score** (an ordered scale of up to 10 levels), **Noul** (yes/no as a probability from 0 to 1) and **Box** (a region in an image).
- It never generates free text, so there is no malformed JSON and no invented wording.
- Claimed latency is 70 to 500 ms end to end. Price is $0.042 per million input tokens, output free. The post says the price may be subsidised and that its speed tests were run mostly from one laptop.
- Limits: 64k tokens per request, English is the primary language, cloud only (no on-device or self-hosted option is documented). SDKs exist for Python and JavaScript only, so Kotlin would call the REST endpoint directly, as Juice already does for Groq.
- Weak spots the docs admit to: it reads dates as text and cannot do calendar maths, cannot count reliably, leans toward the first option in a Choice, reads instructions very literally, and is not hardened against instructions hidden in the state.
- Privacy: the privacy policy commits to not training on user data. Retention terms are in a separate DPA that was not read; zero retention is enterprise only.

## Where it could help Juice

| # | Opportunity | Fit | Effort |
|---|---|---|---|
| 1 | Second opinion on card type | Strong | 3 to 5 pt after the eval |
| 2 | Check Groq's steps and "done when" against the capture | Good | 3 pt |
| 3 | File a capture into the right category | Good, new feature | 5 pt |
| 4 | Task size for reminder lead time | Modest | 2 pt |
| 5 | Coach expression and "ready to propose" | Weak | not recommended |

### 1. Second opinion on card type (strongest)

Today `RulesFallback` has the final say on type and the model's `type` is thrown away (`IntakeMerge.improvingOn`). `docs/intake-type-classification.md` explains why: the LLM was no better than the rules at borderline cases. The rules get 62 of 64 on `TypeCorpusTest`, but that corpus was used to tune them, and the doc lists failures the rules cannot fix by pattern alone:

- "Book recommendation from Ana: Piranesi" becomes a Task because "book" is in the verb list.
- "weekly review on Friday" becomes a Goal.
- A weekday used as a noun ("Monday standup: …", a book titled "…the Sun") becomes a Goal or Project.

These are meaning questions, which is what a classifier with probabilities is for. One request can carry a six-option Choice for the type plus a few Nouls ("does this name a deadline", "does this repeat", "is this something to do"). The probability gives Juice something the rules and Groq never had: a reason to override. The rules stay the default and jev overrides only when its top probability clears a threshold (the docs suggest starting at 0.67, higher for riskier actions). Below it, the rules' answer stands.

If the latency claim holds, the corrected type could land well under a second after capture, compared with the Groq parse that runs in a WorkManager job.

What it cannot do here: produce the title, the steps, the cadence or the deadline. Those stay with the rules and Groq.

### 2. Check what Groq wrote

The prompt tells Groq "Never invent steps", but the type-classification doc records it inventing a step and a "Done when" line. `IntakeValidator` can check shape, not truth. Jev's docs have a cookbook for exactly this: one Noul per `sub_item` asking whether the person actually wrote that step, all in one request, and Juice drops any step under a threshold. Same for `completion_condition`. This is cheap to add because it sits behind the existing validation and only removes things.

### 3. File a capture into a category

Captures do not appear to be routed to a category by content today. A Choice over the person's own category names (up to 255), paired with a Noul for "does any of these fit", is the documented pattern, and "none fits" keeps the card in Main. This is a new feature, not an improvement to an existing one, so it is a product call.

### 4. Task size for reminders

`reminderFor` sizes the lead time by type only (a Project gets half the distance, everything else a quarter). The Groq prompt asks the model to judge "quick chore" versus "bigger work", but its answer is discarded whenever the rules correct the deadline. A three-level Score ("quick chore", "an hour or two", "needs preparation") could feed `reminderFor` directly. Small win.

### 5. Coach expression and readiness (not recommended)

The coach already tags its replies with `[happy]` or `[ready]` in the same Groq call. Moving that to jev adds a second network call per turn to replace something that works.

## Where it does not fit

- **Anything written**: titles, steps, reminder text, coach conversation, persona generation, memory notes. Groq stays.
- **Dates**: the docs say to extract date parts as choices and do the maths in code. Juice's rules already do this deterministically and `IntakeMerge` already lets them overrule the model. No gain.
- **On-device mode**: Juice is on-device by default and jev is cloud only. It does nothing for the default path.

## Risks

- **A second key to paste.** Juice ships no keys; each person pastes their own Groq key. Jev would be a second bring-your-own key from an early-access vendor. This is the biggest product cost and argues for keeping jev optional and off by default.
- **A second place user text goes.** Onboarding and the on-device toggle would need to cover TypeSafe as well as Groq.
- **Early access.** Pricing may change, rate limits are per organisation, and `jev-latest` can move and change answers. Pin `jev-1.14.0`.
- **Determinism.** The type would no longer be a pure function of the text. Tests would need a fake transport, as the Groq tests have.
- **Unverified claims.** Accuracy on short, messy personal captures is unknown, and the docs warn about first-option bias.
- **Terms.** Nothing was found on end users bringing their own keys in a consumer app. Worth reading the customer agreement before building.

## Prototype

[`jev_type_eval.py`](jev_type_eval.py) (standard-library Python). It reads the 64 labelled rows from `TypeCorpusTest.kt`, or a TSV of your own captures (`text<TAB>Type`), sends each to jev with the type Choice and four Nouls, and prints accuracy, the misses with their probabilities, how many answers clear the threshold, latency and cost. It was checked with `--dry-run` only (it parses the corpus and builds the request); it has never been run against the API.

```sh
export TYPESAFE_API_KEY=...
python3 docs/jev-spike/jev_type_eval.py core/src/test/kotlin/com/juice/core/intake/TypeCorpusTest.kt
```

The corpus is a weak test because the rules were fitted to it. The useful run is on 50 or more real captures the rules have never seen, labelled by hand.

## Suggested next step

1. Get an early-access key and run the script on fresh captures (about an hour).
2. Go ahead with opportunity 1 only if jev, at a threshold where it is almost never wrong, fixes rows the rules miss without breaking rows they get right. Otherwise stop here.
3. If it passes, build a `JevTransport` next to `GroqTransport` and put the override logic in `:core` beside `improvingOn`, behind its own key and off by default.
