#!/usr/bin/env python3
"""Builds the keyboard's word lists (assets/dict) from open sources.

  uz (kirill) : github.com/kaharjan/uzb-frequent-words (GPL-3.0) - frequency rank
  uz (lotin)  : the same list transliterated + github.com/elmurod1202/Uzbek-Corpus-Sample
                (CC BY 4.0) for word counts and word pairs (next-word suggestions)
  tg          : github.com/timarkh/uniparser-grammar-tajik wordlists (MIT)
  ru, en      : github.com/hermitdave/FrequencyWords 2018 (CC BY-SA 4.0)

usage: build-dicts.py SRC_DIR OUT_DIR
  SRC_DIR holds the clones: uzb-frequent-words, Uzbek-Corpus-Sample,
  uniparser-grammar-tajik, FrequencyWords
"""
import collections, os, re, sys

src, out = sys.argv[1], sys.argv[2]
os.makedirs(out, exist_ok=True)
N = 40000

OKINA, TUTUQ = "\u02bb", "\u02bc"

def write_words(name, scored):
    best = {}
    for w, s in scored:
        if w and (w not in best or best[w] < s):
            best[w] = s
    items = sorted(best.items(), key=lambda x: -x[1])[:N]
    top = items[0][1] if items else 1
    with open(os.path.join(out, name + ".words"), "w", encoding="utf-8") as f:
        for w, s in items:
            # 1..1000000 on a log-ish scale is plenty for ranking
            f.write(f"{w}\t{max(1, int(1_000_000 * s / top))}\n")
    print(name, len(items))

def uz_apostrophes(w):
    w = re.sub(r"([oOgG])['\u2018\u2019`\u02bb\u02bc]", lambda m: m.group(1) + OKINA, w)
    return re.sub(r"['\u2018\u2019`\u02bc]", TUTUQ, w)

CY = {"а":"a","б":"b","в":"v","г":"g","д":"d","ё":"yo","ж":"j","з":"z","и":"i","й":"y",
      "к":"k","л":"l","м":"m","н":"n","о":"o","п":"p","р":"r","с":"s","т":"t","у":"u",
      "ф":"f","х":"x","ч":"ch","ш":"sh","ъ":TUTUQ,"ь":"","э":"e","ю":"yu","я":"ya",
      "ў":"o"+OKINA,"қ":"q","ғ":"g"+OKINA,"ҳ":"h"}
VOW = set("аеёиоуэюяўъь")

def cyr2lat(w):
    o = []
    for i, ch in enumerate(w):
        if ch == "е":
            o.append("ye" if i == 0 or w[i-1] in VOW else "e")
        elif ch == "ц":
            o.append("s" if i == 0 else "ts")
        elif ch in CY:
            o.append(CY[ch])
        else:
            return None
    return "".join(o)

# --- Uzbek ---
CYR_UZ = re.compile(r"^[абвгдеёжзийклмнопрстуфхцчшъьэюяўқғҳ]+(-[абвгдеёжзийклмнопрстуфхцчшъьэюяўқғҳ]+)?$")
ranked = []
with open(os.path.join(src, "uzb-frequent-words/frequent_words_list.txt"), encoding="utf-8") as f:
    for i, line in enumerate(f):
        w = line.strip().lower()
        if CYR_UZ.match(w) and len(w) > 0:
            ranked.append((w, 1_000_000 / (i + 20)))
write_words("UZ_CYRL", ranked[: N * 2])

LAT_UZ = re.compile(r"^[a-z\u02bb\u02bc]+$")
lat = collections.Counter()
for w, s in ranked[: N * 3]:
    l = cyr2lat(w)
    if l and LAT_UZ.match(l):
        lat[l] += s

# The corpus is mostly translated Tatoeba sentences: drop their stock names.
TATOEBA_NAMES = {"tom", "meri", "tomning", "tomga", "tomni", "meriga", "merining", "jon"}
bigrams = collections.Counter()
corpus_counts = collections.Counter()
TOK = re.compile(r"[a-z\u02bb\u02bc]+|[.!?]")
with open(os.path.join(src, "Uzbek-Corpus-Sample/uzbek_corpus.txt"), encoding="utf-8") as f:
    for line in f:
        prev = "<s>"
        for t in TOK.findall(uz_apostrophes(line.lower())):
            if t in ".!?":
                prev = "<s>"
                continue
            t = t.strip(TUTUQ)
            if not t or t in TATOEBA_NAMES:
                continue
            corpus_counts[t] += 1
            bigrams[(prev, t)] += 1
            prev = t
total = sum(corpus_counts.values()) or 1
for w, c in corpus_counts.items():
    lat[w] += 1_000_000 * c / total * 12  # corpus counts weigh in too
write_words("UZ_LATN", lat.items())

kept = [(a, b, c) for (a, b), c in bigrams.items() if c >= 2]
kept.sort(key=lambda x: -x[2])
with open(os.path.join(out, "UZ_LATN.pairs"), "w", encoding="utf-8") as f:
    for a, b, c in kept[:120000]:
        f.write(f"{a}\t{b}\t{c}\n")
print("UZ_LATN pairs", min(len(kept), 120000))

# --- Tajik ---
CYR_TG = re.compile(r"^[абвгғдеёжзиӣйкқлмнопрстуӯфхҳчҷшъэюя]+(-[абвгғдеёжзиӣйкқлмнопрстуӯфхҳчҷшъэюя]+)?$")
tg = []
with open(os.path.join(src, "uniparser-grammar-tajik/wordlists/wordlist.csv"), encoding="utf-8-sig") as f:
    for line in f:
        p = line.rstrip("\n").split("\t")
        if len(p) >= 2 and p[1].strip().isdigit():
            w = p[0].strip().lower()
            if CYR_TG.match(w):
                tg.append((w, int(p[1])))
write_words("TG", tg)

# --- Russian, English ---
def fw(lang, pattern):
    r = []
    with open(os.path.join(src, f"FrequencyWords/content/2018/{lang}/{lang}_50k.txt"), encoding="utf-8") as f:
        for line in f:
            p = line.split()
            if len(p) == 2 and re.match(pattern, p[0]):
                r.append((p[0].lower(), int(p[1])))
    return r

write_words("RU", fw("ru", r"^[а-яё]+(-[а-яё]+)?$"))
write_words("EN", fw("en", r"^[a-z]+('[a-z]+)?$"))
