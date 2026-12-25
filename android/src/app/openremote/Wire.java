package app.openremote;

import java.io.IOException;
import java.util.Collections;
import java.util.List;

/**
 * The Wi-Fi connection to one TV. One class per TV family; none of them uses Android classes except
 * {@link AdbWire}, so they are tested on a PC against fake TVs (tools/tests).
 * Use from one worker thread. Key names are the ones in spec/keys.json.
 */
abstract class Wire {
    /** Something the person has to do first: pair, press Allow, fix the key. The text is shown as is. */
    static final class NeedsPairing extends IOException {
        NeedsPairing(String text) { super(text); }
    }

    /** Private storage for tokens and keys of one TV. Never part of a TV file. */
    interface Secrets {
        String get(String name);
        void set(String name, String value);
    }

    /** Asks the person for what the TV shows (a code) or what they chose (a key). Blocks; null = cancelled. */
    interface Ask { String text(String question); }

    static final class App {
        final String open, name;
        App(String open, String name) { this.open = open; this.name = name; }
    }

    /** First-time setup. Leaves the connection closed. */
    abstract void pair(Ask ask) throws IOException;
    abstract void open() throws IOException;
    abstract boolean isOpen();
    abstract void close();

    abstract boolean has(String key);
    /** @param holdMs 0 = a tap */
    abstract void key(String key, long holdMs) throws IOException;

    boolean hasPointer() { return false; }
    /** Click codes are those of {@link Sender#mergeClick}. */
    void mouse(int dx, int dy, int wheel, int click) throws IOException { throw new IOException("This TV has no pointer"); }

    boolean canType() { return false; }
    /** Adds text to the focused field. */
    void type(String text) throws IOException { throw new IOException("This TV does not take typing over Wi-Fi"); }
    void delete() throws IOException { throw new IOException("This TV does not take typing over Wi-Fi"); }
    void enter() throws IOException { key("ok", 0); }

    /** Real mute state, or null when the TV does not say. */
    Boolean muted() throws IOException { return null; }
    /** Whether {@link #apps} can give the TV's own list. */
    boolean listsApps() { return false; }
    List<App> apps() throws IOException { return Collections.emptyList(); }
    boolean canLaunch() { return false; }
    void launch(String open) throws IOException { throw new IOException("This TV does not open apps over Wi-Fi"); }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
}
