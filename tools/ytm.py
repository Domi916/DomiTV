#!/usr/bin/env python3
"""YouTube-Music-Verlauf für den Rückblick (läuft täglich in GitHub Actions).

Login: GitHub-Secret YTM_HEADERS = "Copy as cURL (bash)" oder "Copy request headers" einer
music.youtube.com-Anfrage. Gespeichert werden NUR Songs deiner Rapper (Datum, Video-ID, Rapper, Titel)
in app/src/main/assets/ytm.json – die App holt die Datei täglich und zählt sie im Rückblick mit.
"""
import json, os, re, sys, datetime

sys.path.insert(0, os.path.dirname(__file__))
from songs import ARTISTS, norm  # noqa: E402

OUT = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "ytm.json")


def headers_from(raw):
    h = {}
    if raw.lstrip().startswith("curl"):
        for k, v in re.findall(r"-H\s+'([^:']+):\s?([^']*)'", raw):
            h[k.strip().lower()] = v
        m = re.search(r"(?:-b|--cookie)\s+'([^']*)'", raw)
        if m:
            h["cookie"] = m.group(1)
    else:
        for line in raw.splitlines():
            if ":" in line and not line.startswith(":"):
                k, v = line.split(":", 1)
                h[k.strip().lower()] = v.strip()
    return h


def own_history(yt):
    from ytmusicapi.navigation import nav, SINGLE_COLUMN_TAB, SECTION_LIST
    from ytmusicapi.parsers.playlists import parse_playlist_items
    resp = yt._send_request("browse", {"browseId": "FEmusic_history"})
    sections = nav(resp, SINGLE_COLUMN_TAB + SECTION_LIST, True) or []
    out = []
    for sec in sections:
        shelf = sec.get("musicShelfRenderer")
        if not shelf:
            import re as _re
            txt = " | ".join(_re.findall(r'"text":\s*"([^"]{2,80})"', json.dumps(sec)))[:300]
            print("   Abschnitt übersprungen:", list(sec.keys())[:3], txt)
            continue
        title = ""
        try:
            title = shelf["title"]["runs"][0]["text"]
        except Exception:
            pass
        try:
            items = parse_playlist_items(shelf.get("contents") or [])
        except Exception as e:
            print("   Abschnitt nicht lesbar:", title, repr(e)[:80]); continue
        for it in items:
            it["played"] = title
            out.append(it)
    return out


def make_client():
    """YTMusic mit deinem Login (Secret YTM_HEADERS), sonst None."""
    raw = os.environ.get("YTM_HEADERS", "")
    if not raw.strip():
        return None
    h = headers_from(raw)
    if "cookie" not in h:
        return None
    from ytmusicapi import YTMusic
    auth = {
        "accept": "*/*",
        "accept-language": h.get("accept-language", "en-US,en;q=0.9"),
        "content-type": "application/json",
        "cookie": h["cookie"],
        "origin": "https://music.youtube.com",
        "x-origin": "https://music.youtube.com",
        "user-agent": h.get("user-agent", "Mozilla/5.0"),
        "x-goog-authuser": h.get("x-goog-authuser", "0"),
        "authorization": h.get("authorization", "SAPISIDHASH 0_0"),
    }
    path = "/tmp/ytm_browser.json"
    json.dump(auth, open(path, "w"))
    return YTMusic(path)


SEEDS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "artist_seeds.json")


def remember_artists(hist):
    """Welche Künstler du hörst (für die Künstler-Suche in Domi TV)."""
    seeds = json.load(open(SEEDS)) if os.path.exists(SEEDS) else {}
    seen = set()
    for it in hist:
        if not it.get("videoId") or it["videoId"] in seen:
            continue
        seen.add(it["videoId"])
        for ar in it.get("artists") or []:
            n = (ar.get("name") or "").strip()
            if n and len(n) < 60:
                seeds[n] = seeds.get(n, 0) + 1
    json.dump(seeds, open(SEEDS, "w"), ensure_ascii=False, indent=0)


def main():
    raw = os.environ.get("YTM_HEADERS", "")
    if not raw.strip():
        print("YouTube Music: kein Login (Secret YTM_HEADERS fehlt) – übersprungen")
        return
    h = headers_from(raw)
    if "cookie" not in h:
        print("YouTube Music: im Secret fehlt das Cookie"); return
    from ytmusicapi import YTMusic
    import ytmusicapi
    print("ytmusicapi", getattr(ytmusicapi, "__version__", "?"))
    auth = {
        "accept": "*/*",
        "accept-language": h.get("accept-language", "en-US,en;q=0.9"),
        "content-type": "application/json",
        "cookie": h["cookie"],
        "origin": "https://music.youtube.com",
        "x-origin": "https://music.youtube.com",
        "user-agent": h.get("user-agent", "Mozilla/5.0"),
        "x-goog-authuser": h.get("x-goog-authuser", "0"),
        # wird von ytmusicapi aus dem SAPISID-Cookie neu berechnet, muss aber vorhanden sein
        "authorization": h.get("authorization", "SAPISIDHASH 0_0"),
    }
    path = "/tmp/ytm_browser.json"
    json.dump(auth, open(path, "w"))
    yt = YTMusic(path)
    try:
        hist = yt.get_history()
    except Exception as e:
        # ytmusicapi bricht ab, wenn YouTube Music einen unbekannten Abschnitt im Verlauf zeigt -> selbst auslesen
        print("YouTube Music: get_history fehlgeschlagen (", repr(e)[:80], ") – lese Verlauf selbst")
        hist = own_history(yt)
    print("YouTube Music: Verlauf", len(hist), "Einträge")
    try:
        remember_artists(hist)
    except Exception as e:
        print("YouTube Music: Künstler merken fehlgeschlagen –", repr(e)[:100])

    today = datetime.date.today()
    day_of = {"today": today, "yesterday": today - datetime.timedelta(days=1)}
    data = json.load(open(OUT)) if os.path.exists(OUT) else {"days": {}}
    names = {norm(a): a for a in ARTISTS}
    added = 0
    for it in hist:
        d = day_of.get((it.get("played") or "").strip().lower())
        if d is None:
            continue                      # nur Heute/Gestern – ältere sind schon gezählt
        who = None
        for ar in it.get("artists") or []:
            if norm(ar.get("name")) in names:
                who = names[norm(ar.get("name"))]; break
        if not who or not it.get("videoId"):
            continue
        lst = data["days"].setdefault(d.isoformat(), [])
        if any(x[0] == it["videoId"] for x in lst):
            continue
        lst.append([it["videoId"], who, it.get("title") or ""])
        added += 1
    # nur ~400 Tage behalten
    cut = (today - datetime.timedelta(days=400)).isoformat()
    data["days"] = {k: v for k, v in sorted(data["days"].items()) if k >= cut}
    json.dump(data, open(OUT, "w"), ensure_ascii=False, separators=(",", ":"))
    print("YouTube Music:", added, "neue Songs deiner Rapper")
    try:
        export_playlists(yt)
    except Exception as e:
        print("YouTube Music: Playlists fehlgeschlagen –", repr(e)[:200])


PL_OUT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app", "src", "main", "assets", "playlists.json")


def export_playlists(yt):
    """Deine YouTube-Music-Playlists (Name + Songs) für die Reihe "Deine Musik" in Domi TV."""
    lists = yt.get_library_playlists(limit=60) or []
    out = []
    for pl in lists[:40]:
        pid = pl.get("playlistId")
        if not pid or pid in ("SE",):          # "Später ansehen"/Folgen überspringen
            continue
        try:
            full = yt.get_playlist(pid, limit=500)
        except Exception as e:
            print("  Playlist", pl.get("title"), "fehlgeschlagen:", repr(e)[:80])
            continue
        tracks = []
        for t in full.get("tracks") or []:
            vid = t.get("videoId")
            if not vid or t.get("isAvailable") is False:
                continue
            artist = ", ".join(a.get("name", "") for a in (t.get("artists") or []) if a.get("name"))
            tracks.append([vid, t.get("title") or "", artist])
        if len(tracks) < 2:
            continue
        thumbs = pl.get("thumbnails") or full.get("thumbnails") or []
        out.append({"id": pid, "title": pl.get("title") or full.get("title") or "Playlist",
                    "thumb": thumbs[-1]["url"] if thumbs else "", "tracks": tracks})
    json.dump({"lists": out}, open(PL_OUT, "w"), ensure_ascii=False, separators=(",", ":"))
    print("YouTube Music:", len(out), "Playlists gespeichert")


if __name__ == "__main__":
    try:
        main()
    except Exception as e:   # Login abgelaufen o. ä. – nicht den ganzen Lauf abbrechen
        import traceback
        print("YouTube Music: Fehler –", type(e).__name__, repr(e)[:300])
        traceback.print_exc(limit=3)
