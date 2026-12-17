"""Stage authored anchors against a catalogue copy; no voice plan is modified here."""
import argparse
import json
import re
from pathlib import Path

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("catalogue",type=Path)
p.add_argument("seed",type=Path)
p.add_argument("output",type=Path)
a=p.parse_args()
if a.output.resolve() == a.catalogue.resolve():
    p.error("choose a separate output path")
words=json.loads(a.catalogue.read_text())
seed=json.loads(a.seed.read_text())
by_id={re.sub(r"[^a-z0-9]+","-",r["word"].strip().lower()):r for r in words}
assert len(by_id)==len(words), "duplicate word IDs"
seen=set()
for x in seed:
    key=x["wordId"]
    assert key not in seen and key in by_id, key
    seen.add(key)
    r=by_id[key]
    gloss=x["gloss"].strip()
    assert gloss and not re.search(r"[，,；;、。/]",gloss), key
    assert x["source"]=="原创练习例句" and x["scope"]=="follow-along", key
    # Keep the exact English headword and translated sense separately for display.
    en=re.search(r"(?<![A-Za-z])"+re.escape(r["word"])+r"(?![A-Za-z])",x["english"],re.I)
    cn=next((s for s in (gloss,gloss.rstrip("的")) if s and s in x["mandarin"]),None)
    assert en and cn, (key,"missing intended sense in example")
    start=x["mandarin"].index(cn)
    q=dict(quoteEn=[x["english"][:en.start()],en.group(),x["english"][en.end():]],
           quoteCnParts=[dict(t="前段",txt=x["mandarin"][:start]),dict(t="高亮",txt=cn,cls="hl-purple"),
                         dict(t="后段",txt=x["mandarin"][start+len(cn):])],
           quoteType="练习例句",hlColor="#9B7AE8",quoteSource=x["source"])
    assert len(r["quotes"])==3, key
    r["quotes"][0]=q
    r["followAlongGloss"]=gloss
    r["followAlongExampleIndex"]=0
for r in words:
    # Default to one dictionary sense rather than reading comma-delimited glosses.
    r.setdefault("followAlongGloss", re.split(r"[，,；;、。/]", r["definitions"][0]["meaning"], 1)[0].strip())
    assert r["followAlongGloss"], r["word"]
a.output.write_text(json.dumps(words,ensure_ascii=False,separators=(",",":"))+"\n")
print(f"{len(seen)} authored anchors staged; {len(words)-len(seen)} entries still need review")
