#!/usr/bin/env python3
"""Künstler-Katalog für die Suche in Domi TV.

Künstler = die aus deinen YouTube-Music-Playlists + deinem Verlauf (tools/artist_seeds.json)
          + ähnliche Künstler deiner meistgehörten.
Pro Künstler seine Songs (YouTube Music: "Songs"-Liste des Künstlers, bis PER_ARTIST).
Ergebnis: app/src/main/assets/catalog.json  {"artists":[{"n":Name,"s":[[videoId,Titel],…]}]}
Gecacht in tools/catalog_cache.json, pro Lauf werden höchstens MAX_FETCH Künstler neu geholt.
"""
import datetime, json, os, sys, time

sys.path.insert(0, os.path.dirname(__file__))
from songs import ARTISTS, norm  # noqa: E402
from ytm import make_client  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "app", "src", "main", "assets", "catalog.json")
PL = os.path.join(HERE, "..", "app", "src", "main", "assets", "playlists.json")
SEEDS = os.path.join(HERE, "artist_seeds.json")
CACHE = os.path.join(HERE, "catalog_cache.json")
MAX_ARTISTS = 220
PER_ARTIST = 60
REFRESH_DAYS = 10
MAX_FETCH = 70


def seeds():
    counts = {}
    if os.path.exists(SEEDS):
        for k, v in json.load(open(SEEDS)).items():
            counts[k] = counts.get(k, 0) + v
    if os.path.exists(PL):
        for p in json.load(open(PL)).get("lists", []):
            for t in p.get("tracks", []):
                for a in (t[2] or "").replace(" & ", ", ").split(","):
                    a = a.strip()
                    if a and len(a) < 60:
                        counts[a] = counts.get(a, 0) + 1
    return [k for k, _ in sorted(counts.items(), key=lambda x: -x[1])]


def fetch(yt, name):
    res = yt.search(name, filter="artists", limit=5) or []
    pick = None
    for r in res:
        if norm(r.get("artist") or r.get("title") or "") == norm(name):
            pick = r; break
    if not pick and res:
        pick = res[0]
    if not pick or not pick.get("browseId"):
        return None
    a = yt.get_artist(pick["browseId"])
    sec = a.get("songs") or {}
    tracks = []
    if sec.get("browseId"):
        try:
            tracks = (yt.get_playlist(sec["browseId"], limit=PER_ARTIST) or {}).get("tracks") or []
        except Exception:
            tracks = []
    if not tracks:
        tracks = sec.get("results") or []
    songs, seen = [], set()
    for t in tracks:
        vid = t.get("videoId")
        if not vid or vid in seen:
            continue
        seen.add(vid)
        songs.append([vid, t.get("title") or ""])
        if len(songs) >= PER_ARTIST:
            break
    related = [x.get("title") for x in ((a.get("related") or {}).get("results") or []) if x.get("title")][:8]
    return {"name": a.get("name") or name, "songs": songs, "related": related, "at": datetime.date.today().isoformat()}


def main():
    yt = make_client()
    if yt is None:
        from ytmusicapi import YTMusic
        yt = YTMusic()
    cache = json.load(open(CACHE)) if os.path.exists(CACHE) else {}
    own = {norm(a) for a in ARTISTS}
    base = [n for n in seeds() if norm(n) not in own]
    queue = base[:150]
    # ähnliche Künstler deiner meistgehörten (eigene Rapper eingeschlossen)
    for n in ARTISTS[:6] + base[:30]:
        queue += (cache.get(n) or {}).get("related", [])
    names, seen = list(ARTISTS[:6]), set(own)
    for n in queue:
        k = norm(n)
        if k and k not in seen:
            seen.add(k)
            names.append(n)
    today = datetime.date.today()
    fetched = 0
    for n in names[:MAX_ARTISTS + 6]:
        c = cache.get(n)
        stale = not c or (today - datetime.date.fromisoformat(c["at"])).days >= REFRESH_DAYS
        if not stale or fetched >= MAX_FETCH:
            continue
        try:
            got = fetch(yt, n)
            fetched += 1
            if got:
                cache[n] = got
            time.sleep(0.3)
        except Exception as e:
            print("  Katalog:", n, "fehlgeschlagen:", repr(e)[:100])
    out, done = [], set(own)
    for n in names:
        c = cache.get(n)
        if not c or len(c.get("songs", [])) < 3:
            continue
        k = norm(c["name"])
        if k in done:
            continue
        done.add(k)
        out.append({"n": c["name"], "s": c["songs"]})
        if len(out) >= MAX_ARTISTS:
            break
    json.dump(cache, open(CACHE, "w"), ensure_ascii=False, separators=(",", ":"))
    json.dump({"artists": out}, open(OUT, "w"), ensure_ascii=False, separators=(",", ":"))
    print("Katalog:", len(out), "Künstler,", fetched, "neu geholt")


if __name__ == "__main__":
    try:
        main()
    except Exception as e:
        import traceback
        print("Katalog: Fehler –", repr(e)[:300])
        traceback.print_exc(limit=3)
