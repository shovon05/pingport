package com.shovon05.pingport;

import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import com.shovon05.pingport.storage.SyncPreferencesStore;

/**
 * Quick Settings tile that pauses or resumes SYNC only (it is not a second DND toggle).
 * Long press opens SettingsActivity via QS_TILE_PREFERENCES.
 */
public class SyncPauseTileService extends TileService {
    private SyncPreferencesStore store;

    @Override
    public void onCreate() {
        super.onCreate();
        store = new SyncPreferencesStore(this);
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean nextPaused = !store.isPaused();
        store.setPaused(nextPaused);
        if (!nextPaused) {
            PingPortListenerService.triggerImmediateSync(this, "tile-resume");
        }
        updateTileState();
    }

    private void updateTileState() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        boolean isPaused = store.isPaused();
        tile.setState(isPaused ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.setSubtitle(getString(isPaused ? R.string.tile_paused : R.string.tile_active));
        }
        tile.updateTile();
    }
}
