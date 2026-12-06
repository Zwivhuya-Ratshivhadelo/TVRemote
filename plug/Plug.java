import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything. Opens the TV's Energy Modes screen, picks "Optimized"
 * (networked standby, as it was) and confirms it, the way you would with the remote, then goes back. Reads the mode back.
 */
public class Plug {
    static final Uri MODES = Uri.parse("content://com.android.tv.settings.device.eco.energymodes");

    static String mode(Context ctx) {
        try { Bundle b = ctx.getContentResolver().call(MODES, "getEnergyModes", null, null); return b == null ? "?" : b.getString("selected_mode"); }
        catch (Throwable t) { return "err " + t; }
    }

    static void all(AccessibilityNodeInfo n, List<AccessibilityNodeInfo> out) {
        if (n == null) return;
        out.add(n);
        for (int i = 0; i < n.getChildCount(); i++) all(n.getChild(i), out);
    }

    static List<AccessibilityNodeInfo> nodes(AccessibilityService s) {
        List<AccessibilityNodeInfo> out = new ArrayList<>();
        all(s.getRootInActiveWindow(), out);
        return out;
    }

    static String label(AccessibilityNodeInfo n) {
        CharSequence t = n.getText() != null ? n.getText() : n.getContentDescription();
        return t == null ? "" : t.toString().trim();
    }

    /** Presses the first thing on screen whose words match (or the nearest clickable parent of it). */
    static boolean press(AccessibilityService s, Pattern p, JSONArray log) throws Exception {
        for (AccessibilityNodeInfo n : nodes(s)) {
            if (!p.matcher(label(n)).find()) continue;
            AccessibilityNodeInfo c = n;
            while (c != null && !c.isClickable()) c = c.getParent();
            if (c == null) c = n;
            c.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
            boolean ok = c.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            log.put("press '" + label(n) + "' " + ok);
            if (ok) return true;
        }
        return false;
    }

    static JSONArray screen(AccessibilityService s) {
        JSONArray a = new JSONArray();
        for (AccessibilityNodeInfo n : nodes(s)) { String l = label(n); if (!l.isEmpty()) a.put(l + (n.isClickable() ? " *" : "")); }
        return a;
    }

    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        JSONArray log = new JSONArray();
        AccessibilityService s = (AccessibilityService) ctx;
        o.put("before", mode(ctx));
        Intent i = new Intent().setClassName("com.android.tv.settings", "com.android.tv.settings.device.eco.EnergyModesActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        ctx.startActivity(i);
        Thread.sleep(2500);
        o.put("screen1", screen(s));
        press(s, Pattern.compile("^Optimized"), log);
        Thread.sleep(2000);
        o.put("screen2", screen(s));
        // The "Enable Increased" confirmation.
        if (!mode(ctx).equals("moderate_energy_use")) {
            press(s, Pattern.compile("(?i)^(enable|ok|confirm|continue|yes|turn on|allow)\\b"), log);
            Thread.sleep(2000);
            o.put("screen3", screen(s));
        }
        o.put("after", mode(ctx));
        o.put("log", log);
        // Back to where it was.
        for (int k = 0; k < 3 && !s.getRootInActiveWindow().getPackageName().toString().startsWith("com.livingroom") ; k++) {
            if (s.getRootInActiveWindow().getPackageName().toString().equals("com.android.tv.settings")) { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); Thread.sleep(700); } else break;
        }
        return o.toString();
    }
}
