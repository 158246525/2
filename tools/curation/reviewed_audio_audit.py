"""Read back offline candidate sentences via ASR to flag, not certify, speech differences."""
import argparse
import json
from pathlib import Path
import re
import unicodedata

import numpy as np
import sherpa_onnx as so
from opencc import OpenCC
from pypinyin import Style, lazy_pinyin

zh_simplify=OpenCC("t2s")

p=argparse.ArgumentParser(description=__doc__)
p.add_argument("--assets",type=Path,required=True)
p.add_argument("--plans",type=Path,required=True)
p.add_argument("--words",type=Path,required=True)
p.add_argument("--speech-model",type=Path,required=True)
p.add_argument("--asr-model",type=Path,required=True)
p.add_argument("--output",type=Path,required=True)
p.add_argument("--backend",choices=("whisper","sense-voice"),default="whisper")
p.add_argument("word",nargs="+")
a=p.parse_args()
assets=a.assets
model=a.speech_model
asr=a.asr_model
manifest={i["wordId"]:i for i in json.loads((assets/'audio_manifest.json').read_bytes())['items']}
words={re.sub(r'[^a-z0-9]+','-',w['word'].lower().strip()):w for w in json.loads(a.words.read_bytes())}
plans=json.loads(a.plans.read_bytes())['entries']
unknown=[w for w in a.word if w not in words or 'followAlongExampleIndex' not in words[w]]
if unknown:
    p.error(f"No reviewed anchors for {unknown}")
tts=so.OfflineTts(so.OfflineTtsConfig(model=so.OfflineTtsModelConfig(kokoro=so.OfflineTtsKokoroModelConfig(
 model=str(model/'model.int8.onnx'),voices=str(model/'voices.bin'),tokens=str(model/'tokens.txt'),
 lexicon=str(model/'lexicon-us-en.txt'),data_dir=str(model/'espeak-ng-data'),
),num_threads=2)))
def recognizer(lang):
    if a.backend == 'sense-voice':
        return so.OfflineRecognizer.from_sense_voice(
            model=str(asr/'model.int8.onnx'),tokens=str(asr/'tokens.txt'),language=lang,num_threads=2,use_itn=False)
    return so.OfflineRecognizer.from_whisper(
 str(asr/'tiny-encoder.int8.onnx'),str(asr/'tiny-decoder.int8.onnx'),str(asr/'tiny-tokens.txt'),
 language=lang,num_threads=2,tail_paddings=300,
    )
recognizers={lang:recognizer(lang) for lang in ('en','zh')}

def normalized(text,lang):
    t=unicodedata.normalize('NFKC',text).lower().replace('’',"'")
    if lang=='zh':
        return [c for c in zh_simplify.convert(t) if c.isalnum()]
    return re.findall(r"[a-z]+(?:'[a-z]+)?|[0-9]+",t)

def distance(a,b):
    row=list(range(len(b)+1))
    for i,x in enumerate(a,1):
        nxt=[i]
        for j,y in enumerate(b,1):
            nxt.append(min(nxt[-1]+1,row[j]+1,row[j-1]+(x!=y)))
        row=nxt
    return row[-1]

out=[]
for w in a.word:
    item=words[w]
    idx=item['followAlongExampleIndex']
    q=item['quotes'][idx]
    files=manifest[w]['examples'][idx]
    en=''.join(q['quoteEn'])
    zh=''.join(t['txt'] for t in q['quoteCnParts'])
    for path,txt,lang in ((files['english'],en,'en'),(files['englishUk'],en,'en'),(files['chinese'],zh,'zh')):
        plan=plans[path]
        cfg=so.GenerationConfig();cfg.sid=plan['sid'];cfg.speed=.94
        cfg.phoneme_codepoints=[[ord(c) for c in chunk] for chunk in plan['phones']]
        clip=tts.generate(text='',config=cfg)
        raw=np.asarray(clip.samples,dtype=np.float32)
        assert len(raw)>=clip.sample_rate/10 and np.isfinite(raw).all() and abs(raw).max()>.015,(w,path)
        recog=recognizers[lang];s=recog.create_stream()
        s.accept_waveform(clip.sample_rate,np.pad(raw,(clip.sample_rate//5,clip.sample_rate*3//5)))
        recog.decode_stream(s)
        expected=normalized(txt,lang); got=normalized(s.result.text.strip(),lang)
        assert expected
        row=dict(path=path,reference=txt,asr=s.result.text.strip(),errors=distance(expected,got),units=len(expected),seconds=round(len(raw)/clip.sample_rate,2))
        if lang=='zh':
            pinyin=lambda letters:lazy_pinyin(''.join(letters),style=Style.TONE3,neutral_tone_with_five=True)
            row['pinyin_errors']=distance(pinyin(expected),pinyin(got))
        out.append(row)
        print(json.dumps(row,ensure_ascii=False),flush=True)
        a.output.write_text(json.dumps(out,ensure_ascii=False,indent=2)+'\n')
