#!/usr/bin/env python3
"""Exercise real Compose controls and check Media3 playback after rapid competing taps."""
import os, re, subprocess, time
from pathlib import Path
from xml.etree import ElementTree as ET
out=Path(os.environ["RUNNER_TEMP"])/"diy-evidence"
out.mkdir(exist_ok=True)
pkg="com.wordrecall.ttshybrid"
def adb(*args):
    return subprocess.check_output(["adb",*args],timeout=25)
def snapshot(name="ui"):
    for attempt in range(4):
        try:
            adb("shell","uiautomator","dump","/sdcard/diy.xml")
            raw=adb("shell","cat","/sdcard/diy.xml")
            (out/(name+".xml")).write_bytes(raw)
            return list(ET.fromstring(raw).iter("node"))
        except Exception:
            if attempt==3: raise
            time.sleep(1)
def bounds(n):
    a,b,c,d=map(int,re.findall(r"\d+",n.get("bounds","")))
    return (a+c)//2,(b+d)//2
def hit(n):
    x,y=bounds(n)
    adb("shell","input","tap",str(x),str(y))
def find(text, nodes=None):
    for n in nodes if nodes is not None else snapshot():
        if n.get("text")==text or n.get("content-desc")==text:
            return n
    raise AssertionError("Control not visible: "+text)
def tap(text):
    hit(find(text)); time.sleep(.5)
def scroll_to(text):
    for i in range(6):
        nodes=snapshot()
        try: return find(text,nodes)
        except AssertionError: adb("shell","input","swipe","900","1500","900","600","300")
    raise AssertionError("Control not found after scrolling: "+text)
try:
    adb("shell","input","keyevent","KEYCODE_WAKEUP")
    adb("shell","wm","dismiss-keyguard")
    adb("shell","am","start","-W","-n",pkg+"/com.wordrecall.app.MainActivity")
    for attempt in range(12):
        nodes=snapshot("learning-card")
        if any(n.get("content-desc")=="点读单词" for n in nodes): break
        start=next((n for n in nodes if n.get("content-desc")=="开始本轮单词学习"),None)
        if start is not None: hit(start)
        else: adb("shell","input","swipe","870","650","870","1470","300")
        time.sleep(1)

    word=find("点读单词",nodes)
    spell=find("拼写",nodes)
    wx,wy=bounds(word); sx,sy=bounds(spell)
    adb("logcat","-c")
    adb("shell","input","tap",str(sx),str(sy))
    time.sleep(.1)
    adb("shell","input","tap",str(wx),str(wy))
    time.sleep(8)
    log=adb("logcat","-d","-s","WordRecallPlayback:D","*:S").decode(errors="replace")
    (out/"rapid-taps.log").write_text(log)
    kinds=re.findall(r"playing queue=\d+ step=\d+ kind=(\w+)",log)
    assert kinds and kinds[-1]=="WORD", kinds
    word_index=max(i for i,k in enumerate(kinds) if k=="WORD")
    assert "SPELLING" not in kinds[word_index+1:], kinds
    tap("设置")
    hit(scroll_to("自定义播放、节奏与卡片")); time.sleep(.6)
    tap("卡片")
    nodes=snapshot("card-options")
    label=next(n for n in nodes if n.get("text","").startswith("卡片字号"))
    sliders=[n for n in nodes if n.get("class")=="android.widget.SeekBar"]
    assert sliders, "Font slider missing"
    x1,y1,x2,y2=map(int,re.findall(r"\d+",sliders[0].get("bounds","")))
    adb("shell","input","swipe",str((x1+x2)//2),str((y1+y2)//2),str(x2-8),str((y1+y2)//2),"300")
    time.sleep(.8)
    prefs=adb("shell","run-as",pkg,"cat","shared_prefs/playback_options.xml").decode()
    (out/"options-persisted.xml").write_text(prefs)
    size=re.search(r'name="diy_font" value="(\d+)"',prefs)
    assert size and int(size.group(1))>=25, prefs
    tap("完成")
    tap("内容")
    nodes=snapshot("content")
    # Open an actual vocabulary row, not merely the heading or search box.
    candidates=[n for n in nodes if re.fullmatch(r"[A-Za-z][A-Za-z '-]+",n.get("text",""))]
    assert candidates, "No word rows"
    hit(candidates[0]); time.sleep(.6)
    nodes=snapshot("word-detail")
    assert any(n.get("text")=="单词内容" for n in nodes)
    assert any(n.get("content-desc")=="点读单词" for n in nodes)
    assert any(n.get("text")=="自定义" for n in nodes)
    (out/"screen.png").write_bytes(adb("exec-out","screencap","-p"))
    print("Passed rapid interrupt, live preference persistence, content-card opening and per-part controls.")
except Exception:
    try: snapshot("failure")
    except Exception: pass
    (out/"failure-logcat.txt").write_bytes(adb("logcat","-d","-t","500"))
    raise
