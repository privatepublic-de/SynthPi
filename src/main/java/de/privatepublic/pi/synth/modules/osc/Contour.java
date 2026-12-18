package de.privatepublic.pi.synth.modules.osc;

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
		if (t < 1) return Math.round(t * 1000) + " ms";
		return String.format(java.util.Locale.ROOT, "%.1f s", t);
	}
}
