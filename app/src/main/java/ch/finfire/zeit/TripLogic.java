package ch.finfire.zeit;

import java.util.List;

/** Reine Erkennungslogik ohne Android-Abhängigkeit: Distanz, Ankunft, Stillstand. */
public class TripLogic {
    public static class Place {
        public final long id; public final double lat, lon, radius;
        public Place(long id, double lat, double lon, double radius) { this.id = id; this.lat = lat; this.lon = lon; this.radius = radius; }
    }
    public enum Kind { NONE, ARRIVED, IDLE }
    public static class Result {
        public Kind kind = Kind.NONE; public long placeId, time; public boolean savePoint;
    }

    static final long ARRIVE_MS = 60_000, NOT_LEFT_MS = 5 * 60_000;
    public double meters, maxKmh;
    boolean hasLast, left, hasAnchor;
    double lastLat, lastLon, ancLat, ancLon;
    long lastT, ancT, insideSince, insideId = -1;
    final long startPlace; final boolean auto;

    public TripLogic(long startPlace, boolean auto) { this.startPlace = startPlace; this.auto = auto; }

    /** Zustand nach einem Neustart des Dienstes wiederherstellen. */
    public void resume(double lat, double lon, long t, double meters, double maxKmh) {
        lastLat = ancLat = lat; lastLon = ancLon = lon; lastT = ancT = t;
        hasLast = hasAnchor = true; this.meters = meters; this.maxKmh = maxKmh;
        left = meters > 400;
    }

    public Result onFix(double lat, double lon, float acc, double speedKmh, long t, List<Place> places, long idleMs) {
        Result r = new Result();
        if (acc > 100) return r;
        // Weg
        if (!hasLast) { hasLast = true; lastLat = lat; lastLon = lon; lastT = t; r.savePoint = true; }
        else if (acc <= 60) {
            double d = dist(lastLat, lastLon, lat, lon);
            double kmh = d / Math.max(1, t - lastT) * 3600;
            if (d > Math.max(15, acc) && kmh < 350) {
                meters += d; lastLat = lat; lastLon = lon; lastT = t; r.savePoint = true;
                if (speedKmh > maxKmh && speedKmh < 350) maxKmh = speedKmh;
            }
        }
        // Ankunft an einem gespeicherten Ort
        Place in = null; boolean outsideStart = true;
        for (Place p : places) {
            double d = dist(lat, lon, p.lat, p.lon);
            if (p.id == startPlace && d < p.radius + 50) outsideStart = false;
            if (d <= p.radius && (in == null || d < dist(lat, lon, in.lat, in.lon))) in = p;
        }
        if (outsideStart) left = true;
        if (in == null) insideId = -1;
        else {
            if (insideId != in.id) { insideId = in.id; insideSince = t; }
            boolean still = in.id == startPlace && !left;
            long need = still ? NOT_LEFT_MS : ARRIVE_MS;
            if ((!still || auto) && t - insideSince >= need) {
                r.kind = Kind.ARRIVED; r.placeId = in.id; r.time = insideSince; return r;
            }
        }
        // Stillstand ausserhalb gespeicherter Orte
        if (!hasAnchor || dist(ancLat, ancLon, lat, lon) > 100 + acc / 2) {
            hasAnchor = true; ancLat = lat; ancLon = lon; ancT = t;
        } else if (in == null && idleMs > 0 && t - ancT >= idleMs) { r.kind = Kind.IDLE; r.time = ancT; }
        return r;
    }

    /** Nur eindeutige Fälle; Auto und Zug lassen sich über das Tempo nicht sicher unterscheiden. */
    public static String guessMode(double meters, long ms, double maxKmh) {
        double avg = ms > 0 ? meters / ms * 3600 : 0;
        if (maxKmh <= 0) return "";
        if (maxKmh < 16 && avg < 14) return "fuss";
        if (maxKmh < 38 && avg < 27) return "velo";
        return "";
    }

    public static double dist(double a, double b, double c, double d) {
        double x = Math.toRadians(c - a), y = Math.toRadians(d - b);
        double h = Math.pow(Math.sin(x / 2), 2) + Math.cos(Math.toRadians(a)) * Math.cos(Math.toRadians(c)) * Math.pow(Math.sin(y / 2), 2);
        return 12742000 * Math.asin(Math.sqrt(h));
    }
}
