#!/usr/bin/env python3
"""
Build compact glide/typo lookup tables from rime-ice dictionaries and ifb_en_freq.tsv
for the iOS keyboard extension (RimeSharedData/glide/).

Matches Android GlideTyping.kt dictionary filtering, Flypy mapping, and prior scoring
formulas exactly so iOS avoids bundling/parsing the 17 MB raw base.dict.yaml at runtime.
"""
import math
import os
import sys
from pathlib import Path

FLYPY_FINALS = {
    "a": "a", "o": "o", "e": "e", "i": "i", "u": "u", "v": "v",
    "ai": "d", "ei": "w", "ui": "v", "ao": "c", "ou": "z", "iu": "q",
    "ie": "p", "ve": "t", "ue": "t", "er": "r", "an": "j", "en": "f",
    "in": "b", "un": "y", "vn": "y", "ang": "h", "eng": "g", "ing": "k",
    "ong": "s", "ia": "x", "ua": "x", "uo": "o", "iao": "n", "ian": "m",
    "uan": "r", "van": "r", "uai": "k", "iang": "l", "uang": "l", "iong": "s",
}

FLYPY_ZERO = {
    "a": "aa", "o": "oo", "e": "ee", "ai": "ai", "ei": "ei", "ao": "ao",
    "ou": "ou", "an": "an", "en": "en", "ang": "ah", "eng": "eg", "er": "er",
}

COMMON_EN = (
    "the of and to a in is it you that he was for on are with as i his they be at one have "
    "this from or had by not word but what some we can out other were all there when up use your how said an "
    "each she which do their time if will way about many then them write would like so these her long make "
    "thing see him two has look more day could go come did number sound no most people my over know water "
    "than call first who may down side been now find any new work part take get place made live where after "
    "back little only round man year came show every good me give our under name very through just form "
    "sentence great think say help low line differ turn cause much mean before move right boy old too same "
    "tell does set three want air well also play small end put home read hand port large spell add even land "
    "here must big high such follow act why ask men change went light kind off need house picture try us "
    "again animal point mother world near build self earth father hello thanks thank yes okay ok love happy "
    "sorry please really today tomorrow night morning going doing being got nice sure maybe "
    "translate google keyboard android message phone search friend school family"
).split(" ")

PRIOR_CAP = 14.5


def flypy(s: str):
    if s in FLYPY_ZERO:
        return FLYPY_ZERO[s]
    if not s:
        return None
    if s.startswith("zh"):
        ini, fin = "v", s[2:]
    elif s.startswith("ch"):
        ini, fin = "i", s[2:]
    elif s.startswith("sh"):
        ini, fin = "u", s[2:]
    elif s[0] in "bpmfdtnlgkhjqxrzcsyw":
        ini, fin = s[0], s[1:]
    else:
        return None
    mapped = FLYPY_FINALS.get(fin)
    return (ini + mapped) if mapped is not None else None


def rime_prior(weight: int, rank: int, is_single: bool) -> float:
    if is_single:
        return 12.8 - 0.80 * math.log(1.0 + rank / 35.0)
    base = math.log(float(max(weight, 1)) + 1.0)
    if weight > 500_000:
        base += 0.42 * math.log(1.0 + float(weight - 500_000) / 120.0)
    return min(base, PRIOR_CAP)


def iter_dict_yaml(path: Path):
    body = False
    with path.open("r", encoding="utf-8") as f:
        for raw in f:
            line = raw.rstrip("\r\n")
            if not body:
                if line.startswith("..."):
                    body = True
                continue
            if not line or line[0] == "#":
                continue
            yield line.split("\t")


def english_code(w: str) -> str:
    return "".join(c for c in w.lower() if "a" <= c <= "z")


def build_pinyin_tables(rime_data_dir: Path, out_dir: Path):
    singles = []
    for p in iter_dict_yaml(rime_data_dir / "cn_dicts" / "8105.dict.yaml"):
        if len(p) >= 3:
            try:
                w = int(p[2].strip())
            except ValueError:
                w = 0
            singles.append((w, p[0].strip(), [p[1].strip()]))

    words = []
    for p in iter_dict_yaml(rime_data_dir / "cn_dicts" / "base.dict.yaml"):
        if len(p) < 3:
            continue
        sy = p[1].split(" ")
        if not (2 <= len(sy) <= 4):
            continue
        try:
            w = int(p[2].strip())
        except ValueError:
            w = 0
        words.append((w, p[0].strip(), sy))

    singles.sort(key=lambda x: x[0], reverse=True)
    words.sort(key=lambda x: x[0], reverse=True)

    for double_pinyin, filename in ((False, "glide_pinyin.tsv"), (True, "glide_flypy.tsv")):
        best_prior = {}
        best_word = {}
        syllables = set()

        def add_entries(entries, limit: int, is_single: bool):
            for rank, (weight, word, syls) in enumerate(entries[:limit]):
                pr = rime_prior(weight, rank, is_single)
                if double_pinyin:
                    parts = []
                    ok = True
                    for s in syls:
                        fp = flypy(s)
                        if fp is None:
                            ok = False
                            break
                        syllables.add(fp)
                        parts.append(fp)
                    if not ok:
                        continue
                    code = "".join(parts)
                    if len(code) != len(syls) * 2:
                        continue
                else:
                    code = "".join(syls)
                    if not (2 <= len(code) <= 18):
                        continue
                    if any(not ("a" <= ch <= "z") for ch in code):
                        continue
                    for s in syls:
                        syllables.add(s)
                prev = best_prior.get(code)
                if prev is None or pr > prev:
                    best_prior[code] = pr
                    best_word[code] = word

        add_entries(singles, 4000, is_single=True)
        add_entries(words, 60000, is_single=False)

        # Sort by code so iOS Pinyin dict doesn't need a separate sortedCodes array or sort pass
        sorted_codes = sorted(best_prior.keys())
        out_path = out_dir / filename
        with out_path.open("w", encoding="utf-8", newline="\n") as out:
            out.write("#S\t" + ",".join(sorted(syllables)) + "\n")
            for c in sorted_codes:
                out.write(f"{c}\t{best_word[c]}\t{best_prior[c]:.4f}\n")
        print(f"Wrote {out_path.name}: {len(sorted_codes)} entries, {len(syllables)} syllables, {out_path.stat().st_size} bytes")


def build_english_table(rime_data_dir: Path, repo_root: Path, out_dir: Path):
    outputs = {}
    prior = {}
    has_freq = False

    freq_candidates = [
        rime_data_dir / "en_dicts" / "ifb_en_freq.tsv",
        repo_root / "ifboard" / "data" / "ifb_en_freq.tsv",
    ]
    freq_path = next((p for p in freq_candidates if p.is_file()), None)
    if freq_path is not None:
        with freq_path.open("r", encoding="utf-8") as f:
            for raw in f:
                line = raw.rstrip("\r\n")
                if not line or line[0] == "#":
                    continue
                tab = line.find("\t")
                if tab <= 0:
                    continue
                w = line[:tab]
                try:
                    freq_val = int(line[tab + 1:].strip())
                except ValueError:
                    continue
                code = english_code(w)
                if len(code) < 2:
                    continue
                pr = 5.5 + 9.0 * freq_val / 255.0
                old = prior.get(code)
                if old is None or pr > old:
                    prior[code] = pr
                    outputs[code] = w
        has_freq = True
    else:
        print("Warning: ifb_en_freq.tsv not found; falling back to common boost list", file=sys.stderr)

    rank = {}
    for i, w in enumerate(COMMON_EN):
        rank.setdefault(w, i)

    en_dict_path = rime_data_dir / "en_dicts" / "en.dict.yaml"
    if en_dict_path.is_file():
        for p in iter_dict_yaml(en_dict_path):
            w = p[0].strip()
            code = english_code(w)
            if len(code) < 2:
                continue
            if has_freq:
                if code not in prior:
                    outputs[code] = w
                    prior[code] = 5.0 - 0.10 * len(code)
            else:
                old = outputs.get(code)
                if old is None or (w == w.lower() and old != old.lower()):
                    outputs[code] = w

    sorted_codes = sorted(outputs.keys())
    out_path = out_dir / "glide_en.tsv"
    with out_path.open("w", encoding="utf-8", newline="\n") as out:
        for c in sorted_codes:
            pr = prior.get(c)
            if pr is None:
                r = rank.get(c)
                if r is not None:
                    pr = 13.0 - 3.5 * r / len(COMMON_EN)
                else:
                    pr = 8.5 - 0.12 * len(c)
            out.write(f"{c}\t{outputs[c]}\t{pr:.4f}\n")
    print(f"Wrote {out_path.name}: {len(sorted_codes)} entries, {out_path.stat().st_size} bytes")


def main():
    if len(sys.argv) != 3:
        print("Usage: build-glide-dicts.py <rime-data-dir> <output-glide-dir>", file=sys.stderr)
        sys.exit(2)
    rime_data_dir = Path(sys.argv[1]).resolve()
    out_dir = Path(sys.argv[2]).resolve()
    repo_root = Path(__file__).resolve().parent.parent.parent
    out_dir.mkdir(parents=True, exist_ok=True)
    build_pinyin_tables(rime_data_dir, out_dir)
    build_english_table(rime_data_dir, repo_root, out_dir)


if __name__ == "__main__":
    main()
