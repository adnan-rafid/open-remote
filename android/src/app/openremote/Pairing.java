package app.openremote;

import android.app.Activity;
import android.app.AlertDialog;
import android.text.InputType;
import android.widget.EditText;
import android.widget.FrameLayout;

import java.io.IOException;
import java.util.concurrent.SynchronousQueue;

/** First-time setup of a Wi-Fi connection: what to do on the TV, and the code or key if it needs one. */
final class Pairing {
    interface Done { void done(boolean ok); }

    private static final String CANCEL = "\0";

    private Pairing() {}

    static void start(final Activity a, final Device d, String host, final Done done) {
        final Wire w = Wires.make(a, d, host);
        final boolean asks = d.driver().equals("androidtv") || d.driver().equals("sony");
        final boolean[] over = {false};
        final AlertDialog wait = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Connecting to " + d.title)
                .setMessage(asks ? "One moment\u2026" : "Look at the TV and choose Allow. This can take a minute.")
                .setNegativeButton("Cancel", (x, y) -> { over[0] = true; new Thread(w::close).start(); done.done(false); })
                .setCancelable(false)
                .show();
        new Thread(() -> {
            String err = null;
            try {
                w.pair(q -> ask(a, wait, q));
                w.close();
            } catch (IOException e) {
                w.close();
                err = e instanceof Wire.NeedsPairing || e.getMessage() == null ? e.getMessage()
                        : "The TV did not answer (" + e.getMessage() + "). Is it on, and on the same Wi-Fi?";
                if (err == null) err = "The TV did not answer. Is it on, and on the same Wi-Fi?";
            }
            final String error = err;
            a.runOnUiThread(() -> {
                if (over[0] || a.isDestroyed()) return;
                over[0] = true;
                wait.dismiss();
                if (error == null) { done.done(true); return; }
                new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                        .setTitle("Not connected")
                        .setMessage(error)
                        .setPositiveButton("Try again", (x, y) -> start(a, d, host, done))
                        .setNegativeButton("Close", (x, y) -> done.done(false))
                        .setOnCancelListener(x -> done.done(false))
                        .show();
            });
        }, "pair").start();
    }

    private static String ask(Activity a, AlertDialog wait, String question) {
        final SynchronousQueue<String> answer = new SynchronousQueue<>();
        a.runOnUiThread(() -> {
            if (a.isDestroyed() || !wait.isShowing()) { reply(answer, CANCEL); return; }
            final EditText in = new EditText(a);
            in.setSingleLine(true);
            in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            FrameLayout box = new FrameLayout(a);
            int p = Math.round(22 * a.getResources().getDisplayMetrics().density);
            box.setPadding(p, p / 3, p, 0);
            box.addView(in);
            AlertDialog q = new AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
                    .setMessage(question)
                    .setView(box)
                    .setPositiveButton("OK", (x, y) -> reply(answer, in.getText().toString()))
                    .setNegativeButton("Cancel", (x, y) -> reply(answer, CANCEL))
                    .setCancelable(false)
                    .create();
            if (q.getWindow() != null) q.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            q.show();
            in.requestFocus();
        });
        try {
            String s = answer.take();
            return s.equals(CANCEL) ? null : s;
        } catch (InterruptedException e) {
            return null;
        }
    }

    private static void reply(SynchronousQueue<String> q, String s) {
        new Thread(() -> { try { q.put(s); } catch (InterruptedException ignored) { } }).start();
    }
}
