package ch.finfire.zeit;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import com.google.android.gms.location.Geofence;
import com.google.android.gms.location.GeofencingClient;
import com.google.android.gms.location.GeofencingRequest;
import com.google.android.gms.location.LocationServices;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.json.JSONException;
import org.json.JSONObject;

/** Was bei Ankunft, Abfahrt, Start und Stopp passiert. Alle Auslöser laufen hier zusammen. */
final class Logic {
    static final String TMP = "tmp";
    static final int LOITER_MS = 90_000;
    private Logic() { }

    static boolean has(Context c, String perm) { return c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED; }
    static boolean canTrack(Context c) { return has(c, Manifest.permission.ACCESS_FINE_LOCATION); }
    static boolean canBackground(Context c) { return canTrack(c) && has(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION); }

    // ---------- Zeiterfassung ----------
    static synchronized void startEntry(Context c, long placeId, long t, String src, String note) {
        Store s = Store.get(c);
        if (s.openEntry() != null) return;
        try {
            s.save("entries", new JSONObject().put("start", t).put("place_id", placeId).put("src", src).put("note", note == null ? "" : note));
        } catch (JSONException e) { throw new RuntimeException(e); }
    }
    static synchronized void stopEntry(Context c, long t) {
        Store s = Store.get(c); JSONObject e = s.openEntry();
        if (e == null) return;
        s.getWritableDatabase().execSQL("UPDATE entries SET stop=" + Math.max(t, e.optLong("start")) + " WHERE id=" + e.optLong("id"));
    }

    // ---------- Orte ----------
    static synchronized void enter(Context c, long placeId, long t) {
        Store s = Store.get(c); JSONObject p = s.place(placeId);
        if (p == null) return;
        endTrip(c, placeId, t);
        if (String.valueOf(placeId).equals(s.kv("at", ""))) return;
        s.put("at", "" + placeId);
        dropTmp(c);
        s.log("Ankunft: " + p.optString("name"));
        if (!s.on("geoOn") || p.optInt("auto_time") != 1 || s.openEntry() != null) return;
        // Kurz weg und wieder zurück: den letzten Eintrag weiterlaufen lassen
        long gap = s.num("mergeMin", 10) * 60_000L;
        JSONObject last = s.one("SELECT * FROM entries ORDER BY start DESC LIMIT 1");
        if (last != null && last.optLong("place_id") == placeId && "auto".equals(last.optString("src")) && t - last.optLong("stop") < gap) {
            s.getWritableDatabase().execSQL("UPDATE entries SET stop=NULL WHERE id=" + last.optLong("id"));
        } else startEntry(c, placeId, t, "auto", "");
        note(c, 3, "Arbeitszeit läuft", p.optString("name"), null);
    }

    static synchronized void exit(Context c, long placeId, long t) {
        Store s = Store.get(c); JSONObject p = s.place(placeId);
        if (p == null) return;
        s.put("at", "");
        s.log("Verlassen: " + p.optString("name"));
        JSONObject e = s.openEntry();
        if (s.on("geoOn") && e != null && "auto".equals(e.optString("src")) && e.optLong("place_id") == placeId) {
            stopEntry(c, t);
            note(c, 3, "Arbeitszeit gestoppt", p.optString("name"), null);
        }
        if (s.on("geoOn") && s.on("trackOn") && p.optInt("auto_track") == 1) startTrip(c, placeId, t, "auto");
    }

    // ---------- Fahrten ----------
    static synchronized boolean startTrip(Context c, long fromId, long t, String src) {
        Store s = Store.get(c);
        if (s.openTrip() != null) return true;
        if (!canTrack(c)) { s.log("Aufzeichnung nicht möglich: Standortberechtigung fehlt"); return false; }
        try {
            long id = s.save("trips", new JSONObject().put("start", t).put("from_id", fromId).put("src", src).put("mode", "").put("note", ""));
            // Android meldet das Verlassen verzögert: der Weg beginnt darum beim Ort selbst
            JSONObject p = s.place(fromId);
            if (p != null) s.point(id, t, p.optDouble("lat"), p.optDouble("lon"));
            s.put("at", "");
            dropTmp(c);
            c.startForegroundService(new Intent(c, TrackService.class));
            s.log("Aufzeichnung gestartet");
            return true;
        } catch (JSONException e) { throw new RuntimeException(e);
        } catch (RuntimeException e) {
            JSONObject o = s.openTrip(); if (o != null) s.delete("trips", o.optLong("id"));
            s.log("Start der Aufzeichnung blockiert: " + e.getClass().getSimpleName());
            note(c, 4, "Aufzeichnung konnte nicht starten", "App öffnen und Berechtigungen prüfen", null);
            return false;
        }
    }

    static synchronized void endTrip(Context c, long toId, long t) {
        Store s = Store.get(c); JSONObject o = s.openTrip();
        if (o == null) return;
        long id = o.optLong("id"), start = o.optLong("start");
        double m = o.optDouble("meters", 0), max = o.optDouble("max_kmh", 0);
        t = Math.max(t, start);
        c.stopService(new Intent(c, TrackService.class));
        if ("auto".equals(o.optString("src")) && m < 400 && (toId == o.optLong("from_id") || toId <= 0)) {
            s.delete("trips", id); s.log("Kurzes Signalrauschen verworfen"); return;
        }
        String mode = TripLogic.guessMode(m, t - start, max);
        s.getWritableDatabase().execSQL("UPDATE trips SET stop=" + t + ",to_id=" + toId + ",mode='" + mode + "' WHERE id=" + id);
        s.log("Aufzeichnung beendet");
        note(c, 4, String.format(Locale.ROOT, "Fahrt: %.1f km, %d Min.", m / 1000, (t - start) / 60000),
                mode.isEmpty() ? "Womit warst du unterwegs?" : "Gespeichert", mode.isEmpty() ? id : null);
    }

    /** Stillstand an einem unbekannten Ort: Fahrt beenden und die Weiterfahrt mit einem temporären Zaun abfangen. */
    static synchronized void idle(Context c, double lat, double lon, long t) {
        endTrip(c, 0, t);
        Store s = Store.get(c);
        if (!s.on("geoOn") || !s.on("trackOn") || !canBackground(c)) return;
        s.put("tmp", lat + "," + lon);
        addFences(c, Collections.singletonList(fence(TMP, lat, lon, 150)));
    }
    private static void dropTmp(Context c) {
        Store s = Store.get(c);
        if (s.kv("tmp", "").isEmpty()) return;
        s.put("tmp", "");
        LocationServices.getGeofencingClient(c).removeGeofences(Collections.singletonList(TMP));
    }

    // ---------- Geofences ----------
    private static Geofence fence(String id, double lat, double lon, double r) {
        return new Geofence.Builder().setRequestId(id).setCircularRegion(lat, lon, (float) r)
                .setExpirationDuration(Geofence.NEVER_EXPIRE).setLoiteringDelay(LOITER_MS).setNotificationResponsiveness(0)
                .setTransitionTypes(Geofence.GEOFENCE_TRANSITION_DWELL | Geofence.GEOFENCE_TRANSITION_EXIT).build();
    }
    private static PendingIntent fenceIntent(Context c) {
        return PendingIntent.getBroadcast(c, 1, new Intent(c, GeoReceiver.class).setAction("GEO"),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
    }
    static void syncFences(Context ctx) {
        Context c = ctx.getApplicationContext(); Store s = Store.get(c);
        GeofencingClient g = LocationServices.getGeofencingClient(c);
        g.removeGeofences(fenceIntent(c)).addOnCompleteListener(x -> {
            if (!s.on("geoOn")) { s.put("fences", "0"); return; }
            if (!canBackground(c)) { s.put("fences", "fehlt"); return; }
            List<Geofence> l = new ArrayList<>();
            for (TripLogic.Place p : s.placeList()) l.add(fence("" + p.id, p.lat, p.lon, p.radius));
            String[] tmp = s.kv("tmp", "").split(",");
            if (tmp.length == 2) l.add(fence(TMP, Double.parseDouble(tmp[0]), Double.parseDouble(tmp[1]), 150));
            if (!l.isEmpty()) addFences(c, l); else s.put("fences", "0");
        });
    }
    private static void addFences(Context c, List<Geofence> l) {
        Store s = Store.get(c);
        try {
            LocationServices.getGeofencingClient(c)
                    .addGeofences(new GeofencingRequest.Builder().setInitialTrigger(0).addGeofences(l).build(), fenceIntent(c))
                    .addOnSuccessListener(v -> s.put("fences", "ok"))
                    .addOnFailureListener(e -> { s.put("fences", "fehler"); s.log("Geofencing nicht verfügbar: " + e.getMessage()); });
        } catch (SecurityException e) { s.put("fences", "fehlt"); }
    }

    // ---------- Benachrichtigungen ----------
    static void channels(Context c) {
        NotificationManager n = c.getSystemService(NotificationManager.class);
        n.createNotificationChannel(new NotificationChannel("track", "Laufende Aufzeichnung", NotificationManager.IMPORTANCE_LOW));
        n.createNotificationChannel(new NotificationChannel("info", "Zeiten und Fahrten", NotificationManager.IMPORTANCE_DEFAULT));
    }
    static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 2, new Intent(c, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }
    static void note(Context c, int id, String title, String text, Long askTrip) {
        channels(c);
        Notification.Builder b = new Notification.Builder(c, "info").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(title).setContentText(text).setContentIntent(open(c)).setAutoCancel(true);
        if (askTrip != null) {
            String[][] m = {{"auto", "Auto"}, {"zug", "Zug"}, {"velo", "Velo"}};
            for (int i = 0; i < m.length; i++) {
                Intent in = new Intent(c, GeoReceiver.class).setAction("MODE").putExtra("trip", (long) askTrip).putExtra("mode", m[i][0]);
                PendingIntent pi = PendingIntent.getBroadcast(c, 10 + i, in, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
                b.addAction(new Notification.Action.Builder(null, m[i][1], pi).build());
            }
        }
        c.getSystemService(NotificationManager.class).notify(id, b.build());
    }
}
