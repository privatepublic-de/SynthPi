package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.util.FastCalc;

/**
 * The FM engine's eight operator waves, after the OPL3's: Sine, Half (the
 * positive half), Abs (rectified), Pulse (the rising quarter of each half,
 * OPL's "quarter sine"), Alt (a sine at twice the rate in the first half),
 * Camel (Alt rectified), Square and Log Saw (an exponential fall in each
 * half, the OPL3's "derived square"). Each is cut from a sine, apart from Log Saw.
 *
 * Square's, Pulse's and Log Saw's jumps are spread over at least {@link #EDGE_SAMPLES}
 * samples, an edge width the caller passes per buffer ({@link #edge}), so
 * they don't fold their highs back on high notes.
 *
 * Phase q in cycles, [0, 1). Allocation-free (audio thread).
 */
public final class FmWaves {

	public static final String[] NAMES = { "Sine", "Half", "Abs", "Pulse", "Alt", "Camel", "Square", "Log Saw" };
	public static final int COUNT = NAMES.length;
	public static final int SINE = 0, HALF = 1, ABS = 2, PULSE = 3, ALT = 4, CAMEL = 5, SQUARE = 6, LOGSAW = 7;

	/** The narrowest jump (Square, Log Saw), in samples. */
	static final float EDGE_SAMPLES = 2f;
	/** Log Saw falls by 2^-LOG_FALL over each half. */
	private static final float LOG_FALL = 4f;
	private static final float LOG_FLOOR = (float) Math.pow(2, -LOG_FALL);
	private static final float LOG_SCALE = 1f / (1f - LOG_FLOOR);

	/**
	 * Highest harmonic of each wave that matters for the index bound
	 * (FmOscillator): how much wider than a sine it makes the spectrum.
	 * Abs, Alt and Camel run at twice the rate; the rest have kinks or
	 * (spread) jumps.
	 */
	static final float[] HARMONICS = { 1, 6, 8, 8, 8, 8, 8, 8 };

	/** Per wave, as a carrier: its mean (taken off) and the gain that brings
	 * its RMS to a sine's, measured at start-up with no edge spreading. */
	static final float[] CARRIER_DC = new float[COUNT];
	static final float[] CARRIER_GAIN = new float[COUNT];
	static {
		final int n = 1 << 14;
		final float sineRms = (float) Math.sqrt(.5);
		for (int w = 0; w < COUNT; w++) {
			double sum = 0, sq = 0;
			for (int i = 0; i < n; i++) {
				final float y = eval(w, (i + .5f) / n, 1e-6f);
				sum += y;
				sq += y * y;
			}
			final double mean = sum / n;
			final double rms = Math.sqrt(Math.max(sq / n - mean * mean, 1e-12));
			CARRIER_DC[w] = (float) mean;
			CARRIER_GAIN[w] = (float) (sineRms / rms);
		}
	}

	private FmWaves() {
	}

	/** A 0..1 parameter value as one of `count` even steps, 0 … count−1 (NaN → 0). */
	public static int step(final float v, final int count) {
		return v > 0 ? (v < 1 ? Math.round(v * (count - 1)) : count - 1) : 0;
	}

	/** A 0..1 parameter value as a wave index (NaN → Sine). */
	public static int index(final float v) {
		return step(v, COUNT);
	}

	/** The parameter value of a wave index. */
	public static float value(final int wave) {
		return wave / (float) (COUNT - 1);
	}

	/** Half the width of a jump, in cycles, for a wave advancing inc cycles per sample. */
	static float edge(final float inc) {
		final float e = EDGE_SAMPLES * inc;
		return e < 1e-6f ? 1e-6f : (e > .2f ? .2f : e);
	}

	/**
	 * Wave w at phase q in [0, 1); e: half the width of a jump in cycles
	 * ({@link #edge}). Peak ±1 (Half, Abs, Pulse, Camel: 0..1), raw: no DC or
	 * gain correction, as OPL modulators are.
	 */
	static float eval(final int w, final float q, final float e) {
		switch (w) {
			case HALF: {
				return q < .5f ? FastCalc.sin2pi(q) : 0;
			}
			case ABS: {
				final float s = FastCalc.sin2pi(q);
				return s < 0 ? -s : s;
			}
			case PULSE: {
				// the rising quarter of each half: OPL's "quarter sine"; its drop
				// back to 0 takes 2e
				final float h = q < .5f ? q : q - .5f;
				if (h < .25f) return FastCalc.sin2pi(h);
				final float d = (h - .25f) / (2 * e);
				return d < 1 ? 1 - d : 0;
			}
			case ALT: {
				return q < .5f ? FastCalc.sin2pi(2 * q) : 0;
			}
			case CAMEL: {
				if (q >= .5f) return 0;
				final float s = FastCalc.sin2pi(2 * q);
				return s < 0 ? -s : s;
			}
			case SQUARE: {
				// a sine clipped hard: the jumps take 2e cycles
				final float k = .15915494f / e; // 1/(2π e)
				final float y = FastCalc.sin2pi(q) * (k > 1 ? k : 1);
				return y > 1 ? 1 : (y < -1 ? -1 : y);
			}
			case LOGSAW: {
				// u: distance to the jump at q = 0, in cycles
				final float u = q < .5f ? q : q - 1;
				if (u < e && u > -e) {
					// the jump as a straight line between its two sides
					return u / e * (FastCalc.exp2(-LOG_FALL * 2 * e) - LOG_FLOOR) * LOG_SCALE;
				}
				return q < .5f
						? (FastCalc.exp2(-LOG_FALL * 2 * q) - LOG_FLOOR) * LOG_SCALE
						: -(FastCalc.exp2(-LOG_FALL * 2 * (1 - q)) - LOG_FLOOR) * LOG_SCALE;
			}
			default:
				return FastCalc.sin2pi(q);
		}
	}
}
