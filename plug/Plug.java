import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.WindowManager;

/**
 * Sent to the TV without installing anything; stays loaded ("always"). When a switch-on arrives from the phone
 * while the TV is off (the app writes "wake asked" in its diary), this turns the screen on a stronger way:
 * a window of the helper's that asks for the screen, and the wake lock again once Android has let the app through.
 * Reports which way worked.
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

    public static String run(Context ctx, String arg) throws Exception {
        final AccessibilityService s = (AccessibilityService) ctx;
        SharedPreferences diary = ctx.getSharedPreferences("diag", Context.MODE_PRIVATE);
        if (listener != null) diary.unregisterOnSharedPreferenceChangeListener(listener);
        final String[] last = {diary.getString("log", "")};
        listener = (p, key) -> {
            String log = p.getString("log", "");
            String fresh = log.length() > last[0].length() && log.startsWith(last[0].substring(0, Math.min(last[0].length(), 0))) ? log : log;
            boolean asked = fresh.substring(Math.max(0, fresh.length() - 200)).contains("wake asked") && !last[0].endsWith(fresh.substring(Math.max(0, fresh.length() - 60)));
            last[0] = log;
            if (asked && !on(s)) new Thread(() -> switchOn(s)).start();
        };
        diary.registerOnSharedPreferenceChangeListener(listener);
        // Keep this code alive (the diary only remembers its listeners weakly).
        Thread keep = new Thread(() -> { synchronized (HOLD) { try { HOLD.wait(); } catch (InterruptedException e) { } } }, "plug-keep");
        keep.setDaemon(true); keep.start();
        return "switch-on helper ready";
    }
}
