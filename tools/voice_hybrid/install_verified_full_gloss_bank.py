"""Install a complete, exact, six-shard full Mandarin gloss bank."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import shutil

MODEL_SHA = "05d793700b0b507f760c183c0e39bdd6a97b43d32fdc7bf7b54a5179f1b11222"
SHARDS = 6


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def sha(data):
    return hashlib.sha256(data).hexdigest()


def file_sha(path):
    with path.open("rb") as file:
        return hashlib.file_digest(file, "sha256").hexdigest()


def install(assets, bank):
    manifest = (assets / "audio_manifest.json").read_bytes()
    words = (assets / "data/words.json").read_bytes()
    source = sha(manifest + words)
    plans = json.loads((assets / "offline_voice/plans.json").read_bytes())
    require(plans["source_sha256"] == source, "Prepared APK plan source does not match its catalogue")
    items = json.loads(manifest)["items"]
    require(len(items) == len({r["wordId"] for r in items}) == 502, "Unexpected vocabulary")
    require({f"full-gloss-zh-{shard}" for shard in range(SHARDS)} == {p.name for p in bank.iterdir()}, "Missing or extra shard")
    pack = []
    for shard in range(SHARDS):
        root = bank / f"full-gloss-zh-{shard}"
        require(root.is_dir() and not root.is_symlink(), f"Invalid shard directory {shard}")
        index = json.loads((root / "index.json").read_bytes())
        require(index["tag"] == dict(source_sha256=source, model_sha256=MODEL_SHA,
                voice="zh", sid=3, speed=.94, engine="sherpa-onnx-2.0.4", kind="full-gloss", shard=shard, shards=SHARDS),
                f"Wrong full-gloss provenance for shard {shard}")
        routes = index["routes"]
        expected = {row["zh"]["definitions"] for row in items[shard::SHARDS]}
        require(routes.keys() == expected, f"Missing or unexpected full-gloss routes in shard {shard}")
        for route, info in routes.items():
            require(re.fullmatch(r"audio/zh/[a-z0-9-]+/meaning\.mp3", route), f"Unsafe full-gloss route: {route}")
            plan = plans["entries"][route]
            recipe = sha(json.dumps(plan, sort_keys=True, ensure_ascii=False, separators=(",", ":")).encode())
            require(plan["sid"] == 3 and not plan["spelling"] and plan["phones"] and recipe == info["plan_sha256"],
                    f"Wrong phoneme plan: {route}")
            file = root / route
            require(file.is_file() and file.resolve().is_relative_to(root.resolve()) and not file.is_symlink(), f"Missing clip: {route}")
            n = info["bytes"]
            require(type(n) is int and file.stat().st_size == n and 512 < n < 300000 and file_sha(file) == info["mp3_sha256"],
                    f"Wrong clip bytes: {route}")
            dest = assets / route
            require(not dest.exists() and not dest.is_symlink() and dest.resolve().is_relative_to(assets.resolve()),
                    f"Existing or unsafe destination: {route}")
            pack.append((file, dest, n))
    require(len(pack) == 502 and len({dest for _, dest, _ in pack}) == len(pack), "Incomplete or duplicate full-gloss set")
    for src, dest, _ in pack:
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, dest)
    print(f"Bundled {len(pack)} verified pre-rendered synthetic full Mandarin glosses ({sum(n for _, _, n in pack)} bytes).")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("assets", type=Path)
    p.add_argument("bank", type=Path)
    a = p.parse_args()
    install(a.assets, a.bank)
