import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import java.lang.reflect.Method;
import org.json.JSONObject;

/** Sent to the TV without installing anything. Reads what Optimized mode lets through while the TV is off. Changes nothing. */
public class Plug {
    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        Bundle b = ctx.getContentResolver().call(Uri.parse("content://com.android.tv.settings.device.eco.energymodes"), "getEnergyModes", null, null);
        o.put("mode", b == null ? "?" : b.getString("selected_mode"));
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        o.put("lpsEnabled", pm.isLowPowerStandbyEnabled());
        o.put("weAreExempt", pm.isExemptFromLowPowerStandby());
        o.put("reason_voice", pm.isAllowedInLowPowerStandby(PowerManager.LOW_POWER_STANDBY_ALLOWED_REASON_VOICE_INTERACTION));
        o.put("reason_tempAllowlist", pm.isAllowedInLowPowerStandby(PowerManager.LOW_POWER_STANDBY_ALLOWED_REASON_TEMP_POWER_SAVE_ALLOWLIST));
        o.put("reason_call", pm.isAllowedInLowPowerStandby(PowerManager.LOW_POWER_STANDBY_ALLOWED_REASON_ONGOING_CALL));
        o.put("feature_wol", pm.isAllowedInLowPowerStandby(PowerManager.FEATURE_WAKE_ON_LAN_IN_LOW_POWER_STANDBY));
        try { Method m = PowerManager.class.getMethod("getLowPowerStandbyPolicy"); o.put("policy", String.valueOf(m.invoke(pm))); }
        catch (Throwable t) { o.put("policy_err", String.valueOf(t.getCause() != null ? t.getCause() : t)); }
        o.put("ignoringBattery", pm.isIgnoringBatteryOptimizations(ctx.getPackageName()));
        return o.toString();
    }
}
