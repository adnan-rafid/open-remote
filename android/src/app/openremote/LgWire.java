package app.openremote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** LG webOS TVs. Buttons and the pointer use a second socket that the TV hands out. */
final class LgWire extends Wire {
    private static final String[] PERMISSIONS = {"LAUNCH", "CONTROL_AUDIO", "CONTROL_POWER", "CONTROL_INPUT_TEXT",
            "CONTROL_MOUSE_AND_KEYBOARD", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_PLAYBACK", "READ_INSTALLED_APPS",
            "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "READ_POWER_STATE"};
    private static final Map<String, String> KEYS = new HashMap<>();
    static {
        String[] t = {"home", "HOME", "back", "BACK", "menu", "MENU", "settings", "QMENU", "info", "INFO", "exit", "EXIT",
                "up", "UP", "down", "DOWN", "left", "LEFT", "right", "RIGHT", "ok", "ENTER", "volume_up", "VOLUMEUP",
                "volume_down", "VOLUMEDOWN", "mute", "MUTE", "channel_up", "CHANNELUP", "channel_down", "CHANNELDOWN",
                "stop", "STOP", "rewind", "REWIND", "forward", "FASTFORWARD", "captions", "CC",
                "red", "RED", "green", "GREEN", "yellow", "YELLOW", "blue", "BLUE"};
        for (int i = 0; i < t.length; i += 2) KEYS.put(t[i], t[i + 1]);
        for (int n = 0; n < 10; n++) KEYS.put("" + n, "" + n);
    }

    private final String host;
    private final int port;
    private final boolean tls;
    private final Secrets secrets;
    private Ws ws, input;
    private int id;
    private boolean playing = true;

    LgWire(String host, int port, boolean tls, Secrets secrets) {
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.secrets = secrets;
    }

    @Override void pair(Ask ask) throws IOException {
        connect(120000, true);
        close();
    }

    @Override void open() throws IOException { connect(8000, false); }

    private void connect(long wait, boolean pairing) throws IOException {
        close();
        Ws w = new Ws((tls ? "wss" : "ws") + "://" + host + ":" + port + "/", secrets, pairing);
        long end = System.currentTimeMillis() + wait;
        try {
            JSONObject p = new JSONObject().put("forcePairing", false).put("pairingType", "PROMPT")
                    .put("manifest", new JSONObject().put("manifestVersion", 1).put("appVersion", "1.0")
                            .put("permissions", new JSONArray(Arrays.asList(PERMISSIONS))));
            String key = secrets.get("client-key");
            if (key != null && !pairing) p.put("client-key", key);
            w.send(new JSONObject().put("type", "register").put("id", "register_0").put("payload", p).toString());
            while (true) {
                JSONObject m = new JSONObject(w.recv(end - System.currentTimeMillis()));
                String t = m.optString("type");
                if (t.equals("registered")) {
                    secrets.set("client-key", m.getJSONObject("payload").getString("client-key"));
                    break;
                }
                if (t.equals("error")) throw new NeedsPairing("The TV refused this phone: " + m.optString("error"));
            }
            ws = w;
            input = new Ws(request("com.webos.service.networkinput/getPointerInputSocket", null).getString("socketPath"), secrets, false);
        } catch (SocketTimeoutException e) {
            w.close();
            ws = null;
            throw new NeedsPairing("Nobody accepted the request on the TV in time");
        } catch (JSONException e) {
            w.close();
            ws = null;
            throw new IOException("Unexpected answer from the TV");
        } catch (IOException e) {
            w.close();
            ws = null;
            throw e;
        }
    }

    @Override boolean isOpen() { return ws != null && ws.isOpen() && input != null && input.isOpen(); }

    @Override void close() {
        if (input != null) input.close();
        if (ws != null) ws.close();
        ws = input = null;
    }

    private JSONObject request(String uri, JSONObject payload) throws IOException {
        String rid = "r" + ++id;
        long end = System.currentTimeMillis() + 6000;
        try {
            ws.send(new JSONObject().put("id", rid).put("type", "request").put("uri", "ssap://" + uri)
                    .put("payload", payload == null ? new JSONObject() : payload).toString());
            while (true) {
                JSONObject m = new JSONObject(ws.recv(end - System.currentTimeMillis()));
                if (!rid.equals(m.optString("id"))) continue;
                JSONObject p = m.optJSONObject("payload");
                if (m.optString("type").equals("error") || p != null && !p.optBoolean("returnValue", true))
                    throw new IOException("The TV said no: " + m.optString("error", p == null ? "" : p.optString("errorText")));
                return p == null ? new JSONObject() : p;
            }
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from the TV");
        }
    }

    private void ready() throws IOException { if (!isOpen()) open(); }

    private void button(String name) throws IOException {
        ready();
        input.send("type:button\nname:" + name + "\n\n");
    }

    @Override boolean has(String key) { return KEYS.containsKey(key) || key.equals("power") || key.equals("play_pause"); }

    /** webOS buttons have no down and up, so a hold is one press. */
    @Override void key(String key, long holdMs) throws IOException {
        if (key.equals("power")) {
            ready();
            request("system/turnOff", null);
        } else if (key.equals("play_pause")) {
            playing = !playing;
            button(playing ? "PLAY" : "PAUSE");
        } else {
            button(KEYS.get(key));
        }
    }

    @Override boolean hasPointer() { return true; }

    @Override void mouse(int dx, int dy, int wheel, int click) throws IOException {
        ready();
        int down = click == 3 || click == 5 ? 1 : 0;
        if (dx != 0 || dy != 0) input.send("type:move\ndx:" + dx + "\ndy:" + dy + "\ndown:" + down + "\n\n");
        if (wheel != 0) input.send("type:scroll\ndx:0\ndy:" + wheel * 10 + "\n\n");
        if (click == 1) input.send("type:click\n\n");
        if (click == 2) button("BACK");
    }

    @Override boolean canType() { return true; }

    private JSONObject one(String k, Object v) throws IOException {
        try { return new JSONObject().put(k, v); } catch (JSONException e) { throw new IOException(e); }
    }

    @Override void type(String text) throws IOException {
        ready();
        try {
            request("com.webos.service.ime/insertText", one("text", text).put("replace", 0));
        } catch (JSONException e) { throw new IOException(e); }
    }

    @Override void delete() throws IOException { ready(); request("com.webos.service.ime/deleteCharacters", one("count", 1)); }
    @Override void enter() throws IOException { ready(); request("com.webos.service.ime/sendEnterKey", null); }

    @Override Boolean muted() throws IOException {
        ready();
        JSONObject p = request("audio/getStatus", null);
        return p.has("mute") ? (Boolean) p.optBoolean("mute") : null;
    }

    @Override boolean listsApps() { return true; }

    @Override List<App> apps() throws IOException {
        ready();
        List<App> out = new ArrayList<>();
        JSONArray a = request("com.webos.applicationManager/listLaunchPoints", null).optJSONArray("launchPoints");
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o != null && !o.optString("id").isEmpty()) out.add(new App(o.optString("id"), o.optString("title", o.optString("id"))));
        }
        return out;
    }

    @Override boolean canLaunch() { return true; }
    @Override void launch(String open) throws IOException { ready(); request("system.launcher/launch", one("id", open)); }
}
