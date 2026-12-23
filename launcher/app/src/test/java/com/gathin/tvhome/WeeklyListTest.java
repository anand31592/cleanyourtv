package com.gathin.tvhome;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;

import static org.junit.Assert.*;

public class WeeklyListTest {
    private static final String HEAD = "{\"from\":\"2026-12-28\",\"to\":\"2027-01-03\",\"apps\":{\"zee5\":\"ZEE5\",\"netflix\":\"Netflix\"},"
            + "\"languages\":{\"te\":\"Telugu\",\"ta\":\"Tamil\",\"bn\":\"Bengali\",\"en\":\"English\",\"hi\":\"Hindi\",\"ml\":\"Malayalam\"},\"items\":[";

    private static WeeklyList parse(String items) throws Exception {
        return WeeklyList.parse(HEAD + items + "]}");
    }

    @Test
    public void ordersAppsAndLanguages() throws Exception {
        WeeklyList w = parse("");
        assertEquals(Arrays.asList("netflix", "zee5"), new ArrayList<>(w.apps.keySet()));
        assertEquals(Arrays.asList("en", "ml", "hi", "ta", "bn", "te"), new ArrayList<>(w.languages.keySet()));
        assertEquals("28 December to 3 January", w.range());
    }

    @Test
    public void filtersAndDescribes() throws Exception {
        WeeklyList w = parse("{\"title\":\"A\",\"app\":\"netflix\",\"lang\":\"ml\",\"type\":\"movie\",\"minutes\":131,\"date\":\"2027-01-01\"},"
                + "{\"title\":\"B\",\"app\":\"zee5\",\"lang\":\"te\",\"type\":\"tv\",\"season\":2,\"date\":\"\"},"
                + "{\"title\":\"C\",\"app\":\"other\",\"lang\":\"en\"}");
        assertEquals(2, w.items.size());
        assertEquals(1, w.filter("", new HashSet<>(WeeklyList.DEFAULT_LANGUAGES)).size());
        assertEquals(0, w.filter("zee5", Collections.singleton("en")).size());
        assertEquals("Movie, 2 h 11 min. Malayalam. Fri 1 Jan on Netflix.", w.meta(w.items.get(0)));
        assertEquals("Series, season 2. Telugu. On ZEE5.", w.meta(w.items.get(1)));
    }

    @Test
    public void opensOnlyTheAppsOwnLinks() {
        assertTrue(WeeklyList.trusted("netflix", "https://www.netflix.com/title/81436990"));
        assertTrue(WeeklyList.trusted("prime", "https://app.primevideo.com/detail?gti=amzn1.dv.gti.37d523f7-2b30"));
        assertTrue(WeeklyList.trusted("hotstar", "https://www.hotstar.com/in/movies/3-idiots/1271726988"));
        assertTrue(WeeklyList.trusted("zee5", "https://www.zee5.com/movies/details/agadha/0-0-1z51080181"));
        assertFalse(WeeklyList.trusted("netflix", "https://www.netflix.com.evil.example/title/1"));
        assertFalse(WeeklyList.trusted("zee5", "intent://x"));
    }

    @Test
    public void readsTheRealFeed() throws Exception {
        File f = new File("../../feed/new-this-week.json");
        org.junit.Assume.assumeTrue(f.exists());
        WeeklyList w = WeeklyList.parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
        assertEquals(4, w.apps.size());
        for (WeeklyList.Item t : w.items) assertFalse(t.title, t.poster.isEmpty());
        long links = w.items.stream().filter(t -> !t.url.isEmpty()).count();
        assertTrue(links + " links of " + w.items.size(), links >= w.items.size() - 2);
    }
}
