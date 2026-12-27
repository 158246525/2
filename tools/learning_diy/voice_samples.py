"""Render the selected warm letter bank and audition the APK's three spelling voices."""
import json
import struct
import sys
import wave
from pathlib import Path
import numpy as np
import sherpa_onnx as so

assets, dest = map(Path,sys.argv[1:])
dest.mkdir(parents=True,exist_ok=True)
model = assets/"english_voice"
engine = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(kokoro=so.OfflineTtsKokoroModelConfig(
    model=str(model/"model.int8.onnx"),voices=str(model/"voices.bin"),tokens=str(model/"tokens.txt")),num_threads=2)))
plans=json.loads((assets/"offline_voice/plans.json").read_text())["entries"]
rows=json.loads((assets/"audio_manifest.json").read_text())["items"]
word=next(r for r in rows if r["word"]=="memory")
def render(phones,sid,speed):
    cfg=so.GenerationConfig()
    cfg.sid=sid
    cfg.speed=speed
    cfg.phoneme_codepoints=[[ord(c) for c in p] for p in phones]
    audio=engine.generate(text="",config=cfg)
    assert audio.sample_rate==24000
    pcm=np.asarray(audio.samples,dtype=np.float32)
    assert np.isfinite(pcm).all() and len(pcm)>2400 and np.max(np.abs(pcm))>.015
    return pcm
def normal(x,level=.115):
    return x*min(.86/max(abs(x)),level/max(.0001,np.sqrt(np.mean(x*x))))
def quant(x):
    return (np.clip(x,-1,1)*32767).astype("<i2").tobytes()
def clean(x):
    x=x-np.mean(x)
    hp=np.empty_like(x)
    prev=x[0]
    last=0
    for i,v in enumerate(x):
        last=.98*(last+v-prev)
        hp[i]=last
        prev=v
    nz=np.flatnonzero(abs(hp)>=max(abs(hp))*.0025)
    x=normal(hp[max(0,nz[0]-240):nz[-1]+1201],.112)
    x[:120]*=np.arange(120)/120
    x[-360:]*=np.arange(359,-1,-1)/360
    return x
bankfile=assets/"offline_voice/letters-0.wrlb"
phones=sorted({ph for r in rows for ph in plans[r["us"]["spelling"]]["phones"]})
assert len(phones)==26
with bankfile.open("wb") as f:
    f.write(struct.pack("<4sIII",b"WRLB",1,24000,26))
    for p in phones:
        x=render([("ˈ"+p) if p in ("A.","i.","I.","O.") else p],0,.91)
        idx=np.flatnonzero(abs(x)>max(abs(x))*.006)
        x=normal(x[max(0,idx[0]-960):idx[-1]+1681])
        raw=quant(x)
        key=p.encode()
        f.write(struct.pack("<II",len(key),len(raw)//2)+key+raw)
for name,lang,sid in [("US-warm","us",0),("US-natural","us",16),("UK-natural","uk",26)]:
    letters={}
    with (assets/f"offline_voice/letters-{sid}.wrlb").open("rb") as f:
        assert struct.unpack("<4sIII",f.read(16))==(b"WRLB",1,24000,26)
        for _ in range(26):
            n,size=struct.unpack("<II",f.read(8))
            key=f.read(n).decode()
            x=np.frombuffer(f.read(2*size),dtype="<i2").astype(np.float32)/32767
            letters[key]=clean(x)
    route=word[lang]
    if sid==0:
        whole=normal(render([p.rstrip(".")+"." for p in plans[route["word"]]["phones"]],sid,.89))
    else:
        import subprocess
        audio=subprocess.check_output(["ffmpeg","-loglevel","error","-i",str(assets/route["word"]),"-ar","24000","-ac","1","-f","f32le","-"])
        whole=np.frombuffer(audio,dtype="<f4")
    seq=[whole,np.zeros(12000)]
    for p in plans[route["spelling"]]["phones"]:
        seq.extend((letters[p],np.zeros(round(.43*24000))))
    seq.append(whole)
    with wave.open(str(dest/(name+".wav")),"wb") as f:
        f.setparams((1,2,24000,0,"NONE","not compressed"))
        f.writeframes(quant(np.concatenate(seq)))
