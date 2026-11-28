package org.openoise.modern;

import android.Manifest;
import android.content.Intent;
import android.os.Build;
import android.view.Window;
import android.view.WindowManager;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import com.getcapacitor.JSObject;
import com.getcapacitor.PermissionState;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.annotation.Permission;
import com.getcapacitor.annotation.PermissionCallback;
import java.util.Locale;

@CapacitorPlugin(name = "NoiseMonitor", permissions = {
    @Permission(alias = "microphone", strings = { Manifest.permission.RECORD_AUDIO }),
    @Permission(alias = "notifications", strings = { Manifest.permission.POST_NOTIFICATIONS })
})
public class NoiseMonitorPlugin extends Plugin {
    @PluginMethod public void start(PluginCall call) {
        try { MonitorOptions.from(call.getData()); }
        catch (IllegalArgumentException error) { call.reject("Invalid monitor settings", "settings"); return; }
        if (resolveActive(call)) return;
        if (getPermissionState("microphone") != PermissionState.GRANTED) {
            requestPermissionForAlias("microphone", call, "microphoneResult");
        } else microphoneResult(call);
    }

    @PermissionCallback private void microphoneResult(PluginCall call) {
        if (getPermissionState("microphone") != PermissionState.GRANTED) { call.reject("Microphone permission denied", "permission"); return; }
        var preferences = getContext().getSharedPreferences("monitor-notifications", 0);
        if (Build.VERSION.SDK_INT >= 33 && getPermissionState("notifications") != PermissionState.GRANTED && !preferences.getBoolean("asked", false)) {
            preferences.edit().putBoolean("asked", true).apply();
            requestPermissionForAlias("notifications", call, "notificationsResult");
        } else notificationsResult(call);
    }

    @PermissionCallback private void notificationsResult(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            if (resolveActive(call)) return;
            NoiseMonitorService.starting();
            try {
                ContextCompat.startForegroundService(getContext(), intent(NoiseMonitorService.START).putExtra("options", call.getData().toString()));
                call.resolve();
            } catch (RuntimeException error) {
                NoiseMonitorService.startFailed("start");
                call.reject("Could not start microphone service", "start", error);
            }
        });
    }

    @PluginMethod public void state(PluginCall call) { call.resolve(NoiseMonitorService.snapshot()); }
    @PluginMethod public void pause(PluginCall call) { control(call, NoiseMonitorService.PAUSE); }
    @PluginMethod public void resume(PluginCall call) { control(call, NoiseMonitorService.RESUME); }
    @PluginMethod public void stop(PluginCall call) { control(call, NoiseMonitorService.STOP); }
    @PluginMethod public void reset(PluginCall call) { NoiseMonitorService.reset(); call.resolve(); }

    @PluginMethod public void liveCurve(PluginCall call) {
        int seconds = Math.max(10, Math.min(3600, call.getInt("seconds", 60)));
        call.resolve(new JSObject().put("points", NoiseMonitorService.liveCurve(seconds)));
    }

    @PluginMethod public void sessions(PluginCall call) {
        SessionStore store = SessionStore.get(getContext());
        store.io.execute(() -> {
            try { call.resolve(new JSObject().put("sessions", store.sessions())); }
            catch (RuntimeException error) { call.reject("Could not read history", error); }
        });
    }

    @PluginMethod public void detail(PluginCall call) { details(call, false); }
    @PluginMethod public void exportRows(PluginCall call) { details(call, true); }

    @PluginMethod public void sessionCurve(PluginCall call) {
        String id = call.getString("id");
        long from = call.getData().optLong("from", -1), to = call.getData().optLong("to", -1);
        if (id == null || from < 0 || to < from) { call.reject("Invalid curve range"); return; }
        SessionStore store = SessionStore.get(getContext());
        store.io.execute(() -> {
            try {
                long width = Math.max(1, (to - from + 599_999) / 600_000);
                call.resolve(new JSObject().put("points", store.points(id, from, to, width)));
            } catch (RuntimeException error) { call.reject("Could not read curve", error); }
        });
    }

    @PluginMethod public void remove(PluginCall call) {
        String id = call.getString("id");
        if (id == null) { call.reject("Missing session ID"); return; }
        SessionStore store = SessionStore.get(getContext());
        store.io.execute(() -> {
            try { store.remove(id); call.resolve(); }
            catch (RuntimeException error) { call.reject("Could not delete session", error); }
        });
    }

    @PluginMethod public void display(PluginCall call) {
        getActivity().runOnUiThread(() -> {
            boolean immersive = Boolean.TRUE.equals(call.getBoolean("immersive", false));
            boolean awake = Boolean.TRUE.equals(call.getBoolean("awake", false));
            boolean light = Boolean.TRUE.equals(call.getBoolean("lightBars", false));
            Window window = getActivity().getWindow();
            WindowInsetsControllerCompat bars = WindowCompat.getInsetsController(window, window.getDecorView());
            bars.setAppearanceLightStatusBars(light);
            bars.setAppearanceLightNavigationBars(light);
            if (immersive) {
                bars.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                bars.hide(WindowInsetsCompat.Type.systemBars());
            } else bars.show(WindowInsetsCompat.Type.systemBars());
            if (awake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            WindowManager.LayoutParams attributes = window.getAttributes();
            float brightness = call.getFloat("brightness", -1f);
            attributes.screenBrightness = !immersive || brightness < 0 ? -1 : Math.max(0.05f, Math.min(1, brightness));
            window.setAttributes(attributes);
            call.resolve();
        });
    }

    @PluginMethod public void colors(PluginCall call) {
        JSObject data = new JSObject();
        if (Build.VERSION.SDK_INT >= 31) {
            int light = getContext().getColor(android.R.color.system_accent1_700);
            int dark = getContext().getColor(android.R.color.system_accent1_200);
            data.put("light", rgb(light)).put("dark", rgb(dark));
        }
        call.resolve(data);
    }

    private static String rgb(int color) { return String.format(Locale.ROOT, "#%06x", color & 0xffffff); }

    private void details(PluginCall call, boolean full) {
        String id = call.getString("id");
        if (id == null) { call.reject("Missing session ID"); return; }
        SessionStore store = SessionStore.get(getContext());
        store.io.execute(() -> {
            try { call.resolve(store.detail(id, full)); }
            catch (RuntimeException error) { call.reject("Could not read session", error); }
        });
    }

    private void control(PluginCall call, String action) {
        getActivity().runOnUiThread(() -> {
            try {
                if (!NoiseMonitorService.dispatch(action)
                    && NoiseMonitorService.startGate() == NoiseMonitorService.StartGate.STARTING) {
                    getContext().startService(intent(action));
                }
                call.resolve();
            } catch (RuntimeException error) { call.reject("Could not control monitor", error); }
        });
    }

    private boolean resolveActive(PluginCall call) {
        switch (NoiseMonitorService.startGate()) {
            case AVAILABLE -> { return false; }
            case STOPPING -> call.reject("Previous monitor is still finalizing", "stopping");
            case CLEANUP -> call.reject("Microphone cleanup is still pending", "cleanup");
            case STARTING, ACTIVE -> call.resolve();
        }
        return true;
    }

    private Intent intent(String action) { return new Intent(getContext(), NoiseMonitorService.class).setAction(action); }
}
