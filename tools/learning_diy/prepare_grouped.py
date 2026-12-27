#!/usr/bin/env python3
"""Build explicit Chinese speech units from the exact catalogue shipped in the tested APK."""
import argparse
import csv
import re
import unicodedata
import hashlib
import json
from collections import OrderedDict
from pathlib import Path

NAMES = {
    "v":"动词","vt":"动词","vi":"动词","verb":"动词","动词":"动词","及物动词":"动词","不及物动词":"动词",
    "n":"名词","adj":"形容词","a":"形容词","adv":"副词","ad":"副词","prep":"介词",
    "conj":"连词","pron":"代词","num":"数词","int":"感叹词","interj":"感叹词",
    "aux":"助动词","art":"冠词","det":"限定词","abbr":"缩写",
}
def pos(raw):
    raw = raw.strip().rstrip(".").lower()
    return NAMES.get(raw, raw if any("一" <= c <= "龥" for c in raw) else "释义")

def split(text):
    out, chars, depth = [], [], 0
    for char in text:
        if char in "（([【":
            depth += 1
        elif char in "）)]】":
            depth = max(0, depth - 1)
        elif not depth and char in "，,；;、\n":
            value = "".join(chars).strip()
            if value and value not in out: out.append(value)
            chars = []
            continue
        chars.append(char)
    value = "".join(chars).strip()
    if value and value not in out: out.append(value)
    return out

def groups(word):
    result = OrderedDict()
    for d in word["definitions"]:
        values = result.setdefault(pos(d["pos"]), [])
        for meaning in split(d["meaning"]):
            if meaning not in values: values.append(meaning)
    return [(key, values) for key, values in result.items() if values]

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--words", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--dictionary", type=Path, required=True)
    args = parser.parse_args()
    from kokoro import KPipeline
    zh = KPipeline(lang_code="z", repo_id="hexgrad/Kokoro-82M-v1.1-zh", model=False)
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "cet_full"))
    from prepare_cet import phonemes
    entries = json.loads(args.words.read_text())
    dictionary = {}
    with args.dictionary.open(encoding="utf-8", newline="") as stream:
        for row in csv.DictReader(stream):
            key = unicodedata.normalize("NFKC", row.get("word","")).casefold()
            if key and key not in dictionary: dictionary[key] = {k:row.get(k,"") for k in ("translation","bnc","frq","exchange")}
    corrected = 0
    for word in entries:
        source = dictionary.get(unicodedata.normalize("NFKC", word["word"]).casefold(),{}).get("translation","")
        source = source.replace("\\n", "\n").replace("\\r", "\r")
        definitions = []
        for line in source.splitlines():
            match = re.match(r"^([A-Za-z]+)[.]\s*(.*)$", line.strip())
            label, meaning = (pos(match.group(1)), match.group(2).strip()) if match else ("释义",line.strip())
            if meaning and (label,meaning) not in [(d["pos"],d["meaning"]) for d in definitions]:
                definitions.append({"pos":label,"meaning":meaning})
        if definitions:
            word["definitions"] = definitions
            corrected += 1
    assert corrected > 4500, corrected
    by_word = {w["word"]: w for w in entries}
    assert {"名词","形容词","动词"} <= {k for k,v in groups(by_word["light"])}
    assert {"名词","动词"} <= {k for k,v in groups(by_word["work"])}

    plans, manifest, texts = {}, {}, {}
    # Identical phrases reuse the exact same clip and cached synthesis, including part-of-speech labels.
    def register(text, label=False):
        digest = hashlib.sha256(text.encode()).hexdigest()[:24]
        path = f"audio/zh/pos-{digest}/word.mp3" if label else f"audio/zh/phrases/sense_{digest}.mp3"
        if path not in plans:
            phones = phonemes(zh, text + "。", "zf_001")
            assert phones and all(p.strip() for p in phones), text
            plans[path] = dict(sid=9, phones=phones, spelling=False)
            texts[path] = text
        return path
    for index, word in enumerate(entries):
        manifest[word["id"]] = [
            dict(pos=label, label=register(label, True), senses=[register(value) for value in meanings])
            for label, meanings in groups(word)
        ]
        assert manifest[word["id"]], word["id"]
        if index % 250 == 0: print(f"Grouped {index}/{len(entries)}; {len(plans)} unique speech units", flush=True)
    assert len(manifest) == len(entries)
    out = args.output
    (out/"data").mkdir(parents=True, exist_ok=True)
    (out/"offline_voice").mkdir(parents=True, exist_ok=True)
    from sentences import prepare
    prepare(entries, Path(__file__).resolve().parents[2], args.words.parent.parent, out.parent/"cmn-eng.zip", out, register, plans, dictionary)
    (out/"data/words.json").write_text(json.dumps(entries, ensure_ascii=False, separators=(",",":")))
    (out/"data/grouped_meanings.json").write_text(json.dumps(manifest, ensure_ascii=False, separators=(",",":")))
    (out/"offline_voice/grouped_plans.json").write_text(json.dumps(plans, ensure_ascii=False, separators=(",",":")))
    report = dict(words=len(entries), groups=sum(map(len,manifest.values())), units=len(plans),
        source_sha256=hashlib.sha256((out/"data/words.json").read_bytes()).hexdigest(), corrected=corrected,
        example={w["word"]: [(k,v[:3]) for k,v in groups(w)] for w in entries if w["word"] in ["light","work","present","record"]})
    (out/"grouped-report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
    print(json.dumps(report, ensure_ascii=False), flush=True)

if __name__ == "__main__":
    assert pos("vt.") == pos("动词") == pos("vi.") == "动词"
    assert split("记录；记载，录音（声音，影像）") == ["记录","记载","录音（声音，影像）"]
    main()
