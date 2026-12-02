package at.domi.tvlauncher;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;

/**
 * Künstler-Katalog für die Suche: Künstler aus deinen Playlists, deinem YouTube-Music-Verlauf und ähnliche Künstler,
 * jeweils mit ihren Songs. GitHub baut ihn (tools/catalog.py), die App lädt die aktuelle Fassung selbst nach.
 */
final class Catalog {
    static final String URL_JSON = "https://raw.githubusercontent.com/Domi916/DomiTV/main/app/src/main/assets/catalog.json";

    static final class Artist {
        String name;
        final List<String[]> songs = new ArrayList<>();   // {videoId, titel}

        List<String> ids() {
            List<String> o = new ArrayList<>();
            for (String[] s : songs) o.add(s[0]);
            return o;
        }
    }

    static volatile List<Artist> artists;

    static List<Artist> get(Context c) {
        if (artists == null) artists = parse(c, read(c));
        return artists;
    }

    static File cache(Context c) { return new File(c.getFilesDir(), "catalog.json"); }

    static String read(Context c) {
        try {
            File f = cache(c);
            InputStream in = f.exists() ? new java.io.FileInputStream(f) : c.getAssets().open("catalog.json");
            return new String(Playlists.readAll(in), "UTF-8");
        } catch (Exception e) { return "{}"; }
    }

    static List<Artist> parse(Context c, String json) {
        List<Artist> out = new ArrayList<>();
        try {
            JSONArray a = new JSONObject(json).optJSONArray("artists");
            if (a == null) return out;
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                Artist ar = new Artist();
                ar.name = o.optString("n");
                JSONArray s = o.optJSONArray("s");
                if (s != null) for (int k = 0; k < s.length(); k++) {
                    JSONArray x = s.getJSONArray(k);
                    String id = x.optString(0);
                    if (id.length() != 11) continue;
                    ar.songs.add(new String[]{id, x.optString(1)});
                    MediaWatcher.addTitle(c, id, x.optString(1) + "\u0000" + ar.name);
                }
                if (!ar.name.isEmpty() && ar.songs.size() >= 3) out.add(ar);
            }
        } catch (Exception ignored) { }
        return out;
    }

    /** Neue Fassung aus dem Netz (höchstens alle 3 Stunden). */
    static boolean refresh(Context c) {
        android.content.SharedPreferences p = c.getSharedPreferences("domitv", Context.MODE_PRIVATE);
        if (System.currentTimeMillis() - p.getLong("catFetch", 0) < 3 * 3600000L) { get(c); return false; }
        try {
            HttpURLConnection h = (HttpURLConnection) new URL(URL_JSON + "?t=" + System.currentTimeMillis() / 600000).openConnection();
            h.setConnectTimeout(8000);
            h.setReadTimeout(20000);
            if (h.getResponseCode() != 200) { get(c); return false; }
            String json = new String(Playlists.readAll(h.getInputStream()), "UTF-8");
            p.edit().putLong("catFetch", System.currentTimeMillis()).apply();
            FileOutputStream o = new FileOutputStream(cache(c));
            o.write(json.getBytes("UTF-8"));
            o.close();
            artists = parse(c, json);
            return true;
        } catch (Exception e) { get(c); return false; }
    }
}
