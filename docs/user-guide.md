# User guide

[Back to the README](../README.md)

## Get started

1. Install the signed APK from [GitHub Releases](https://github.com/Today20092/voice-input/releases/latest). Android 8.0 or newer and an ARM64 device are required.
2. Open the app's settings, grant microphone permission, and follow the voice-input setup.
3. This branch includes **ASR4ALL Medium** for English dictation without a model download. Open **Model Options** to download another recognizer, including Orukeet or legacy Whisper. Saved choices are preserved; an existing selection of the formerly bundled English-39 model now needs its optional download.
4. Start dictating. Live text depends on the model; the final result is delivered after recording stops.

The stable app uses `org.futo.voiceinput.moonshine`, a separate package from upstream FUTO Voice Input. Stable 1.4.7 updates this fork's earlier releases and tested betas while retaining settings, recordings and downloaded models. Existing model selections are preserved.

We recommend **Advanced settings → Model comparison** to find a model that suits
your device. Record or import two or three typical passages, check the words
spoken, and compare speed, word error rate and sampled app RAM. Then test your
preferred model in ordinary dictation. See the [comparison guide](model-comparison.md).

### App updates and Obtainium

<p align="center">
  <a href="https://github.com/Today20092/voice-input/releases/latest"><img alt="Download APK from GitHub" src="https://img.shields.io/badge/GitHub-Download%20APK-B5DFE8?style=for-the-badge&amp;logo=github&amp;logoColor=B5DFE8&amp;labelColor=29626B"></a>
  <a href="https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.futo.voiceinput.moonshine%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FToday20092%2Fvoice-input%22%2C%22author%22%3A%22Today20092%22%2C%22name%22%3A%22FUTO%20Voice%20Input%20Moonshine%22%7D"><img alt="Add this app to Obtainium" src="https://img.shields.io/badge/Obtainium-Add%20app-C4A7E7?style=for-the-badge&amp;labelColor=493267"></a>
</p>

In builds containing the GitHub updater, **Check for updates** in settings checks this fork's latest stable GitHub release and reports whether an update is available. The update link opens the signed APK in your browser; Android asks you to approve installation. Failed checks do not mean the app is up to date. Beta releases are excluded. Older APKs must be updated manually once to receive this updater.

For update notifications and downloads, [add this app to Obtainium](https://apps.obtainium.imranr.dev/redirect?r=obtainium://app/%7B%22id%22%3A%22org.futo.voiceinput.moonshine%22%2C%22url%22%3A%22https%3A%2F%2Fgithub.com%2FToday20092%2Fvoice-input%22%2C%22author%22%3A%22Today20092%22%2C%22name%22%3A%22FUTO%20Voice%20Input%20Moonshine%22%7D) or tap the badge above. The link opens Obtainium with this fork's app configuration; review and confirm the import. If Obtainium is not installed, the redirect page offers an installation link. This follows [Obtainium's documented deep-link format](https://wiki.obtainium.imranr.dev/deep_links/).

To add it manually, use `https://github.com/Today20092/voice-input` as the app source. Leave prereleases disabled for stable updates. The repository publishes one signed ARM64 APK per release, so no APK filter is needed. See [Obtainium's source documentation](https://wiki.obtainium.imranr.dev/sources/).

This app is not listed in F-Droid's main repository. Its [inclusion policy](https://f-droid.org/docs/Inclusion_Policy/) requires free-software licensing; this project's [FUTO Source First license](../LICENSE.md) restricts commercial use. A separate F-Droid-compatible repository would need its own hosting, signing, and index maintenance. GitHub Releases and Obtainium are the supported download paths for now.

## Keyboard setup

For Android's voice input method, enable Voice Input Moonshine in Android's
input-method settings and select it using the system keyboard picker when
available. The Help page's **Open input method settings** button opens those
settings. Names and picker placement vary by device.

FUTO Keyboard's built-in recognizer and this separately installed app are
different choices. Installing this fork does not automatically select it
inside FUTO Keyboard. The app still hides the dedicated provider setup entry
until an upstream release supports it. Follow
[issue #16](https://github.com/Today20092/voice-input/issues/16) for restoration
and compatibility work.

If your keyboard exposes external or system voice input, choose this app there
or in Android's app chooser, then test a short dictation and cancellation.
Available controls depend on the keyboard version. Phone/editor dictation,
Bluetooth routing and spoken TalkBack coverage remain incomplete.

Upstream's [help change](https://github.com/futo-org/voice-input/commit/a15c965)
reports text loss with Microsoft SwiftKey. That report has not been reproduced
in this fork.

## Slovak and English: pick the model by language

If you dictate in both Slovak and English, the app can use the Slovak model for
Slovak and your selected model (for example Parakeet Ultra) for English.

1. In **Model Options**, download **Parakeet TDT V3 Slovak** or **TinyASR
   Slovak**. Keep your usual English model selected.
2. Turn on **Pick the model by language** (in Model Options, above the model
   list). The switch is greyed out until a Slovak model is downloaded.
   If you have both, choose one under **Slovak model for SK**.
3. Start dictation. An **SK | EN** button appears under the model name:
   - **SK** uses your Slovak model. English cleanup (S1) is skipped.
   - **EN** uses your selected model. English cleanup runs if you turned it on.
4. Tap SK or EN before you speak, or while you speak when both sides use a
   Parakeet TDT or TinyASR model. What you said before the tap keeps its language.
   The model name under the waveform changes to the model that will be used. Your
   choice is remembered for when the app cannot tell the language itself.

**The button sets itself from your text.** When the voice keyboard opens, it
looks at the last words before the cursor. If they are clearly Slovak or
English, SK or EN is chosen. The nearest four words count first, so it follows
you when you change language. Slovak typed without accents works too, but short
text is then less certain. If the text is empty or unclear, your last tap is
used. A tap on SK or EN always wins for the current dictation. The words are
only looked at on the phone, and are not saved or logged. Private fields, such
as passwords, are not checked. The popup used by other apps cannot see the text,
so it uses your last tap.

It only knows Slovak and English. Text in a similar language, such as Czech, may
be taken for Slovak.

Only one model is kept in memory. The first dictation after switching between
SK and EN takes a few seconds longer because the other model has to load.
Dictating again in the same language within the keep-warm time (5 minutes by
default) does not reload it. If you switch while speaking, what you said before
the tap is transcribed by the model that was active then, and only the rest goes
to the other model, so nothing is lost. The split is placed at the last short
pause before the tap. The app then loads the other model right away; if you
press Stop before it is ready, the text appears once loading finishes.

The setting does not change your selected model. If you delete the Slovak model,
the button disappears and dictation uses your selected model. With a model that
shows live text (for example ASR4ALL), the button is dimmed and cannot be
changed once recording has started. If your selected model is not downloaded,
EN cannot be chosen.

The app also tries to read the keyboard's language when dictation starts and
sets the button from it when it finds Slovak or English. FUTO Keyboard does not
share its current language with other apps, so with FUTO Keyboard the text before
the cursor or your last choice decides. To check what your keyboard shares, open
**Settings > Support > Diagnostics** after a dictation and read
**Last keyboard language check**.

## Keyboard dictation screen

These options are in **Model Options**. Both work with the offline Parakeet
models (TDT V3, Orukeet, Ultra and the Slovak model). TinyASR always shows live
text, so it needs only the second one:

- **Live text at pauses** shows text at each pause while you speak. If
  everything is already shown when you press Stop, the keyboard closes at once.
- **Editing buttons while dictating** adds buttons to delete a character or a
  word, type a period or a space, make the last capital letter small, and an
  ABC button for letter keys. Dictation keeps running while you edit, and it
  also continues at the new cursor if you move the cursor or edit the field.

**Stop dictation when leaving the text field** is in **Recording options**.
It applies to the keyboard only. When on, tapping outside the text field, sending
your message, going to another text field, switching apps or locking the screen
stops dictation and keeps the live text already shown; there is no final
transcription pass, so with a model without live text nothing is inserted. It
then switches back to your previous keyboard, as a finished dictation does, so
the next text field does not start dictation.

Tapping inside the text does not stop dictation, so you can tap a word, correct
it with the editing buttons and go on speaking. Wait until your last words are
shown before you tap, because words that are not shown yet go in at the new
place. After a tap or an edit, silence does not stop the recording for up to 20
seconds, whether this setting is on or off.

Android does not tell the keyboard where you tapped, so the app waits about a
second for a sign from the text field, such as a moved cursor. Without one,
dictation stops. Slow scrolling inside a long text can therefore stop it too, and
while a word is selected a tap outside does not. A sent message is also
recognized by the emptied text field, so emptying the whole field yourself stops
dictation. After Stop, wait for the text before you send, because text that is
not shown yet can be lost.
Off by default.

The [model guide](model-guide.md#live-text-at-pauses) describes both in detail,
together with **Retranscribe the whole recording at the end**, **Keep two
models loaded** and **Latin letters only**.

## Voice commands

Open **Voice commands** in Settings to say punctuation and line breaks, such
as "comma", "period", "question mark" or "new line", in English or in Slovak
(with SK | EN set to SK). **Delete commands** adds "delete that" and "undo
dictation". Commands work only in the keyboard. Formatting adapts to the field:
new lines go only into multi-line fields, and email, web address, number and
phone fields get no commands. Audio history keeps the words as spoken. See the
[voice command spec](specs/voice-commands-field-formatting.md) for the full
phrase table.

Each language has a table with the built-in phrases on the left. Type your own
phrase on the right to replace one, for example "koma" instead of "comma", or
several separated by commas ("koma, comma") to keep both. An empty field keeps
the built-in phrase. Below each table, **Your own mappings** has three slots for
a phrase and the text it types, for example "smiley" → ":)". A single
punctuation mark such as ";" attaches to the word before it. Pick words your
model recognizes reliably and that you would not otherwise dictate; say
"literal" ("doslova" in Slovak) before one to type it instead. Mapped text is
inserted exactly as you typed it, whatever the field's capitalization. A period,
comma or question mark after mapped words stays; after a symbol or emoticon it is
dropped. Like the commands, mappings do not work in email, web address, number,
phone, date or password fields. To fix misheard
ordinary words, use **Personal vocabulary**.

## Theme

**Settings > Theme > Custom colors** lets you pick one of 16 accent colors and a
brightness: follow system, light, dark, or black (AMOLED). Changes apply at once.

## Personal dictionary and cleanup

Use **Personal Dictionary** for predictable corrections, such as `heard phrase => preferred phrase`. Bulk paste and UTF-8 imports up to 1 MiB let you preview additions, skip duplicates, and fix invalid mappings. These are text corrections; they do not train Orukeet or supply it with recognition hints. The optional [Arabic transliteration example](examples/arabic-transliteration.txt) is an editable starting point, not enabled automatically.

With a TinyASR model, turn on **Use nearby text to recognise names** on the same page to let the voice keyboard read the text around the cursor when you start dictating, so that names in it are spelled the same way. It is off by default, the text stays on the phone and is not saved, and password and private fields are never read. See the [model guide](model-guide.md#tinyasr).

Turn on **Share words with FUTO Keyboard** on the same page to use Android's personal dictionary, the list FUTO Keyboard also reads and edits. A word added or deleted in one app changes in the other. Voice Input must be an enabled keyboard, because Android gives only enabled keyboards access. Dictation takes the capitals from shared words (`futo` becomes `FUTO`, `open ai` becomes `OpenAI`) but does not replace similar-sounding words; use a `heard => preferred` entry for those. Your own entries win over shared words. Shared words of one or two letters are ignored, and a name that is also a common word, such as `Will`, gets its capital everywhere; add the lowercase spelling to the shared list too to stop that.

### Suggestions while you dictate

With **Share words with FUTO Keyboard** and **Editing buttons while dictating** both on, the voice keyboard shows a row of words in place of the waveform and its message, once the first words are in the field. Tap a word to replace the last one; swipe the row sideways for more. Dictation goes on.

The row belongs to the last word before the cursor. Tap inside a word, or select it, to get suggestions for that one; a few apps do not tell keyboards where the cursor is, and there only the last word can be replaced. The suggestions are, in this order:

- words from the shared list that look like the last one to three words (`Sorbinek` or `zor binek` for `Zorbinek`);
- common Slovak or English words that are spelled or sound alike, or start with what you typed on the letter keys, with accents added (`vyskusat` gives `vyskúšať`);
- the same word with a capital or small first letter.

The word lists are part of the app and work offline.

### Save a word

- **Any word:** select it in the text and choose **Add to dictionary** in the menu that appears, next to Copy and Paste; it may be behind the three dots. This also works outside dictation and with short names of several words. Some apps do not show entries of other apps in this menu.
- **A word in none of the lists** is also the first one in the row, with a `+`. Tap it to save it. Tap again to undo, as long as you are in the same dictation.

Both need Voice Input to be an enabled keyboard. A word is saved exactly as shown. If it only has a capital because it starts a sentence, change it to the small-letter version first, then save it; otherwise dictation writes it with a capital everywhere. Private fields show no suggestions. Warnings, such as recording ending soon, appear below the words.

Enable **S1-mini by Superwhisper** under **Transcript Cleanup** for local English rewriting after Stop. It is off by default. Choose style, structure, context, and how long to keep the model warm. If cleanup times out or fails, the app keeps the raw transcript. Final dictionary corrections run after cleanup.

Known non-English input bypasses cleanup. For recognizers that cannot report a language, enabled cleanup assumes English; turn it off for non-English dictation on those paths.

The first cleanup run benchmarks CPU configurations and experimental OpenCL. Auto chooses OpenCL only when its output passes validation and it is at least 15% faster than the best CPU result. Runtime controls and content-free S1 diagnostics are available in settings.

## Audio history and recovery

Open **Audio history** to find recordings by transcript preview, view and copy full text, or retranscribe with the current model, language, dictionary, and cleanup settings. Keep the history screen open while retranscription runs.

Each recording has direct Play, Retranscribe, Copy text, and Delete controls. Play turns into Stop while the recording plays. **Show full transcript** appears when the preview is cut off; Copy text always copies the complete saved transcript.

Recording backups are on by default with 24-hour retention, adjustable from 1 to 720 hours. Saved audio includes canceled and failed attempts so it can be recovered. When a dictation ends without Stop, for example because you sent the message, the live text shown so far is saved with the recording. Storage failures show a warning without blocking ordinary dictation. Audio uses about 1.9 MB per minute in private storage excluded from Android backup.

Delete individual entries or confirm **Clear history** to remove inactive recordings and transcripts. Active recordings and retranscriptions are protected. Turning backups off stops new saves; shortening retention removes older entries. Uninstalling the app or clearing its data removes recordings.

Expiry is checked during app use and by a periodic Android job. Android may delay background deletion while the app or device is stopped.

## Popup and recording UI

The recognition UI shows the selected model and a scrolling waveform driven directly by microphone amplitude. Under **Advanced**, enable **Unobtrusive recognizer popup (beta)** to move the speech-recognition activity near the bottom and remove background dimming. It does not change the voice keyboard layout or recognition engine. Leaving the popup (Home, screen lock, another app) finishes the dictation and returns the text; Back cancels it.

The voice keyboard uses a compact bar waveform beside finish and cancel controls.
It hides provisional text while recording. The separate recognition activity
keeps its larger layout and transcript preview. Prompts scroll when space is short.

<img src="screenshots/v1.4.7/recording-panel.png" alt="Compact recording panel with an audio-driven waveform and finish/cancel controls" width="540">

This Android emulator UI fixture illustrates the panel, not an actual dictation.

### Transcript Cleanup layout

Open **Transcript Cleanup** for the **AI rewrite** card. AI rewrite uses
optional S1-mini and can change wording. The expandable explanations show what
it does. For ASR4ALL, built-in PCEC already formats text, so S1-mini is skipped
while its preference is preserved for other models.

<img src="screenshots/v1.4.7/cleanup-rewrite.png" alt="AI rewrite download and preferences" width="280">

Captured from the release interface in the Android emulator.

## Diagnostics and privacy

Open **Settings → Support → Diagnostics → Export bug report**, add optional notes, review the summary, and share the ZIP yourself. For intermittent issues, enable detailed mode before reproducing the problem; it stops automatically after 30 minutes.

Standard diagnostics stay local and are on by default, with an off switch and a Clear action. They cover recording, model loading, recognition, cleanup, delivery, downloads, managed failures, and available Android process-exit reasons. Retained standard evidence, including prepared reports, is bounded to seven days and 10 MB.

Standard reports exclude audio, dictated text, personal vocabulary, clipboard or surrounding text, receiving-app names, raw Logcat, URLs, and exception messages. Notes you type into a report are included as entered. Transcript-inclusive exports are separate and require explicit consent. Nothing uploads automatically.

Crash evidence is best effort, and delivery records cannot prove how another app displayed the text. Diagnostics recording and sharing still need a device smoke test. See [the diagnostics guide](diagnostics.md) for archive contents, retention details, and verification.

For model measurements on your phone, use [Model comparison](model-comparison.md).
The [phone dictation test](phone-performance-test.md) also covers ordinary
microphone dictation, cold/warm trials and diagnostic export.

An [initial S25 Ultra diagnostic baseline](research/phone-diagnostics-baseline-2026-09-25.md) contains 27 completed Orukeet dictations on 1.4.3. The median wait from Stop to result-ready was **0.85 seconds**, ranging from **0.59 to 2.32 seconds** for recordings of 2.88 to 47.88 seconds. These are ordinary-use observations, with no controlled cold/warm split or accuracy assessment.
