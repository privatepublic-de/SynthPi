package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;

/**
 * Bass booster ported from the MK2 branch: a broad (Q 1/3) 80 Hz band-pass of
 * the voice mix, added back on top of the dry signal scaled by
 * {@link P#BASS_BOOSTER_LEVEL} (linear 0..1). MK2 ran it on the mono voice
 * sum; here each stereo channel gets its own filter so spread is preserved.
 * Allocation-free; skipped entirely while the level is 0.
 */
public class BassBooster implements IProcessor {

	private static final float FREQ = 80f;
	private static final float Q = 1 / 3f;

	private final StateVariableFilter left = new StateVariableFilter(FilterType.BANDPASS, FREQ, Q);
	private final StateVariableFilter right = new StateVariableFilter(FilterType.BANDPASS, FREQ, Q);

	@Override
	public void process(final int bufferLen, final float[][] buffers) {
		final float depth = P.VAL[P.BASS_BOOSTER_LEVEL];
		if (depth <= 0) {
			return;
		}
		final float[] l = buffers[0];
		final float[] r = buffers[1];
		for (int i = 0; i < bufferLen; i++) {
			l[i] += left.processSample(l[i]) * depth;
			r[i] += right.processSample(r[i]) * depth;
		}
	}
}
