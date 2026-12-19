package de.privatepublic.pi.synth.modules.osc;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * Wavetable oscillator: reads two neighbouring frames of the selected wave set
 * (see {@link WaveTables}) in the pitch band of the current frequency and
 * crossfades them by the Wave position, with a level compensation so the
 * morph doesn't dip between dissimilar frames. Phase runs 0..1; the frequency
 * is clamped to 0..Nyquist before the band lookup.
 */
public class WaveTableOscillator extends OscillatorBase implements IPitchBendReceiver {

	private float phase = 0;
	/** Wave position apart from LFO 1 and Env 1, as the last chunk left it; NaN: start at the new value. */
	private float waveBlock = Float.NaN;
	/** The fader's, wheel's and pressure's part of it, smoothed: they move once an audio buffer. */
	private float waveSlow = 0;
	private static final float WAVE_SMOOTH_S = .005f;
	private final int wavesetparamindex;
	private final LFO lfo;
	private final LFO lfo2;

	// per-sample fallback (AnalogSynthVoice.USE_BUFFER_PATH = false)
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public WaveTableOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		wavesetparamindex = primaryOrSecondary?P.OSC1_WAVE_SET:P.OSC2_WAVE_SET;
		MidiHandler.registerReceiver(this);
	}

	@Override
	public float processSample1st(final int sampleNo, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		modEnvScratch[sampleNo] = modEnvelope.outValue;
		render1st(sampleNo, sampleNo + 1, vol, syncOnFrameBuffer, am_buffer, modEnvScratch, outScratch);
		return outScratch[sampleNo];
	}

	@Override
	public float processSample2nd(final int sampleNo, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		modEnvScratch[sampleNo] = modEnvelope.outValue;
		render2nd(sampleNo, sampleNo + 1, vol, syncOnFrameBuffer, am_buffer, modEnvScratch, outScratch);
		return outScratch[sampleNo];
	}

	/**
	 * Buffer-rate render for OSC 1. Caller must pre-render
	 * {@code modEnvBuf[i] = modEnvelope.nextValue()} so both oscillators see the
	 * same trajectory.
	 */
	public void processBuffer1st(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render1st(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	/**
	 * Buffer-rate render for OSC 2. Reads {@code am_buffer} and
	 * {@code syncOnFrameBuffer} filled by OSC 1 earlier in the same buffer.
	 */
	public void processBuffer2nd(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render2nd(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	// The two render loops are deliberately written out twice: one shared
	// per-sample helper measured slower on the Pi than the hoisted copies.

	private void render1st(final int from, final int to, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		// Hoist parameter reads — these don't change within an audio buffer.
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnvDepth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitchModEnv2Depth = P.VALXC[P.MOD_ENV2_PITCH_AMOUNT];
		final float pitchModPressDepth = P.VALXC[P.MOD_PRESS_PITCH_AMOUNT];
		final float pitchModKeyDepth = P.VALXC[P.MOD_KEY_PITCH1_AMOUNT];
		final float wfBase = P.VAL[P.OSC1_WAVE];
		final float wfDepth = P.VALXC[P.MOD_WAVE1_AMOUNT];
		final float wfModEnvDepth = P.VALXC[P.MOD_ENV1_WAVE_AMOUNT];
		final float wfEnv2Depth = P.VALXC[P.MOD_ENV2_WAVE1_AMOUNT];
		final float wfPressDepth = P.VALXC[P.MOD_PRESS_WAVE1_AMOUNT];
		final float wfKeyDepth = P.VALXC[P.MOD_KEY_WAVE1_AMOUNT];
		final float wfVelDepth = P.VALXC[P.MOD_VEL_WAVE1_AMOUNT];
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float wfLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_WAVE1_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_WAVE1_AMOUNT];
		final float env2v = env2Val;
		final float pressure = P.CHANNEL_PRESSURE;
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		final float wfWheelDepth = P.VALXC[P.MOD_WHEEL_WAVE1_AMOUNT];
		final float pitchWheelDepth = P.VALXC[P.MOD_WHEEL_PITCH1_AMOUNT];
		final int set = WaveTables.setIndex(P.VAL[wavesetparamindex]);
		final float[][][] frames = WaveTables.TABLES[set];
		final float[] comp = WaveTables.MORPH_COMP[set];
		final int frameMax = WaveTables.FRAME_MAX[set];
		final int frameMaxM1 = frameMax - 1;
		final int[] bandFor = WaveTables.BAND_FOR_HZ;
		final float nyq = WaveTables.NYQUIST;
		final float invSr = WaveTables.INV_SAMPLE_RATE;

		// Pull mutable instance state into locals so the JIT can keep them in registers.
		float effFreq = effectiveFrequency;
		float ph = phase;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		// What moves once an audio buffer (fader, wheel, pressure) is smoothed, and the sum
		// with what moves once a chunk (Env 2, LFO 2, Turing) ramps: steps would hiss.
		final float wfSlowTarget = wfBase + pressure*wfPressDepth + wh*wfWheelDepth;
		final boolean fresh = waveBlock != waveBlock;
		waveSlow = fresh ? wfSlowTarget : waveSlow + (wfSlowTarget - waveSlow) * Math.min(1f, (to - from) * invSr / WAVE_SMOOTH_S);
		final float wfTarget = waveSlow + env2v*wfEnv2Depth + kn*wfKeyDepth + nv*wfVelDepth + wfLfo2;
		float wfBlock = fresh ? wfTarget : waveBlock;
		final float wfStep = (wfTarget - wfBlock) / (to - from);
		waveBlock = wfTarget;

		for (int sampleNo=from; sampleNo<to; sampleNo++) {
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else if (effFreq > targetFreq) effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			final float modEnvVal = modEnvBuf[sampleNo];
			final float freq = effFreq * ((1 - lfoVal*modAmount*pitchDepth)
					+ modEnvVal*pitchModEnvDepth + env2v*pitchModEnv2Depth
					+ pressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth
					- pitchLfo2) * pitchBend;
			wfBlock += wfStep;
			final float waveform = wfBlock + lfoVal*modAmount*wfDepth + modEnvVal*wfModEnvDepth;
			final float pos = waveform > 0 ? (waveform < 1 ? waveform * frameMax : frameMax) : 0;
			final int wb = Math.min((int)pos, frameMaxM1);
			final float wf = pos - wb;
			final float f = freq > 0 ? (freq < nyq ? freq : nyq) : 0;
			final int band = bandFor[(int)f];
			final float[] t1 = frames[wb][band];
			final float[] t2 = frames[wb+1][band];
			final float x = ph * (t1.length - 1);
			final int ib = (int)x;
			final float fr = x - ib;
			float v1 = t1[ib];
			v1 += (t1[ib+1] - v1) * fr;
			float v2 = t2[ib];
			v2 += (t2[ib+1] - v2) * fr;
			final float val = (v1 + (v2 - v1) * wf) * (1 + comp[wb] * wf * (1 - wf));
			am_buffer[sampleNo] = val;
			final float inc = f * invSr;
			ph += inc;
			if (ph >= 1) {
				ph -= 1;
				syncOnFrameBuffer[sampleNo] = true;
				syncFrac[sampleNo] = ph / inc;
			}
			else {
				syncOnFrameBuffer[sampleNo] = false;
			}
			outBuf[sampleNo] = val * vol;
		}

		effectiveFrequency = effFreq;
		phase = ph;
	}

	private void render2nd(final int from, final int to, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnvDepth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitchModEnv2Depth = P.VALXC[P.MOD_ENV2_PITCH_AMOUNT];
		final float pitchModPressDepth = P.VALXC[P.MOD_PRESS_PITCH_AMOUNT];
		final float pitchModKeyDepth = P.VALXC[P.MOD_KEY_PITCH1_AMOUNT];
		final float pitch2Depth = P.VALXC[P.MOD_PITCH2_AMOUNT];
		final float pitch2ModEnvDepth = P.VALXC[P.MOD_ENV1_PITCH2_AMOUNT];
		final float pitch2ModEnv2Depth = P.VALXC[P.MOD_ENV2_PITCH2_AMOUNT];
		final float pitch2ModPressDepth = P.VALXC[P.MOD_PRESS_PITCH2_AMOUNT];
		final float pitch2ModKeyDepth = P.VALXC[P.MOD_KEY_PITCH2_AMOUNT];
		final float wfBase = P.VAL[P.OSC2_WAVE];
		final float wfDepth = P.VALXC[P.MOD_WAVE2_AMOUNT];
		final float wfModEnvDepth = P.VALXC[P.MOD_ENV1_WAVE2_AMOUNT];
		final float wfEnv2Depth = P.VALXC[P.MOD_ENV2_WAVE2_AMOUNT];
		final float wfPressDepth = P.VALXC[P.MOD_PRESS_WAVE2_AMOUNT];
		final float wfKeyDepth = P.VALXC[P.MOD_KEY_WAVE2_AMOUNT];
		final float wfVelDepth = P.VALXC[P.MOD_VEL_WAVE2_AMOUNT];
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float ampModAmount = P.VALC[P.MOD_ENV1_AM_AMOUNT];
		final float lfoRingAmt = P.VALXC[P.MOD_LFO_RING_AMOUNT];
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		final float lfo2RingDepth = P.VALXC[P.MOD_LFO2_RING_AMOUNT];
		final float ringLfo2 = mod2Amount * lfo2RingDepth * lfo2Val + tmv * P.VALXC[P.MOD_TURING_RING_AMOUNT];
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float pitch2Lfo2Half = mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1) + 0.5f * P.VALXC[P.MOD_TURING_PITCH2_AMOUNT] * (tmv + 1);
		final float wfLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_WAVE2_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_WAVE2_AMOUNT];
		final float env2RingAmt = P.VALXC[P.MOD_ENV2_RING_AMOUNT];
		final float pressRingAmt = P.VALXC[P.MOD_PRESS_RING_AMOUNT];
		final float keyRingAmt = P.VALXC[P.MOD_KEY_RING_AMOUNT];
		final float velRingAmt = P.VALXC[P.MOD_VEL_RING_AMOUNT];
		final float wheelRingAmt = P.VALXC[P.MOD_WHEEL_RING_AMOUNT];
		final float env2v = env2Val;
		final float pressure = P.CHANNEL_PRESSURE;
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		final float pitchWheelDepth  = P.VALXC[P.MOD_WHEEL_PITCH1_AMOUNT];
		final float pitch2WheelDepth = P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT];
		final float wfWheelDepth     = P.VALXC[P.MOD_WHEEL_WAVE2_AMOUNT];
		final float osc2AmBase = P.VAL[P.OSC2_AM];
		final boolean osc2SyncIs = P.IS[P.OSC2_SYNC];
		final int set = WaveTables.setIndex(P.VAL[wavesetparamindex]);
		final float[][][] frames = WaveTables.TABLES[set];
		final float[] comp = WaveTables.MORPH_COMP[set];
		final int frameMax = WaveTables.FRAME_MAX[set];
		final int frameMaxM1 = frameMax - 1;
		final int[] bandFor = WaveTables.BAND_FOR_HZ;
		final float nyq = WaveTables.NYQUIST;
		final float invSr = WaveTables.INV_SAMPLE_RATE;

		float effFreq = effectiveFrequency;
		float ph = phase;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		// What moves once an audio buffer (fader, wheel, pressure) is smoothed, and the sum
		// with what moves once a chunk (Env 2, LFO 2, Turing) ramps: steps would hiss.
		final float wfSlowTarget = wfBase + pressure*wfPressDepth + wh*wfWheelDepth;
		final boolean fresh = waveBlock != waveBlock;
		waveSlow = fresh ? wfSlowTarget : waveSlow + (wfSlowTarget - waveSlow) * Math.min(1f, (to - from) * invSr / WAVE_SMOOTH_S);
		final float wfTarget = waveSlow + env2v*wfEnv2Depth + kn*wfKeyDepth + nv*wfVelDepth + wfLfo2;
		float wfBlock = fresh ? wfTarget : waveBlock;
		final float wfStep = (wfTarget - wfBlock) / (to - from);
		waveBlock = wfTarget;
		followSyncLag(osc2SyncIs);
		float held = syncHeld, pendA = syncPendA, pendB = syncPendB, raw = syncLastRaw;

		for (int sampleNo=from; sampleNo<to; sampleNo++) {
			final float modEnvVal = modEnvBuf[sampleNo];
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			// ring mod depth: 0 plain OSC 2, 1 OSC 1 × OSC 2, AM between
			final float ring = FastCalc.ensureRange(osc2AmBase
					+ lfoVal*modAmount*lfoRingAmt
					+ modEnvVal*ampModAmount
					+ env2v*env2RingAmt
					+ pressure*pressRingAmt
					+ kn*keyRingAmt
					+ nv*velRingAmt
					+ wh*wheelRingAmt
					+ ringLfo2, 0, 1);
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else if (effFreq > targetFreq) effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float pitchLfo = (1 - lfoVal*modAmount*pitchDepth)
					+ modEnvVal*pitchModEnvDepth + env2v*pitchModEnv2Depth
					+ pressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth
					- pitchLfo2;
			// Pitch 2: octaves (P.PITCH2_OCTAVES)
			final float pitchAsymm = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal+1)*modAmount*0.5f*pitch2Depth)
					+ modEnvVal*pitch2ModEnvDepth + env2v*pitch2ModEnv2Depth
					+ pressure*pitch2ModPressDepth + kn*pitch2ModKeyDepth + wh*pitch2WheelDepth
					+ pitch2Lfo2Half));
			final float freq = effFreq * pitchLfo * pitchBend * pitchAsymm;
			wfBlock += wfStep;
			final float waveform = wfBlock + lfoVal*modAmount*wfDepth + modEnvVal*wfModEnvDepth;
			final float pos = waveform > 0 ? (waveform < 1 ? waveform * frameMax : frameMax) : 0;
			final int wb = Math.min((int)pos, frameMaxM1);
			final float wf = pos - wb;
			final float gain = 1 + comp[wb] * wf * (1 - wf);
			final float f = freq > 0 ? (freq < nyq ? freq : nyq) : 0;
			final int band = bandFor[(int)f];
			final float[] t1 = frames[wb][band];
			final float[] t2 = frames[wb+1][band];
			final float x = ph * (t1.length - 1);
			final int ib = (int)x;
			final float fr = x - ib;
			float v1 = t1[ib];
			v1 += (t1[ib+1] - v1) * fr;
			float v2 = t2[ib];
			v2 += (t2[ib+1] - v2) * fr;
			float val = (v1 + (v2 - v1) * wf) * gain;
			final float inc = f * invSr;
			if (osc2SyncIs) {
				// Sync, one sample late: the reset between this sample and the
				// next is smoothed on both sides (a band-limited step and corner)
				val += pendA;
				pendA = pendB;
				pendB = 0;
				if (syncOnFrameBuffer[sampleNo]) {
					final float e = syncEdgeAfter(sampleNo);
					syncReset(t1, t2, wf, gain, ph, inc, e);
					held += syncC0;
					val += syncC1;
					pendA += syncC2;
					pendB += syncC3;
					// from 0 at the reset, 1 − e of a sample before the next one
					ph = (1 - e) * inc - inc;
				}
				final float late = held;
				held = val;
				val = late;
			}
			raw = val;
			ph += inc;
			if (ph >= 1) {
				ph -= 1;
			}
			outBuf[sampleNo] = val * (1 + ring*(am_buffer[sampleNo] - 1)) * vol;
		}

		effectiveFrequency = effFreq;
		phase = ph;
		syncHeld = held;
		syncPendA = pendA;
		syncPendB = pendB;
		syncLastRaw = raw;
	}

	/**
	 * A reset from phase {@code ph} (at sample n) to 0, {@code e} of a sample
	 * after sample n: the residuals for samples n−1..n+2 in
	 * {@link #syncC0}..{@link #syncC3}. The tables are band-limited and
	 * smooth, so it is the step and the slope change between the wave going
	 * on and the wave from 0, at the reset.
	 */
	private void syncReset(final float[] t1, final float[] t2, final float wf, final float gain,
			final float ph, final float inc, final float e) {
		syncC0 = 0;
		syncC1 = 0;
		syncC2 = 0;
		syncC3 = 0;
		final int last = t1.length - 1;
		float pe = ph + e * inc;
		pe -= (int) pe;
		final float x = pe * last;
		final int ib = Math.min((int) x, last - 1);
		final float fr = x - ib;
		final float a1 = t1[ib], b1 = t1[ib + 1], a2 = t2[ib], b2 = t2[ib + 1];
		final float sa = a1 + (a2 - a1) * wf, sb = b1 + (b2 - b1) * wf;
		final float before = sa + (sb - sa) * fr;
		final float after = t1[0] + (t2[0] - t1[0]) * wf;
		final float slopeAfter = (t1[1] + (t2[1] - t1[1]) * wf) - after;
		// per table step; × last per cycle, × inc per sample
		addSyncReset((after - before) * gain, (slopeAfter - (sb - sa)) * gain * last * inc, e);
	}

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(WaveTableOscillator.class);

	@Override
	public void trigger(final float frequency, final float velocity) {
		waveBlock = Float.NaN;
		clearSyncLag();
		super.trigger(frequency, velocity);
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

}
