package at.domi.tvlauncher;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Künstler-Suche im tvOS-Stil: Buchstaben mit den Pfeiltasten tippen, rechts erscheinen passende Künstler,
 * OK startet ihren Shuffle. Gesucht wird in deinen Rappern und im Künstler-Katalog (Playlists, Verlauf, ähnliche Künstler).
 */
final class SearchPanel {
    static final String KEYS = "abcdefghijklmnopqrstuvwxyz0123456789 ⌫✕";   // Leerzeichen, Löschen, Alles löschen
    static final int COLS = 13, ROWS_K = 3, RES = 8;

    final MainActivity a;
    final FrameLayout root;
    final TextView[] keys = new TextView[KEYS.length()];
    final TextView[] res = new TextView[RES];
    TextView query, hint;
    String q = "";
    int kSel = 0, rSel = 0;
    boolean inResults = false;
    /** Treffer: {Name, Anzahl Songs, Rapper-Index oder -1} bzw. Katalog-Künstler. */
    final List<Object[]> hits = new ArrayList<>();

    SearchPanel(MainActivity a) {
        this.a = a;
        root = new FrameLayout(a);
        root.setBackgroundColor(0xff050507);
        root.setClickable(true);
    }

    void open(FrameLayout parent) {
        TextView head = a.text("SUCHEN", 22, "Bold", 0xff4fc3ff, 0.3f);
        root.addView(head, a.atD(140, 120, -2, -2));
        query = a.text("", 64, "Bold", Color.WHITE, -0.02f);
        query.setSingleLine(true);
        root.addView(query, a.atD(140, 165, 1640, -2));
        for (int i = 0; i < KEYS.length(); i++) {
            char ch = KEYS.charAt(i);
            String label = ch == ' ' ? "␣" : String.valueOf(ch).toUpperCase();
            TextView k = a.text(label, 30, "SemiBold", Color.WHITE, 0);
            k.setGravity(Gravity.CENTER);
            keys[i] = k;
            int col = i % COLS, row = i / COLS;
            root.addView(k, a.atD(140 + col * 64, 330 + row * 76, 56, 64));
        }
        TextView rh = a.text("KÜNSTLER", 16, "Bold", 0x88ffffff, 0.25f);
        root.addView(rh, a.atD(1020, 300, -2, -2));
        for (int i = 0; i < RES; i++) {
            TextView r = a.text("", 30, "SemiBold", Color.WHITE, 0);
            r.setSingleLine(true);
            r.setEllipsize(TextUtils.TruncateAt.END);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(a.px(24), 0, a.px(24), 0);
            res[i] = r;
            root.addView(r, a.atD(1000, 340 + i * 72, 780, 64));
        }
        hint = a.text("Pfeile + OK tippen    ▶ ganz rechts: zu den Künstlern    OK: Shuffle starten    ↩ zurück", 22, "Medium", 0x88ffffff, 0);
        hint.setGravity(Gravity.CENTER);
        root.addView(hint, a.atD(0, 960, 1920, -2));
        parent.addView(root, new FrameLayout.LayoutParams(-1, -1));
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(250).start();
        search();
        paint();
    }

    GradientDrawable bg(int c, float r) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(c);
        d.setCornerRadius(a.px(r));
        return d;
    }

    void search() {
        hits.clear();
        String n = MediaWatcher.norm(q);
        List<String> recent = recent();
        if (n.isEmpty()) {
            // leer: zuletzt gesucht, dann deine Rapper
            for (String r : recent) addHit(r);
            for (Rapper r : Rapper.LIST) if (!r.isSpecial() && hits.size() < RES) addHit(r.name);
        } else {
            List<Object[]> starts = new ArrayList<>(), contains = new ArrayList<>();
            for (Rapper r : Rapper.LIST) {
                if (r.isSpecial()) continue;
                rank(r.name, n, new Object[]{r.name, r.songs(a).size(), idx(r)}, starts, contains);
            }
            for (Catalog.Artist c : Catalog.get(a))
                rank(c.name, n, new Object[]{c.name, c.songs.size(), c}, starts, contains);
            hits.addAll(starts);
            hits.addAll(contains);
        }
        while (hits.size() > RES) hits.remove(hits.size() - 1);
        if (rSel >= hits.size()) rSel = Math.max(0, hits.size() - 1);
        if (hits.isEmpty()) inResults = false;
    }

    static int idx(Rapper r) { return Arrays.asList(Rapper.LIST).indexOf(r); }

    void addHit(String name) {
        for (Object[] h : hits) if (((String) h[0]).equalsIgnoreCase(name)) return;
        for (Rapper r : Rapper.LIST)
            if (!r.isSpecial() && r.name.equalsIgnoreCase(name)) { hits.add(new Object[]{r.name, r.songs(a).size(), idx(r)}); return; }
        for (Catalog.Artist c : Catalog.get(a))
            if (c.name.equalsIgnoreCase(name)) { hits.add(new Object[]{c.name, c.songs.size(), c}); return; }
    }

    static void rank(String name, String n, Object[] hit, List<Object[]> starts, List<Object[]> contains) {
        String nn = MediaWatcher.norm(name);
        for (Object[] h : starts) if (MediaWatcher.norm((String) h[0]).equals(nn)) return;
        for (Object[] h : contains) if (MediaWatcher.norm((String) h[0]).equals(nn)) return;
        if (nn.startsWith(n) || nn.contains(" " + n)) starts.add(hit);
        else if (nn.contains(n) || nn.replace(" ", "").contains(n.replace(" ", ""))) contains.add(hit);
    }

    List<String> recent() {
        String s = a.prefs.getString("searchRecent", "");
        List<String> o = new ArrayList<>();
        for (String x : s.split("\n")) if (!x.trim().isEmpty()) o.add(x.trim());
        return o;
    }

    void remember(String name) {
        List<String> r = recent();
        r.remove(name);
        r.add(0, name);
        while (r.size() > 6) r.remove(r.size() - 1);
        a.prefs.edit().putString("searchRecent", TextUtils.join("\n", r)).apply();
    }

    void paint() {
        query.setText(q.isEmpty() ? "Künstler suchen …" : q + "▏");
        query.setTextColor(q.isEmpty() ? 0x55ffffff : Color.WHITE);
        for (int i = 0; i < keys.length; i++) {
            boolean on = !inResults && i == kSel;
            keys[i].setBackground(on ? bg(0xfff5f5f7, 14) : bg(0x14ffffff, 14));
            keys[i].setTextColor(on ? 0xff0a0a0c : 0xddffffff);
        }
        for (int i = 0; i < RES; i++) {
            TextView r = res[i];
            if (i >= hits.size()) {
                r.setText(i == 0 && !q.isEmpty() ? "Nichts gefunden" : "");
                r.setBackground(null);
                r.setTextColor(0x66ffffff);
                continue;
            }
            Object[] h = hits.get(i);
            boolean on = inResults && i == rSel;
            r.setText(h[0] + "   ·   " + h[1] + " Songs" + (h[2] instanceof Integer ? "   ♪" : ""));
            r.setBackground(on ? bg(0x33ffffff, 18) : null);
            r.setTextColor(on ? Color.WHITE : 0xb3ffffff);
        }
    }

    void key(String k) {
        if ("back".equals(k)) { close(); return; }
        if (inResults) {
            if ("up".equals(k)) rSel = Math.max(0, rSel - 1);
            else if ("down".equals(k)) rSel = Math.min(hits.size() - 1, rSel + 1);
            else if ("left".equals(k)) inResults = false;
            else if ("ok".equals(k) && rSel < hits.size()) { play(hits.get(rSel)); return; }
        } else {
            int col = kSel % COLS, row = kSel / COLS;
            if ("left".equals(k)) { if (col > 0) kSel--; }
            else if ("right".equals(k)) {
                if (col < COLS - 1 && kSel + 1 < KEYS.length()) kSel++;
                else if (!hits.isEmpty()) { inResults = true; }
            }
            else if ("up".equals(k)) { if (row > 0) kSel -= COLS; }
            else if ("down".equals(k)) { if (kSel + COLS < KEYS.length()) kSel += COLS; else if (!hits.isEmpty()) inResults = true; }
            else if ("ok".equals(k)) {
                char ch = KEYS.charAt(kSel);
                if (ch == '⌫') { if (!q.isEmpty()) q = q.substring(0, q.length() - 1); }
                else if (ch == '✕') q = "";
                else if (q.length() < 30) q += ch;
                search();
            }
        }
        paint();
    }

    void play(Object[] h) {
        String name = (String) h[0];
        remember(name);
        close();
        if (h[2] instanceof Integer) a.openRapper(Rapper.LIST[(Integer) h[2]], a.root);
        else a.openArtist((Catalog.Artist) h[2], a.root);
    }

    void close() {
        a.search = null;
        root.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            public void run() { if (root.getParent() != null) ((FrameLayout) root.getParent()).removeView(root); }
        }).start();
        a.applyAll(true);
    }
}
