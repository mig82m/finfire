package ch.finfire.zeit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Android löscht Geofences beim Neustart; hier werden sie neu angemeldet. */
public class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(i.getAction())) Store.get(c).put("at", "");
        Logic.syncFences(c);
        if (Store.get(c).openTrip() != null && Logic.canBackground(c)) {
            try { c.startForegroundService(new Intent(c, TrackService.class)); }
            catch (RuntimeException e) { Store.get(c).log("Aufzeichnung nach Neustart nicht fortgesetzt"); }
        }
    }
}
