package de.privatepublic.pi.synth.sample;

/**
 * Turns decoded audio into a {@link Sample}: resampled to the engine rate
 * (windowed sinc), DC removed, peak normalised, raised to
 * the samples' common loudness ({@link Loudness}), octave levels, outline.
 * Pure and off the audio thread; a 60 s file takes well under a second on a
 * Mac. Offline tools use it as the synth does.
 */
public final class SampleBuilder {

	private SampleBuilder() {}

	/** Shorter files are refused: a grain needs something to read. */
	public static final int MIN_FRAMES = 256;

	public static Sample build(final String name, final WavReader.Decoded d, final float engineRate) throws WavReader.WavException {
		float[] x = d.mono();
		if ((long) x.length * engineRate / d.sampleRate() < MIN_FRAMES) {
			throw new WavReader.WavException("too short");
		}
		if (Math.abs(d.sampleRate() - engineRate) > .5f) {
			x = resample(x, d.sampleRate(), engineRate);
		}
		else {
			x = x.clone();
		}
		normalise(x);
		final float[] outline = outline(x); // the picture shows it at peak 1
		final Loudness loudness = Loudness.of(d);
		for (int i = 0; i < x.length; i++) x[i] *= loudness.boost;
		final float[][] level = new float[Sample.LEVELS][];
		final int[] length = new int[Sample.LEVELS];
		float[] cur = x;
		for (int k = 0; k < Sample.LEVELS; k++) {
			if (k > 0) cur = halve(cur);
			length[k] = cur.length;
			level[k] = padded(cur);
		}
		return new Sample(name, d.rootNote(), engineRate, level, length, outline, loudness, d.truncated());
	}

	/** Subtracts the mean, then scales the peak to 1 (silence stays silent). */
	static void normalise(final float[] x) {
		double sum = 0;
		for (float v : x) sum += v;
		final float mean = (float) (sum / x.length);
		float peak = 0;
		for (int i = 0; i < x.length; i++) {
			x[i] -= mean;
			peak = Math.max(peak, Math.abs(x[i]));
		}
		if (peak > 1e-6f) {
			final float g = 1f / peak;
			for (int i = 0; i < x.length; i++) x[i] *= g;
		}
	}

	private static float[] padded(final float[] x) {
		final int n = x.length;
		final float[] p = new float[Sample.GUARD_BEFORE + n + Sample.GUARD_AFTER];
		for (int g = 0; g < Sample.GUARD_BEFORE; g++) {
			p[g] = x[Math.floorMod(n - Sample.GUARD_BEFORE + g, n)];
		}
		System.arraycopy(x, 0, p, Sample.GUARD_BEFORE, n);
		for (int g = 0; g < Sample.GUARD_AFTER; g++) {
			p[Sample.GUARD_BEFORE + n + g] = x[g % n];
		}
		return p;
	}

	private static float[] outline(final float[] x) {
		final int bins = Sample.OUTLINE_BINS;
		final float[] o = new float[bins * 2];
		for (int b = 0; b < bins; b++) {
			final int from = (int) ((long) x.length * b / bins);
			final int to = Math.max(from + 1, (int) ((long) x.length * (b + 1) / bins));
			float lo = 0, hi = 0;
			for (int i = from; i < to && i < x.length; i++) {
				lo = Math.min(lo, x[i]);
				hi = Math.max(hi, x[i]);
			}
			o[2 * b] = lo;
			o[2 * b + 1] = hi;
		}
		return o;
	}

	// ---- one octave down: low-pass at 0.45 of the new Nyquist, every second sample

	private static final float[] HALVE = lowpass(.225, 31, 8.0);
	private static final int HALVE_C = HALVE.length / 2;

	/** Low-passed and decimated by 2. The sample is read as a loop, so the
	 * filter wraps around its ends too and the seam stays as it was. */
	static float[] halve(final float[] x) {
		final int n = x.length;
		final float[] out = new float[Math.max(1, n / 2)];
		final float[] h = HALVE;
		for (int m = 0; m < out.length; m++) {
			final int c = 2 * m - HALVE_C;
			float acc = 0;
			if (c >= 0 && c + h.length <= n) {
				for (int j = 0; j < h.length; j++) acc += h[j] * x[c + j];
			}
			else {
				for (int j = 0; j < h.length; j++) acc += h[j] * x[Math.floorMod(c + j, n)];
			}
			out[m] = acc;
		}
		return out;
	}

	/** Odd-length windowed-sinc low-pass, cutoff in cycles per sample, unity DC gain. */
	private static float[] lowpass(final double fc, final int half, final double beta) {
		final float[] h = new float[2 * half + 1];
		double sum = 0;
		for (int i = -half; i <= half; i++) {
			final double v = sinc(2 * fc * i) * kaiser(i / (double) half, beta);
			h[i + half] = (float) v;
			sum += v;
		}
		for (int i = 0; i < h.length; i++) h[i] /= sum;
		return h;
	}

	// ---- resampling to the engine rate

	private static final int ZEROS = 16, PHASES = 256;

	/** Windowed-sinc resampling, from a kernel table (no sin per tap):
	 * cutoff 0.46 of the lower rate's half. Outside the file it reads silence. */
	public static float[] resample(final float[] x, final double from, final double to) {
		final double ratio = from / to; // input samples per output sample
		final double fc = .46 * Math.min(1.0, 1.0 / ratio); // cycles per input sample
		final double half = ZEROS / (2 * fc); // kernel half-width in input samples
		final int tableLen = (int) Math.ceil(half * PHASES) + 2;
		final float[] k = new float[tableLen];
		for (int i = 0; i < tableLen; i++) {
			final double t = i / (double) PHASES;
			k[i] = t >= half ? 0f : (float) (2 * fc * sinc(2 * fc * t) * kaiser(t / half, 9.0));
		}
		final int outLen = (int) Math.floor(x.length / ratio);
		final float[] out = new float[outLen];
		for (int n = 0; n < outLen; n++) {
			final double centre = n * ratio;
			final int i0 = Math.max(0, (int) Math.ceil(centre - half));
			final int i1 = Math.min(x.length - 1, (int) Math.floor(centre + half));
			double acc = 0;
			for (int i = i0; i <= i1; i++) {
				final double p = Math.abs(i - centre) * PHASES;
				final int pi = (int) p;
				final double fr = p - pi;
				acc += x[i] * (k[pi] + (k[pi + 1] - k[pi]) * fr);
			}
			out[n] = (float) acc;
		}
		return out;
	}

	private static double sinc(final double x) {
		if (Math.abs(x) < 1e-9) return 1;
		final double px = Math.PI * x;
		return Math.sin(px) / px;
	}

	/** Kaiser window over −1..1. */
	private static double kaiser(final double x, final double beta) {
		if (Math.abs(x) >= 1) return 0;
		return bessel0(beta * Math.sqrt(1 - x * x)) / bessel0(beta);
	}

	private static double bessel0(final double x) {
		double sum = 1, term = 1;
		final double q = x * x / 4;
		for (int k = 1; k < 50; k++) {
			term *= q / (k * k);
			sum += term;
			if (term < 1e-12 * sum) break;
		}
		return sum;
	}
}
