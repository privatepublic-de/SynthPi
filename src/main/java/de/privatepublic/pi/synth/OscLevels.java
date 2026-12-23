package de.privatepublic.pi.synth;

/**
 * The oscillators' levels (patches/OSCLEVELS.md): Level 1 and Level 2, each
 * {@code 0.75 · v⁴}, and the equal-power crossfade between them that a slot on
 * OSC 1·2 (ModMatrix.T_MIX) and CC 8 turn. Until patch format 26 the levels
 * were one mix ({@link P#OSC_1_2_MIX}) and one Gain ({@link P#OSC_GAIN_V26}).
 */
public final class OscLevels {

	/** gain of a level, a VA sub's too, at the fader's top */
	public static final float TOP = .75f;
	/** v⁴ of the old default Gain (.8): where the VA sub in OSC 1's ring
	 * carrier is as loud as it was before format 27 */
	public static final float SUB_CARRIER = 1f / .4096f;
	/** The crossfade's shift stays just inside ±1, a quarter turn: at exactly
	 * ±1 both parts of a pair with one level at 0 would vanish. */
	public static final float SHIFT_MAX = .999999f;

	private OscLevels() {}

	/** the fader position with gain {@code g} */
	public static float fader(final double g) {
		return (float) Math.sqrt(Math.sqrt(Math.max(0, g) / TOP));
	}

	/** Both gains after a crossfade by {@code shift} (−1..1: towards OSC 1,
	 * towards OSC 2). AnalogSynthVoice has the same inline. */
	public static double[] shifted(final double g1, final double g2, final double shift) {
		final double t = Math.PI * .5 * Math.max(-SHIFT_MAX, Math.min(SHIFT_MAX, shift));
		final double c = Math.cos(t), s = Math.sin(t);
		final double x = Math.max(0, g1 * c - g2 * s), y = Math.max(0, g1 * s + g2 * c);
		final double k = Math.sqrt(g1 * g1 + g2 * g2) / (Math.sqrt(x * x + y * y) + 1e-20);
		return new double[] { x * k, y * k };
	}

	/** Sets both levels of {@code v} to what the old mix and Gain gave; exactly 0 at the mix's ends. */
	public static void setMix(final float[] v, final float mix, final float gain) {
		v[P.OSC1_LEVEL] = side(1 - mix, gain);
		v[P.OSC2_LEVEL] = side(mix, gain);
	}

	private static float side(final float pos, final float gain) {
		return pos <= 0 ? 0f : Math.min(1f, (float) (gain * Math.sqrt(Math.sqrt(P.mixGain(pos)))));
	}

	/** A sub's fader before format 27 (linear, times Gain⁴) as today's (v⁴). */
	public static float subFrom26(final float sub, final float gain) {
		return (float) (gain * Math.sqrt(Math.sqrt(Math.max(0f, sub))));
	}

	/** Patch format 26 → 27. */
	static void from26(final float[] v) {
		final float gain = v[P.OSC_GAIN_V26];
		setMix(v, v[P.OSC_1_2_MIX], gain);
		v[P.OSC_SUB_VOLUME] = subFrom26(v[P.OSC_SUB_VOLUME], gain);
		v[P.OSC2_SUB_VOLUME] = subFrom26(v[P.OSC2_SUB_VOLUME], gain);
	}

	// what the crossfade control set last, and the power it shares out
	private static float set1 = -1, set2 = -1;
	private static double power;

	/** The crossfade control (CC 8): both levels to position {@code pos}, their
	 * power kept, also where one level alone can't reach it (it is remembered
	 * until a level is set otherwise). */
	public static synchronized void crossfade(final float pos) {
		final float v1 = P.TARGET_VAL[P.OSC1_LEVEL], v2 = P.TARGET_VAL[P.OSC2_LEVEL];
		if (v1 != set1 || v2 != set2) power = Math.hypot(v1 * v1 * v1 * v1, v2 * v2 * v2 * v2);
		final float root = (float) Math.sqrt(Math.sqrt(power));
		set1 = side(1 - pos, root);
		set2 = side(pos, root);
		P.set(P.OSC1_LEVEL, set1);
		P.set(P.OSC2_LEVEL, set2);
	}
}
