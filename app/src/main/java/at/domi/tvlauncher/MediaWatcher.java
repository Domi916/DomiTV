package at.domi.tvlauncher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.service.notification.NotificationListenerService;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Rapper-Shuffle über YouTube.
 * YouTube auf dem Fire TV nimmt nur einzelne Videos an und spielt danach "ähnliche" Videos.
 * Dieser Dienst beobachtet über die Mediensteuerung, was in YouTube läuft:
 *  - kurz vor Songende startet er selbst den nächsten Song des Rappers (YouTube kommt gar nicht zum Autoplay)
 *  - startet trotzdem ein fremder Song, wird er stumm geschaltet und sofort ersetzt
 *  - Songtext-/Audio-Anzeige von Domi TV liegt als Overlay darüber (siehe LyricsOverlay)
 */
public class MediaWatcher extends NotificationListenerService {
    static final String TAG = "DomiTV";

    // ---------- Warteschlange ----------
    static final List<String> queue = new ArrayList<>();
    static int pos = 0;
    static volatile boolean active = false;
    static String ytPkg;
    static long launchedAt = 0;
    static String ourTitle = null;
    /** Nach dem Starten eines Songs: der erste neue Titel, den YouTube meldet, ist unserer (egal wie lange das Laden dauert). */
    static boolean awaitingOurs = false;
    static int stuck = 0;
    int scan = 0;
    boolean waitShown = false;
    static String prevTitle = null;
    static String rapperName = "";
    static String[] members = new String[0];
    static int rapperIndex = 0;
    static MediaWatcher instance;

    static void start(Context c, String pkg, int index) { start(c, pkg, index, null); }

    /** Album / Mixtape in der richtigen Reihenfolge. */
    static String albumTitle = null;

    /** Stimmungs-Shuffle (Rage / Chill / …): Songs aller Rapper, Schlüssel aus Moods.KEYS. */
    static String mood = null;

    /** Name der YouTube-Music-Playlist, die gerade läuft (sonst null). */
    static String listName = null;

    /** true: Künstler aus der Suche (Anzeige "NAME · SHUFFLE"), false: Playlist. */
    static boolean listIsArtist = false;

    /** Künstler aus der Suche shufflen. */
    static void startArtist(Context c, String pkg, String name, List<String> ids) {
        albumTitle = null;
        mood = null;
        listName = name;
        listIsArtist = true;
        startQueue(c, pkg, Rapper.FAV, new ArrayList<>(ids), true, null);
    }

    /** Eine deiner YouTube-Music-Playlists (gemischt). */
    static void startPlaylist(Context c, String pkg, String name, List<String> ids) {
        albumTitle = null;
        mood = null;
        listName = name;
        listIsArtist = false;
        startQueue(c, pkg, Rapper.FAV, new ArrayList<>(ids), true, null);
    }

    /** Eigene Songliste (z. B. Tagesmix) mit Namen aus Moods.KEYS spielen. */
    static void startList(Context c, String pkg, String key, List<String> list) {
        listName = null;
        albumTitle = null;
        mood = key;
        startQueue(c, pkg, Rapper.FAV, list, false, null);
    }

    static void startMood(Context c, String pkg, String key) {
        listName = null;
        albumTitle = null;
        mood = key;
        startQueue(c, pkg, Rapper.FAV, Moods.songs(c, key), true, null);
    }

    /** "Mehr wie das": der aktuelle Song läuft weiter, danach kommen ähnliche Songs aller Rapper. */
    static int moreLikeThis(Context c) {
        if (!active) return 0;
        List<String> sim = Moods.similar(c, currentId(), 30);
        if (sim.isEmpty()) return 0;
        while (queue.size() > pos + 1) queue.remove(queue.size() - 1);
        queue.addAll(sim);
        mood = "like";
        albumTitle = null;
        members = Rapper.LIST[Rapper.FAV].members();
        log(c, "Mehr wie das: " + sim.size() + " ähnliche Songs");
        return sim.size();
    }

    static void startAlbum(Context c, String pkg, int index, List<String> tracks, String title) {
        listName = null;
        mood = null;
        albumTitle = title;
        startQueue(c, pkg, index, new ArrayList<>(tracks), false, null);
    }

    /** firstId: dieser Song zuerst (z. B. "Neu erschienen"), danach gemischt. */
    static void start(Context c, String pkg, int index, String firstId) {
        listName = null;
        albumTitle = null;
        mood = null;
        startQueue(c, pkg, index, Rapper.LIST[index].songs(c), true, firstId);
    }

    // ---------- Eigener Player (YouTube-Player zum Einbetten in Domi TV) ----------
    /** true: Musik läuft im eigenen Player in Domi TV. false: alter Weg über die YouTube-App. */
    static volatile boolean embed = true;
    /** Der eigene Player geht auf diesem Gerät nicht (mehrere Fehler ohne einen einzigen gespielten Song). */
    static boolean embedBroken = false;
    static int embedState = -9, embedFails = 0, embedPlayed = 0;
    static long lastTickAt = 0, bufferingSince = 0, embedStartAt = 0, statusAt = 0;
    static boolean embedReady = false, nudged = false;

    static void startQueue(Context c, String pkg, int index, List<String> songs, boolean shuffle, String firstId) {
        Rapper r = Rapper.LIST[index];
        queue.clear();
        queue.addAll(songs);
        members = r.members();
        if (shuffle) Collections.shuffle(queue);
        if (firstId != null) { queue.remove(firstId); queue.add(0, firstId); }
        pos = 0;
        ytPkg = pkg;
        rapperName = r.name;
        rapperIndex = index;
        active = true;
        foreignInRow = 0;
        appCtx = c.getApplicationContext();
        // Mediensteuerung nicht verbunden (z. B. nach einem Update): Android bitten, sie neu zu verbinden
        if (instance == null) {
            log(c, "Mediensteuerung nicht verbunden, verbinde neu");
            try { requestRebind(new ComponentName(c, MediaWatcher.class)); } catch (Throwable ignored) { }
        }
        unmuteHard(c);
        android.content.SharedPreferences pp = c.getSharedPreferences("domitv", Context.MODE_PRIVATE);
        // ging der eigene Player auf dieser WebView-Version schon nicht: einen Tag lang gleich die YouTube-App nehmen
        String wv = EmbedPlayer.webViewInfo(c);
        boolean knownBad = wv.equals(pp.getString("embedBadWv", "")) && System.currentTimeMillis() - pp.getLong("embedBadAt", 0) < 24L * 3600000L;
        embed = !embedBroken && !knownBad && pp.getBoolean("eigenerPlayer", true);
        embedState = -9; embedFails = 0; embedPlayed = 0; embedReady = false; embedStartAt = 0;
        lastTickAt = SystemClock.elapsedRealtime();
        if (embed) {
            PlayerHost.open(c.getApplicationContext());
            mh.removeCallbacks(embedCheck);
            mh.postDelayed(embedCheck, 1000);
        }
        log(c, (embed ? "[eigener Player] " : "[YouTube-App] ") + "Shuffle gestartet: " + (mood != null ? "Stimmung " + mood : r.name) + " (" + queue.size() + " Songs)");
        HomeWatcherService.overlayShow(index);
        // Lautstärke-Angleichung aus: sie hat die Lautstärke hörbar pumpen lassen
        Loudness.off();
        JblBox.wanted = true;
        final Context app = c.getApplicationContext();
        // erst die Box verbinden, dann YouTube starten (sonst bleibt YouTube beim Ton-Wechsel hängen)
        JblBox.connectThen(app, new Runnable() {
            public void run() { if (active) play(app); }
        });
    }

    static void stop() {
        if (active) log(null, "Shuffle beendet");
        active = false;
        mh.removeCallbacks(embedCheck);
        HomeWatcherService.embedClose();
        PlayerHost.close();
        unmute();
        Loudness.off();
        HomeWatcherService.overlayHide();
    }

    static Context appCtx;

    /** Eigenes Protokoll: adb shell run-as at.domi.tvlauncher cat files/shuffle.log */
    static synchronized void log(Context c, String msg) {
        Log.i(TAG, "Shuffle: " + msg);
        if (c != null) appCtx = c.getApplicationContext();
        if (appCtx == null) return;
        try {
            java.io.File f = new java.io.File(appCtx.getFilesDir(), "shuffle.log");
            if (f.length() > 200000) f.delete();
            java.io.FileWriter w = new java.io.FileWriter(f, true);
            w.write(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + msg + "\n");
            w.close();
        } catch (Exception ignored) { }
    }

    static java.util.Set<String> noEmbed(Context c) {
        return new java.util.HashSet<>(c.getSharedPreferences("domitv", Context.MODE_PRIVATE)
                .getStringSet("noEmbed", new java.util.HashSet<String>()));
    }

    static void markNoEmbed(Context c, String id) {
        java.util.Set<String> s = noEmbed(c);
        s.add(id);
        c.getSharedPreferences("domitv", Context.MODE_PRIVATE).edit().putStringSet("noEmbed", s).apply();
    }

    static final String[] STATE = {"zu Ende", "spielt", "Pause", "puffert", "?", "bereit"};

    static void onEmbedReady() {
        embedReady = true;
        log(appCtx, "Player bereit");
    }

    /** Zustand vom eigenen Player (4× pro Sekunde): -1 neu, 0 zu Ende, 1 spielt, 2 Pause, 3 puffert, 5 bereit. */
    static void onEmbedState(int st, long t, long dur, String ytTitle, String vid) {
        if (!active || !embed) return;
        long now = SystemClock.elapsedRealtime();
        lastTickAt = now;
        String id = currentId();
        if (id == null || (vid != null && !vid.isEmpty() && !vid.equals(id))) return;   // noch das alte Video
        if (st != embedState) {
            if (st >= 0 && st < STATE.length) log(appCtx, "Player: " + STATE[st] + (t > 0 ? " bei " + t / 1000 + " s" : ""));
            if (st == 3) bufferingSince = now;
            embedState = st;
        }
        if (st == 1 || st == 2) bufferingSince = 0;
        playing = st == 1;
        if (t > 0 && (st == 1 || st == 2 || st == 3)) { lastPos = t; lastPosAt = now; speed = 1f; }
        if (dur > 0) curDur = dur;
        if (st == 1 && awaitingOurs) {
            awaitingOurs = false;
            stuck = 0;
            embedFails = 0;
            embedPlayed++;
            String[] info = null;
            String v = titles(appCtx).get(id);
            if (v != null) info = v.split("\u0000");
            String title = info != null ? info[0] : (ytTitle == null || ytTitle.isEmpty() ? "Song" : ytTitle);
            String artist = info != null && info.length > 1 ? info[1] : rapperName;
            ourTitle = title;
            trackAt = now; wallBase = 0; wallStart = now; silentMs = 0;
            log(appCtx, "unser Song: " + title + " / " + artist + " dur=" + dur);
            String who = whoSings(title, artist);
            Library.record(appCtx, who, LyricsOverlay.cleanTitle(title, who));
            Library.history(appCtx, id, who, LyricsOverlay.cleanTitle(title, who));
            HomeWatcherService.overlayTrack(title, artist, dur);
            prefetchNext(appCtx);
        }
        if (st == 0 && !awaitingOurs) {
            pos++;
            HomeWatcherService.overlaySwitching();
            play(appCtx);
        }
    }

    /** Nur Emulator-Test: bei Fehlern stehen bleiben, damit man die Meldung im Player sieht. */
    static boolean testNoFallback = false;

    static void onEmbedError(int code, String vid) {
        if (!active || !embed) return;
        String id = currentId();
        if (id == null) return;
        embedFails++;
        log(appCtx, "Player-Fehler " + code + " bei " + id + (code == 101 || code == 150 ? " (darf nicht eingebettet werden)" : ""));
        if (testNoFallback) return;
        if ((code == 101 || code == 150) && embedPlayed > 0) markNoEmbed(appCtx, id);
        // geht gar nichts (3 Fehler hintereinander, noch kein einziger Song gespielt): zurück zum alten Weg über die YouTube-App
        if (embedPlayed == 0 && embedFails >= 3) { embedGiveUp("Fehler " + code); return; }
        pos++;
        HomeWatcherService.overlaySwitching();
        play(appCtx);
    }

    /** Eigener Player geht auf diesem Gerät nicht: für diese Sitzung (und einen Tag für diese WebView-Version) zur YouTube-App wechseln. */
    static void embedGiveUp(String reason) {
        embedBroken = true;
        String wv = EmbedPlayer.webViewInfo(appCtx);
        log(appCtx, "eigener Player geht hier nicht (" + reason + ", " + wv + ") -> YouTube-App");
        appCtx.getSharedPreferences("domitv", Context.MODE_PRIVATE).edit()
                .putString("embedBadWv", wv).putLong("embedBadAt", System.currentTimeMillis())
                .putString("embedDiag", reason + " · " + wv).apply();
        HomeWatcherService.overlayBadge("Eigener Player geht nicht (" + reason + ") – spiele über die YouTube-App");
        HomeWatcherService.embedClose();
        embed = false;   // (die schwarze Seite bleibt darunter, YouTube kommt darüber)
        mh.removeCallbacks(embedCheck);
        HomeWatcherService.overlaySwitching();
        play(appCtx);
    }

    static String phase() {
        if (!embedReady) return "Player startet";
        switch (embedState) {
            case 3: return "puffert";
            case 5: return "Song geladen, startet";
            case 2: return "pausiert";
            case -1: return "Song wird geholt";
            default: return "Player bereit";
        }
    }

    /** Überwachung des eigenen Players (läuft unabhängig vom Benachrichtigungs-Dienst). */
    static final Runnable embedCheck = new Runnable() {
        public void run() {
            if (!active || !embed) return;
            mh.postDelayed(this, 500);
            long now = SystemClock.elapsedRealtime();
            long since = now - launchedAt;
            // beim Laden anzeigen, was gerade passiert (hilft beim Fehlersuchen)
            if (awaitingOurs && !JblBox.waiting && embedStartAt > 0 && since > 3000 && now - statusAt > 1500) {
                statusAt = now;
                HomeWatcherService.overlayStatus("Lädt …  ·  " + phase() + "  ·  " + since / 1000 + " s");
            }
            // noch nie ein Song gelaufen und schon 35 s vergeblich: eigener Player geht hier nicht
            if (embedPlayed == 0 && embedStartAt > 0 && now - embedStartAt > 35000) {
                embedGiveUp(phase() + " nach 35 s");
                return;
            }
            // Player antwortet gar nicht mehr (WebView hängt): neu aufbauen und an der Stelle weitermachen
            long limit = embedReady ? 8000 : 20000;   // beim allerersten Laden darf es länger dauern
            if (now - lastTickAt > limit && since > limit) {
                long at = awaitingOurs ? 0 : Math.max(0, position() - 2000);
                log(appCtx, "Player antwortet nicht -> neu aufbauen (bei " + at / 1000 + " s)");
                HomeWatcherService.embedClose();
                embedReady = false;
                lastTickAt = now;
                play(appCtx, at, true);
                return;
            }
            // Video geladen, startet aber nicht von selbst: einmal anstupsen
            if (awaitingOurs && embedReady && !nudged && since > 4000 && (embedState == 5 || embedState == 2 || embedState == -1)) {
                nudged = true;
                log(appCtx, "Player startet nicht von selbst -> Play");
                HomeWatcherService.embedCmd("play()");
            }
            // Song startet nicht
            if (awaitingOurs && !retryTried && since > 15000) {
                retryTried = true;
                log(appCtx, "Song startet nach 15 s nicht, lade nochmal");
                play(appCtx, 0, true);
                return;
            }
            if (awaitingOurs && since > 30000) {
                stuck++;
                if (stuck >= 3) { log(appCtx, "Player lädt nichts, Shuffle beendet"); stop(); }
                else { log(appCtx, "Song lädt nicht, nächster"); pos++; HomeWatcherService.overlaySwitching(); play(appCtx); }
                return;
            }
            // puffert zu lange (Internet hängt): an der Stelle neu laden, beim 3. Mal nächster Song
            if (!awaitingOurs && embedState == 3 && bufferingSince > 0 && now - bufferingSince > 12000) {
                bufferingSince = 0;
                if (stalls < 2) {
                    stalls++;
                    long at = Math.max(0, position() - 2000);
                    log(appCtx, "puffert seit 12 s -> neu laden bei " + at / 1000 + " s");
                    HomeWatcherService.overlayStatus("Internet hakt – lade neu …");
                    play(appCtx, at, true);
                } else {
                    log(appCtx, "Song puffert immer wieder -> nächster Song");
                    pos++;
                    HomeWatcherService.overlaySwitching();
                    play(appCtx);
                }
            }
        }
    };

    /** Letzte Zeilen des Protokolls (für die Anzeige, wenn etwas hängt). */
    static String tail(int n) {
        if (appCtx == null) return "";
        try {
            java.io.File f = new java.io.File(appCtx.getFilesDir(), "shuffle.log");
            if (!f.exists()) return "";
            java.util.List<String> all = new java.util.ArrayList<>();
            java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f));
            for (String l; (l = r.readLine()) != null; ) all.add(l);
            r.close();
            return android.text.TextUtils.join("\n", all.subList(Math.max(0, all.size() - n), all.size()));
        } catch (Throwable e) { return ""; }
    }

    /** Profil gewählt o. ä. (OK im Warte-Modus): kurz danach unseren Song nochmal öffnen,
     *  weil YouTube nach der Profil-Auswahl oft auf seiner Startseite landet statt beim Song. */
    static void userPickedInYouTube(final Context c) {
        mh.removeCallbacks(reopen);
        reopenCtx = c.getApplicationContext();
        mh.postDelayed(reopen, 3500);
    }
    static Context reopenCtx;
    static final Runnable reopen = new Runnable() {
        public void run() {
            if (active && awaitingOurs && reopenCtx != null) {
                log(reopenCtx, "nach Eingabe in YouTube: Song nochmal öffnen");
                play(reopenCtx, 0, true);
            }
        }
    };
    static boolean retryTried = false;

    /** ◀: vorheriger Song (oder dieser Song von vorne, wenn es der erste ist). */
    static void previous(Context c) {
        if (!active) return;
        if (pos > 0) pos--;
        HomeWatcherService.overlaySwitching();
        play(c);
    }

    /** ⏩ während des Shuffles: nächster Song des Rappers. */
    static void skip(Context c) {
        if (!active) return;
        pos++;
        HomeWatcherService.overlaySwitching();
        play(c);
    }

    static boolean play(Context c) { return play(c, 0, false); }

    /** Box kam erst nach dem Start dazu: YouTube bleibt beim Ton-Wechsel gern hängen
     *  (oder die Box startet irgendein altes Video). Darum: denselben Song kurz danach neu öffnen. */
    static void boxJoined(final Context c) {
        if (!active || JblBox.waiting) return;
        if (embed) {
            // eigener Player kommt mit dem Ton-Wechsel klar; zur Sicherheit kurz danach "weiter" schicken
            log(c, "Box kam dazu (eigener Player)");
            mh.postDelayed(new Runnable() { public void run() { if (active && !awaitingOurs && embedState == 2) resumePlay(); } }, 2500);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (JblBox.boxAtGo && now - JblBox.goAt < 6000) return;   // war schon beim Start verbunden
        final long at = awaitingOurs ? 0 : position();
        log(c, "Box kam dazu (" + (awaitingOurs ? "Song lud noch" : "bei " + at / 1000 + " s") + ") -> Song neu öffnen");
        HomeWatcherService.overlayStatus("JBL-Box verbunden …");
        mh.postDelayed(new Runnable() {
            public void run() { if (active) play(c, at > 8000 ? at - 3000 : 0, true); }
        }, 2200);
    }

    /** Wurde für diesen Start schon einmal "falsches Video" korrigiert? */
    static boolean fixTried = false;

    static boolean play(Context c, long startMs, boolean sameSongAgain) {
        if (queue.isEmpty() || ytPkg == null) return false;
        if (pos >= queue.size()) { if (albumTitle == null) Collections.shuffle(queue); pos = 0; }
        String id = queue.get(pos);
        launchedAt = SystemClock.elapsedRealtime();
        prevTitle = sameSongAgain ? null : ourTitle;
        ourTitle = null;
        awaitingOurs = true;
        if (!sameSongAgain) { fixTried = false; retryTried = false; stalls = 0; heardMs = 0; }
        curDur = 0;
        lastPos = -1;
        if (embed) {
            // Songs, die sich nicht einbetten lassen, überspringen (höchstens einmal durch die ganze Liste)
            java.util.Set<String> no = noEmbed(c);
            int guard = 0;
            while (no.contains(id) && guard++ < queue.size()) {
                pos++;
                if (pos >= queue.size()) { if (albumTitle == null) Collections.shuffle(queue); pos = 0; }
                id = queue.get(pos);
            }
            if (embedStartAt == 0) embedStartAt = SystemClock.elapsedRealtime();
            embedState = -9;
            bufferingSince = 0;
            playing = false;
            wallBase = 0; wallStart = 0;
            nudged = false;
            lastTickAt = SystemClock.elapsedRealtime();
            HomeWatcherService.embedLoad(id, startMs);
            log(c, rapperName + ": Song " + (pos + 1) + "/" + queue.size() + " " + id + (startMs > 0 ? " ab " + startMs / 1000 + " s" : "") + (sameSongAgain ? " (neu geladen)" : ""));
            return true;
        }
        String url = "https://www.youtube.com/watch?v=" + id + (startMs >= 1000 ? "&t=" + startMs / 1000 + "s" : "");
        Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        v.setPackage(ytPkg);
        v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(v);
            log(c, rapperName + ": Song " + (pos + 1) + "/" + queue.size() + " " + id + (sameSongAgain ? " (neu geöffnet)" : ""));
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Shuffle: Start fehlgeschlagen", e);
            return false;
        }
    }

    // ---------- Ton kurz stumm, solange ein fremder Song ersetzt wird ----------
    static boolean muted = false;
    static final Handler mh = new Handler(Looper.getMainLooper());
    static final Runnable unmuteLater = new Runnable() { public void run() { unmute(); } };

    /** Ton-Befehle in einem eigenen Thread: Hängt der Ton des Sticks (z. B. beim Wechsel zur Box),
     *  darf das nie die Anzeige und die Fernbedienung einfrieren. */
    static final java.util.concurrent.ExecutorService audio = java.util.concurrent.Executors.newSingleThreadExecutor();

    static void volume(final Context c, final int dir, final boolean onlyIfMuted) {
        if (c == null) return;
        audio.execute(new Runnable() {
            public void run() {
                try {
                    AudioManager am = (AudioManager) c.getSystemService(AUDIO_SERVICE);
                    if (onlyIfMuted && !am.isStreamMute(AudioManager.STREAM_MUSIC)) return;
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, dir, 0);
                } catch (Exception ignored) { }
            }
        });
    }

    static void mute() {
        if (appCtx == null || muted) return;
        volume(appCtx, AudioManager.ADJUST_MUTE, false);
        muted = true;
        mh.removeCallbacks(unmuteLater);
        mh.postDelayed(unmuteLater, 9000); // Sicherheit: nie stumm hängen bleiben
    }

    /** Falls ein früherer Lauf stumm hängen geblieben ist: Ton sicher wieder an. */
    static void unmuteHard(Context c) {
        volume(c.getApplicationContext(), AudioManager.ADJUST_UNMUTE, true);
        muted = false;
    }

    static void unmute() {
        mh.removeCallbacks(unmuteLater);
        if (appCtx == null || !muted) return;
        volume(appCtx, AudioManager.ADJUST_UNMUTE, false);
        muted = false;
    }

    // ---------- Position im aktuellen Song ----------
    static long curDur = 0, lastPos = -1, lastPosAt = 0, trackAt = 0;
    static boolean playing = true;
    static float speed = 1f;
    static MediaController current;
    static int foreignInRow = 0;

    // Ersatz-Uhr, falls YouTube keine Position meldet: zählt nur, während wirklich abgespielt wird
    static long wallBase = 0, wallStart = 0;

    static void trackStarted(MediaMetadata m) {
        curDur = m == null ? 0 : m.getLong(MediaMetadata.METADATA_KEY_DURATION);
        lastPos = -1;
        trackAt = SystemClock.elapsedRealtime();
        wallBase = 0;
        wallStart = playing ? trackAt : 0;
        silentMs = 0;
    }

    /** Wirklich gehörte Zeit im aktuellen Song und wie lange schon kein Ton kommt, obwohl YouTube "spielt". */
    static long heardMs = 0, silentMs = 0;
    static int stalls = 0;

    static void applyState(PlaybackState s) {
        if (s == null) return;
        long now = SystemClock.elapsedRealtime();
        boolean nowPlaying = s.getState() == PlaybackState.STATE_PLAYING;
        if (nowPlaying && wallStart == 0) wallStart = now;
        if (!nowPlaying && wallStart > 0) { wallBase += now - wallStart; wallStart = 0; }
        playing = nowPlaying;
        if (s.getPosition() > 0) {
            lastPos = s.getPosition();
            lastPosAt = s.getLastPositionUpdateTime() > 0 ? s.getLastPositionUpdateTime() : now;
            speed = s.getPlaybackSpeed() > 0 ? s.getPlaybackSpeed() : 1f;
        }
    }

    /** Aktuelle Position im Song in ms (aus YouTube, sonst nur gezählte Abspielzeit). */
    static long position() {
        long now = SystemClock.elapsedRealtime();
        if (lastPos >= 0) return lastPos + (playing ? (long) ((now - lastPosAt) * speed) : 0);
        return wallBase + (wallStart > 0 ? now - wallStart : 0);
    }

    static boolean isPlaying() { return playing; }

    /** Nach einem Ton-Wechsel (Box kam dazu): YouTube anstupsen, damit es weiterspielt. */
    static void resumePlay() {
        if (embed) { if (active) HomeWatcherService.embedCmd("play()"); return; }
        try { if (active && current != null) current.getTransportControls().play(); } catch (Exception ignored) { }
    }

    /** OK / ⏯ während der Anzeige: Pause bzw. weiter. */
    static void togglePause() {
        if (embed) {
            if (!active) return;
            HomeWatcherService.embedCmd(playing ? "pause()" : "play()");
            if (playing) { lastPos = position(); lastPosAt = SystemClock.elapsedRealtime(); }
            playing = !playing;   // sofort anzeigen, der Player bestätigt gleich
            return;
        }
        try {
            if (current == null) return;
            if (playing) current.getTransportControls().pause();
            else current.getTransportControls().play();
        } catch (Exception ignored) { }
    }

    static boolean positionKnown() { return lastPos >= 0; }

    /** Zurück-Taste: YouTube pausieren. */
    static void pauseYouTube() {
        if (embed) { HomeWatcherService.embedCmd("pause()"); return; }
        try { if (current != null) current.getTransportControls().pause(); } catch (Exception ignored) { }
    }

    // ---------- Mediensitzungen beobachten ----------
    final Handler h = new Handler(Looper.getMainLooper());
    final Map<MediaController, MediaController.Callback> watched = new HashMap<>();
    MediaSessionManager msm;

    final MediaSessionManager.OnActiveSessionsChangedListener sessions = new MediaSessionManager.OnActiveSessionsChangedListener() {
        @Override
        public void onActiveSessionsChanged(List<MediaController> list) { attach(list); }
    };

    /** Kurz vor Songende selbst weiterschalten, damit YouTube kein fremdes Video startet. */
    final Runnable endCheck = new Runnable() {
        @Override
        public void run() {
            h.postDelayed(this, 400);
            if (active && embed) return;   // eigener Player: eigene Überwachung (embedCheck)
            // manche Apps melden die Position nur auf Nachfrage
            try { if (active && current != null) applyState(current.getPlaybackState()); } catch (Exception ignored) { }
            long since = SystemClock.elapsedRealtime() - launchedAt;
            // alle 3 s: neue YouTube-Sitzungen suchen (YouTube baut seine Sitzung manchmal neu auf)
            if (active && msm != null && ++scan % 8 == 0) {
                try { attach(msm.getActiveSessions(new ComponentName(MediaWatcher.this, MediaWatcher.class))); } catch (Exception ignored) { }
            }
            // lädt zu lange -> YouTube sichtbar und bedienbar machen (Profil-Auswahl, Werbung …)
            if (active && awaitingOurs && since > 5000 && !waitShown) { waitShown = true; HomeWatcherService.overlayWaiting(true); }
            if (waitShown && (!active || !awaitingOurs)) { waitShown = false; HomeWatcherService.overlayWaiting(false); }
            // Wir hängen noch an einer alten YouTube-Sitzung, eine andere spielt schon: zu der wechseln
            if (active && awaitingOurs && since > 4000) {
                try {
                    PlaybackState cur = current == null ? null : current.getPlaybackState();
                    if (cur == null || cur.getState() != PlaybackState.STATE_PLAYING)
                        for (MediaController w : watched.keySet()) {
                            PlaybackState ws = w.getPlaybackState();
                            if (ws != null && ws.getState() == PlaybackState.STATE_PLAYING) {
                                current = w;
                                applyState(ws);
                                break;
                            }
                        }
                } catch (Exception ignored) { }
            }
            // Song läuft schon, wurde aber nicht erkannt (z. B. gleicher Titel wie vorher): nochmal prüfen
            if (active && awaitingOurs && since > 4000 && current != null) {
                try {
                    PlaybackState ps = current.getPlaybackState();
                    MediaMetadata md = current.getMetadata();
                    if (ps != null && ps.getState() == PlaybackState.STATE_PLAYING && md != null) {
                        if (since > 15000) prevTitle = null;   // "gleicher Titel wie vorher" gilt nicht mehr
                        onTrack(md);
                    }
                } catch (Exception ignored) { }
            }
            // hängt nach 12 s immer noch (z. B. YouTube hat das Video nach dem Profil verworfen): einmal neu öffnen
            if (active && awaitingOurs && !retryTried && since > 12000) {
                retryTried = true;
                log(MediaWatcher.this, "Song lädt nach 12 s nicht, öffne nochmal");
                play(MediaWatcher.this, 0, true);
                return;
            }
            // Notbremse: Song lädt seit 30 Sekunden nicht -> nächster Song, nach 3 Fehlversuchen Schluss
            if (active && awaitingOurs && SystemClock.elapsedRealtime() - launchedAt > 30000) {
                stuck++;
                unmute();
                if (stuck >= 3) {
                    log(MediaWatcher.this, "YouTube lädt nicht, Shuffle beendet");
                    stop();
                } else {
                    log(MediaWatcher.this, "Song lädt nicht, nächster Versuch");
                    pos++;
                    HomeWatcherService.overlaySwitching();
                    play(MediaWatcher.this);
                }
            }
            // Hänger erkennen: YouTube meldet "spielt", aber es kommt seit 7 s kein Ton -> Song an der gehörten Stelle neu öffnen
            if (active && !awaitingOurs && playing && appCtx != null) {
                boolean sound = false;
                try { sound = ((AudioManager) appCtx.getSystemService(AUDIO_SERVICE)).isMusicActive(); } catch (Exception ignored) { }
                if (sound) { heardMs += 400; silentMs = 0; }
                else silentMs += 400;
                if (silentMs >= 7000) {
                    silentMs = 0;
                    if (stalls < 2) {
                        stalls++;
                        long at = Math.max(0, heardMs - 4000);
                        log(MediaWatcher.this, "Hänger: YouTube spielt, aber kein Ton (gehört " + heardMs / 1000 + " s) -> neu öffnen bei " + at / 1000 + " s");
                        HomeWatcherService.overlayStatus("Hänger erkannt – lade neu …");
                        heardMs = at;
                        play(MediaWatcher.this, at, true);
                        return;
                    } else if (stalls == 2) {
                        stalls++;
                        log(MediaWatcher.this, "Song hängt immer wieder -> nächster Song");
                        pos++;
                        HomeWatcherService.overlaySwitching();
                        play(MediaWatcher.this);
                        return;
                    }
                }
            }
            if (!active || curDur <= 0 || !positionKnown() || !playing) return;
            if (SystemClock.elapsedRealtime() - launchedAt < 8000) return;
            if (position() >= curDur - 1500) {
                log(MediaWatcher.this, "Songende erreicht, nächster Song (pos=" + position() + " dur=" + curDur + ")");
                pos++;
                HomeWatcherService.overlaySwitching();
                play(MediaWatcher.this);
            }
        }
    };

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        instance = this;
        appCtx = getApplicationContext();
        try {
            msm = (MediaSessionManager) getSystemService(MEDIA_SESSION_SERVICE);
            ComponentName me = new ComponentName(this, MediaWatcher.class);
            msm.addOnActiveSessionsChangedListener(sessions, me, h);
            attach(msm.getActiveSessions(me));
            log(this, "MediaWatcher bereit");
        } catch (Exception e) {
            log(this, "MediaWatcher: keine Berechtigung " + e);
        }
        h.removeCallbacks(endCheck);
        h.post(endCheck);
    }

    @Override
    public void onListenerDisconnected() {
        try { if (msm != null) msm.removeOnActiveSessionsChangedListener(sessions); } catch (Exception ignored) { }
        h.removeCallbacks(endCheck);
        if (instance == this) instance = null;
        super.onListenerDisconnected();
    }

    void attach(List<MediaController> list) {
        if (list == null) return;
        for (final MediaController mc : list) {
            boolean known = false;
            for (MediaController w : watched.keySet()) if (w.getSessionToken().equals(mc.getSessionToken())) known = true;
            if (known) continue;
            String p = mc.getPackageName();
            if (p == null || !p.contains("youtube")) continue;
            MediaController.Callback cb = new MediaController.Callback() {
                @Override
                public void onMetadataChanged(MediaMetadata m) { current = mc; onTrack(m); }

                @Override
                public void onPlaybackStateChanged(PlaybackState s) {
                    // nur die Sitzung, die wirklich spielt, ist "die aktuelle" (YouTube hat manchmal alte Sitzungen offen)
                    boolean live = s != null && (s.getState() == PlaybackState.STATE_PLAYING || s.getState() == PlaybackState.STATE_BUFFERING);
                    if (current == null || current == mc || live) { current = mc; applyState(s); }
                }

                @Override
                public void onSessionDestroyed() { watched.remove(mc); }
            };
            mc.registerCallback(cb, h);
            watched.put(mc, cb);
            PlaybackState ps = mc.getPlaybackState();
            boolean live = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
            log(this, "beobachte " + p + (live ? " (spielt)" : ""));
            if (current == null || live) current = mc;
            if (live || current == mc) onTrack(mc.getMetadata());
        }
    }

    void onTrack(MediaMetadata m) {
        if (!active || m == null || embed) return;
        String t = m.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (t == null || t.isEmpty()) return;
        String artist = m.getString(MediaMetadata.METADATA_KEY_ARTIST);
        long since = SystemClock.elapsedRealtime() - launchedAt;
        boolean stale = prevTitle != null && t.equals(prevTitle) && since < 15000;
        String expected = expectedTitle(this);
        boolean wrong = !sameSong(t, expected) && otherRapper(t, artist, m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST));
        if (wrong && (awaitingOurs || since < 7000)) {
            // z. B. die Box schickt beim Verbinden "Play" an ein altes Video: das ist nicht unser Song
            log(this, "falsches Video: " + t + " / " + artist + " (erwartet: " + expected + ")");
            if (!fixTried && since > 2500) {
                fixTried = true;
                mute();
                HomeWatcherService.overlaySwitching();
                play(this, 0, true);
            }
            return;
        }
        if (!stale && ((awaitingOurs && since < 60000) || since < 7000)) {
            awaitingOurs = false;
            stuck = 0;
            // der Song, den wir gerade gestartet haben
            if (!t.equals(ourTitle)) {
                trackStarted(m);
                foreignInRow = 0;
                log(this, "unser Song: " + t + " / " + artist + " dur=" + curDur);
                Library.record(this, whoSings(t, artist), LyricsOverlay.cleanTitle(t, whoSings(t, artist)));
                Library.history(this, currentId(), whoSings(t, artist), LyricsOverlay.cleanTitle(t, whoSings(t, artist)));
                unmute();
                HomeWatcherService.overlayTrack(t, artist, curDur);
                prefetchNext(this);
            }
            ourTitle = t;
            return;
        }
        if (t.equals(ourTitle)) return;
        // Songtext-/Audio-Modus von YouTube meldet die Song-Version mit anderem Titel: gleicher Song
        String author = m.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        boolean mine = sameSong(t, ourTitle);
        for (String mem : members) {
            String r = norm(mem);
            if (hasWord(t, r) || hasWord(artist, r) || hasWord(author, r)) mine = true;
        }
        if (mine) {
            log(this, "bleibt: " + t + " / " + artist);
            if (!sameSong(t, ourTitle)) {
                trackStarted(m);
                HomeWatcherService.overlayTrack(t, artist, curDur);
            }
            ourTitle = t;
            return;
        }
        // Schutz gegen Endlosschleife (z. B. Werbung, die vor jedem Song kommt)
        foreignInRow++;
        if (foreignInRow > 2) {
            log(this, "fremd (" + t + "), aber schon " + foreignInRow + "x hintereinander: lasse laufen (Werbung?)");
            unmute();
            return;
        }
        log(this, "fremd: " + t + " / " + artist + " -> stumm + nächster Song");
        mute();
        HomeWatcherService.overlaySwitching();
        if (since < 3000) return;
        pos++;
        play(this);
    }

    /** Titel des Songs, den wir gerade gestartet haben (aus unserer Songliste), oder null. */
    static String expectedTitle(Context c) {
        String id = currentId();
        if (id == null) return null;
        String v = titles(c).get(id);
        return v == null ? null : v.split("\u0000")[0];
    }

    /** Nennt der Titel einen unserer Rapper, der in der laufenden Auswahl gar nicht vorkommt? */
    static boolean otherRapper(String t, String artist, String author) {
        if (listName != null) return false;
        for (String mem : members) {
            String n = norm(mem);
            if (hasWord(t, n) || hasWord(artist, n) || hasWord(author, n)) return false;
        }
        for (Rapper r : Rapper.LIST) {
            if (r.isSpecial()) continue;
            String n = norm(r.name);
            if (n.length() < 3) continue;
            if (hasWord(t, n) || hasWord(artist, n) || hasWord(author, n)) return true;
        }
        return false;
    }

    static java.util.Map<String, String> titles;

    /** Titel eines Songs aus einer Playlist bekannt machen (falls er nicht schon bekannt ist). */
    static synchronized void addTitle(Context c, String id, String value) {
        java.util.Map<String, String> t = titles(c);
        if (!t.containsKey(id)) t.put(id, value);
    }

    /** Titel aller bekannten Songs (Video-ID -> "Titel\0Rapper"). */
    static synchronized java.util.Map<String, String> titles(Context c) {
        if (titles == null) {
            java.util.Map<String, String> t = new java.util.HashMap<>();
            for (Rapper r : Rapper.LIST)
                if (!r.isSpecial()) for (String[] s : r.songsWithTitles(c)) t.put(s[0], s[1] + "\u0000" + r.name);
            titles = t;
        }
        return titles;
    }

    /** Songtext des nächsten Songs vorladen, damit er sofort da ist. */
    static void prefetchNext(final Context c) {
        if (queue.size() <= pos + 1) return;
        final String id = queue.get(pos + 1);
        new Thread(new Runnable() {
            public void run() {
                String v = titles(c).get(id);
                if (v == null) return;
                String[] p = v.split("\u0000");
                LyricsOverlay.prefetch(p[1], LyricsOverlay.cleanTitle(p[0], p[1]));
            }
        }).start();
    }

    /** Welcher Rapper singt? (für Mix/Favoriten und den Wochen-Rückblick) */
    static String whoSings(String title, String artist) {
        for (String m : members) {
            String n = norm(m);
            if (hasWord(artist, n) || hasWord(title, n)) return m;
        }
        return members.length > 0 ? members[0] : rapperName;
    }

    /** Video-ID des Songs, der gerade läuft. */
    static String currentId() {
        return queue.isEmpty() || pos >= queue.size() ? null : queue.get(pos);
    }

    /** ▼: aktueller Song als Favorit an/aus. */
    static boolean toggleFavorite(Context c) {
        String id = currentId();
        if (id == null) return false;
        return Library.toggleFavorite(c, id, ourTitle, ourTitle == null ? rapperName : whoSings(ourTitle, null));
    }

    /** ▲: Song nie wieder spielen und gleich weiter. */
    static void blockCurrent(Context c) {
        String id = currentId();
        if (id == null) return;
        Library.block(c, id);
        log(c, "gesperrt: " + id + " " + ourTitle);
        queue.remove(pos);
        if (queue.isEmpty()) return;
        HomeWatcherService.overlaySwitching();
        play(c);
    }

    static String norm(String x) {
        if (x == null) return "";
        return x.toLowerCase()
                .replaceAll("[\\(\\[][^\\)\\]]*[\\)\\]]", " ")
                .replaceAll("[^a-z0-9]+", " ").trim();
    }

    /** Ganzes Wort: "che" passt zu "che - Bae", aber nicht zu "Cherry". */
    static boolean hasWord(String text, String normName) {
        if (text == null || normName.isEmpty()) return false;
        return (" " + norm(text) + " ").contains(" " + normName + " ");
    }

    /** "Ken Carson - margiela (Official Music Video)" und "margiela" sind derselbe Song. */
    static boolean sameSong(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        if (x.equals(y)) return true;
        return (y.length() >= 6 && x.contains(y)) || (x.length() >= 6 && y.contains(x));
    }
}
