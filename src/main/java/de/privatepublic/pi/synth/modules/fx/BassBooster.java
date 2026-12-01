package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;

/**
 * Bass booster ported from the MK2 branch: an 80 Hz band-pass of the voice
 * mix, added back on top of the dry signal scaled by
 * {@link P#BASS_BOOSTER_LEVEL} (linear 0..1). MK2 ran it on the mono voice
 * sum; here each stereo channel gets its own filter so spread is preserved.
 *
 * <p>The "Q" of 1/3 goes into the SVF's resonance control, not a true Q: the
 * result is a resonant bump, +10 dB at 80 Hz at level 0.5 and +14.6 dB at 1
 * (+3.6 dB at 200 Hz, +1 dB at 400 Hz). Kept as is, since the MK2 patches
 * were voiced with it. MK2 had 6 dB more output headroom and a limiter before
 * the master volume to absorb that; here a level trim of 1/(1 + level)
 * (−6 dB at full) gives that headroom back instead, so the tonal balance stays
 * and bass-heavy patches get quieter rather than running into the limiter.
 *
 * <p>Allocation-free; skipped while the level is 0 (once the trim is back at 1).
 */
public class BassBooster implements IProcessor {

	private static final float FREQ = 80f;
	private static final float Q = 1 / 3f;

	private final StateVariableFilter left = new StateVariableFilter(FilterType.BANDPASS, FREQ, Q);
	private final StateVariableFilter right = new StateVariableFilter(FilterType.BANDPASS, FREQ, Q);

	/** trim of the previous buffer: each buffer ramps from it, no steps on level changes */
	private float trim = 1f;

	@Override
	public void process(final int bufferLen, final float[][] buffers) {
		final float depth = Math.max(P.VAL[P.BASS_BOOSTER_LEVEL], 0f);
		final float target = 1f / (1f + depth);
		if (depth == 0 && trim == 1f) {
			return;
		}
		final float[] l = buffers[0];
		final float[] r = buffers[1];
		float g = trim;
		final float step = (target - g) / bufferLen;
		for (int i = 0; i < bufferLen; i++) {
			g += step;
			l[i] = (l[i] + left.processSample(l[i]) * depth) * g;
			r[i] = (r[i] + right.processSample(r[i]) * depth) * g;
		}
		trim = target;
	}
}
