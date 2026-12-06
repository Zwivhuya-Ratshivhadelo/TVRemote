import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

/** Sent to the TV without installing anything. Only reads the TV's Energy Mode; changes nothing. */
public class Plug {
    public static String run(Context ctx, String arg) throws Exception {
        Bundle b = ctx.getContentResolver().call(Uri.parse("content://com.android.tv.settings.device.eco.energymodes"), "getEnergyModes", null, null);
        return "mode " + (b == null ? "?" : b.getString("selected_mode"));
    }
}
