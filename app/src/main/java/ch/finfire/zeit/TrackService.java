package ch.finfire.zeit;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.os.IBinder;
import android.os.Looper;
import com.google.android.gms.location.FusedLocationProviderClient;
import com.google.android.gms.location.LocationCallback;
import com.google.android.gms.location.LocationRequest;
import com.google.android.gms.location.LocationResult;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import java.util.Locale;
import org.json.JSONObject;

/** Vordergrunddienst: zeichnet die laufende Fahrt auf, auch bei gesperrtem Bildschirm. */
public class TrackService extends Service {
    private FusedLocationProviderClient fused;
    private TripLogic logic;
    private long tripId;

    private final LocationCallback cb = new LocationCallback() {
        @Override public void onLocationResult(LocationResult r) { for (Location l : r.getLocations()) if (logic != null) fix(l); }
    };

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        Logic.channels(this);
        try {
            startForeground(1, notification("Warte auf GPS"), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            if (logic != null) return START_STICKY;
            Store s = Store.get(this); JSONObject t = s.openTrip();
            if (t == null) { stopSelf(); return START_NOT_STICKY; }
            tripId = t.optLong("id");
            logic = new TripLogic(t.optLong("from_id"), "auto".equals(t.optString("src")));
            JSONObject p = s.one("SELECT * FROM points WHERE trip_id=" + tripId + " ORDER BY t DESC LIMIT 1");
            if (p != null) logic.resume(p.optDouble("lat"), p.optDouble("lon"), p.optLong("t"), t.optDouble("meters", 0), t.optDouble("max_kmh", 0));
            fused = LocationServices.getFusedLocationProviderClient(this);
            fused.requestLocationUpdates(new LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 8000).setMinUpdateIntervalMillis(4000).build(), cb, Looper.getMainLooper());
        } catch (RuntimeException e) {
            Store.get(this).log("Aufzeichnung abgebrochen: " + e.getClass().getSimpleName());
            stopSelf(); return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    private void fix(Location l) {
        Store s = Store.get(this);
        TripLogic.Result r = logic.onFix(l.getLatitude(), l.getLongitude(), l.getAccuracy(), l.hasSpeed() ? l.getSpeed() * 3.6 : 0,
                l.getTime(), s.placeList(), s.num("idleMin", 15) * 60_000L);
        if (r.savePoint) {
            s.point(tripId, l.getTime(), l.getLatitude(), l.getLongitude());
            s.getWritableDatabase().execSQL("UPDATE trips SET meters=" + logic.meters + ",max_kmh=" + logic.maxKmh + " WHERE id=" + tripId);
            getSystemService(NotificationManager.class).notify(1, notification(String.format(Locale.ROOT, "%.1f km", logic.meters / 1000)));
        }
        if (r.kind == TripLogic.Kind.ARRIVED) { logic = null; Logic.enter(this, r.placeId, r.time); }
        else if (r.kind == TripLogic.Kind.IDLE) { logic = null; Logic.idle(this, l.getLatitude(), l.getLongitude(), r.time); }
    }

    private Notification notification(String text) {
        return new Notification.Builder(this, "track").setSmallIcon(R.drawable.ic_note).setContentTitle("Fahrt wird aufgezeichnet")
                .setContentText(text).setContentIntent(Logic.open(this)).setOngoing(true).setOnlyAlertOnce(true).build();
    }

    @Override public void onDestroy() {
        if (fused != null) fused.removeLocationUpdates(cb);
        logic = null;
        super.onDestroy();
    }
}
