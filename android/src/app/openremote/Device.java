package app.openremote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/** One TV or box, read from a TV file (spec/tv-file.md). A bad file is refused with a reason. */
final class Device {
    static final int TAP = 0, HOLD = 1, POWER_MENU = 2;
    /** Shown before the first TV is added. */
    static final Device NONE = new Device();

    final String id, title;
    final JSONObject json;
    final JSONObject wifi, ir;
    final boolean hasBt;
    final int power, carrierHz;
    /** Shortcuts from the file: name, open. */
    final List<String[]> apps = new ArrayList<>();

    private Device() {
        id = "";
        title = "No TV yet";
        json = new JSONObject();
        wifi = ir = null;
        hasBt = false;
        power = HOLD;
        carrierHz = 38000;
    }

    Device(String text) throws JSONException {
        json = new JSONObject(text);
        need(json.optInt("format") == 1, "format must be 1");
        id = json.optString("id");
        need(id.matches("[a-z0-9][a-z0-9-]{0,40}"), "id must be lower-case letters, digits and dashes");
        title = json.optString("name").trim();
        need(!title.isEmpty(), "name is missing");
        wifi = json.optJSONObject("wifi");
        ir = json.optJSONObject("ir");
        hasBt = json.optJSONObject("bluetooth") != null;
        need(wifi != null || ir != null || hasBt, "it needs wifi, bluetooth or ir");
        String p = json.optString("power", "hold");
        need(p.matches("tap|hold|menu"), "power must be tap, hold or menu");
        power = p.equals("tap") ? TAP : p.equals("menu") ? POWER_MENU : HOLD;
        if (wifi != null) {
            need(wifi.optString("driver").matches("androidtv|adb|samsung|lg|sony"), "unknown wifi driver " + wifi.optString("driver"));
            need(validHost(wifi.optString("host")), "wifi.host must be an address without a port");
            String in = wifi.optString("key_input");
            need(in.isEmpty() || in.matches("/dev/input/event\\d+"), "key_input must look like /dev/input/event0");
            JSONObject sc = wifi.optJSONObject("scancodes");
            need(sc == null || !in.isEmpty(), "scancodes need key_input");
            for (Iterator<String> i = names(sc); i.hasNext(); ) {
                String k = i.next();
                need(Keys.known(k) && sc.optInt(k) > 0 && sc.optInt(k) < 768, "bad scancode for " + k);
            }
        }
        if (ir != null) {
            JSONObject keys = ir.optJSONObject("keys");
            need(keys != null && keys.length() > 0, "ir.keys is empty");
            for (Iterator<String> i = names(keys); i.hasNext(); ) {
                String k = i.next();
                need(Keys.known(k), "unknown key name " + k);
                try {
                    int[] f = IrCodes.frame(ir, k, false);
                    need(f.length % 2 == 1, "bad IR code for " + k);
                    for (int v : f) need(v > 0, "bad IR code for " + k);
                } catch (RuntimeException e) {
                    throw new JSONException("bad IR code for " + k);
                }
            }
        }
        carrierHz = ir == null ? 38000 : IrCodes.carrier(ir);
        JSONArray a = json.optJSONArray("apps");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            need(o != null && !o.optString("name").isEmpty() && !o.optString("open").isEmpty(), "each app needs name and open");
            apps.add(new String[]{o.optString("name"), o.optString("open")});
        }
    }

    static boolean validHost(String h) { return h.matches("[A-Za-z0-9.-]+"); }

    private static Iterator<String> names(JSONObject o) { return o == null ? new JSONObject().keys() : o.keys(); }

    private static void need(boolean ok, String why) throws JSONException { if (!ok) throw new JSONException(why); }

    boolean hasWifi() { return wifi != null; }
    String driver() { return wifi == null ? "" : wifi.optString("driver"); }
    String fileHost() { return wifi == null ? "" : wifi.optString("host"); }

    int[] ir(int key) { return frame(key, false); }
    /** A long press by IR, about a second. */
    int[] irHold(int key) { return frame(key, true); }

    private int[] frame(int key, boolean held) {
        try { return ir == null ? null : IrCodes.frame(ir, Keys.name(key), held); }
        catch (JSONException e) { return null; }
    }

    @Override public boolean equals(Object o) { return o instanceof Device && ((Device) o).id.equals(id); }
    @Override public int hashCode() { return id.hashCode(); }
}
