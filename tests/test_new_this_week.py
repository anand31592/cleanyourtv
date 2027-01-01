import datetime as dt, sys, tempfile, unittest
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "tools"))
import new_this_week as n

TODAY = dt.date(2026, 12, 25)


class Fake:
    def __init__(self): self.movies, self.wm = [(1, "2026-12-20", "ml"), (2, "2026-09-01", "hi")], 0

    def tmdb(self, path, **q):
        if path.startswith("/watch/providers"):
            return {"results": [{"provider_name": "Netflix", "provider_id": 8}, {"provider_name": "JioHotstar", "provider_id": 9}]}
        if path == "/discover/movie":
            rows = self.movies if q["with_watch_providers"] == "8" else []
            return {"total_pages": 1, "results": [{"id": i, "release_date": d, "original_language": l, "popularity": i} for i, d, l in rows]}
        if path == "/discover/tv":
            if "air_date.gte" not in q: return {"total_pages": 1, "results": []}
            return {"total_pages": 1, "results": [{"id": 7, "first_air_date": "2020-01-01", "original_language": "en", "popularity": 5}] if q["with_watch_providers"] == "9" else []}
        if path == "/tv/7":
            return {"name": "Show", "number_of_episodes": 20, "seasons": [{"season_number": 3, "air_date": "2026-12-22"}]}
        return {"title": "Film " + path[-1], "runtime": 100, "overview": "x", "poster_path": "/p.jpg",
                "videos": {"results": [{"site": "YouTube", "type": "Teaser", "key": "tease"}, {"site": "YouTube", "type": "Trailer", "key": "trail"}]}}

    def watchmode(self, path, **q):
        self.wm += 1
        return [{"name": "Netflix", "region": "IN", "type": "sub", "web_url": "https://www.netflix.com/title/5"},
                {"name": "Hotstar", "region": "US", "type": "sub", "web_url": "https://wrong"}]


class T(unittest.TestCase):
    def test_two_runs(self):
        api, state = Fake(), {}
        first = n.build(api, state, TODAY)
        self.assertEqual({i["id"] for i in first["items"]}, {"movie:1:netflix", "tv:7:hotstar"})   # old film is baseline only
        film = next(i for i in first["items"] if i["type"] == "movie")
        self.assertEqual((film["url"], film["trailer"]), ("https://www.netflix.com/title/5", "trail"))
        show = next(i for i in first["items"] if i["type"] == "tv")
        self.assertEqual((show["season"], show["url"]), (3, ""))                                    # US link ignored
        api.movies.append((3, "2026-10-10", "ta"))                                                  # cinema film reaches Netflix
        second = n.build(api, state, TODAY + dt.timedelta(1), first["items"])
        self.assertEqual(next(i for i in second["items"] if i["id"] == "movie:3:netflix")["date"], "2026-12-26")
        last_day = n.build(api, state, TODAY + dt.timedelta(14), second["items"])
        self.assertEqual([i["id"] for i in last_day["items"]], ["movie:3:netflix"])                 # kept for 14 days
        later = n.build(api, state, TODAY + dt.timedelta(15), second["items"])
        self.assertEqual(later["items"], [])

    def test_link_cache_saves_credits(self):
        api, state = Fake(), {}
        first = n.build(api, state, TODAY); used = api.wm
        n.build(api, state, TODAY, first["items"])
        self.assertEqual(api.wm - used, 1)   # only the show that still has no link

    def test_keys_file(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d, "keys.txt"); p.write_text("\ufeffTMDB_KEY= abc \nWATCHMODE_KEY=def\n", encoding="utf-8")
            self.assertEqual(n.load_keys(p), {"TMDB_KEY": "abc", "WATCHMODE_KEY": "def"})


if __name__ == "__main__":
    unittest.main()
