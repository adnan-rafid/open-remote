package app.openremote;

/**
 * Which connection carries the next key press. No Android classes, so it can be tested on a PC.
 * Automatic: Wi-Fi, then Bluetooth, then IR. A connection the user pinned goes first instead,
 * with IR behind it when it is down.
 */
final class LinkPolicy {
    static final int NONE = -1;

    private LinkPolicy() {}

    static int route(int mode, boolean hasWifi, int wifiState, boolean btConnected, boolean hasIr) {
        int ir = hasIr ? Sender.LINK_IR : NONE;
        if (mode == Sender.LINK_IR) return ir;
        if (mode == Sender.LINK_BT) return btConnected ? Sender.LINK_BT : ir;
        boolean wifiUp = hasWifi && wifiState == Sender.STATE_OK;
        // Not tried yet, or connecting (normally well under 0.1 s): Wi-Fi unless something is ready now.
        boolean wifiMaybe = hasWifi && wifiState != Sender.STATE_FAILED;
        if (mode == Sender.LINK_WIFI) return wifiMaybe ? Sender.LINK_WIFI : ir;
        if (wifiUp) return Sender.LINK_WIFI;
        if (btConnected) return Sender.LINK_BT;
        return wifiMaybe ? Sender.LINK_WIFI : ir;
    }
}
