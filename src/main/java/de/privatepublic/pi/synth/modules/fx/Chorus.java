package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.ChorusType;
import de.privatepublic.pi.synth.P.FilterType;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Chorus on the mono sum (high-passed at 100 Hz). Three types ({@code CHORUS_TYPE}):
 * <ul>
 * <li>Sweep: one tap per side, 0..25 ms swept by a slow sine (fixed
 * 0.067 Hz, {@code CHORUS_LFO_RATE}), the right tap inverted.</li>
 * <li>Ensemble: three taps around 7 ms, each moved
 * by a slow (0.63 Hz) and a fast (5.9 Hz) sine, the taps 120° apart, as in
 * the string-machine ensembles: L = tap 1 + ½ tap 2, R = tap 3 + ½ tap 2.
 * The pitch wobbles of the taps mostly cancel in the sum and leave the
 * shimmer.</li>
 * <li>Flanger: one tap per side swept by a triangle between
 * {@value #FL_MIN_MS} ms and {@value #FL_MIN_MS} × {@value #FL_RANGE}^Depth
 * ms (2 ms at the centre), exponentially, so the notches move evenly in
 * pitch; the right side 90° behind the left. Each side feeds its tap back
 * ({@code CHORUS_FEEDBACK}, bipolar: up to ±{@value #FLANGER_MAX_FEEDBACK};
 * positive rings like a jet, negative sounds hollow), the wet level trimmed
 * by 1 − ½|feedback| against the resonance.</li>
 * </ul>
 * Chorus (wet) sets the taps' level (v², format 10), the dry signal goes 1 → ½. Rate
 * scales the mode's LFO rates ×⅛ … ×8 (centre ×1), Depth its delay
 * swings ×0 … ×2 (centre ×1, the sweep then reaching 0..50 ms): the centre
 * of both is the sound before they existed.
 */
public class Chorus implements IProcessor, Clearable {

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
		lines = new float[][] { delayLineL, delayLineR };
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

	// flanger: sweep from FL_MIN_MS to FL_MIN_MS · FL_RANGE^Depth, at FL_HZ × Rate
	private static final float FL_MIN_MS = 0.2f, FL_RANGE = 10f, FL_HZ = 0.2f;
	/** the Flanger's feedback at either end of its fader */
	public static final float FLANGER_MAX_FEEDBACK = 0.9f;
	private final float flMin = FL_MIN_MS / P.MILLIS_PER_SAMPLE_FRAME;
	private final float flInc = FL_HZ / P.SAMPLE_RATE_HZ;
	private float flPhase;
	/** values smaller than this vanish when it is added and taken away again:
	 * the feedback tail ends in zeros, not in slow denormals */
	private static final float FLUSH = 1e-10f; // flushes below ~1e-17 (-340 dB)

	/** Rate fader → factor on the LFO rates: 8^(2v−1) */
	public static float rateFactor(final float v) {
		return (float) Math.pow(8, 2 * v - 1);
	}

	/** Depth fader → factor on the delay swings: 2v */
	public static float depthFactor(final float v) {
		return 2 * v;
	}

	/** the (slow) LFO's rate in Hz, for the fader label */
	public static float rateHz(final ChorusType type, final float v) {
		final float base;
		switch (type) {
		case ENSEMBLE: base = ENS_SLOW_HZ; break;
		case FLANGER: base = FL_HZ; break;
		default: base = LFO.LOW_FREQ * (float) Math.pow(LFO.HI_FREQ / LFO.LOW_FREQ, 1 / 12f); // CHORUS_LFO_RATE
		}
		return base * rateFactor(v);
	}

	/** for the fader label: the slow delay swing in ms (±); the Flanger's longest delay */
	public static float depthMs(final ChorusType type, final float v) {
		switch (type) {
		case ENSEMBLE: return ENS_SLOW_MS * depthFactor(v);
		case FLANGER: return flangerMaxMs(depthFactor(v));
		default: return 12.5f * depthFactor(v);
		}
	}

	/** the Flanger sweep's top in ms for a Depth factor */
	private static float flangerMaxMs(final float k) {
		return FL_MIN_MS * (float) Math.pow(FL_RANGE, k);
	}

	/** the Flanger's feedback, −0.9 … 0.9, for a fader value */
	public static float flangerFeedback(final float v) {
		return Math.max(-1f, Math.min(1f, 2 * v - 1)) * FLANGER_MAX_FEEDBACK;
	}

	float wet, dry, in1, in2, sampleval, modval, lfoval, readindexL, readindexR, outL, outR;
	int indexBaseL, indexBaseR, writeIndex;
	float[] bufL, bufR;
	
	public void process(final int bufferLen, final float[][] buffers) {
		final float mix = ModMatrix.global01(P.VAL[P.CHORUS_DEPTH], ModMatrix.G_CHORUS_MIX);
		wet = mix * mix; // v² (format 10; was v)
		dry = 1-wet*.5f;
		bufL = buffers[0];
		bufR = buffers[1];
		final float rate = rateFactor(ModMatrix.global01(P.VAL[P.CHORUS_RATE], ModMatrix.G_CHORUS_RATE));
		final float k = depthFactor(ModMatrix.global01(P.VAL[P.CHORUS_MOD_DEPTH], ModMatrix.G_CHORUS_DEPTH));
		lfo.rateScale = rate;
		switch (P.VAL_CHORUS_TYPE) {
		case ENSEMBLE:
			ensemble(bufferLen, rate, k);
			lfo.nextBufferSlice(bufferLen); // the classic sweep keeps its phase
			return;
		case FLANGER:
			flanger(bufferLen, rate, k);
			lfo.nextBufferSlice(bufferLen);
			return;
		case SWEEP:
			break;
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
		return read(delayLineL, ensBase + ensSlowK * SIN[slowIx & (SIN_SIZE - 1)] + ensFastK * SIN[fastIx & (SIN_SIZE - 1)]);
	}

	/** a line read d samples behind the write index, linearly interpolated */
	private float read(final float[] line, final float d) {
		float r = writeIndex - d;
		if (r < 0) r += delayLineSize;
		final int b = Math.min((int) r, delayLineSize - 1);
		final float x = line[b];
		return x + (line[b + 1] - x) * (r - b);
	}

	/** the triangle 0..1..0 at a phase 0..1 */
	private static float triangle(final float phase) {
		final float t = 2 * (phase - (float) Math.floor(phase));
		return t < 1 ? t : 2 - t;
	}

	private void flanger(final int bufferLen, final float rate, final float k) {
		final float fb = flangerFeedback(ModMatrix.global01(P.VAL[P.CHORUS_FEEDBACK], ModMatrix.G_CHORUS_FEEDBACK));
		final float g = wet * (1 - .5f * Math.abs(fb));
		// the delays at the buffer's start and end (pow per buffer, not per
		// sample), straight between: the sweep's corner is a buffer's blur
		final float lnRange = k * (float) Math.log(FL_RANGE);
		final float inc = flInc * rate;
		final float end = flPhase + inc * bufferLen;
		final float dL0 = flMin * (float) Math.exp(lnRange * triangle(flPhase));
		final float dR0 = flMin * (float) Math.exp(lnRange * triangle(flPhase - .25f));
		final float dL1 = flMin * (float) Math.exp(lnRange * triangle(end));
		final float dR1 = flMin * (float) Math.exp(lnRange * triangle(end - .25f));
		final float stepL = (dL1 - dL0) / bufferLen, stepR = (dR1 - dR0) / bufferLen;
		flPhase = end - (float) Math.floor(end);
		for (int i = 0; i < bufferLen; i++) {
			in1 = bufL[i];
			in2 = bufR[i];
			sampleval = highpass.processSample((in1 + in2) * .5f);
			if (++writeIndex == delayLineSize) {
				writeIndex = 0;
			}
			// at least FL_MIN_MS behind: never the slot written now
			final float tapL = read(delayLineL, dL0 + stepL * i);
			final float tapR = read(delayLineR, dR0 + stepR * i);
			delayLineL[writeIndex] = (sampleval + fb * tapL + FLUSH) - FLUSH;
			delayLineR[writeIndex] = (sampleval + fb * tapR + FLUSH) - FLUSH;
			if (writeIndex == 0) {
				delayLineL[delayLineSize] = delayLineL[0];
				delayLineR[delayLineSize] = delayLineR[0];
			}
			bufL[i] = in1 * dry + tapL * g;
			bufR[i] = in2 * dry + tapR * g;
		}
	}

	private final float[][] lines;

	@Override
	public float[][] lines() {
		return lines;
	}

	@Override
	public void afterClear() {
		// the lines hold zeros: any index reads silence
	}

}
