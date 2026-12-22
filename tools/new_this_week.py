#!/usr/bin/env python3
"""Builds the launcher's "New this week" list for India. Standard library only.

TMDB (streaming data by JustWatch) says which titles each app has. A daily run compares that with
the previous run, so a title's first appearance is its arrival date. Watchmode adds the link that
opens the title inside its app. Keys come from TMDB_KEY / WATCHMODE_KEY, or from keys.txt (gitignored).

  python tools/new_this_week.py --check   coverage report, writes nothing
  python tools/new_this_week.py           updates feed/state.json; on Fridays (India) also feed/new-this-week.json
  python tools/new_this_week.py --publish  updates both now
"""
import argparse, datetime as dt, json, os, re, sys, time, urllib.error, urllib.parse, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
REGION = "IN"
LANGS = {"en": "English", "ml": "Malayalam", "hi": "Hindi", "ta": "Tamil", "te": "Telugu",
         "kn": "Kannada", "bn": "Bengali", "mr": "Marathi", "ko": "Korean"}
# id: (name on the TV, TMDB provider names, Watchmode source names), names normalised by norm()
APPS = {
    "netflix": ("Netflix", {"netflix"}, {"netflix"}),
    "prime": ("Prime Video", {"amazonprimevideo", "primevideo"}, {"amazonprime", "amazonprimevideo", "primevideo"}),
    "hotstar": ("JioHotstar", {"jiohotstar", "hotstar", "disneyplushotstar"}, {"jiohotstar", "hotstar", "disneyhotstar", "disneyplushotstar"}),
    "zee5": ("ZEE5", {"zee5"}, {"zee5"}),
}
DAYS = 7            # length of the list
LOOKBACK = 540      # only titles released in the last 18 months count as new arrivals
MAX_ITEMS = 60


def norm(s):
    return re.sub(r"[^a-z0-9]", "", s.lower().replace("+", "plus"))


def load_keys(path=ROOT / "keys.txt"):
    keys = {k: os.environ.get(k, "").strip() for k in ("TMDB_KEY", "WATCHMODE_KEY")}
    if path.exists():
        for line in path.read_text(encoding="utf-8-sig").splitlines():
            k, sep, v = line.partition("=")
            if sep and k.strip() in keys and not keys[k.strip()]:
                keys[k.strip()] = v.strip().strip('"')
    missing = [k for k, v in keys.items() if not v]
    if missing:
        sys.exit("Missing key: " + ", ".join(missing))
    return keys


class Api:
    """GET with retries. Errors never show the URL, because a TMDB v3 key travels in it."""

    def __init__(self, keys):
        self.keys = keys

    def _get(self, name, url, headers):
        for attempt in range(4):
            try:
                req = urllib.request.Request(url, headers={"Accept": "application/json", "User-Agent": "tv-launcher", **headers})
                with urllib.request.urlopen(req, timeout=20) as r:
                    return json.load(r)
            except urllib.error.HTTPError as e:
                if e.code == 404:
                    return None
                if e.code not in (429, 500, 502, 503, 504) or attempt == 3:
                    raise RuntimeError(f"{name} answered HTTP {e.code}") from None
            except (urllib.error.URLError, TimeoutError, ConnectionError):
                if attempt == 3:
                    raise RuntimeError(f"{name} could not be reached") from None
            time.sleep(2 ** attempt)

    def tmdb(self, path, **q):
        # api.tmdb.org is TMDB's second address; some Indian providers reset api.themoviedb.org.
        key, headers = self.keys["TMDB_KEY"], {}
        if len(key) > 40:                       # read access token
            headers["Authorization"] = "Bearer " + key
        else:                                   # v3 API key
            q["api_key"] = key
        return self._get("TMDB", f"https://api.tmdb.org/3{path}?{urllib.parse.urlencode(q)}", headers)

    def watchmode(self, path, **q):
        return self._get("Watchmode", f"https://api.watchmode.com/v1{path}?{urllib.parse.urlencode(q)}",
                         {"X-API-Key": self.keys["WATCHMODE_KEY"]})


def provider_ids(api, kind):
    found = {}
    for p in (api.tmdb(f"/watch/providers/{kind}", watch_region=REGION) or {}).get("results", []):
        for app, (_, names, _) in APPS.items():
            if norm(p["provider_name"]) in names:
                found.setdefault(app, []).append(p["provider_id"])
    return found


def catalogue(api, today, returning=False):
    """{key: {"app", "kind", "id", "date", "pop", "lang"}} for every recent title in the four apps.

    returning=True instead lists series, however old, with an episode in the last week."""
    out = {}
    for kind, field in [("tv", "air_date")] if returning else [("movie", "primary_release_date"), ("tv", "first_air_date")]:
        date_key = "release_date" if kind == "movie" else "first_air_date"
        for app, ids in provider_ids(api, kind).items():
            def fetch(page):
                return api.tmdb(f"/discover/{kind}", watch_region=REGION, page=page, sort_by="popularity.desc",
                                with_watch_providers="|".join(map(str, ids)),
                                with_watch_monetization_types="flatrate|free|ads",
                                with_original_language="|".join(LANGS),
                                **{field + ".gte": today - dt.timedelta(DAYS - 1 if returning else LOOKBACK),
                                   field + ".lte": today}) or {}
            first = fetch(1)
            with ThreadPoolExecutor(6) as pool:
                rest = list(pool.map(fetch, range(2, min(first.get("total_pages", 1), 100) + 1)))
            for r in [first, *rest]:
                for t in r.get("results", []):
                    out[f"{kind}:{t['id']}:{app}"] = {"app": app, "kind": kind, "id": t["id"], "date": t.get(date_key) or "",
                                                      "pop": t.get("popularity", 0), "lang": t["original_language"]}
    return out


def update_state(state, cat, today):
    """Records when each title was first seen. The first run is only a baseline: its titles are not "new"."""
    seen, baseline = state.setdefault("seen", {}), not state.get("seen")
    for k in cat:
        if k not in seen:
            seen[k] = "" if baseline else today.isoformat()
    state["updated"] = today.isoformat()
    return state


def arrivals(state, cat, today):
    """[(key, arrival date)] of the last DAYS days: first seen then, or released then (first-run originals)."""
    start = (today - dt.timedelta(DAYS - 1)).isoformat()
    out = []
    for k, t in cat.items():
        day = max(d for d in (state["seen"].get(k, ""), t["date"] if t["date"] <= today.isoformat() else ""))
        if day >= start:
            out.append((k, day))
    out.sort(key=lambda x: -cat[x[0]]["pop"])
    return out[:MAX_ITEMS]


def new_seasons(api, cat, today):
    """Returning series: an older show whose latest season started this week. Checks the 60 most popular."""
    start, out = (today - dt.timedelta(DAYS - 1)).isoformat(), {}
    shows = sorted((t["pop"], t["id"]) for t in cat.values() if t["kind"] == "tv" and t["date"] < start)
    for show in list(dict.fromkeys(i for _, i in reversed(shows)))[:60]:
        for s in (api.tmdb(f"/tv/{show}") or {}).get("seasons", []):
            if s.get("season_number", 0) > 1 and start <= (s.get("air_date") or "") <= today.isoformat():
                out[show] = (s["season_number"], s["air_date"])
    return out


def links(api, kind, tmdb_id):
    out = {}
    for s in api.watchmode(f"/title/{kind}-{tmdb_id}/sources/", regions=REGION) or []:
        if s.get("region") != REGION or s.get("type") not in ("sub", "free"):
            continue
        for app, (_, _, names) in APPS.items():
            url = s.get("web_url") or ""
            if norm(s.get("name", "")) in names and url.startswith("https://"):
                out.setdefault(app, "" if app == "zee5" and "/0-1-" in url else url)   # ZEE5: 0-1- is one episode
    return out


def trailer(videos):
    vids = [v for v in videos if v.get("site") == "YouTube" and v.get("type") in ("Trailer", "Teaser")]
    vids.sort(key=lambda v: (v["type"] != "Trailer", not v.get("official")))
    return vids[0]["key"] if vids else ""


def describe(api, t, day, season, url):
    d = api.tmdb(f"/{t['kind']}/{t['id']}", append_to_response="videos", include_video_language=",".join([*LANGS, "null"])) or {}
    if not d:
        return None
    movie = t["kind"] == "movie"
    return {"id": f"{t['kind']}:{t['id']}:{t['app']}", "title": d.get("title") or d.get("name") or "", "app": t["app"],
            "lang": t["lang"], "type": t["kind"], "season": season or 0, "date": day,
            "minutes": (d.get("runtime") or 0) if movie else 0, "episodes": 0 if movie else d.get("number_of_episodes") or 0,
            "about": d.get("overview") or "", "poster": d.get("poster_path") or "",
            "trailer": trailer((d.get("videos") or {}).get("results", [])), "url": url}


def build(api, state, today, previous=()):
    cat = catalogue(api, today)
    update_state(state, cat, today)
    back = catalogue(api, today, returning=True)
    seasons = new_seasons(api, back, today)
    picks = [(k, day, 0) for k, day in arrivals(state, cat, today)]
    have = {k for k, _, _ in picks}
    picks += [(k, seasons[t["id"]][1], seasons[t["id"]][0]) for k, t in back.items() if t["id"] in seasons and k not in have]
    cat = {**back, **cat}
    known = {i["id"]: i["url"] for i in previous if i.get("url")}   # saves Watchmode credits
    items, cache = [], {}
    for k, day, season in picks:
        t = cat[k]
        pair = (t["kind"], t["id"])
        if k not in known and pair not in cache:
            cache[pair] = links(api, *pair)
        item = describe(api, t, day, season, known.get(k) or cache.get(pair, {}).get(t["app"], ""))
        if item and item["title"]:
            items.append(item)
    items.sort(key=lambda i: i["date"], reverse=True)
    return {"updated": today.isoformat(), "from": (today - dt.timedelta(DAYS - 1)).isoformat(), "to": today.isoformat(),
            "apps": {a: v[0] for a, v in APPS.items()}, "languages": LANGS, "items": items}


def check(api, today):
    cat = catalogue(api, today)
    for kind in ("movie", "tv"):
        print(kind, "providers:", provider_ids(api, kind))
    print("Recent titles found in India:")
    for app, (name, _, _) in APPS.items():
        ts = [t for t in cat.values() if t["app"] == app]
        by = {LANGS[c]: sum(t["lang"] == c for t in ts) for c in LANGS}
        print(f"  {name}: {len(ts)}  " + ", ".join(f"{k} {v}" for k, v in by.items() if v))
    fresh = arrivals({"seen": {}}, cat, today)
    print(f"Released in the last {DAYS} days: {len(fresh)}")
    print("Title links from Watchmode (3 popular titles per app):")
    for app, (name, _, _) in APPS.items():
        top = sorted((t for t in cat.values() if t["app"] == app), key=lambda t: -t["pop"])[:3]
        got = [links(api, t["kind"], t["id"]).get(app, "") for t in top]
        print(f"  {name}: {sum(map(bool, got))} of {len(top)}  " + "  ".join(u for u in got if u))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    ap.add_argument("--publish", action="store_true")
    a = ap.parse_args()
    api = Api(load_keys())
    today = (dt.datetime.now(dt.timezone.utc) + dt.timedelta(hours=5, minutes=30)).date()   # India
    try:
        if a.check:
            return check(api, today)
        feed = ROOT / "feed"
        feed.mkdir(exist_ok=True)
        read = lambda n: json.loads((feed / n).read_text(encoding="utf-8")) if (feed / n).exists() else {}
        state = read("state.json")
        save = lambda: (feed / "state.json").write_text(json.dumps(state, separators=(",", ":"), sort_keys=True), encoding="utf-8")
        old = read("new-this-week.json")
        late = old.get("updated", "") < (today - dt.timedelta((today.weekday() - 4) % 7)).isoformat()   # Friday's run was missed
        if not (a.publish or late):
            update_state(state, catalogue(api, today), today)
            save()
            print("Snapshot saved; the list changes on Friday")
            return
        out = build(api, state, today, old.get("items", []))
        save()
        (feed / "new-this-week.json").write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8")
        print(f"{len(out['items'])} titles, {sum(bool(i['url']) for i in out['items'])} with a title link")
    except RuntimeError as e:
        sys.exit(str(e))


if __name__ == "__main__":
    main()
