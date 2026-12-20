package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * West engine: a complex oscillator after the Buchla 259. An internal
 * modulator (sine, triangle or saw; Ratio: free rates from 0.1 to 16 Hz on
 * the fader's lowest steps, then FM's ratios to the note) drives
 * through-zero linear FM (Index: the sine's frequency swings by Index ×
 * the note, through zero and backwards beyond 1) and AM (1 = ring) of a
 * sine, which then goes through a sine wavefolder: sin(π/2 · (g·x + s)),
 * the fold gain g from 1 to {@link #FOLD_MAX} by Timbre, s the Symmetry
 * offset (even harmonics). A DC blocker (~5 Hz) follows: ring and FM at
 * ratio 1 have DC. The {@link Contour} moves the fold gain over the note.
 * OSC 2 can take OSC 1's signal as its modulator ({@link P#WEST2_MODSRC}).
 *
 * No oversampling: the sine folder is clean to about C6 with a sine
 * modulator (prototype, 2026-12-20, samples-audition/west-proto); higher up
 * and with deep FM it aliases, which is taken, as in the FM engine: no
 * bound makes a control dead. The triangle and saw modulators are
 * band-limited (BLAMP, BLEP); above {@link #BLEP_MAX_INC} of the sample rate
 * the modulator is a sine.
 *
 * Matrix: the Wave n column moves Timbre, the PW n column Index (Env 1 / 2
 * on the plain centred curve there, as FM's Feedback). Sources that change
 * once per buffer and the faders are ramped across the buffer.
 *
 * Audio thread: allocation-free, no Math.floor or Math.sin per sample
 * (phases wrap by rounding to the nearest whole cycle, {@link #MAGIC}), the
 * modulator's wave chosen per buffer, not per sample.
 */
public class WestOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** Free modulator rates of the Ratio fader's lowest steps, in Hz (not key-tracked). */
	public static final float[] FREE_RATES = { .1f, .25f, .5f, 1, 2, 4, 8, 16 };
	/** All steps of the Ratio fader: the free rates, then FM's ratios */
	public static final int RATIO_STEPS = FREE_RATES.length + FmOscillator.RATIOS.length;
	private static final float[] TRACK = new float[RATIO_STEPS], FREE_HZ = new float[RATIO_STEPS];
	static {
		for (int i = 0; i < FREE_RATES.length; i++) FREE_HZ[i] = FREE_RATES[i];
		for (int i = 0; i < FmOscillator.RATIOS.length; i++) TRACK[FREE_RATES.length + i] = FmOscillator.RATIOS[i];
	}
	/** Peak frequency swing at Index 1, in multiples of the note (curve: Index²). */
	public static final float INDEX_MAX = 8f;
	/** Fold gain at Timbre 1 (1 at Timbre 0: a sine just bent) */
	public static final float FOLD_MAX = 10f;
	/** Symmetry's offset at its ends, in units of the folder's input */
	public static final float SYM_MAX = 1f;
	/** The modulator waves (Mod Wave), names as the faders' glyphs */
	public static final String[] MOD_WAVE_NAMES = { "Sine", "Tri", "Saw" };
	public static final int MOD_SINE = 0, MOD_TRI = 1, MOD_SAW = 2;
	/** OSC 1's signal as OSC 2's modulator is clamped to ±this */
	private static final float EXT_CLAMP = 2f;
	/** Above this phase step per sample the triangle and saw modulators turn
	 * into a sine (their corrections would overlap) */
	private static final float BLEP_MAX_INC = .25f;
	/** DC blocker pole: about 5 Hz at 48 kHz */
	private static final float DC_R = .9993f;
	private static final float MAX_INC = .45f;
	/** x - ((x + MAGIC) - MAGIC) is x less its nearest whole number, in floats
	 * (|x| < 2^22): a branch-free phase wrap to [-0.5, 0.5] */
	private static final float MAGIC = 12582912f;
	private static final float PI2F = (float) (2 * Math.PI);

	/** The Ratio fader's step (NaN → the lowest). */
	public static int ratioStep(final float v) {
		return FmWaves.step(v, RATIO_STEPS);
	}

	/** The Ratio fader's ratio to the note, 0 on a free step. */
	public static float ratio(final float v) {
		return TRACK[ratioStep(v)];
	}

	/** The Ratio fader's free rate in Hz, 0 on a ratio step. */
	public static float freeHz(final float v) {
		return FREE_HZ[ratioStep(v)];
	}

	/** The Ratio fader value for a ratio of FM's list (the nearest step below or at it). */
	public static float ratioValue(final float ratio) {
		final int i = Math.round(FmOscillator.ratioValue(ratio) * (FmOscillator.RATIOS.length - 1));
		return (FREE_RATES.length + i) / (float) (RATIO_STEPS - 1);
	}

	/** The Ratio fader value for free rate number i (0 … FREE_RATES.length − 1). */
	public static float freeValue(final int i) {
		return i / (float) (RATIO_STEPS - 1);
	}

	/** Index at fader value v: the peak swing in multiples of the note. */
	public static float indexValue(final float v) {
		return INDEX_MAX * v * v;
	}

	/** The Mod Wave fader's wave (NaN → Sine). */
	public static int modWave(final float v) {
		return FmWaves.step(v, MOD_WAVE_NAMES.length);
	}

	/** The fold depth's half-life in seconds for the Contour fader (FM's law); 0 = no decay. */
	public static float decaySeconds(final float c) {
		return FmOscillator.decaySeconds(c);
	}

	/** sin(2π q) for q in [-0.5, 0.5]: folded to ±0.25, FastCalc's polynomial. */
	static float sinR(final float q) {
		final float c = q > -.25f ? (q < .25f ? q : .25f) : -.25f;
		final float x = PI2F * (c + c - q);
		final float x2 = x * x;
		return x * (1f - x2 * (1f / 6f - x2 * (1f / 120f - x2 * (1f / 5040f - x2 * (1f / 362880f)))));
	}

	/** sin(2π v) for any |v| < 2^22. */
	static float sinTurn(final float v) {
		return sinR(v - ((v + MAGIC) - MAGIC));
	}

	private final LFO lfo;
	private final LFO lfo2;

	private final int ratioIx, indexIx, modWaveIx, timbreIx, symIx, amIx, contourIx;
	private final int wfLfoIx, wfEnv1Ix, wfEnv2Ix, wfPressIx, wfKeyIx, wfVelIx, wfWheelIx, wfLfo2Ix, wfTuringIx;
	private final int pwLfoIx, pwEnv1Ix, pwEnv2Ix, pwPressIx, pwKeyIx, pwVelIx, pwWheelIx, pwLfo2Ix, pwTuringIx;

	/** Set by the voice before OSC 2 renders: undoes the level OSC 1's signal
	 * has in am_buffer (an Exciter's trim), so the modulator is near ±1. */
	public float extGain = 1;

	private float pc = 0, pm = 0;   // the sine's and the modulator's phase (cycles, ±0.5)
	private float pf = 0;           // OSC 1: the note's own phase, for OSC 2's sync marks
	private float dcX1 = 0, dcY = 0; // DC blocker
	private float decayEnv = 1, swellLeft = 1;
	private float timbrePrev, indexPrev, symPrev, amPrev, decayPrev;
	private boolean fresh = true;

	private final float[] incScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] modScratch = new float[P.SAMPLE_BUFFER_SIZE];
	// per-sample fallback (AnalogSynthVoice.USE_BUFFER_PATH = false)
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public WestOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		final int o = primaryOrSecondary ? 0 : 1;
		final boolean one = primaryOrSecondary;
		ratioIx = P.WEST1_RATIO + o;
		indexIx = P.WEST1_INDEX + o;
		modWaveIx = P.WEST1_MODWAVE + o;
		timbreIx = P.WEST1_TIMBRE + o;
		symIx = P.WEST1_SYM + o;
		amIx = P.WEST1_AM + o;
		contourIx = P.WEST1_CONTOUR + o;
		// Timbre: the matrix's Wave n column
		wfLfoIx = one ? P.MOD_WAVE1_AMOUNT : P.MOD_WAVE2_AMOUNT;
		wfEnv1Ix = one ? P.MOD_ENV1_WAVE_AMOUNT : P.MOD_ENV1_WAVE2_AMOUNT;
		wfEnv2Ix = one ? P.MOD_ENV2_WAVE1_AMOUNT : P.MOD_ENV2_WAVE2_AMOUNT;
		wfPressIx = one ? P.MOD_PRESS_WAVE1_AMOUNT : P.MOD_PRESS_WAVE2_AMOUNT;
		wfKeyIx = one ? P.MOD_KEY_WAVE1_AMOUNT : P.MOD_KEY_WAVE2_AMOUNT;
		wfVelIx = one ? P.MOD_VEL_WAVE1_AMOUNT : P.MOD_VEL_WAVE2_AMOUNT;
		wfWheelIx = one ? P.MOD_WHEEL_WAVE1_AMOUNT : P.MOD_WHEEL_WAVE2_AMOUNT;
		wfLfo2Ix = one ? P.MOD_LFO2_WAVE1_AMOUNT : P.MOD_LFO2_WAVE2_AMOUNT;
		wfTuringIx = one ? P.MOD_TURING_WAVE1_AMOUNT : P.MOD_TURING_WAVE2_AMOUNT;
		// Index: the PW n column
		pwLfoIx = one ? P.MOD_PW1_AMOUNT : P.MOD_PW2_AMOUNT;
		pwEnv1Ix = one ? P.MOD_ENV1_PW1_AMOUNT : P.MOD_ENV1_PW2_AMOUNT;
		pwEnv2Ix = one ? P.MOD_ENV2_PW1_AMOUNT : P.MOD_ENV2_PW2_AMOUNT;
		pwPressIx = one ? P.MOD_PRESS_PW1_AMOUNT : P.MOD_PRESS_PW2_AMOUNT;
		pwKeyIx = one ? P.MOD_KEY_PW1_AMOUNT : P.MOD_KEY_PW2_AMOUNT;
		pwVelIx = one ? P.MOD_VEL_PW1_AMOUNT : P.MOD_VEL_PW2_AMOUNT;
		pwWheelIx = one ? P.MOD_WHEEL_PW1_AMOUNT : P.MOD_WHEEL_PW2_AMOUNT;
		pwLfo2Ix = one ? P.MOD_LFO2_PW1_AMOUNT : P.MOD_LFO2_PW2_AMOUNT;
		pwTuringIx = one ? P.MOD_TURING_PW1_AMOUNT : P.MOD_TURING_PW2_AMOUNT;
		MidiHandler.registerReceiver(this);
	}

	/** A new note on a silent voice: phases, the DC blocker and the Contour
	 * start over, so every note sounds alike (and offline renders repeat). */
	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		pc = 0;
		pm = 0;
		pf = 0;
		dcY = 0;
		decayEnv = 1;
		swellLeft = 1;
		fresh = true;
		syncCorrection = 0;
		syncCorrectionStep = 0;
		syncFadeRemaining = 0;
	}

	/** A legato note (mono, a key still held): the new pitch only. */
	public void legato(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	@Override
	public float processSample1st(final int sampleNo, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		return renderSample(sampleNo, vol, syncOnFrameBuffer, am_buffer, modEnvelope);
	}

	@Override
	public float processSample2nd(final int sampleNo, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		return renderSample(sampleNo, vol, syncOnFrameBuffer, am_buffer, modEnvelope);
	}

	private float renderSample(final int sampleNo, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		modEnvScratch[sampleNo] = modEnvelope.outValue;
		render(sampleNo, sampleNo + 1, vol, syncOnFrameBuffer, am_buffer, modEnvScratch, outScratch);
		return outScratch[sampleNo];
	}

	/** Buffer-rate render for OSC 1: fills am_buffer and the sync flags for OSC 2. */
	public void processBuffer1st(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	/** Buffer-rate render for OSC 2: reads am_buffer and the sync flags OSC 1 left. */
	public void processBuffer2nd(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	private static float clamp01(final float v) {
		return v > 0 ? (v < 1 ? v : 1) : 0; // NaN → 0
	}

	/** Circular distance of phase q (±0.5) from phase c, in cycles. */
	private static float dist(final float q, final float c) {
		final float d = Math.abs(q - c);
		return d < .5f ? d : 1f - d;
	}

	private void render(final int from, final int to, final float vol, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		final boolean second = isSecond;
		final int n = to - from;
		final float invN = 1f / n;
		final float invSr = 1f / P.SAMPLE_RATE_HZ;

		// pitch, as the other engines (OSC 2: plus its own Pitch 2 column)
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnvDepth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitchModEnv2Depth = P.VALXC[P.MOD_ENV2_PITCH_AMOUNT];
		final float pitchModPressDepth = P.VALXC[P.MOD_PRESS_PITCH_AMOUNT];
		final float pitchModKeyDepth = P.VALXC[P.MOD_KEY_PITCH1_AMOUNT];
		final float pitchWheelDepth = P.VALXC[P.MOD_WHEEL_PITCH1_AMOUNT];
		final float pitch2Depth = second ? P.VALXC[P.MOD_PITCH2_AMOUNT] : 0;
		final float pitch2ModEnvDepth = second ? P.VALXC[P.MOD_ENV1_PITCH2_AMOUNT] : 0;
		final float pitch2ModEnv2Depth = second ? P.VALXC[P.MOD_ENV2_PITCH2_AMOUNT] : 0;
		final float pitch2ModPressDepth = second ? P.VALXC[P.MOD_PRESS_PITCH2_AMOUNT] : 0;
		final float pitch2ModKeyDepth = second ? P.VALXC[P.MOD_KEY_PITCH2_AMOUNT] : 0;
		final float pitch2WheelDepth = second ? P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT] : 0;
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE;
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float pitch2Lfo2Half = second ? mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1) + 0.5f * P.VALXC[P.MOD_TURING_PITCH2_AMOUNT] * (tmv + 1) : 0;
		final float env2v = env2Val;
		final float pressure = P.CHANNEL_PRESSURE;
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];

		// ring mod (OSC 2): 0 plain, 1 OSC 1 × OSC 2, AM between
		final float osc2AmBase = second ? P.VAL[P.OSC2_AM] : 0;
		final float ampModAmount = second ? P.VALC[P.MOD_ENV1_AM_AMOUNT] : 0;
		final float lfoRingAmt = second ? P.VALXC[P.MOD_LFO_RING_AMOUNT] : 0;
		final float ringCtl = second ? osc2AmBase + env2v * P.VALXC[P.MOD_ENV2_RING_AMOUNT]
				+ pressure * P.VALXC[P.MOD_PRESS_RING_AMOUNT] + kn * P.VALXC[P.MOD_KEY_RING_AMOUNT]
				+ nv * P.VALXC[P.MOD_VEL_RING_AMOUNT] + wh * P.VALXC[P.MOD_WHEEL_RING_AMOUNT]
				+ mod2Amount * P.VALXC[P.MOD_LFO2_RING_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_RING_AMOUNT] : 0;
		final boolean syncIs = second && P.IS[P.OSC2_SYNC];

		// Timbre (Wave n) and Index (PW n): the fader plus its matrix column;
		// LFO 1 and Env 1 per sample, the rest ramped across the buffer
		final float tLfo = P.VALXC[wfLfoIx] * modAmount;
		final float tEnv1 = P.VALXC[wfEnv1Ix];
		final float timbreCtl = P.VAL[timbreIx] + env2v * P.VALXC[wfEnv2Ix] + pressure * P.VALXC[wfPressIx]
				+ kn * P.VALXC[wfKeyIx] + nv * P.VALXC[wfVelIx] + wh * P.VALXC[wfWheelIx]
				+ mod2Amount * P.VALXC[wfLfo2Ix] * lfo2Val + tmv * P.VALXC[wfTuringIx];
		final float iLfo = P.VALXC[pwLfoIx] * modAmount;
		final float iEnv1 = P.VALC[pwEnv1Ix];
		final float indexCtl = P.VAL[indexIx] + env2v * P.VALC[pwEnv2Ix] + pressure * P.VALXC[pwPressIx]
				+ kn * P.VALXC[pwKeyIx] + nv * P.VALXC[pwVelIx] + wh * P.VALXC[pwWheelIx]
				+ mod2Amount * P.VALXC[pwLfo2Ix] * lfo2Val + tmv * P.VALXC[pwTuringIx];
		final float symCtl = SYM_MAX * P.VALC[symIx];
		final float amCtl = P.VAL[amIx];

		// Contour: a decay (the fold gain's extra halves every decaySec) or a
		// swell (it rises from none); static: full
		final float contour = P.VAL[contourIx];
		final float decaySec = decaySeconds(contour);
		final float swellSec = Contour.swellSeconds(contour);
		float decayNow = decaySec > 0 ? decayEnv * FastCalc.exp2(-n * invSr / decaySec) : 1;
		if (decayNow < 1e-4f) decayNow = 0;
		float swellNow = swellSec > 0 ? swellLeft * FastCalc.exp2(-n * invSr / swellSec) : 0;
		if (swellNow < 1e-4f) swellNow = 0;
		final float decayEnd = decayNow * (1 - swellNow);

		if (fresh) {
			timbrePrev = timbreCtl;
			indexPrev = indexCtl;
			symPrev = symCtl;
			amPrev = amCtl;
			decayPrev = decayEnv * (1 - (swellSec > 0 ? swellLeft : 0));
			// the blocker starts settled on the fold's value at rest: no thump
			dcX1 = sinTurn(.25f * symCtl);
			fresh = false;
		}

		// A: pitch → the sine's phase step; OSC 1 marks its note's cycles for
		// OSC 2's sync (the unmodulated note: deep FM doesn't move them)
		final int rs = ratioStep(P.VAL[ratioIx]);
		final float track = TRACK[rs];
		final float freeInc = FREE_HZ[rs] * invSr;
		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		float incMax = 0;
		float f = pf;
		for (int i = from; i < to; i++) {
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else if (effFreq > targetFreq) effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(i);
			final float modEnvVal = modEnvBuf[i];
			final float pitchLfo = (1 - lfoVal * modAmount * pitchDepth)
					+ modEnvVal * pitchModEnvDepth + env2v * pitchModEnv2Depth
					+ pressure * pitchModPressDepth + kn * pitchModKeyDepth + wh * pitchWheelDepth
					- pitchLfo2;
			final float pitchAsymm = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal + 1) * modAmount * 0.5f * pitch2Depth)
					+ modEnvVal * pitch2ModEnvDepth + env2v * pitch2ModEnv2Depth
					+ pressure * pitch2ModPressDepth + kn * pitch2ModKeyDepth + wh * pitch2WheelDepth
					+ pitch2Lfo2Half));
			final float incRaw = effFreq * pitchLfo * pitchBend * pitchAsymm * invSr;
			final float inc = incRaw > 0 ? (incRaw < MAX_INC ? incRaw : MAX_INC) : 0; // NaN → 0
			incScratch[i] = inc;
			incMax = inc > incMax ? inc : incMax;
			if (!second) {
				f += inc;
				if (f >= 1) {
					f -= 1;
					syncOnFrameBuffer[i] = true;
					syncFrac[i] = f / inc;
				}
				else {
					syncOnFrameBuffer[i] = false;
				}
			}
		}
		pf = f;

		// B: the modulator, one loop per wave
		final boolean ext = second && P.IS[P.WEST2_MODSRC];
		final int wave = ext ? -1 : (track * incMax + freeInc >= BLEP_MAX_INC ? MOD_SINE : modWave(P.VAL[modWaveIx]));
		float q = pm;
		switch (wave) {
		case -1: {
			final float g = extGain;
			// branch-free (fmin / fmax): how loud OSC 1 gets is up to the
			// patch, so no clamp branch may be one the warm-up never took
			for (int i = from; i < to; i++) {
				modScratch[i] = Math.max(-EXT_CLAMP, Math.min(EXT_CLAMP, am_buffer[i] * g));
			}
			break;
		}
		case MOD_TRI:
			for (int i = from; i < to; i++) {
				final float incM = Math.min(track * incScratch[i] + freeInc, MAX_INC);
				// sine-phased triangle: 0 at 0, peaks at ±¼; corners band-limited
				final float c = q > -.25f ? (q < .25f ? q : .25f) : -.25f;
				final float bend = 8f * incM;
				final float invDt = 1f / Math.max(incM, 1e-6f);
				modScratch[i] = 4f * (c + c - q)
						- bend * rampTail(dist(q, .25f) * invDt)
						+ bend * rampTail(dist(q, -.25f) * invDt);
				q += incM;
				q -= (q + MAGIC) - MAGIC;
				if (syncIs && syncOnFrameBuffer[i]) q = 0;
			}
			break;
		case MOD_SAW:
			for (int i = from; i < to; i++) {
				final float incM = Math.min(track * incScratch[i] + freeInc, MAX_INC);
				// 2q, falling by 2 at ±½; the jump band-limited
				final float invDt = 1f / Math.max(incM, 1e-6f);
				final float tail = stepTail((.5f - Math.abs(q)) * invDt);
				modScratch[i] = 2f * q - 2f * Math.copySign(tail, q);
				q += incM;
				q -= (q + MAGIC) - MAGIC;
				if (syncIs && syncOnFrameBuffer[i]) q = 0;
			}
			break;
		default:
			for (int i = from; i < to; i++) {
				modScratch[i] = sinR(q);
				q += Math.min(track * incScratch[i] + freeInc, MAX_INC);
				q -= (q + MAGIC) - MAGIC;
				if (syncIs && syncOnFrameBuffer[i]) q = 0;
			}
		}
		pm = q;

		// C: FM and AM of the sine, the folder, sync, DC blocker, ring, out
		float tR = timbrePrev, iR = indexPrev, sR = symPrev, aR = amPrev, dR = decayPrev;
		final float tStep = (timbreCtl - timbrePrev) * invN;
		final float iStep = (indexCtl - indexPrev) * invN;
		final float sStep = (symCtl - symPrev) * invN;
		final float aStep = (amCtl - amPrev) * invN;
		final float dStep = (decayEnd - decayPrev) * invN;
		final float foldSpan = FOLD_MAX - 1;
		float p = pc, x1 = dcX1, y1 = dcY;
		for (int i = from; i < to; i++) {
			final float m = modScratch[i];
			final float lfoVal = lfo.bufferedValueAt(i);
			final float modEnvVal = modEnvBuf[i];
			final float t = clamp01(tR + lfoVal * tLfo + modEnvVal * tEnv1);
			final float a = clamp01(iR + lfoVal * iLfo + modEnvVal * iEnv1);
			final float am = clamp01(aR);
			tR += tStep;
			iR += iStep;
			sR += sStep;
			aR += aStep;
			dR += dStep;
			// through zero: the step may go negative, and past a whole cycle
			p += incScratch[i] * (1f + INDEX_MAX * a * a * m);
			p -= (p + MAGIC) - MAGIC;
			final float x = sinR(p) * (1f + am * (m - 1f));
			float y = sinTurn(.25f * ((1f + foldSpan * t * dR) * x + sR));
			if (syncIs && syncOnFrameBuffer[i]) {
				// restart with OSC 1's cycle (the sine at 0); fade the jump
				final float after = sinTurn(.25f * sR);
				syncCorrection += y - after;
				syncFadeRemaining = SYNC_FADE_SAMPLES;
				syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
				p = 0;
				y = after;
			}
			if (second) y += applySyncCorrection();
			final float out = y - x1 + DC_R * y1;
			x1 = y;
			y1 = out;
			if (second) {
				final float ring = FastCalc.ensureRange(ringCtl + lfoVal * modAmount * lfoRingAmt + modEnvVal * ampModAmount, 0, 1);
				outBuf[i] = out * (1 + ring * (am_buffer[i] - 1)) * vol;
			}
			else {
				am_buffer[i] = out;
				outBuf[i] = out * vol;
			}
		}

		// keep NaN out for good. Bounds no finite signal reaches (the fold
		// is ±1, but a sync fade adds up to ±2 and more on fast resets): a
		// branch the warm-up can't take must never be taken while playing,
		// or C2 throws the compiled render away (2026-12-20, Pi: 341 %)
		if (!(p <= 1 && p >= -1)) p = 0;
		if (!(pm <= 1 && pm >= -1)) pm = 0;
		if (!(pf < 1 && pf >= 0)) pf = 0;
		if (!(x1 <= 1e3f && x1 >= -1e3f)) x1 = 0;
		if (!(y1 <= 1e3f && y1 >= -1e3f)) y1 = 0;
		pc = p;
		dcX1 = x1;
		dcY = y1;
		effectiveFrequency = effFreq;
		timbrePrev = timbreCtl;
		indexPrev = indexCtl;
		symPrev = symCtl;
		amPrev = amCtl;
		decayPrev = decayEnd;
		decayEnv = decayNow;
		swellLeft = swellNow;
	}
}
