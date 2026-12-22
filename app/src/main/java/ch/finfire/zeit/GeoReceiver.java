package ch.finfire.zeit;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingEvent;
import java.util.List;

public class GeoReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        Store s = Store.get(c);
        if ("MODE".equals(i.getAction())) {
            s.getWritableDatabase().execSQL("UPDATE trips SET mode=? WHERE id=?", new Object[]{i.getStringExtra("mode"), i.getLongExtra("trip", 0)});
            c.getSystemService(NotificationManager.class).cancel(4);
            return;
        }
        GeofencingEvent e = GeofencingEvent.fromIntent(i);
        if (e == null) return;
        if (e.hasError()) { s.put("fences", "fehler"); s.log("Geofencing-Fehler " + e.getErrorCode()); return; }
        List<Geofence> l = e.getTriggeringGeofences();
        if (l == null || !s.on("geoOn")) return;
        long now = System.currentTimeMillis();
        for (Geofence g : l) {
            boolean exit = e.getGeofenceTransition() == Geofence.GEOFENCE_TRANSITION_EXIT;
            if (Logic.TMP.equals(g.getRequestId())) {
                if (exit && s.on("trackOn")) Logic.startTrip(c, 0, now, "auto");
                continue;
            }
            long id = Long.parseLong(g.getRequestId());
            if (exit) Logic.exit(c, id, now); else Logic.enter(c, id, now - Logic.LOITER_MS);
        }
    }
}
