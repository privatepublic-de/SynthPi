package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Clean stereo digital delay with independent left/right tap times
 * (feedback scaled per side so both decay at the same rate).
 * Sonically contrasted with {@link TapeDelay}: self-feedback per channel
 * (no ping-pong cross-fed loop), and {@code DELAY_RATE} drives the left
 * tap while {@code DELAY_RATE_RIGHT} drives the right tap, giving wide
 * stereo placement when the two rates differ.
 *
 * <p>Per-buffer linear rate ramping avoids zipper noise on rate changes.
 * A future phase will move the rate update to {@link #controlTick()} for
 * finer-grained crossfading.
 */
public class DigitalDelay extends DelayBase {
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

	private float lastrateL = 0;
	private float lastrateR = 0;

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
		lastrateL = 0;
		lastrateR = 0;
	}

	@Override
	public void process(final int bufferLen, final float[][] buffers) {
		final int size = P.IS[P.DELAY_SYNC] ? delayLineSize : freeSize;
		final int under = size-1;
		if (writeIndex >= size) writeIndex = 0;
		// the line shrinks when Sync goes off (2.5 s → 2 s): a read head still
		// further back than the new line went below index 0 (crashed the audio thread)
		if (!(lastrateL <= under)) lastrateL = under;
		if (!(lastrateR <= under)) lastrateR = under;
		final float feedback = ModMatrix.global01(P.VAL[P.DELAY_FEEDBACK], ModMatrix.G_DELAY_FEEDBACK);
		final float lfoAdd = LFO.GLOBAL.bufferedValueAt(0) * P.VAL[P.MOD_AMOUNT_BASE] * ModMatrix.G[DT + ModMatrix.C_LFO1]
				+ LFO.GLOBAL2.bufferedValueAt(0) * P.VAL[P.LFO2_AMOUNT_BASE] * ModMatrix.G[DT + ModMatrix.C_LFO2]
					+ P.TURING_GLOBAL * ModMatrix.G[DT + ModMatrix.C_TURING];
		final float pressAdd = P.CHANNEL_PRESSURE * ModMatrix.G[DT + ModMatrix.C_PRESS];
		final float wheelAdd = P.VAL[P.MOD_WHEEL] * ModMatrix.G[DT + ModMatrix.C_WHEEL];
		final int limit = rateLimit(freeUnder, under);
		final float baseL  = baseRate(P.DELAY_RATE, freeUnder, under);
		final float baseR  = baseRate(P.DELAY_RATE_RIGHT, freeUnder, under);
		final float rateL  = Math.max(1f, Math.min(limit, baseL + baseL*0.5f*(lfoAdd + pressAdd + wheelAdd)));
		final float rateR  = Math.max(1f, Math.min(limit, baseR + baseR*0.5f*(lfoAdd + pressAdd + wheelAdd)));
		// Same feedback per repeat on both sides made the longer side fade
		// slower in time: with Right at 1.5× Left the tail ended 7-17 dB
		// right-heavy. Each side's feedback is scaled to its own time so both
		// lose the same dB per second; the knob holds for the mean time.
		final float refRate = (rateL + rateR) * .5f;
		final float feedbackL = (float) Math.pow(feedback, rateL / refRate);
		final float feedbackR = (float) Math.pow(feedback, rateR / refRate);
		final float deltaL = (rateL - lastrateL) / bufferLen;
		final float deltaR = (rateR - lastrateR) / bufferLen;
		final float mix = ModMatrix.global01(P.VAL[P.DELAY_WET], ModMatrix.G_DELAY_MIX);
		final float wet = mix * mix; // v² (format 10; was v)
		final float wetInv = 1-wet;
		final float[] bufL = buffers[0];
		final float[] bufR = buffers[1];
		float in1, in2, readindexL, readindexR, indexFractL, indexFractR;
		float valL0, valL1, valR0, valR1, outL, outR;
		int indexBaseL, indexBaseR;
		for (int i=0;i<bufferLen;i++) {
			in1 = bufL[i];
			in2 = bufR[i];
			// past the end: 0, without a branch (the line's first wrap, ~2 s into a
			// session, threw the compiled code away: Pi 4B, 2026-12-20)
			final int wn = writeIndex + 1;
			writeIndex = wn & ((wn - size) >> 31);
			readindexL = (writeIndex - lastrateL);
			if (readindexL<0) readindexL += size;
			readindexR = (writeIndex - lastrateR);
			if (readindexR<0) readindexR += size;
			// clamp: a hair below 0 plus the line length rounds to the line length (as in TapeDelay)
			indexBaseL = Math.min((int)readindexL, under);
			indexFractL = readindexL - indexBaseL;
			indexBaseR = Math.min((int)readindexR, under);
			indexFractR = readindexR - indexBaseR;
			final int indexBase1L = (indexBaseL + 1) & ((indexBaseL + 1 - size) >> 31);
			final int indexBase1R = (indexBaseR + 1) & ((indexBaseR + 1 - size) >> 31);
			valL0 = delayLineL[indexBaseL];
			valL1 = delayLineL[indexBase1L];
			valR0 = delayLineR[indexBaseR];
			valR1 = delayLineR[indexBase1R];
			final float tappedL = valL0 + (valL1-valL0)*indexFractL;
			final float tappedR = valR0 + (valR1-valR0)*indexFractR;
			// self-feedback (per-channel), input mixed in mono-sum to feed both lines
			final float inSum = in1 + in2;
			delayLineL[writeIndex] = bound(inSum + tappedL*feedbackL) + DC_OFFSET;
			delayLineR[writeIndex] = bound(inSum + tappedR*feedbackR) + DC_OFFSET;
			outL = tappedL*wet;
			outR = tappedR*wet;
			bufL[i] = in1*wetInv+outL;
			bufR[i] = in2*wetInv+outR;
			lastrateL += deltaL;
			lastrateR += deltaR;
		}
		lastrateL = rateL;
		lastrateR = rateR;
	}
}
