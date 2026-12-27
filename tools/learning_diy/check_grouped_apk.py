#!/usr/bin/env python3
import json, sys, zipfile
from pathlib import Path
sys.path.insert(0, str(Path(__file__).parent))
from prepare_grouped import groups
with zipfile.ZipFile(sys.argv[1]) as z:
    read=lambda p: json.loads(z.read("assets/"+p))
    words=read("data/words.json")
    manifest=read("data/grouped_meanings.json")
    plans=read("offline_voice/grouped_plans.json")
    assert set(manifest)=={w["id"] for w in words}
    for w in words:
        expected=groups(w)
        actual=manifest[w["id"]]
        assert len(expected)==len(actual), w["id"]
        for (pos, meanings), row in zip(expected,actual):
            assert row["pos"]==pos and len(row["senses"])==len(meanings), w["id"]
            for path in [row["label"]]+row["senses"]:
                assert path in plans and plans[path]["sid"]==9 and plans[path]["phones"], (w["id"],path)
    stats=read("data/sentence_coverage.json")
    routes=read("data/card_routes.json")
    audio_map={x["wordId"]:x for x in read("audio_manifest.json")["items"]}
    assert stats["words"] == stats["withRotation"] == len(words)
    assert len(routes)==stats["audioCards"]
    for w in words:
        q=w["quotes"]
        assert len({c["quoteEn"].strip().casefold() for c in q})>=2, w["id"]
        examples=audio_map[w["id"]]["examples"]
        assert len(q)==len(examples) and 0<=w["followAlongExampleIndex"]<len(q)
        for ex in examples:
            for k,sid in [("english",16),("englishUk",26),("chinese",9)]:
                plan=plans[ex[k]]
                assert plan["sid"]==sid and plan["phones"]
    for card in read("data/daily_cards_verified.json"):
        assert card["id"] in routes and card["source"] and card["url"].startswith("https://")
    print("Verified packaged sentence coverage:",stats)
    for sid in [0,16,26]:
        assert len(z.read(f"assets/offline_voice/letters-{sid}.wrlb"))>10000
    print(f"Verified grouped playback coverage for {len(words)} words and {len(plans)} reusable speech units")
