package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.util.FastCalc;

/**
 * Contour: an oscillator's timbre over the note on one bipolar fader, after
 * Mutable Instruments Elements' one-knob envelope, for Additive and FM (the
 * upper partials, the index). It shapes the timbre only; the amp envelope
 * keeps the level.
 *
 * <ul>
 * <li>0 … {@link #DECAY_END}: a decay, shortest at 0, longer towards the
 *   centre. The fader there is the old Decay fader (0 … 1) stretched over
 *   this stretch: patches before format 20 keep their decay exactly
 *   ({@link #fromDecay}).</li>
 * <li>{@link #DECAY_END} … {@link #SWELL_START}: static, a detent around
 *   the centre (the default, and old Decay Off).</li>
 * <li>{@link #SWELL_START} … 1: a swell, the timbre opening up from dark:
 *   its half-time from {@link #SWELL_SHORTEST} (next to static) to
 *   {@link #SWELL_SHORTEST} · {@link #SWELL_SPAN} at 1.</li>
 * </ul>
 * NaN reads as static. Both start over at note-on; legato notes keep them
 * running.
 */
public final class Contour {

	public static final float DECAY_END = .48f, SWELL_START = .52f;

	/**
	 * {@code x} (a decay's or swell's level, 0 … 1), or 0 once it has fallen
	 * below 1e-4: without an if. The warm-up never holds a note until its
	 * Contour runs out, and the if compiled as never taken: the first note
	 * that ran out threw the engine's compiled render away, mid-play (West,
	 * Ratio Bells, Pi 4B 2026-12-21: 150 % load and resyncs for a moment).
	 */
	public static float runOut(final float x) {
		return x * (Float.floatToRawIntBits(1e-4f - x) >>> 31);
	}

	/** 1 when {@code x} > 0, else 0 (x ≥ 0: a swell's seconds), without an if (see {@link #runOut}) */
	public static float on(final float x) {
		return Float.floatToRawIntBits(0f - x) >>> 31;
	}

	/**
	 * A decay's level after {@code dt} seconds (1 without a decay: seconds 0),
	 * or a swell's still to come (0 without one): {@code level · 2^(−dt / seconds)},
	 * without an if (seconds 0 clamps the exponent instead of dividing by it).
	 * Whether a patch has a decay or a swell is its own, and switching patches
	 * took the branch the compiled render had never seen (see {@link #runOut}).
	 */
	public static float fall(final float level, final float dt, final float seconds, final float without) {
		final float o = on(seconds);
		return o * level * FastCalc.exp2(Math.max(-126f, -dt / Math.max(seconds, 1e-9f))) + (1f - o) * without;
	}
	/** Swell half-time in seconds: 10 ms next to the centre … 3 s at 1. */
	public static final float SWELL_SHORTEST = .01f, SWELL_SPAN = 300f;

	private Contour() {}

	/** The decay side as the old Decay fader (0 shortest … 1 longest), or −1 off it. */
	public static float decayPos(final float c) {
		return c <= DECAY_END ? Math.max(0f, c) / DECAY_END : -1f;
	}

	/** The swell's half-time in seconds, 0 off it. */
	public static float swellSeconds(final float c) {
		if (!(c >= SWELL_START)) return 0;
		final float w = Math.min(1f, (c - SWELL_START) / (1f - SWELL_START));
		return SWELL_SHORTEST * (float) Math.pow(SWELL_SPAN, w);
	}

	/** Contour for an old Decay fader value (patch format 19 and before; 0 = off). */
	public static float fromDecay(final float old) {
		return old > 0 ? DECAY_END * Math.min(old, 1f) : .5f;
	}

	/** Value text: "↓ 120 ms" (decay: the half-life given), "↑ 1.2 s"
	 * (swell: its half-time), "Off" between. */
	public static String label(final float c, final float decaySeconds) {
		if (decayPos(c) >= 0) return "↓ " + seconds(decaySeconds);
		final float s = swellSeconds(c);
		return s > 0 ? "↑ " + seconds(s) : "Off";
	}

	private static String seconds(final float t) {
		if (t < .9995f) return Math.round(t * 1000) + " ms"; // never "1000 ms"
		return String.format(java.util.Locale.ROOT, "%.1f s", t);
	}
}
