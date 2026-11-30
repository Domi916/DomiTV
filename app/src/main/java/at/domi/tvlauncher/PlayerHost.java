package at.domi.tvlauncher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.view.View;

/**
 * Schwarze, leere Seite unter der Songtext-Anzeige, solange die Musik im eigenen Player läuft.
 * Sie sorgt dafür, dass die Startseite von Domi TV pausiert (Animationen aus, Bilder freigegeben)
 * und der Stick seine Kraft für die Musik hat.
 */
public class PlayerHost extends Activity {
    static PlayerHost cur;

    static void open(Context c) {
        try {
            Intent i = new Intent(c, PlayerHost.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            c.startActivity(i);
        } catch (Exception ignored) { }
    }

    static void close() {
        PlayerHost p = cur;
        if (p != null) p.finish();
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cur = this;
        View v = new View(this);
        v.setBackgroundColor(Color.BLACK);
        v.setKeepScreenOn(true);
        setContentView(v);
        // läuft schon nichts mehr (z. B. sofort wieder beendet): gleich zu
        if (!MediaWatcher.active) finish();
    }

    @Override
    protected void onResume() {
        super.onResume();
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        if (!MediaWatcher.active) finish();
    }

    @Override
    public void onBackPressed() {
        MediaWatcher.stop();
        finish();
    }

    @Override
    protected void onDestroy() {
        if (cur == this) cur = null;
        super.onDestroy();
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(0, 0);
    }
}
