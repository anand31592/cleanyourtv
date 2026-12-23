package com.gathin.tvhome;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.net.http.HttpResponseCache;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.CheckedTextView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** "New this week": posters of the week's arrivals, a description page, the trailer and Watch now. */
public class WeeklyActivity extends Activity {

    private static final int COLUMNS = 6;
    private static final String POSTERS = "https://image.tmdb.org/t/p/";
    private static final String PREF_LANGUAGES = "weekly_languages";
    private static final int MAX_BYTES = 4 * 1024 * 1024;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newFixedThreadPool(3);
    private final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap b) {
            return b.getByteCount();
        }
    };

    private float density;
    private Typeface font;
    private SharedPreferences prefs;
    private WeeklyList list;
    private String loadedJson = "";
    private String app = "";
    private final Set<String> langs = new LinkedHashSet<>();
    private List<WeeklyList.Item> shown = Collections.emptyList();
    private int lastPoster;

    private FrameLayout root;
    private LinearLayout page;
    private LinearLayout filters;
    private TextView range, message;
    private RecyclerView grid;
    private View detail, panel;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        density = getResources().getDisplayMetrics().density;
        font = getResources().getFont(R.font.outfit);
        prefs = getSharedPreferences("weekly", MODE_PRIVATE);
        langs.addAll(prefs.getStringSet(PREF_LANGUAGES, new HashSet<>(WeeklyList.DEFAULT_LANGUAGES)));
        try {
            if (HttpResponseCache.getInstalled() == null) HttpResponseCache.install(new File(getCacheDir(), "http"), 20L * 1024 * 1024);
        } catch (IOException ignored) {
            // Posters are simply fetched again next time.
        }
        buildPage();
        setContentView(root);
        load();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        main.removeCallbacksAndMessages(null);
        net.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (panel != null) closePanel();
        else if (detail != null) closeDetail();
        else super.onBackPressed();
    }

    // ---- the list ----------------------------------------------------------------------------------

    private void buildPage() {
        root = new FrameLayout(this);
        root.setBackground(glow(0xFF26304D));
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(62), dp(22), dp(62), 0);
        TextView title = text(34, 200, Color.WHITE);
        title.setText(R.string.weekly_title);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        range = text(14, 300, 0xFFC3C8D6);
        header.addView(range);
        page.addView(header);

        filters = new LinearLayout(this);
        filters.setPadding(dp(62), dp(10), dp(62), dp(6));
        page.addView(filters);

        FrameLayout body = new FrameLayout(this);
        grid = new RecyclerView(this);
        grid.setLayoutManager(new GridLayoutManager(this, COLUMNS));
        grid.setItemAnimator(null);
        grid.setClipToPadding(false);
        grid.setClipChildren(false);
        grid.setPadding(dp(53), dp(14), dp(53), dp(24));
        grid.setAdapter(new Posters());
        body.addView(grid);
        message = text(18, 300, Color.WHITE);
        message.setPadding(dp(62), dp(40), dp(62), 0);
        message.setText(R.string.weekly_loading);
        body.addView(message);
        page.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        root.addView(page);
    }

    /** Shows the saved list at once, then the current one if it differs. */
    private void load() {
        File saved = new File(getFilesDir(), "weekly.json");
        net.execute(() -> {
            try {
                if (saved.exists()) show(new String(Files.readAllBytes(saved.toPath()), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
                // Fetched below.
            }
            try {
                String json = new String(fetch(getString(R.string.weekly_feed)), StandardCharsets.UTF_8);
                WeeklyList.parse(json);   // a broken file never replaces a good one
                Files.write(saved.toPath(), json.getBytes(StandardCharsets.UTF_8));
                show(json);
            } catch (Exception e) {
                main.post(() -> {
                    if (list == null) message.setText(R.string.weekly_failed);
                });
            }
        });
    }

    private void show(String json) {
        WeeklyList parsed;
        try {
            parsed = WeeklyList.parse(json);
        } catch (Exception e) {
            return;
        }
        main.post(() -> {
            if (json.equals(loadedJson)) return;
            loadedJson = json;
            list = parsed;
            range.setText(list.range());
            // Never pull the page from under a description or the language panel; it is redrawn behind them.
            boolean free = detail == null && panel == null;
            lastPoster = 0;
            drawFilters();
            drawGrid();
            if (free) focusPoster();
        });
    }

    private void drawFilters() {
        filters.removeAllViews();
        addFilter("", getString(R.string.weekly_all_apps));
        for (Map.Entry<String, String> a : list.apps.entrySet()) addFilter(a.getKey(), a.getValue());
        filters.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        int on = 0;
        for (String l : langs) if (list.languages.containsKey(l)) on++;
        TextView lang = pill(getString(R.string.weekly_languages_count, on), 36, 14);
        lang.setTag("languages");
        lang.setOnClickListener(v -> openPanel());
        filters.addView(lang);
    }

    private void addFilter(String id, String name) {
        TextView p = pill(name, 36, 14);
        p.setTag("app:" + id);
        p.setSelected(id.equals(app));
        p.setOnClickListener(v -> {
            app = id;
            lastPoster = 0;
            for (int i = 0; i < filters.getChildCount(); i++) {
                View c = filters.getChildAt(i);
                c.setSelected(("app:" + id).equals(c.getTag()));
            }
            drawGrid();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        lp.setMarginEnd(dp(8));
        filters.addView(p, lp);
    }

    private void drawGrid() {
        shown = list.filter(app, langs);
        message.setText(R.string.weekly_none);
        message.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        grid.getAdapter().notifyDataSetChanged();
        grid.scrollToPosition(0);
    }

    private void focusPoster() {
        if (shown.isEmpty()) {
            if (filters.getChildCount() > 0) filters.getChildAt(0).requestFocus();
            return;
        }
        int pos = Math.min(lastPoster, shown.size() - 1);
        grid.scrollToPosition(pos);
        grid.post(() -> {
            RecyclerView.ViewHolder h = grid.findViewHolderForAdapterPosition(pos);
            if (h != null) h.itemView.requestFocus();
        });
    }

    private final class Posters extends RecyclerView.Adapter<Holder> {
        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Holder();
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            h.bind(shown.get(position));
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }
    }

    private final class Holder extends RecyclerView.ViewHolder {
        final FrameLayout poster;
        final TextView name, info;

        Holder() {
            super(new LinearLayout(WeeklyActivity.this));
            LinearLayout v = (LinearLayout) itemView;
            v.setOrientation(LinearLayout.VERTICAL);
            v.setFocusable(true);
            v.setClipChildren(false);
            v.setClipToPadding(false);
            v.setPadding(dp(9), dp(6), dp(9), dp(12));
            v.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            int cell = (getResources().getDisplayMetrics().widthPixels - 2 * dp(53)) / COLUMNS - 2 * dp(9);
            poster = posterFrame(15);
            v.addView(poster, new LinearLayout.LayoutParams(cell, cell * 3 / 2));
            name = text(13, 400, Color.WHITE);
            name.setSingleLine(true);
            name.setPadding(0, dp(10), 0, 0);
            v.addView(name);
            info = text(12, 300, 0xFFC3C8D6);
            info.setSingleLine(true);
            v.addView(info);
            v.setOnFocusChangeListener((x, on) -> {
                poster.setForeground(on ? ring() : null);
                poster.animate().scaleX(on ? 1.07f : 1f).scaleY(on ? 1.07f : 1f).setDuration(120).start();
                if (on && getBindingAdapterPosition() >= 0) lastPoster = getBindingAdapterPosition();
            });
            v.setOnClickListener(x -> {
                int p = getBindingAdapterPosition();
                if (p >= 0) openDetail(shown.get(p));
            });
            v.setOnKeyListener((x, key, e) -> {
                if (e.getAction() != KeyEvent.ACTION_DOWN) return false;
                int p = getBindingAdapterPosition();
                // Stay in the row at its ends; the grid would otherwise jump to the next one.
                if (key == KeyEvent.KEYCODE_DPAD_LEFT) return p % COLUMNS == 0;
                if (key == KeyEvent.KEYCODE_DPAD_RIGHT) return p % COLUMNS == COLUMNS - 1 || p == shown.size() - 1;
                if (key == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (p / COLUMNS == (shown.size() - 1) / COLUMNS) return true;
                    if (p + COLUMNS >= shown.size()) {   // the last row is shorter: go to its last poster
                        lastPoster = shown.size() - 1;
                        focusPoster();
                        return true;
                    }
                }
                return false;
            });
        }

        void bind(WeeklyList.Item t) {
            poster.setScaleX(1f);
            poster.setScaleY(1f);
            poster.setForeground(null);
            fill(poster, t, "w342");
            name.setText(list.apps.get(t.app));
            info.setText(getString(t.movie ? R.string.weekly_movie : R.string.weekly_series, list.languages.getOrDefault(t.lang, "")));
            itemView.setContentDescription(t.title);
        }
    }

    // ---- description -------------------------------------------------------------------------------

    private void openDetail(WeeklyList.Item t) {
        FrameLayout d = new FrameLayout(this);
        d.setBackground(glow(0xFF26304D));
        FrameLayout poster = posterFrame(28);
        fill(poster, t, "w500");
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(dp(240), dp(360));
        pl.leftMargin = dp(62);
        pl.topMargin = dp(82);
        d.addView(poster, pl);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView title = text(40, 200, Color.WHITE);
        title.setText(t.title);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title);
        TextView meta = text(15, 300, 0xFFD3D7E2);
        meta.setText(list.meta(t));
        meta.setPadding(0, dp(8), 0, dp(14));
        col.addView(meta);
        TextView about = text(17, 300, Color.WHITE);
        about.setText(t.about.isEmpty() ? getString(R.string.weekly_no_description) : t.about);
        about.setLineSpacing(0, 1.25f);
        about.setMaxLines(7);
        about.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(about);

        LinearLayout row = new LinearLayout(this);
        row.setPadding(0, dp(24), 0, 0);
        String appName = list.apps.get(t.app);
        TextView watch = pill(getString(t.url.isEmpty() ? R.string.weekly_open_app : R.string.weekly_watch, appName), 42, 15);
        watch.setOnClickListener(v -> watch(t));
        TextView trailer = pill(getString(t.trailer.isEmpty() ? R.string.weekly_find_trailer : R.string.weekly_trailer), 42, 15);
        trailer.setOnClickListener(v -> trailer(t));
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        gap.setMarginEnd(dp(12));
        row.addView(watch, gap);
        row.addView(trailer);
        col.addView(row);
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.leftMargin = dp(346);
        cl.rightMargin = dp(62);
        cl.topMargin = dp(82);
        d.addView(col, cl);

        TextView credit = text(10, 300, 0x99FFFFFF);
        credit.setText(R.string.weekly_credit);
        FrameLayout.LayoutParams rl = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        rl.leftMargin = dp(62);
        rl.bottomMargin = dp(24);
        d.addView(credit, rl);

        detail = d;
        root.addView(d);
        watch.requestFocus();
        page.setVisibility(View.INVISIBLE);   // out of reach of the arrow keys
    }

    private void closeDetail() {
        page.setVisibility(View.VISIBLE);
        root.removeView(detail);
        detail = null;
        focusPoster();
    }

    // ---- languages ---------------------------------------------------------------------------------

    private void openPanel() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(27), dp(20), dp(27), dp(20));
        TextView title = text(24, 200, Color.WHITE);
        title.setText(R.string.weekly_languages);
        title.setPadding(0, 0, 0, dp(8));
        col.addView(title);
        View first = null;
        boolean more = false;
        for (Map.Entry<String, String> l : list.languages.entrySet()) {
            if (!more && !WeeklyList.DEFAULT_LANGUAGES.contains(l.getKey())) {
                more = true;
                TextView h = text(13, 300, 0xFFC3C8D6);
                h.setText(R.string.weekly_add_more);
                h.setPadding(0, dp(10), 0, dp(4));
                col.addView(h);
            }
            CheckedTextView c = new CheckedTextView(this);
            style(c, 16, 300, Color.WHITE);
            c.setTextColor(getColorStateList(R.drawable.pill_text));
            c.setText(l.getValue());
            c.setGravity(Gravity.CENTER_VERTICAL);
            c.setPadding(dp(12), 0, dp(12), 0);
            c.setBackground(focusBackground(9, 0));
            c.setChecked(langs.contains(l.getKey()));
            mark(c);
            c.setFocusable(true);
            c.setOnClickListener(v -> {
                if (!langs.remove(l.getKey())) langs.add(l.getKey());
                prefs.edit().putStringSet(PREF_LANGUAGES, new HashSet<>(langs)).apply();
                c.setChecked(langs.contains(l.getKey()));
                mark(c);
            });
            col.addView(c, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(35)));
            if (first == null) first = c;
        }
        ScrollView side = new ScrollView(this);
        side.setBackgroundColor(0xFF141722);
        side.addView(col);
        panel = side;
        page.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        root.addView(side, new FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END));
        if (first != null) first.requestFocus();
    }

    /** A tick in front of the chosen languages. */
    private void mark(CheckedTextView c) {
        c.setCompoundDrawablesRelativeWithIntrinsicBounds(c.isChecked() ? R.drawable.ic_check_on : R.drawable.ic_check_off, 0, 0, 0);
        c.setCompoundDrawableTintList(getColorStateList(R.drawable.pill_text));
        c.setCompoundDrawablePadding(dp(11));
    }

    private void closePanel() {
        root.removeView(panel);
        panel = null;
        page.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        lastPoster = 0;
        drawFilters();
        drawGrid();
        View lang = filters.findViewWithTag("languages");
        if (lang != null) lang.requestFocus();
    }

    // ---- opening apps ------------------------------------------------------------------------------

    private static String packageOf(String app) {
        switch (app) {
            case "netflix": return "com.netflix.ninja";
            case "prime": return "com.amazon.amazonvideo.livingroom";
            case "hotstar": return "in.startv.hotstar";
            default: return "com.graymatrix.did";
        }
    }

    private void watch(WeeklyList.Item t) {
        String pkg = packageOf(t.app);
        if (!t.url.isEmpty()) {
            Intent i = new Intent(Intent.ACTION_VIEW);
            if (t.app.equals("netflix")) {
                // Netflix opens its home page unless the link arrives in exactly this form (tried on the TV).
                i.setData(Uri.parse(t.url.replace("https://", "http://")));
                i.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
                i.setComponent(new ComponentName(pkg, pkg + ".MainActivity"));
                i.putExtra("source", "30");
                i.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            } else {
                i.setData(Uri.parse(t.url)).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            if (start(i)) return;
        }
        if (openApp(pkg)) return;
        if (!start(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) {
            Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
        }
    }

    private void trailer(WeeklyList.Item t) {
        String url = t.trailer.isEmpty()
                ? "https://www.youtube.com/results?search_query=" + Uri.encode(t.title + " trailer")
                : "https://www.youtube.com/watch?v=" + t.trailer;
        String youtube = "com.google.android.youtube.tv";
        if (start(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).setPackage(youtube).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))) return;
        if (!openApp(youtube)) Toast.makeText(this, R.string.not_available, Toast.LENGTH_SHORT).show();
    }

    private boolean openApp(String pkg) {
        Intent i = getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
        return i != null && start(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private boolean start(Intent i) {
        try {
            startActivity(i);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            return false;
        }
    }

    // ---- network -----------------------------------------------------------------------------------

    private static byte[] fetch(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10_000);
        c.setReadTimeout(15_000);
        try (InputStream in = c.getInputStream()) {
            if (c.getResponseCode() != 200) throw new IOException("HTTP " + c.getResponseCode());
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) throw new IOException("too large");
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    /** Puts the title's poster in the frame; until it arrives, or without one, the title in words. */
    private void fill(FrameLayout frame, WeeklyList.Item t, String size) {
        ImageView image = (ImageView) frame.getChildAt(0);
        TextView words = (TextView) frame.getChildAt(1);
        String url = t.poster.isEmpty() ? "" : POSTERS + size + t.poster;
        frame.setTag(url);
        words.setText(t.title);
        Bitmap ready = url.isEmpty() ? null : images.get(url);
        image.setImageBitmap(ready);
        words.setVisibility(ready == null ? View.VISIBLE : View.GONE);
        if (ready != null || url.isEmpty() || net.isShutdown()) return;
        net.execute(() -> {
            try {
                if (!url.equals(frame.getTag())) return;   // scrolled away meanwhile
                byte[] data = fetch(url);
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (b == null) return;
                images.put(url, b);
                main.post(() -> {
                    if (!url.equals(frame.getTag())) return;
                    image.setImageBitmap(b);
                    words.setVisibility(View.GONE);
                });
            } catch (IOException | OutOfMemoryError ignored) {
                // The title in words stays.
            }
        });
    }

    // ---- looks -------------------------------------------------------------------------------------

    private int dp(float v) {
        return Math.round(v * density);
    }

    private TextView text(float sp, int weight, int color) {
        TextView v = new TextView(this);
        style(v, sp, weight, color);
        return v;
    }

    private void style(TextView v, float sp, int weight, int color) {
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(font);
        v.setFontVariationSettings("'wght' " + weight);
        v.setIncludeFontPadding(false);
    }

    private TextView pill(String label, int heightDp, float sp) {
        TextView v = text(sp, 400, Color.WHITE);
        v.setText(label);
        v.setTextColor(getColorStateList(R.drawable.pill_text));
        v.setSingleLine(true);
        v.setGravity(Gravity.CENTER);
        v.setPadding(dp(16), 0, dp(16), 0);
        v.setBackground(focusBackground(heightDp / 2f, 0x1CFFFFFF));
        v.setFocusable(true);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(heightDp)));
        return v;
    }

    private Drawable focusBackground(float radiusDp, int color) {
        StateListDrawable s = new StateListDrawable();
        s.addState(new int[]{android.R.attr.state_focused}, round(radiusDp, 0xF5FFFFFF, 0));
        s.addState(new int[]{android.R.attr.state_selected}, round(radiusDp, 0x55FFFFFF, 0x38FFFFFF));
        s.addState(new int[0], round(radiusDp, color, color == 0 ? 0 : 0x38FFFFFF));
        return s;
    }

    private GradientDrawable round(float radiusDp, int color, int stroke) {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(radiusDp));
        g.setColor(color);
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private Drawable ring() {
        GradientDrawable g = new GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setStroke(dp(3), Color.WHITE);
        return g;
    }

    private static Drawable glow(int color) {
        return new GradientDrawable(GradientDrawable.Orientation.TL_BR, new int[]{color, 0xFF0B0E17, 0xFF080A10});
    }

    private FrameLayout posterFrame(float titleSp) {
        FrameLayout f = new FrameLayout(this);
        f.setBackgroundColor(0xFF2A3350);
        f.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline o) {
                o.setRoundRect(0, 0, v.getWidth(), v.getHeight(), dp(10));
            }
        });
        f.setClipToOutline(true);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        f.addView(image, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        TextView words = text(titleSp, 600, Color.WHITE);
        words.setPadding(dp(10), dp(10), dp(10), dp(12));
        f.addView(words, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        return f;
    }
}
