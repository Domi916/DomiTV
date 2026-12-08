package at.domi.tvlauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Beobachtet, welches Fenster gerade im Vordergrund ist.
 * Sobald die Amazon-Startseite erscheint (Home-Taste, Einschalten, Neustart),
 * wird sofort Domi TV geöffnet. Die Amazon-Einstellungen bleiben unberührt.
 */
public class HomeWatcherService extends AccessibilityService {

    static final String TAG = "DomiTV";
    static final String AMAZON_LAUNCHER = "com.amazon.tv.launcher";

    /** true, wenn du die Amazon-Startseite bewusst über Domi TV geöffnet hast. */
    static volatile boolean allowAmazonHome = false;

    private long lastLaunch = 0;

    // ---------- Songtext-/Audio-Anzeige über YouTube ----------
    static HomeWatcherService instance;
    LyricsOverlay overlay;

    static long lastSkip = 0;
    long downAt = 0;
    boolean likeDone = false;

    static void overlayShow(final int rapper) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() {
            if (s.overlay == null) s.overlay = new LyricsOverlay(s);
            s.overlay.show(rapper);
        } });
    }

    static void overlayHide() {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.hide(); } });
    }

    static void overlayTrack(final String title, final String artist, final long dur) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.track(title, artist, dur); } });
    }

    /** Stick schlafen legen (wie Ausschalten mit der Fernbedienung). true = hat geklappt. */
    static boolean sleepNow(Context c) {
        HomeWatcherService s = instance;
        if (s != null && android.os.Build.VERSION.SDK_INT >= 28) {
            try { if (s.performGlobalAction(8 /* GLOBAL_ACTION_LOCK_SCREEN */)) return true; } catch (Exception ignored) { }
        }
        return Admin.lock(c);
    }

    // ---------- eigener Player (liegt in der Songtext-Anzeige) ----------
    static void embedLoad(final String id, final long startMs) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() {
            if (s.overlay == null) s.overlay = new LyricsOverlay(s);
            s.overlay.loadVideo(id, startMs);
        } });
    }

    static void embedCmd(final String js) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.playerCmd(js); } });
    }

    static void embedClose() {
        final HomeWatcherService s = instance;
        if (s == null) return;
        if (Looper.myLooper() == Looper.getMainLooper()) { if (s.overlay != null) s.overlay.closePlayer(); return; }
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.closePlayer(); } });
    }

    static void overlayBadge(final String text) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null && s.overlay.added) s.overlay.badge(text); } });
    }

    static void overlayStatus(final String text) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.setStatus(text); } });
    }

    static void overlayWaiting(final boolean on) {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.setWaiting(on); } });
    }

    static void overlaySwitching() {
        final HomeWatcherService s = instance;
        if (s == null) return;
        s.h.post(new Runnable() { public void run() { if (s.overlay != null) s.overlay.switching(); } });
    }
    /** Zeitpunkt, an dem der Bildschirm ausging: kurz danach nie umleiten, sonst weckt das den Fernseher wieder auf. */
    private long screenOffAt = -100000;
    private final Handler h = new Handler(Looper.getMainLooper());

    private final BroadcastReceiver power = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            if ("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED".equals(i.getAction())) {
                // Box hat sich von selbst verbunden, aber es läuft kein Rapper-Mix: wieder trennen
                int st = i.getIntExtra("android.bluetooth.profile.extra.STATE", -1);
                android.bluetooth.BluetoothDevice d = i.getParcelableExtra("android.bluetooth.device.extra.DEVICE");
                if (JblBox.isJbl(d)) JblBox.connected = st == 2;
                // Box kam mitten im Song dazu: YouTube weiterspielen lassen
                if (st == 2 && JblBox.isJbl(d) && MediaWatcher.active) MediaWatcher.boxJoined(HomeWatcherService.this);
                if (st == 2 && JblBox.isJbl(d) && !JblBox.wanted) {
                    h.postDelayed(new Runnable() {
                        @Override
                        public void run() { if (!JblBox.wanted) JblBox.disconnect(HomeWatcherService.this); }
                    }, 1500);
                }
                return;
            }
            if (Intent.ACTION_SCREEN_OFF.equals(i.getAction())) {
                screenOffAt = SystemClock.elapsedRealtime();
                h.removeCallbacksAndMessages(null);
                JblBox.wanted = false;
                JblBox.manual = false;
            }
        }
    };

    /** Nur zum Testen im Emulator: Anzeige mit einem Song zeigen. */
    private final BroadcastReceiver test = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            int r = i.getIntExtra("rapper", 0);
            String t = i.getStringExtra("title");
            if (overlay == null) overlay = new LyricsOverlay(HomeWatcherService.this);
            if ("hide".equals(t)) { overlay.hide(); return; }
            if ("wait".equals(t)) { overlay.setWaiting(true); return; }
            if ("nowait".equals(t)) { overlay.setWaiting(false); return; }
            if ("embed".equals(t)) {
                java.util.List<String> ids = new java.util.ArrayList<>(java.util.Arrays.asList(i.getStringExtra("ids").split(",")));
                MediaWatcher.testNoFallback = i.getBooleanExtra("nofallback", false);
                MediaWatcher.startList(HomeWatcherService.this, "com.google.android.youtube.tv", "daily", ids);
                return;
            }
            if ("stop".equals(t)) { MediaWatcher.stop(); return; }
            if ("log".equals(t)) { if (overlay != null) overlay.showLog(); return; }
            MediaWatcher.appCtx = getApplicationContext();
            MediaWatcher.active = true;
            MediaWatcher.rapperIndex = r;
            MediaWatcher.lastPos = -1;
            MediaWatcher.playing = true;
            MediaWatcher.wallBase = i.getIntExtra("at", 0);
            MediaWatcher.wallStart = SystemClock.elapsedRealtime();
            MediaWatcher.curDur = 170000;
            MediaWatcher.albumTitle = null;
            MediaWatcher.mood = null;
            if (i.getBooleanExtra("album", false)) {
                for (Album a : Album.load(getApplicationContext(), true)) {
                    if (a.rapper == r && a.tracks.size() > 3) {
                        MediaWatcher.albumTitle = a.title;
                        MediaWatcher.queue.clear();
                        MediaWatcher.queue.addAll(a.tracks);
                        MediaWatcher.pos = 2;
                        break;
                    }
                }
            }
            overlay.show(r);
            overlay.track(t, i.getStringExtra("artist"), i.getLongExtra("dur", 0));
        }
    };

    // ---------- Notausgang ----------
    // Hängt der Haupt-Thread (z. B. weil Ton oder Bluetooth des Sticks blockieren), bliebe die Songtext-Anzeige
    // eingefroren über allem liegen und keine Taste ginge mehr. Dann: Protokoll schreiben und Domi TV neu starten
    // (Android startet den Dienst von selbst wieder, die Anzeige ist weg und die Fernbedienung geht wieder).
    static volatile long mainBeat = SystemClock.uptimeMillis();
    private final Handler beatH = new Handler(Looper.getMainLooper());
    private final Runnable beat = new Runnable() {
        public void run() { mainBeat = SystemClock.uptimeMillis(); beatH.postDelayed(this, 1000); }
    };
    private static Thread dog;
    static final long FREEZE_MS = 8000;

    private void startWatchdog() {
        beatH.removeCallbacks(beat);
        beatH.post(beat);
        if (dog != null) return;
        final java.io.File log = new java.io.File(getFilesDir(), "shuffle.log");
        dog = new Thread(new Runnable() {
            public void run() {
                while (true) {
                    try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                    long stuck = SystemClock.uptimeMillis() - mainBeat;
                    LyricsOverlay o = instance == null ? null : instance.overlay;
                    boolean shown = MediaWatcher.active || (o != null && o.added) || MainActivity.visible;
                    if (!shown || stuck < FREEZE_MS) continue;
                    StringBuilder sb = new StringBuilder("EINGEFROREN seit " + stuck / 1000 + " s, Domi TV startet neu. Haupt-Thread:\n");
                    StackTraceElement[] st = Looper.getMainLooper().getThread().getStackTrace();
                    for (int i = 0; i < Math.min(30, st.length); i++) sb.append("    at ").append(st[i]).append('\n');
                    Log.e(TAG, sb.toString());
                    try {
                        getSharedPreferences("domitv", MODE_PRIVATE).edit().putLong("freezeAt", System.currentTimeMillis()).commit();
                    } catch (Throwable ignored) { }
                    try {
                        java.io.FileWriter w = new java.io.FileWriter(log, true);
                        w.write(new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.ROOT).format(new java.util.Date()) + " " + sb);
                        w.close();
                    } catch (Throwable ignored) { }
                    // lief gerade der eigene Player: für diese WebView-Version einen Tag lang die YouTube-App nehmen
                    if (MediaWatcher.active && MediaWatcher.embed && EmbedPlayer.lastWv != null) {
                        try {
                            getSharedPreferences("domitv", MODE_PRIVATE).edit()
                                    .putString("embedBadWv", EmbedPlayer.lastWv).putLong("embedBadAt", System.currentTimeMillis())
                                    .putString("embedDiag", "Stick eingefroren · " + EmbedPlayer.lastWv).commit();
                        } catch (Throwable ignored) { }
                    }
                    android.os.Process.killProcess(android.os.Process.myPid());
                }
            }
        }, "DomiTV-Wachhund");
        dog.setDaemon(true);
        dog.start();
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        startWatchdog();
        try {
            android.accessibilityservice.AccessibilityServiceInfo info = getServiceInfo();
            info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            setServiceInfo(info);
            Log.i(TAG, "Tastenfilter aktiv, flags=" + info.flags);
        } catch (Exception ex) { Log.e(TAG, "Tastenfilter", ex); }
        if ((getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) registerReceiver(test, new IntentFilter("at.domi.tvlauncher.TEST_OVERLAY"));
        IntentFilter f = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        f.addAction("android.bluetooth.a2dp.profile.action.CONNECTION_STATE_CHANGED");
        registerReceiver(power, f);
    }

    @Override
    public void onDestroy() {
        try { unregisterReceiver(power); } catch (Exception ignored) { }
        try { unregisterReceiver(test); } catch (Exception ignored) { }
        if (overlay != null) overlay.hide();
        if (instance == this) instance = null;
        super.onDestroy();
    }

    /** Netflix, Prime, Disney+, Spotify … (nicht YouTube): dann hörst du offensichtlich keinen Shuffle mehr. */
    static boolean isOtherApp(String pkg) {
        for (AppDef a : AppDef.APPS) {
            if ("youtube".equals(a.id)) continue;
            for (String p : a.pakete) if (p.equals(pkg)) return true;
        }
        return false;
    }

    private boolean awake() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null && !pm.isInteractive()) return false;
        return SystemClock.elapsedRealtime() - screenOffAt > 6000;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null || event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence p = event.getPackageName();
        if (p == null) return;
        String pkg = p.toString();
        String cls = event.getClassName() == null ? "" : event.getClassName().toString();
        Log.i(TAG, "Fenster: " + pkg + " / " + cls);

        // Notbremse: Shuffle läuft, aber YouTube ist nicht mehr vorne (Home-Taste, andere App) -> Anzeige weg
        if (MediaWatcher.active && SystemClock.elapsedRealtime() - MediaWatcher.launchedAt > 4000
                && (pkg.equals(AMAZON_LAUNCHER) || isOtherApp(pkg))) {
            MediaWatcher.log(this, "YouTube nicht mehr vorne (" + pkg + "), Shuffle beendet");
            MediaWatcher.stop();
        }

        if (pkg.equals(getPackageName())) {
            allowAmazonHome = false;
            return;
        }

        if (pkg.equals(AMAZON_LAUNCHER)) {
            if (allowAmazonHome) return;
            if (cls.contains("Settings")) return;
            if (!cls.contains("Home")) return;
            long now = SystemClock.elapsedRealtime();
            if (now - lastLaunch < 1200) return;
            if (!awake()) return; // Fernseher wird gerade ausgeschaltet: in Ruhe lassen
            lastLaunch = now;
            // kurz warten: Beim Ausschalten blitzt die Amazon-Startseite manchmal auf
            h.removeCallbacksAndMessages(null);
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (!awake() || allowAmazonHome) return;
                    Intent i = new Intent(HomeWatcherService.this, MainActivity.class);
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                    try {
                        startActivity(i);
                        Log.i(TAG, "Amazon-Startseite erkannt, Domi TV geöffnet");
                    } catch (Exception e) {
                        Log.e(TAG, "Konnte Domi TV nicht öffnen", e);
                    }
                }
            }, 700);
            return;
        }

        // Eine andere App ist offen (z. B. Netflix): ab jetzt wieder umleiten
        if (!pkg.equals("com.android.systemui") && !pkg.startsWith("com.amazon.tv.")) {
            allowAmazonHome = false;
        }
    }

    /** Während des Rapper-Shuffles: ⏩ (Vorspulen) springt zum nächsten Song des Rappers. */
    @Override
    protected boolean onKeyEvent(android.view.KeyEvent e) {
        int k = e.getKeyCode();
        if (e.getAction() == android.view.KeyEvent.ACTION_UP) Log.i(TAG, "Taste " + k + " shuffle=" + MediaWatcher.active);
        if (MediaWatcher.active && (k == android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                || k == android.view.KeyEvent.KEYCODE_MEDIA_NEXT)) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) MediaWatcher.skip(this);
            return true;
        }
        boolean overlayOn = MediaWatcher.active && overlay != null && (overlay.mode != LyricsOverlay.VIDEO || MediaWatcher.embed);
        // YouTube wartet auf eine Eingabe (Profil-Auswahl o. ä.): Tasten an YouTube durchlassen, nur ↩ und ⏩ bleiben bei uns
        if (overlayOn && overlay.waiting && k != android.view.KeyEvent.KEYCODE_BACK
                && k != android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD && k != android.view.KeyEvent.KEYCODE_MEDIA_NEXT) {
            if ((k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER)
                    && e.getAction() == android.view.KeyEvent.ACTION_UP) MediaWatcher.userPickedInYouTube(this);
            return false;
        }
        if (overlayOn && e.getAction() == android.view.KeyEvent.ACTION_DOWN) overlay.poke();
        // OK / ⏯: Pause bzw. weiter (in der Songtext-/Audio-Anzeige)
        if (overlayOn && (k == android.view.KeyEvent.KEYCODE_DPAD_CENTER || k == android.view.KeyEvent.KEYCODE_ENTER
                || k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || k == android.view.KeyEvent.KEYCODE_MEDIA_PLAY
                || k == android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) MediaWatcher.togglePause();
            return true;
        }
        // ◀ ▶: vorheriger / nächster Song
        if (overlayOn && (k == android.view.KeyEvent.KEYCODE_DPAD_LEFT || k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                // Party-Modus: nicht dauernd weiterdrücken – frühestens 20 s nachdem ein Song angefangen hat
                long since = SystemClock.elapsedRealtime() - Math.max(lastSkip, MediaWatcher.launchedAt);
                if (LyricsOverlay.party && since < 20000) {
                    if (overlay != null) overlay.badge("Party-Modus  ·  noch " + ((20000 - since) / 1000 + 1) + " s");
                    return true;
                }
                lastSkip = SystemClock.elapsedRealtime();
                if (k == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) MediaWatcher.skip(this);
                else MediaWatcher.previous(this);
            }
            return true;
        }
        // ▼ Favorit ♥   ▲ Song nie wieder
        if (overlayOn && k == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
            // ▼ gedrückt halten (~0,8 s): "Mehr wie das"
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) downAt = SystemClock.elapsedRealtime();
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && !likeDone
                    && SystemClock.elapsedRealtime() - downAt > 800) {
                likeDone = true;
                int n = MediaWatcher.moreLikeThis(this);
                overlay.badge(n > 0 ? "Mehr wie das  ·  danach " + n + " ähnliche Songs" : "Keine ähnlichen Songs gefunden");
                return true;
            }
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                if (likeDone) { likeDone = false; return true; }
                boolean fav = MediaWatcher.toggleFavorite(this);
                overlay.badge(fav ? "♥  Zu Favoriten hinzugefügt" : "Aus Favoriten entfernt");
                overlay.updateFav();
            }
            return true;
        }
        if (overlayOn && k == android.view.KeyEvent.KEYCODE_DPAD_UP) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                overlay.badge("Song kommt nicht mehr");
                MediaWatcher.blockCurrent(this);
            }
            return true;
        }
        // ☰ Menü-Taste: Anzeige wechseln (Songtext → Audio → Video)
        if (MediaWatcher.active && k == android.view.KeyEvent.KEYCODE_MENU) {
            if (overlay == null) overlay = new LyricsOverlay(this);
            // ☰ gedrückt halten: Protokoll anzeigen (zum Fehlersuchen, abfotografieren)
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) downAt = SystemClock.elapsedRealtime();
            if (e.getAction() == android.view.KeyEvent.ACTION_DOWN && !likeDone && SystemClock.elapsedRealtime() - downAt > 800) {
                likeDone = true;
                overlay.showLog();
                return true;
            }
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                if (likeDone) { likeDone = false; return true; }
                overlay.cycleMode();
            }
            return true;
        }
        // Zurück während des Shuffles: Musik aus, zurück zu Domi TV
        // Notausgang: Songtext-Anzeige hängt, obwohl kein Shuffle mehr läuft -> ↩ macht sie zu
        if (!MediaWatcher.active && overlay != null && overlay.added && k == android.view.KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                overlay.hide();
                MediaWatcher.pauseYouTube();
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                try { startActivity(i); } catch (Exception ignored) { }
            }
            return true;
        }
        if (MediaWatcher.active && k == android.view.KeyEvent.KEYCODE_BACK) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                MediaWatcher.pauseYouTube();
                MediaWatcher.stop();
                if (overlay != null) overlay.hide();
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
                try { startActivity(i); } catch (Exception ignored) { }
            }
            return true;
        }
        // ⏪ (Zurückspulen) während des Shuffles: Shuffle aus, du kannst in YouTube frei wählen
        if (MediaWatcher.active && (k == android.view.KeyEvent.KEYCODE_MEDIA_REWIND
                || k == android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS)) {
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                MediaWatcher.log(this, "Shuffle aus per ⏪");
                MediaWatcher.stop();
                android.widget.Toast.makeText(this, "Shuffle aus – du kannst jetzt frei wählen", android.widget.Toast.LENGTH_SHORT).show();
            }
            return true;
        }
        return false;
    }

    @Override
    public void onInterrupt() { }
}
