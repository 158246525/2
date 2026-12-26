"""Add attributed bilingual examples and build a shared offline audio index."""
import gzip
import hashlib
import json
import re
import zipfile
from collections import defaultdict
from pathlib import Path

def prepare(entries, root, base, corpus, out, register_zh, plans):
    from kokoro import KPipeline
    from prepare_cet import phonemes
    import opencc
    simplified = opencc.OpenCC("t2s")
    sources = root / "tools/voice_hybrid/overlay/app/src/main/assets/data"
    verified = json.loads((sources / "daily_cards_verified.json").read_text())
    originals = json.loads(gzip.decompress((sources / "original_daily.dat").read_bytes()))
    words = {w["word"].lower(): w for w in entries}
    bank = defaultdict(list)
    seen = defaultdict(set)
    routes = {}
    usa = KPipeline(lang_code="a", repo_id="hexgrad/Kokoro-82M", model=False)
    britain = KPipeline(lang_code="b", repo_id="hexgrad/Kokoro-82M", model=False)
    def route(text, lang):
        key = hashlib.sha256(text.encode()).hexdigest()[:24]
        path = f"audio/en-{lang}/phrases/sense_{key}.mp3"
        if path not in plans:
            us = lang == "us"
            phones = phonemes(usa if us else britain, text, "af_heart" if us else "bf_emma")
            plans[path] = dict(sid=16 if us else 26, phones=phones, spelling=False)
        return path
    def add(card):
        key = card["wordId"]
        en, zh = (card[k].replace("**","").strip() for k in ("english","chinese"))
        if not en or not zh: return
        routes[card["id"]] = dict(english=route(en,"us"), englishUk=route(en,"uk"), chinese=register_zh(zh))
        if en.casefold() not in seen[key]:
            bank[key].append(card)
            seen[key].add(en.casefold())
    for word, n, en, zh, *other in originals:
        if en.count("**") == zh.count("**") == 2 and en.split("**")[1].lower() == word.lower():
            add(dict(id=f"html-{word}-{n}", wordId=word, english=en, chinese=zh, source="《单词播放》原版", url=""))
    for card in verified:
        add(card)
    glosses = {}
    for key, word in words.items():
        vals = [s.strip() for d in word["definitions"] for s in re.split(r"[，、,;；（）()\[\]]",d["meaning"])]
        glosses[key] = sorted({s for s in vals if re.fullmatch(r"[\u3400-\u9fff]{1,10}",s)}, key=lambda s:(-len(s),s))
    with zipfile.ZipFile(corpus) as z:
        lines = z.read("cmn.txt").decode("utf-8-sig").splitlines()
    additions = []
    for line in lines:
        fields = line.split("\t")
        if len(fields) != 3: continue
        en, raw_zh, credit = fields
        if len(en) > 145 or len(raw_zh) > 75: continue
        refs = re.findall(r"#(\d+)\s*\(([^)]+)\)",credit)
        if len(refs)!=2: continue
        zh = simplified.convert(raw_zh)
        for hit in re.finditer(r"(?<![a-zA-Z'-])[a-zA-Z]+(?:[-'][a-zA-Z]+)*(?![a-zA-Z'-])", en):
            key = hit.group().lower()
            if key not in words: continue
            ident = words[key]["id"]
            if len(bank[ident]) >= 3 or en.casefold() in seen[ident]: continue
            target = next((s for s in glosses[key] if s in zh), None)
            if not target: continue
            (eid,author),(cid,translator) = refs
            i = zh.index(target)
            card = dict(id=f"ta-{ident}-{eid}-{cid}", wordId=ident, category="例句",
                english=en[:hit.start()]+"**"+hit.group()+"**"+en[hit.end():],
                chinese=zh[:i]+"**"+target+"**"+zh[i+len(target):],
                source=f"Tatoeba · {author} / {translator}（中文转为简体）",
                url=f"https://tatoeba.org/en/sentences/show/{eid}",mandarinUrl=f"https://tatoeba.org/en/sentences/show/{cid}",
                englishLicense="CC BY 2.0 FR",mandarinLicense="CC BY 2.0 FR")
            additions.append(card)
            add(card)
    manifest = json.loads((base/"audio_manifest.json").read_text())
    by_id = {i["wordId"]:i for i in manifest["items"]}
    for word in entries:
        ident = word["id"]
        texts = bank[ident]
        word["quotes"] = [dict(quoteEn=c["english"].replace("**",""),quoteCn=c["chinese"].replace("**",""),
            quoteSource=c["source"], quoteSourceUrl=c["url"]) for c in texts]
        by_id[ident]["examples"] = [routes[c["id"]] for c in texts]
        if texts: word["followAlongExampleIndex"]=0
    def write(name,value):
        (out/name).write_text(json.dumps(value,ensure_ascii=False,separators=(",",":")))
    write("data/daily_cards_verified.json", verified+additions)
    write("data/card_routes.json",routes)
    write("audio_manifest.json",manifest)
    counts = [len(bank[w["id"]]) for w in entries]
    stats=dict(words=len(counts),withSentence=sum(n>0 for n in counts),withRotation=sum(n>1 for n in counts),
               attributedAdditions=len(additions),audioCards=len(routes))
    write("data/sentence_coverage.json",stats)
    print("Sentence coverage",stats,flush=True)
