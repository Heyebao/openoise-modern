package org.openoise.modern;

/**
 * Stateful two-level detector fed by valid acoustic windows only.
 *
 * <p>Event activity, threshold re-arming and visual hold are related but distinct state. Input gaps
 * currently call {@link #interrupt()}, which closes the event and clears both the candidate and held
 * visual state. Timing values use the session timestamp base supplied by {@link Measurement}.
 */
final class LimitDetector {
    record Event(long time, long duration, double peak, int severity) {}
    record Step(Event finished, boolean raisedAlarm) {}

    final double warning, alarm, hysteresis;
    final long delay, hold, release;
    private long began = -1, belowSince = -1, lastEnd, warningSince = -1, alarmSince = -1, alarmBelowSince = -1;
    private int active;
    private boolean alarmActive;
    private long warningUntil, alarmUntil;
    private double peak, candidatePeak;

    LimitDetector(double warning, double alarm, long delay, long hold, double hysteresis, long release) {
        this.warning = warning;
        this.alarm = alarm;
        this.delay = delay;
        this.hold = hold;
        this.hysteresis = hysteresis;
        this.release = release;
    }

    Step add(long start, long end, double level) {
        lastEnd = end;
        boolean raisedAlarm = false;
        if (level >= warning) {
            if (warningSince < 0) {
                warningSince = start;
                candidatePeak = level;
            } else candidatePeak = Math.max(candidatePeak, level);
            belowSince = -1;
        } else {
            warningSince = -1;
            if (level < warning - hysteresis) {
                if (belowSince < 0) belowSince = start;
            } else belowSince = -1;
        }
        if (level >= alarm) {
            if (alarmSince < 0) alarmSince = start;
            alarmBelowSince = -1;
        } else alarmSince = -1;
        if (level < alarm - hysteresis) {
            if (alarmBelowSince < 0) alarmBelowSince = start;
            if (end - alarmBelowSince >= release) alarmActive = false;
        } else alarmBelowSince = -1;

        if (active == 0 && warningSince >= 0 && end - warningSince >= delay) {
            active = 1;
            began = warningSince;
            peak = candidatePeak;
        }
        if (active > 0) {
            if (belowSince >= 0 && end - belowSince >= release) return new Step(close(belowSince), false);
            peak = Math.max(peak, level);
            if (level >= warning) warningUntil = end + hold;
            if (alarmSince >= 0 && end - alarmSince >= delay) {
                raisedAlarm = active < 2;
                active = 2;
                alarmActive = true;
                alarmUntil = end + hold;
            }
        }
        return new Step(null, raisedAlarm);
    }

    int visual(long now) {
        if (alarmActive || alarmUntil > now) return 2;
        return active > 0 || warningUntil > now ? 1 : 0;
    }

    Event openEvent() {
        return active == 0 ? null : new Event(began, Math.max(0, (belowSince >= 0 ? belowSince : lastEnd) - began), peak, active);
    }

    Event interrupt() {
        Event event = active == 0 ? null : close(belowSince >= 0 ? belowSince : lastEnd);
        warningSince = alarmSince = belowSince = alarmBelowSince = -1;
        warningUntil = alarmUntil = 0;
        return event;
    }

    private Event close(long end) {
        Event event = new Event(began, Math.max(0, end - began), peak, active);
        began = -1;
        active = 0;
        alarmActive = false;
        return event;
    }
}
