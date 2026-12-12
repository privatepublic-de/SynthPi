package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.P;

/**
 * Lookahead peak limiter for the master output, stereo linked.
 * <p>
 * The signal is delayed by the attack time; the gain it needs (ceiling / peak)
 * is known that long before the sample comes out. The gain is the minimum of
 * what the samples in the window need (a sliding minimum), released slowly
 * (one pole), then averaged over the attack length (a box filter): the ramp
 * down starts one attack time early and reaches the needed gain exactly when
 * the peak leaves the delay, so no sample comes out above the ceiling. The
 * old limiter followed the level with a 2 ms attack and no lookahead: fast
 * peaks, such as a dense reverb tail's, went past it to the soft clip.
 * <p>
 * Allocation-free after construction: the delay, the box filter and the
 * sliding minimum's queue are preallocated rings.
 */
public class Limiter implements IProcessor {

	private static final float CEILING = 1f;

	private final int look;
	private final float release;
	// delay line, one ring per channel
	private final float[] dl, dr;
	// box filter over the released gain
	private final float[] box;
	private double boxSum;
	private final double invLook;
	// sliding minimum of the needed gain over look + 1 samples (monotonic queue)
	private final float[] qVal;
	private final long[] qPos;
	private int qHead, qTail;
	private long pos;
	private int w;
	private float env = 1f;

	public Limiter(float attackMS, float releaseMS) {
		look = Math.max(1, Math.round(attackMS * P.SAMPLE_RATE_HZ * 0.001f));
		release = (float) Math.pow(0.01, 1.0 / (releaseMS * P.SAMPLE_RATE_HZ * 0.001));
		dl = new float[look];
		dr = new float[look];
		box = new float[look];
		java.util.Arrays.fill(box, 1f);
		boxSum = look;
		invLook = 1.0 / look;
		qVal = new float[look + 2];
		qPos = new long[look + 2];
	}

	/** Latency in samples. */
	public int latency() {
		return look;
	}

	@Override
	public void process(final int bufferLen, final float[][] input) {
		final float[] outL = input[0], outR = input[1];
		final int cap = qVal.length;
		float minGain = 1f;
		for (int i = 0; i < bufferLen; i++) {
			final float l = outL[i], r = outR[i];
			final float peak = Math.max(Math.abs(l), Math.abs(r));
			// NaN counts as no reduction: a broken stage stays visible downstream
			final float need = peak > CEILING ? CEILING / peak : 1f;
			// push: drop queued values no smaller than this one (qTail: one past the last)
			while (qTail != qHead) {
				final int last = qTail == 0 ? cap - 1 : qTail - 1;
				if (qVal[last] < need) break;
				qTail = last;
			}
			qVal[qTail] = need;
			qPos[qTail] = pos;
			if (++qTail == cap) qTail = 0;
			// pop what fell out of the window [pos - look, pos]
			while (qPos[qHead] < pos - look) {
				if (++qHead == cap) qHead = 0;
			}
			final float hold = qVal[qHead];
			// instant down, slow up
			env = hold < env ? hold : hold + release * (env - hold);
			boxSum += env - box[w];
			box[w] = env;
			float g = (float) (boxSum * invLook);
			if (g > 1f) g = 1f;
			if (g < minGain) minGain = g;
			// delayed output
			final float ol = dl[w], or = dr[w];
			dl[w] = l;
			dr[w] = r;
			outL[i] = ol * g;
			outR[i] = or * g;
			if (++w == look) {
				w = 0;
				boxSum = 0; // re-sum once per lap against float drift
				for (int k = 0; k < look; k++) boxSum += box[k];
			}
			pos++;
		}
		// the Out strip's LIM display reads it as an envelope over 1.0
		P.limiterReductionValue = minGain < 1f ? 1f / minGain : 1f;
	}
}
