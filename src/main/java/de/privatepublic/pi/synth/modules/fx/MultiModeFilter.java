package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.osc.OscillatorBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.mod.EnvADSR.EnvelopeParamConfig;
import de.privatepublic.pi.synth.util.FastCalc;

public class MultiModeFilter {

	/**
	 * Cutoff range, the same for every filter type: the knob gives
	 * MAX·knob⁴ (+ modulation, × key tracking), clamped to MIN..MAX. Cutoff
	 * means the pole frequency, where the resonance peak sits, for the 24 dB
	 * ladder as for the 12 dB SVF (the ladder used to run at 2.3× the knob,
	 * the SVF stopped at 12 kHz).
	 */
	public static final float MIN_STABLE_FREQUENCY = 20f;
	/** 0.45 × sample rate (21.6 kHz at 48 kHz): the ladder's old ceiling, so a
	 * fully open 24 dB filter stays as bright as before; tan() stays finite. */
	public static final float MAX_STABLE_FREQUENCY = P.SAMPLE_RATE_HZ * 0.45f;
	private static final float MAX_WARP_FREQUENCY = MAX_STABLE_FREQUENCY;
	/**
	 * Least SVF damping: what resonance 0.99 gives. At 1.0 the damping was 0,
	 * a lossless loop: its level grew without bound and it rang on forever,
	 * into the voice's next note. Now full resonance rings long (Q ~200) but dies.
	 */
	private static final double MIN_DAMP = 2.0*(1.0 - Math.pow(0.99, 0.25));
	
	private int p_track_keyboard = P.FILTER1_TRACK_KEYBOARD;
	private int p_freq = P.FILTER1_FREQ;
	private int p_resonance = P.FILTER1_RESONANCE;
	private int p_env_depth = P.FILTER1_ENV_DEPTH;
	private int p_type = 0;
	private int p_overload = 0;
	/** its Cutoff and Reso rows in the voice's modulation table (× W) */
	private final int rowCutoff, rowReso;
	/** its Env Amount and Drive rows (× W) */
	private final int rowEnvAmount, rowDrive;

	private final EnvADSR filterEnv; // new EnvADSR(new short[] {P.FILTER1_ENV_A, P.FILTER1_ENV_D, P.FILTER1_ENV_S, P.FILTER1_ENV_R}, P.FILTER1_ENV_VELOCITY_SENS);

	
	public MultiModeFilter(int freq, int res, int env, int type, int trkkbd, int vel, int overload, EnvelopeParamConfig envelopeConfig) {
		p_freq = freq;
		p_resonance = res;
		p_env_depth = env;
		p_type = type;
		p_track_keyboard = trkkbd;
		p_overload = overload;
		filterEnv = new EnvADSR(envelopeConfig);
		rowCutoff = (type == 0 ? ModMatrix.R_CUTOFF1 : ModMatrix.R_CUTOFF2) * ModMatrix.W;
		rowReso = (type == 0 ? ModMatrix.R_RESO1 : ModMatrix.R_RESO2) * ModMatrix.W;
		rowEnvAmount = (type == 0 ? ModMatrix.R_ENV_AMOUNT1 : ModMatrix.R_ENV_AMOUNT2) * ModMatrix.W;
		rowDrive = (type == 0 ? ModMatrix.R_DRIVE1 : ModMatrix.R_DRIVE2) * ModMatrix.W;
	}
	
	
	public void trigger(final float freq, final float velocity) {
		filterEnv.noteOn(velocity);
//		freq_keyboard_offset = freq*AU.FILTER_KEYBOARD_TRACKING;
		// Multiplicative key tracking: one octave pitch change = one octave cutoff change at 100%.
		// A4 (440 Hz) is the center — multiplier is 1.0 there, so the knob sets the exact cutoff.
		frqKeyTrackMult = keyTrackTo = (float) Math.pow(freq / 440.0, P.VAL[p_track_keyboard]);
	}

	/** A legato note: the key tracking moves on to its key in {@code frames}
	 * (the Glide's time: straight in Hz, as the pitch), the envelope runs on.
	 * From the MIDI thread; {@link #glideTrack} moves the factor itself. */
	public void follow(final float freq, final float frames) {
		final float to = (float) Math.pow(freq / 440.0, P.VAL[p_track_keyboard]);
		keyTrackStep = Math.max(Math.abs(to - frqKeyTrackMult) / frames, MIN_TRACK_STEP);
		keyTrackTo = to;
	}

	/** Key tracking moves on by a chunk; there already, it stays exactly. No
	 * if: legato notes are rare in the warm-up. */
	public void glideTrack(final int nframes) {
		frqKeyTrackMult = OscillatorBase.glideStep(frqKeyTrackMult, keyTrackTo, keyTrackStep * nframes);
	}
	
	/** for the display only (ModView): the filter envelope and the key tracking factor */
	public float viewEnv() { return filterEnv.outValue; }
	public float viewEnvPosition() { return filterEnv.viewPosition(); }
	public float viewTrack() { return frqKeyTrackMult; }

	/** Before each chunk: its envelope's synced loop follows the beat. */
	public void followBeat() {
		filterEnv.followBeat();
	}

	public void noteOff() {
		filterEnv.noteOff();
	}

	private float frq, Q, G, Gm1, G4, moogK;
	/** where the key tracking factor goes, and its step per frame (never 0: it always arrives) */
	private float keyTrackTo = 1f, keyTrackStep = MIN_TRACK_STEP;
	private static final float MIN_TRACK_STEP = 1e-6f;
	private float frqKeyTrackMult = 1f, state0, state1, state2, state3;
	// SVF: damping k (1/Q), coefficients and the two integrator states
	private float damp, a1, a2, a3, ic1eq, ic2eq;
	private static final float DC_OFFSET = 1.0E-25f;
	float drive, dsquare, inValue;
	/** this chunk's Drive: the gain into the shaper and the dry / shaped blend (as P's VALX and VALMIX pair) */
	private float driveGain = 1f, driveDry = 1f, driveWet = 0f;
	/** the Drive value those were computed for (NaN: none yet) */
	private float drivePos = Float.NaN;
	FilterType type;
	
	/** Cutoff and resonance for the next chunk, from the voice's modulation
	 * table {@code d} and its sources now. LFO 1 (sample 0 of the chunk), LFO
	 * 2 and Turing scale the cutoff, the others add to it in Hz. */
	public void updateFreqResponse(float[] d, float[] src, float modEnv1Val, float env2Val, float keyNorm, float velocity, float lfoVal, float lfo2Val, float turingVal,
			float modAmount, float mod2Amount) {
		type = P.VAL_FILTER_TYPE_FOR[p_type];
		final int r = rowCutoff;
		// Env Amount: added to the centred quartic amount, −1..1
		final float envAmount = Math.max(-1f, Math.min(1f, ModMatrix.sum(P.VALXC[p_env_depth], d, rowEnvAmount, src)));
		// Drive: added to the knob, 0..1, then the knob's curves (P.setDirectly), for the chunk
		final float dv = ModMatrix.sum01(P.VAL[p_overload], d, rowDrive, src);
		if (dv != drivePos) {
			// only when the knob or its modulation moves
			drivePos = dv;
			final float dc = (dv - .5f) * 2f;
			final float x2 = Math.abs(dc) - 1;
			final float cv = Math.signum(dc) * (-(x2 * x2 * x2 * x2) + 1);
			driveGain = 1f + 4f * (dv * dv * dv * dv);
			driveWet = (float) Math.sqrt(0.5 * (1 + cv));
			driveDry = (float) Math.sqrt(0.5 * (1 - cv));
		}
		frq = FastCalc.ensureRange(
				(
					MAX_STABLE_FREQUENCY*P.VALX[p_freq]
					+ MAX_STABLE_FREQUENCY * filterEnv.outValue * envAmount
					+ MAX_STABLE_FREQUENCY * modEnv1Val * d[r + ModMatrix.C_ENV1]
					+ MAX_STABLE_FREQUENCY * env2Val    * d[r + ModMatrix.C_ENV2]
					+ MAX_STABLE_FREQUENCY * src[ModMatrix.C_PRESS] * d[r + ModMatrix.C_PRESS]
					+ MAX_STABLE_FREQUENCY * keyNorm   * d[r + ModMatrix.C_KEY]
					+ MAX_STABLE_FREQUENCY * velocity  * d[r + ModMatrix.C_VEL]
					+ MAX_STABLE_FREQUENCY * P.VAL[P.MOD_WHEEL] * d[r + ModMatrix.C_WHEEL]
					+ MAX_STABLE_FREQUENCY * d[r + ModMatrix.C_NEW]
				)
				* frqKeyTrackMult
				* (1 + lfoVal * modAmount * d[r + ModMatrix.C_LFO1]
					+ lfo2Val * mod2Amount * d[r + ModMatrix.C_LFO2]
					+ turingVal * d[r + ModMatrix.C_TURING]),
				MIN_STABLE_FREQUENCY, MAX_STABLE_FREQUENCY);
		// resonance and its matrix row (Reso 1 / 2), within the knob's
		// range (min / max, no branch: most patches never reach the limits)
		final float res = Math.max(0f, Math.min(1f, P.VAL[p_resonance]
				+ ModMatrix.rowSum(d, rowReso, lfoVal * modAmount, lfo2Val * mod2Amount,
					modEnv1Val, env2Val, src[ModMatrix.C_PRESS], velocity, keyNorm, turingVal)));

		if (type==FilterType.LOWPASS24) {
			float g = (float) Math.tan(Math.PI * Math.min(frq, MAX_WARP_FREQUENCY) / P.SAMPLE_RATE_HZ);
			G = g / (1f + g);
			Gm1 = 1f - G;
			G4 = G * G * G * G;
			moogK = res * 4.0f;
		}
		else {
			// Zero-delay-feedback (trapezoidal) SVF, Simper's form: exact cutoff
			// and stable up to Nyquist at any damping, one pass per sample. It
			// replaces a twice-oversampled Chamberlin SVF, which had to stop at
			// 12 kHz and summed both passes (+6 dB over the ladder / filter off).
			// Same resonance curve: damping = 2(1 − res^¼), at least MIN_DAMP.
			Q = res;
			damp = (float) Math.max(2.0*(1.0 - Math.pow(Q, 0.25)), MIN_DAMP);
			final float g = (float) Math.tan(Math.PI * Math.min(frq, MAX_WARP_FREQUENCY) / P.SAMPLE_RATE_HZ);
			a1 = 1f / (1f + g * (g + damp));
			a2 = g * a1;
			a3 = g * a2;
		}
	}
	
	@SuppressWarnings("incomplete-switch")
	public float processSample(final float sampleValue, final int i) {
		filterEnv.nextValue();
		// apply drive
		drive = sampleValue*driveGain;
		dsquare = drive*drive;
		drive = drive * ( 27 + dsquare ) / ( 27 + 9 * dsquare );
		inValue = sampleValue*driveDry + drive*driveWet;

		if (type==FilterType.LOWPASS24) {
			float G2 = G * G;
			float S = G2*G*state0 + G2*state1 + G*state2 + state3;
			float u = (inValue - moogK * Gm1 * S) / (1f + moogK * G4);
			float sq = u * u;
			u = u * (27f + sq) / (27f + 9f * sq);  // tanh approximation
			float y0 = G * (u  - state0) + state0;  state0 = 2f*y0 - state0 + DC_OFFSET;
			float y1 = G * (y0 - state1) + state1;  state1 = 2f*y1 - state1 + DC_OFFSET;
			float y2 = G * (y1 - state2) + state2;  state2 = 2f*y2 - state2 + DC_OFFSET;
			float y3 = G * (y2 - state3) + state3;  state3 = 2f*y3 - state3 + DC_OFFSET;
			return y3;
		}
		else {
			final float v3 = inValue - ic2eq;
			final float v1 = a1 * ic1eq + a2 * v3;   // band
			final float v2 = ic2eq + a2 * ic1eq + a3 * v3;   // low
			ic1eq = 2f * v1 - ic1eq + DC_OFFSET;
			ic2eq = 2f * v2 - ic2eq + DC_OFFSET;
			switch (type) {
			case LOWPASS:
				return v2;
			case BANDPASS:
				return v1;
			case HIGHPASS:
				return inValue - damp * v1 - v2;
			case NOTCH:
				return inValue - damp * v1;
			case ALLPASS:
			default:
				// low + band + high, as before: not a true allpass, a dip
				// at the cutoff that deepens as the resonance goes down
				return inValue + (1f - damp) * v1;
			}
		}
	}
	
	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(MultiModeFilter.class);
}
