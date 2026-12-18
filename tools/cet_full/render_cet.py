#!/usr/bin/env python3
"""Render a deterministic shard of the complete CET speech bank."""
from __future__ import annotations

import argparse
import hashlib
import json
from pathlib import Path

import lameenc
import numpy as np
import sherpa_onnx as so


def sha256(path: Path) -> str:
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("part", help="us0..us5, uk0..uk5, or zh0..zh5")
    parser.add_argument("--model", type=Path, required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    language, shard = args.part[:2], int(args.part[2:])
    if language not in {"us", "uk", "zh"} or shard not in range(6):
        parser.error("invalid part")
    # The American default is the clean dictionary-style voice selected after comparing
    # warm learning-app delivery with concise dictionary pronunciation.  The same speaker
    # is also used by the packaged letter bank and sentence renderer.
    speaker = {"us": 16, "uk": 21, "zh": 3}[language]
    model_hash = sha256(args.model / "model.int8.onnx")
    plans = json.loads((args.assets / "offline_voice/plans.json").read_text())["entries"]
    manifest = json.loads((args.assets / "audio_manifest.json").read_text())["items"]
    routes = [row[language]["word"] if language != "zh" else row["zh"]["definitions"] for row in manifest]
    routes = routes[shard::6]
    engine = so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(
        kokoro=so.OfflineTtsKokoroModelConfig(
            model=str(args.model / "model.int8.onnx"),
            voices=str(args.model / "voices.bin"),
            tokens=str(args.model / "tokens.txt"),
        ), num_threads=2,
    )))
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    index = {}
    for number, route in enumerate(routes, 1):
        plan = plans[route]
        if plan["spelling"]:
            raise SystemExit(f"Unexpected spelling route: {route}")
        config = so.GenerationConfig()
        config.sid = speaker
        config.speed = .90 if language != "zh" else .94
        config.phoneme_codepoints = [[ord(c) for c in text] for text in plan["phones"]]
        result = engine.generate(text="", config=config)
        audio = np.asarray(result.samples, dtype=np.float32)
        if result.sample_rate != 24000 or audio.size < 2400 or not np.isfinite(audio).all() or abs(audio).max() < .012:
            raise SystemExit(f"Invalid speech: {route}")
        peak = float(abs(audio).max())
        rms = float(np.sqrt(np.mean(audio * audio)))
        audio *= min(.86 / peak, .115 / max(rms, 1e-5))
        audio = np.pad(audio, (1200, 3120))
        pcm = (audio.clip(-1, 1) * 32767).astype("<i2").tobytes()
        encoder = lameenc.Encoder()
        encoder.set_bit_rate(96)
        encoder.set_in_sample_rate(24000)
        encoder.set_channels(1)
        encoder.set_quality(2)
        encoded = encoder.encode(pcm) + encoder.flush()
        target = output / route
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(encoded)
        index[route] = {"sha256": sha256(target), "bytes": len(encoded), "spokenMs": len(audio) // 24}
        if number % 50 == 0:
            print(f"{args.part}: {number}/{len(routes)}", flush=True)
    (output / f"index-{args.part}.json").write_text(json.dumps({"part": args.part, "speaker": speaker, "model": model_hash, "clips": index}, sort_keys=True), encoding="utf-8")
    print(f"Rendered {len(routes)} clips for {args.part}")


if __name__ == "__main__":
    main()
