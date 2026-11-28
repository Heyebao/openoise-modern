package org.openoise.modern;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Application-private, single-writer session database.
 *
 * <p>{@link #prepare} runs under the service's producer lock and creates detached snapshots. Reads
 * and {@link #write} run on {@link #io}, preserving checkpoint order and keeping disk work off the
 * real-time audio thread. Primary keys make repeated bucket and event snapshots idempotent.
 */
final class SessionStore extends SQLiteOpenHelper {
    private static SessionStore instance;
    final ExecutorService io = Executors.newSingleThreadExecutor();
    private boolean recovered;

    static synchronized SessionStore get(Context context) {
        if (instance == null) instance = new SessionStore(context.getApplicationContext());
        return instance;
    }

    private SessionStore(Context context) {
        super(context, "monitor-sessions.db", null, 1);
        setWriteAheadLoggingEnabled(true);
    }

    @Override public void onConfigure(SQLiteDatabase db) { db.setForeignKeyConstraintsEnabled(true); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE sessions(id TEXT PRIMARY KEY, started INTEGER, ended INTEGER, latest INTEGER," +
            " interrupted INTEGER, status TEXT, measured INTEGER, over INTEGER, count INTEGER, max REAL, min REAL," +
            " maxAt INTEGER, lastEvent INTEGER, leq REAL, warning REAL, alarm REAL, offset REAL, calibrated INTEGER, source TEXT)");
        db.execSQL("CREATE TABLE points(session TEXT REFERENCES sessions(id) ON DELETE CASCADE, second INTEGER," +
            " time INTEGER, end INTEGER, energy REAL, frames INTEGER, peak REAL, peakAt INTEGER, PRIMARY KEY(session, second))");
        db.execSQL("CREATE TABLE events(session TEXT REFERENCES sessions(id) ON DELETE CASCADE, time INTEGER," +
            " duration INTEGER, peak REAL, severity INTEGER, PRIMARY KEY(session, time))");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        throw new IllegalStateException("Missing database migration");
    }

    private SQLiteDatabase database() {
        SQLiteDatabase db = getWritableDatabase();
        if (!recovered) {
            // An open row survived without a final commit. Preserve its committed watermark, not restart time.
            db.execSQL("UPDATE sessions SET ended = latest, interrupted = 1, status = 'ended' WHERE ended = 0");
            db.execSQL("DELETE FROM sessions WHERE measured = 0 AND status = 'ended'");
            recovered = true;
        }
        return db;
    }

    record Save(String id, long ended, ContentValues summary, List<ContentValues> points, List<ContentValues> events) {}

    // Capture and detach pending rows on the producer thread before handing disk work to the I/O executor.
    // Current/open rows are copied again by later checkpoints. A Save is durable only after write() commits;
    // enqueueing it, or clearing these producer lists, is not a user-visible save acknowledgement.
    static Save prepare(Measurement m, long ended, boolean interrupted) {
        ContentValues summary = new ContentValues();
        summary.put("id", m.id);
        summary.put("started", m.started);
        summary.put("ended", ended);
        summary.put("latest", m.lastEnd);
        summary.put("interrupted", interrupted);
        summary.put("status", ended == 0 ? "active" : "ended");
        summary.put("measured", Measurement.millis(m.frames));
        summary.put("over", Measurement.millis(m.overFrames));
        LimitDetector.Event open = m.detector.openEvent();
        summary.put("count", m.eventCount + (open == null ? 0 : 1));
        summary.put("lastEvent", open == null ? m.lastEvent : open.time());
        summary.put("maxAt", m.maxAt);
        summary.put("warning", m.options.warning());
        summary.put("alarm", m.options.alarm());
        summary.put("offset", m.options.offset());
        summary.put("calibrated", m.options.calibrated());
        summary.put("source", m.source);
        if (m.frames > 0) {
            summary.put("max", m.max);
            summary.put("min", m.min);
            summary.put("leq", AcousticWindow.level(m.energy / m.frames));
        }
        List<ContentValues> points = new ArrayList<>();
        for (Measurement.Bucket bucket : m.pendingBuckets) points.add(point(m.id, bucket));
        if (m.bucket != null) points.add(point(m.id, m.bucket));
        List<ContentValues> events = new ArrayList<>();
        for (LimitDetector.Event event : m.pendingEvents) events.add(event(m.id, event));
        if (open != null) events.add(event(m.id, open));
        m.pendingBuckets.clear();
        m.pendingEvents.clear();
        return new Save(m.id, ended, summary, points, events);
    }

    private static ContentValues point(String id, Measurement.Bucket b) {
        ContentValues row = new ContentValues();
        row.put("session", id);
        row.put("second", b.second);
        row.put("time", b.time);
        row.put("end", b.end);
        row.put("peak", b.peak);
        row.put("peakAt", b.peakAt);
        row.put("energy", b.energy);
        row.put("frames", b.frames);
        return row;
    }

    private static ContentValues event(String id, LimitDetector.Event e) {
        ContentValues row = new ContentValues();
        row.put("session", id);
        row.put("time", e.time());
        row.put("duration", e.duration());
        row.put("peak", e.peak());
        row.put("severity", e.severity());
        return row;
    }

    void write(Save save) {
        SQLiteDatabase db = database();
        db.beginTransaction();
        try {
            if (save.ended() > 0 && save.summary().getAsLong("measured") == 0) {
                db.delete("sessions", "id = ?", new String[]{save.id()});
            } else {
                if (db.update("sessions", save.summary(), "id = ?", new String[]{save.id()}) == 0) {
                    db.insertOrThrow("sessions", null, save.summary());
                }
                for (ContentValues row : save.points()) db.replaceOrThrow("points", null, row);
                for (ContentValues row : save.events()) db.replaceOrThrow("events", null, row);
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    JSArray sessions() {
        JSArray sessions = new JSArray();
        try (Cursor rows = database().rawQuery("SELECT * FROM sessions WHERE ended > 0 ORDER BY started DESC", null)) {
            while (rows.moveToNext()) {
                JSObject data = new JSObject();
                data.put("id", rows.getString(0)).put("started", rows.getLong(1)).put("ended", rows.getLong(2))
                    .put("interrupted", rows.getInt(4) != 0).put("measured", rows.getLong(6)).put("over", rows.getLong(7))
                    .put("count", rows.getLong(8)).put("max", number(rows, 9)).put("min", number(rows, 10))
                    .put("maxAt", rows.getLong(11)).put("lastEvent", rows.getLong(12)).put("leq", number(rows, 13))
                    .put("warning", rows.getDouble(14)).put("alarm", rows.getDouble(15)).put("offset", rows.getDouble(16))
                    .put("calibrated", rows.getInt(17) != 0).put("source", rows.getString(18)).put("windowMs", AcousticWindow.MILLIS);
                sessions.put(data);
            }
        }
        return sessions;
    }

    JSObject detail(String id, boolean full) {
        SQLiteDatabase db = database();
        JSArray events = new JSArray();
        try (Cursor rows = db.rawQuery("SELECT time,duration,peak,severity FROM events WHERE session=? ORDER BY time", new String[]{id})) {
            while (rows.moveToNext()) events.put(new JSObject().put("time", rows.getLong(0)).put("duration", rows.getLong(1))
                .put("peak", rows.getDouble(2)).put("severity", rows.getInt(3)));
        }
        long from = 0, to = 0;
        try (Cursor span = db.rawQuery("SELECT MIN(time),MAX(end) FROM points WHERE session=?", new String[]{id})) {
            if (span.moveToFirst()) { from = span.getLong(0); to = span.getLong(1); }
        }
        JSArray points = points(id, from, to, full ? 1 : Math.max(1, (to - from + 599_999) / 600_000));
        return new JSObject().put("points", points).put("events", events);
    }

    JSArray points(String id, long from, long to, long secondsPerBucket) {
        JSArray points = new JSArray();
        Measurement.Bucket bucket = null;
        try (Cursor rows = database().rawQuery("SELECT second,time,end,energy,frames,peak,peakAt FROM points " +
            "WHERE session=? AND second BETWEEN ? AND ? ORDER BY second",
            new String[]{id, Long.toString(Math.max(0, from / 1000 - 1)), Long.toString(to / 1000)})) {
            while (rows.moveToNext()) {
                long time = rows.getLong(1);
                long end = rows.getLong(2);
                if (end < from || time > to) continue;
                long slot = rows.getLong(0) / secondsPerBucket;
                if (bucket == null || bucket.second != slot || time - bucket.end > 1300) {
                    if (bucket != null) points.put(curvePoint(bucket.time, bucket.end, bucket.energy, bucket.frames, bucket.peak, bucket.peakAt));
                    bucket = new Measurement.Bucket(slot);
                    bucket.time = Math.max(time, from);
                }
                bucket.end = Math.min(end, to);
                bucket.energy += rows.getDouble(3);
                bucket.frames += rows.getInt(4);
                if (rows.getDouble(5) > bucket.peak) {
                    bucket.peak = rows.getDouble(5);
                    bucket.peakAt = rows.getLong(6);
                }
            }
        }
        if (bucket != null) points.put(curvePoint(bucket.time, bucket.end, bucket.energy, bucket.frames, bucket.peak, bucket.peakAt));
        return points;
    }

    void remove(String id) { database().delete("sessions", "id = ? AND ended > 0", new String[]{id}); }

    static JSObject curvePoint(long time, long end, double energy, long frames, double peak, long peakAt) {
        return new JSObject().put("time", time).put("end", end).put("peak", peak).put("peakAt", peakAt)
            .put("leq", Measurement.finite(AcousticWindow.level(energy / frames)));
    }

    private static Object number(Cursor rows, int column) {
        return rows.isNull(column) ? org.json.JSONObject.NULL : rows.getDouble(column);
    }
}
