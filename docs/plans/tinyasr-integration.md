# TinyASR as a selectable model: plan

Written 2027-01-01 (CET). Status: **approved, phase 0 passed, phases 1 and 2 in progress** (branch `tinyasr`).

Sources: [GitHub](https://github.com/dkaraush/tinyasr) read at commit `caecfc07cc1ebc5cc13337642ae7641c56455a6d`,
[Hugging Face](https://huggingface.co/TelegramMessenger/TinyASR) at revision `e536ec4abc61625b162a37275b9bdb6b23c1cc5d`.
The project is days old and still changing, so both must be pinned.

## 1. What it is

- Offline speech-to-text by Telegram, 75 languages, Apache 2.0. Rust library with a C API, no external crates.
- Live streaming (commit / partial / end-of-turn events) plus a full-context pass for recordings.
- CPU only. About 120 MiB RAM per loaded model (their header).
- **One language per recognition.** A separate small model (`tinylid`) can guess it.

| File (download size) | Purpose | Needed |
|---|---|---|
| `pl-cs-sk` (31.8 MB, 39.7 MB unpacked) | Slovak, Czech, Polish | per language choice |
| `en-ru-uk` (33.4 MB, 38.3 MB unpacked) | English, Russian, Ukrainian | per language choice |
| `silero_vad` (1.9 MB) | finds speech | always |
| `tinypar` (0.7 MB) | paragraphs | optional |
| `tinylid` (3.9 MB) | language detection | later phase |

English comes from `en-ru-uk`: `models.json` does not offer `en` from `en-es-it-pt`.
So Slovak + English is about **68 MB** of downloads, not 32.

### Accuracy and speed claimed by Telegram (their own benchmark)

| | FLEURS WER | Common Voice 17 WER |
|---|---|---|
| English | 7.8 | 13.5 |
| Slovak | 5.6 | not given in the table |
| Czech | 7.5 | 5.3 |

Speed: about 48x realtime on a Galaxy Z Fold7. None of this is verified on our phone.
The Slovak figure must not be compared with the Parakeet Slovak model card (Common Voice 24, internal set): different test sets.

## 2. Context-aware transcription: what it really does

Read from `src/context.rs`, `src/session.rs`, `src/file.rs`, `src/model.rs`.

It is **soft word biasing** in the beam search, not a model that understands the surrounding text.
Matching word pieces get a score bonus (default 1.3; the C header says 1.5), refunded if the phrase does not complete.

| Property | Consequence for us |
|---|---|
| Applies only with beam > 1: full-context re-decodes and file pass. Greedy streaming text ignores it. | Live partial text can show the wrong name first and correct it later. |
| A phrase must be 2 to 12 model word pieces. | Common one-piece words cannot be boosted. Rare names can. |
| At most 32 phrases from raw text; at most 64 explicit phrases. | A large dictionary needs selection. |
| The C API takes only `title`, `description`, `caption` and extracts words itself. | Too limited for a dictionary. |
| The Rust API has `set_context_phrases(phrases, score)`. | Use this: our JNI layer is written in Rust. |
| The field is read at each re-decode (from the code; the header says set it before audio). | Words that arrive late (shared dictionary) can probably still apply. Verify in phase 0. |
| Only tokens of the chosen language are allowed. | A foreign name must be spellable in that language's letters. |

### Where our app can get context

| Source | Available how | Value | Default |
|---|---|---|---|
| Personal dictionary | `PERSONAL_DICTIONARY` (for `heard => preferred`, bias only `preferred`) | High | on |
| Shared keyboard dictionary | `SharedDictionary.forDictation` (needs a way to list its words) | High | on |
| Text around the cursor (reply, names already typed) | `textBeforeCursor` / `textAfterCursor`, already in `RecognizerView` | High | opt-in |
| Selected text being replaced | `getSelectedText` | Medium | opt-in, same switch |
| Field hint / label | `EditorInfo.hintText`, `label` | Low | skip |
| Caller's phrases | `RecognizerIntent.EXTRA_BIASING_STRINGS` (Android 13+) in `RecognizeActivity` | Medium, few apps send it | on |
| Chat title, contact name | Not visible to a keyboard; would need accessibility access | - | not planned |

Order when filling the 64 slots: caller phrases, names near the cursor, personal dictionary, shared dictionary.
Bias the most recent text first and keep the list short: more phrases means more false insertions.

Rules:
- Nothing is read in private fields (`privateTarget`).
- Context stays in memory and is never logged or put in diagnostics or transcript captures (ADR 0003).
- `PersonalVocabulary.apply` stays as the post-correction. Biasing helps the model hear the word; correction fixes what still slips.

Reuse later: the same phrase list could feed other backends (Sherpa-ONNX has hotword support for some model types). Not checked for our models, not part of this plan.

## 3. Design

- **Native:** new crate `app/src/main/rust/tinyasr_jni` depending on `tinyasr` pinned to the commit above (vendored or git submodule, decide in phase 0).
  It uses the Rust API (`Models`, `Session`, `Transcription`, all exported) and builds `libtinyasr_jni.so` for `arm64-v8a` with a Gradle `cargo` task.
  Rust 1.98.1 with the Android target is installed on the phone. There is no Rust code on `master` today.
- **Release builds:** `.github/workflows/release-apk.yml` needs the Rust target too, or CI breaks.
- **Backend:** `tinyasr/TinyAsrBackend.kt` implements `StreamingSpeechBackend`, one worker thread per session
  (objects are not thread-safe), pinned to the big cores, 2 threads to start.
  `commit` appends, `partial` replaces the tail, `replace` (with `tinypar`) replaces all.
  Words are joined with a space unless `join` is true.
- **Models:** `tinyasr/TinyAsrModel.kt` declares the `.gz` files with URLs pinned to the HF revision (not `main`),
  sizes and SHA-256. After install, unpack once (temporary file, then rename) and load from disk.
  The files in the GitHub repo differ slightly from Hugging Face, so take hashes from Hugging Face.
- **Language:** one card "TinyASR", variants per language pack. Phase 1 uses the existing SK | EN choice.
  A switch during recording starts a new session and replays the buffered audio, unless phase 1 keeps the
  current streaming rule (no switch while recording).
- **Routing:** today Slovak always goes to `parakeet_sk` (`LanguageRouting.routeRuntime`).
  With TinyASR selected, Slovak must stay on TinyASR. This is a change in routing logic, with unit tests.
- **Auto-stop:** keep the app's WebRTC VAD at first; TinyASR's end-of-turn signal is an experiment for phase 4.
- **Cleanup (S1):** decide in `S1MiniEnglishGate` (TinyASR already adds punctuation and capitals in their examples; check in phase 0).
- **Notices:** Apache 2.0 for TinyASR, MIT for Silero VAD, attribution for the CC BY training data.

## 4. Phases

Each phase ends with a decision. Later phases do not start if the earlier one fails.

### Phase 0: proof on the phone (no app changes)
1. Build the library and a small command-line harness in a temporary folder (third-party code: review before running).
2. Run `pl-cs-sk` and `en-ru-uk` on saved recordings (audio history) next to Parakeet Slovak and the current English default.
3. Measure: errors on the user's own speech, time for final text, live update delay, RAM, thread count 1/2/4.
4. Context test: 10 to 20 sentences with rare names, with and without phrases, scores 1.0 / 1.3 / 2.0.
   Also sentences **without** those names, to count false insertions.

**Go if:** faster and small enough to be worth it, Slovak not clearly worse than Parakeet Slovak, and biasing fixes
more names than it breaks. Exact limits are the user's call after seeing the numbers.

### Phase 1: selectable model
JNI crate, model declaration, download and unpack, backend, model card, SK | EN routing. Final and live text. No context yet.

### Phase 2: dictionary biasing
Phrase builder (pure Kotlin, unit-tested): aliases, de-duplication, order, 64 limit. Personal and shared dictionary, caller phrases.

### Phase 3: field-text context
Opt-in setting "Use nearby text to recognise names". Extract candidate names (capitalised, mixed case, acronyms,
words not in the word list). Off in private fields.

### Phase 4 (optional)
More languages, `tinylid` auto-detection (their thresholds: 0.85 at 1 s, 0.75 at 2 s, 0.6 from 5 s),
end-of-turn auto-stop, paragraphs, TinyASR file pass for retranscribing saved audio.

## 5. Work split for phases 1 and 2 (dispatch)

| Lane | Owns (new files) | Model |
|---|---|---|
| A: native | `app/src/main/rust/tinyasr_jni/**`, Kotlin `external` declarations | Opus (threads, unsafe) |
| B: backend and model | `tinyasr/TinyAsrBackend.kt`, `TinyAsrModel.kt`, event parser + tests | Sonnet |
| C: phrases | `recognition/ContextPhrases.kt` + tests | Sonnet |

A first defines the Kotlin signatures, then B starts. Two agents at most.

Integrator only (hotspots): `app/build.gradle`, `release-apk.yml`, `Settings.kt` (`SpeechBackendType`),
`RecognitionModelCatalog.kt`, `RecognitionModelLifecycle.kt`, `AudioRecognizer.kt`, `RecognizerView.kt`,
`LanguageRouting.kt`, `S1MiniEnglishGate.kt`, `Models.kt`, `ModelPresentation.kt`, `Languages.kt`,
`history/AudioHistory.kt`, diagnostics ID lists, `SharedDictionary.kt` / `SharedWords.kt`, notices.

Rounds: one review, one compile, one build, one device test per phase.

### Device checklist (phase 1 + 2)
1. Settings → Model Options → TinyASR → download Slovak pack: finishes and shows installed.
2. Keyboard mic, SK | EN on SK, speak two sentences: live text appears, final text has diacritics.
3. Same on EN.
4. Add a rare name to the personal dictionary, dictate it: spelled correctly.
5. Dictate a sentence without that name: the name does not appear.
6. Password field: dictation behaves as before, no context used.
7. Airplane mode: still works.
8. Switch back to the previous model: unchanged.

## 6. Risks

| Risk | Mitigation |
|---|---|
| Days-old project, formats and API change (library version 10) | Pin commit and HF revision; update deliberately |
| Benchmarks are the authors' own | Phase 0 on the user's speech |
| A corrupt or hostile model file | Pinned SHA-256; the loader reports errors |
| Biasing inserts names nobody said | Short list, measured score, off switch |
| Build time and CI grow | Measure in phase 0 |
| Small model weak on mixed SK/EN speech (one language per session) | Keep Parakeet models selectable; never change the default |

## 7. Decisions (user, 2027-01-01)

1. First version: Slovak and English (Czech and Polish come with the Slovak pack).
2. Nearby text may be read to spell names better: on the device only, off until turned on, never in private fields.

## 8. Progress

- 2027-01-01, CET: phases 1 and 2 written, reviewed once (4 findings, all fixed) and built (dev release). Unit tests pass
  except `ComparisonResultsTest` (needs Java 21, known on this phone). The packaged library was run on the phone outside the
  app: live, whole recording, missing file, close while recording. Lint and the debug instrumentation tests were not run.
- 2027-01-01, CET: editing buttons and the letter keyboard work with TinyASR (`StreamedLiveText`).
  TinyASR always sends the whole text and may still change it, so the text after an edit is found by comparing words.
- 2027-01-01, CET: setting **Slovak model for SK** (`SLOVAK_MODEL`, Model Options): Parakeet TDT V3 Slovak or TinyASR Slovak
  for the SK side; empty keeps the automatic choice. Built together with the editing buttons and installed (dev release).
  Unit tests: 516 run, only `ComparisonResultsTest` failed. Lint was not run.
- 2027-01-01, CET: SK | EN can be switched during a recording with TinyASR on either side. At the tap its stream ends and
  becomes a finished segment, and the next model starts with the audio after the tap. ASR4ALL, Nemotron and Parakeet
  Unified stay locked while recording: splitting their text was not tested.
  One review (Opus): two findings, both fixed with a test. Unit tests: 534 run, only `ComparisonResultsTest` failed; the 15
  switch scenarios (fake models) passed 40 times in a row. Installed 15:29 CET (dev release). Not done: lint, device
  instrumentation tests, a real spoken switch. Known limit: a word spoken right across the tap is split.
- 2027-01-01, CET: the user tried the switch while speaking and it works. Released as 1.9.0. Full lint: no errors.
- 2027-01-01, CET: phase 3 written: setting **Use nearby text to recognise names** (`NAMES_FROM_NEARBY_TEXT`, Personal
  Dictionary, off by default). `NearbyNames` picks at most 16 names with capitals. Unlike planned, unknown words in small
  letters are left out, because they are more often typing mistakes. The text is read off the main thread, and an answer
  that takes longer than 0.5 s is ignored, because it may already contain dictated text.
  One review (Opus): two findings (reading blocked the main thread, length limits not enforced), both fixed. Unit tests: 547
  run, only `ComparisonResultsTest` failed, 3 skipped. Full lint: no errors. Not done: device instrumentation tests, a real
  spoken test in the keyboard.
- 2027-01-01, CET: released as 1.10.0. All findings are collected in [tinyasr-findings.md](../testing/tinyasr-findings.md).
- 2027-01-01, CET: after 1.10.0, on branch `voice-tuning`: a second pass with full context (`Whole` in `tinyasr_jni`) gives
  the final text, and live text is saved to the audio history when a dictation ends without Stop. One review (Opus): the
  two medium findings (lost words, a cursor move noticed late) were fixed. The packaged library was run on the phone
  outside the app: live text kept, second pass used, closed while recording. Not done: device instrumentation tests.
- 2027-01-01, CET: the user tried it while dictating and it works. Released as 1.11.0.

### Names from nearby text (2027-01-01, phone, whole recordings, score 1.3)

`NearbyNames` read about 1,000 characters of the reference texts, and its names were used for all 60 clips of the language.
Two such lists per language, the ones with the most names for Slovak and two of the longest for English.

| List | Names right, without / with | Wrongly added, without / with | WER, without / with |
|---|---|---|---|
| Slovak, 6 names | 2 / 5 of 7 | 0 / 0 | 5.3 / 5.1 % |
| Slovak, 8 names | 5 / 7 of 8 | 0 / 2 | 5.3 / 5.2 % |
| English, 13 names | 12 / 12 of 13 | 1 / 1 | 6.3 / 6.5 % |
| English, 12 names | 9 / 9 of 12 | 0 / 0 | 6.3 / 6.7 % |

- Both wrong Slovak words are an ending: the text had "Hongkongu", so "Hongkong" was written with that ending too.
- English gained nothing with these mostly well-known names. Its few extra errors are mostly the same with both lists, so
  they come from using a list at all.
- The sample is small: one or two words decide each row.

### Where new text starts after an edit (2027-01-01, phone, live with `low_cpu`)

Every state of the live text in 48 short clips and 6 recordings of 70 to 108 s (half Slovak, half English) was taken as the
moment of an edit, 1386 moments, and the final text was cut after it. "Wrong" means that a word was repeated or lost
compared with the best possible cut.

| Rule | Wrong cuts, final text |
|---|---|
| Word times from the library (short clips only) | 44 to 59 % |
| Last 6 words and their times | 0.5 % |
| **Last 6 words, near the same word count** | 1.4 % (Slovak 0.3 %, English 2.6 %) |

- The rule without times needs no change in the native library. Times move by up to a second when the library recognizes a
  sentence again with more audio, so alone they are useless.
- The full stop at the end of live text was wrong in 788 of 1036 states, so it is hidden, as for Parakeet.

### Phase 0 results (2027-01-01, user's phone): GO

Public FLEURS test clips, not the user's own speech (the installed app is a release build, so its recordings are not readable).
Same 30 clips per language for the comparison; Parakeet input level-boosted like the app does.

| | TinyASR | Parakeet |
|---|---|---|
| Slovak WER (592 words) | **5.1 %** | 9.0 % (Parakeet Slovak) |
| English WER (620 words) | 6.3 % | **4.7 %** (Parakeet Ultra) |
| Speed, whole recording | 24x (sk), 39x (en) real time, 2 threads | 14-15x, 4 threads |
| Peak memory / load time | 110-131 MB / 0.28 s | not measured |

- 60 clips: Slovak 5.3 %, English 6.3 %. Parakeet drops quiet clips without the level boost; TinyASR did not.
- Threads (file pass, sk): 1 = 13x, 2 = 23x, 3 = 26x, 4 = 30x. Use 2.
- Live, normal: uses about half of real time, Slovak 5.6 % on 30 clips. Live with `low_cpu`: about 20 % of real time
  (11.2 s work for 50 s speech), stop-to-text 0.1 to 0.5 s. First text after about 2 s. Use `low_cpu`, pinned to cores 4-7.
  The little cores are too slow (2x).
- Names (60 clips per language, names as written in the text; Slovak inflection of dictionary words not tested):

| Score | Slovak names right | English names right | Wrongly inserted (sk / en) |
|---|---|---|---|
| off | 22/36 | 72/81 | 0 / 1 |
| **1.3** | 29/36 | 78/81 | 0 / 1 |
| 2.0 | 32/36 | 80/81 | 0 / 3 |
| 3.0 | 34/36 | 81/81 | 2 / 10 |

  40 names nobody says, score 2.0: none inserted. **Use 1.3.**
- Live `low_cpu` with names at 1.3 (60 clips per language): Slovak WER 6.0 to 5.3 %, names 22 to 28 of 36; English WER
  6.9 to 6.4 %, names 71 to 77 of 81; no added false insertions. Stop-to-text median 0.3 s (sk), 0.1 s (en), longest 1.0 s.
  A compile ran on the phone at the same time, so these times are upper limits.
- The library builds in about 1 minute and has no dependencies, network access or process launches.
- Bench source: `tools/tinyasr-bench`. Lab folder on the phone: `/root/tinyasr-lab` (source, models, clips).
