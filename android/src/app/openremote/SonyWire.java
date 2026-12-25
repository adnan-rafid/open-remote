package app.openremote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Sony Bravia TVs that have IP control. The person chooses a key (PSK) in the TV's menu. */
final class SonyWire extends Wire {
    /** category, device, command: the same numbers as Sony's infrared remote. */
    private static final Map<String, int[]> KEYS = new HashMap<>();
    private static void k(String n, int c, int d, int v) { KEYS.put(n, new int[]{c, d, v}); }
    static {
        k("power", 1, 1, 21); k("home", 1, 1, 96); k("back", 2, 151, 35); k("menu", 2, 151, 54); k("info", 1, 1, 58);
        k("exit", 1, 1, 99); k("up", 1, 1, 116); k("down", 1, 1, 117); k("left", 1, 1, 52); k("right", 1, 1, 51);
        k("ok", 1, 1, 101); k("volume_up", 1, 1, 18); k("volume_down", 1, 1, 19); k("mute", 1, 1, 20);
        k("channel_up", 1, 1, 16); k("channel_down", 1, 1, 17); k("input", 1, 1, 37); k("stop", 2, 151, 24);
        k("rewind", 2, 151, 27); k("forward", 2, 151, 28); k("previous", 2, 151, 60); k("next", 2, 151, 61);
        k("play", 2, 151, 26); k("pause", 2, 151, 25); k("red", 2, 151, 37); k("green", 2, 151, 38);
        k("yellow", 2, 151, 39); k("blue", 2, 151, 36); k("settings", 2, 196, 75);
        k("0", 1, 1, 9);
        for (int n = 1; n < 10; n++) k("" + n, 1, 1, n - 1);
    }

    private final String host;
    private final int port;
    private final Secrets secrets;
    private boolean open, playing = true;

    SonyWire(String host, int port, Secrets secrets) {
        this.host = host;
        this.port = port;
        this.secrets = secrets;
    }

    static String ircc(int[] c) {
        return Base64.getEncoder().encodeToString(ByteBuffer.allocate(13).putInt(c[0]).putInt(c[1]).putInt(c[2]).put((byte) 3).array());
    }

    private String post(String path, String body, String type, String action) throws IOException {
        String psk = secrets.get("psk");
        if (psk == null) throw new NeedsPairing("The Sony key is not set yet");
        HttpURLConnection c = (HttpURLConnection) new URL("http://" + host + ":" + port + "/sony/" + path).openConnection();
        try {
            c.setConnectTimeout(3000);
            c.setReadTimeout(5000);
            c.setDoOutput(true);
            c.setInstanceFollowRedirects(false);   // the key only goes to this TV
            c.setRequestProperty("X-Auth-PSK", psk);
            c.setRequestProperty("Content-Type", type);
            if (action != null) c.setRequestProperty("SOAPACTION", action);
            c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            int code = c.getResponseCode();
            if (code == 401 || code == 403)
                throw new NeedsPairing("The TV did not accept the key. Compare it with IP control in the TV's menu.");
            if (code == 404) throw new IOException("This Sony has no IP control. Use IR or Bluetooth.");
            if (code != 200) throw new IOException("The TV answered with error " + code);
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            InputStream in = c.getInputStream();
            for (int n; (n = in.read(b)) > 0 && o.size() < 4 << 20; ) o.write(b, 0, n);
            in.close();
            return new String(o.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            open = false;
            throw e;
        }
    }

    private JSONArray call(String service, String method, Object... params) throws IOException {
        try {
            JSONArray p = new JSONArray();
            for (Object o : params) p.put(o);
            JSONObject a = new JSONObject(post(service, new JSONObject().put("method", method).put("id", 1)
                    .put("params", p).put("version", "1.0").toString(), "application/json", null));
            if (a.has("error")) throw new IOException("The TV said no: " + a.get("error"));
            JSONArray r = a.optJSONArray("result");
            return r == null ? new JSONArray() : r;
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from the TV");
        }
    }

    @Override void pair(Ask ask) throws IOException {
        String psk = ask.text("On the TV open Settings, Network, Home network, IP control. Set Authentication to Normal and "
                + "Pre-Shared Key, and choose a key. Type the same key here.");
        if (psk == null || psk.trim().isEmpty()) throw new NeedsPairing("No key given");
        secrets.set("psk", psk.trim());
        open();
    }

    @Override void open() throws IOException {
        call("appControl", "getApplicationList");   // needs the key, so a wrong key shows now
        open = true;
    }

    @Override boolean isOpen() { return open; }
    @Override void close() { open = false; }
    @Override boolean has(String key) { return KEYS.containsKey(key) || key.equals("play_pause"); }

    @Override void key(String key, long holdMs) throws IOException {
        if (key.equals("play_pause")) {
            playing = !playing;
            key = playing ? "play" : "pause";
        }
        String body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:X_SendIRCC "
                + "xmlns:u=\"urn:schemas-sony-com:service:IRCC:1\"><IRCCCode>" + ircc(KEYS.get(key))
                + "</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>";
        long end = System.currentTimeMillis() + holdMs;
        do post("ircc", body, "text/xml; charset=UTF-8", "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"");
        while (System.currentTimeMillis() < end);
        open = true;
    }

    @Override Boolean muted() throws IOException {
        JSONArray r = call("audio", "getVolumeInformation").optJSONArray(0);
        for (int i = 0; r != null && i < r.length(); i++) {
            JSONObject o = r.optJSONObject(i);
            if (o != null && o.optString("target").equals("speaker") && o.has("mute")) return o.optBoolean("mute");
        }
        return null;
    }

    @Override boolean listsApps() { return true; }

    @Override List<App> apps() throws IOException {
        List<App> out = new ArrayList<>();
        JSONArray r = call("appControl", "getApplicationList").optJSONArray(0);
        for (int i = 0; r != null && i < r.length(); i++) {
            JSONObject o = r.optJSONObject(i);
            if (o != null && !o.optString("uri").isEmpty()) out.add(new App(o.optString("uri"), o.optString("title")));
        }
        return out;
    }

    @Override boolean canLaunch() { return true; }

    @Override void launch(String uri) throws IOException {
        try { call("appControl", "setActiveApp", new JSONObject().put("uri", uri)); }
        catch (JSONException e) { throw new IOException(e); }
    }
}
