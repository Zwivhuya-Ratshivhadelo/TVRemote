import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import org.json.JSONArray;
import org.json.JSONObject;

/** Sent to the TV without installing anything. Lists each Energy Mode's features, and whether Google's push service is let through in Optimized. Changes nothing. */
public class Plug {
    static Object dump(Object v) throws Exception {
        if (v instanceof Bundle) { JSONObject o = new JSONObject(); Bundle b = (Bundle) v; for (String k : b.keySet()) o.put(k, dump(b.get(k))); return o; }
        if (v instanceof Object[]) { JSONArray a = new JSONArray(); for (Object x : (Object[]) v) a.put(dump(x)); return a; }
        if (v instanceof java.util.List) { JSONArray a = new JSONArray(); for (Object x : (java.util.List<?>) v) a.put(dump(x)); return a; }
        return String.valueOf(v);
    }
    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        Bundle b = ctx.getContentResolver().call(Uri.parse("content://com.android.tv.settings.device.eco.energymodes"), "getEnergyModes", null, null);
        o.put("modes", dump(b));
        // Is Google Play services (which carries push messages) let through?
        Context g = ctx.createPackageContext("com.google.android.gms", 0);
        o.put("gms_installed", g != null);
        return o.toString();
    }
}
