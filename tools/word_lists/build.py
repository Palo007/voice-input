#!/usr/bin/env python3
"""Makes the word lists of the suggestion bar: app/src/main/assets/words/{sk,en}.txt.

One word per line, the most common first; the line number is the only frequency information kept.

  curl -LO https://codeberg.org/Helium314/aosp-dictionaries/raw/branch/main/wordlists/main_sk.combined
  python3 build.py main_sk.combined en_wordlist.combined.gz ../../app/src/main/assets/words

en_wordlist.combined.gz is in the "dictionaries" folder of FUTO Keyboard and of AOSP's LatinIME.
Sources and licences: app/src/main/assets/WORD-LISTS-NOTICES.txt
"""
import gzip
import re
import sys

SIZES = {"sk": 150_000, "en": 90_000}
# A spelling this many times rarer than the same word with other capitals is a typing mistake ("peter").
MISTAKE = 20
WORD = re.compile(r"^[^\W\d_]+(?:['-][^\W\d_]+)*$")


def read(path):
    with (gzip.open if path.endswith(".gz") else open)(path, "rt", encoding="utf-8") as lines:
        for line in lines:
            line = line.strip()
            if not line.startswith("word="):
                continue
            fields = dict(part.split("=", 1) for part in line.split(",") if "=" in part)
            if int(fields["f"]) > 0 and fields.get("not_a_word") != "true" and fields.get("possibly_offensive") != "true":
                yield fields["word"].replace("’", "'")


def select(words, size):
    first, chosen = {}, []
    for rank, word in enumerate(words, 1):
        # Single letters are kept only when common: "a", "I", "v".
        if not WORD.match(word) or (len(word) == 1 and rank > 500):
            continue
        best = first.setdefault(word.lower(), (rank, word))
        if best[1] != word:
            sentence_start = best[1].islower() and word == best[1].capitalize()
            if sentence_start or rank > best[0] * MISTAKE:
                continue
        chosen.append(word)
        if len(chosen) == size:
            break
    return list(dict.fromkeys(chosen))


# The Slovak source leaves out one-letter words; they are among the most common.
SHORT = {"sk": ["a", "v", "s", "z", "k", "o", "u", "i"], "en": []}


def main(slovak, english, target):
    for name, path in (("sk", slovak), ("en", english)):
        words = list(dict.fromkeys(SHORT[name] + select(read(path), SIZES[name])))[:SIZES[name]]
        with open(f"{target}/{name}.txt", "w", encoding="utf-8", newline="\n") as out:
            out.write("\n".join(words) + "\n")
        print(name, len(words))


if __name__ == "__main__":
    main(*sys.argv[1:])
