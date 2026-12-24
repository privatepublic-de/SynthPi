package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.sample.SampleLibrary;

/**
 * How loud an oscillator is likely to be with the settings it has, for the
 * random patches: two different engines at the same level can be far apart
 * (a Granular in a quiet part of its sample, a damped Modal), and the mix
 * rolled between them should be the one that's heard.
 *
 * <p>The numbers are fits to tools.EngineLoudness (K-weighted, Level .8, the
 * mean of C2, C4 and C6, 200 to 400 rolls an engine, 2026-12-23): VA, Table,
 * Additive, FM and West stay within 1–2 dB of one value whatever is rolled;
 * the Exciter and Modal follow their losses and exciters, Granular the part
 * of the sample it reads (all three within about 3 dB). An estimate from the parameters, no
 * render: it runs on the Pi while the synth plays.
 */
final class OscLoudness {

	/** The most the two oscillators' balance is corrected, in dB. */
	static final double CORRECTION_MAX = 9;

	/** Modal by exciter: at 0, then per Damping, Timbre, Brightness, a decaying Contour, Meta */
	private static final double[][] MODAL = {
		{ -44.4, -17.2, 8.8, 12.6, -6.8, 0 }, // Mallet
		{ -42.3, -20.1, 3.6, 12.1, -8.2, 0 }, // Pluck
		{ -41.8, -18.7, 4.3, 9.7, -10.5, 7.9 }, // Rain
		{ -58.5, -19.8, 40.6, 8.5, -19.8, 11.3 }, // Blow
		{ -30.5, -2.2, 12.0, 4.5, -14.2, 0 }, // Bow
		{ -39.5, 3.4, 11.5, 0, 0, 0 }, // OSC 1's signal
	};
	/** steps in which a Granular looks for a louder place in its sample */
	private static final int PLACES = 50;

	private OscLoudness() {}

	/**
	 * Moves the two levels of {@code v} so that their balance holds for what
	 * is heard: the quieter engine up, the louder one down, at most
	 * {@link #CORRECTION_MAX} against each other, the estimated power of both
	 * together kept as far as the faders' top allows. A Granular too quiet for
	 * that (the silent tail of its sample) starts at the nearest place that
	 * isn't.
	 */
	static void balance(final float[] v, final P.OscillatorMode osc1, final P.OscillatorMode osc2, final String[] samples) {
		if (osc1 == P.OscillatorMode.GRANULAR) findSound(v, 0, samples[0], estimate(v, 1, osc2, samples[1]) - CORRECTION_MAX);
		if (osc2 == P.OscillatorMode.GRANULAR) findSound(v, 1, samples[1], estimate(v, 0, osc1, samples[0]) - CORRECTION_MAX);
		final double loud1 = Math.pow(10, estimate(v, 0, osc1, samples[0]) / 20);
		final double loud2 = Math.pow(10, estimate(v, 1, osc2, samples[1]) / 20);
		final double max = Math.pow(10, CORRECTION_MAX / 20);
		final double turn = Math.sqrt(Math.max(1 / max, Math.min(max, loud2 / loud1)));
		final double g1 = Math.pow(v[P.OSC1_LEVEL], 4), g2 = Math.pow(v[P.OSC2_LEVEL], 4); // of the top
		double n1 = g1 * turn, n2 = g2 / turn;
		final double before = Math.hypot(g1 * loud1, g2 * loud2), after = Math.hypot(n1 * loud1, n2 * loud2);
		if (!(after > 0)) return;
		final double scale = Math.min(before / after, 1 / Math.max(n1, n2));
		n1 *= scale;
		n2 *= scale;
		v[P.OSC1_LEVEL] = (float) Math.min(1, Math.sqrt(Math.sqrt(n1)));
		v[P.OSC2_LEVEL] = (float) Math.min(1, Math.sqrt(Math.sqrt(n2)));
	}

	/** Moves a Granular's Position to the nearest place as loud as
	 * {@code least}, the loudest there is where none is. */
	private static void findSound(final float[] v, final int i, final String sample, final double least) {
		final int ix = P.GRAN1_POSITION + i;
		final float rolled = v[ix];
		float best = rolled;
		double loudest = estimate(v, i, P.OscillatorMode.GRANULAR, sample);
		for (int k = 1; k < 2 * PLACES && loudest < least; k++) {
			final float at = rolled + (k % 2 == 0 ? -1 : 1) * ((k + 1) / 2) / (float) PLACES; // near ones first, on both sides
			if (at < 0 || at > 1) continue;
			v[ix] = at;
			final double here = estimate(v, i, P.OscillatorMode.GRANULAR, sample);
			if (here > loudest) {
				loudest = here;
				best = at;
			}
		}
		v[ix] = best;
	}

	/** Loudness in dB (LUFS-like, only differences count); {@code i}: 0 OSC 1, 1 OSC 2. */
	static double estimate(final float[] v, final int i, final P.OscillatorMode m, final String sample) {
		switch (m) {
		case BLEP: return -27.5;
		case WAVETABLE: return -29;
		case ADDITIVE: return -29;
		case FM: return -26.4;
		case WEST: return -25.5;
		case EXITER: { // one string beside another engine, its ×4 in (P.EXCITER_OUTPUT_TRIM)
			final double position = v[i == 0 ? P.EXC1_POSITION : P.EXC2_POSITION];
			return -29.6 + 3.7 * v[i == 0 ? P.OSC1_WAVE : P.EXC2_EXCITE] - 15.8 * v[i == 0 ? P.EXC1_DAMPING : P.EXC2_DAMPING]
				- 5.5 * (1 - v[i == 0 ? P.EXC1_DECAY : P.EXC2_DECAY]) + 5.9 * position;
		}
		case MODAL: {
			final double[] c = MODAL[Math.max(0, Math.min(ModalOscillator.EXT, Math.round(v[P.MODAL1_EXCITER + i] * (i == 0 ? 4 : 5))))];
			return c[0] + c[1] * v[P.MODAL1_DAMPING + i] + c[2] * v[P.MODAL1_TIMBRE + i] + c[3] * v[P.MODAL1_BRIGHTNESS + i]
				+ c[4] * Math.max(0, .5 - v[P.MODAL1_CONTOUR + i]) + c[5] * v[P.MODAL1_META + i];
		}
		case GRANULAR: { // what the playhead passes in a note's first 1.5 s, and the last grain's length
			final double seconds = 1.5 * GranularOscillator.movement(v[P.GRAN1_MOVEMENT + i]);
			return -18.4 + SampleLibrary.levelOf(sample, v[P.GRAN1_POSITION + i], seconds,
				GranularOscillator.widthMs(v[P.GRAN1_WIDTH + i]) / 1000, v[P.GRAN1_ONCE + i] > 0, v[P.GRAN1_EVEN + i]);
		}
		default: return -27.5;
		}
	}
}
