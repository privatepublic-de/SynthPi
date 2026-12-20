package de.privatepublic.pi.synth.util;

public final class FastCalc {

	public static final float pow(final float a, final float b) {
		final long tmp = Double.doubleToLongBits(a);
		final long tmp2 = (long)(b * (tmp - 4606921280493453312L)) + 4606921280493453312L;
		return (float) Double.longBitsToDouble(tmp2);
	}
	
	public static final float ensureRange(final float val, final float min, final float max) {
		// without a branch (fmin / fmax on the Pi; NaN passes as before): a
		// clamp reached for the first time, a cutoff above 21.6 kHz on a high
		// key, threw the filter's compiled code away (Pi 4B, 2026-12-20)
		return Math.max(min, Math.min(max, val));
	}

	private static final float PI2 = (float) (2 * Math.PI);

	/** sin(2π q) for q in [0, 1): quadrant fold + degree-9 polynomial, |err| < 4e-6.
	 * The same polynomial as AdditiveOscillator's own copy (kept there, so the
	 * Additive engine's code stays as measured on the Pi). */
	public static float sin2pi(float q) {
		if (q >= 0.5f) q -= 1f;
		if (q > 0.25f) q = 0.5f - q;
		else if (q < -0.25f) q = -0.5f - q;
		final float x = PI2 * q;
		final float x2 = x * x;
		return x * (1f - x2 * (1f / 6f - x2 * (1f / 120f - x2 * (1f / 5040f - x2 * (1f / 362880f)))));
	}

	/** OSC 2's Pitch 2 ratio 2^x (P.PITCH2_OCTAVES): x clamped to ±32 octaves
	 * (no overflow for out-of-range depths), branch-free, continuous at whole
	 * octaves (the cubic ends at exactly 2), 1 at 0; relative error ~2e-4. */
	public static float exp2Pitch(final float x) {
		final float xc = Math.max(-32f, Math.min(32f, x));
		final float fl = (float) Math.floor(xc);
		final float f = xc - fl;
		final float p = 1f + f * (0.6951786f + f * (0.2261850f + f * 0.0786364f));
		return Float.intBitsToFloat(((int) fl + 127) << 23) * p;
	}

	/** 2^x for x <= 0 (and small positive x), relative error ~1e-4; 0 below 2^-126. */
	public static float exp2(final float x) {
		if (x < -126f) return 0f;
		final float fl = (float) Math.floor(x);
		final float f = x - fl;
		final float p = 1f + f * (0.6951786f + f * (0.2261850f + f * 0.0780237f));
		return Float.intBitsToFloat(((int) fl + 127) << 23) * p;
	}
	
}
