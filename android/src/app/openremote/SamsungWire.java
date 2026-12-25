package app.openremote;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Samsung Tizen TVs, 2016 and later. The TV asks once whether to allow this phone. */
final class SamsungWire extends Wire {
    private static final Map<String, String> KEYS = new HashMap<>();
    static {
        String[] t = {"power", "POWER", "home", "HOME", "back", "RETURN", "menu", "MENU", "settings", "TOOLS", "info", "INFO",
                "exit", "EXIT", "up", "UP", "down", "DOWN", "left", "LEFT", "right", "RIGHT", "ok", "ENTER",
                "volume_up", "VOLUP", "volume_down", "VOLDOWN", "mute", "MUTE", "channel_up", "CHUP", "channel_down", "CHDOWN",
                "input", "SOURCE", "play_pause", "PLAY_BACK", "stop", "STOP", "rewind", "REWIND", "forward", "FF",
                "captions", "CAPTION", "red", "RED", "green", "GREEN", "yellow", "YELLOW", "blue", "BLUE"};
        for (int i = 0; i < t.length; i += 2) KEYS.put(t[i], t[i + 1]);
        for (int n = 0; n < 10; n++) KEYS.put("" + n, "" + n);
    }

    private final String host;
    private final int port;
    private final boolean tls;
    private final Secrets secrets;
    private Ws ws;
    private String typed = "";   // the TV replaces the whole field with each message

    SamsungWire(String host, int port, boolean tls, Secrets secrets) {
        this.host = host;
        this.port = port;
        this.tls = tls;
        this.secrets = secrets;
    }

    @Override void pair(Ask ask) throws IOException {
        connect(60000, true);
        close();
    }

    @Override void open() throws IOException { connect(8000, false); }

    private void connect(long wait, boolean pairing) throws IOException {
        close();
        String name = Base64.getEncoder().encodeToString("Open Remote".getBytes(StandardCharsets.UTF_8));
        String url = (tls ? "wss" : "ws") + "://" + host + ":" + port + "/api/v2/channels/samsung.remote.control?name="
                + URLEncoder.encode(name, "UTF-8");
        String token = pairing ? null : secrets.get("token");
        if (token != null) url += "&token=" + URLEncoder.encode(token, "UTF-8");
        Ws w = new Ws(url, secrets, pairing);
        long end = System.currentTimeMillis() + wait;
        try {
            while (true) {
                JSONObject m = new JSONObject(w.recv(end - System.currentTimeMillis()));
                String ev = m.optString("event");
                if (ev.equals("ms.channel.connect")) {
                    JSONObject d = m.optJSONObject("data");
                    String t = d == null ? "" : d.optString("token");
                    if (!t.isEmpty()) secrets.set("token", t);
                    ws = w;
                    typed = "";
                    return;
                }
                if (ev.equals("ms.channel.unauthorized"))
                    throw new NeedsPairing("The TV refused this phone. On the TV open Device Connection Manager, Device List, and allow Open Remote.");
                if (ev.equals("ms.channel.timeOut")) throw new SocketTimeoutException();
            }
        } catch (SocketTimeoutException e) {
            w.close();
            throw new NeedsPairing("Nobody chose Allow on the TV in time");
        } catch (JSONException e) {
            w.close();
            throw new IOException("Unexpected answer from the TV");
        } catch (IOException e) {
            w.close();
            throw e;
        }
    }

    @Override boolean isOpen() { return ws != null && ws.isOpen(); }
    @Override void close() { if (ws != null) ws.close(); ws = null; }

    private static JSONObject obj(Object... kv) {
        try {
            JSONObject o = new JSONObject();
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
            return o;
        } catch (JSONException e) { throw new IllegalArgumentException(e); }
    }

    private void emit(String method, JSONObject params) throws IOException {
        if (!isOpen()) open();
        ws.clear();
        ws.send(obj("method", method, "params", params).toString());
    }

    private void control(Object... kv) throws IOException { emit("ms.remote.control", obj(kv)); }

    @Override boolean has(String key) { return KEYS.containsKey(key); }

    private void send(String cmd, String key) throws IOException {
        control("Cmd", cmd, "DataOfCmd", "KEY_" + KEYS.get(key), "Option", "false", "TypeOfRemote", "SendRemoteKey");
    }

    @Override void key(String key, long holdMs) throws IOException {
        if (holdMs <= 0) { send("Click", key); return; }
        send("Press", key);
        sleep(holdMs);
        send("Release", key);
    }

    @Override boolean hasPointer() { return true; }

    @Override void mouse(int dx, int dy, int wheel, int click) throws IOException {
        if (dx != 0 || dy != 0)
            control("Cmd", "Move", "Position", obj("x", dx, "y", dy, "Time", "0"), "TypeOfRemote", "ProcessMouseDevice");
        // No drag on this TV: a finished drag counts as a click only when nothing moved.
        if (click == 1 || click == 2)
            control("Cmd", click == 2 ? "RightClick" : "LeftClick", "TypeOfRemote", "ProcessMouseDevice");
    }

    @Override boolean canType() { return true; }

    private void field() throws IOException {
        control("Cmd", Base64.getEncoder().encodeToString(typed.getBytes(StandardCharsets.UTF_8)), "DataOfCmd", "base64",
                "TypeOfRemote", "SendInputString");
    }

    @Override void type(String text) throws IOException { typed += text; field(); }

    @Override void delete() throws IOException {
        if (typed.isEmpty()) return;
        typed = typed.substring(0, typed.offsetByCodePoints(typed.length(), -1));
        field();
    }

    @Override void enter() throws IOException {
        control("TypeOfRemote", "SendInputEnd");
        typed = "";
    }

    @Override boolean listsApps() { return true; }

    @Override List<App> apps() throws IOException {
        List<App> out = new ArrayList<>();
        emit("ms.channel.emit", obj("event", "ed.installedApp.get", "to", "host"));
        long end = System.currentTimeMillis() + 6000;
        try {
            while (true) {
                JSONObject m = new JSONObject(ws.recv(end - System.currentTimeMillis()));
                if (!m.optString("event").equals("ed.installedApp.get")) continue;
                JSONArray a = m.getJSONObject("data").getJSONArray("data");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.getJSONObject(i);
                    out.add(new App(o.getString("appId"), o.optString("name", o.getString("appId"))));
                }
                return out;
            }
        } catch (SocketTimeoutException e) {
            return out;   // some models never answer
        } catch (JSONException e) {
            throw new IOException("Unexpected app list from the TV");
        }
    }

    @Override boolean canLaunch() { return true; }

    @Override void launch(String open) throws IOException {
        emit("ms.channel.emit", obj("event", "ed.apps.launch", "to", "host",
                "data", obj("action_type", "DEEP_LINK", "appId", open, "metaTag", "")));
    }
}
