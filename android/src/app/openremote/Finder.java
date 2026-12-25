package app.openremote;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Looks for TVs on the home network. Only looks: sends no key and changes nothing. */
final class Finder {
    static final class Found {
        final String ip, driver, name, note;   // driver null = seen, but no Wi-Fi control
        Found(String ip, String driver, String name, String note) { this.ip = ip; this.driver = driver; this.name = name; this.note = note; }
    }

    private static final int[] PORTS = {6466, 5555, 8001, 8002, 3000, 3001, 8060, 80};

    private Finder() {}

    /** This phone's home address, or null when it is not on a home network. */
    static String myAddress() {
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || !n.getName().matches("(wlan|eth|en|ap|swlan).*")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses()))
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) return a.getHostAddress();
            }
        } catch (SocketException ignored) { }
        return null;
    }

    /** Takes about five seconds. */
    static List<Found> scan(String me) throws InterruptedException {
        final TreeMap<Integer, Set<Integer>> open = new TreeMap<>();
        final String net = me.substring(0, me.lastIndexOf('.') + 1);
        ExecutorService ex = Executors.newFixedThreadPool(256);
        for (int h = 1; h < 255; h++) {
            if (me.equals(net + h)) continue;
            for (final int p : PORTS) {
                final int host = h;
                ex.execute(() -> {
                    if (!answers(net + host, p)) return;
                    synchronized (open) {
                        Set<Integer> s = open.get(host);
                        if (s == null) open.put(host, s = new TreeSet<>());
                        s.add(p);
                    }
                });
            }
        }
        ex.shutdown();
        ex.awaitTermination(30, TimeUnit.SECONDS);
        List<Found> out = new ArrayList<>();
        synchronized (open) { for (int h : open.keySet()) out.addAll(describe(net + h, open.get(h))); }
        return out;
    }

    private static boolean answers(String ip, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(ip, port), 700);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    static List<Found> describe(String ip, Set<Integer> ports) {
        List<Found> out = new ArrayList<>();
        if (ports.contains(6466)) out.add(new Found(ip, "androidtv", "Android TV", "Pairs with a code shown on the TV"));
        if (ports.contains(5555)) out.add(new Found(ip, "adb", "Android device", "Network debugging is on"));
        if (ports.contains(8001) || ports.contains(8002)) {
            JSONObject d = null;
            try { d = new JSONObject(http("http://" + ip + ":8001/api/v2/", null)).optJSONObject("device"); }
            catch (JSONException ignored) { }
            if (d != null || ports.contains(8002))
                out.add(new Found(ip, "samsung", d == null ? "Samsung TV" : d.optString("name", "Samsung TV"), "Choose Allow on the TV"));
        }
        if (ports.contains(3000) || ports.contains(3001)) out.add(new Found(ip, "lg", "LG TV", "Accept the request on the TV"));
        if (ports.contains(80)) {
            String a = http("http://" + ip + "/sony/system",
                    "{\"method\":\"getInterfaceInformation\",\"id\":1,\"params\":[],\"version\":\"1.0\"}");
            try {
                JSONObject o = new JSONObject(a).getJSONArray("result").getJSONObject(0);
                if (!o.optString("modelName").isEmpty())
                    out.add(new Found(ip, "sony", "Sony " + o.optString("modelName"), "Needs IP control and a key set on the TV"));
            } catch (JSONException ignored) { }
        }
        if (ports.contains(8060)) out.add(new Found(ip, null, "Roku", "No Wi-Fi control by Roku's rules. Use infrared."));
        return out;
    }

    private static String http(String url, String body) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(1500);
            c.setReadTimeout(2000);
            c.setInstanceFollowRedirects(false);
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                byte[] b = new byte[8192];
                for (int n; (n = in.read(b)) > 0 && o.size() < 200000; ) o.write(b, 0, n);
                return new String(o.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (IOException | RuntimeException e) {
            return "";
        }
    }
}
