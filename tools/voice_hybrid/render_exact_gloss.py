"""Pre-render exact local headword and Mandarin gloss routes, for candidate QA."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess
import time

import numpy as np
import sherpa_onnx as so
import soundfile as sf

p=argparse.ArgumentParser(description=__doc__)
p.add_argument('--model',type=Path,required=True)
p.add_argument('--manifest',type=Path,required=True)
p.add_argument('--words',type=Path,required=True)
p.add_argument('--plans',type=Path,required=True)
p.add_argument('--output',type=Path,required=True)
p.add_argument('--voice',choices=('us','uk','zh'),required=True)
p.add_argument('--kind', choices=('core', 'full-gloss'), default='core')
p.add_argument('--limit',type=int)
p.add_argument('--shards',type=int,default=1)
p.add_argument('--shard',type=int,default=0)
p.add_argument('--threads',type=int,default=1)
a=p.parse_args()
assert 0 <= a.shard < a.shards <= 16
model_hash='05d793700b0b507f760c183c0e39bdd6a97b43d32fdc7bf7b54a5179f1b11222'
network=a.model/'model.int8.onnx'
with network.open('rb') as f:
    assert hashlib.file_digest(f,'sha256').hexdigest()==model_hash
manifest=a.manifest.read_bytes()
bundle=json.loads(a.plans.read_bytes())
assert bundle['source_sha256']==hashlib.sha256(manifest+a.words.read_bytes()).hexdigest()
speaker={'us':0,'uk':2,'zh':3}[a.voice]
if a.kind == 'full-gloss' and a.voice != 'zh':
    p.error('--kind full-gloss requires --voice zh')
out=a.output.resolve()
out.mkdir(parents=True,exist_ok=True)
f=out/f'provenance-{a.voice}.json'
tag=dict(source_sha256=bundle['source_sha256'],model_sha256=model_hash,voice=a.voice,sid=speaker,speed=.94,engine='sherpa-onnx-2.0.4',shard=a.shard,shards=a.shards)
if a.kind != 'core':
    tag['kind'] = a.kind
if f.exists():
    assert json.loads(f.read_text())==tag, 'stale candidate output'
else:
    f.write_text(json.dumps(tag)+'\n')
t=time.perf_counter()
engine=so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(kokoro=so.OfflineTtsKokoroModelConfig(
 model=str(network), voices=str(a.model/'voices.bin'), tokens=str(a.model/'tokens.txt'),
 lexicon=str(a.model/'lexicon-us-en.txt'),data_dir=str(a.model/'espeak-ng-data'),
),num_threads=a.threads)))
print(json.dumps(dict(voice=a.voice,model_ready_ms=round((time.perf_counter()-t)*1000))),flush=True)
items=json.loads(manifest)['items']
assert len(items)==502 and len({r['wordId'] for r in items})==502
items=items[:a.limit]
index={}
for row in items[a.shard::a.shards]:
    if a.kind == 'full-gloss':
        route=row['zh']['definitions']
        assert route == f"audio/zh/{row['wordId']}/meaning.mp3"
    else:
        route=(f"audio/zh/{row['wordId']}/core.mp3" if a.voice=='zh' else row[a.voice]['word'])
    assert re.fullmatch(r'audio/(?:en-us|en-uk|zh)/[a-z0-9-]+/(?:core|word|meaning)\.mp3',route)
    file=out/route
    if file.exists():
        file.unlink()  # Never silently trust stale samples in an output directory.
    plan=bundle['entries'][route]
    assert plan['sid']==speaker and not plan['spelling'] and plan['phones']
    conf=so.GenerationConfig();conf.sid=speaker;conf.speed=.94
    conf.phoneme_codepoints=[[ord(x) for x in s] for s in plan['phones']]
    t=time.perf_counter()
    r=engine.generate(text='',config=conf)
    ms=round((time.perf_counter()-t)*1000)
    x=np.asarray(r.samples,dtype=np.float32)
    assert r.sample_rate==24000 and x.size>r.sample_rate/10 and np.isfinite(x).all() and abs(x).max()>.015,route
    wav=io.BytesIO()
    sf.write(wav,x,r.sample_rate,format='WAV',subtype='PCM_16')
    file.parent.mkdir(parents=True,exist_ok=True)
    temp=file.with_suffix('.mp3.part')
    subprocess.run(['ffmpeg','-nostdin','-v','error','-y','-i','pipe:0','-c:a','libmp3lame','-b:a','64k','-f','mp3',str(temp)],input=wav.getvalue(),check=True)
    temp.replace(file)
    with file.open('rb') as stream:
        encoded_hash=hashlib.file_digest(stream,'sha256').hexdigest()
    recipe=hashlib.sha256(json.dumps(plan,sort_keys=True,ensure_ascii=False,separators=(',',':')).encode()).hexdigest()
    index[route]=dict(mp3_sha256=encoded_hash,plan_sha256=recipe,spoken_ms=round(len(x)/r.sample_rate*1000),bytes=file.stat().st_size)
    print(json.dumps(dict(route=route,model_ms=ms,**index[route])),flush=True)
assert len(index)==len(items[a.shard::a.shards]) and index
(out/'index.json').write_text(json.dumps(dict(tag=tag,routes=index),ensure_ascii=False,sort_keys=True)+'\n')
print(f'Validated {len(index)} exact offline {a.kind} clips, {sum(x["bytes"] for x in index.values())} bytes.')
