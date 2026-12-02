package de.privatepublic.pi.synth.modules.osc;

import java.util.SplittableRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * PolyBLEP analog-style oscillator with sine / triangle / saw / pulse waveforms,
 * pulse-width modulation, sub-oscillator (primary only), and analog-style drift.
 * The fourth {@link de.privatepublic.pi.synth.P.OscillatorMode} value, alongside
 * the existing wavetable / additive / exciter modes.
 *
 * <p>Differs from the other three oscillators in that it reads modulation from
 * the per-voice {@link LFO} and the per-voice {@code env2} (both injected via
 * constructor), in addition to the master modEnvelope passed per call. This
 * enables BLEP-mode patches to use the env2 second envelope and channel
 * pressure for per-voice modulation, neither of which is wired into the legacy
 * three oscillators.
 */
public class BlepOscillator extends OscillatorBase implements IPitchBendReceiver {

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(BlepOscillator.class);

	// Per-voice modulation sources injected by AnalogSynthVoice
	private final EnvADSR env2;
	private final LFO lfo;
	private final LFO lfo2;

	// Phase accumulators (0..1)
	private float phase = 0f;
	private float subPhase = 0f;

	// Drift state — slow random walk added to phase increment, stepped once per
	// processBuffer call (one control chunk). One-pole lowpassed noise with
	// its corner at DRIFT_CORNER_HZ and DRIFT_RMS deviation, derived from the
	// control rate (the old fixed 0.95 per chunk made a ~24 Hz pitch jitter
	// once chunks shrank to 16 samples, not a drift).
	private static final double DRIFT_CORNER_HZ = 0.5;
	/** RMS of the frequency ratio deviation, ~0.8 cents */
	private static final double DRIFT_RMS = 0.00046;
	private static final float DRIFT_POLE = (float) Math.exp(-2 * Math.PI * DRIFT_CORNER_HZ / P.CONTROL_RATE_HZ);
	/** uniform -0.5..0.5 has RMS 1/sqrt(12) */
	private static final float DRIFT_STEP = (float) (DRIFT_RMS * Math.sqrt(1 - (double) DRIFT_POLE * DRIFT_POLE) * Math.sqrt(12));
	private final SplittableRandom driftRng = de.privatepublic.pi.synth.util.Seeds.splittable();
	// starts anywhere in its range and keeps wandering across notes, as a real oscillator's would
	private float driftValue = (float) ((driftRng.nextDouble() - 0.5) * 2 * DRIFT_RMS);

	// OSC2 ring-mod active flag; matches WaveTableOscillator.ampmod pattern
	private boolean ampmod;

	// Cached parameter indices, primary-vs-secondary specific
	private final int paramOscWave;
	private final int paramOscPW;
	private final int paramModPW;
	private final int paramModEnv1PW;
	private final int paramModEnv2PW;
	private final int paramModEnv1Pitch;
	private final int paramModEnv2Pitch;
	private final int paramModPressPitch;
	private final int paramModPitch;

	public BlepOscillator(final boolean primaryOrSecondary, final EnvADSR env2, final LFO lfo, final LFO lfo2) {
		super(primaryOrSecondary);
		this.env2 = env2;
		this.lfo = lfo;
		this.lfo2 = lfo2;
		if (primaryOrSecondary) {
			paramOscWave = P.OSC1_WAVE;
			paramOscPW = P.OSC1_PULSE_WIDTH;
			paramModPW = P.MOD_PW1_AMOUNT;
			paramModEnv1PW = P.MOD_ENV1_PW1_AMOUNT;
			paramModEnv2PW = P.MOD_ENV2_PW1_AMOUNT;
			paramModEnv1Pitch = P.MOD_ENV1_PITCH_AMOUNT;
			paramModEnv2Pitch = P.MOD_ENV2_PITCH_AMOUNT;
			paramModPressPitch = P.MOD_PRESS_PITCH_AMOUNT;
			paramModPitch = P.MOD_PITCH_AMOUNT;
		} else {
			paramOscWave = P.OSC2_WAVE;
			paramOscPW = P.OSC2_PULSE_WIDTH;
			paramModPW = P.MOD_PW2_AMOUNT;
			paramModEnv1PW = P.MOD_ENV1_PW2_AMOUNT;
			paramModEnv2PW = P.MOD_ENV2_PW2_AMOUNT;
			paramModEnv1Pitch = P.MOD_ENV1_PITCH2_AMOUNT;
			paramModEnv2Pitch = P.MOD_ENV2_PITCH2_AMOUNT;
			paramModPressPitch = P.MOD_PRESS_PITCH2_AMOUNT;
			paramModPitch = P.MOD_PITCH2_AMOUNT;
		}
		MidiHandler.registerReceiver(this);
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		phase = 0f;
		subPhase = 0f;
		ampmod = false;
	}

	@Override
	protected void setTargetFrequency(final float frequency) {
		// OSC2 keytracking switch: when disabled, OSC2 sits at fixed C4 frequency
		// regardless of the played key — useful for ring-modulation experiments.
		if (isSecond && !P.IS[P.OSC2_KEYTRACKING]) {
			super.setTargetFrequency(P.MIDI_NOTE_FREQUENCY_HZ[60]);
		} else {
			super.setTargetFrequency(frequency);
		}
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	// --- Waveform helpers ---

	/**
	 * PolyBLEP residual at phase {@code t} given per-sample phase increment
	 * {@code dt}, for a step of +2 at phase 0: subtract it from a naive
	 * waveform that jumps down by 2 there (add it where it jumps up).
	 *
	 * <p>Four-point: the integrated cubic B-spline, two samples either side of
	 * the edge (the two-point linear one before it aliased at −47 dB on A2 to
	 * −29 dB on A7). Only the samples next to an edge do more work. Above
	 * dt = 0.25 (12 kHz) the four-sample windows would overlap round the cycle:
	 * the two-point residual takes over there.
	 */
	private static float polyBlep(float t, final float dt) {
		if (dt < 0.25f) {
			final float dt2 = dt + dt;
			if (t < dt2) {
				return -2f * blepTail(t / dt);
			}
			if (t > 1f - dt2) {
				return 2f * blepTail((1f - t) / dt);
			}
			return 0f;
		}
		if (t < dt) {
			t /= dt;
			return t + t - t*t - 1f;
		}
		if (t > 1f - dt) {
			t = (t - 1f) / dt;
			return t*t + t + t + 1f;
		}
		return 0f;
	}

	/**
	 * Band-limited unit step (integrated cubic B-spline) at {@code y} samples
	 * before the edge, 0..2: 1/2 at the edge, 0 from two samples away. The
	 * residual after the edge is its mirror image, negated.
	 */
	private static float blepTail(final float y) {
		if (y < 1f) {
			final float y2 = y * y;
			return 0.5f - y * (2f / 3f) + y2 * y * (1f / 3f) - y2 * y2 * 0.125f;
		}
		final float u = 2f - y;
		final float u2 = u * u;
		return u2 * u2 * (1f / 24f);
	}

	/** Naive saw with PolyBLEP correction at the wrap discontinuity. Output -1..1. */
	private static float bandlimitedSaw(final float p, final float dt) {
		return (2f*p - 1f) - polyBlep(p, dt);
	}

	/** Pulse with arbitrary width {@code pw}, two PolyBLEP corrections (one per edge). */
	private static float bandlimitedPulse(final float p, final float dt, final float pw) {
		float val = p < pw ? 1f : -1f;
		val += polyBlep(p, dt);
		// Discontinuity at p=pw: shift phase so it wraps at the same place.
		float t = p - pw;
		if (t < 0f) t += 1f;
		val -= polyBlep(t, dt);
		return val;
	}

	/** Triangle generated as integrated square (one-pole leak prevents DC drift). */
	private float triangleAccum = 0f;
	private float bandlimitedTriangle(final float p, final float dt, final float lastTri) {
		// Use 50% pulse as derivative source; integrate with a leaky one-pole.
		final float sq = bandlimitedPulse(p, dt, 0.5f);
		// Integration step proportional to dt to keep amplitude consistent across pitch.
		final float step = dt * 4f;
		float tri = lastTri + step * sq;
		// Light leak (decays toward 0) prevents long-term DC drift accumulation.
		tri *= 0.999f;
		return FastCalc.ensureRange(tri, -1f, 1f);
	}

	/**
	 * Generate one sample for the current waveform selection.
	 * waveSel: 0..1 — 0..0.25 sine, 0.25..0.5 triangle, 0.5..0.75 saw, else pulse.
	 */
	private float generateSample(final float waveSel, final float p, final float dt, final float pw) {
		if (waveSel < 0.25f) {
			return (float) Math.sin(p * 2f * Math.PI);
		} else if (waveSel < 0.5f) {
			triangleAccum = bandlimitedTriangle(p, dt, triangleAccum);
			return triangleAccum;
		} else if (waveSel < 0.75f) {
			return bandlimitedSaw(p, dt);
		} else {
			return bandlimitedPulse(p, dt, pw);
		}
	}

	/**
	 * Sub oscillator: square (or triangle) at half or quarter primary frequency,
	 * {@code dt} its own phase increment. The square is PolyBLEP'd like the main
	 * pulse (a naive square added 10-14 dB of aliasing in the audible band).
	 */
	private float generateSubSample(final float p, final float dt) {
		final boolean useSquare = P.IS[P.OSC_SUB_SQUARE];
		if (useSquare) {
			return bandlimitedPulse(p, dt, 0.5f);
		} else {
			// Triangle: rising 0..0.5, falling 0.5..1
			return p < 0.5f ? (4f*p - 1f) : (3f - 4f*p);
		}
	}

	// --- IOscillator: per-sample variants (used by USE_BUFFER_PATH=false fallback) ---

	@Override
	public float processSample1st(final int sampleNo, final float volume,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		// Glide
		if (effectiveFrequency != targetFrequency) {
			if (effectiveFrequency < targetFrequency) effectiveFrequency += glideStepSize;
			else effectiveFrequency -= glideStepSize;
			if (Math.abs(effectiveFrequency - targetFrequency) < glideStepSize) {
				effectiveFrequency = targetFrequency;
			}
		}
		// Compute frequency with all modulation sources
		final float lfoVal = lfo.bufferedValueAt(sampleNo);
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float pitchModLfo = 1 - lfoVal*modAmount*P.VALXC[paramModPitch];
		final float pitchModEnv = modEnvelope.outValue * P.VALXC[paramModEnv1Pitch]
				+ env2.outValue * P.VALXC[paramModEnv2Pitch]
				+ P.CHANNEL_PRESSURE * P.VALXC[paramModPressPitch];
		final float freq = effectiveFrequency * (pitchModLfo + pitchModEnv) * P.PITCH_BEND_FACTOR;
		final float dt = freq / P.SAMPLE_RATE_HZ;
		// Compute pulse width with all modulation
		final float pwBase = P.VAL[paramOscPW];
		final float pwMod = lfoVal*modAmount*P.VALXC[paramModPW]
				+ modEnvelope.outValue * P.VALC[paramModEnv1PW]
				+ env2.outValue * P.VALC[paramModEnv2PW];
		final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
		// Wave selection from knob
		final float waveSel = P.VAL[paramOscWave];
		final float val = generateSample(waveSel, phase, dt, pw);
		// Sub-osc (primary only)
		float out = val;
		if (isBase && P.IS[P.OSC_SUB_VOLUME]) {
			out += generateSubSample(subPhase, dt * (P.IS[P.OSC_SUB_LOW] ? 0.25f : 0.5f)) * P.VAL[P.OSC_SUB_VOLUME];
		}
		am_buffer[sampleNo] = out;
		// Advance phase
		phase += dt;
		if (phase >= 1f) {
			phase -= 1f;
			syncOnFrameBuffer[sampleNo] = true;
		} else {
			syncOnFrameBuffer[sampleNo] = false;
		}
		// Sub at half (or quarter) frequency
		final float subDt = dt * (P.IS[P.OSC_SUB_LOW] ? 0.25f : 0.5f);
		subPhase += subDt;
		if (subPhase >= 1f) subPhase -= 1f;
		return out * volume;
	}

	@Override
	public float processSample2nd(final int sampleNo, final float volume,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		// AM / ring-mod handling — matches WaveTableOscillator
		if (ampmod && !P.IS[P.OSC2_AM]) {
			effectiveFrequency = targetFrequency;
		}
		final float ampModAmount = P.VALC[P.MOD_ENV1_AM_AMOUNT];
		final float ampamount = FastCalc.ensureRange(P.VAL[P.OSC2_AM] + modEnvelope.outValue*ampModAmount, 0, 1);
		ampmod = ampamount > 0 || ampModAmount != 0;
		if (ampmod) {
			effectiveFrequency = targetFrequency * (ampamount * 4);
		} else {
			if (effectiveFrequency != targetFrequency) {
				if (effectiveFrequency < targetFrequency) effectiveFrequency += glideStepSize;
				else effectiveFrequency -= glideStepSize;
				if (Math.abs(effectiveFrequency - targetFrequency) < glideStepSize) {
					effectiveFrequency = targetFrequency;
				}
			}
		}
		final float lfoVal = lfo.bufferedValueAt(sampleNo);
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float pitchModLfo = 1 - lfoVal*modAmount*P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv = modEnvelope.outValue * P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitch2Lfo = ((lfoVal+1)*modAmount*0.5f*P.VALXC[paramModPitch]) + 1;
		final float pitch2Env = modEnvelope.outValue * P.VALXC[paramModEnv1Pitch]
				+ env2.outValue * P.VALXC[paramModEnv2Pitch]
				+ P.CHANNEL_PRESSURE * P.VALXC[paramModPressPitch];
		final float freq = effectiveFrequency * (pitchModLfo + pitchModEnv) * P.PITCH_BEND_FACTOR
				* (pitch2Lfo + pitch2Env);
		final float dt = freq / P.SAMPLE_RATE_HZ;
		final float pwBase = P.VAL[paramOscPW];
		final float pwMod = lfoVal*modAmount*P.VALXC[paramModPW]
				+ modEnvelope.outValue * P.VALC[paramModEnv1PW]
				+ env2.outValue * P.VALC[paramModEnv2PW];
		final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
		final float waveSel = P.VAL[paramOscWave];
		final float savedAccum = triangleAccum;
		float val = generateSample(waveSel, phase, dt, pw);
		if (!ampmod && P.IS[P.OSC2_SYNC] && syncOnFrameBuffer[sampleNo]) {
			triangleAccum = savedAccum;
			final float afterVal = generateSample(waveSel, 0f, dt, pw);
			syncCorrection += val - afterVal;
			syncFadeRemaining = SYNC_FADE_SAMPLES;
			syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
			phase = 0f;
			val = afterVal;
		}
		phase += dt;
		if (phase >= 1f) phase -= 1f;
		return ampmod ? am_buffer[sampleNo]*val*volume : (val + applySyncCorrection())*volume;
	}

	// --- IOscillator: buffer-rate variants (used by USE_BUFFER_PATH=true, the default) ---

	public void processBuffer1st(final int nframes, final float vol,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer,
			final float[] modEnvBuf, final float[] outBuf) {
		// Hoist all P.* reads at chunk boundary.
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv1Depth = P.VALXC[paramModEnv1Pitch];
		final float pitchModEnv2Depth = P.VALXC[paramModEnv2Pitch];
		final float pitchModPressDepth = P.VALXC[paramModPressPitch];
		final float pitchModKeyDepth = P.VALXC[isBase ? P.MOD_KEY_PITCH1_AMOUNT : P.MOD_KEY_PITCH2_AMOUNT];
		final float channelPressure = P.CHANNEL_PRESSURE;
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val;
		final float pwLfo2 = mod2Amount * P.VALXC[isBase ? P.MOD_LFO2_PW1_AMOUNT : P.MOD_LFO2_PW2_AMOUNT] * lfo2Val;
		final float pwBase = P.VAL[paramOscPW];
		final float pwLfoDepth = P.VALXC[paramModPW];
		final float pwModEnv1Depth = P.VALC[paramModEnv1PW];
		final float pwModEnv2Depth = P.VALC[paramModEnv2PW];
		final float pwModPressDepth = P.VALXC[isBase ? P.MOD_PRESS_PW1_AMOUNT : P.MOD_PRESS_PW2_AMOUNT];
		final float pwModKeyDepth   = P.VALXC[isBase ? P.MOD_KEY_PW1_AMOUNT   : P.MOD_KEY_PW2_AMOUNT];
		final float pwModVelDepth   = P.VALXC[isBase ? P.MOD_VEL_PW1_AMOUNT   : P.MOD_VEL_PW2_AMOUNT];
		final float pwModWheelDepth = P.VALXC[isBase ? P.MOD_WHEEL_PW1_AMOUNT  : P.MOD_WHEEL_PW2_AMOUNT];
		final float pitchWheelDepth = P.VALXC[isBase ? P.MOD_WHEEL_PITCH1_AMOUNT : P.MOD_WHEEL_PITCH2_AMOUNT];
		final float waveSel = P.VAL[paramOscWave];
		final float env2Val = env2.outValue;
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		final boolean subOn = isBase && P.IS[P.OSC_SUB_VOLUME];
		final float subVol = subOn ? P.VAL[P.OSC_SUB_VOLUME] : 0f;
		final float subFactor = P.IS[P.OSC_SUB_LOW] ? 0.25f : 0.5f;
		// Drift: one step of the slow random walk per chunk, applied as a ratio to phase increment.
		driftValue = driftValue * DRIFT_POLE + (driftRng.nextFloat() - 0.5f) * DRIFT_STEP;
		final float driftRatio = 1f + driftValue;

		float effFreq = effectiveFrequency;
		float p = phase;
		float sp = subPhase;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		final float invSampleRate = 1f / P.SAMPLE_RATE_HZ;

		for (int sampleNo=0; sampleNo<nframes; sampleNo++) {
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			final float modEnvVal = modEnvBuf[sampleNo];
			final float pitchModLfo = 1 - lfoVal*modAmount*pitchDepth - pitchLfo2;
			final float pitchModEnv = modEnvVal*pitchModEnv1Depth + env2Val*pitchModEnv2Depth
					+ channelPressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth;
			final float freq = effFreq * (pitchModLfo + pitchModEnv) * pitchBend;
			final float dt = freq * invSampleRate * driftRatio;
			final float pwMod = lfoVal*modAmount*pwLfoDepth + modEnvVal*pwModEnv1Depth + env2Val*pwModEnv2Depth
					+ channelPressure*pwModPressDepth + kn*pwModKeyDepth + nv*pwModVelDepth + wh*pwModWheelDepth
					+ pwLfo2;
			final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
			final float val = generateSample(waveSel, p, dt, pw);
			float out = val;
			if (subOn) {
				out += generateSubSample(sp, dt * subFactor) * subVol;
			}
			am_buffer[sampleNo] = out;
			outBuf[sampleNo] = out * vol;
			p += dt;
			if (p >= 1f) {
				p -= 1f;
				syncOnFrameBuffer[sampleNo] = true;
			} else {
				syncOnFrameBuffer[sampleNo] = false;
			}
			sp += dt * subFactor;
			if (sp >= 1f) sp -= 1f;
		}
		effectiveFrequency = effFreq;
		phase = p;
		subPhase = sp;
	}

	public void processBuffer2nd(final int nframes, final float vol,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer,
			final float[] modEnvBuf, final float[] outBuf) {
		// Hoist
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv1Depth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitch2Depth = P.VALXC[paramModPitch];
		final float pitch2ModEnv1Depth = P.VALXC[paramModEnv1Pitch];
		final float pitch2ModEnv2Depth = P.VALXC[paramModEnv2Pitch];
		final float pitch2ModPressDepth = P.VALXC[paramModPressPitch];
		final float pitch2ModKeyDepth = P.VALXC[P.MOD_KEY_PITCH2_AMOUNT];
		final float pitch2WheelDepth  = P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT];
		final float channelPressure = P.CHANNEL_PRESSURE;
		final float wh = P.VAL[P.MOD_WHEEL];
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float ampModAmount = P.VALC[P.MOD_ENV1_AM_AMOUNT];
		final float lfoRingAmt = P.VALXC[P.MOD_LFO_RING_AMOUNT];
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float lfo2RingDepth = P.VALXC[P.MOD_LFO2_RING_AMOUNT];
		final float ringLfo2 = mod2Amount * lfo2RingDepth * lfo2Val;
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val;
		final float pitch2Lfo2Half = mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1);
		final float pwLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PW2_AMOUNT] * lfo2Val;
		final float env2RingAmt = P.VALXC[P.MOD_ENV2_RING_AMOUNT];
		final float pressRingAmt = P.VALXC[P.MOD_PRESS_RING_AMOUNT];
		final float keyRingAmt = P.VALXC[P.MOD_KEY_RING_AMOUNT];
		final float velRingAmt = P.VALXC[P.MOD_VEL_RING_AMOUNT];
		final float wheelRingAmt = P.VALXC[P.MOD_WHEEL_RING_AMOUNT];
		final float pwModWheelDepth = P.VALXC[P.MOD_WHEEL_PW2_AMOUNT];
		final float osc2AmBase = P.VAL[P.OSC2_AM];
		final boolean osc2AmIs = P.IS[P.OSC2_AM];
		final boolean osc2SyncIs = P.IS[P.OSC2_SYNC];
		final float pwBase = P.VAL[paramOscPW];
		final float pwLfoDepth = P.VALXC[paramModPW];
		final float pwModEnv1Depth = P.VALC[paramModEnv1PW];
		final float pwModEnv2Depth = P.VALC[paramModEnv2PW];
		final float pwModPressDepth = P.VALXC[P.MOD_PRESS_PW2_AMOUNT];
		final float pwModKeyDepth   = P.VALXC[P.MOD_KEY_PW2_AMOUNT];
		final float pwModVelDepth   = P.VALXC[P.MOD_VEL_PW2_AMOUNT];
		final float waveSel = P.VAL[paramOscWave];
		final float env2Val = env2.outValue;
		final float kn = keyNorm;
		final float nv = noteVelocity;

		float effFreq = effectiveFrequency;
		float p = phase;
		boolean ampmodLocal = ampmod;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		final float invSampleRate = 1f / P.SAMPLE_RATE_HZ;

		for (int sampleNo=0; sampleNo<nframes; sampleNo++) {
			if (ampmodLocal && !osc2AmIs) {
				effFreq = targetFreq;
			}
			final float modEnvVal = modEnvBuf[sampleNo];
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			final float ampamount = FastCalc.ensureRange(osc2AmBase
					+ lfoVal*modAmount*lfoRingAmt
					+ modEnvVal*ampModAmount
					+ env2Val*env2RingAmt
					+ channelPressure*pressRingAmt
					+ kn*keyRingAmt
					+ nv*velRingAmt
					+ wh*wheelRingAmt
					+ ringLfo2, 0, 1);
			ampmodLocal = ampamount > 0 || ampModAmount != 0 || lfoRingAmt != 0
					|| env2RingAmt != 0 || pressRingAmt != 0 || keyRingAmt != 0
					|| velRingAmt != 0 || wheelRingAmt != 0 || lfo2RingDepth != 0;
			if (ampmodLocal) {
				effFreq = targetFreq * (ampamount * 4);
			} else {
				if (effFreq != targetFreq) {
					if (effFreq < targetFreq) effFreq += glide;
					else effFreq -= glide;
					if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
				}
			}
			final float pitchModLfo = 1 - lfoVal*modAmount*pitchDepth - pitchLfo2;
			final float pitchModEnv = modEnvVal*pitchModEnv1Depth;
			final float pitch2Lfo = ((lfoVal+1)*modAmount*0.5f*pitch2Depth) + 1 + pitch2Lfo2Half;
			final float pitch2Env = modEnvVal*pitch2ModEnv1Depth + env2Val*pitch2ModEnv2Depth
					+ channelPressure*pitch2ModPressDepth + kn*pitch2ModKeyDepth + wh*pitch2WheelDepth;
			final float freq = effFreq * (pitchModLfo + pitchModEnv) * pitchBend * (pitch2Lfo + pitch2Env);
			final float dt = freq * invSampleRate;
			final float pwMod = lfoVal*modAmount*pwLfoDepth + modEnvVal*pwModEnv1Depth + env2Val*pwModEnv2Depth
					+ channelPressure*pwModPressDepth + kn*pwModKeyDepth + nv*pwModVelDepth + wh*pwModWheelDepth
					+ pwLfo2;
			final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
			final float savedAccum = triangleAccum;
			float val = generateSample(waveSel, p, dt, pw);
			if (!ampmodLocal && osc2SyncIs && syncOnFrameBuffer[sampleNo]) {
				triangleAccum = savedAccum;
				final float afterVal = generateSample(waveSel, 0f, dt, pw);
				syncCorrection += val - afterVal;
				syncFadeRemaining = SYNC_FADE_SAMPLES;
				syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
				p = 0f;
				val = afterVal;
			}
			outBuf[sampleNo] = ampmodLocal ? am_buffer[sampleNo]*val*vol : (val + applySyncCorrection())*vol;
			p += dt;
			if (p >= 1f) p -= 1f;
		}
		effectiveFrequency = effFreq;
		phase = p;
		ampmod = ampmodLocal;
	}
}
