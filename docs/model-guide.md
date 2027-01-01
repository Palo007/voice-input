# Model guide

[Back to the README](../README.md)


This branch starts with included **ASR4ALL Medium** for English dictation.
Orukeet remains selectable as a separate download. Existing saved choices remain
selected. Try **Advanced settings → Model comparison**.
We recommend comparing two or three typical passages on your own phone before
choosing a daily model. Speed, recognition quality and memory use depend on the
device, language and speech. See the [comparison instructions](model-comparison.md).

See the [bundled-model change and current S25 checks](testing/asr4all-bundled-default-2026-10-30.md)
for this branch's offline default, migration behavior and measured comparison.

## Model Options screenshots

The current interface shows the selected model and expandable model families.
Open a family to see variants, language coverage, download and unpacked model
sizes. Details link to model information and the package used by the app.

<img src="screenshots/v1.4.7/models-overview.png" alt="Expandable model families with Orukeet selected" width="280">

Captured in the Android emulator from the beta 8 implementation promoted to
1.4.7. Model size means files on disk, not runtime RAM.

The following historical screenshots show the 1.4.6 layout before model families
became expandable:

<img src="screenshots/v1.4.6-share-beta.7/models-overview.png" alt="Model Options with Orukeet selected and Moonshine streaming model cards" width="280">
<img src="screenshots/v1.4.6-share-beta.7/models-final-only.png" alt="Whisper and Parakeet Redux cards showing download and unpacked model sizes" width="280">
<img src="screenshots/v1.4.6-share-beta.7/model-details.png" alt="Parakeet Redux details with model information, package source, transcription mode and languages" width="280">

Captured on a Samsung Galaxy S25 Ultra running Android 16 for 1.4.6 Share beta 7.

## Compare models

1.4.7 includes **ASR4ALL Small, Medium and Large** for live
English dictation. They add punctuation, capital letters and small corrections
with built-in PCEC, so S1-mini is skipped for these models. Downloads are about
38.6, 72.5 and 123.1 MB. All three use the low-latency `c16r4` streaming tier;
Plus models are omitted because their extra speaker features do not help this
dictation flow. See the [implementation and S25 Ultra test report](research/ticket-26-asr4all-feasibility-2026-10-09.md)
for pinned sources, timings and test limits.

| What you want | Try first | Next option |
| --- | --- | --- |
| Everyday dictation in a supported European language | Orukeet | Parakeet TDT V3 |
| Live English text with a lighter model | ASR4ALL Small | Nemotron English |
| Live English text with built-in formatting | ASR4ALL Small | ASR4ALL Medium or Large if your phone handles them well |
| Live Slovak text, or a very small live model | TinyASR Slovak or TinyASR English | Parakeet TDT V3 Slovak for final-only Slovak; ASR4ALL for live English |
| A very small multilingual download | Whistle, experimental | Check first-run speed on your phone; it reloads each recording |
| Live multilingual text | Nemotron 3.5 Multilingual | Orukeet if final-only text is acceptable |
| Arabic dictation | Cohere Transcribe with Arabic selected | Whisper multilingual |
| A smaller multilingual download to experiment with | Parakeet Redux | Orukeet; Redux still needs Android device validation |
| Slovak dictation, experimental | Parakeet TDT V3 Slovak | Parakeet Ultra or Parakeet TDT V3 if you also dictate in English; the Slovak model still needs Android device validation |
| Optional English legacy fallback | Whisper English | A live English model or Orukeet; Whisper is not required for normal English dictation |
| Languages beyond the other models' coverage | Whisper multilingual | Check the language and model results before relying on it |

We keep several models because language coverage, live text, download size and recognition results differ. Alternatives let you find one that suits your speech and phone; Whisper preserves the original FUTO path. S1-mini is optional English text cleanup after recognition, a separate choice from the speech model. This guide is a starting point, not a phone benchmark or an accuracy ranking.

These are the options exposed by this app, not every capability of the upstream models. The use cases describe intended trade-offs, not a measured ranking across Android devices.

| Model | Languages in the app | Text appears | Purpose and trade-off | Model source |
| --- | --- | --- | --- | --- |
| **Orukeet** | 25 European languages | After Stop | A Parakeet-derived model with multilingual and accent-focused adaptation; no live partials. Download separately to compare with the included English model. | [Oruk AI](https://huggingface.co/oruk/orukeet) |
| **ASR4ALL Small** | English | Live | Smallest ASR4ALL option, with built-in PCEC punctuation, capitalization and small corrections. S1-mini is skipped. | [FUTO Small](https://huggingface.co/futo-org/asr4all-s) |
| **ASR4ALL Medium · included default** | English | Live | Included in this branch for immediate English dictation, with built-in punctuation and capitalization. Uses more storage and processing than Small. | [FUTO Medium](https://huggingface.co/futo-org/asr4all-m) |
| **ASR4ALL Large** | English | Live | Largest ASR4ALL option with PCEC; compare accuracy gains against the extra resource use. | [FUTO Large](https://huggingface.co/futo-org/asr4all-l) |
| **TinyASR Slovak** / **TinyASR English** | Slovak / English, one per download | Live | Very small models from Telegram that look out for the names in your dictionaries. Each understands only its own language. On 30 public test clips per language on one phone, TinyASR Slovak made fewer word errors than Parakeet TDT V3 Slovak (5.1 % and 9.0 %), and TinyASR English made more than Parakeet Ultra (6.3 % and 4.7 %). | [Telegram](https://huggingface.co/TelegramMessenger/TinyASR) |
| **Whistle, experimental** | English, German, French, Spanish, Italian, Dutch, Polish; auto-detect | After Stop | Very small download; separate CPU worker loads for every recording. Live text and manual language selection are not exposed by this app. | [Cactus Compute](https://huggingface.co/Cactus-Compute/whistle) |
| **Phonon 2, experimental** | English | After Stop | Punctuation and capitalization; separate CPU runtime. Android performance varies and has no controlled ranking here. | [Fermion Research](https://www.fermionresearch.com/models/phonon-2/) · [app package/runtime](https://huggingface.co/eschmidbauer/phonon-2-c) |
| **Parakeet Redux** | 25 European languages | After Stop | Compact packed ternary CPU model, about 213 MB. Android speed is unmeasured; publisher results show a noise-accuracy trade-off. | [Moondream](https://huggingface.co/moondream/parakeet-redux) · [packed GGUF](https://huggingface.co/mudler/parakeet-cpp-gguf) |
| **Parakeet TDT 0.6B V3** | 25 European languages | After Stop | NVIDIA's multilingual alternative to Orukeet, useful for comparing results on your own speech. | [NVIDIA](https://huggingface.co/nvidia/parakeet-tdt-0.6b-v3) · [INT8 export](https://huggingface.co/twmht/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8) |
| **Parakeet TDT V3 Slovak** | Slovak; other languages, including English, may be less accurate | After Stop | KInIT's Slovak-only fine-tune of Parakeet TDT V3. The publisher reports fewer errors than V3 on Slovak test sets and warns that the other 24 languages get worse. The app uses a community 8-bit export with the same size and runtime as V3. Android speed and accuracy are not yet measured. | [KInIT](https://huggingface.co/kinit/parakeet-tdt-0.6b-v3-sk) · [INT8 community export](https://huggingface.co/vibeide-dev/parakeet-tdt-0.6b-v3-sk-sherpa-onnx-int8) |
| **Parakeet Ultra** | 25 European languages | After Stop | Moondream's post-trained Parakeet TDT V3; publisher results for the original weights show fewer errors than V3, especially in noise. The app uses a community 8-bit export. Same size and runtime as V3. Android speed and accuracy are not yet measured. | [Moondream](https://huggingface.co/moondream/parakeet-ultra) · [INT8 community export](https://huggingface.co/erponce/sherpa-onnx-parakeet-ultra-tdt-0.6b-v3-int8) |
| **Parakeet Unified EN 0.6B** | English | Buffered live | Recomputes recent context for live updates. More work per update than a recognizer that reuses cached streaming state. | [Sherpa-ONNX export](https://huggingface.co/csukuangfj2/sherpa-onnx-nemo-parakeet-unified-en-0.6b-int8-streaming-560ms) |
| **Nemotron English** | English | Live | Choose Low latency, Balanced, or Accuracy profiles to trade update frequency against recognition context. | [NVIDIA](https://huggingface.co/nvidia/nemotron-speech-streaming-en-0.6b) · [Sherpa-ONNX packages](https://github.com/k2-fsa/sherpa-onnx/releases/tag/asr-models) |
| **Nemotron 3.5 Multilingual** | 28 languages, with Auto-detect | Live | Multilingual streaming with explicit language selection or automatic detection. | [Sherpa-ONNX export](https://huggingface.co/csukuangfj2/sherpa-onnx-nemotron-3.5-asr-streaming-0.6b-560ms-int8-2026-06-11) |
| **Cohere Transcribe** | 14 languages, including Arabic and English | After Stop | Another multilingual option, particularly for Arabic. Explicit language selection; a large download and substantial memory use. | [Cohere Labs](https://huggingface.co/CohereLabs/cohere-transcribe-03-2026) · [INT8 export](https://huggingface.co/csukuangfj2/sherpa-onnx-cohere-transcribe-14-lang-int8-2026-04-01) |
| **Whisper · legacy** | English and multilingual options | Final after Stop; legacy decode progress may show partials | Preserves FUTO's original Whisper/GGML path as a fallback and comparison option. | [FUTO source and model integration](https://github.com/futo-org/voice-input) |
| **S1-mini by Superwhisper** | English text | After recognition | Optional transcript cleanup, not speech recognition. Adds processing time to improve the presentation of dictated text. | [Superwhisper GGUF](https://huggingface.co/superwhisper/s1-mini-GGUF) |

Nemotron English's 80, 160, and 560 ms profile values describe audio chunks, not guaranteed end-to-end latency. Phone hardware, recording length, language, and model all affect results. Publisher benchmarks are not measurements of this Android app.

See the [Redux, Ultra, and Orukeet comparison](parakeet-redux-comparison.md) for published accuracy, CPU measurements, storage, and their limits. Redux uses a pinned MIT parakeet.cpp runtime and converted CC BY 4.0 weights by Moondream, derived from NVIDIA Parakeet. Ultra is now a separate download in the app, using a community 8-bit Sherpa-ONNX export; the published results there were measured on Moondream's original weights.

Cohere download and recognition, history improvements, and the popup were manually tried on a Samsung Galaxy S25 Ultra. No comparative speed, memory, or accuracy benchmark was collected. Cohere has no automatic language detection, and mixed-language dictation can be inaccurate.

## Files and RAM

Sizes below are decimal MB from the app's pinned catalog, rounded to one decimal.
An archive needs temporary space alongside its extracted files. RAM is additional;
unknown means no comparable measurement is available, not zero usage.

| Model or variant | Download MB | Installed model files MB | Available RAM evidence |
| --- | ---: | ---: | --- |
| ASR4ALL Small | 38.6 | 38.6 | 273 MiB sampled app/test PSS on one S25 Ultra fixture |
| ASR4ALL Medium | Included in this branch | 72.5 in the APK plus a recoverable private cache | 324 MiB on the same fixture |
| ASR4ALL Large | 123.1 | 123.1 | 422 MiB on the same fixture |
| TinyASR Slovak | 33.8 | 41.9 | 115-121 MB peak in a stand-alone test on one phone |
| TinyASR English | 35.3 | 40.5 | 109 MB peak in the same test |
| Whistle | 16.9 | 16.9 | Unknown; comparison excludes its separate worker |
| Phonon 2 | 186.6 | 255.4 | Unknown; measure sampled app RAM on your device |
| Orukeet | 486.8 | 671.6 | Unknown across devices; use Model comparison |
| Parakeet Redux | 213.3 | 213.3 | Unknown across devices |
| Parakeet TDT V3 | 670.5 | 670.5 | Unknown across devices |
| Parakeet Ultra | 684.6 | 684.6 | Unknown across devices |
| Parakeet TDT V3 Slovak | 670.6 | 670.6 | Unknown across devices |
| Parakeet Unified EN | 663.0 | 663.0 | Unknown across devices |
| Nemotron English, each 80/160/560 ms profile | 463.9 | 661.9 | Unknown across devices; profiles have separate packages |
| Nemotron 3.5 Multilingual | 682.2 | 682.2 | Unknown across devices |
| Whisper English-39 / -74 / -244 | Included / 81.8 / 264.5 | 43.6 / 81.8 / 264.5 | Unknown across devices |
| Whisper multilingual tiny / base / small | 43.5 / 81.8 / 264.5 | 43.5 / 81.8 / 264.5 | Unknown across devices |
| S1-mini, optional text cleanup | 484.2 | 484.2 | Separate from recognition; unknown across devices |

The ASR4ALL figures include UI and instrumentation overhead. They came from an
11-second English fixture on a Samsung Galaxy S25 Ultra, Android 16, with the
c16r4 INT8 package. They are sampled PSS, not model-only allocations or guarantees.
See the [full device report](research/ticket-26-asr4all-feasibility-2026-10-09.md).

## Performance evidence and its limits

| Evidence | What it measures | How to use it |
| --- | --- | --- |
| This app's [ASR4ALL device report](research/ticket-26-asr4all-feasibility-2026-10-09.md) | S25 Ultra, 11-second fixture, paced input and whole-file decoding; whole-file times 523/920/1,544 ms for Small/Medium/Large | Checks one clean fixture and the integration, not a general accuracy ranking |
| [FUTO ASR4ALL Small model card](https://huggingface.co/futo-org/asr4all-s#benchmark-results) | Publisher single-thread acoustic throughput, median of three 120-second clips: c16r4 INT8 14.6× realtime on Pixel 4 and 32.4× on Pixel 10 | PCEC is extra work; published WER uses a different c256r64 profile from this app |
| [Fermion Phonon 2 evaluation](https://www.fermionresearch.com/models/phonon-2/#evaluation) | Publisher 5.21% average WER across seven Open ASR Leaderboard English sets; speed on Apple hardware, Zen 5 CPU and H100 | Different package and runtime from this app's Android CPU integration |
| [Cactus Whistle benchmarks](https://huggingface.co/Cactus-Compute/whistle#benchmarks) | Publisher WER across full test splits; speed uses ten seconds of audio on Apple M4 Pro | Does not establish Android speed, warm-model timing or RAM |
| [Redux/Orukeet/Parakeet source comparison](parakeet-redux-comparison.md) and model cards above | Publisher datasets, desktop/runtime conditions and known packaging differences | Follow the source conditions; different datasets and runtimes cannot rank Android models fairly |

There is no controlled cross-model phone leaderboard for this release. For the
other variants, comparable Android speed and accuracy remain unknown. Use the
same audio, correct references and the same device to compare them yourself.

## Practical starting choices

- On a slower phone or with limited storage, try ASR4ALL Small for live English
  or Whistle for its supported languages if final-only text is acceptable.
  These are starting points based on package size and deployment design; compare
  speed and accuracy on the actual device before relying on either.
- For English with built-in formatting, compare ASR4ALL sizes. For live text
  without that PCEC stage, compare the Nemotron English profiles. For final-only
  English, include Orukeet, Phonon 2 and the Parakeet variants other than the Slovak fine-tune.
- For Spanish and supported European languages, start with Orukeet and compare
  Parakeet TDT V3 or Redux. Whistle supports Spanish plus six other languages.
  Nemotron Multilingual provides live text and optional automatic detection.
- For Arabic, compare Cohere with Arabic selected, Nemotron Multilingual and
  multilingual Whisper. For languages outside a model's supported list, choose
  one that actually covers them; automatic detection does not add languages.
- A stronger phone can make larger ASR4ALL, Nemotron or Cohere options
  practical, but extra size does not guarantee a better result for your speech.
  Compare both first-run wait and already-loaded time. Keep Whisper English as
  an optional legacy fallback; use multilingual Whisper for its broader coverage.

Try ordinary microphone dictation after the fixed-audio comparison. Live update
cadence, keyboard behavior, sustained heat and battery use require that check.

## Editing buttons while dictating

Model Options has an **Editing buttons while dictating** setting, off by default. It works with TinyASR, which needs no other setting, and with the offline Parakeet models (TDT V3, Orukeet, Ultra or the Slovak model) when **Live text at pauses** is on. With SK | EN routing, both routed models must be among them. The keyboard dictation screen then shows two equal columns of buttons, a tall delete-word button and a slim, tall ABC button: "Aa→a" over space, delete one character over ".", then delete one word, then ABC at the right edge. The SK | EN switch moves to a column on the left. They work while recording and while the final text is being decoded. Holding delete or space repeats it.

- A tap makes the text recognized so far permanent, then edits the text before the cursor. Later speech is added after it. With Parakeet the audio of permanent text is not transcribed again, so that text is never sent again or duplicated.
- TinyASR keeps listening without a break and always reports the whole text, so the app compares words to find where the new text starts. If you edit in the middle of speaking, while the last word is still changing, about one edit in 70 repeated or lost a word in our test. It is safest to pause briefly before you edit.
- Delete one character removes one visible character, including emoji with skin tones, ZWJ sequences and flags. Delete one word removes the word with its punctuation and the spaces before it. A line break directly before the cursor is removed on its own.
- "Aa→a" makes the nearest capitalized word before the cursor start with a small letter, at any distance. Each tap moves one word further back. It skips all-caps and mixed words such as "USA" or "iPhone", and "I". An apostrophe or hyphen keeps a word together, so names like "O'Brien" or "Jean-Luc" are skipped whole, while "Don't" becomes "don't". It changes only that letter, not a period before it.
- "." replaces spaces before the cursor and one trailing "." or ",", so `That is all,` becomes `That is all.` and a period is never doubled.
- Transcript cleanup is off for these dictations, because it would rewrite text that is already permanent. Personal vocabulary still applies.
- ABC opens a QWERTY letter keyboard while dictation keeps running. Letters are typed at the cursor like the other buttons, so the live text is kept and later speech goes in after them. Shift makes the next letter capital; a second tap locks capitals. Long-press a letter for its Slovak and Czech accented forms, then slide and release to pick one. Long-pressing a top-row key offers its digit first (q is 1 through p is 0). The bottom row has a wide space, delete character, cursor arrows that move one character and a period; delete word sits at the right end of the A–L row, and a tall key on the right goes back to the dictation buttons. While the letter keys are open, silence does not stop the recording and tapping the screen does not stop it either; the Stop button still does.
- The buttons are hidden for the other streaming models, such as Nemotron and ASR4ALL. They are also hidden when another app opens the voice input screen directly, because there is no text field to edit.

## Live text at pauses

**Live text at pauses** in Model Options works with the offline Parakeet models: TDT V3, Orukeet, Ultra and the Slovak model. While you speak, the text appears at each pause of about half a second, or after 15 seconds without a pause. At each pause the last stretch of about 15 seconds is transcribed again as a whole, so the text of that stretch can still change: a full stop or capital letter that came only from a short pause goes away. Older text stays as it is. The full stop at the very end of the live text is hidden until you go on or stop, because the sentence may not be over. After Stop only the last stretch is left to transcribe. This takes about twice the computing of transcribing everything once.

- If everything you said is already shown when you press Stop, the text is delivered at once and the keyboard closes without waiting. The app checks that the audio after the last pause it transcribed holds no speech. If it holds speech, or the app cannot tell speech from the background, the last stretch is transcribed first.
- **Retranscribe the whole recording at the end** transcribes the whole recording again in one piece after Stop and replaces the live text. The final text takes longer. It is not used after an SK | EN switch or with editing buttons.
- **Keep two models loaded** keeps both the Slovak model and your selected Parakeet model in memory with the SK | EN button, so switching language is instant. It needs about 1.5 to 2 GB of free memory.
- **Latin letters only**, on by default, applies to the Parakeet models. Parakeet Ultra and the Slovak model sometimes write a few English words in Cyrillic letters, such as "стопс" for "stops". This setting spells them in Latin letters, with Slovak letters (č, š, ž) for the Slovak model. Turn it off if you dictate Russian, Ukrainian or Bulgarian.

## Model downloads

### TinyASR

TinyASR is a small speech recognizer from Telegram (Apache 2.0). The app compiles its
[open source library](https://github.com/dkaraush/tinyasr) at a pinned revision and downloads
SHA-256-checked model files, packed with gzip, from Hugging Face. It runs offline with two CPU
threads and is released after each recording.

Before and during a recording the app tells TinyASR which names to expect: words the calling app
sends with its request, your personal dictionary, and the shared keyboard dictionary when that is
on, at most 64 in total. Names with capitals go first. In our test this raised correctly written
names from 22 to 28 of 36 in Slovak and from 71 to 77 of 81 in English. The list stays on the
phone, is never logged, and is empty in password and private fields.

**Use nearby text to recognise names** (Settings > Personal Dictionary, off by default) adds up to 16
names from the text around the cursor, the nearest first. The voice keyboard reads up to 1,000 characters
before the cursor and 500 after it once, when a dictation starts. It picks words with capitals that are not
ordinary words, such as surnames, companies and short acronyms. The text and the names are used for that one
dictation and are not saved or logged. Password and private fields are never read. A name that is
misspelled in the text is likely to come out misspelled again, so correct it before you dictate on. In
a small test it helped Slovak names (7 to 12 of 15 right) and made no difference for well-known English
names. A Slovak name may take over the ending it has in the text, for example "Hongkongu" for "Hongkong". All measurements are in [what testing showed](testing/tinyasr-findings.md).

While you speak, TinyASR also recognizes each finished sentence a second time with its full context. After Stop
this better text replaces the live text: it has fewer wrong words, and fewer full stops where you only paused.
So the text can still change a little when you stop. The live text stays when you edited it while
dictating, or when the second text lacks words.

Each model understands one language. With both downloaded, the **SK | EN** button can switch
between them, also while you speak. Pause briefly when you tap: a word spoken right across the
tap can be split. The
[editing buttons](#editing-buttons-while-dictating) work with both. While you speak, the full stop
at the very end of the live text is hidden, because it often comes only from a pause. If you edit there, type it with the "." button.

### Whistle experimental option

Whistle adds a 16.9 MB final-only model for English, German, French, Spanish,
Italian, Dutch and Polish, with automatic language detection. Download it from
Model Options, then select it. ASR4ALL Medium is included by default in this branch.

The app uses revision-pinned, SHA-256-checked [Cactus Whistle weights](https://huggingface.co/Cactus-Compute/whistle)
and an unmodified [Needle ARM64 runtime](https://huggingface.co/Cactus-Compute/needle3),
both under Apache 2.0. It runs offline in a separate process with two CPU threads;
the process exits after each recording, releasing model memory. Temporary audio
and results stay in app-private cache and are deleted on completion, failure or
cancellation. An interrupted app process can leave scratch files, cleared on the
next nonempty Whistle run or by Android's cache cleanup. Audio history remains a
separate setting. Runtime logs are discarded.

Text appears after Stop; live transcription and manual language selection are not
exposed in this app. English cleanup only runs when English is established by
recognition. The Light rating is advisory: Android speed, RAM, accuracy and
performance on older phones have not been measured. Each recording includes a
cold model load; the publisher's desktop timings do not measure this app.

### Phonon 2 experimental option

Phonon 2 produces English text after Stop, including punctuation and capitalization.
It uses a separate pinned [phonon-2-c runtime](https://github.com/eschmidbauer/phonon-2-c)
and [repackaged five-value weights](https://huggingface.co/eschmidbauer/phonon-2-c).
The model card uses the same download, selection, deletion and Details controls as
the other models. ASR4ALL Medium is included by default in this branch.

The download is 186.6 MB and the installed files total 255.4 MB. Allow at least
442.1 MB free for installation; runtime RAM is additional. The publisher's 164 MB
figure describes its original archive, not this app's package.

The runtime uses four CPU threads, selects ARM dot-product instructions only on
supported hardware, and otherwise uses the baseline ARM64 implementation.
Phonon is experimental: Android speed, memory use and accuracy have not been
verified. The publisher's benchmarks do not measure this app. Long recordings
use the runtime's pause-based windows, and cancellation waits for an in-flight
native decode to finish before releasing its model. Compare short recordings
against Redux and Orukeet before relying on it.

Models download separately into app-private storage. The normal APK does not bundle weights. Network access is needed for the initial download; recognition then works offline. S1-mini is a separate optional download.

- **Orukeet:** about 487 MB to download and 672 MB installed. Allow about 1.16 GB free during installation for the archive and extracted files. Interrupted downloads can resume when the server supports byte ranges.
- **Parakeet Ultra:** about 685 MB to download and install as individual files from a revision-pinned community INT8 export, each checked by SHA-256. The export's decoder is larger than V3's because only weight matrices are quantized.
- **Parakeet TDT V3 Slovak:** about 671 MB to download and install as individual files from a revision-pinned community INT8 export, each checked by SHA-256. The export's README, which carries the CC BY 4.0 attribution, is downloaded with it.
- **Parakeet Redux:** about 213 MB to download and install, using a revision-pinned packed GGUF with SHA-256 verification. ARM dot-product support enables its NEON kernel; older ARM64 CPUs use a slower scalar fallback.
- **Cohere:** about 2.89 GB of model files, plus working memory during recognition. Longer recordings use chunks of up to 35 seconds; words near boundaries may need checking.
- **S1-mini:** about 484.2 MB for the pinned Q4_K_M model.

The [model catalog](../app/src/main/java/org/futo/voiceinput/recognition/RecognitionModelCatalog.kt) records the app's selected packages and revisions. Linked model pages may describe newer upstream versions than the app downloads.
