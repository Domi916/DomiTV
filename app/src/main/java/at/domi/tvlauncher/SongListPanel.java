package at.domi.tvlauncher;

import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Liste deiner Favoriten bzw. der Songs, die nie wieder kommen sollen.
 * Favoriten: OK = ab diesem Song abspielen, ◀ = aus den Favoriten nehmen.
 * Nie wieder: OK = darf wieder kommen.
 */
final class SongListPanel {
    static final int ROWS = 9;
    final MainActivity a;
    final boolean favs;
    final FrameLayout root;
    final List<String[]> items = new ArrayList<>();   // {id, titel, künstler}
    final TextView[] rows = new TextView[ROWS];
    TextView head, count, empty;
    int sel = 0, top = 0;

    SongListPanel(MainActivity a, boolean favs) {
        this.a = a;
        this.favs = favs;
        root = new FrameLayout(a);
        root.setBackgroundColor(0xf2050507);
        root.setClickable(true);
        load();
    }

    void load() {
        items.clear();
        if (favs) {
            List<String[]> f = Library.favorites(a);
            for (int i = f.size() - 1; i >= 0; i--) items.add(f.get(i));   // neueste zuerst
        } else {
            Map<String, String> t = MediaWatcher.titles(a);
            for (String id : Library.blocked(a)) {
                String v = t.get(id);
                String[] p = v == null ? new String[]{"Unbekannter Song (" + id + ")", ""} : v.split("\u0000");
                items.add(new String[]{id, p[0], p.length > 1 ? p[1] : ""});
            }
        }
    }

    void open(FrameLayout parent) {
        int accent = favs ? 0xffff5c8a : 0xffff9f43;
        head = a.text(favs ? "♥  DEINE FAVORITEN" : "⊘  NIE WIEDER", 22, "Bold", accent, 0.3f);
        root.addView(head, a.atD(160, 150, -2, -2));
        count = a.text("", 24, "Medium", 0xaaffffff, 0);
        root.addView(count, a.atD(160, 196, -2, -2));
        for (int i = 0; i < ROWS; i++) {
            TextView r = a.text("", 30, "SemiBold", Color.WHITE, 0);
            r.setSingleLine(true);
            r.setEllipsize(TextUtils.TruncateAt.END);
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(a.px(28), 0, a.px(28), 0);
            rows[i] = r;
            root.addView(r, a.atD(140, 260 + i * 70, 1640, 62));
        }
        empty = a.text(favs ? "Noch keine Favoriten – während ein Song läuft ▼ drücken" : "Keine gesperrten Songs – während ein Song läuft ▲ drücken",
                28, "Medium", 0x88ffffff, 0);
        empty.setGravity(Gravity.CENTER);
        root.addView(empty, a.atD(0, 480, 1920, -2));
        TextView info = a.text(favs ? "▲ ▼ wählen    OK ab hier abspielen    ◀ aus Favoriten entfernen    ↩ zurück"
                : "▲ ▼ wählen    OK darf wieder kommen    ↩ zurück", 22, "Medium", 0x88ffffff, 0);
        info.setGravity(Gravity.CENTER);
        root.addView(info, a.atD(0, 930, 1920, -2));
        parent.addView(root, new FrameLayout.LayoutParams(-1, -1));
        root.setAlpha(0f);
        root.animate().alpha(1f).setDuration(250).start();
        paint();
    }

    GradientDrawable bg(int c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(c);
        d.setCornerRadius(a.px(18));
        return d;
    }

    void paint() {
        count.setText(items.size() + " Songs");
        empty.setVisibility(items.isEmpty() ? android.view.View.VISIBLE : android.view.View.GONE);
        if (sel >= items.size()) sel = Math.max(0, items.size() - 1);
        if (sel < top) top = sel;
        if (sel >= top + ROWS) top = sel - ROWS + 1;
        for (int i = 0; i < ROWS; i++) {
            int k = top + i;
            TextView r = rows[i];
            if (k >= items.size()) { r.setText(""); r.setBackground(null); continue; }
            String[] it = items.get(k);
            String t = it[1] == null || it[1].isEmpty() ? it[0] : it[1];
            r.setText((it[2] == null || it[2].isEmpty() ? "" : it[2] + "  –  ") + t);
            boolean on = k == sel;
            r.setBackground(on ? bg(0x33ffffff) : null);
            r.setTextColor(on ? Color.WHITE : 0xb3ffffff);
        }
    }

    void key(String k) {
        if ("back".equals(k)) { close(); return; }
        if (items.isEmpty()) return;
        if ("up".equals(k)) sel = Math.max(0, sel - 1);
        else if ("down".equals(k)) sel = Math.min(items.size() - 1, sel + 1);
        else if ("ok".equals(k)) {
            String[] it = items.get(sel);
            if (favs) {
                close();
                a.openRapper(Rapper.LIST[Rapper.FAV], a.root, it[0]);
                return;
            }
            Library.unblock(a, it[0]);
            items.remove(sel);
            a.showToast("„" + it[1] + "“ darf wieder kommen");
        } else if ("left".equals(k) && favs) {
            String[] it = items.get(sel);
            Library.toggleFavorite(a, it[0], it[1], it[2]);
            items.remove(sel);
            a.showToast("Aus Favoriten entfernt");
        }
        paint();
    }

    void close() {
        a.songList = null;
        root.animate().alpha(0f).setDuration(200).withEndAction(new Runnable() {
            public void run() { ((FrameLayout) root.getParent()).removeView(root); }
        }).start();
        a.buildLibRow();
        a.applyAll(true);
    }
}
