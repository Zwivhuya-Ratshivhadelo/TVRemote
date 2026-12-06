import android.content.Context;
import java.lang.reflect.Method;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Sent to the TV without installing anything. Checks Google push on the TV: is it set up, and does it give an address. */
public class Plug {
    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        ClassLoader cl = ctx.getClassLoader();
        try {
            Class<?> app = cl.loadClass("com.google.firebase.FirebaseApp");
            o.put("apps", String.valueOf(app.getMethod("getApps", Context.class).invoke(null, ctx)));
            Class<?> fm = cl.loadClass("com.google.firebase.messaging.FirebaseMessaging");
            Object inst = fm.getMethod("getInstance").invoke(null);
            Object task = fm.getMethod("getToken").invoke(inst);
            Class<?> tasks = cl.loadClass("com.google.android.gms.tasks.Tasks");
            Class<?> taskC = cl.loadClass("com.google.android.gms.tasks.Task");
            Method await = tasks.getMethod("await", taskC, long.class, TimeUnit.class);
            String tok = (String) await.invoke(null, task, 30L, TimeUnit.SECONDS);
            o.put("token", tok == null ? "null" : tok.substring(0, Math.min(12, tok.length())) + "... (" + tok.length() + ")");
            Class<?> hk = cl.loadClass("com.livingroom.home.HomeKeyService");
            Object comp = hk.getField("Companion").get(null);
            Object svc = comp.getClass().getMethod("getInstance").invoke(comp);
            hk.getMethod("pushToken", String.class).invoke(svc, tok);
            o.put("sent", true);
        } catch (Throwable e) {
            Throwable c = e; while (c.getCause() != null) c = c.getCause();
            o.put("err", String.valueOf(e) + " / " + c);
        }
        return o.toString();
    }
}
