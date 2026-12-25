package app.openremote;

import android.content.Context;
import android.view.View;

/** What the key views need from their screen: the main activity or the floating remote. */
interface KeyHost {
    Context ctx();
    /** Key down: send, and keep sending while held when the key repeats. */
    void press(View v, int cmd, boolean repeats);
    /** Key up / cancel. */
    void release();
    /** Single shot (swipe pad steps and taps). */
    void tap(View v, int cmd, int haptic);
    void hint(String msg);
    /** Pointer move, wheel steps, click (1 left, 2 right). */
    void mouse(int dx, int dy, int wheel, int click);
}
