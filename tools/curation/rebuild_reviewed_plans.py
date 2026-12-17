"""Incrementally compile revised follow-along gloss and authored first-example paths."""
import hashlib, json, re, sys
from pathlib import Path
from kokoro import KPipeline
from render_candidates import REPO, VOICE
d, a=map(Path,sys.argv[1:])
pb=d/'plans.before.json'
ob=d/'words.before.json'
nb=d/'words.reviewed.json'
mf=(a/'audio_manifest.json').read_bytes()
norm=lambda w:re.sub(r"[^a-z0-9]+","-",w["word"].strip().lower())
old={norm(w):w for w in json.loads(ob.read_bytes())}
new={norm(w):w for w in json.loads(nb.read_bytes())}
bundle=json.loads(pb.read_bytes())
digest=lambda b:hashlib.sha256(mf+b).hexdigest()
assert bundle['source_sha256']==digest(ob.read_bytes()), 'unaligned input'
entries=bundle['entries']
vocab={' '}|{line.rsplit(maxsplit=1)[0] for line in (a/'offline_voice/tokens.txt').read_text().splitlines() if len(line.rsplit(maxsplit=1))==2}
en=KPipeline(lang_code='a',repo_id=REPO,model=False)
front={'us':en,'uk':KPipeline(lang_code='b',repo_id=REPO,model=False),'zh':KPipeline(lang_code='z',repo_id=REPO,model=False,en_callable=lambda t:' '.join(x.phonemes for x in en(t)))}
changed=[]
def assign(path,text,lang):
    items=list(front[lang](text))
    phones=[x.phonemes for x in items]
    assert phones and all(x.strip() for x in phones) and not set(''.join(phones))-vocab, (path,text,phones)
    assert all(t.phonemes for x in items for t in x.tokens or [] if any(c.isalnum() for c in t.text)),path
    assert path in entries and entries[path]['sid']==VOICE[lang][1],path
    entries[path]={'sid':VOICE[lang][1],'phones':phones,'spelling':False}
    changed.append((path,text))
for row in json.loads(mf)['items']:
    id=row['wordId']; before=old[id]; after=new[id]
    if before.get('followAlongGloss',before['definitions'][0]['meaning'].strip())!=after['followAlongGloss']:
        assign(f'audio/zh/{id}/core.mp3',after['followAlongGloss']+'。','zh')
    if before['quotes'][0]!=after['quotes'][0]:
        assert after['followAlongExampleIndex']==0
        files=row['examples'][0]; example=after['quotes'][0]
        for lang,path in [('us',files['english']),('uk',files['englishUk']),('zh',files['chinese'])]:
            assign(path,''.join(p['txt'] for p in example['quoteCnParts']) if lang=='zh' else ''.join(example['quoteEn']),lang)
assert len(entries)==7530 and len({p for p,t in changed})==len(changed)
bundle['source_sha256']=digest(nb.read_bytes())
(d/'plans.reviewed.json').write_text(json.dumps(bundle,ensure_ascii=False,separators=(',',':')))
(d/'reviewed-plan-delta.json').write_text(json.dumps(changed,ensure_ascii=False,indent=2))
print(len(changed),'paths recompiled;',len(entries),'total')
