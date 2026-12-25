import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.ResolveInfo;
import android.content.res.AssetManager;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.IBinder;
import android.util.Base64;
import android.util.DisplayMetrics;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Runs on the TV through app_process (shell user, no app context):
 *
 *   CLASSPATH=/data/local/tmp/remote-tvapps.dex app_process /system/bin TvApps [iconPx]
 *
 * Prints one line per launchable app: package TAB component TAB label TAB base64 PNG icon.
 * Leanback (TV) launcher entries win over phone launcher entries of the same package.
 * Uses the package manager service by reflection and loads each APK's resources itself.
 */
public class TvApps {
    public static void main(String[] args) throws Exception {
        int iconPx = args.length > 0 ? Integer.parseInt(args[0]) : 96;
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder b = (IBinder) sm.getMethod("getService", String.class).invoke(null, "package");
        Object pm = Class.forName("android.content.pm.IPackageManager$Stub")
                .getMethod("asInterface", IBinder.class).invoke(null, b);

        Map<String, ResolveInfo> apps = new LinkedHashMap<>();
        for (String cat : new String[]{"android.intent.category.LEANBACK_LAUNCHER", Intent.CATEGORY_LAUNCHER}) {
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(cat);
            for (ResolveInfo ri : query(pm, i)) {
                String pkg = ri.activityInfo.packageName;
                if (!apps.containsKey(pkg)) apps.put(pkg, ri);
            }
        }

        DisplayMetrics dm = new DisplayMetrics();
        dm.setToDefaults();
        dm.densityDpi = 320;
        dm.density = 2f;
        dm.scaledDensity = 2f;
        Configuration cfg = new Configuration();
        cfg.setToDefaults();
        Method addAsset = AssetManager.class.getMethod("addAssetPath", String.class);

        StringBuilder out = new StringBuilder();
        for (ResolveInfo ri : apps.values()) {
            ActivityInfo ai = ri.activityInfo;
            ApplicationInfo app = ai.applicationInfo;
            String label = ai.packageName, icon = "";
            try {
                AssetManager am = AssetManager.class.newInstance();
                addAsset.invoke(am, app.sourceDir);
                if (app.splitSourceDirs != null) for (String sp : app.splitSourceDirs) addAsset.invoke(am, sp);
                Resources res = new Resources(am, dm, cfg);
                CharSequence l = null;
                if (ai.labelRes != 0) l = res.getText(ai.labelRes);
                else if (ai.nonLocalizedLabel != null) l = ai.nonLocalizedLabel;
                else if (app.labelRes != 0) l = res.getText(app.labelRes);
                else if (app.nonLocalizedLabel != null) l = app.nonLocalizedLabel;
                if (l != null) label = l.toString();
                int iconRes = ai.icon != 0 ? ai.icon : app.icon;
                if (iconRes != 0) icon = png(res.getDrawableForDensity(iconRes, 320, null), iconPx);
            } catch (Throwable t) {
                // keep the package name and no icon
            }
            String comp = new ComponentName(ai.packageName, ai.name).flattenToShortString();
            out.append(ai.packageName).append('\t').append(comp).append('\t')
                    .append(label.replace('\t', ' ').replace('\n', ' ')).append('\t').append(icon).append('\n');
        }
        System.out.print(out);
        System.out.flush();
    }

    @SuppressWarnings("unchecked")
    private static List<ResolveInfo> query(Object pm, Intent i) throws Exception {
        Method m = pm.getClass().getMethod("queryIntentActivities", Intent.class, String.class, int.class, int.class);
        Object r = m.invoke(pm, i, null, 0, 0);
        if (r instanceof List) return (List<ResolveInfo>) r;
        return (List<ResolveInfo>) r.getClass().getMethod("getList").invoke(r);   // ParceledListSlice
    }

    private static String png(Drawable d, int px) {
        if (d == null) return "";
        Bitmap bm = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        d.setBounds(0, 0, px, px);
        d.draw(c);
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        bm.compress(Bitmap.CompressFormat.PNG, 100, o);
        return Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP);
    }
}
