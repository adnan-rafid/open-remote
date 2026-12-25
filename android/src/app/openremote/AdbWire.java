package app.openremote;

import android.content.Context;

import org.json.JSONObject;

import java.io.IOException;

/** Android boxes and TVs with network debugging on (see {@link KeyLink}). */
final class AdbWire extends Wire {
    final KeyLink link;
    private final JSONObject scancodes;
    private final boolean pointer;

    AdbWire(Context c, String host, JSONObject wifi) {
        String in = wifi.optString("key_input"), mouse = wifi.optString("pointer_input");
        link = new KeyLink(c, host + ":" + wifi.optInt("port", 5555), in.isEmpty() ? null : in, mouse.isEmpty() ? null : mouse);
        JSONObject s = wifi.optJSONObject("scancodes");
        scancodes = s == null ? new JSONObject() : s;
        pointer = !mouse.isEmpty();
    }

    @Override void pair(Ask ask) throws IOException {
        long end = System.currentTimeMillis() + 60000;
        while (true) {
            try { open(); close(); return; }
            catch (NeedsPairing e) { if (System.currentTimeMillis() > end) throw e; sleep(2000); }
        }
    }

    @Override void open() throws IOException {
        try { link.open(); }
        catch (IOException e) {
            if (e.getMessage() != null && e.getMessage().startsWith("Not allowed"))
                throw new NeedsPairing("Allow debugging on the TV: tick Always allow, then OK");
            throw e;
        }
    }

    @Override boolean isOpen() { return link.isOpen(); }
    @Override void close() { link.close(); }
    @Override boolean has(String key) { return Keys.ANDROID.containsKey(key); }

    @Override void key(String key, long holdMs) throws IOException {
        int sc = scancodes.optInt(key);
        if (sc <= 0) link.background("input keyevent " + (holdMs > 0 ? "--longpress " : "") + Keys.ANDROID.get(key));
        else if (holdMs > 0) link.keyHold(sc, holdMs);
        else link.key(sc);
    }

    @Override boolean hasPointer() { return pointer; }
    @Override void mouse(int dx, int dy, int wheel, int click) throws IOException { link.mouse(dx, dy, wheel, click); }

    @Override boolean canType() { return true; }
    @Override void type(String t) throws IOException {
        try { link.typeLine("T" + KeyLink.typeEscape(t)); }
        catch (IOException e) { link.text(t, false); }   // helper can't start: the slow `input text`
    }
    @Override void delete() throws IOException { typeKey(67); }
    @Override void enter() throws IOException { typeKey(66); }
    private void typeKey(int code) throws IOException {
        try { link.typeLine("K" + code); } catch (IOException e) { link.background("input keyevent " + code); }
    }

    @Override Boolean muted() throws IOException {
        String out = link.shell("dumpsys audio | grep -A4 'STREAM_MUSIC:' | grep -m1 Muted");
        return out.contains("true") ? Boolean.TRUE : out.contains("false") ? Boolean.FALSE : null;
    }

    /** Through the TvApps helper, see {@link TvAppStore#fetch}. */
    @Override boolean listsApps() { return true; }
    @Override boolean canLaunch() { return true; }

    /** @param open package/activity. Checked, because it comes from a TV file and ends up in a shell line. */
    @Override void launch(String open) throws IOException {
        if (!open.matches("[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+")) throw new IOException("Not an app name: " + open);
        link.background("am start -n '" + open + "'");
    }
}
