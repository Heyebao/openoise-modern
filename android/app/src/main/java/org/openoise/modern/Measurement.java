package org.openoise.modern;

import com.getcapacitor.JSObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONObject;

/**
 * Mutable state for one measurement session; access is serialized by {@link NoiseMonitorService}.
 *
 * <p>Only finite levels contribute to acoustic statistics. Pending rows remain queued until their
 * exact snapshot commits. Current buckets and open events are copied repeatedly so idempotent writes
 * can refresh their duration and peak without duplicating completed history.
 */
final class Measurement {
    static final class Bucket {
        final long second;
        long time, end, peakAt;
        double energy, peak = Double.NEGATIVE_INFINITY;
        int frames;

        Bucket(long second) { this.second = second; }

        void add(long start, long finish, double power, double level) {
            if (frames == 0) time = start;
            end = finish;
            energy += power;
            frames++;
            if (level > peak) {
                peak = level;
                peakAt = start;
            }
        }
    }

    /** Exact snapshot of completed rows; newer rows are deliberately excluded from acknowledgement. */
    record Pending(List<Bucket> buckets, List<LimitDetector.Event> events) {
        Pending {
            buckets = new ArrayList<>(buckets);
            events = new ArrayList<>(events);
        }
    }

    final String id = UUID.randomUUID().toString();
    final long started;
    final MonitorOptions options;
    final LimitDetector detector;
    final List<Bucket> pendingBuckets = new ArrayList<>();
    final List<LimitDetector.Event> pendingEvents = new ArrayList<>();
    private final double[] rolling = new double[4];
    long lastEnd, frames, overFrames, maxAt, lastEvent, eventCount;
    double min = Double.POSITIVE_INFINITY, max = Double.NEGATIVE_INFINITY, energy;
    private Double current;
    private int rollingIndex, rollingCount;
    Bucket bucket;
    String source = "";
    int route = -1, routeType = -1, audioSource = -1;

    Measurement(long started, MonitorOptions options) {
        this.started = started;
        this.lastEnd = started;
        this.options = options;
        detector = new LimitDetector(options.warning(), options.alarm(), options.delay(), options.hold(), options.hysteresis(), options.release());
    }

    boolean add(long time, long end, double power) {
        double level = AcousticWindow.level(power);
        if (!Double.isFinite(level)) return false;
        lastEnd = end;
        frames++;
        energy += power;
        if (level >= options.alarm()) overFrames++;
        min = Math.min(min, level);
        if (level > max) {
            max = level;
            maxAt = time;
        }
        rolling[rollingIndex] = power;
        rollingIndex = (rollingIndex + 1) % rolling.length;
        rollingCount = Math.min(rolling.length, rollingCount + 1);
        double sum = 0;
        for (int i = 0; i < rollingCount; i++) sum += rolling[i];
        current = AcousticWindow.level(sum / rollingCount);
        long second = time / 1000;
        if (bucket == null || bucket.second != second) {
            if (bucket != null) pendingBuckets.add(bucket);
            bucket = new Bucket(second);
        }
        bucket.add(time, end, power, level);
        LimitDetector.Step step = detector.add(time, end, level);
        accept(step.finished());
        return step.raisedAlarm();
    }

    /** Ends an invalid-input segment without cancelling an already-triggered visual hold. */
    void gap() {
        accept(detector.invalidate());
        clearInput();
    }

    /** Ends an explicit pause/stop/reset segment and clears its held visual state. */
    void interrupt() {
        accept(detector.interrupt());
        clearInput();
    }

    private void clearInput() {
        current = null;
        rollingCount = rollingIndex = 0;
    }

    Pending pending() { return new Pending(pendingBuckets, pendingEvents); }

    void acknowledge(Pending committed) {
        removeIdentity(pendingBuckets, committed.buckets());
        removeIdentity(pendingEvents, committed.events());
    }

    private static <T> void removeIdentity(List<T> pending, List<T> committed) {
        pending.removeIf(item -> {
            for (T value : committed) if (item == value) return true;
            return false;
        });
    }

    int visual(String status, long now) {
        return status.equals("running") || status.equals("muted") ? detector.visual(now) : 0;
    }

    static boolean inputChanged(int previousRoute, int currentRoute, int previousType, int currentType,
                                int previousSource, int currentSource) {
        return (previousRoute != -1 && previousRoute != currentRoute)
            || (previousType != -1 && previousType != currentType)
            || (previousSource != -1 && previousSource != currentSource);
    }

    static boolean windowInside(long sessionStart, long start, long end) {
        return start >= sessionStart && end > start;
    }

    private void accept(LimitDetector.Event event) {
        if (event == null) return;
        pendingEvents.add(event);
        eventCount++;
        lastEvent = event.time();
    }

    JSObject state(String status, String error, long now) {
        LimitDetector.Event open = detector.openEvent();
        JSObject data = new JSObject();
        data.put("status", status).put("message", error).put("source", source);
        data.put("current", status.equals("running") && current != null ? current : JSONObject.NULL);
        data.put("severity", visual(status, now));
        return data.put("started", started).put("measured", millis(frames)).put("over", millis(overFrames))
            .put("count", eventCount + (open != null ? 1 : 0)).put("maxAt", maxAt)
            .put("lastEvent", open == null ? lastEvent : open.time())
            .put("max", finite(max)).put("min", finite(min)).put("leq", finite(AcousticWindow.level(energy / frames)))
            .put("warning", options.warning()).put("alarm", options.alarm()).put("offset", options.offset())
            .put("calibrated", options.calibrated());
    }

    static long millis(long frames) { return Math.round(frames * AcousticWindow.MILLIS); }
    static Object finite(double number) { return Double.isFinite(number) ? number : JSONObject.NULL; }
}
