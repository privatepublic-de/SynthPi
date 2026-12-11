package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Chorus on the mono sum (high-passed at 100 Hz). Two modes:
 * <ul>
 * <li>Classic: one tap per side, 0..25 ms swept by a slow sine (fixed
 * 0.067 Hz, {@code CHORUS_LFO_RATE}), the right tap inverted.</li>
 * <li>Ensemble ({@code CHORUS_ENSEMBLE}): three taps around 7 ms, each moved
 * by a slow (0.63 Hz) and a fast (5.9 Hz) sine, the taps 120° apart, as in
 * the string-machine ensembles: L = tap 1 + ½ tap 2, R = tap 3 + ½ tap 2.
 * The pitch wobbles of the taps mostly cancel in the sum and leave the
 * shimmer.</li>
 * </ul>
 * Chorus (wet) sets the taps' level (v², format 10), the dry signal goes 1 → ½. Rate
 * scales the mode's LFO rates ×⅛ … ×8 (centre ×1), Depth its delay
 * swings ×0 … ×2 (centre ×1, the sweep then reaching 0..50 ms): the centre
 * of both is the sound before they existed.
 */
public class Chorus implements IProcessor {

	private final float[] delayLineL;
	private final float[] delayLineR;
	private final int delayLineSize;
	/** the classic sweep's travel at Depth ×1 (the line is twice as long, for ×2) */
	private final int sweepSpan;
	private final float feedback = 0;//.4f;
	private final LFO lfo;
	private StateVariableFilter highpass = new StateVariableFilter(FilterType.HIGHPASS, 100, 0);
	
	public Chorus(float maxDelayMS) {
		sweepSpan = (int)(maxDelayMS/P.MILLIS_PER_SAMPLE_FRAME) - 2;
		delayLineSize = (int)(2*maxDelayMS/P.MILLIS_PER_SAMPLE_FRAME);
		delayLineL = new float[delayLineSize+2];
		delayLineR = new float[delayLineSize+2];
//		P.VAL[P.CHORUS_LFO_RATE] = 1/4f;
//		P.VALX[P.CHORUS_LFO_RATE] =  (float) Math.pow(P.VAL[P.CHORUS_LFO_RATE], 4);
//		P.VAL[P.CHORUS_LFO_TYPE] = 0;
//		P.set(P.CHORUS_LFO_RATE, 1/4f);
//		P.set(P.CHORUS_LFO_TYPE, 0);
		lfo = new LFO(P.CHORUS_LFO_RATE, P.CHORUS_LFO_TYPE);
	}
	
	
	
	// ensemble: delay base / slow / fast depth in samples, sine rates per sample
	private static final int SIN_SIZE = 4096;
	private static final float[] SIN = new float[SIN_SIZE];
	static {
		for (int i = 0; i < SIN_SIZE; i++) SIN[i] = (float) Math.sin(2 * Math.PI * i / SIN_SIZE);
	}
	private static final float ENS_BASE_MS = 7f, ENS_SLOW_MS = 1.3f, ENS_FAST_MS = 0.12f;
	private static final float ENS_SLOW_HZ = 0.63f, ENS_FAST_HZ = 5.9f;
	private static final float ENS_GAIN = 0.75f;
	private final float ensBase = ENS_BASE_MS / P.MILLIS_PER_SAMPLE_FRAME;
	private final float ensSlow = ENS_SLOW_MS / P.MILLIS_PER_SAMPLE_FRAME;
	private final float ensFast = ENS_FAST_MS / P.MILLIS_PER_SAMPLE_FRAME;
	private final float slowInc = ENS_SLOW_HZ / P.SAMPLE_RATE_HZ, fastInc = ENS_FAST_HZ / P.SAMPLE_RATE_HZ;
	private float slowPhase, fastPhase, ensSlowK, ensFastK;

	/** Rate fader → factor on the LFO rates: 8^(2v−1) */
	public static float rateFactor(final float v) {
		return (float) Math.pow(8, 2 * v - 1);
	}

	/** Depth fader → factor on the delay swings: 2v */
	public static float depthFactor(final float v) {
		return 2 * v;
	}

	/** the slow LFO's rate in Hz, for the fader label */
	public static float rateHz(final boolean ensemble, final float v) {
		final float base = ensemble ? ENS_SLOW_HZ
			: LFO.LOW_FREQ * (float) Math.pow(LFO.HI_FREQ / LFO.LOW_FREQ, 1 / 12f); // CHORUS_LFO_RATE
		return base * rateFactor(v);
	}

	/** the slow delay swing in ms (±), for the fader label */
	public static float depthMs(final boolean ensemble, final float v) {
		return (ensemble ? ENS_SLOW_MS : 12.5f) * depthFactor(v);
	}

	float wet, dry, in1, in2, sampleval, modval, lfoval, readindexL, readindexR, outL, outR;
	int indexBaseL, indexBaseR, writeIndex;
	float[] bufL, bufR;
	
	public void process(final int bufferLen, final float[][] buffers) {
		wet = P.VAL[P.CHORUS_DEPTH] * P.VAL[P.CHORUS_DEPTH]; // v² (format 10; was v)
		dry = 1-wet*.5f;
		bufL = buffers[0];
		bufR = buffers[1];
		final float rate = rateFactor(P.VAL[P.CHORUS_RATE]);
		final float k = depthFactor(P.VAL[P.CHORUS_MOD_DEPTH]);
		lfo.rateScale = rate;
		if (P.IS[P.CHORUS_ENSEMBLE]) {
			ensemble(bufferLen, rate, k);
			lfo.nextBufferSlice(bufferLen); // the classic sweep keeps its phase
			return;
		}
		for (int i=0;i<bufferLen;i++) {
			in1 = bufL[i];
			in2 = bufR[i];
			sampleval = highpass.processSample((in1+in2)*.5f);
			if (++writeIndex==delayLineSize) {
				writeIndex=0;
			}
			lfoval = lfo.valueAt(i);
			modval = (1+lfoval)*.5f;
			
			readindexL = (writeIndex - sweep(modval, k));
			if (readindexL<0) {	readindexL += delayLineSize; }
			// clamp: a hair below 0 plus the line length rounds to delayLineSize (as in TapeDelay)
			indexBaseL = Math.min((int)readindexL, delayLineSize - 1);
			
			modval = (1+lfoval*-1)*.5f;
			readindexR = (writeIndex - sweep(modval, k));
			if (readindexR<0) {	readindexR += delayLineSize; }
			indexBaseR = Math.min((int)readindexR, delayLineSize - 1);
			
			delayLineL[writeIndex] = delayLineL[indexBaseL]*feedback + sampleval;
			delayLineR[writeIndex] = delayLineR[indexBaseR]*feedback + sampleval;
			if (writeIndex==0) {
				delayLineL[delayLineSize] = delayLineL[0];
				delayLineR[delayLineSize] = delayLineR[0];
			}
			outL = delayLineL[indexBaseL]*wet;
			outL += (delayLineL[indexBaseL+1]*wet-outL)*(readindexL-indexBaseL);
			outR = delayLineR[indexBaseR]*wet;
			outR += (delayLineR[indexBaseR+1]*wet-outR)*(readindexR-indexBaseR);
			bufL[i] = in1*dry+outL;
			bufR[i] = in2*dry-outR;
		}
		lfo.nextBufferSlice(bufferLen);
	}
	
	/** the sweep's delay in samples for an LFO position 0..1: 0..span at ×1;
	 * deeper swings centre on half their travel, so they never go below 0 */
	private float sweep(final float pos, final float k) {
		if (k == 1f) return sweepSpan * pos; // exactly as before Depth existed
		return sweepSpan * (.5f * Math.max(1f, k) + (pos - .5f) * k);
	}

	private void ensemble(final int bufferLen, final float rate, final float k) {
		final float g = wet * ENS_GAIN;
		final float sInc = slowInc * rate, fInc = fastInc * rate;
		ensSlowK = ensSlow * k;
		ensFastK = ensFast * k;
		for (int i = 0; i < bufferLen; i++) {
			in1 = bufL[i];
			in2 = bufR[i];
			sampleval = highpass.processSample((in1 + in2) * .5f);
			if (++writeIndex == delayLineSize) {
				writeIndex = 0;
			}
			// both lines, so a switch back to the classic mode finds them filled
			delayLineL[writeIndex] = sampleval;
			delayLineR[writeIndex] = sampleval;
			if (writeIndex == 0) {
				delayLineL[delayLineSize] = delayLineL[0];
				delayLineR[delayLineSize] = delayLineR[0];
			}
			if ((slowPhase += sInc) >= 1f) slowPhase -= 1f;
			if ((fastPhase += fInc) >= 1f) fastPhase -= 1f;
			final int s = (int) (slowPhase * SIN_SIZE), f = (int) (fastPhase * SIN_SIZE);
			final float t1 = tap(s, f);
			final float t2 = tap(s + SIN_SIZE / 3, f + SIN_SIZE / 3);
			final float t3 = tap(s + 2 * SIN_SIZE / 3, f + 2 * SIN_SIZE / 3);
			bufL[i] = in1 * dry + (t1 + .5f * t2) * g;
			bufR[i] = in2 * dry + (t3 + .5f * t2) * g;
		}
	}

	/** one ensemble tap: the line read at base + slow + fast delay (sine table indices) */
	private float tap(final int slowIx, final int fastIx) {
		final float d = ensBase + ensSlowK * SIN[slowIx & (SIN_SIZE - 1)] + ensFastK * SIN[fastIx & (SIN_SIZE - 1)];
		float r = writeIndex - d;
		if (r < 0) r += delayLineSize;
		final int b = Math.min((int) r, delayLineSize - 1);
		final float x = delayLineL[b];
		return x + (delayLineL[b + 1] - x) * (r - b);
	}

}
