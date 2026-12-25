package app.openremote;

import android.content.Context;

import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The TVs on this phone, one TV file each. Files built into the app (assets/tvs, put there by the
 * skill) are copied once on the first start; after that the person can remove or add any.
 */
final class Tvs {
    private static List<Device> all;

    private Tvs() {}

    private static File dir(Context c) { return new File(c.getFilesDir(), "tvs"); }

    static synchronized List<Device> all(Context c) {
        if (all != null) return all;
        File d = dir(c);
        if (!d.exists() && d.mkdirs()) {
            try {
                String[] built = c.getAssets().list("tvs");
                for (String f : built == null ? new String[0] : built) {
                    try (InputStream in = c.getAssets().open("tvs/" + f)) { write(c, new Device(read(in))); }
                    catch (JSONException ignored) { }   // the build already checks these files
                }
            } catch (IOException ignored) { }
        }
        List<Device> l = new ArrayList<>();
        File[] fs = d.listFiles();
        if (fs != null) {
            Arrays.sort(fs);
            for (File f : fs) {
                try (InputStream in = new FileInputStream(f)) { l.add(new Device(read(in))); }
                catch (IOException | JSONException ignored) { }
            }
        }
        return all = l;
    }

    static Device byId(Context c, String id) {
        for (Device d : all(c)) if (d.id.equals(id)) return d;
        return all(c).isEmpty() ? Device.NONE : all(c).get(0);
    }

    static synchronized void save(Context c, Device d) throws IOException {
        all(c);
        write(c, d);
        all = null;
    }

    private static void write(Context c, Device d) throws IOException {
        try (FileOutputStream o = new FileOutputStream(new File(dir(c), d.id + ".json"))) {
            o.write(d.json.toString().getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Removes the TV with its pairing and settings. */
    static synchronized void remove(Context c, Device d) {
        new File(dir(c), d.id + ".json").delete();
        new File(c.getFilesDir(), "apps_" + d.id + ".tsv").delete();
        Wires.forget(c, d);
        all = null;
    }

    /** An id no other TV has, from a name. */
    static String freeId(Context c, String name) {
        String base = name.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.isEmpty()) base = "tv";
        if (base.length() > 30) base = base.substring(0, 30);
        String id = base;
        for (int n = 2; taken(c, id); n++) id = base + "-" + n;
        return id;
    }

    private static boolean taken(Context c, String id) {
        for (Device d : all(c)) if (d.id.equals(id)) return true;
        return false;
    }

    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] b = new byte[8192];
        for (int n; (n = in.read(b)) > 0; ) {
            o.write(b, 0, n);
            if (o.size() > 1 << 20) throw new IOException("This file is too large for a TV file");
        }
        return new String(o.toByteArray(), StandardCharsets.UTF_8);
    }
}
