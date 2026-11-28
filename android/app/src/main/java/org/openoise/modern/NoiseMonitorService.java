package org.openoise.modern;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.AutomaticGainControl;
import android.media.audiofx.NoiseSuppressor;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import androidx.core.app.NotificationCompat;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Owns the foreground microphone session and serializes Android callbacks with audio-window delivery.
 *
 * <p>One audio executor owns recorder acquisition and cleanup. {@link #generation} invalidates stale
 * capture tasks during pause, resume and stop. SQLite work runs on a separate single-writer executor:
 * scheduling a checkpoint is therefore not an acknowledgement that the transaction has committed.
 */
public class NoiseMonitorService extends Service {
    static final String START = "monitor.start", STOP = "monitor.stop", PAUSE = "monitor.pause", RESUME = "monitor.resume";
    private static final int SERVICE_NOTIFICATION = 801, ALERT_NOTIFICATION = 802;
    private static final String STATUS_CHANNEL = "monitor-status", ALERT_CHANNEL = "monitor-alerts";
    private static volatile NoiseMonitorService service;
    private static volatile boolean startPending;
    private static volatile JSObject last = idle("idle", "");
    private final ExecutorService audio = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Measurement.Bucket> curve = new ArrayDeque<>();
    private final Map<String, SessionStore.Save> retrySaves = new LinkedHashMap<>();
    private volatile int generation;
    private volatile AudioRecord recorder;
    private volatile CountDownLatch captureDone = new CountDownLatch(0);
    private Measurement measurement;
    private SessionStore store;
    private long anchorWall, anchorElapsed, lastSave, lastNotification, lastAlert = Long.MIN_VALUE / 2;
    private boolean closing, storageError;
    private String status = "idle", closingError = "";

    static void starting() { startPending = true; last = idle("starting", ""); }
    static void startFailed(String error) { startPending = false; last = idle("error", error); }
    static boolean active() { return startPending || (service != null && service.hasSession()); }
    private synchronized boolean hasSession() { return measurement != null; }

    static JSObject snapshot() {
        NoiseMonitorService instance = service;
        return instance == null ? last : instance.state();
    }

    static JSArray liveCurve(int seconds) {
        NoiseMonitorService instance = service;
        return instance == null ? new JSArray() : instance.curve(seconds);
    }

    static void reset() {
        NoiseMonitorService instance = service;
        if (instance != null) instance.split();
    }

    static boolean dispatch(String action) {
        NoiseMonitorService instance = service;
        if (instance == null) return false;
        instance.handleControl(action);
        return true;
    }

    @Override public void onCreate() {
        super.onCreate();
        anchorWall = System.currentTimeMillis();
        anchorElapsed = SystemClock.elapsedRealtime();
        store = SessionStore.get(this);
        service = this;
    }

    @Override public synchronized int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction())) {
            handleControl(intent.getAction());
            return START_NOT_STICKY;
        }
        if (closing) {
            startFailed("start");
            stopSelf(startId);
        } else if (measurement == null) {
            try {
                MonitorOptions options = MonitorOptions.from(new JSONObject(intent.getStringExtra("options")));
                measurement = new Measurement(now(), options);
                createChannels(options.chinese());
                status = "starting";
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(SERVICE_NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
                } else startForeground(SERVICE_NOTIFICATION, notification());
                startPending = false;
                startAudio();
            } catch (Exception error) {
                Log.w("NoiseMonitor", "Could not start foreground microphone service", error);
                finish("start", true);
            }
        }
        return START_NOT_STICKY;
    }

    private synchronized void handleControl(String action) {
        switch (action) {
            case STOP -> finish("", false);
            case PAUSE -> {
                if (measurement != null && !closing && !status.equals("paused")) {
                    stopAudio();
                    status = "paused";
                    measurement.interrupt();
                    checkpoint(0, false);
                    updateNotification();
                }
            }
            case RESUME -> {
                if (measurement != null && !closing && status.equals("paused")) startAudio();
            }
            default -> { }
        }
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public synchronized void onDestroy() {
        if (!closing && measurement != null) finish("", true);
        audio.shutdown();
        // Keep the global ownership guard until a final save has also finished. Otherwise a new capture
        // could start while the destroyed instance still owns audio or can overwrite its starting state.
        if (service == this && (!closing || measurement == null)) service = null;
        super.onDestroy();
    }

    // Wall-clock timestamps follow elapsedRealtime between anchors, so clock adjustments do not alter durations.
    private long now() { return anchorWall + SystemClock.elapsedRealtime() - anchorElapsed; }

    private synchronized JSObject state() {
        if (measurement == null || closing) return last;
        return measurement.state(status, storageError ? "storage" : "", now());
    }

    private synchronized void split() {
        if (measurement == null || closing || measurement.frames == 0) return;
        measurement.interrupt();
        checkpoint(now(), false);
        String source = measurement.source;
        int route = measurement.route;
        measurement = new Measurement(now(), measurement.options);
        measurement.source = source;
        measurement.route = route;
        curve.clear();
        lastSave = 0;
        lastAlert = Long.MIN_VALUE / 2;
    }

    private synchronized void finish(String error, boolean interrupted) {
        if (closing) return;
        closing = true;
        closingError = error;
        CountDownLatch stopped = stopAudio();
        startPending = false;
        if (measurement != null) {
            measurement.interrupt();
            status = "stopping";
            last = measurement.state(status, error, now());
            checkpoint(now(), interrupted, stopped);
            updateNotification();
        } else {
            last = idle(error.isEmpty() ? "idle" : "error", error);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void startAudio() {
        status = "starting";
        updateNotification();
        int revision = ++generation;
        MonitorOptions options = measurement.options;
        int previousRoute = measurement.route;
        CountDownLatch done = new CountDownLatch(1);
        captureDone = done;
        audio.execute(() -> capture(revision, options, previousRoute, done));
    }

    private CountDownLatch stopAudio() {
        // Invalidate first so a recorder that is still opening cannot join this capture generation.
        // The capture task releases the recorder, effects and WakeLock in its audio-thread finally block.
        generation++;
        CountDownLatch done = captureDone;
        AudioRecord active = recorder;
        if (active != null) {
            try { active.stop(); } catch (IllegalStateException ignored) { }
        }
        return done;
    }

    private void capture(int revision, MonitorOptions options, int previousRoute, CountDownLatch done) {
        AudioRecord input = null;
        AudioEffect[] effects = new AudioEffect[0];
        PowerManager.WakeLock cpu = null;
        try {
            if (generation != revision) return;
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO);
            AudioManager manager = getSystemService(AudioManager.class);
            boolean raw = "true".equals(manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
            AcousticWindow window = new AcousticWindow(AcousticWindow.SAMPLES, options.offset());
            short[] samples = new short[AcousticWindow.SAMPLES];
            cpu = getSystemService(PowerManager.class).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "openoise:monitor");
            cpu.acquire();
            int source = raw ? MediaRecorder.AudioSource.UNPROCESSED : MediaRecorder.AudioSource.VOICE_RECOGNITION;
            input = openRecorder(source, manager);
            if (input == null && raw) {
                raw = false;
                input = openRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, manager);
            }
            if (input == null) throw new IllegalStateException("AudioRecord unavailable");
            effects = disableEffects(input.getAudioSessionId());
            synchronized (this) {
                if (generation != revision) return;
                input.startRecording();
                if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("Microphone not recording");
                recorder = input;
            }
            long frameOffset = 0;
            long segmentStart = now();
            int route = previousRoute, frame = 0, zeroFrames = 0;
            boolean silenced = false;
            while (generation == revision) {
                int filled = 0;
                while (filled < samples.length && generation == revision) {
                    int amount = input.read(samples, filled, samples.length - filled, AudioRecord.READ_BLOCKING);
                    if (amount <= 0) throw new IllegalStateException("Microphone read failed: " + amount);
                    filled += amount;
                }
                if (generation != revision) break;
                long frameStart = segmentStart + Measurement.millis(frameOffset);
                long frameEnd = segmentStart + Measurement.millis(++frameOffset);
                if (frame++ % 4 == 0) {
                    if (Build.VERSION.SDK_INT >= 29) {
                        AudioRecordingConfiguration configuration = input.getActiveRecordingConfiguration();
                        silenced = configuration != null && configuration.isClientSilenced();
                    }
                    AudioDeviceInfo device = input.getRoutedDevice();
                    if (device != null) {
                        if (Measurement.routeChanged(route, device.getId())) {
                            synchronized (this) { if (generation == revision) finish("route", true); }
                            break;
                        }
                        route = device.getId();
                        synchronized (this) {
                            if (generation != revision) break;
                            measurement.route = route;
                            measurement.source = (raw ? "unprocessed" : "voice-recognition") + "/" + routeType(device.getType());
                        }
                    }
                }
                double power = silenced ? 0 : window.energy(samples);
                zeroFrames = power == 0 ? zeroFrames + 1 : 0;
                onWindow(revision, frameStart, frameEnd, power, silenced || zeroFrames >= 5);
            }
        } catch (RuntimeException error) {
            synchronized (this) {
                if (generation == revision && !closing) {
                    Log.w("NoiseMonitor", "Microphone stopped", error);
                    finish("microphone", true);
                }
            }
        } finally {
            for (AudioEffect effect : effects) {
                if (effect == null) continue;
                try { effect.release(); } catch (RuntimeException ignored) { }
            }
            try {
                synchronized (this) {
                    if (recorder == input) recorder = null;
                    if (input != null) {
                        try { input.release(); } catch (RuntimeException ignored) { }
                    }
                }
                if (cpu != null && cpu.isHeld()) cpu.release();
            } finally {
                // Even initialization or cleanup failures must release the stop waiter.
                done.countDown();
            }
        }
    }

    private static AudioRecord openRecorder(int source, AudioManager manager) {
        int min = AudioRecord.getMinBufferSize(AcousticWindow.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) return null;
        AudioRecord record = new AudioRecord(source, AcousticWindow.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, Math.max(min * 2, AcousticWindow.SAMPLES * 8));
        try {
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                return null;
            }
            for (AudioDeviceInfo input : manager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (input.getType() == AudioDeviceInfo.TYPE_BUILTIN_MIC) {
                    record.setPreferredDevice(input);
                    break;
                }
            }
            return record;
        } catch (RuntimeException error) {
            // The caller cannot release a helper-local recorder when setup fails before assignment.
            try { record.release(); } catch (RuntimeException ignored) { }
            throw error;
        }
    }

    private static String routeType(int type) {
        return switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC -> "built-in";
            case AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "usb";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET -> "bluetooth";
            default -> "other";
        };
    }

    private static AudioEffect[] disableEffects(int session) {
        AudioEffect[] effects = new AudioEffect[3];
        try { if (AutomaticGainControl.isAvailable()) effects[0] = AutomaticGainControl.create(session); }
        catch (RuntimeException ignored) { }
        try { if (NoiseSuppressor.isAvailable()) effects[1] = NoiseSuppressor.create(session); }
        catch (RuntimeException ignored) { }
        try { if (AcousticEchoCanceler.isAvailable()) effects[2] = AcousticEchoCanceler.create(session); }
        catch (RuntimeException ignored) { }
        for (AudioEffect effect : effects) {
            if (effect == null) continue;
            try { if (effect.hasControl()) effect.setEnabled(false); } catch (RuntimeException ignored) { }
        }
        return effects;
    }

    private synchronized void onWindow(int revision, long start, long end, double power, boolean muted) {
        if (generation != revision || closing) return;
        if (power <= 0) {
            // Drop digital silence immediately, then report a muted microphone once silence persists.
            measurement.gap();
            if (muted && !status.equals("muted")) {
                status = "muted";
                checkpoint(0, false);
                updateNotification();
            }
            return;
        }
        status = "running";
        Measurement.Bucket previous = measurement.bucket;
        if (measurement.add(Math.max(start, measurement.started), end, power)) alert();
        if (previous != null && previous != measurement.bucket) {
            curve.addLast(previous);
            while (!curve.isEmpty() && curve.getFirst().end < end - 3_605_000) curve.removeFirst();
            while (curve.size() > 3605) curve.removeFirst();
        }
        if (now() - lastSave >= 5000) checkpoint(0, false);
        if (now() - lastNotification >= 2000) updateNotification();
    }

    private void checkpoint(long ended, boolean interrupted) { checkpoint(ended, interrupted, null); }

    private void checkpoint(long ended, boolean interrupted, CountDownLatch stopped) {
        // Snapshot under the service lock. A final stop waits briefly for audio cleanup on the I/O thread,
        // never the other way around: a blocked database cannot keep the microphone open.
        lastSave = now();
        SessionStore.Save save = SessionStore.prepare(measurement, ended, interrupted);
        store.io.execute(() -> {
            boolean releaseFailed = !awaitStopped(stopped);
            if (stopped != null) {
                synchronized (this) {
                    status = releaseFailed ? "error" : "saving";
                    last = measurement.state(status, releaseFailed ? "microphone" : closingError, now());
                }
                updateNotification();
            }
            List<SessionStore.Save> retries;
            synchronized (this) { retries = new ArrayList<>(retrySaves.values()); }
            for (SessionStore.Save retry : retries) {
                if (retry.id().equals(save.id())) {
                    // The new snapshot contains every unacknowledged row from this same session.
                    synchronized (this) { retrySaves.remove(retry.id()); }
                } else writeSave(retry);
            }
            writeSave(save);
            synchronized (this) {
                storageError = !retrySaves.isEmpty();
                if (stopped != null) {
                    if (storageError) last = idle("error", "storage");
                    else {
                        String error = releaseFailed ? "microphone" : closingError;
                        boolean empty = save.summary().getAsLong("measured") == 0;
                        if (error.isEmpty() && empty) last = idle("idle", "stopped");
                        else if (error.equals("route") && empty) last = idle("error", "route-empty");
                        else last = idle(error.isEmpty() ? "idle" : "error", error.isEmpty() ? "saved" : error);
                    }
                    if (service == this) service = null;
                    stopForeground(STOP_FOREGROUND_REMOVE);
                    stopSelf();
                }
            }
        });
    }

    private void writeSave(SessionStore.Save save) {
        try { store.write(save); }
        catch (RuntimeException first) {
            try { store.write(save); }
            catch (RuntimeException error) {
                Log.e("NoiseMonitor", "Session could not be written", error);
                synchronized (this) { retrySaves.put(save.id(), save); }
                return;
            }
        }
        synchronized (this) {
            retrySaves.remove(save.id());
            if (measurement != null && measurement.id.equals(save.id())) measurement.acknowledge(save.pending());
        }
    }

    private static boolean awaitStopped(CountDownLatch stopped) {
        if (stopped == null) return true;
        try { return stopped.await(1500, TimeUnit.MILLISECONDS); }
        catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private synchronized JSArray curve(int seconds) {
        JSArray points = new JSArray();
        if (measurement == null) return points;
        long end = now();
        long start = end - seconds * 1000L;
        long width = Math.max(1000, (seconds + 179) / 180 * 1000L);
        Map<Long, Measurement.Bucket> display = new LinkedHashMap<>();
        for (Measurement.Bucket bucket : curve) merge(display, bucket, start, width);
        if (measurement.bucket != null) merge(display, measurement.bucket, start, width);
        for (Measurement.Bucket b : display.values()) points.put(SessionStore.curvePoint(b.time, b.end, b.energy, b.frames, b.peak, b.peakAt));
        return points;
    }

    private static void merge(Map<Long, Measurement.Bucket> display, Measurement.Bucket source, long start, long width) {
        if (source.end < start) return;
        long slot = Math.max(0, (source.time - start) / width);
        Measurement.Bucket target = display.computeIfAbsent(slot, Measurement.Bucket::new);
        if (target.frames == 0) target.time = Math.max(start, source.time);
        target.end = source.end;
        target.frames += source.frames;
        target.energy += source.energy;
        if (source.peak > target.peak) {
            target.peak = source.peak;
            target.peakAt = source.peakAt;
        }
    }

    private void createChannels(boolean zh) {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel state = new NotificationChannel(STATUS_CHANNEL, zh ? "麦克风监测" : "Microphone monitoring", NotificationManager.IMPORTANCE_LOW);
        NotificationChannel alerts = new NotificationChannel(ALERT_CHANNEL, zh ? "音量超限" : "Noise limit events", NotificationManager.IMPORTANCE_DEFAULT);
        alerts.setSound(null, null);
        alerts.enableVibration(false);
        manager.createNotificationChannel(state);
        manager.createNotificationChannel(alerts);
    }

    private PendingIntent openApp() {
        Intent intent = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent command(String action, int request) {
        return PendingIntent.getService(this, request, new Intent(this, NoiseMonitorService.class).setAction(action), PendingIntent.FLAG_IMMUTABLE);
    }

    private Notification notification() {
        boolean zh = measurement.options.chinese();
        JSObject data = state();
        double level = data.optDouble("current", Double.NaN);
        String reading = Double.isFinite(level) ? String.format(Locale.ROOT, "%.1f dB(A)%s", level,
            measurement.options.calibrated() ? "" : zh ? " · 估算" : " · estimated") : switch (status) {
                case "paused" -> zh ? "已暂停" : "Paused";
                case "muted" -> zh ? "麦克风不可用" : "Microphone unavailable";
                case "stopping" -> zh ? "正在停采" : "Stopping microphone";
                case "saving" -> zh ? "已停采，正在保存" : "Microphone stopped · saving";
                default -> zh ? "等待音频" : "Waiting for audio";
            };
        boolean paused = status.equals("paused");
        return new NotificationCompat.Builder(this, STATUS_CHANNEL).setSmallIcon(R.drawable.ic_monitor_notification)
            .setContentTitle("OpeNoise Modern").setContentText(reading).setContentIntent(openApp()).setOngoing(true)
            .setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, paused ? (zh ? "继续" : "Resume") : (zh ? "暂停" : "Pause"), command(paused ? RESUME : PAUSE, paused ? 2 : 1))
            .addAction(0, zh ? "停止并保存" : "Stop & save", command(STOP, 3)).build();
    }

    private void updateNotification() {
        lastNotification = now();
        getSystemService(NotificationManager.class).notify(SERVICE_NOTIFICATION, notification());
    }

    private void alert() {
        MonitorOptions options = measurement.options;
        long time = now();
        if (time - lastAlert < options.cooldown()) return;
        lastAlert = time;
        if (options.vibrate()) {
            Vibrator vibrator = getSystemService(Vibrator.class);
            if (vibrator != null && vibrator.hasVibrator()) vibrator.vibrate(VibrationEffect.createOneShot(130, VibrationEffect.DEFAULT_AMPLITUDE));
        }
        if (options.notifications()) {
            getSystemService(NotificationManager.class).notify(ALERT_NOTIFICATION,
                new NotificationCompat.Builder(this, ALERT_CHANNEL).setSmallIcon(R.drawable.ic_monitor_notification)
                    .setContentTitle(options.chinese() ? "音量超限" : "Noise limit reached")
                    .setContentText(options.chinese() ? "请降低说话音量。" : "Lower your speaking volume.")
                    .setContentIntent(openApp()).setAutoCancel(true).build());
        }
    }

    private static JSObject idle(String status, String message) {
        return new JSObject().put("status", status).put("message", message).put("current", JSONObject.NULL)
            .put("severity", 0).put("started", 0).put("measured", 0).put("over", 0).put("count", 0)
            .put("max", JSONObject.NULL).put("min", JSONObject.NULL).put("leq", JSONObject.NULL).put("maxAt", 0).put("lastEvent", 0);
    }
}
