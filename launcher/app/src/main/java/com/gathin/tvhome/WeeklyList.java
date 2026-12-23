package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The "New this week" list, as written by tools/new_this_week.py. Links are checked here: the file comes from the internet. */
final class WeeklyList {

    static final List<String> DEFAULT_LANGUAGES = Collections.unmodifiableList(Arrays.asList("en", "ml", "hi", "ta"));

    static final class Item {
        String title, app, lang, about, poster, trailer, url, date;
        boolean movie;
        int season, minutes, episodes;
    }

    String from = "", to = "";
    /** id to name, in the order the page shows them. */
    final Map<String, String> apps = new LinkedHashMap<>();
    final Map<String, String> languages = new LinkedHashMap<>();
    final List<Item> items = new ArrayList<>();

    static WeeklyList parse(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        WeeklyList w = new WeeklyList();
        w.from = o.getString("from");
        w.to = o.getString("to");
        JSONObject a = o.getJSONObject("apps");
        // JSONObject does not promise an order, so the known ids set it.
        for (String id : new String[]{"netflix", "prime", "hotstar", "zee5"}) if (a.has(id)) w.apps.put(id, a.getString(id));
        JSONObject l = o.getJSONObject("languages");
        for (String id : DEFAULT_LANGUAGES) if (l.has(id)) w.languages.put(id, l.getString(id));
        List<String> more = new ArrayList<>();
        for (java.util.Iterator<String> it = l.keys(); it.hasNext(); ) more.add(it.next());
        more.sort((x, y) -> l.optString(x).compareTo(l.optString(y)));
        for (String id : more) if (!w.languages.containsKey(id)) w.languages.put(id, l.getString(id));
        JSONArray items = o.getJSONArray("items");
        for (int i = 0; i < items.length() && i < 200; i++) {
            JSONObject j = items.getJSONObject(i);
            Item t = new Item();
            t.app = j.optString("app");
            t.title = j.optString("title");
            if (!w.apps.containsKey(t.app) || t.title.isEmpty()) continue;
            t.lang = j.optString("lang");
            t.about = j.optString("about");
            t.date = j.optString("date");
            t.movie = "movie".equals(j.optString("type"));
            t.season = j.optInt("season");
            t.minutes = j.optInt("minutes");
            t.episodes = j.optInt("episodes");
            t.poster = j.optString("poster").matches("/[\\w-]+\\.(jpg|png)") ? j.optString("poster") : "";
            t.trailer = j.optString("trailer").matches("[\\w-]{11}") ? j.optString("trailer") : "";
            t.url = trusted(t.app, j.optString("url")) ? j.optString("url") : "";
            w.items.add(t);
        }
        return w;
    }

    /** Only the four apps' own title addresses are ever opened. */
    static boolean trusted(String app, String url) {
        switch (app) {
            case "netflix": return url.matches("https://www\\.netflix\\.com/title/\\d+");
            case "prime": return url.matches("https://app\\.primevideo\\.com/detail\\?gti=[\\w.-]+");
            case "hotstar": return url.matches("https://www\\.hotstar\\.com/in/[\\w/-]+");
            case "zee5": return url.matches("https://www\\.zee5\\.com/[\\w/-]+");
            default: return false;
        }
    }

    /** Titles for one app ("" for all) in the chosen languages. */
    List<Item> filter(String app, Set<String> langs) {
        List<Item> out = new ArrayList<>();
        for (Item t : items) if ((app.isEmpty() || app.equals(t.app)) && langs.contains(t.lang)) out.add(t);
        return out;
    }

    static String day(String iso, String pattern) {
        try {
            return LocalDate.parse(iso).format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH));
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** "16 to 22 December", or "28 December to 3 January". */
    String range() {
        boolean sameMonth = from.length() == 10 && to.length() == 10 && from.regionMatches(0, to, 0, 7);
        return day(from, sameMonth ? "d" : "d MMMM") + " to " + day(to, "d MMMM");
    }

    /** "Movie, 2 h 11 min. Malayalam. Fri 18 Dec on Netflix." */
    String meta(Item t) {
        StringBuilder b = new StringBuilder(t.movie ? "Movie" : "Series");
        if (t.season > 0) b.append(", season ").append(t.season);
        else if (t.episodes > 1) b.append(", ").append(t.episodes).append(" episodes");
        if (t.minutes >= 60) b.append(", ").append(t.minutes / 60).append(" h ").append(t.minutes % 60).append(" min");
        else if (t.minutes > 0) b.append(", ").append(t.minutes).append(" min");
        b.append(". ").append(languages.getOrDefault(t.lang, "")).append(". ");
        String day = day(t.date, "EEE d MMM");
        return b.append(day).append(day.isEmpty() ? "On " : " on ").append(apps.get(t.app)).append('.').toString();
    }
}
