# TinyASR: what testing showed

Findings from adding TinyASR to this fork (versions 1.9.0 and 1.10.0), measured on 2027-01-01 on one
phone. How to use the models is in the [model guide](../model-guide.md#tinyasr); the design and the
full log are in the [integration plan](../plans/tinyasr-integration.md).

## How it was tested

- 60 public test clips per language (FLEURS, Slovak and English). Only the section on a second pass also uses
  the user's own recordings, with their permission; they stayed on the phone.
- "Word errors" is the word error rate: wrong, missing and added words as a share of the words spoken.
- "Whole" means that a clip was transcribed in one piece. "Live" means text while speaking, as in the app.
- The samples are small. In the name tables, one or two words can decide a row.

## Accuracy

Whole clips, the same 30 clips per language for both models:

| | TinyASR | Parakeet |
|---|---|---|
| Slovak | **5.1 %** | 9.0 % (Parakeet TDT V3 Slovak) |
| English | 6.3 % | **4.7 %** (Parakeet Ultra) |

TinyASR is the better choice here for Slovak, Parakeet Ultra for English. Live, with a list of names and
on all 60 clips, TinyASR made 5.3 % word errors in Slovak and 6.4 % in English.

## Speed and memory

- Two threads are enough: 24 times faster than real time in Slovak and 39 times in English.
- Live, in its economical mode, it works for about 20 % of the speaking time.
- The first text appears after about 2 seconds. After Stop, the final text took 0.1 to 0.5 seconds.
- It needs 110 to 131 MB of memory and loads in about 0.3 seconds.
- The phone's small cores are too slow for it, so it runs on the faster ones.

## A second pass for the final text (after 1.10.0)

Live text has to be decided at once, so TinyASR often ended a sentence where the speaker only paused. Now every finished
sentence is also recognized a second time with its full context, and after Stop that text replaces the live text.

| | Word errors, live only / second pass | Full stops in the wrong place |
|---|---|---|
| User's Slovak, 8 recordings, 247 words | 3.6 / **3.2 %** | 14 / **5** |
| User's English, 11 recordings, 206 words | 1.9 / **1.0 %** | 7 / **5** |
| Public clips, Slovak, 60 | 5.3 / **4.6 %** | 4 / 3 |
| Public clips, English, 60 | 6.4 / **6.1 %** | 3 / 2 |

- The correct texts for the user's recordings were written from the transcripts and not by listening, so an error that
  every version made is not counted there. The comparison between the two columns is the useful part.
- The second pass can skip speech: in 2 of 16 further recordings, most with mixed languages, it lost 2 and 4 words.
  So the live text is kept when the second text is more than one word or 10 % shorter. In the recordings of the table
  it never was. A single lost word can still go unnoticed.
- It costs processor time: 18.5 instead of 16.0 % of the speaking time in Slovak, 22.9 instead of 17.7 % in English.
- The final text takes longer when you stop right at the end of a long sentence, which then has to be recognized again.
  The user's recordings took 0.13 to 0.31 seconds, once 1.1 (live only: 0.10 to 0.24). Public clips, mostly one long
  sentence each, on a busy phone: typically 1.0 instead of 0.3 seconds in Slovak and 0.4 instead of 0.2 in English, at
  most 1.5.
- Quiet recordings (-34 to -57 dB) were read as well as copies made 10 to 20 dB louder, so the level is not changed.

## Names from the dictionaries

The app gives TinyASR a list of names to expect. Live, 60 clips per language, with the names that occur in them:

| | Names right without the list | With the list |
|---|---|---|
| Slovak | 22 of 36 | 28 of 36 |
| English | 71 of 81 | 77 of 81 |

- The strength of the hint matters. At 1.3, which the app uses, no wrong names were added. At 3.0 more names
  were right, but 2 wrong ones were added in Slovak and 10 in English (9 more than without a list).
- A list of 40 names that nobody said added nothing, even at 2.0.

## Names from nearby text (new in 1.10.0)

The app's own name finder read about 1,000 characters of the clips' texts. Its names were then used for all
60 clips of the language, whole, at strength 1.3. Two lists per language:

| List | Names right, without / with | Wrongly added, without / with | Word errors, without / with |
|---|---|---|---|
| Slovak, 6 names | 2 / 5 of 7 | 0 / 0 | 5.3 / 5.1 % |
| Slovak, 8 names | 5 / 7 of 8 | 0 / 2 | 5.3 / 5.2 % |
| English, 13 names | 12 / 12 of 13 | 1 / 1 | 6.3 / 6.5 % |
| English, 12 names | 9 / 9 of 12 | 0 / 0 | 6.3 / 6.7 % |

- **Slovak names gained most.** "kasablanka" became "Casablanca", "scottarbebus" became "Scotturb Bus" and
  "taipit maf" became "Taipei IT Month".
- **Endings carry over.** The text had "Hongkongu", so "Hongkong" was written as "Hongkongu" twice. In another
  clip "Hongkongu" came out as "Hongkongmu".
- **Well-known English names gained nothing.** They were mostly right already.
- **English got slightly worse**, by a few words. Most of these changes were the same with both lists, for
  example "the US" became "the U S", so they seem to come from using a list at all, not from certain names.
- **Mistakes can repeat.** A name that is misspelled in the text is given to the model with that spelling.
  This follows from the design and was not measured.

Because of this the setting is off by default. It is most useful for unusual names, above all in Slovak.

Tested again with the second pass, all 60 clips per language:

- The names came out as in the table above, so the result also holds for dictation with live text.
- With "Hongkong" instead of "Hongkongu" in the list nothing was wrongly added, but one name fewer was right (6 of 8).
  With both forms 7 of 8 were right and nothing was wrongly added. This is one word only, and the app has no reliable
  way to find the basic form of a Slovak name, so it was not built in.
- Without the well-known names English had 2 to 3 fewer wrong words (6.3 instead of 6.5 %, and 6.5 instead of 6.7 %),
  and no more or fewer names right. Too little for a list of well-known names in the app.
- Weaker hints (0.7 and 1.0 instead of 1.3) did not help: English did not improve, and at 0.7 fewer Slovak names were right.

Choices that follow from testing and review:

- Unknown words in small letters are not used: they are more often typing mistakes or words without accents.
- A word that is also written in small letters is left out, except as part of a longer name ("Marek Malý").
  So "NATO" is skipped, because "nato" is a Slovak word.
- The text is read in the background, so that a slow app cannot delay the recording. An answer that takes
  longer than half a second is ignored, because it could already contain dictated text.
- Apps may send more text than they were asked for, so the app cuts it to the limit itself.

## Editing while TinyASR is listening

TinyASR always reports the whole text and may still change it, so after an edit the app must find where the new
text starts. 1,386 possible moments for an edit were tried:

| Way of finding the place | A word repeated or lost |
|---|---|
| Word times from the library | 44 to 59 % (short clips only) |
| Last 6 words, near the same word count (used) | 1.4 % (Slovak 0.3 %, English 2.6 %) |

- Word times move by up to a second when the library hears more audio, so alone they are of no use.
- The full stop at the end of live text was wrong in 788 of 1,036 cases, so the app hides it while you speak.
- Pause briefly before an edit, and when you tap SK or EN: a word spoken right across the tap can be split.

## Not tested

- Noisy places and other phones.
- The instrumentation tests were compiled but not run on a device.
