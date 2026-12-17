package de.privatepublic.pi.synth.modules.fx;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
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
	private int p_mod_amount = P.MOD_FILTER1_AMOUNT;
	private int p_env_depth = P.FILTER1_ENV_DEPTH;
	private int p_type = 0;
	private int p_overload = 0;
	// Extended mod matrix sources (env1, env2, pressure, key, velocity, wheel)
	private final int p_mod_env1;
	private final int p_mod_env2;
	private final int p_mod_press;
	private final int p_mod_key;
	private final int p_mod_vel;
	private final int p_mod_wheel;
	private final int p_mod_lfo2;
	private final int p_mod_turing;
	/** its Res column's first depth (P.matrixSum) */
	private final int p_res_first;
	
	
	private final EnvADSR filterEnv; // new EnvADSR(new short[] {P.FILTER1_ENV_A, P.FILTER1_ENV_D, P.FILTER1_ENV_S, P.FILTER1_ENV_R}, P.FILTER1_ENV_VELOCITY_SENS);

	
	public MultiModeFilter(int freq, int res, int mod, int env, int type, int trkkbd, int vel, int overload, EnvelopeParamConfig envelopeConfig) {
		p_freq = freq;
		p_resonance = res;
		p_mod_amount = mod;
		p_env_depth = env;
		p_type = type;
		p_track_keyboard = trkkbd;
		p_overload = overload;
		filterEnv = new EnvADSR(envelopeConfig);
		if (type == 0) {
			p_mod_env1  = P.MOD_ENV1_FILTER1_AMOUNT;
			p_mod_env2  = P.MOD_ENV2_FILTER_AMOUNT;
			p_mod_press = P.MOD_PRESS_FILTER_AMOUNT;
			p_mod_key   = P.MOD_KEY_FILTER1_AMOUNT;
			p_mod_vel   = P.MOD_VEL_FILTER1_AMOUNT;
			p_mod_wheel = P.MOD_WHEEL_FILTER1_AMOUNT;
			p_mod_lfo2  = P.MOD_LFO2_FILTER1_AMOUNT;
			p_mod_turing = P.MOD_TURING_FILTER1_AMOUNT;
			p_res_first = P.MOD_LFO_RES1_AMOUNT;
		} else {
			p_mod_env1  = P.MOD_ENV1_FILTER2_AMOUNT;
			p_mod_env2  = P.MOD_ENV2_FILTER2_AMOUNT;
			p_mod_press = P.MOD_PRESS_FILTER2_AMOUNT;
			p_mod_key   = P.MOD_KEY_FILTER2_AMOUNT;
			p_mod_vel   = P.MOD_VEL_FILTER2_AMOUNT;
			p_mod_wheel = P.MOD_WHEEL_FILTER2_AMOUNT;
			p_mod_lfo2  = P.MOD_LFO2_FILTER2_AMOUNT;
			p_mod_turing = P.MOD_TURING_FILTER2_AMOUNT;
			p_res_first = P.MOD_LFO_RES2_AMOUNT;
		}
	}
	
	
	public void trigger(final float freq, final float velocity) {
		filterEnv.noteOn(velocity);
//		freq_keyboard_offset = freq*AU.FILTER_KEYBOARD_TRACKING;
		// Multiplicative key tracking: one octave pitch change = one octave cutoff change at 100%.
		// A4 (440 Hz) is the center — multiplier is 1.0 there, so the knob sets the exact cutoff.
		frqKeyTrackMult = (float) Math.pow(freq / 440.0, P.VAL[p_track_keyboard]);
	}
	
	/** for the display only (ModView): the filter envelope and the key tracking factor */
	public float viewEnv() { return filterEnv.outValue; }
	public float viewEnvPosition() { return filterEnv.viewPosition(); }
	public float viewTrack() { return frqKeyTrackMult; }

	public void noteOff() {
		filterEnv.noteOff();
	}

	private float frq, Q, G, Gm1, G4, moogK;
	private float frqKeyTrackMult = 1f, state0, state1, state2, state3;
	// SVF: damping k (1/Q), coefficients and the two integrator states
	private float damp, a1, a2, a3, ic1eq, ic2eq;
	private static final float DC_OFFSET = 1.0E-25f;
	float drive, dsquare, inValue;
	FilterType type;
	
	public void updateFreqResponse(float modEnv1Val, float env2Val, float keyNorm, float velocity, float lfoVal, float lfo2Val, float turingVal) {
		type = P.VAL_FILTER_TYPE_FOR[p_type];
		frq = FastCalc.ensureRange(
				(
					MAX_STABLE_FREQUENCY*P.VALX[p_freq]
					+ MAX_STABLE_FREQUENCY * filterEnv.outValue * P.VALXC[p_env_depth]
					+ MAX_STABLE_FREQUENCY * modEnv1Val * P.VALXC[p_mod_env1]
					+ MAX_STABLE_FREQUENCY * env2Val    * P.VALXC[p_mod_env2]
					+ MAX_STABLE_FREQUENCY * P.CHANNEL_PRESSURE * P.VALXC[p_mod_press]
					+ MAX_STABLE_FREQUENCY * keyNorm   * P.VALXC[p_mod_key]
					+ MAX_STABLE_FREQUENCY * velocity  * P.VALXC[p_mod_vel]
					+ MAX_STABLE_FREQUENCY * P.VAL[P.MOD_WHEEL] * P.VALXC[p_mod_wheel]
				)
				* frqKeyTrackMult
				* (1 - lfoVal * P.MOD_AMOUNT_COMBINED * P.VALXC[p_mod_amount]
					- lfo2Val * P.MOD2_AMOUNT_COMBINED * P.VALXC[p_mod_lfo2]
					- turingVal * P.VALXC[p_mod_turing]),
				MIN_STABLE_FREQUENCY, MAX_STABLE_FREQUENCY);
		// resonance and its matrix column (Res 1 / Res 2), within the knob's
		// range (min / max, no branch: most patches never reach the limits)
		final float res = Math.max(0f, Math.min(1f, P.VAL[p_resonance]
				+ P.matrixSum(p_res_first, lfoVal * P.MOD_AMOUNT_COMBINED, lfo2Val * P.MOD2_AMOUNT_COMBINED,
					modEnv1Val, env2Val, velocity, keyNorm, turingVal)));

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
		drive = sampleValue*(1f + 4f*P.VALX[p_overload]);
		dsquare = drive*drive;
		drive = drive * ( 27 + dsquare ) / ( 27 + 9 * dsquare );
		inValue = sampleValue*P.VALMIXHIGH[p_overload] + drive*P.VALMIXLOW[p_overload];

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
