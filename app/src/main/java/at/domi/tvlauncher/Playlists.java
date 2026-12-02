package at.domi.tvlauncher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Deine YouTube-Music-Playlists. GitHub holt sie mit dem YouTube-Music-Abgleich (tools/ytm.py)
 * nach assets/playlists.json, die App lädt die aktuelle Fassung selbst nach.
 */
final class Playlists {
    static final String URL_JSON = "https://raw.githubusercontent.com/Domi916/DomiTV/main/app/src/main/assets/playlists.json";

    static final class PL {
        String id, title, thumb;
        final List<String[]> tracks = new ArrayList<>();   // {videoId, titel, künstler}

        List<String> ids() {
            List<String> o = new ArrayList<>();
            for (String[] t : tracks) o.add(t[0]);
            return o;
        }
    }

    static volatile List<PL> lists;

    static List<PL> get(Context c) {
        if (lists == null) lists = parse(c, read(c));
        return lists;
    }

    static File cache(Context c) { return new File(c.getFilesDir(), "playlists.json"); }

    static String read(Context c) {
        try {
            File f = cache(c);
            InputStream in = f.exists() ? new java.io.FileInputStream(f) : c.getAssets().open("playlists.json");
            return new String(readAll(in), "UTF-8");
        } catch (Exception e) { return "{}"; }
    }

    static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] b = new byte[16384];
        for (int n; (n = in.read(b)) > 0; ) bo.write(b, 0, n);
        in.close();
        return bo.toByteArray();
    }

    static List<PL> parse(Context c, String json) {
        List<PL> out = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(json).optJSONArray("lists");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                PL p = new PL();
                p.id = o.optString("id");
                p.title = o.optString("title", "Playlist");
                p.thumb = o.optString("thumb");
                JSONArray t = o.optJSONArray("tracks");
                if (t != null) for (int k = 0; k < t.length(); k++) {
                    JSONArray x = t.getJSONArray(k);
                    String id = x.optString(0);
                    if (id.length() != 11) continue;
                    String title = x.optString(1), artist = x.optString(2);
                    p.tracks.add(new String[]{id, title, artist});
                    // Titel + Künstler bekannt machen (Songtext-Suche, Verlauf)
                    String first = artist.contains(",") ? artist.substring(0, artist.indexOf(',')).trim() : artist;
                    MediaWatcher.addTitle(c, id, title + "\u0000" + first);
                }
                if (p.tracks.size() >= 2) out.add(p);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Neue Fassung aus dem Netz (höchstens alle 30 Minuten). true = hat sich geändert. */
    static boolean refresh(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("domitv", Context.MODE_PRIVATE);
        long last = p.getLong("plFetch", 0);
        if (System.currentTimeMillis() - last < 30 * 60000L) return false;
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(URL_JSON + "?t=" + System.currentTimeMillis() / 600000).openConnection();
            h.setConnectTimeout(8000);
            h.setReadTimeout(15000);
            if (h.getResponseCode() != 200) return false;
            String json = new String(readAll(h.getInputStream()), "UTF-8");
            p.edit().putLong("plFetch", System.currentTimeMillis()).apply();
            if (json.equals(read(c))) return false;
            FileOutputStream o = new FileOutputStream(cache(c));
            o.write(json.getBytes("UTF-8"));
            o.close();
            lists = parse(c, json);
            return true;
        } catch (Exception e) { return false; }
    }
}
