#!/usr/bin/env python3
"""Build the complete CET catalogue and exact offline speech plans."""
from __future__ import annotations

import argparse
import csv
import gzip
import json
import re
import unicodedata
from collections import defaultdict
from pathlib import Path


POS_NAMES = {
    "n": "名词", "v": "动词", "vt": "及物动词", "vi": "不及物动词",
    "adj": "形容词", "adv": "副词", "prep": "介词", "conj": "连词",
    "pron": "代词", "num": "数词", "art": "冠词", "int": "感叹词",
    "aux": "助动词", "abbr": "缩写", "det": "限定词",
}


def word_id(text: str) -> str:
    base = unicodedata.normalize("NFKD", text).encode("ascii", "ignore").decode().lower()
    return re.sub(r"[^a-z0-9]+", "-", base).strip("-") or "word"


def clean_phonetic(value: str) -> str:
    value = value.split(";", 1)[0].strip().strip("/")
    value = value.replace("ә", "ə").replace("ɡ", "g")
    return f"/{value}/" if value else ""


def clean_meaning(value: str) -> str:
    value = re.sub(r"\[[^\]]{1,8}\]", "", value)
    value = value.replace(",", "，").replace(";", "；")
    value = re.sub(r"\s+", " ", value).strip(" ；，")
    return value[:96]


def definitions(row: dict[str, str] | None, fallback: str) -> list[dict[str, str]]:
    source = (row or {}).get("translation", "")
    result: list[dict[str, str]] = []
    for line in source.splitlines():
        line = line.strip()
        if not line:
            continue
        match = re.match(r"^([a-z]+)\.\s*(.*)$", line, re.I)
        pos, meaning = (match.group(1).lower(), match.group(2)) if match else ("", line)
        meaning = clean_meaning(meaning)
        if meaning and meaning not in {x["meaning"] for x in result}:
            result.append({"pos": POS_NAMES.get(pos, "释义"), "meaning": meaning})
        if len(result) == 4:
            break
    if not result:
        for meaning in re.split(r"[、；]", fallback):
            meaning = clean_meaning(meaning)
            if meaning:
                result.append({"pos": "释义", "meaning": meaning})
            if len(result) == 3:
                break
    return result or [{"pos": "释义", "meaning": "词义待核对"}]


def phonemes(pipeline, text: str, voice: str) -> list[str]:
    try:
        rows = [item.phonemes.strip() for item in pipeline(text, voice=voice) if item.phonemes.strip()]
    except (IndexError, ValueError):
        # A few dictionary glosses contain unusual mixed-script clusters that
        # trigger a tone-sandhi edge case.  Preserve the spoken Chinese by
        # retrying phrase by phrase, then character by character only for the
        # failing phrase.  This avoids dropping the whole definition.
        rows = []
        pieces = re.findall(r"[\u3400-\u9fff]+|[A-Za-z]+|[0-9]+", text)
        for piece in pieces:
            try:
                rows.extend(item.phonemes.strip() for item in pipeline(piece, voice=voice) if item.phonemes.strip())
            except (IndexError, ValueError):
                for char in piece:
                    try:
                        rows.extend(item.phonemes.strip() for item in pipeline(char, voice=voice) if item.phonemes.strip())
                    except (IndexError, ValueError):
                        continue
    if not rows:
        raise ValueError(f"No phonemes for {text!r}")
    return rows


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--official", type=Path, required=True)
    parser.add_argument("--dictionary", type=Path, required=True)
    parser.add_argument("--original", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()

    official_doc = json.loads(args.official.read_text(encoding="utf-8"))
    official = official_doc["四六级词汇词频排序表"]
    if len(official) != 5278 or sum(row.get("六级") == "★" for row in official) != 1253:
        raise SystemExit("Unexpected official CET source count")

    dictionary: dict[str, dict[str, str]] = {}
    with args.dictionary.open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            key = unicodedata.normalize("NFKC", row.get("word", "")).casefold()
            if key and key not in dictionary:
                dictionary[key] = row

    original = json.loads(gzip.decompress(args.original.read_bytes()))
    original_by_word = {row["word"].casefold(): row for row in original}
    official_words = {row["单词"].casefold() for row in official}
    ids: defaultdict[str, int] = defaultdict(int)
    entries: list[dict] = []

    def append(word: str, levels: list[str], source: dict | None, fallback: str, base: dict | None = None) -> None:
        root = word_id(word)
        ids[root] += 1
        ident = root if ids[root] == 1 else f"{root}-{ids[root]}"
        ecdict = dictionary.get(unicodedata.normalize("NFKC", word).casefold())
        defs = definitions(ecdict, fallback)
        phonetic = clean_phonetic((ecdict or {}).get("phonetic", ""))
        if not phonetic and base:
            phonetic = base.get("phonetic", "")
        entries.append({
            "id": ident,
            "word": word,
            "phonetic": phonetic,
            "category": levels[0],
            "levels": levels,
            "definitions": defs,
            "quotes": [],
            "sourceRank": source.get("序号", 999999) if source else 999999,
        })

    for row in official:
        word = row["单词"].strip()
        levels = ["cet6"] if row.get("六级") == "★" else ["cet4"]
        base = original_by_word.get(word.casefold())
        if base:
            levels.append("gaokao")
        append(word, levels, row, row.get("释义", ""), base)

    for key, base in original_by_word.items():
        if key not in official_words:
            fallback = "；".join(d.get("meaning", "") for d in base.get("definitions", []))
            append(base["word"], ["gaokao"], None, fallback, base)

    counts = {level: sum(level in row["levels"] for row in entries) for level in ("gaokao", "cet4", "cet6")}
    if counts["cet4"] != 4025 or counts["cet6"] != 1253 or counts["gaokao"] != 502:
        raise SystemExit(f"Unexpected level counts: {counts}")
    if len({row["id"] for row in entries}) != len(entries):
        raise SystemExit("Duplicate stable IDs")

    # Phonemization runs once. Rendering jobs reuse this exact plan.
    from kokoro import KPipeline
    us = KPipeline(lang_code="a", repo_id="hexgrad/Kokoro-82M", model=False)
    uk = KPipeline(lang_code="b", repo_id="hexgrad/Kokoro-82M", model=False)
    zh = KPipeline(lang_code="z", repo_id="hexgrad/Kokoro-82M-v1.1-zh", model=False)
    letters_us = dict(zip("abcdefghijklmnopqrstuvwxyz", "A|bi|si|di|i|ɛf|ʤi|Aʧ|I|ʤA|kA|ɛl|ɛm|ɛn|O|pi|kju|ɑɹ|ɛs|ti|ju|vi|dˈʌbəl ju|ɛks|wI|zi".split("|")))
    letters_uk = {**letters_us, "r": "ɑː", "z": "zɛd"}
    plans: dict[str, dict] = {}
    manifest = []
    for index, row in enumerate(entries, 1):
        ident, word = row["id"], row["word"]
        speakable = re.sub(r"\s+", " ", word.replace("/", " ")).strip()
        meaning = "。".join(
            f"{d['pos']}，{d['meaning']}" if d["pos"] != "释义" else d["meaning"]
            for d in row["definitions"]
        ) + "。"
        routes = {
            "usWord": f"audio/en-us/{ident}/word.mp3",
            "usSpell": f"audio/en-us/{ident}/spelling.mp3",
            "ukWord": f"audio/en-uk/{ident}/word.mp3",
            "ukSpell": f"audio/en-uk/{ident}/spelling.mp3",
            "meaning": f"audio/zh/{ident}/meaning.mp3",
        }
        us_phones = phonemes(us, speakable, "af_heart")
        uk_phones = phonemes(uk, speakable, "bf_emma")
        plans[routes["usWord"]] = {"sid": 16, "phones": us_phones, "spelling": False}
        plans[routes["ukWord"]] = {"sid": 26, "phones": uk_phones, "spelling": False}
        if not row["phonetic"]:
            row["phonetic"] = "/" + " ".join(us_phones).strip(" .") + "/"
        spelling = [c for c in unicodedata.normalize("NFKD", word).lower() if c in letters_us]
        if not spelling:
            raise SystemExit(f"No spelling letters: {word}")
        plans[routes["usSpell"]] = {"sid": 16, "phones": [letters_us[c] + "." for c in spelling], "spelling": True}
        plans[routes["ukSpell"]] = {"sid": 26, "phones": [letters_uk[c] + "." for c in spelling], "spelling": True}
        plans[routes["meaning"]] = {"sid": 3, "phones": phonemes(zh, meaning, "zf_001"), "spelling": False}
        manifest.append({
            "wordId": ident,
            "word": word,
            "us": {"word": routes["usWord"], "spelling": routes["usSpell"]},
            "uk": {"word": routes["ukWord"], "spelling": routes["ukSpell"]},
            "zh": {"definitions": routes["meaning"]},
            "examples": [],
        })
        if index % 250 == 0:
            print(f"Phonemized {index}/{len(entries)}", flush=True)

    args.output.mkdir(parents=True, exist_ok=True)
    (args.output / "data").mkdir(exist_ok=True)
    (args.output / "offline_voice").mkdir(exist_ok=True)
    (args.output / "data/words.json").write_text(json.dumps(entries, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (args.output / "audio_manifest.json").write_text(json.dumps({"schemaVersion": 2, "status": "complete-cet", "items": manifest}, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (args.output / "offline_voice/plans.json").write_text(json.dumps({"schemaVersion": 2, "entries": plans}, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    (args.output / "catalogue_report.json").write_text(json.dumps({"entries": len(entries), "counts": counts, "dictionaryMatches": sum(unicodedata.normalize("NFKC", row["word"]).casefold() in dictionary for row in entries)}, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({"entries": len(entries), "counts": counts, "plans": len(plans)}, ensure_ascii=False))


if __name__ == "__main__":
    main()
