package de.privatepublic.pi.synth.modules.fx;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.P.FilterType;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.EnvADSR.EnvelopeParamConfig;
import de.privatepublic.pi.synth.util.FastCalc;

public class MultiModeFilter {

	public static final float MIN_STABLE_FREQUENCY = 40f;
	public static final float MAX_STABLE_FREQUENCY = 12000f;
	private static final float DOUBLE_SAMPLE_RATE = P.SAMPLE_RATE_HZ*2;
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
		} else {
			p_mod_env1  = P.MOD_ENV1_FILTER2_AMOUNT;
			p_mod_env2  = P.MOD_ENV2_FILTER2_AMOUNT;
			p_mod_press = P.MOD_PRESS_FILTER2_AMOUNT;
			p_mod_key   = P.MOD_KEY_FILTER2_AMOUNT;
			p_mod_vel   = P.MOD_VEL_FILTER2_AMOUNT;
			p_mod_wheel = P.MOD_WHEEL_FILTER2_AMOUNT;
			p_mod_lfo2  = P.MOD_LFO2_FILTER2_AMOUNT;
		}
	}
	
	
	public void trigger(final float freq, final float velocity) {
		filterEnv.noteOn(velocity);
//		freq_keyboard_offset = freq*AU.FILTER_KEYBOARD_TRACKING;
		// Multiplicative key tracking: one octave pitch change = one octave cutoff change at 100%.
		// A4 (440 Hz) is the center — multiplier is 1.0 there, so the knob sets the exact cutoff.
		frqKeyTrackMult = (float) Math.pow(freq / 440.0, P.VAL[p_track_keyboard]);
	}
	
	public void noteOff() {
		filterEnv.noteOff();
	}

	private float frq, Q, G, Gm1, G4, moogK;
	private float frqKeyTrackMult = 1f, state0, state1, state2, state3;
	private float f1, damp;
//	private float y_l0, y_l1, y_b0, y_b1, y_h1; 
//	private float f1 = 0;
//	private float gain = 0;
//	private float damp, drive=0, notch, low, high, band, out, in;
	private float notch, low, high, band, out;
	private static final float DC_OFFSET = 1.0E-25f;
	float drive, dsquare, inValue;
	FilterType type;
	
	public void updateFreqResponse(float modEnv1Val, float env2Val, float keyNorm, float velocity, float lfoVal, float lfo2Val) {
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
					- lfo2Val * P.MOD2_AMOUNT_COMBINED * P.VALXC[p_mod_lfo2]),
				MIN_STABLE_FREQUENCY, MAX_STABLE_FREQUENCY);

		if (type==FilterType.LOWPASS24) {
			float correctedFrq = Math.min(frq * 2.3f, P.SAMPLE_RATE_HZ * 0.45f);
			float g = (float) Math.tan(Math.PI * correctedFrq / P.SAMPLE_RATE_HZ);
			G = g / (1f + g);
			Gm1 = 1f - G;
			G4 = G * G * G * G;
			moogK = P.VAL[p_resonance] * 4.0f;
		}
		else {
			Q = P.VAL[p_resonance];
			f1 = (float) (2.0*Math.sin(Math.PI*(frq/DOUBLE_SAMPLE_RATE)));  // the fs*2 is because it's float sampled
			damp = (float) Math.min(Math.max(2.0*(1.0 - Math.pow(Q, 0.25)), MIN_DAMP), Math.min(2.0f, 2.0f/f1 - f1*0.5f));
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
			notch = inValue - damp*band;
			low   = low + f1*band + DC_OFFSET;
			high  = notch - low;
			band  = f1*high + band + DC_OFFSET;
			switch (type) {
			case LOWPASS:
				out = low;
				break;
			case BANDPASS:
				out = band;
				break;
			case HIGHPASS:
				out = high;
				break;
			case NOTCH:
				out = notch;
				break;
			case ALLPASS:
			default:
				out = low+band+high;
			}
			notch = inValue - damp*band;
			low   = low + f1*band + DC_OFFSET;
			high  = notch - low;
			band  = f1*high + band + DC_OFFSET;
			switch (type) {
			case LOWPASS:
				return out + low;
			case BANDPASS:
				return out + band;
			case HIGHPASS:
				return out + high;
			case NOTCH:
				return out + notch;
			}
			return out + low+band+high;
			
		}
	}
	
	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(MultiModeFilter.class);
}
