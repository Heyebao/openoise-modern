package org.openoise.modern;

import static org.junit.Assert.*;
import org.junit.Test;

public class MonitorCoreTest {
    @Test public void sineAmplitudeCalibrationAndSilence() {
        AcousticWindow fft = new AcousticWindow(AcousticWindow.SAMPLES, 0);
        short[] loud = sine(AcousticWindow.SAMPLES, 1000, 4096);
        short[] quiet = sine(AcousticWindow.SAMPLES, 1000, 2048);
        double l = AcousticWindow.level(fft.energy(loud));
        double q = AcousticWindow.level(fft.energy(quiet));
        assertEquals(6.0206, l - q, .002);
        assertEquals(l + 7.5, AcousticWindow.level(new AcousticWindow(loud.length, 7.5).energy(loud)), 1e-9);
        assertEquals(0, fft.energy(new short[loud.length]), 0);
        assertEquals(Double.NEGATIVE_INFINITY, AcousticWindow.level(0), 0);
        double low = AcousticWindow.level(fft.energy(sine(loud.length, 125, 4096)));
        assertTrue(l - low > 12 && l - low < 18);
        double combined = AcousticWindow.level((fft.energy(loud) + fft.energy(quiet)) / 2);
        assertEquals(l - 2.0412, combined, .002);
    }

    @Test public void sameLengthAsUpstreamMatchesReferenceSignal() {
        // Reference produced with the repository's fourier-transform/asm and AudioCfgService weighting.
        AcousticWindow fft = new AcousticWindow(8192, 0);
        assertEquals(55.696577, AcousticWindow.level(fft.energy(sine(8192, 125, 4096))), .02);
        assertEquals(71.665267, AcousticWindow.level(fft.energy(sine(8192, 1000, 4096))), .02);
        assertEquals(70.510290, AcousticWindow.level(fft.energy(sine(8192, 8000, 4096))), .02);
    }

    @Test public void shortBurstHoldsRedAndCreatesOneEvent() {
        LimitDetector d = new LimitDetector(50, 60, 0, 2000, 3, 350);
        assertTrue(d.add(1000, 1046, 72).raisedAlarm());
        assertEquals(2, d.visual(1050));
        assertNull(d.add(1046, 1093, 43).finished());
        LimitDetector.Event event = d.add(1093, 1440, 43).finished();
        assertEquals(1000, event.time());
        assertEquals(46, event.duration());
        assertEquals(72, event.peak(), 0);
        assertEquals(2, d.visual(3045));
        assertEquals(0, d.visual(3046));
    }

    @Test public void delayHysteresisAndBriefFluctuations() {
        LimitDetector d = new LimitDetector(50, 60, 100, 0, 3, 100);
        assertFalse(d.add(1000, 1046, 70).raisedAlarm());
        assertNull(d.openEvent());
        d.add(1046, 1093, 40);
        d.add(1093, 1139, 61);
        d.add(1139, 1186, 75);
        assertTrue(d.add(1186, 1232, 62).raisedAlarm());
        assertEquals(75, d.openEvent().peak(), 0);
        d.add(1232, 1342, 49);
        assertEquals(1, d.visual(1342));
        d.add(1342, 1388, 46);
        d.add(1388, 1435, 48);
        assertNotNull(d.openEvent());
        assertNull(d.add(1435, 1481, 46).finished());
        assertEquals(342, d.add(1481, 1535, 46).finished().duration());
        assertEquals(0, d.visual(1535));
    }

    @Test public void pauseClosesOpenEventAndClearsHeldAlert() {
        LimitDetector d = new LimitDetector(50, 60, 0, 5000, 3, 100);
        d.add(1000, 1046, 75);
        assertEquals(46, d.interrupt().duration());
        assertEquals(0, d.visual(1047));
        assertNull(d.interrupt());
    }

    @Test public void digitalGapKeepsHeldAlertUntilDeadline() {
        MonitorOptions options = new MonitorOptions(50, 60, 0, 2000, 5000, 3, 350, 0, false, false, false, false);
        Measurement measurement = new Measurement(1000, options);
        assertTrue(measurement.add(1000, 1046, Math.pow(10, 7.2)));
        measurement.gap();
        assertEquals(2, measurement.visual("muted", 1093));
        assertEquals(2, measurement.visual("muted", 3045));
        assertEquals(0, measurement.visual("muted", 3046));
        measurement.interrupt();
        assertEquals(0, measurement.visual("running", 1093));
    }

    @Test public void commitAcknowledgesOnlyItsOwnPendingBatch() {
        MonitorOptions options = new MonitorOptions(50, 60, 0, 2000, 5000, 3, 350, 0, false, false, false, false);
        Measurement measurement = new Measurement(1000, options);
        Measurement.Bucket first = new Measurement.Bucket(1);
        LimitDetector.Event firstEvent = new LimitDetector.Event(1000, 46, 72, 2);
        measurement.pendingBuckets.add(first);
        measurement.pendingEvents.add(firstEvent);
        Measurement.Pending committed = measurement.pending();

        Measurement.Bucket newer = new Measurement.Bucket(2);
        // Equal record values must not let an old commit acknowledge a different, newer instance.
        LimitDetector.Event newerEvent = new LimitDetector.Event(1000, 46, 72, 2);
        measurement.pendingBuckets.add(newer);
        measurement.pendingEvents.add(newerEvent);
        assertEquals(2, measurement.pendingBuckets.size());
        assertEquals(2, measurement.pendingEvents.size());

        measurement.acknowledge(committed);
        assertSame(newer, measurement.pendingBuckets.get(0));
        assertSame(newerEvent, measurement.pendingEvents.get(0));
        assertEquals(1, measurement.pendingBuckets.size());
        assertEquals(1, measurement.pendingEvents.size());
        measurement.acknowledge(committed);
        assertEquals(1, measurement.pendingBuckets.size());
        assertEquals(1, measurement.pendingEvents.size());
    }

    @Test public void inputComparisonChecksRouteTypeAndAudioSource() {
        assertFalse(Measurement.inputChanged(-1, 7, -1, 1, -1, 1));
        assertFalse(Measurement.inputChanged(7, 7, 1, 1, 1, 1));
        assertTrue(Measurement.inputChanged(7, 8, 1, 1, 1, 1));
        assertTrue(Measurement.inputChanged(7, 7, 1, 2, 1, 1));
        assertTrue(Measurement.inputChanged(7, 7, 1, 1, 1, 2));
    }

    @Test public void resetRejectsPreBoundaryAndMalformedWindows() {
        assertFalse(Measurement.windowInside(1060, 1000, 1046));
        assertFalse(Measurement.windowInside(1060, 1000, 1100));
        assertFalse(Measurement.windowInside(1060, 1060, 1060));
        assertTrue(Measurement.windowInside(1060, 1060, 1106));
        assertTrue(Measurement.windowInside(1060, 1070, 1100));
    }

    private static short[] sine(int n, double frequency, double amplitude) {
        short[] samples = new short[n];
        for (int i = 0; i < samples.length; i++) samples[i] = (short) Math.round(amplitude * Math.sin(2 * Math.PI * frequency * i / 44100));
        return samples;
    }
}
