"""Install a complete, provenance-checked core bank into a disposable build's assets."""
from pathlib import Path
import argparse
import hashlib
import json
import re
import shutil

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("assets",type=Path,help="Disposable APK app/src/main/assets after prepare.sh")
p.add_argument("bank_dir",type=Path,help="Directory containing the three exact render artifact folders")
a=p.parse_args()
read=lambda f:json.loads(f.read_bytes())
def require(ok,message):
    if not ok:
        raise SystemExit(message)
def sha(data):
    return hashlib.sha256(data).hexdigest()
def file_sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file,"sha256").hexdigest()

manifest=(a.assets/"audio_manifest.json").read_bytes()
words=(a.assets/"data/words.json").read_bytes()
plans=read(a.assets/"offline_voice/plans.json")
source=sha(manifest+words)
require(source==plans["source_sha256"],"APK's prepared plans do not match its catalogue")
items=json.loads(manifest)["items"]
require(len(items)==502 and len({r["wordId"] for r in items})==502,"Unexpected vocabulary")
pack=[]
for voice,sid,lang in (("us",0,"en-us"),("uk",2,"en-uk"),("zh",3,"zh")):
    root=a.bank_dir/f"core-bank-{voice}"
    index=read(root/"index.json")
    tag=index["tag"]
    require(tag==dict(source_sha256=source,model_sha256="05d793700b0b507f760c183c0e39bdd6a97b43d32fdc7bf7b54a5179f1b11222",
        voice=voice,sid=sid,speed=.94,engine="sherpa-onnx-2.0.4",shard=0,shards=1),f"Wrong bank provenance for {voice}")
    desired={f"audio/zh/{r['wordId']}/core.mp3" if voice=="zh" else r[voice]["word"] for r in items}
    routes=index["routes"]
    require(len(desired)==502 and routes.keys()==desired,f"Incomplete or unexpected routes for {voice}")
    for route,info in routes.items():
        require(re.fullmatch(rf"audio/{lang}/[a-z0-9-]+/(?:core|word)\.mp3",route),f"Unsafe path {route}")
        plan=plans["entries"][route]
        recipe=sha(json.dumps(plan,sort_keys=True,ensure_ascii=False,separators=(",",":")).encode())
        file=root/route
        require(file.is_file() and file.resolve().is_relative_to(root.resolve()) and not file.is_symlink(),f"Missing clip {route}")
        require(recipe==info["plan_sha256"] and plan["sid"]==sid and not plan["spelling"],f"Wrong phonemes for {route}")
        require(file.stat().st_size==info["bytes"] and 512<info["bytes"]<300000 and file_sha(file)==info["mp3_sha256"],f"Wrong clip bytes for {route}")
        destination=a.assets/route
        require(not destination.exists() and destination.resolve().is_relative_to(a.assets.resolve()),f"Existing or unsafe destination {route}")
        pack.append((file,destination,info["bytes"]))
require(len(pack)==1506,"Unexpected core bank size")
# Do not modify any assets unless every input has passed verification.
for src,dst,_ in pack:
    dst.parent.mkdir(parents=True,exist_ok=True)
    shutil.copyfile(src,dst)
print(f"Bundled {len(pack)} verified prerecorded synthetic core clips ({sum(n for _,_,n in pack)} bytes).")
