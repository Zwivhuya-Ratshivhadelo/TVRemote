import android.content.Context;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Sent to the TV without installing anything. Looks for the TV's own "wake on wireless network" switch:
 * MediaTek's TV settings (MtkTvConfig) and the Skyworth / TV-settings screens that mention waking or standby.
 */
public class Plug {
    static final Pattern KEY = Pattern.compile("(?i)wow|wol|woc|wake|standby|str_|network|suspend|quick|instant|power_on|poweron");

    public static String run(Context ctx, String arg) throws Exception {
        JSONObject o = new JSONObject();
        // MediaTek TV interface, loaded from the system's own libraries.
        JSONObject mtk = new JSONObject();
        List<String> jars = new ArrayList<>();
        for (String d : new String[] {"/system/framework", "/system_ext/framework", "/vendor/framework", "/product/framework", "/odm/framework"}) {
            File[] fs = new File(d).listFiles();
            if (fs == null) continue;
            for (File f : fs) if (f.getName().endsWith(".jar") && Pattern.compile("(?i)mtk|mediatek|twoworlds|sky|mstar|tv").matcher(f.getName()).find()) jars.add(f.getPath());
        }
        o.put("jars", new JSONArray(jars));
        ClassLoader app = ctx.getClassLoader();
        String all = String.join(":", jars);
        for (ClassLoader cl : new ClassLoader[] {app, new dalvik.system.PathClassLoader(all, app)}) {
            try {
                Class<?> cfg = Class.forName("com.mediatek.twoworlds.tv.MtkTvConfig", true, cl);
                Object inst = cfg.getMethod("getInstance").invoke(null);
                Method get = null;
                for (Method m : cfg.getMethods()) if (m.getName().equals("getConfigValue") && m.getParameterTypes().length == 1 && m.getParameterTypes()[0] == String.class) get = m;
                for (String cn : new String[] {"com.mediatek.twoworlds.tv.model.MtkTvConfigType", "com.mediatek.twoworlds.tv.model.MtkTvConfigTypeBase"}) {
                    Class<?> c;
                    try { c = Class.forName(cn, true, cl); } catch (Throwable t) { continue; }
                    for (Field f : c.getFields()) {
                        if (f.getType() != String.class || !KEY.matcher(f.getName()).find()) continue;
                        String name = (String) f.get(null);
                        String v;
                        try { v = String.valueOf(get.invoke(inst, name)); } catch (Throwable t) { v = "err " + t.getCause(); }
                        mtk.put(f.getName(), name + "=" + v);
                    }
                }
                mtk.put("_loader", cl == app ? "app" : "jars");
                break;
            } catch (Throwable t) { mtk.put("_err_" + (cl == app ? "app" : "jars"), String.valueOf(t)); }
        }
        o.put("mtk", mtk);
        // Settings screens that sound like wake / standby switches.
        JSONArray screens = new JSONArray();
        PackageManager pm = ctx.getPackageManager();
        for (PackageInfo pi : pm.getInstalledPackages(PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES | PackageManager.GET_PROVIDERS)) {
            if (!Pattern.compile("(?i)sky|mediatek|mtk|tv\\.settings|tvsettings|android\\.tv").matcher(pi.packageName).find()) continue;
            List<ComponentInfo> cs = new ArrayList<>();
            if (pi.activities != null) for (ComponentInfo c : pi.activities) cs.add(c);
            if (pi.services != null) for (ComponentInfo c : pi.services) cs.add(c);
            if (pi.providers != null) for (ComponentInfo c : pi.providers) cs.add(c);
            for (ComponentInfo c : cs) if (KEY.matcher(c.name).find()) screens.put(c.name + (c.exported ? " +" : ""));
        }
        o.put("screens", screens);
        o.put("libs", new JSONArray(pm.getSystemSharedLibraryNames()));
        return o.toString();
    }
}
