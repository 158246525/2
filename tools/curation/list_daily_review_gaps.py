"""List traceable daily-card drafting opportunities without publishing unreviewed cards."""
import argparse
from collections import Counter
import gzip
import json
from pathlib import Path
import re

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("words", type=Path)
p.add_argument("cards", type=Path)
p.add_argument("aligned_wordnet", type=Path)
p.add_argument("--limit", type=int, default=40)
p.add_argument("--allow-zero", action="store_true", help="include words with no cards yet")
p.add_argument("--report-only", action="store_true")
a = p.parse_args()
def load(path):
    if path.suffix == ".gz":
        with gzip.open(path, "rt", encoding="utf-8") as data:
            return json.load(data)
    return json.loads(path.read_text(encoding="utf-8"))

words = {re.sub(r"[^a-z0-9]+", "-", r["word"].strip().lower()): r for r in load(a.words)}
cards, aligned = load(a.cards), load(a.aligned_wordnet)
ids = {c["id"] for c in cards}
assert len(ids) == len(cards)
assert all(c["wordId"] in words for c in cards)
counts = Counter(c["wordId"] for c in cards)
used_senses = {(c["wordId"], c.get("sense")) for c in cards}
out = []
for word, row in words.items():
    have = counts[word]
    if have >= 2 or (have == 0 and not a.allow_zero):
        continue
    options = []
    for s in aligned.get(word, []):
        ili = s.get("ili", "")
        if not re.fullmatch(r"i[0-9]+", ili) or (word, ili) in used_senses or f"{word}-wordnet-{ili}" in ids:
            continue
        en = s.get("definitions", [])
        zh = s.get("mandarin_terms", [])
        if not en or not zh:
            continue
        options.append({k: s.get(k, []) for k in (
            "ili", "pos", "definitions", "mandarin_terms", "exact_app_glosses", "english_source", "mandarin_source"
        )})
    if options:
        out.append(dict(wordId=word, current=have, gloss=row["definitions"][0]["meaning"], options=options))

out.sort(key=lambda r: (-r["current"], -(len(r["options"]) >= 2-r["current"]), r["wordId"]))
eligible_to_reach_two = sum(len(r["options"]) >= 2-r["current"] for r in out)
result = dict(
    vocabulary=len(words), current_cards=len(cards),
    currently_rotatable=sum(counts[w] >= 2 for w in words),
    gaps=sum(counts[w] < 2 for w in words),
    eligible_words_with_unreviewed_source=len(out),
    eligible_to_reach_two_if_reviewed=eligible_to_reach_two,
)
if not a.report_only:
    result["drafting_queue"] = out[:a.limit]
print(json.dumps(result, ensure_ascii=False, indent=2))
