package app.openremote;

import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Quick Settings tile that sends one key to the TV in use, over the best connection. */
public abstract class IrTile extends TileService {
    abstract int command();

    @Override
    public void onStartListening() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(Tvs.all(this).isEmpty() ? Tile.STATE_UNAVAILABLE : Tile.STATE_INACTIVE);
        t.updateTile();
    }

    @Override
    public void onClick() {
        final Sender s = Sender.get(this);
        s.acquire();
        s.send(command(), false);
        new android.os.Handler(getMainLooper()).postDelayed(s::releaseClient, 3000);
    }

    public static final class Power extends IrTile {
        @Override int command() { return MainActivity.POWER; }
    }

    public static final class Mute extends IrTile {
        @Override int command() { return MainActivity.MUTE; }
    }
}
