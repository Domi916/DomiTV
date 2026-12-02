#!/usr/bin/env python3
"""Unreleased Songs (Leaks) deiner Rapper für den Shuffle.

Sucht auf YouTube nach "<Rapper> unreleased / leak", behält nur echte Songs
(Rapper steht als Künstler im Titel, kein Snippet/Type Beat/Remix/Compilation, normale Songlänge),
nimmt pro Song nur den meistgesehenen Upload und lässt Songs weg, die inzwischen offiziell erschienen sind.
Ergebnis: app/src/main/assets/songs/<slug>.unreleased.txt  (id|Rapper - Song (Unreleased))
Gesucht wird höchstens alle REFRESH_DAYS Tage pro Rapper (tools/unreleased_cache.json).
"""
import datetime, json, os, sys

sys.path.insert(0, os.path.dirname(__file__))
from songs import norm, slug  # noqa: E402
from leaks import BAD, LEAK, OWN, credited, official_keys, search, song_name  # noqa: E402

ROOT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "songs")
CACHE = os.path.join(os.path.dirname(__file__), "unreleased_cache.json")
PER_RAPPER = 60
REFRESH_DAYS = 3
FORCE = "--force" in sys.argv


def collect(name):
    res = []
    for q, n in ((f"{name} unreleased", 100), (f"{name} leak", 60), (f"{name} unreleased song", 60), (f"{name} leaked song", 40)):
        res += search(q, n, False)
    official = official_keys(name)
    best = {}
    why = {}
    for e in res:
        t = e.get("title") or ""
        vid = e.get("id") or ""
        if len(vid) != 11:
            continue
        if not LEAK.search(t):
            why["kein Leak"] = why.get("kein Leak", 0) + 1; continue
        if BAD.search(t):
            why["Snippet/Remix/…"] = why.get("Snippet/Remix/…", 0) + 1; continue
        if not credited(t, name):
            why["anderer Künstler"] = why.get("anderer Künstler", 0) + 1; continue
        d = e.get("duration")
        if d and (d < 70 or d > 420):
            why["Länge"] = why.get("Länge", 0) + 1; continue
        song = song_name(t, name)
        key = norm(song)
        if len(key) < 2:
            continue
        if key in official:
            why["schon offiziell"] = why.get("schon offiziell", 0) + 1; continue
        views = e.get("view_count") or 0
        if key not in best or views > best[key]["views"]:
            best[key] = {"id": vid, "song": song, "views": views}
    out = sorted(best.values(), key=lambda x: -x["views"])[:PER_RAPPER]
    print(f"  {name}: {len(res)} Treffer -> {len(out)} Unreleased", "| aussortiert:", why, flush=True)
    return out


def main():
    cache = json.load(open(CACHE)) if os.path.exists(CACHE) else {}
    today = datetime.date.today()
    for name in OWN:
        c = cache.get(name)
        fresh = c and (today - datetime.date.fromisoformat(c["at"])).days < REFRESH_DAYS
        if not fresh or FORCE:
            got = collect(name)
            # mit den bisher gefundenen zusammenlegen: die Liste wächst mit der Zeit
            merged = {norm(x["song"]): x for x in (c or {}).get("songs", [])}
            for x in got:
                k = norm(x["song"])
                if k not in merged or x["views"] > merged[k]["views"]:
                    merged[k] = x
            songs_all = sorted(merged.values(), key=lambda x: -x["views"])[:PER_RAPPER + 40]
            cache[name] = {"at": today.isoformat(), "songs": songs_all}
        songs = cache.get(name, {}).get("songs", [])
        # inzwischen offiziell erschienen? -> raus
        official = official_keys(name)
        songs = [s for s in songs if norm(s["song"]) not in official]
        path = os.path.join(ROOT, slug(name) + ".unreleased.txt")
        with open(path, "w", encoding="utf-8") as f:
            for s in songs:
                f.write(f'{s["id"]}|{name} - {s["song"]} (Unreleased)\n')
    json.dump(cache, open(CACHE, "w"), ensure_ascii=False, indent=0)


if __name__ == "__main__":
    main()
