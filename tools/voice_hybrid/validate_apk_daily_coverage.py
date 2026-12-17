"""Fail the build if the APK itself cannot serve two distinct sourced cards per word."""
import hashlib
import json
import re
import sys
from collections import Counter
from urllib.parse import urlsplit
from zipfile import ZipFile


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def trusted_https(url):
    parts = urlsplit(url)
    return parts.scheme == "https" and bool(parts.hostname) and parts.username is None


def parts(text):
    a = text.split("**")
    return a if len(a) == 3 and a[1].strip() else None


def key(word):
    return re.sub(r"[^a-z0-9]+", "-", word.strip().lower())


def validate(words, raw):
    catalogue = {key(r["word"]) for r in words}
    check(len(catalogue) == len(words) == 502, "Unexpected vocabulary size")
    cards = json.loads(raw)
    seen_id, seen_text = set(), set()
    count = Counter()
    for row in cards:
        ident, w = row["id"], row["wordId"]
        en, zh = parts(row["english"]), parts(row["chinese"])
        check(ident and ident not in seen_id and w in catalogue, f"Unexpected word or duplicate ID: {ident}")
        check(en and zh and key(en[1]) == w and not (en[0] and en[0][-1].isalnum())
              and not (en[2] and en[2][0].isalnum()), f"Missing or invalid bilingual highlight: {ident}")
        check(row["category"] in {"台词", "歌词", "哲学", "新知"} and row["source"].strip()
              and trusted_https(row["url"]), f"Missing or invalid source: {ident}")
        if row["source"].startswith("Tatoeba · "):
            pattern = r"https://tatoeba[.]org/en/sentences/show/[0-9]+"
            check(re.fullmatch(pattern, row["url"]) and re.fullmatch(pattern, row["mandarinUrl"])
                  and row["englishLicense"] == row["mandarinLicense"] == "CC BY 2.0 FR"
                  and "@" + row["englishContributor"] in row["source"]
                  and "@" + row["mandarinContributor"] in row["source"], f"Missing bilingual attribution: {ident}")
        clean = re.sub(r"\s+", " ", "".join(en).strip().lower())
        check((w, clean) not in seen_text, f"Rotation would repeat the same sentence: {ident}")
        seen_id.add(ident)
        seen_text.add((w, clean))
        count[w] += 1
    missing = sorted(w for w in catalogue if count[w] < 2)
    check(not missing, f"{len(missing)} words lack two sourced cards: {', '.join(missing)}")
    print(f"Passed packaged bilingual daily coverage: {len(cards)} sourced cards, {len(catalogue)} headwords, all with rotation.")
    print(f"Packaged daily catalogue SHA-256: {hashlib.sha256(raw).hexdigest()}")


if __name__ == "__main__":
    with ZipFile(sys.argv[1]) as apk:
        validate(json.loads(apk.read("assets/data/words.json")), apk.read("assets/data/daily_cards_verified.json"))
