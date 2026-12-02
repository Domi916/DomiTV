package at.domi.tvlauncher;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.webkit.ConsoleMessage;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Eigener Musik-Player: der offizielle YouTube-Player zum Einbetten (IFrame-API) in einer WebView.
 * Damit läuft die Musik direkt in Domi TV – keine YouTube-App, kein Raten über Mediensitzungen:
 * Zustand, Position und Songende kommen exakt vom Player.
 */
final class EmbedPlayer {
    static final String TAG = "DomiTV";
    /** Herkunft der Seite = App-ID, so verlangt es YouTube für Apps (Referer "https://<App-ID>", sonst Fehler 150/152/153). */
    static final String ORIGIN = "https://at.domi.tvlauncher";

    final WebView web;
    final Handler ui = new Handler(Looper.getMainLooper());
    boolean destroyed = false;
    static volatile String lastWv = null;
    /** Seite + YouTube-Skript fertig? Vorher gemerkte Songs werden dann geladen. */
    boolean jsReady = false;
    String pendId = null;
    long pendStart = 0;

    static final String HTML = "<!DOCTYPE html><html><head>"
            + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
            + "<style>html,body{margin:0;padding:0;background:#000;width:100%;height:100%;overflow:hidden}"
            + "#p{position:absolute;left:0;top:0;width:100%;height:100%}</style></head><body><div id='p'></div><script>"
            + "var player=null,ready=false,want=null,cur='',last=-9;"
            + "function onYouTubeIframeAPIReady(){"
            + " player=new YT.Player('p',{width:'100%',height:'100%',"
            + "  playerVars:{autoplay:1,controls:0,disablekb:1,fs:0,rel:0,iv_load_policy:3,playsinline:1,"
            + "   origin:'" + ORIGIN + "',widget_referrer:'" + ORIGIN + "/'},"
            + "  events:{onReady:function(){ready=true;Domi.ready();if(want){var w=want;want=null;load(w[0],w[1]);}},"
            + "   onStateChange:function(e){send(e.data);},"
            + "   onError:function(e){showErr(e.data);Domi.error(e.data,cur);}}});}"
            + "function showErr(c){var d=document.getElementById('err');if(!d){d=document.createElement('div');d.id='err';"
            + " d.style.cssText='position:absolute;left:0;bottom:0;right:0;padding:6px 10px;background:rgba(0,0,0,.75);color:#ff8a8a;font:bold 15px sans-serif;z-index:9';"
            + " document.body.appendChild(d);}d.textContent='YouTube-Fehler '+c;setTimeout(function(){if(d)d.textContent='';},4000);}"
            + "function load(id,s){cur=id;if(!ready){want=[id,s];return;}"
            + " player.loadVideoById({videoId:id,startSeconds:s||0});}"
            + "function pause(){if(ready)player.pauseVideo();}"
            + "function play(){if(ready)player.playVideo();}"
            + "function send(st){try{var d=player.getVideoData?player.getVideoData():{};if(!d)d={};"
            + " Domi.state(st==null?player.getPlayerState():st,Math.round(player.getCurrentTime()*1000),"
            + "  Math.round(player.getDuration()*1000),d.title||'',d.video_id||cur);}catch(x){}}"
            + "setInterval(function(){if(ready)send(null);},250);"
            + "</script><script src='https://www.youtube.com/iframe_api'></script></body></html>";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    EmbedPlayer(Context c) {
        web = new WebView(c);
        web.setBackgroundColor(Color.BLACK);
        web.setFocusable(false);
        web.setFocusableInTouchMode(false);
        web.setVerticalScrollBarEnabled(false);
        web.setHorizontalScrollBarEnabled(false);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                Log.i(TAG, "Player-JS: " + m.message());
                return true;
            }
        });
        web.addJavascriptInterface(new Bridge(), "Domi");
        web.loadDataWithBaseURL(ORIGIN + "/", HTML, "text/html", "utf-8", null);
        lastWv = webViewInfo(c);
        MediaWatcher.log(c, "Player: wird geladen (" + lastWv + ")");
    }

    /** Song laden und abspielen (ab startMs). */
    void load(String id, long startMs) {
        if (!jsReady) { pendId = id; pendStart = startMs; return; }
        js("load('" + id.replaceAll("[^A-Za-z0-9_-]", "") + "'," + (startMs / 1000) + ")");
    }

    /** Welche WebView-Version der Stick hat (fürs Protokoll). */
    static String webViewInfo(Context c) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                android.content.pm.PackageInfo p = WebView.getCurrentWebViewPackage();
                if (p != null) return p.packageName + " " + p.versionName;
            }
            String ua = WebSettings.getDefaultUserAgent(c);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("Chrome/([0-9.]+)").matcher(ua);
            return m.find() ? "Chrome " + m.group(1) : ua;
        } catch (Throwable e) { return "WebView ?"; }
    }

    void js(String code) {
        if (destroyed) return;
        try { web.evaluateJavascript(code, null); } catch (Exception e) { Log.e(TAG, "Player-JS", e); }
    }

    void destroy() {
        if (destroyed) return;
        destroyed = true;
        try {
            web.evaluateJavascript("try{player.stopVideo()}catch(x){}", null);
            web.loadUrl("about:blank");
            web.stopLoading();
            web.removeJavascriptInterface("Domi");
            web.destroy();
        } catch (Exception e) { Log.e(TAG, "Player schließen", e); }
    }

    /** Wird vom JavaScript aufgerufen (eigener Thread) -> auf den Haupt-Thread weiterreichen. */
    final class Bridge {
        @JavascriptInterface
        public void ready() {
            ui.post(new Runnable() { public void run() {
                if (destroyed) return;
                jsReady = true;
                MediaWatcher.onEmbedReady();
                if (pendId != null) { String id = pendId; pendId = null; load(id, pendStart); }
            } });
        }

        @JavascriptInterface
        public void state(final int st, final long t, final long dur, final String title, final String vid) {
            ui.post(new Runnable() { public void run() { if (!destroyed) MediaWatcher.onEmbedState(st, t, dur, title, vid); } });
        }

        @JavascriptInterface
        public void error(final int code, final String vid) {
            ui.post(new Runnable() { public void run() { if (!destroyed) MediaWatcher.onEmbedError(code, vid); } });
        }
    }
}
