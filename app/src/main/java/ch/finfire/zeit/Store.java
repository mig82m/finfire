package ch.finfire.zeit;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Lokale SQLite-Datenbank. */
class Store extends SQLiteOpenHelper {
    static final String[] TABLES = {"places", "entries", "trips", "points", "kv"};
    private static Store inst;

    static synchronized Store get(Context c) {
        if (inst == null) inst = new Store(c.getApplicationContext());
        return inst;
    }
    private Store(Context c) { super(c, "zeit.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase d) {
        d.execSQL("CREATE TABLE places(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT,lat REAL,lon REAL,radius REAL,kind TEXT,auto_time INTEGER,auto_track INTEGER)");
        d.execSQL("CREATE TABLE entries(id INTEGER PRIMARY KEY AUTOINCREMENT,start INTEGER,stop INTEGER,pause INTEGER DEFAULT 0,place_id INTEGER,note TEXT,src TEXT)");
        d.execSQL("CREATE TABLE trips(id INTEGER PRIMARY KEY AUTOINCREMENT,start INTEGER,stop INTEGER,from_id INTEGER,to_id INTEGER,meters REAL DEFAULT 0,max_kmh REAL DEFAULT 0,mode TEXT,note TEXT,src TEXT)");
        d.execSQL("CREATE TABLE points(trip_id INTEGER,t INTEGER,lat REAL,lon REAL)");
        d.execSQL("CREATE INDEX pt ON points(trip_id,t)");
        d.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY,v TEXT)");
        d.execSQL("CREATE TABLE log(t INTEGER,msg TEXT)");
    }
    @Override public void onUpgrade(SQLiteDatabase d, int a, int b) { }

    JSONArray rows(String sql, Object... args) {
        String[] s = new String[args.length];
        for (int i = 0; i < args.length; i++) s[i] = String.valueOf(args[i]);
        JSONArray out = new JSONArray();
        try (Cursor c = getReadableDatabase().rawQuery(sql, s)) {
            while (c.moveToNext()) {
                JSONObject o = new JSONObject();
                for (int i = 0; i < c.getColumnCount(); i++) {
                    Object v;
                    switch (c.getType(i)) {
                        case Cursor.FIELD_TYPE_INTEGER: v = c.getLong(i); break;
                        case Cursor.FIELD_TYPE_FLOAT: v = c.getDouble(i); break;
                        case Cursor.FIELD_TYPE_STRING: v = c.getString(i); break;
                        default: v = JSONObject.NULL;
                    }
                    o.put(c.getColumnName(i), v);
                }
                out.put(o);
            }
        } catch (JSONException e) { throw new RuntimeException(e); }
        return out;
    }
    JSONObject one(String sql, Object... args) { return rows(sql, args).optJSONObject(0); }

    static ContentValues values(JSONObject o) {
        ContentValues v = new ContentValues();
        for (Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next(); Object x = o.opt(k);
            if (x == null || x == JSONObject.NULL) v.putNull(k);
            else if (x instanceof Boolean) v.put(k, (Boolean) x ? 1 : 0);
            else if (x instanceof Integer || x instanceof Long) v.put(k, ((Number) x).longValue());
            else if (x instanceof Number) v.put(k, ((Number) x).doubleValue());
            else v.put(k, x.toString());
        }
        return v;
    }
    /** Fügt ein oder aktualisiert (wenn id vorhanden). */
    long save(String table, JSONObject o) {
        ContentValues v = values(o);
        long id = o.optLong("id", 0);
        v.remove("id");
        if (id > 0) { getWritableDatabase().update(table, v, "id=" + id, null); return id; }
        return getWritableDatabase().insertOrThrow(table, null, v);
    }
    void delete(String table, long id) {
        getWritableDatabase().delete(table, "id=" + id, null);
        if (table.equals("trips")) getWritableDatabase().delete("points", "trip_id=" + id, null);
    }
    void point(long trip, long t, double lat, double lon) {
        ContentValues v = new ContentValues();
        v.put("trip_id", trip); v.put("t", t); v.put("lat", lat); v.put("lon", lon);
        getWritableDatabase().insert("points", null, v);
    }

    String kv(String k, String def) {
        JSONObject o = one("SELECT v FROM kv WHERE k=?", k);
        return o == null || o.isNull("v") ? def : o.optString("v");
    }
    void put(String k, String val) {
        ContentValues v = new ContentValues(); v.put("k", k); v.put("v", val);
        getWritableDatabase().insertWithOnConflict("kv", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }
    boolean on(String k) { return "1".equals(kv(k, "1")); }
    int num(String k, int def) { try { return Integer.parseInt(kv(k, "" + def)); } catch (NumberFormatException e) { return def; } }

    void log(String msg) {
        ContentValues v = new ContentValues(); v.put("t", System.currentTimeMillis()); v.put("msg", msg);
        getWritableDatabase().insert("log", null, v);
        getWritableDatabase().execSQL("DELETE FROM log WHERE rowid NOT IN (SELECT rowid FROM log ORDER BY rowid DESC LIMIT 200)");
    }

    JSONObject place(long id) { return id <= 0 ? null : one("SELECT * FROM places WHERE id=" + id); }
    JSONObject openEntry() { return one("SELECT * FROM entries WHERE stop IS NULL ORDER BY start DESC LIMIT 1"); }
    JSONObject openTrip() { return one("SELECT * FROM trips WHERE stop IS NULL ORDER BY start DESC LIMIT 1"); }
    List<TripLogic.Place> placeList() {
        List<TripLogic.Place> l = new ArrayList<>();
        JSONArray a = rows("SELECT * FROM places");
        for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            l.add(new TripLogic.Place(o.optLong("id"), o.optDouble("lat"), o.optDouble("lon"), o.optDouble("radius")));
        }
        return l;
    }

    String backup() throws JSONException {
        JSONObject o = new JSONObject().put("format", "zeiterfassung-1");
        for (String t : TABLES) o.put(t, rows("SELECT * FROM " + t));
        return o.toString();
    }
    void restore(String json) throws JSONException {
        JSONObject o = new JSONObject(json);
        if (!"zeiterfassung-1".equals(o.optString("format"))) throw new JSONException("Keine Sicherung dieser App");
        SQLiteDatabase d = getWritableDatabase();
        d.beginTransaction();
        try {
            for (String t : TABLES) {
                d.delete(t, null, null);
                JSONArray a = o.getJSONArray(t);
                for (int i = 0; i < a.length(); i++) d.insertOrThrow(t, null, values(a.getJSONObject(i)));
            }
            d.setTransactionSuccessful();
        } finally { d.endTransaction(); }
    }
}
