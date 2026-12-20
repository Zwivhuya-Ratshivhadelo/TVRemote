import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.WindowManager;
import android.database.Cursor;
import android.net.Uri;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything; stays loaded ("always"). When a switch-on arrives from the phone
 * while the TV is off (the app writes "wake asked" in its diary), this turns the screen on a stronger way:
 * a window of the helper's that asks for the screen, and the wake lock again once Android has let the app through.
 * Reports which way worked.
 * Also: while Netflix is open, tells the phone which show you're on, from the "continue watching" row Netflix
 * shares with the TV (Netflix doesn't share what's playing any other way).
 */
public class Plug {
    static final Object HOLD = new Object();
    static SharedPreferences.OnSharedPreferenceChangeListener listener;

    static boolean on(Context c) { return ((PowerManager) c.getSystemService(Context.POWER_SERVICE)).isInteractive(); }

    static void say(String k, String v) {
        try { Class.forName("com.livingroom.home.PlugRunner").getMethod("say", String.class, String.class).invoke(null, k, v); } catch (Throwable t) { }
    }

    static void switchOn(AccessibilityService s) {
        StringBuilder b = new StringBuilder();
        Handler main = new Handler(Looper.getMainLooper());
        WindowManager wm = (WindowManager) s.getSystemService(Context.WINDOW_SERVICE);
        View v = new View(s);
        main.post(() -> {
            try {
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED, PixelFormat.TRANSLUCENT);
                wm.addView(v, lp);
            } catch (Throwable t) { b.append(" overlay-err ").append(t); }
        });
        try {
            for (int i = 0; i < 10 && !on(s); i++) {
                Thread.sleep(500);
                if (on(s)) { b.append(" overlay@").append(i); break; }
                if (i % 2 == 1) {
                    @SuppressWarnings("deprecation") PowerManager.WakeLock w = ((PowerManager) s.getSystemService(Context.POWER_SERVICE))
                        .newWakeLock(PowerManager.FULL_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP | PowerManager.ON_AFTER_RELEASE, "lrh:on" + i);
                    w.acquire(3000);
                    Thread.sleep(300);
                    if (on(s)) { b.append(" wakelock@").append(i); break; }
                }
            }
        } catch (Throwable t) { b.append(" err ").append(t); }
        main.postDelayed(() -> { try { wm.removeView(v); } catch (Throwable t) { } }, 3000);
        b.append(" on=").append(on(s));
        say("switchon", b.toString());
    }

    /** Only the newest copy of this code keeps working (older copies stay loaded until the app restarts). */
    static final String GEN = String.valueOf(System.nanoTime());
    static boolean current() { return GEN.equals(System.getProperty("lrh.plug.gen")); }

    static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream(); byte[] b = new byte[8192]; int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n); return o.toByteArray();
    }

    static String col(Cursor c, String n) { int i = c.getColumnIndex(n); return i < 0 || c.isNull(i) ? null : c.getString(i); }

    /** The show you're on in Netflix: the newest Netflix entry in "continue watching" (nothing if Netflix doesn't share it). */
    static JSONObject netflix(Context ctx) {
        JSONObject best = null; long at = -1;
        // Only "continue watching" says what you're on; Netflix's other rows are recommendations, so never use them.
        for (String u : new String[] {"content://android.media.tv/watch_next_program"}) {
            try (Cursor c = ctx.getContentResolver().query(Uri.parse(u), null, null, null, null)) {
                while (c != null && c.moveToNext()) {
                    if (!"com.netflix.ninja".equals(col(c, "package_name"))) continue;
                    String t = col(c, "title"); if (t == null) continue;
                    String when = col(c, "last_engagement_time_utc_millis");
                    long w = when == null ? 0 : Long.parseLong(when);
                    if (best != null && w <= at) continue;
                    String ep = col(c, "episode_title"), se = col(c, "season_display_number"), en = col(c, "episode_display_number");
                    String sub = (se != null && en != null ? "S" + se + " E" + en : "") + (ep != null ? (se != null && en != null ? " · " : "") + ep : "");
                    best = new JSONObject().put("title", t).put("sub", sub).put("art", col(c, "poster_art_uri") != null ? col(c, "poster_art_uri") : String.valueOf(col(c, "thumbnail_uri")));
                    at = w;
                }
            } catch (Throwable e) { }
            if (best != null) break;
        }
        return best;
    }

    /** Ending the screensaver by itself makes Android think nobody is there and switch the TV off; a key press doesn't.
     *  So while it shows, the app's "wake" uses a key press (it does when it can't see the screensaver's handle). */
    static void forgetDream(ClassLoader cl) {
        try {
            Class<?> d = cl.loadClass("com.livingroom.home.ClockDream");
            Object comp = d.getField("Companion").get(null);
            comp.getClass().getMethod("setCurrent", d).invoke(comp, (Object) null);
        } catch (Throwable t) { say("dream-err", String.valueOf(t)); }
    }

    public static String run(Context ctx, String arg) throws Exception {
        final AccessibilityService s = (AccessibilityService) ctx;
        System.setProperty("lrh.plug.gen", GEN);
        final ClassLoader appCl = ctx.getClassLoader();
        final Handler mh = new Handler(Looper.getMainLooper());
        android.content.BroadcastReceiver dreamRx = new android.content.BroadcastReceiver() {
            @Override public void onReceive(Context c, android.content.Intent i) {
                if (!current()) { try { s.unregisterReceiver(this); } catch (Throwable t) { } return; }
                mh.postDelayed(() -> forgetDream(appCl), 300);
                mh.postDelayed(() -> forgetDream(appCl), 1500);
            }
        };
        s.registerReceiver(dreamRx, new android.content.IntentFilter(android.content.Intent.ACTION_DREAMING_STARTED));
        forgetDream(appCl);
        Thread nf = new Thread(() -> {
            String last = "";
            while (current()) {
                try {
                    android.view.accessibility.AccessibilityNodeInfo root = s.getRootInActiveWindow();
                    if (root != null && "com.netflix.ninja".equals(String.valueOf(root.getPackageName())) && on(s)) {
                        JSONObject n = netflix(s);
                        String now = n == null ? "" : n.toString();
                        if (now.isEmpty()) now = "{}";
                        if (!now.equals(last)) { say("netflix", now); last = now; }
                    }
                    Thread.sleep(1_000);
                } catch (Throwable t) { try { Thread.sleep(1_000); } catch (InterruptedException e) { return; } }
            }
        }, "plug-netflix");
        nf.setDaemon(true); nf.start();
        SharedPreferences diary = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE);
        if (listener != null) diary.unregisterOnSharedPreferenceChangeListener(listener);
        final String[] last = {diary.getString("log", "")};
        listener = (p, key) -> {
            String log = p.getString("log", "");
            String fresh = log.length() > last[0].length() && log.startsWith(last[0].substring(0, Math.min(last[0].length(), 0))) ? log : log;
            boolean asked = fresh.substring(Math.max(0, fresh.length() - 200)).contains("wake asked") && !last[0].endsWith(fresh.substring(Math.max(0, fresh.length() - 60)));
            last[0] = log;
            if (asked && !on(s) && current()) new Thread(() -> switchOn(s)).start();
        };
        diary.registerOnSharedPreferenceChangeListener(listener);
        // Keep this code alive (the diary only remembers its listeners weakly).
        Thread keep = new Thread(() -> { synchronized (HOLD) { try { HOLD.wait(); } catch (InterruptedException e) { } } }, "plug-keep");
        keep.setDaemon(true); keep.start();
        // Every row Netflix shares with the TV, by channel, and its continue-watching entries.
        StringBuilder rows = new StringBuilder();
        try {
            java.util.Map<String, String> names = new java.util.HashMap<>();
            try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://android.media.tv/channel"), null, null, null, null)) {
                while (c != null && c.moveToNext()) if ("com.netflix.ninja".equals(col(c, "package_name"))) names.put(col(c, "_id"), col(c, "display_name"));
            }
            rows.append("channels=").append(names).append(" ");
            try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://android.media.tv/preview_program"), null, null, null, null)) {
                while (c != null && c.moveToNext()) if ("com.netflix.ninja".equals(col(c, "package_name")))
                    rows.append("[").append(names.get(col(c, "channel_id"))).append("] ").append(col(c, "title")).append(" / ").append(col(c, "episode_title")).append(" w=").append(col(c, "last_engagement_time_utc_millis")).append(" p=").append(col(c, "last_playback_position_millis")).append("; ");
            }
            try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://android.media.tv/watch_next_program"), null, null, null, null)) {
                rows.append(" WATCHNEXT count=").append(c == null ? -1 : c.getCount()).append(": ");
                while (c != null && c.moveToNext()) rows.append(col(c, "package_name")).append(":").append(col(c, "title")).append(" / ").append(col(c, "episode_title")).append(" w=").append(col(c, "last_engagement_time_utc_millis")).append("; ");
            }
        } catch (Throwable t) { rows.append(" err=").append(t); }
        JSONObject n = netflix(ctx);
        // What the screen is doing right now (a screensaver counts as on to Android).
        String scr = "";
        try {
            android.view.accessibility.AccessibilityNodeInfo r = s.getRootInActiveWindow();
            scr += "window=" + (r == null ? "none" : r.getPackageName());
            StringBuilder w = new StringBuilder();
            for (android.view.accessibility.AccessibilityWindowInfo wi : s.getWindows()) { CharSequence t = wi.getTitle(); w.append(wi.getType()).append(':').append(t).append(' '); }
            scr += " windows=" + w;
            Object dm = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "dreams");
            Object idm = Class.forName("android.service.dreams.IDreamManager$Stub").getMethod("asInterface", android.os.IBinder.class).invoke(null, dm);
            scr += " dreaming=" + idm.getClass().getMethod("isDreaming").invoke(idm);
        } catch (Throwable t) { scr += " err=" + t; }
        // Everything that might say "picture off" while Android is still on.
        try {
            java.util.regex.Pattern k = java.util.regex.Pattern.compile("(?i)picture|backlight|panel|standby|sleep|screen_off|blank|eco|power");
            StringBuilder b = new StringBuilder();
            for (String u : new String[] {"global", "secure", "system"})
                try (Cursor c = ctx.getContentResolver().query(Uri.parse("content://settings/" + u), new String[] {"name", "value"}, null, null, null)) {
                    while (c != null && c.moveToNext()) { String kk = c.getString(0); if (kk != null && k.matcher(kk).find()) b.append(u).append('.').append(kk).append('=').append(c.getString(1)).append(' '); }
                }
            Process pr = Runtime.getRuntime().exec("getprop");
            for (String l : new String(readAll(pr.getInputStream())).split("\n")) if (k.matcher(l.split("]")[0]).find()) b.append(l.trim()).append(' ');
            scr += " | " + b;
        } catch (Throwable t) { scr += " settings-err=" + t; }
        android.view.Display d = ((android.hardware.display.DisplayManager) ctx.getSystemService(Context.DISPLAY_SERVICE)).getDisplay(0);
        scr += " display=" + d.getState() + " interactive=" + on(ctx);
        return "ROWS " + rows + " || switch-on helper ready; screen: " + scr + "; netflix: " + (n == null ? "none shared" : n.toString());
    }
}
