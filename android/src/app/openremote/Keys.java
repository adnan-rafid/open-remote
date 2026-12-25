package app.openremote;

import static app.openremote.MainActivity.*;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Key names of TV files (spec/keys.json) and the ids the screens use for them. A test compares both lists. */
final class Keys {
    private Keys() {}

    private static final Map<String, Integer> IDS = new LinkedHashMap<>();
    private static final Map<Integer, String> NAMES = new HashMap<>();
    /** Key name to Android key code. */
    static final Map<String, Integer> ANDROID = new HashMap<>();

    private static void k(String name, int id, int android) {
        IDS.put(name, id);
        NAMES.put(id, name);
        ANDROID.put(name, android);
    }

    static {
        k("power", POWER, 26); k("home", HOME, 3); k("back", BACK, 4); k("menu", MENU, 82);
        k("settings", SETTINGS, 176); k("info", INFO, 165); k("exit", EXIT, 4);
        k("up", UP, 19); k("down", DOWN, 20); k("left", LEFT, 21); k("right", RIGHT, 22); k("ok", OK, 23);
        k("volume_up", VOL_UP, 24); k("volume_down", VOL_DOWN, 25); k("mute", MUTE, 164);
        k("channel_up", CH_UP, 166); k("channel_down", CH_DOWN, 167); k("input", SOURCE, 178);
        k("play_pause", PLAY_PAUSE, 85); k("stop", STOP, 86); k("rewind", REWIND, 89); k("forward", FFWD, 90);
        k("previous", PREV, 88); k("next", NEXT, 87); k("captions", CAPTIONS, 175);
        k("red", RED, 183); k("green", GREEN, 184); k("yellow", YELLOW, 185); k("blue", BLUE, 186);
        for (int n = 0; n < 10; n++) k("" + n, DIGITS[n], 7 + n);
    }

    static String name(int id) { return NAMES.get(id); }
    static boolean known(String name) { return IDS.containsKey(name); }
}
