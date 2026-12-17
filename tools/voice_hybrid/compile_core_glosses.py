"""Generate the aligned first Mandarin gloss for every stable catalogue entry."""
import argparse
import hashlib
import json
from pathlib import Path
import re
from kokoro import KPipeline

parser = argparse.ArgumentParser()
parser.add_argument("assets", type=Path)
parser.add_argument("tokens", type=Path)
parser.add_argument("output", type=Path)
args = parser.parse_args()
manifest = (args.assets / "audio_manifest.json").read_bytes()
source = (args.assets / "data/words.json").read_bytes()
words = {re.sub(r"[^a-z0-9]+", "-", w["word"].strip().lower()): w for w in json.loads(source)}
repo = "hexgrad/Kokoro-82M-v1.1-zh"
en = KPipeline(lang_code="a", repo_id=repo, model=False)
zh = KPipeline(lang_code="z", repo_id=repo, model=False,
              en_callable=lambda text: " ".join(x.phonemes for x in en(text)))
tokens = {" "} | {r.rsplit(maxsplit=1)[0] for r in args.tokens.read_text().splitlines() if len(r.rsplit(maxsplit=1)) == 2}
out = {}
for row in json.loads(manifest)["items"]:
    word_id = row["wordId"]
    gloss = words[word_id]["definitions"][0]["meaning"].strip()
    assert gloss, word_id
    rendered = list(zh(gloss + "。"))
    lines = [x.phonemes for x in rendered]
    assert lines and all(x.strip() for x in lines), word_id
    assert set("".join(lines)) <= tokens, word_id
    for line in rendered:
        assert all(not any(c.isalnum() for c in t.text) or t.phonemes for t in (line.tokens or [])), word_id
    out["audio/zh/" + word_id + "/core.mp3"] = {"sid": 3, "phones": lines, "spelling": False}
assert len(out) == len(words) == 502
args.output.write_text(json.dumps({"source_sha256": hashlib.sha256(manifest + source).hexdigest(),
                                  "entries": out}, ensure_ascii=False, separators=(",", ":")) + "\n")
