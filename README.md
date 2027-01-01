# FUTO Voice Input Moonshine

## What this fork adds (Palo007 fork)

This is [Palo007's fork](https://github.com/Palo007/voice-input) of
[Today20092/voice-input](https://github.com/Today20092/voice-input), which is itself a fork of
[FUTO Voice Input](https://github.com/futo-org/voice-input). It adds the changes below on
top of that work. They were developed with AI assistance and tested by hand on a phone.
Current version: **1.11.0**. Get the APK from the
[Releases page](https://github.com/Palo007/voice-input/releases/latest).

**Models and languages** (issue #52)
- Parakeet Ultra is selectable and stays loaded between recordings.
- A Slovak fine-tune of Parakeet TDT V3 is selectable.
- An **SK | EN** switch picks the Slovak model or your selected model by dictation
  language. Speech is kept if the language changes partway through a recording,
  and quiet input is boosted.
- Live text at pauses for offline models, and an option to keep two Parakeet models loaded.
- Model Options lists downloaded models first in each model family.

**Keyboard dictation screen**
- Editing buttons while dictating: delete character, delete word, "." and space.
- A lowercase (Aa→a) button that keeps names with apostrophes and hyphens together.
- Voice commands (new line, new paragraph, comma, period, question and exclamation
  marks, colon, and optional "delete that" / "undo dictation") in English and Slovak.
- Formatting that adapts to the input field: punctuation spacing and capitals.
- Dictation goes on at the new cursor after you move the cursor or edit the field
  while recording (1.5.2).
- Editing bar rearranged beside the SK and EN buttons (1.5.1).

**1.11.0**
- TinyASR: a better final text. Each finished sentence is recognized a second time, which gives fewer
  wrong words and fewer full stops where you only paused.
- Audio history keeps the live text when a dictation ends without Stop, for example because you sent the message.

**1.10.0**
- **Use nearby text to recognise names** (off by default): with TinyASR, the voice keyboard reads the
  text around the cursor when you start dictating, so that names in it are spelled the same way.
- [What testing TinyASR showed](docs/testing/tinyasr-findings.md): accuracy, speed, names, editing.

**1.9.0**
- TinyASR Slovak and TinyASR English: very small models from Telegram (about 35 MB each) that
  show text while you speak and look out for the names in your dictionaries.
- **Slovak model for SK**: choose Parakeet TDT V3 Slovak or TinyASR Slovak for the SK button.
- SK | EN can be switched, and the editing buttons used, while you dictate with TinyASR.

**1.8.0**
- Suggestions while you dictate: a row you can swipe, for the last word or one you tap or
  select. It uses Slovak and English word lists built into the app.
- Optional dictionary shared with FUTO Keyboard. **Add to dictionary** in the menu of
  selected text saves a word.
- Tapping a word to correct it no longer stops dictation.
- The SK | EN button follows the language of the words before the cursor.

**1.7.0**
- Live text at pauses: short pauses no longer end a sentence so often. The last stretch of
  about 15 seconds is transcribed again at each pause, so early full stops and capitals are corrected.
- Voice commands: your own phrases instead of the built-in ones, and your own
  "say this, type that" mappings.
- Optional: stop dictation when you leave the text field.
- Leaving the speech popup returns the text. Text that cannot be inserted can be copied.
- Retranscribe a saved recording in Slovak or English.
- Optimised release build, about 94 MB instead of 132 MB. Moonshine and Harper are removed.

**1.6.0**
- Letter keys while dictating: an ABC button opens a QWERTY keyboard with shift,
  Slovak and Czech accents and digits on long-press, and cursor arrows. Dictation keeps running.
- The "?" button is replaced by a "." button that does not double a period. The editing
  buttons are laid out in two equal columns.
- When live text already shows everything you said, Stop delivers it at once and the
  keyboard closes without waiting.
- Live text at pauses no longer stalls on a short phrase between long silences.
- **Latin letters only** (on by default): Parakeet Ultra and the Slovak model no longer
  write English words in Cyrillic letters.

**History and appearance**
- Whole-recording retranscribe, and playback of saved recordings in history.
- Custom theme colors.

**Documentation**
- [Live text at pauses and editing buttons](docs/model-guide.md#live-text-at-pauses) in the
  model guide, and Slovak and English routing, voice commands and themes in the
  [user guide](docs/user-guide.md).
- A [recognition troubleshooting guide](docs/recognition-troubleshooting.md) with an
  on-phone replay bench, [issue #52 notes](docs/ISSUE-52-ideas.md), and
  [Android on-device build notes](docs/ANDROID_DEV_SETUP.md).

Per-version details are in [docs/releases](docs/releases/) (see
[1.5.0](docs/releases/v1.5.0.md), [1.5.1](docs/releases/v1.5.1.md),
[1.5.2](docs/releases/v1.5.2.md), [1.6.0](docs/releases/v1.6.0.md),
[1.7.0](docs/releases/v1.7.0.md), [1.8.0](docs/releases/v1.8.0.md),
[1.9.0](docs/releases/v1.9.0.md), [1.10.0](docs/releases/v1.10.0.md) and [1.11.0](docs/releases/v1.11.0.md)). The original README of this project follows.

---

Offline voice typing for Android, with a choice of speech models, recoverable
recordings, personal dictionary corrections and optional local transcript cleanup.

<p align="center">
  <a href="https://github.com/Today20092/voice-input/releases/latest"><img alt="Latest stable release" src="https://img.shields.io/github/v/release/Today20092/voice-input?style=for-the-badge&amp;logo=github&amp;labelColor=493267&amp;color=C4A7E7"></a>
  <a href="https://github.com/Today20092/voice-input/actions/workflows/release-apk.yml"><img alt="APK build" src="https://img.shields.io/github/actions/workflow/status/Today20092/voice-input/release-apk.yml?branch=master&amp;style=for-the-badge&amp;logo=githubactions&amp;logoColor=white&amp;label=APK%20build&amp;labelColor=245968"></a>
  <br>
  <img alt="Android 8.0 or newer" src="https://img.shields.io/badge/Android-8.0%2B-A2FFB0?style=for-the-badge&amp;logo=android&amp;logoColor=A2FFB0&amp;labelColor=246732">
  <img alt="ARM64 architecture" src="https://img.shields.io/badge/ABI-arm64--v8a-B5DFE8?style=for-the-badge&amp;labelColor=29626B">
  <a href="LICENSE.md"><img alt="License: FUTO Source First" src="https://img.shields.io/badge/License-FUTO%20Source%20First-F4C98B?style=for-the-badge&amp;labelColor=75512B"></a>
</p>

This personal fork keeps [FUTO Voice Input](https://github.com/futo-org/voice-input)'s
voice keyboard and speech-recognition activity. This branch includes ASR4ALL Medium
for English dictation without a model download. Other models download separately;
recognition and cleanup run on your phone. Saved model choices are preserved.

[Download the APK](https://github.com/Today20092/voice-input/releases/latest) · [Compare models on your phone](docs/model-comparison.md) · [Model guide](docs/model-guide.md) · [Release notes](docs/releases/v1.4.10.md) · [Report a problem](https://github.com/Today20092/voice-input/issues)

Stable [1.4.10](https://github.com/Today20092/voice-input/releases/tag/v1.4.10)
improves diagnostic privacy, records actual text-delivery outcomes, and explains
recognition failures. An optional setting skips S1-mini for short English text
without fillers, corrections or repeated words. The setting starts off.
Existing models, recordings and cleanup preferences are preserved.
Orukeet remains the default.

We recommend **Advanced settings → Model comparison** before settling on a model.
Record two or three passages you actually dictate and compare the same audio
across models. The best balance of speed, recognition quality and memory use
depends on your device, language and speech. [How to compare](docs/model-comparison.md).

## Get started

1. Install the signed APK from [GitHub Releases](https://github.com/Today20092/voice-input/releases/latest).
   You need Android 8.0 or newer and an ARM64 device.
2. Open settings, grant microphone permission and follow the voice-input setup.
3. Start with included ASR4ALL Medium, or open **Model Options** to download another model.
4. Select Voice Input Moonshine through your keyboard's voice-input control or
   Android's input-method picker, then try a short dictation.

The app uses `org.futo.voiceinput.moonshine`, separate from upstream FUTO Voice
Input. Install updates over the existing app to retain settings, models and
history. Do not uninstall or clear app storage.

<p align="center">
  <a href="https://github.com/Today20092/voice-input/releases/latest"><img alt="Download APK from GitHub" src="https://img.shields.io/badge/GitHub-Download%20APK-B5DFE8?style=for-the-badge&amp;logo=github&amp;logoColor=B5DFE8&amp;labelColor=29626B"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.futo.voiceinput.moonshine%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FToday20092%2Fvoice-input%22%2C%22author%22%3A%22Today20092%22%2C%22name%22%3A%22FUTO%20Voice%20Input%20Moonshine%22%7D"><img alt="Add this app to Obtainium" src="https://img.shields.io/badge/Obtainium-Add%20app-C4A7E7?style=for-the-badge&amp;labelColor=493267"></a>
</p>

Use **Check for updates** in settings or Obtainium for stable updates.
[Installation, updates and keyboard setup](docs/user-guide.md#get-started)
covers the details. This app is distributed through GitHub Releases and is not
listed in F-Droid's main repository.

## Compared with original FUTO Voice Input

This fork keeps FUTO's Android voice-input flow and adds:

- More recognition choices, with included ASR4ALL Medium and streaming options
  for text while you speak.
- Recording history to copy transcripts and retry saved audio.
- Personal dictionary corrections, bulk paste and text-file imports.
- Optional local English cleanup with S1-mini by Superwhisper.
- A microphone waveform, an optional bottom-positioned popup and local diagnostics.
- On-device model comparison with reusable recordings, charts and saved reports.

Upstream also develops multiple recognition models and streaming.
The [dated upstream comparison](docs/fork-background.md#comparison-with-futo-voice-input)
explains which versions were reviewed. Model choice and results depend on your
language and phone; we have no controlled benchmark establishing a universal
speed or accuracy advantage.

## Choose a model

Start with Orukeet, then use Model comparison to find what works best on your
phone. If you want text while speaking, choose a streaming model and also try
ordinary dictation; fixed-audio timings do not measure live update latency.

| Your use | Starting option |
| --- | --- |
| Everyday dictation in a supported European language | Orukeet |
| Live English text | ASR4ALL Medium (included) |
| Live English text with built-in cleanup | ASR4ALL Small, Medium or Large |
| Live multilingual text | Nemotron 3.5 Multilingual |
| Experimental final-only English recognition | Phonon 2 (186.6 MB download; separate CPU runtime) |
| Very small live Slovak or English model that looks out for the names in your dictionary | TinyASR Slovak or TinyASR English (about 35 MB download each) |
| Very small multilingual download to test | Whistle (16.9 MB; final-only, seven languages) |
| Arabic dictation | Cohere Transcribe with Arabic selected |
| Optional legacy fallback or comparison | Whisper English; multilingual Whisper for broader language needs |

<img src="docs/screenshots/v1.4.7/models-overview.png" alt="Model Options with Orukeet selected and expandable model families" width="280">
<img src="docs/screenshots/v1.4.7/comparison-speed.png" alt="Model comparison speed chart with illustrative test values" width="280">

Model Options shows expandable families, languages, download size, unpacked model
size and readiness. These Android emulator captures show the release interface;
comparison values are synthetic examples, not performance claims.

The [full model guide](docs/model-guide.md) compares all models, source links,
storage requirements and available measurement evidence. Download size and
installed model size are different from RAM use.

## Privacy and everyday use

Speech recognition and cleanup run locally after downloading their models.
Diagnostics stay local until you export and share a report yourself.

Recording backups are **on by default**, with 24-hour retention. They include
canceled and failed attempts. You can turn backups off, change retention or
delete recordings in settings. Uninstalling or clearing app data removes them.
[Audio history and recovery](docs/user-guide.md#audio-history-and-recovery)
explains the controls.

Personal Dictionary applies explicit text corrections. S1-mini provides optional
English rewriting after recognition and is off by default. Turn it off for
non-English dictation on models that cannot report a language.
[Dictionary and cleanup instructions](docs/user-guide.md#personal-dictionary-and-cleanup)
cover imports and language handling.

## Known limits and help

The maintainer uses a Samsung Galaxy S25 Ultra. Testing on that phone does not
establish compatibility with every phone, model, keyboard or headset.

- The dedicated FUTO Keyboard provider setup entry remains hidden pending
  upstream support. See [keyboard setup](docs/user-guide.md#keyboard-setup).
- Redux Android inference and comparative model benchmarks still need device
  validation.
- The [Poco no-speech report](https://github.com/Today20092/voice-input/issues/8)
  remains unresolved.

For a bug, include the app version, phone/Android version, model, keyboard or
editor, reproduction steps and what happened.
[Export a diagnostic report](docs/diagnostics.md) if useful, and review it before
sharing. Do not attach private audio or transcripts unintentionally.

The [release notes](docs/releases/v1.4.9.md) record verification and remaining
limits. [GitHub Issues](https://github.com/Today20092/voice-input/issues) tracks
bugs and planned work.

## Why this fork exists

I like FUTO Voice Input's interface and wanted to keep it while experimenting
with other local speech models. Orukeet and Cohere have worked well in my
everyday use. I test changes on my phone and welcome
[feature ideas and device reports](https://github.com/Today20092/voice-input/issues).

**The code changes for this fork are written by AI agents, directed by me.**
I choose the work, test the app and provide feedback. AI tools are used in
development; dictation uses the local models described above.
[Project background and AI disclosure](docs/fork-background.md)
explains the workflow and preserves upstream and third-party attribution.

## Documentation and contributing

- [User guide](docs/user-guide.md): installation, keyboards, history, dictionary,
  cleanup, popup and diagnostics.
- [Model guide](docs/model-guide.md): model catalog, downloads and screenshots.
- [Model comparison](docs/model-comparison.md): compare recordings on your device.
- [Development guide](docs/development.md): builds, contributions and releases.
- [Fork background](docs/fork-background.md): upstream comparison, project history,
  AI development and attribution.
- [Phone testing procedure](docs/phone-performance-test.md): collect comparable
  measurements on your device.

This fork preserves the [FUTO Source First license](LICENSE.md) and notices.
It is not affiliated with or endorsed by FUTO. Model weights and runtimes have
their own terms; see [attribution and licenses](docs/fork-background.md#attribution-and-licenses).
