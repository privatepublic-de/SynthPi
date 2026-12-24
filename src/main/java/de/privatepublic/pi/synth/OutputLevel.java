package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.AnalogSynthVoice;

/**
 * How far a random patch would go over full scale when played hard, and the
 * Out Volume that keeps it from leaning on the limiter. Everything the
 * randomiser rolls can add up: a resonance of .94 alone lifts a partial it
 * meets by 30 dB.
 *
 * <p>An estimate from the parameters, no render (P is the playing engine's):
 * each oscillator's partials (1/n, as loud as {@link OscLoudness} says) and
 * the noise through the filters as MultiModeFilter and the voice's routing
 * have them, the filter envelopes at five places of their way, on every key
 * from C2 to C6 and on a six-note chord; then the FX that add level.
 * tools.RandomLevels measures the same, velocity 127, and is what KEY and
 * CHORD_FIT are from (919 rolls, 2026-12-24): within about 4 dB, so the trim
 * starts below full scale. Unseen: routings, and the wheel.
 */
final class OutputLevel {

	private static final int[] CHORD = { 48, 55, 60, 64, 67, 72 };
	private static final int KEY_FROM = 36, KEY_TO = 84;
	private static final int PARTIALS = 24, SWEEP = 5;

	private OutputLevel() {}

	/** Where the trim starts, dB of estimated peak over full scale: brings
	 * the loud end of the random patches to the factory bank's (p95 at 0 dB). */
	private static final double START = -4;

	/** Corrections in dB, single keys and the chord: at 0, an Exciter (its
	 * attack over its loudness), two of them, reverb by wet, and by wet and
	 * Size (it piles up near 1), chorus, filter drive, slow attack (what comes
	 * with it is held), resonance of the ladder (its tanh) and of the others
	 * (too short on the narrow peak to ring up) */
	private static final double[] KEY = { -1.6, 3.6, 2.6, .2, 8.7, 4.2, 3.7, 3.2, -3.7, -11.8 };
	private static final double[] CHORD_FIT = { -.3, 3.1, 2.2, -2.9, 9.0, 3.3, 4.0, 2.5, -1.9, -4.5 };

	/** Turns the Out Volume of {@code v} down where the sound would drive the
	 * limiter hard; never up. Returns the cut in dB. */
	static double trim(final float[] v, final String[] samples) {
		final double cut = over(v, samples) - START;
		if (!(cut > 0)) return 0;
		v[P.VOLUME] *= (float) Math.pow(10, -cut / 80); // gain v⁴
		return cut;
	}

	/** The estimated peak over full scale in dB, played hard: the louder of single keys and a chord. */
	static double over(final float[] v, final String[] samples) {
		final double[] peak = peaks(v, samples);
		final double volume = 80 * Math.log10(Math.max(1e-3, v[P.VOLUME])) + 20 * Math.log10(P.FINAL_GAIN_FACTOR);
		final boolean exc1 = P.selectedOscillatorMode(v[P.OSC_MODE]) == P.OscillatorMode.EXITER;
		final boolean exc2 = P.selectedOscillatorMode(v[P.OSC2_MODE]) == P.OscillatorMode.EXITER;
		final double wet = v[P.REVERB_ONE_KNOB] * v[P.REVERB_ONE_KNOB];
		double ladder = 0, others = 0;
		for (int i = 0; i < 2; i++) {
			if (!(v[i == 0 ? P.FILTER1_ON : P.FILTER2_ON] > 0)) continue;
			final double q = Math.pow(v[i == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE], 4);
			if (Math.round(v[i == 0 ? P.FILTER1_TYPE : P.FILTER2_TYPE] * 5) == 0) ladder += q; else others += q * q;
		}
		final double[] x = { 1, exc1 || exc2 ? 1 : 0, exc1 && exc2 ? 1 : 0, wet * v[P.REVERB_SIZE], wet * Math.pow(v[P.REVERB_SIZE], 8),
			v[P.CHORUS_DEPTH] * v[P.CHORUS_DEPTH], v[P.FILTER1_OVERLOAD], v[P.AMP_ENV_A], ladder, others };
		double over = -200;
		for (int k = 0; k < (v[P.OSC_MONO] > 0 ? 1 : 2); k++) {
			double db = 20 * Math.log10(drive(1.5 * peak[k], v[P.OVERDRIVE]) + 1e-9) + volume;
			for (int i = 0; i < x.length; i++) db += (k == 0 ? KEY : CHORD_FIT)[i] * x[i];
			over = Math.max(over, db);
		}
		return over;
	}

	/** the FX Drive at an amplitude (DistortionExp): it lifts what is quiet and bounds what is loud */
	private static double drive(final double a, final float od) {
		if (!(od > 0)) return a;
		final double c = (od - .5) * 2, x = Math.abs(c) - 1, blend = Math.signum(c) * (1 - x * x * x * x), g = 1 + 5 * od;
		return a * Math.sqrt(.5 * (1 - blend)) + a * g / (1 + a * g) * Math.sqrt(.5 * (1 + blend));
	}

	/** a single key's and the chord's peak, before the FX */
	private static double[] peaks(final float[] v, final String[] samples) {
		final P.OscillatorMode osc1 = P.selectedOscillatorMode(v[P.OSC_MODE]), osc2 = P.selectedOscillatorMode(v[P.OSC2_MODE]);
		final double[] osc = {
			osc1.sounds() ? level(v, 0, osc1, samples[0]) : 0,
			osc2.sounds() ? level(v, 1, osc2, samples[1]) : 0 };
		final double[] tune = { tune(v[P.OSC1_TUNING]), tune(v[P.OSC2_TUNING]) };
		final double[] sub = { osc1 == P.OscillatorMode.BLEP ? sub(v[P.OSC_SUB_VOLUME]) : 0, osc2 == P.OscillatorMode.BLEP ? sub(v[P.OSC2_SUB_VOLUME]) : 0 };
		final double noise = .289 * Math.pow(v[P.OSC_NOISE_LEVEL], 4);
		double key = 0, chord = 0;
		for (int s = 0; s < SWEEP; s++) {
			final Filters f = new Filters(v, s / (SWEEP - 1.0));
			double sum = 0;
			for (int k = KEY_FROM; k <= KEY_TO; k++) {
				final double hz = 440 * Math.pow(2, (k - 69) / 12.0);
				f.key(hz);
				final double a = voice(f, hz, osc, tune, sub, noise);
				key = Math.max(key, a);
				for (final int c : CHORD) if (c == k) sum += a * a;
			}
			chord = Math.max(chord, Math.sqrt(sum));
		}
		return new double[] { key, chord };
	}

	private static double tune(final float v) {
		return Math.pow(2, Math.round((v - .5f) * 48) / 12.0);
	}

	private static double sub(final float v) {
		return OscLevels.TOP * .7 * Math.pow(v, 4);
	}

	/** RMS of an oscillator at its level; EngineLoudness measured at Level .8, Volume .6 and an output gain of 1.6 */
	private static double level(final float[] v, final int i, final P.OscillatorMode m, final String sample) {
		return Math.pow(10, OscLoudness.estimate(v, i, m, sample) / 20) / (Math.pow(.6, 4) * 1.6 * Math.pow(.8, 4))
			* Math.pow(v[i == 0 ? P.OSC1_LEVEL : P.OSC2_LEVEL], 4);
	}

	/** Peak of one voice on {@code hz}, from its partials: a lone one (a
	 * resonance ringing) peaks 3 dB over its RMS, a full spectrum higher, but
	 * lower than all of them in phase; between them the PEAK norm. */
	private static double voice(final Filters f, final double hz, final double[] osc, final double[] tune, final double[] sub, final double noise) {
		double peak = 0;
		for (int i = 0; i < 2; i++) {
			for (int n = 1; n <= PARTIALS && osc[i] > 0; n++) {
				final double h = hz * tune[i] * n;
				if (h < 20000) peak += norm(osc[i] / (n * PARTIALS_RMS) * Math.sqrt(f.power(h, i)));
			}
			if (sub[i] > 0) peak += norm(sub[i] * Math.sqrt(f.power(hz / 2, i)));
		}
		peak = Math.sqrt(2) * Math.pow(peak, 1 / PEAK);
		if (!(noise > 0)) return peak;
		double p = 0;
		// bands of a sixth of an octave, as wide as they are
		for (double h = 40; h < 20000; h *= 1.1225) p += h * .1155 / 24000 * (f.power(h, 0) + f.power(h, 1)) * 2;
		return Math.hypot(peak, NOISE_CREST * noise * Math.sqrt(p));
	}

	private static double norm(final double a) {
		return a * Math.sqrt(a); // to the power of PEAK
	}

	private static final double PEAK = 1.5, NOISE_CREST = 3;
	/** RMS of PARTIALS partials at 1/n */
	private static final double PARTIALS_RMS = 1.267;

	/** Both filters as the voice routes them, at one place of their envelopes' way (0: at rest, 1: at the peak) */
	private static final class Filters {
		private final boolean on1, on2;
		private final P.FilterRouting routing;
		private final double low, high;
		private final double[] cutoff = new double[2], track = new double[2], tracked = new double[2], damp = new double[2], res = new double[2];
		private final int[] type = new int[2];
		private final double gate;
		/** the gate's make-up gain for the key, as power */
		private double gateGain = 1;

		Filters(final float[] v, final double at) {
			on1 = v[P.FILTER1_ON] > 0;
			on2 = v[P.FILTER2_ON] > 0;
			routing = P.FilterRouting.values()[Math.round(v[P.FILTER_PARALLEL] * (P.FilterRouting.values().length - 1))];
			high = P.mixGain(1 - v[P.FILTER_PARALLEL_MIX]);
			low = P.mixGain(v[P.FILTER_PARALLEL_MIX]);
			for (int i = 0; i < 2; i++) {
				final double d = (v[i == 0 ? P.FILTER1_ENV_DEPTH : P.FILTER2_ENV_DEPTH] - .5) * 2;
				cutoff[i] = 21600 * (Math.pow(v[i == 0 ? P.FILTER1_FREQ : P.FILTER2_FREQ], 4) + Math.signum(d) * d * d * d * d * at);
				track[i] = v[i == 0 ? P.FILTER1_TRACK_KEYBOARD : P.FILTER2_TRACK_KEYBOARD];
				res[i] = v[i == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE];
				damp[i] = Math.max(2 * (1 - Math.pow(res[i], .25)), .005);
				type[i] = Math.round(v[i == 0 ? P.FILTER1_TYPE : P.FILTER2_TYPE] * 5);
			}
			gate = v[P.LPG_MODE] > 0 ? AnalogSynthVoice.lpgTopHz(v[P.LPG_COLOR]) : 0;
		}

		/** the voice's key, in Hz: where the cutoffs stand on it */
		void key(final double hz) {
			for (int i = 0; i < 2; i++) tracked[i] = Math.max(20, Math.min(21600, cutoff[i] * Math.pow(hz / 440, track[i])));
			if (gate > 0) {
				final double g = AnalogSynthVoice.lpgGainFor(AnalogSynthVoice.lpgKept((float) hz, (float) gate));
				gateGain = g * g;
			}
		}

		/** power gain at {@code f} for oscillator {@code i} */
		double power(final double f, final int i) {
			double g;
			if (!on1 && !on2) g = 1;
			else if (routing == P.FilterRouting.SERIAL) g = (on1 ? one(0, f) : 1) * (on2 ? one(1, f) : 1);
			else {
				final double a = on1 ? one(0, f) * high * high : 1, b = on2 ? one(1, f) * low * low : 1;
				if (routing == P.FilterRouting.PARALLEL) {
					// a filter that is off passes its own oscillator only
					final double x = on1 || i == 0 ? Math.sqrt(a) : 0, y = on2 || i == 1 ? Math.sqrt(b) : 0;
					g = (x + y) * (x + y);
				}
				else g = i == 0 ? a : b;
			}
			if (gate > 0) {
				final double w = 1 + f / gate * (f / gate);
				g *= gateGain / (w * w);
			}
			return g;
		}

		private double one(final int i, final double f) {
			final double w = f / tracked[i], w2 = w * w;
			if (type[i] == 0) {
				// the ladder: 1 / ((1 + jw)^4 + 4·res); its tanh keeps the peak in bounds
				final double re = 1 - 6 * w2 + w2 * w2 + 4 * res[i], im = 4 * w - 4 * w * w2;
				return Math.min(LADDER_MAX, 1 / (re * re + im * im));
			}
			final double k = damp[i];
			final double d = (1 - w2) * (1 - w2) + k * k * w2;
			switch (type[i]) {
			case 1: return 1 / d;
			case 2: return w2 / d;
			case 3: return w2 * w2 / d;
			case 4: return (1 - w2) * (1 - w2) / d;
			default: return ((1 - w2) * (1 - w2) + w2) / d;
			}
		}
	}

	/** the most power the ladder's resonance adds */
	private static final double LADDER_MAX = 6;
}
