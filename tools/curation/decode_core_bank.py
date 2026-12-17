"""Decode every private core MP3; flag level and clipping outliers, without rating naturalness."""
import argparse, hashlib, json, math, re, zipfile
from collections import Counter
from io import BytesIO
from pathlib import Path

import numpy as np
import soundfile as sf

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("archives",type=Path,nargs=3)
p.add_argument("--output",type=Path,required=True)
p.add_argument("--sample-dir",type=Path)
a=p.parse_args()
voiceconfig={"us":(0,"en-us"),"uk":(2,"en-uk"),"zh":(3,"zh")}
shared=None
seen=set()
rows=[]
def require(value, why):
    if not value:
        raise SystemExit(why)
for z in a.archives:
    with zipfile.ZipFile(z) as f:
        listing=[x.filename for x in f.infolist() if not x.is_dir()]
        require(len(set(listing))==len(listing),f"Duplicate member in {z.name}")
        index=json.loads(f.read("index.json"))
        tag=index["tag"]; voice=tag["voice"]
        require(voice in voiceconfig and voice not in seen,f"Unexpected or repeated voice in {z.name}")
        sid, lang=voiceconfig[voice]; seen.add(voice)
        require(tag["sid"]==sid and tag["engine"]=="sherpa-onnx-2.0.4" and tag["speed"]==.94 and tag["shard"]==0 and tag["shards"]==1,"Unexpected render recipe")
        require(tag["model_sha256"]=="05d793700b0b507f760c183c0e39bdd6a97b43d32fdc7bf7b54a5179f1b11222","Unknown model")
        require(re.fullmatch("[0-9a-f]{64}",tag["source_sha256"]),"Unknown catalogue digest")
        if shared is None: shared=tag["source_sha256"]
        require(tag["source_sha256"]==shared,"Archives came from different catalogue snapshots")
        routes=index["routes"]
        require(len(routes)==502 and set(routes)<=set(listing),f"Incomplete bank for {voice}")
        for route,meta in routes.items():
            require(re.fullmatch(rf"audio/{lang}/[a-z0-9-]+/(?:core|word)\.mp3",route),f"Unexpected clip path {route}")
            require(512<meta["bytes"]<300000 and f.getinfo(route).file_size==meta["bytes"],f"Unexpected length {route}")
            audio=f.read(route)
            require(hashlib.sha256(audio).hexdigest()==meta["mp3_sha256"],f"Digest mismatch {route}")
            x,hz=sf.read(BytesIO(audio),dtype="float32")
            require(hz==24000 and x.ndim==1 and len(x)>hz/10 and np.isfinite(x).all(),f"Malformed/short clip {route}")
            level=max(float(np.sqrt(np.mean(x*x))),1e-12)
            peak=float(np.max(np.abs(x)))
            ms=round(1000*len(x)/hz)
            flags=[]
            if abs(ms-meta["spoken_ms"])>40:flags.append("duration_mismatch")
            if peak<.015 or level<.005:flags.append("too_quiet")
            if float(np.mean(np.abs(x)>.999))>.001:flags.append("near_full_scale_samples")
            if ms>6000:flags.append("long_core")
            rows.append(dict(route=route,voice=voice,ms=ms,rms_db=round(20*math.log10(level),2),peak=round(peak,5),flags=flags))
            if a.sample_dir and route.split("/")[2] in {"abandon","affect","actual","pressure","compass","annual"}:
                dst=a.sample_dir/route
                dst.parent.mkdir(parents=True,exist_ok=True);dst.write_bytes(audio)
require(len(rows)==1506 and seen==voiceconfig.keys(),"Bank incomplete")
print(json.dumps(dict(source_sha256=shared,decoded=len(rows),flags=dict(Counter(f for r in rows for f in r["flags"])),
                      outliers=sum(bool(r["flags"]) for r in rows),
                      per_voice={v:dict(count=sum(x["voice"]==v for x in rows),median_ms=int(np.median([x["ms"] for x in rows if x["voice"]==v]))) for v in sorted(seen)}),ensure_ascii=False,indent=2))
a.output.write_text(json.dumps(rows,ensure_ascii=False,indent=2)+"\n")
