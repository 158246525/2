#!/usr/bin/env python3
"""Fail on incomplete content in an APK. Does not certify recordings or Android behavior."""
import argparse
import hashlib
import json
import re
from collections import Counter
from urllib.parse import urlsplit
from zipfile import ZipFile


STAGES = {
    "us": ("word", "spelling"),
    "uk": ("word", "spelling"),
    "zh": ("definitions",),
}
EXAMPLES = ("english", "englishUk", "chinese")
CATEGORIES = {"台词", "歌词", "哲学", "新知"}


def word_id(s):
    return re.sub(r"[^a-z0-9]+", "-", s.strip().lower())


def marks(s):
    parts = s.split("**")
    if len(parts) == 3 and parts[1].strip():
        return parts


def run(apk):
    with ZipFile(apk) as z:
        def data(path):
            return json.loads(z.read("assets/" + path))

        entries = data("audio_manifest.json")["items"]
        words = {word_id(w["word"]): w for w in data("data/words.json")}
        assets = {x.filename[7:]: x for x in z.infolist() if x.filename.startswith("assets/")}
        valid_assets = set()
        bad_assets = set()
        bad_rows = set()
        by_id = {}
        test_tones = {
            hashlib.sha256(z.read("assets/" + name)).digest()
            for name in assets if name.startswith("pauses/") and name.endswith(".mp3")
        }

        def check(path, label):
            if not isinstance(path, str) or re.fullmatch(r"audio/(en-us|en-uk|zh)/[a-z0-9-]+/[a-z0-9_]+[.]mp3", path) is None:
                bad_assets.add(label)
            elif path not in assets or assets[path].file_size < 512:
                bad_assets.add(path)
            elif path not in bad_assets and path not in valid_assets:
                if hashlib.sha256(z.read("assets/" + path)).digest() in test_tones:
                    bad_assets.add(path)
                else:
                    valid_assets.add(path)

        for entry in entries:
            wid = entry.get("wordId", "")
            if not wid or wid in by_id or wid not in words:
                bad_rows.add(wid)
                continue
            by_id[wid] = entry
            for group, keys in STAGES.items():
                for key in keys:
                    check((entry.get(group) or {}).get(key), f"{wid}:{group}.{key}")
            examples = entry.get("examples", [])
            if len(examples) != len(words[wid]["quotes"]):
                bad_rows.add(wid)
            for i, example in enumerate(examples):
                for key in EXAMPLES:
                    check(example.get(key), f"{wid}:{i}.{key}")
        bad_rows |= words.keys() - by_id.keys()

        seen = set()
        seen_text = set()
        invalid = []
        totals = Counter()
        categories = Counter()
        try:
            cards = data("data/daily_cards_verified.json")
        except KeyError:
            cards = []
        for card in cards:
            ident, wid = card.get("id", ""), card.get("wordId", "")
            en = marks(card.get("english", ""))
            zh = marks(card.get("chinese", ""))
            link = urlsplit(card.get("url", ""))
            cat = card.get("category", "")
            if (not ident or ident in seen or wid not in words or not en or not zh
                or word_id(en[1]) != wid or en[0][-1:].isalnum() or en[2][:1].isalnum()
                or not re.search(r"[\u3400-\u9fff]", zh[1])
                or not card.get("source", "").strip() or link.scheme != "https"
                or not link.hostname or link.username is not None or cat not in CATEGORIES):
                invalid.append(ident)
                continue
            normalized = (wid, " ".join("".join(en).casefold().split()))
            if normalized in seen_text:
                invalid.append(ident)
                continue
            seen.add(ident)
            seen_text.add(normalized)
            totals[wid] += 1
            categories[cat] += 1
        short = sorted(w for w in words if totals[w] < 2)
        missing_categories = sorted(CATEGORIES - categories.keys())
        report = {
            "word_count": len(words),
            "valid_audio_assets": len(valid_assets),
            "missing_or_invalid_audio_assets": len(bad_assets),
            "audio_issue_sample": sorted(bad_assets)[:8],
            "invalid_audio_manifest_rows": len(bad_rows),
            "daily_cards": sum(totals.values()),
            "words_with_fewer_than_two_cards": len(short),
            "missing_daily_categories": missing_categories,
            "invalid_cards": invalid,
        }
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return 2 if not words or bad_assets or bad_rows or short or missing_categories or invalid else 0


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk")
    raise SystemExit(run(parser.parse_args().apk))
