"""Render the two English accents and the Mandarin voice from the actual word catalogue."""
import json, gzip, struct, hashlib, sys, shutil
from pathlib import Path
import numpy as np
import sherpa_onnx as so
import lameenc

part = sys.argv[1]
lang, shard = part[:2], int(part[2:])
zh = lang == 'zh'
sid = {'us': 3, 'uk': 21, 'zh': 9}[lang]
out = Path('output')
out.mkdir(exist_ok=True)
model = Path('model')
def digest(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f,'sha256').hexdigest()
model_hash = digest(model/'model.int8.onnx')
print('model SHA256',model_hash)
src = Path('tools/voice_hybrid')
manifest = Path('app/src/main/assets/audio_manifest.json').read_bytes()
words = gzip.decompress((src/'words.json.gz').read_bytes())
plans = json.loads(gzip.decompress((src/'plans.json.gz').read_bytes()))
core = json.loads((src/'core-glosses.json').read_bytes())
source = hashlib.sha256(manifest+words).hexdigest()
assert source == core['source_sha256'] == plans['source_sha256']
plans = {**plans['entries'],**core['entries']}
rows = json.loads(manifest)['items']
assert len(rows)==502
tts = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(kokoro=so.OfflineTtsKokoroModelConfig(
    model=str(model/'model.int8.onnx'), voices=str(model/'voices.bin'), tokens=str(model/'tokens.txt'),
    lexicon=str(model/'lexicon-us-en.txt'),data_dir=str(model/'espeak-ng-data'),
),num_threads=2)))
allowed = {s.rsplit(' ',1)[0] for s in (model/'tokens.txt').read_text().splitlines() if s}
print('tokens not available:',{c for k,v in plans.items() if ('/zh/' in k)==zh for p in v['phones'] for c in p if c not in allowed})
def speak(phones, speaker, speed, letter=False):
    cfg=so.GenerationConfig()
    cfg.sid=speaker
    cfg.speed=speed
    cfg.phoneme_codepoints=[[ord(c) for c in p] for p in phones]
    a=tts.generate(text='',config=cfg)
    x=np.asarray(a.samples,dtype=np.float32)
    assert a.sample_rate==24000 and x.size>2400 and np.isfinite(x).all() and abs(x).max()>.012,(phones,x.size)
    # Preserve low-energy final consonants. Trim only excess outside silence.
    peak=abs(x).max()
    nonzero=np.where(abs(x)>peak*.006)[0]
    x=x[max(0,nonzero[0]-960):nonzero[-1]+1680].copy()
    rms=np.sqrt(np.mean(x*x))
    x*=min(.86/peak,.115/max(float(rms),1e-6))
    if letter:
        x=np.pad(x,(0,max(0,3600-len(x))))
    else:
        x=np.pad(x,(1200,2880))
    assert abs(x).max()>.03 and len(x)>2400
    return (x*32767).astype('<i2').tobytes()

def letters(speaker):
    table={}
    for row in rows:
        text=row['wordId']
        phones=plans[row[lang]['spelling']]['phones']
        assert len(phones)==len(text)
        for c,p in zip(text,phones):
            assert table.setdefault(c,p)==p
    assert len(set(table.values()))==26
    dest=out/'offline_voice'/f'letters-{speaker}.wrlb'
    dest.parent.mkdir(exist_ok=True)
    with dest.open('wb') as f:
        f.write(struct.pack('<4sIII',b'WRLB',1,24000,26))
        for c,p in sorted(table.items()):
            stressed={'a':'ˈA.', 'e':'ˈi.', 'i':'ˈI.', 'o':'ˈO.'}.get(c,p)
            samples=speak([stressed],speaker,.91,True)
            raw=p.encode()
            f.write(struct.pack('<II',len(raw),len(samples)//2)+raw+samples)
            print('letter',speaker,c,len(samples)//48,'ms')
if not zh:
    letters(sid if shard==0 else {'us':16,'uk':26}[lang])
if part=='us0':
    dest=out/'english_voice'
    dest.mkdir(exist_ok=True)
    for n in ['model.int8.onnx','voices.bin','tokens.txt','LICENSE']:
        if (model/n).exists(): shutil.copyfile(model/n,dest/n)
routes=[r[lang]['word'] for r in rows] if not zh else [k for r in rows for k in (f"audio/zh/{r['wordId']}/core.mp3",r['zh']['definitions'])]
index={}
for i,path in enumerate(routes[shard::6 if zh else 2]):
    p=plans[path]
    assert not p['spelling'] and p['sid']=={'us':0,'uk':2,'zh':3}[lang]
    phones=p['phones']
    if not zh: phones=[s.rstrip('.')+'.' for s in phones]
    # Keep native timing and add a distinct tail between the word and its meaning.
    samples=speak(phones,sid,.94 if zh else .89)
    enc=lameenc.Encoder()
    enc.set_bit_rate(112)
    enc.set_in_sample_rate(24000)
    enc.set_channels(1)
    enc.set_quality(2)
    data=enc.encode(samples)+enc.flush()
    dest=out/path
    dest.parent.mkdir(parents=True,exist_ok=True)
    dest.write_bytes(data)
    assert len(data)>1500
    index[path]=[digest(dest),len(samples)//48]
    if i%20==0: print(part,i+1,path,len(samples)//48,'ms')
(out/f'{part}.json').write_text(json.dumps(dict(source=source,model=model_hash,sid=sid,clips=index)))
print('Complete',part,len(index))
