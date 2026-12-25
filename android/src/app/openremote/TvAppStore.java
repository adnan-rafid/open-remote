package app.openremote;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The apps on a TV, cached per TV, plus the pinned ones shown on the main screen. An adb device is
 * read by the TvApps helper (helper/TvApps.java, shipped as assets/tvapps.dex), which also gives icons.
 */
final class TvAppStore {
    static final class App {
        final String pkg, label, command;
        final Bitmap icon;

        App(String pkg, String label, String command, Bitmap icon) {
            this.pkg = pkg;
            this.label = label;
            this.command = command;
            this.icon = icon;
        }
    }

    private static final String REMOTE_DEX = "/data/local/tmp/remote-tvapps.dex";
    private static final Set<String> pushed = new HashSet<>();   // devices that got the helper this run

    private TvAppStore() {}

    static List<App> cached(Context c, Device d) {
        File f = cacheFile(c, d);
        List<App> apps = new ArrayList<>();
        if (f.exists()) {
            try {
                apps = parse(new String(readAll(new FileInputStream(f)), StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
        return apps;
    }

    /** On the Wi-Fi thread: lists the apps and updates the cache. */
    static String fetch(Context c, Device d, Wire w) throws IOException {
        String out;
        if (w instanceof AdbWire) {
            KeyLink link = ((AdbWire) w).link;
            if (!pushed.contains(d.id)) {
                link.push(readAll(c.getAssets().open("tvapps.dex")), REMOTE_DEX);
                pushed.add(d.id);
            }
            out = link.shell("CLASSPATH=" + REMOTE_DEX + " app_process /system/bin TvApps 96");
            if (!out.contains("\t")) {
                pushed.remove(d.id);
                throw new IOException("App list failed: " + out.trim());
            }
        } else {
            StringBuilder b = new StringBuilder();
            for (Wire.App a : w.apps()) b.append(clean(a.open)).append(TAB).append(clean(a.open)).append(TAB).append(clean(a.name)).append(NL);
            if (b.length() == 0) throw new IOException("this TV does not share its app list");
            out = b.toString();
        }
        try (FileOutputStream o = new FileOutputStream(cacheFile(c, d))) {
            o.write(out.getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    private static String clean(String s) { return s.replace(TAB, ' ').replace(NL, ' '); }

    static List<App> parse(String text) {
        List<App> apps = new ArrayList<>();
        for (String line : text.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length < 3 || f[0].isEmpty()) continue;
            Bitmap icon = null;
            if (f.length > 3 && !f[3].isEmpty()) {
                try {
                    byte[] png = Base64.decode(f[3], Base64.DEFAULT);
                    icon = BitmapFactory.decodeByteArray(png, 0, png.length);
                } catch (IllegalArgumentException ignored) {
                }
            }
            apps.add(new App(f[0], f[2], f[1], icon));
        }
        return apps;
    }

    // ------------------------------------------------------------------ pins

    /** Pinned shortcuts: label + command (+ package for the icon). */
    static List<App> pins(Context c, Device d) {
        SharedPreferences p = Sender.get(c).prefs();
        String raw = p.getString("pins_" + d.id, null);
        List<App> out = new ArrayList<>();
        if (raw == null) {
            for (String[] a : d.apps) out.add(new App(d.driver().equals("adb") ? a[1].split("/")[0] : a[1], a[0], a[1], null));
            return withIcons(c, d, out);
        }
        for (String line : raw.split("\n")) {
            String[] f = line.split("\t", -1);
            if (f.length >= 3) out.add(new App(f[0], f[1], f[2], null));
        }
        return withIcons(c, d, out);
    }

    private static List<App> withIcons(Context c, Device d, List<App> pins) {
        List<App> all = cached(c, d);
        List<App> out = new ArrayList<>();
        for (App p : pins) {
            Bitmap icon = null;
            for (App a : all) if (a.pkg.equals(p.pkg)) { icon = a.icon; break; }
            out.add(new App(p.pkg, p.label, p.command, icon));
        }
        return out;
    }

    static boolean isPinned(Context c, Device d, String pkg) {
        for (App a : pins(c, d)) if (a.pkg.equals(pkg)) return true;
        return false;
    }

    /** Pins or unpins; returns true when the app is pinned afterwards. */
    static boolean togglePin(Context c, Device d, App app) {
        List<App> cur = pins(c, d);
        boolean removed = false;
        List<App> out = new ArrayList<>();
        for (App a : cur) {
            if (a.pkg.equals(app.pkg)) { removed = true; continue; }
            out.add(a);
        }
        if (!removed) out.add(app);
        save(c, d, out);
        return !removed;
    }

    /** Moves a pin one place left (delta -1) or right (+1) in the main-screen row. */
    static void movePin(Context c, Device d, String pkg, int delta) {
        List<App> cur = pins(c, d);
        for (int i = 0; i < cur.size(); i++) {
            if (!cur.get(i).pkg.equals(pkg)) continue;
            int j = i + delta;
            if (j < 0 || j >= cur.size()) return;
            cur.add(j, cur.remove(i));
            save(c, d, cur);
            return;
        }
    }

    private static final char TAB = 9, NL = 10;

    private static void save(Context c, Device d, List<App> pins) {
        StringBuilder sb = new StringBuilder();
        for (App a : pins) sb.append(a.pkg).append(TAB).append(a.label).append(TAB).append(a.command).append(NL);
        Sender.get(c).prefs().edit().putString("pins_" + d.id, sb.toString()).apply();
    }

    // ------------------------------------------------------------------

    private static File cacheFile(Context c, Device d) {
        return new File(c.getFilesDir(), "apps_" + d.id + ".tsv");
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            return o.toByteArray();
        } finally {
            in.close();
        }
    }
}
