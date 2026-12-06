import android.content.Context;

/** Code sent to the TV without installing anything. run() is called inside the TV app; what it returns comes back. */
public class Plug {
    public static String run(Context ctx, String arg) {
        return "runner works on " + android.os.Build.MODEL + " (Android " + android.os.Build.VERSION.RELEASE + ")";
    }
}
