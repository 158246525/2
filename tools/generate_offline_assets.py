#!/usr/bin/env python3
"""Build candidate Kokoro offline speech. These are synthetic, not human recordings."""
import argparse
import io
import json
import re
import subprocess
from pathlib import Path

import numpy as np
import soundfile as sf
from kokoro import KModel, KPipeline

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
REPO = "hexgrad/Kokoro-82M-v1.1-zh"
VOICES = {"us": ("a", "af_maple"), "uk": ("b", "bf_vale"), "zh": ("z", "zf_001")}
POS = {
    "v": "动词", "n": "名词", "adj": "形容词", "adv": "副词", "prep": "介词",
    "conj": "连词", "pron": "代词", "num": "数词", "interj": "感叹词",
    "abbr": "缩写", "int": "感叹词", "det": "限定词", "vt": "及物动词", "vi": "不及物动词", "phr": "短语",
}

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--voice", choices=VOICES, required=True)
    parser.add_argument("--limit", type=int)
    args = parser.parse_args()
    model_dir = args.model_dir.resolve()
    code, voice = VOICES[args.voice]
    model = KModel(repo_id=REPO, config=str(model_dir / "config.json"),
                   model=str(model_dir / "kokoro-v1_1-zh.pth")).eval()
    pipeline = KPipeline(lang_code=code, repo_id=REPO, model=model, device="cpu")
    voice_file = str(model_dir / (voice + ".pt"))
    word_data = json.loads((ASSETS / "data/words.json").read_text(encoding="utf-8"))
    words = {re.sub(r"[^a-z0-9]+", "-", w["word"].strip().lower()): w for w in word_data}
    manifest = json.loads((ASSETS / "audio_manifest.json").read_text(encoding="utf-8"))["items"]

    def say(text):
        if not text.strip():
            raise ValueError("Empty speech text")
        clips = [r.audio.numpy() for r in pipeline(text, voice=voice_file, speed=.94) if r.audio is not None]
        if not clips:
            raise ValueError(f"No output: {text}")
        audio = np.concatenate(clips)
        if audio.size < 2400 or not np.isfinite(audio).all() or np.max(np.abs(audio)) < .015:
            raise ValueError(f"Invalid audio: {text}")
        return audio

    letters = {}
    gap = np.zeros(4080, np.float32)

    def spell(word):
        clips = []
        for ch in word.upper():
            if "A" <= ch <= "Z":
                if ch not in letters:
                    # Force the spoken letter name, including standalone A and I.
                    names = {"A": "ay", "B": "bee", "C": "see", "D": "dee", "E": "ee",
                             "F": "eff", "G": "jee", "H": "aitch", "I": "eye", "J": "jay",
                             "K": "kay", "L": "ell", "M": "em", "N": "en", "O": "oh",
                             "P": "pee", "Q": "cue", "R": "ar", "S": "ess", "T": "tee",
                             "U": "you", "V": "vee", "W": "double you", "X": "ex",
                             "Y": "why", "Z": "zed" if code == "b" else "zee"}
                    letters[ch] = say(names[ch] + ".")
                clips.extend([letters[ch], gap])
            elif ch in " '-":
                clips.append(gap)
            else:
                raise ValueError(f"Unhandled spelling character {ch!r} in {word}")
        return np.concatenate(clips)

    def save(path, source):
        output = args.output / path
        if output.is_file() and output.stat().st_size > 512:
            return
        output.parent.mkdir(parents=True, exist_ok=True)
        audio = source()
        wav = io.BytesIO()
        sf.write(wav, audio, 24000, format="WAV", subtype="PCM_16")
        part = output.with_suffix(".part")
        subprocess.run(["ffmpeg", "-nostdin", "-hide_banner", "-loglevel", "error", "-y",
                        "-i", "pipe:0", "-codec:a", "libmp3lame", "-b:a", "64k", "-f", "mp3",
                        str(part)], input=wav.getvalue(), check=True)
        part.replace(output)

    def words_of(text):
        return "".join(text) if isinstance(text, list) else text

    for index, entry in enumerate(manifest[: args.limit], 1):
        word = words[entry["wordId"]]
        spelling = word["word"]
        if args.voice == "zh":
            defs = "。".join(POS.get(d["pos"].lower().strip("."), "") + "，" + d["meaning"]
                            for d in word["definitions"]) + "。"
            save(entry["zh"]["definitions"], lambda: say(defs))
        else:
            save(entry[args.voice]["word"], lambda: say(spelling))
            save(entry[args.voice]["spelling"], lambda: spell(spelling))
        for paths, phrase in zip(entry["examples"], word["quotes"], strict=True):
            if args.voice == "zh":
                text = "".join(s["txt"] for s in phrase["quoteCnParts"])
                save(paths["chinese"], lambda: say(text))
            else:
                english = words_of(phrase["quoteEn"])
                save(paths["english" if args.voice == "us" else "englishUk"], lambda: say(english))
        if index <= 1 or index % 25 == 0:
            print(f"{args.voice}: {index}/{len(manifest)} {spelling}", flush=True)

if __name__ == "__main__":
    main()
