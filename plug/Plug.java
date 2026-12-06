import android.content.Context;
import org.json.JSONObject;

/** Sent to the TV without installing anything. Checks Google push on the TV: is it set up, and does it give an address. */
public class Plug {
    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        try {
            o.put("apps", String.valueOf(com.google.firebase.FirebaseApp.getApps(ctx)));
            com.google.android.gms.tasks.Task<String> t = com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken();
            String tok = com.google.android.gms.tasks.Tasks.await(t, 30, java.util.concurrent.TimeUnit.SECONDS);
            o.put("token", tok == null ? "null" : tok.substring(0, Math.min(12, tok.length())) + "… (" + tok.length() + ")");
            Class.forName("com.livingroom.home.HomeKeyService").getMethod("pushToken", String.class)
                .invoke(Class.forName("com.livingroom.home.HomeKeyService").getField("instance").get(null), tok);
            o.put("sent", true);
        } catch (Throwable e) {
            Throwable c = e; while (c.getCause() != null) c = c.getCause();
            o.put("err", String.valueOf(e) + " / " + c);
        }
        return o.toString();
    }
}
