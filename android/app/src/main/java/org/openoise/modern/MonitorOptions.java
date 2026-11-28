package org.openoise.modern;

import org.json.JSONObject;

record MonitorOptions(double warning, double alarm, long delay, long hold, long cooldown,
                      double hysteresis, long release, double offset, boolean calibrated,
                      boolean vibrate, boolean notifications, boolean chinese) {
    static MonitorOptions from(JSONObject data) {
        double warning = data.optDouble("warning", 50);
        double alarm = data.optDouble("alarm", 60);
        double offset = data.optDouble("offset", 0);
        double hysteresis = data.optDouble("hysteresis", 3);
        long delay = data.optLong("delay", 0);
        long hold = data.optLong("hold", 2000);
        long cooldown = data.optLong("cooldown", 5000);
        long release = data.optLong("release", 350);
        if (!(warning >= 20 && alarm <= 120 && warning < alarm && Math.abs(offset) <= 60
            && hysteresis >= 0 && hysteresis <= 20 && delay >= 0 && delay <= 5000 && hold >= 0 && hold <= 10000
            && cooldown >= 0 && cooldown <= 60000 && release >= 0 && release <= 5000)) {
            throw new IllegalArgumentException("Invalid monitor settings");
        }
        return new MonitorOptions(warning, alarm, delay, hold, cooldown, hysteresis, release, offset,
            data.optBoolean("calibrated"), data.optBoolean("vibrate"), data.optBoolean("notifications"), data.optBoolean("chinese"));
    }
}
