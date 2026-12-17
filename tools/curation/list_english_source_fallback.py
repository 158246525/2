"""Find exact English source senses left after the bilingual alignment pass.

These are drafting inputs only: Mandarin must be translated and reviewed by a human/editor.
No automatic user-facing cards are generated.
"""
from pathlib import Path
from collections import Counter, defaultdict
import argparse, gzip, json, re
from xml.etree import ElementTree as ET

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("words",type=Path)
p.add_argument("cards",type=Path)
p.add_argument("aligned",type=Path)
p.add_argument("english_wordnet",type=Path)
p.add_argument("--report-only",action="store_true")
a=p.parse_args()
norm=lambda w: re.sub(r"[^a-z0-9]+","-",w.strip().lower())
def load(path):
    return json.loads(gzip.decompress(path.read_bytes()) if path.suffix==".gz" else path.read_bytes())
words={norm(r["word"]):r["word"] for r in load(a.words)}
cards=load(a.cards)
used={(r["wordId"],r.get("sense")) for r in cards}
cnt=Counter(c["wordId"] for c in cards)
aligned=load(a.aligned)
roots=ET.fromstring(gzip.decompress(a.english_wordnet.read_bytes()))
lex=roots.find("Lexicon")
assert lex.get("version")=="2024" and lex.get("license")=="https://creativecommons.org/licenses/by/4.0"
syn={s.get("id"):s for s in lex.findall("Synset")}
by=defaultdict(dict)
for e in lex.findall("LexicalEntry"):
    lemma=e.find("Lemma"); word=norm(lemma.get("writtenForm"))
    if word not in words or cnt[word]>=2:
        continue
    for s in e.findall("Sense"):
        item=syn.get(s.get("synset"))
        if item is None: continue
        ili=item.get("ili") or ""
        definitions=[d.text.strip() for d in item.findall("Definition") if d.text and d.text.strip()]
        if not definitions or not re.fullmatch(r"i\d+",ili) or (word,ili) in used:
            continue
        by[word][ili]=dict(ili=ili,partOfSpeech=lemma.get("partOfSpeech"),definitions=definitions)
gaps=[w for w in words if cnt[w]<2]
need=lambda w: 2-cnt[w]
fits=lambda w: len(by[w])>=need(w)
aligned_ids=lambda w: {s["ili"] for s in aligned.get(w,[]) if (w,s.get("ili")) not in used and s.get("definitions") and s.get("mandarin_terms") and re.fullmatch(r"i\d+",s.get("ili") or "")}
r=dict(gap_words=len(gaps),en_exact_senses_reach_two=sum(fits(w) for w in gaps),
       additional_words_reachable_with_independent_translation=sum(len(aligned_ids(w))<need(w) and fits(w) for w in gaps),
       needs_other_source_or_distinct_context=[dict(wordId=w,remaining=need(w),wordnetSenses=len(by[w])) for w in gaps if not fits(w)])
if not a.report_only:
    r["english_source_queue"]=[dict(wordId=w,remaining=need(w),source=f"https://en-word.net/view/lemma/{w}",options=list(by[w].values())) for w in gaps if len(aligned_ids(w))<need(w) and fits(w)]
print(json.dumps(r,ensure_ascii=False,indent=2))
