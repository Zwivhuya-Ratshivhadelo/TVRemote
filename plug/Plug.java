import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything. Sets the TV's Energy Mode to "Increased" (always connected), so the
 * TV app stays on the internet while the TV is off and the phone can switch it on. Reads the mode back.
 */
public class Plug {
    static final Uri MODES = Uri.parse("content://com.android.tv.settings.device.eco.energymodes");

    static String mode(Context ctx) {
        Bundle b = ctx.getContentResolver().call(MODES, "getEnergyModes", null, null);
        return b == null ? "?" : b.getString("selected_mode");
    }

    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        String want = arg == null || arg.isEmpty() ? "high_energy_use" : arg;
        o.put("before", mode(ctx));
        try {
            Bundle ex = new Bundle(); ex.putString("identifier", want);
            Bundle r = ctx.getContentResolver().call(MODES, "setEnergyMode", want, ex);
            o.put("set", r == null ? "null" : r.toString());
        } catch (Throwable t) { o.put("set_err", String.valueOf(t)); }
        o.put("after", mode(ctx));
        return o.toString();
    }
}
