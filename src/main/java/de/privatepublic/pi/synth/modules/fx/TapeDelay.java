package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Tape-style delay: master's original {@link Delay} algorithm with
 * cross-channel feedback (left feeds right, right feeds left) producing
 * a ping-pong character, plus a slow per-sample exponential rate
 * approach that gives audible varispeed pitch-shift when the delay-time
 * knob moves — the "tape stretching" sound. Linear interpolation
 * between adjacent samples smooths the moving read head.
 */
public class TapeDelay extends DelayBase {
	/** the global modulation table's Delay Time row */
	private static final int DT = ModMatrix.G_DELAY_TIME * ModMatrix.W;


	private static final float DC_OFFSET = 1.0E-25f;
	private final int delayLineSize = (int)(P.SAMPLE_RATE_HZ*LINE_SECONDS);
	private final int delayLineSizeUnder = delayLineSize-1;
	/** Free (unsynced) the line wraps at its old 2 s, so free delays compute
	 * exactly as before it grew (read positions round alike). */
	private final int freeSize = (int)(P.SAMPLE_RATE_HZ*FREE_SECONDS);
	private final int freeUnder = freeSize-1;
	private final float[] delayLineL = new float[delayLineSize];
	private final float[] delayLineR = new float[delayLineSize];
	private int writeIndex = 0;

	// Per-sample one-pole coefficient on the rate. Half-time is
	// ln(0.5)/ln(1-coeff) samples; with 0.00005 at 48 kHz that's
	// ~290 ms, so a knob jerk yields a ~600 ms audible glissando
	// before settling — close to vintage tape character.
	private static final float RATE_APPROACH_COEFF = 0.00005f;

	private float lastrate = 0;

	@Override
	public void initPatch() {
		java.util.Arrays.fill(delayLineL, 0);
		java.util.Arrays.fill(delayLineR, 0);
		afterClear();
	}

	private final float[][] lines = { delayLineL, delayLineR };

	@Override
	public float[][] lines() {
		return lines;
	}

	@Override
	public void afterClear() {
		writeIndex = 0;
		lastrate = 0;
	}

	@Override
	public void process(final int bufferLen, final float[][] buffers) {
		final int size = P.IS[P.DELAY_SYNC] ? delayLineSize : freeSize;
		final int under = size-1;
		if (writeIndex >= size) writeIndex = 0;
		// the line shrinks when Sync goes off (2.5 s → 2 s): a read head still
		// further back than the new line went below index 0 (crashed the audio thread)
		if (!(lastrate <= under)) lastrate = under;
		final float feedback = ModMatrix.global01(P.VAL[P.DELAY_FEEDBACK], ModMatrix.G_DELAY_FEEDBACK);
		final float baseRate = baseRate(P.DELAY_RATE, freeUnder, under);
		final float targetRate = Math.max(1f, Math.min(rateLimit(freeUnder, under),
				baseRate + baseRate*0.5f*(LFO.GLOBAL.bufferedValueAt(0) * P.VAL[P.MOD_AMOUNT_BASE] * ModMatrix.G[DT + ModMatrix.C_LFO1]
					+ LFO.GLOBAL2.bufferedValueAt(0) * P.VAL[P.LFO2_AMOUNT_BASE] * ModMatrix.G[DT + ModMatrix.C_LFO2]
					+ P.TURING_GLOBAL * ModMatrix.G[DT + ModMatrix.C_TURING])
				+ baseRate*0.5f*P.CHANNEL_PRESSURE*ModMatrix.G[DT + ModMatrix.C_PRESS]
				+ baseRate*0.5f*P.VAL[P.MOD_WHEEL]*ModMatrix.G[DT + ModMatrix.C_WHEEL]));
		final float mix = ModMatrix.global01(P.VAL[P.DELAY_WET], ModMatrix.G_DELAY_MIX);
		final float wet = mix * mix; // v² (format 10; was v)
		final float wetInv = 1-wet;
		final float[] bufL = buffers[0];
		final float[] bufR = buffers[1];
		float in1, in2, readindex, indexFract, feedbackL, feedbackR, out1, out2, valR0, valR1, valL0, valL1;
		int indexBase;
		for (int i=0;i<bufferLen;i++) {
			in1 = bufL[i];
			in2 = bufR[i];
			// past the end: 0, without a branch (the line's first wrap, ~2 s into a
			// session, threw the compiled code away: Pi 4B, 2026-12-20)
			final int wn = writeIndex + 1;
			writeIndex = wn & ((wn - size) >> 31);
			readindex = (writeIndex - lastrate);
			if (readindex<0) readindex += size;
			// a read position a hair below 0 plus the line length rounds to
			// exactly the line length in float: clamp (crashed the audio thread)
			indexBase = Math.min((int)readindex, under);
			indexFract = readindex-indexBase;
			final int indexBase1 = (indexBase + 1) & ((indexBase + 1 - size) >> 31);
			valL0 = delayLineL[indexBase];
			valL1 = delayLineL[indexBase1];
			valR0 = delayLineR[indexBase];
			valR1 = delayLineR[indexBase1];
			feedbackL = valR0*feedback;
			feedbackL += (valR1*feedback-feedbackL)*indexFract;
			feedbackR = valL0*feedback;
			feedbackR += (valL1*feedback-feedbackR)*indexFract;
			delayLineL[writeIndex] = bound(feedbackL+in1+in2)+DC_OFFSET;
			delayLineR[writeIndex] = bound(feedbackR)+DC_OFFSET;
			out1 = valL0*wet;
			out1 += (valL1*wet-out1)*indexFract;
			out2 = valR0*wet;
			out2 += (valR1*wet-out2)*indexFract;
			bufL[i] = in1*wetInv+out1;
			bufR[i] = in2*wetInv+out2;
			// Per-sample one-pole approach toward targetRate. The slow
			// glide is what makes the moving read head produce audible
			// pitch-shift; reaching the target instantly would just
			// teleport the read position and click.
			lastrate += (targetRate - lastrate) * RATE_APPROACH_COEFF;
		}
	}
}
