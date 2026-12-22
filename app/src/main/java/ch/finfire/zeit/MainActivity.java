package ch.finfire.zeit;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.location.Address;
import android.location.Geocoder;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.provider.Settings;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebView;
import com.google.android.gms.location.LocationServices;
import com.google.android.gms.location.Priority;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

public class MainActivity extends Activity {
    private WebView web;
    private String pending = "";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Logic.channels(this);
        web = new WebView(this);
        web.setBackgroundColor(getColor(R.color.bg));
        web.getSettings().setJavaScriptEnabled(true);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new Bridge(), "Native");
        setContentView(web);
        web.loadUrl("file:///android_asset/index.html");
    }

    @Override protected void onResume() {
        super.onResume();
        if (!"ok".equals(Store.get(this).kv("fences", ""))) Logic.syncFences(this);
        js("window.refresh&&refresh()");
    }
    @Override public void onRequestPermissionsResult(int q, String[] p, int[] r) {
        super.onRequestPermissionsResult(q, p, r);
        Logic.syncFences(this);
        js("refresh()");
    }
    @Override public void onBackPressed() {
        web.evaluateJavascript("window.back?back():false", v -> { if (!"true".equals(v)) moveTaskToBack(true); });
    }
    private void js(String code) { runOnUiThread(() -> web.evaluateJavascript(code, null)); }
    private void toast(String m) { js("toast(" + JSONObject.quote(m) + ")"); }

    @Override protected void onActivityResult(int q, int res, Intent d) {
        super.onActivityResult(q, res, d);
        if (res != RESULT_OK || d == null || d.getData() == null) return;
        Uri u = d.getData();
        try {
            if (q == 1) {
                try (OutputStream o = getContentResolver().openOutputStream(u, "wt")) { o.write(pending.getBytes(StandardCharsets.UTF_8)); }
                toast("Datei gespeichert");
            } else if (q == 2) {
                ByteArrayOutputStream o = new ByteArrayOutputStream();
                try (InputStream in = getContentResolver().openInputStream(u)) { byte[] buf = new byte[8192]; int n; while ((n = in.read(buf)) > 0) o.write(buf, 0, n); }
                Store.get(this).restore(new String(o.toByteArray(), StandardCharsets.UTF_8));
                Logic.syncFences(this); js("refresh()"); toast("Sicherung eingelesen");
            }
        } catch (Exception e) { toast("Fehlgeschlagen: " + e.getMessage()); }
    }

    private boolean gpsOn() { return getSystemService(LocationManager.class).isLocationEnabled(); }

    class Bridge {
        /** Einziger Einstieg aus der Oberfläche. Rückgabe ist immer JSON. */
        @JavascriptInterface public String call(String fn, String arg) {
            try {
                Object o = run(fn, new JSONObject(arg));
                return o == null ? "null" : o.toString();
            } catch (Exception e) {
                Store.get(MainActivity.this).log("Fehler " + fn + ": " + e.getMessage());
                toast("Fehler: " + e.getMessage());
                return "null";
            }
        }

        private Object run(String fn, JSONObject a) throws JSONException {
            MainActivity c = MainActivity.this; Store s = Store.get(c); long now = System.currentTimeMillis();
            switch (fn) {
                case "state": return state(s);
                case "entries": return s.rows("SELECT * FROM entries WHERE start>=" + a.getLong("from") + " AND start<" + a.getLong("to") + " ORDER BY start DESC");
                case "trips": return s.rows("SELECT * FROM trips WHERE start>=" + a.getLong("from") + " AND start<" + a.getLong("to") + " ORDER BY start DESC");
                case "points": return s.rows("SELECT t,lat,lon FROM points WHERE trip_id=" + a.getLong("id") + " ORDER BY t");
                case "startEntry": Logic.startEntry(c, a.optLong("place_id", 0), now, "manuell", a.optString("note")); return true;
                case "stopEntry": Logic.stopEntry(c, now); return true;
                case "startTrip": {
                    String at = s.kv("at", "");
                    return Logic.startTrip(c, at.isEmpty() ? 0 : Long.parseLong(at), now, "manuell");
                }
                case "stopTrip": Logic.endTrip(c, 0, now); return true;
                case "saveEntry": return s.save("entries", a);
                case "saveTrip": return s.save("trips", a);
                case "savePlace": { long id = s.save("places", a); Logic.syncFences(c); return id; }
                case "delEntry": s.delete("entries", a.getLong("id")); return true;
                case "delTrip": {
                    JSONObject o = s.openTrip();
                    if (o != null && o.optLong("id") == a.getLong("id")) stopService(new Intent(c, TrackService.class));
                    s.delete("trips", a.getLong("id")); return true;
                }
                case "delPlace":
                    if (s.kv("at", "").equals("" + a.getLong("id"))) s.put("at", "");
                    s.delete("places", a.getLong("id")); Logic.syncFences(c); return true;
                case "set":
                    s.put(a.getString("k"), a.getString("v"));
                    if (a.getString("k").equals("geoOn")) Logic.syncFences(c);
                    if (a.getString("k").equals("trackOn") && a.getString("v").equals("0")) Logic.endTrip(c, 0, now);
                    return true;
                case "perm": perm(a.getString("k")); return true;
                case "here": here(); return true;
                case "find": find(a.getString("q")); return true;
                case "export": save(a.getString("name"), a.getString("mime"), a.getString("text")); return true;
                case "backup": save("zeiterfassung-sicherung.json", "application/json", s.backup()); return true;
                case "restore":
                    startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 2); return true;
                default: throw new JSONException("unbekannt: " + fn);
            }
        }

        private JSONObject state(Store s) throws JSONException {
            JSONObject set = new JSONObject().put("geoOn", s.on("geoOn")).put("trackOn", s.on("trackOn"))
                    .put("idleMin", s.num("idleMin", 15)).put("mergeMin", s.num("mergeMin", 10));
            JSONObject perm = new JSONObject().put("fine", Logic.canTrack(MainActivity.this)).put("bg", Logic.canBackground(MainActivity.this))
                    .put("note", Build.VERSION.SDK_INT < 33 || Logic.has(MainActivity.this, Manifest.permission.POST_NOTIFICATIONS))
                    .put("battery", getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName()))
                    .put("gps", gpsOn());
            Object e = s.openEntry(), t = s.openTrip();
            return new JSONObject().put("settings", set).put("perm", perm).put("at", s.kv("at", "")).put("fences", s.kv("fences", ""))
                    .put("entry", e == null ? JSONObject.NULL : e).put("trip", t == null ? JSONObject.NULL : t)
                    .put("places", s.rows("SELECT * FROM places ORDER BY kind='home' DESC, name"))
                    .put("log", s.rows("SELECT * FROM log ORDER BY rowid DESC LIMIT 40"));
        }

        private void save(String name, String mime, String text) {
            pending = text;
            startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name), 1);
        }

        private void perm(String k) {
            runOnUiThread(() -> {
                switch (k) {
                    case "fine": requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 1); break;
                    case "bg": requestPermissions(new String[]{Manifest.permission.ACCESS_BACKGROUND_LOCATION}, 2); break;
                    case "note": if (Build.VERSION.SDK_INT >= 33) requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 3); break;
                    case "battery": startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)); break;
                    case "gps": startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)); break;
                    default: startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName())));
                }
            });
        }

        private void here() {
            if (!Logic.canTrack(MainActivity.this)) { toast("Standortberechtigung fehlt"); return; }
            try {
                LocationServices.getFusedLocationProviderClient(MainActivity.this).getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, null)
                        .addOnCompleteListener(t -> {
                            if (!t.isSuccessful() || t.getResult() == null) toast("Kein Standort erhalten");
                            else js("onPos(" + t.getResult().getLatitude() + "," + t.getResult().getLongitude() + ")");
                        });
            } catch (SecurityException e) { toast("Standortberechtigung fehlt"); }
        }

        private void find(String q) {
            new Thread(() -> {
                try {
                    List<Address> l = new Geocoder(MainActivity.this, Locale.GERMAN).getFromLocationName(q, 1);
                    if (l == null || l.isEmpty()) toast("Adresse nicht gefunden");
                    else js("onPos(" + l.get(0).getLatitude() + "," + l.get(0).getLongitude() + "," + JSONObject.quote(String.valueOf(l.get(0).getAddressLine(0))) + ")");
                } catch (Exception e) { toast("Adresssuche nicht verfügbar"); }
            }).start();
        }
    }
}
