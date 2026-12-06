import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ProviderInfo;
import android.os.Bundle;
import android.os.PowerManager;
import java.lang.reflect.Method;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything. Reads the TV's Energy Mode and how it can be changed:
 * the TV settings' energy-mode provider and screens, and Android's low-power-standby state.
 */
public class Plug {
    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        PackageManager pm = ctx.getPackageManager();
        PackageInfo pi = pm.getPackageInfo("com.android.tv.settings", PackageManager.GET_ACTIVITIES | PackageManager.GET_PROVIDERS);
        Pattern p = Pattern.compile("(?i)eco|energy|power|standby|network");
        JSONArray provs = new JSONArray();
        if (pi.providers != null) for (ProviderInfo pr : pi.providers)
            provs.put(pr.name + " auth=" + pr.authority + " exported=" + pr.exported + " read=" + pr.readPermission + " write=" + pr.writePermission);
        o.put("providers", provs);
        JSONArray acts = new JSONArray();
        if (pi.activities != null) for (ActivityInfo a : pi.activities)
            if (p.matcher(a.name).find()) acts.put(a.name + " exported=" + a.exported + " perm=" + a.permission);
        o.put("activities", acts);
        // The current energy mode, asked the way the TV's own settings ask.
        if (pi.providers != null) for (ProviderInfo pr : pi.providers) {
            if (!pr.name.endsWith("EnergyModesContentProvider")) continue;
            try {
                Bundle b = ctx.getContentResolver().call(android.net.Uri.parse("content://" + pr.authority), "getEnergyModes", null, null);
                JSONObject m = new JSONObject();
                if (b != null) for (String k : b.keySet()) m.put(k, String.valueOf(b.get(k)));
                o.put("modes", m);
            } catch (Throwable t) { o.put("modes_err", String.valueOf(t)); }
        }
        // Android's low power standby (what "Limit network connection in standby" turns on).
        PowerManager pw = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        for (String n : new String[] {"isLowPowerStandbySupported", "isLowPowerStandbyEnabled"}) {
            try { Method m = PowerManager.class.getMethod(n); o.put(n, String.valueOf(m.invoke(pw))); } catch (Throwable t) { o.put(n, "n/a " + t); }
        }
        for (String[] t : new String[][] {{"global", "content://settings/global"}, {"secure", "content://settings/secure"}}) {
            try (android.database.Cursor c = ctx.getContentResolver().query(android.net.Uri.parse(t[1]), new String[] {"name", "value"}, null, null, null)) {
                while (c != null && c.moveToNext()) { String k = c.getString(0); if (k != null && Pattern.compile("(?i)low_power_standby|energy|eco_|standby").matcher(k).find()) o.put(t[0] + "." + k, c.getString(1)); }
            } catch (Throwable e) { o.put(t[0] + "_err", String.valueOf(e)); }
        }
        o.put("android", android.os.Build.VERSION.SDK_INT);
        return o.toString();
    }
}
