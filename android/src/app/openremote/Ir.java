package app.openremote;

import android.content.Context;
import android.hardware.ConsumerIrManager;

/** The phone's IR transmitter. Frames come from {@link IrCodes}. */
final class Ir {
    private Ir() {}

    static boolean available(Context c) {
        ConsumerIrManager ir = (ConsumerIrManager) c.getSystemService(Context.CONSUMER_IR_SERVICE);
        return ir != null && ir.hasIrEmitter();
    }

    /** Blocking transmit; call off the main thread. */
    static boolean transmit(Context c, int carrierHz, int[] pattern) {
        ConsumerIrManager ir = (ConsumerIrManager) c.getSystemService(Context.CONSUMER_IR_SERVICE);
        if (ir == null || !ir.hasIrEmitter() || pattern == null) return false;
        try {
            ir.transmit(carrierHz, pattern);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }
}
