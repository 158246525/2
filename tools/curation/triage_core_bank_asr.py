"""Recognizer triage on the prerecorded core bank, not a pronunciation/accent acceptance test."""
import argparse,gzip,json,random,re,unicodedata
from pathlib import Path
from collections import defaultdict
import numpy as np
import sherpa_onnx as so
import soundfile as sf
from opencc import OpenCC
from pypinyin import Style,lazy_pinyin

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("assets",type=Path)
p.add_argument("model",type=Path)
p.add_argument("--output",type=Path,required=True)
p.add_argument("--sample",type=int,default=30)
a=p.parse_args()
data=json.loads((a.assets/'data/words.json').read_bytes())
words={re.sub(r"[^a-z0-9]+","-",r["word"].strip().lower()):r for r in data}
manifest=json.loads((a.assets/"audio_manifest.json").read_bytes())
rows={r["wordId"]:r for r in manifest["items"]}
picked=sorted(random.Random(42137).sample(sorted(words),a.sample))
simplify=OpenCC('t2s')
def n(s,lang):
    t=unicodedata.normalize("NFKC",s).lower().replace("’","'")
    if lang=="zh":
        return ''.join(c for c in simplify.convert(t) if c.isalnum())
    return ''.join(re.findall(r"[a-z0-9]+",t))
def py(s):
    return lazy_pinyin(s,style=Style.TONE3,neutral_tone_with_five=True)
stats=defaultdict(lambda:dict(total=0,exact=0,pronunciation_text_match=0,uncertain=0))
out=[]
for v,lang in (("us","en"),("uk","en"),("zh","zh")):
    recog=so.OfflineRecognizer.from_sense_voice(model=str(a.model/"model.int8.onnx"),tokens=str(a.model/"tokens.txt"),
        language=lang,num_threads=2,use_itn=False)
    for w in picked:
        route=f"audio/zh/{w}/core.mp3" if v=="zh" else rows[w][v]["word"]
        expected=words[w]["followAlongGloss"] if lang=="zh" else words[w]["word"]
        samples,sr=sf.read(a.assets/route,dtype="float32")
        assert sr==24000 and samples.ndim==1
        # Add a short neutral guard interval outside the decoded recording.
        samples=np.pad(samples,(3600,7200))
        stream=recog.create_stream()
        stream.accept_waveform(sr,samples)
        recog.decode_stream(stream)
        got=stream.result.text.strip()
        e,g=n(expected,lang),n(got,lang)
        exact=e==g
        approx=exact or (lang=="zh" and bool(g) and py(e)==py(g))
        stats[v]["total"]+=1
        stats[v]["exact"]+=exact
        stats[v]["pronunciation_text_match"]+=approx
        stats[v]["uncertain"]+=not approx
        out.append(dict(voice=v,route=route,expected=expected,recognized=got,exact=exact,phonetic_text_match=approx))
print(json.dumps(stats,ensure_ascii=False,indent=2))
a.output.write_text(json.dumps(out,ensure_ascii=False,indent=2)+"\n")
