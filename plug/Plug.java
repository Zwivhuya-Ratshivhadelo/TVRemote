import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.View;
import android.view.WindowManager;
import org.json.JSONArray;

/**
 * Sent to the TV without installing anything. While the TV is off, tries ways of switching the screen on,
 * one at a time, and says which one worked.
 */
public class Plug {
    static boolean on(Context c) { return ((PowerManager) c.getSystemService(Context.POWER_SERVICE)).isInteractive(); }

    public static String run(Context ctx, String arg) throws Exception {
        final AccessibilityService s = (AccessibilityService) ctx;
        JSONArray log = new JSONArray();
        log.put("start on=" + on(ctx));
        if (on(ctx)) return log.toString();
        Handler main = new Handler(Looper.getMainLooper());
        // 1. A window of the helper's own that asks for the screen to come on.
        final View[] v = new View[1];
        main.post(() -> {
            try {
                v[0] = new View(s);
                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED, PixelFormat.TRANSLUCENT);
                ((WindowManager) s.getSystemService(Context.WINDOW_SERVICE)).addView(v[0], lp);
            } catch (Throwable t) { log.put("1 err " + t); }
        });
        Thread.sleep(2500);
        log.put("1 overlay on=" + on(ctx));
        main.post(() -> { try { ((WindowManager) s.getSystemService(Context.WINDOW_SERVICE)).removeView(v[0]); } catch (Throwable t) { } });
        if (on(ctx)) return log.toString();
        // 2. The helper presses OK, then the headset button.
        log.put("2a ok sent=" + s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DPAD_CENTER));
        Thread.sleep(2000);
        log.put("2a on=" + on(ctx));
        if (on(ctx)) return log.toString();
        log.put("2b hook sent=" + s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_KEYCODE_HEADSETHOOK));
        Thread.sleep(2000);
        log.put("2b on=" + on(ctx));
        if (on(ctx)) return log.toString();
        // 3. A bright screen wake lock.
        try {
            @SuppressWarnings("deprecation") PowerManager.WakeLock w = ((PowerManager) ctx.getSystemService(Context.POWER_SERVICE))
                .newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK | PowerManager.ACQUIRE_CAUSES_WAKEUP, "lrh:try");
            w.acquire(4000);
        } catch (Throwable t) { log.put("3 err " + t); }
        Thread.sleep(2000);
        log.put("3 on=" + on(ctx));
        return log.toString();
    }
}
