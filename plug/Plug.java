import android.content.Context;
import android.content.pm.PackageManager;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Enumeration;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything. Finds the TV settings' "limit network in standby" switch:
 * the words it shows on screen, the screens it lives on, and the setting it changes.
 */
public class Plug {
    static final Pattern KEY = Pattern.compile("(?i)standby|limit_?network|network_?standby|energy|wake|power_?on|low_?power");

    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        String pkg = "com.android.tv.settings";
        Context tvs = ctx.createPackageContext(pkg, Context.CONTEXT_INCLUDE_CODE | Context.CONTEXT_IGNORE_SECURITY);
        ClassLoader cl = tvs.getClassLoader();
        // The words on screen.
        JSONObject words = new JSONObject();
        try {
            Class<?> rs = Class.forName(pkg + ".R$string", true, cl);
            for (Field f : rs.getFields()) {
                if (!KEY.matcher(f.getName()).find()) continue;
                try { words.put(f.getName(), tvs.getString(f.getInt(null))); } catch (Throwable t) { }
            }
        } catch (Throwable t) { words.put("_err", String.valueOf(t)); }
        o.put("words", words);
        // The screens (classes) about standby / power.
        JSONArray classes = new JSONArray();
        try {
            String apk = ctx.getPackageManager().getApplicationInfo(pkg, 0).sourceDir;
            o.put("apk", apk);
            @SuppressWarnings("deprecation") dalvik.system.DexFile dex = new dalvik.system.DexFile(apk);
            for (Enumeration<String> e = dex.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement();
                if (n.startsWith(pkg) && Pattern.compile("(?i)standby|power|energy|limitnetwork").matcher(n).find()) classes.put(n);
            }
        } catch (Throwable t) { classes.put(String.valueOf(t)); }
        o.put("classes", classes);
        // What the switch's screens hold: their constants and methods.
        JSONObject inside = new JSONObject();
        for (int i = 0; i < classes.length(); i++) {
            String n = classes.optString(i);
            if (n.contains("$") && !Pattern.compile("(?i)limitnetwork").matcher(n).find()) continue;
            try {
                Class<?> c = Class.forName(n, false, cl);
                JSONObject d = new JSONObject();
                for (Field f : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(f.getModifiers())) continue;
                    f.setAccessible(true);
                    try { Object v = f.get(null); if (v instanceof String || v instanceof Number || v instanceof Boolean) d.put(f.getName(), String.valueOf(v)); } catch (Throwable t) { }
                }
                JSONArray ms = new JSONArray();
                for (Method m : c.getDeclaredMethods()) ms.put(m.getName());
                d.put("_methods", ms);
                inside.put(n, d);
            } catch (Throwable t) { inside.put(n, String.valueOf(t)); }
        }
        o.put("inside", inside);
        // Every setting whose name sounds like it.
        JSONObject set = new JSONObject();
        for (String[] t : new String[][] {{"global", "content://settings/global"}, {"secure", "content://settings/secure"}, {"system", "content://settings/system"}}) {
            try (android.database.Cursor c = ctx.getContentResolver().query(android.net.Uri.parse(t[1]), new String[] {"name", "value"}, null, null, null)) {
                while (c != null && c.moveToNext()) { String k = c.getString(0); if (k != null && KEY.matcher(k).find()) set.put(t[0] + "." + k, c.getString(1)); }
            } catch (Throwable e) { set.put(t[0] + "._err", String.valueOf(e)); }
        }
        o.put("settings", set);
        return o.toString();
    }
}
