package org.openoise.modern;

/** A-weighted window energy. Derived from the OpeNoise Meter 3.3.0 analysis (GPL-3.0). */
final class AcousticWindow {
    static final int SAMPLE_RATE = 44_100;
    static final int SAMPLES = 2_048;
    static final double MILLIS = 1000.0 * SAMPLES / SAMPLE_RATE;
    private final int size;
    private final int[] reverse;
    private final double[] real, imaginary, hann, weights, sine, cosine;

    AcousticWindow(int size, double offset) {
        this.size = size;
        reverse = new int[size];
        real = new double[size];
        imaginary = new double[size];
        hann = new double[size];
        weights = new double[size / 2];
        sine = new double[size / 2];
        cosine = new double[size / 2];
        int bits = Integer.numberOfTrailingZeros(size);
        for (int i = 0; i < size; i++) {
            reverse[i] = Integer.reverse(i) >>> (32 - bits);
            hann[i] = 0.5 * (1 - Math.cos(2 * Math.PI * i / (size - 1)));
        }
        double reference = 2.0 / (size * 0.00002);
        double scale = reference * reference * Math.pow(10, offset / 10);
        for (int i = 0; i < weights.length; i++) {
            double f = (i + 1.0) * SAMPLE_RATE / size;
            double f2 = f * f;
            double low = 20.598997 * 20.598997 + f2;
            double mid1 = 107.65265 * 107.65265 + f2;
            double mid2 = 737.86223 * 737.86223 + f2;
            double high = 12194.217 * 12194.217 + f2;
            double f4 = f2 * f2;
            weights[i] = scale * 3.5041384e16 * f4 * f4 / (low * low * mid1 * mid2 * high * high);
            double angle = -2 * Math.PI * i / size;
            sine[i] = Math.sin(angle);
            cosine[i] = Math.cos(angle);
        }
    }

    double energy(short[] samples) {
        for (int i = 0; i < size; i++) {
            real[reverse[i]] = (float) ((samples[i] / 32767f) * hann[i]);
            imaginary[reverse[i]] = 0;
        }
        for (int span = 2; span <= size; span *= 2) {
            int half = span / 2;
            for (int start = 0; start < size; start += span) {
                for (int j = 0; j < half; j++) {
                    int left = start + j;
                    int right = left + half;
                    int angle = j * (size / span);
                    double r = real[right] * cosine[angle] - imaginary[right] * sine[angle];
                    double im = real[right] * sine[angle] + imaginary[right] * cosine[angle];
                    real[right] = real[left] - r;
                    imaginary[right] = imaginary[left] - im;
                    real[left] += r;
                    imaginary[left] += im;
                }
            }
        }
        double power = weights[0] * real[0] * real[0];
        for (int i = 1; i < weights.length; i++) {
            // fourier-transform/asm pairs real bin i with the following imaginary bin and places real Nyquist last.
            double quadrature = i + 1 == weights.length ? real[i + 1] : imaginary[i + 1];
            power += weights[i] * (real[i] * real[i] + quadrature * quadrature);
        }
        return power;
    }

    static double level(double power) {
        return power > 0 ? 10 * Math.log10(power) : Double.NEGATIVE_INFINITY;
    }
}
