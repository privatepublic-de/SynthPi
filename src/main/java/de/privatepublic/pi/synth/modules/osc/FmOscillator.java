package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * FM engine: one modulator → carrier pair (phase modulation, as in the OPL
 * chips and the DX7). The modulator runs at Ratio × the carrier's pitch,
 * detuned by Fine, and modulates itself (Feedback: the mean of its last two
 * outputs, as the OPL does, so it stays stable); the carrier's phase is
 * pushed by the modulator times the index (Amount). Each operator has one of
 * the eight {@link FmWaves}. OSC 1 and OSC 2 are two such pairs: Mix,
 * Ringmod, OSC 2 Tune and Sync work between them as in the other engines.
 *
 * The index follows Amount plus its matrix column (Wave n), times Key
 * scaling (Key) and the {@link Contour} (falling or rising over the note), and is capped by Carson's rule so the main
 * sidebands stay below {@link #NYQUIST_SHARE} of the sample rate, but never
 * below {@link #INDEX_FLOOR}: some aliasing is taken, high ratios and high
 * notes keep their FM character instead of turning into a sine. A pointy
 * modulator wave and feedback widen the spectrum by what their (falling)
 * harmonics add, not as if each were at full strength. Pointy carrier waves
 * turn into a sine where even those weighted harmonics wouldn't fit (from
 * about G7 at 48 kHz; was E6 before 2026-12-18).
 * Matrix sources that only change once per buffer (Env 2, LFO 2, Turing,
 * key, velocity, wheel, pressure) and the parameter values are ramped
 * across the buffer, so a fast envelope on the index doesn't step.
 *
 * Audio thread: allocation-free, no Math.sin per sample, no random numbers
 * (Seeds keep the other engines' renders repeatable).
 */
public class FmOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** Modulator : carrier ratios of the Ratio fader, in its steps. */
	public static final float[] RATIOS = { .25f, .5f, 1, 1.5f, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 16, 20, 24, 28, 32 };
	/** Peak modulation index at Amount 1, in radians (curve: Amount²). */
	public static final float INDEX_MAX = 12f;
	/** Peak feedback at Feedback 1, in radians (curve: Feedback²): the
	 * modulator turns from a saw-like buzz into noise from about 2 rad on,
	 * the top of the fader, as the OPL's highest feedback does. */
	public static final float FEEDBACK_MAX = 2.6f;
	/** Sidebands stay below this share of the sample rate. */
	private static final float NYQUIST_SHARE = .45f;
	/** Index bound, Carson's rule: the main sidebands reach (index + 1)·hm
	 * modulator frequencies out, hm the modulator's spread: 1 for a sine, plus
	 * HARMONIC_WEIGHT per extra harmonic of a pointy wave (the carrier's
	 * counted the same way, for its blend to a sine and the cap) and
	 * FEEDBACK_SPREAD per radian of feedback (their harmonics fall off, so
	 * counting them at full strength, as before 2026-12-18, left high ratios
	 * nearly no index). */
	private static final float HARMONIC_WEIGHT = .35f, FEEDBACK_SPREAD = .5f;
	/** The index the cap never goes below, in radians: the ratio stays audible
	 * on every note, at the price of aliasing high up. */
	public static final float INDEX_FLOOR = 2f;
	/** Contour's decay: the index halves in 20 ms at its shortest, in 10 s at its longest. */
	private static final float DECAY_SHORTEST = .02f, DECAY_SPAN = 500f;
	private static final float INV_2PI = (float) (1 / (2 * Math.PI));

	/** The Ratio fader's ratio (NaN → the lowest). */
	public static float ratio(final float v) {
		return RATIOS[FmWaves.step(v, RATIOS.length)];
	}

	/** The Ratio fader value for a ratio of the list (the nearest step below or at it). */
	public static float ratioValue(final float ratio) {
		int i = 0;
		while (i < RATIOS.length - 1 && RATIOS[i + 1] <= ratio) i++;
		return i / (float) (RATIOS.length - 1);
	}

	/** Index at Amount v, in radians, before Key and Decay. */
	public static float indexRadians(final float v) {
		return INDEX_MAX * v * v;
	}

	/** Feedback at Feedback v, in radians. */
	public static float feedbackRadians(final float v) {
		return FEEDBACK_MAX * v * v;
	}

	/** Index half-life in seconds for the Contour fader; 0 = no decay (static or swell). */
	public static float decaySeconds(final float c) {
		final float v = Contour.decayPos(c);
		return v >= 0 ? DECAY_SHORTEST * (float) Math.pow(DECAY_SPAN, Math.min(v, 1f)) : 0;
	}

	private final LFO lfo;
	private final LFO lfo2;

	// the parameters and matrix depths of this pair (OSC 1 or OSC 2)
	private final int ratioIx, fineIx, amountIx, feedbackIx, modWaveIx, carWaveIx, contourIx, keyIx;
	private final int wfLfoIx, wfEnv1Ix, wfEnv2Ix, wfPressIx, wfKeyIx, wfVelIx, wfWheelIx, wfLfo2Ix, wfTuringIx;
	private final int pwLfoIx, pwEnv1Ix, pwEnv2Ix, pwPressIx, pwKeyIx, pwVelIx, pwWheelIx, pwLfo2Ix, pwTuringIx;

	private float phC = 0, phM = 0;   // carrier, modulator phase (cycles)
	private float fb1 = 0, fb2 = 0;   // the modulator's last two outputs
	private float carPush = 0;        // the carrier's last phase offset (cycles)
	/** Contour: the decay's factor, and the swell's distance from full (1 − its factor) */
	private float decayEnv = 1, swellLeft = 1;
	// the per-buffer part of Amount, Feedback and the index cap where the last buffer ended
	private float amountPrev, feedbackPrev, capPrev, decayPrev;
	private boolean fresh = true;

	// per-sample fallback (AnalogSynthVoice.USE_BUFFER_PATH = false)
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public FmOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		final boolean one = primaryOrSecondary;
		ratioIx = one ? P.FM1_RATIO : P.FM2_RATIO;
		fineIx = one ? P.FM1_FINE : P.FM2_FINE;
		amountIx = one ? P.FM1_AMOUNT : P.FM2_AMOUNT;
		feedbackIx = one ? P.FM1_FEEDBACK : P.FM2_FEEDBACK;
		modWaveIx = one ? P.FM1_MODWAVE : P.FM2_MODWAVE;
		carWaveIx = one ? P.FM1_CARWAVE : P.FM2_CARWAVE;
		contourIx = one ? P.FM1_CONTOUR : P.FM2_CONTOUR;
		keyIx = one ? P.FM1_KEY : P.FM2_KEY;
		// Amount: the matrix's Wave n column
		wfLfoIx = one ? P.MOD_WAVE1_AMOUNT : P.MOD_WAVE2_AMOUNT;
		wfEnv1Ix = one ? P.MOD_ENV1_WAVE_AMOUNT : P.MOD_ENV1_WAVE2_AMOUNT;
		wfEnv2Ix = one ? P.MOD_ENV2_WAVE1_AMOUNT : P.MOD_ENV2_WAVE2_AMOUNT;
		wfPressIx = one ? P.MOD_PRESS_WAVE1_AMOUNT : P.MOD_PRESS_WAVE2_AMOUNT;
		wfKeyIx = one ? P.MOD_KEY_WAVE1_AMOUNT : P.MOD_KEY_WAVE2_AMOUNT;
		wfVelIx = one ? P.MOD_VEL_WAVE1_AMOUNT : P.MOD_VEL_WAVE2_AMOUNT;
		wfWheelIx = one ? P.MOD_WHEEL_WAVE1_AMOUNT : P.MOD_WHEEL_WAVE2_AMOUNT;
		wfLfo2Ix = one ? P.MOD_LFO2_WAVE1_AMOUNT : P.MOD_LFO2_WAVE2_AMOUNT;
		wfTuringIx = one ? P.MOD_TURING_WAVE1_AMOUNT : P.MOD_TURING_WAVE2_AMOUNT;
		// Feedback: the PW n column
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

	/**
	 * A new note on a silent voice: phases, feedback and the Contour
	 * start over, so every note of a patch sounds alike (and offline renders
	 * repeat). Legato notes take {@link #legato} instead.
	 */
	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		phC = 0;
		phM = 0;
		fb1 = 0;
		fb2 = 0;
		carPush = 0;
		decayEnv = 1;
		swellLeft = 1;
		fresh = true;
		syncCorrection = 0;
		syncCorrectionStep = 0;
		syncFadeRemaining = 0;
	}

	/** A legato note (mono, a key still held): the new pitch only; phases and
	 * the Contour run on, as the envelopes do. */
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

	// one sample of the per-sample fallback (OSC 1 or 2: render knows which)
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

	private void render(final int from, final int to, final float vol, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		final boolean second = isSecond;
		final int n = to - from;
		final float invN = 1f / n;
		final float sr = P.SAMPLE_RATE_HZ;
		final float invSr = 1f / sr;
		final float limitHz = NYQUIST_SHARE * sr;
		final float maxInc = NYQUIST_SHARE;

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
		// LFO 2 and the Turing machine run at control rate: one value per buffer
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

		// Amount and Feedback: the fader plus its matrix column. LFO 1 and Env 1
		// change per sample, the rest once per buffer: ramped from where the
		// last buffer ended.
		final float amtLfo = P.VALXC[wfLfoIx] * modAmount;
		final float amtEnv1 = P.VALXC[wfEnv1Ix];
		final float amountCtl = P.VAL[amountIx] + env2v * P.VALXC[wfEnv2Ix] + pressure * P.VALXC[wfPressIx]
				+ kn * P.VALXC[wfKeyIx] + nv * P.VALXC[wfVelIx] + wh * P.VALXC[wfWheelIx]
				+ mod2Amount * P.VALXC[wfLfo2Ix] * lfo2Val + tmv * P.VALXC[wfTuringIx];
		// PW columns read Env 1 / 2 on the plain centred curve, as VA's Shape does
		final float fbLfo = P.VALXC[pwLfoIx] * modAmount;
		final float fbEnv1 = P.VALC[pwEnv1Ix];
		final float feedbackCtl = P.VAL[feedbackIx] + env2v * P.VALC[pwEnv2Ix] + pressure * P.VALXC[pwPressIx]
				+ kn * P.VALXC[pwKeyIx] + nv * P.VALXC[pwVelIx] + wh * P.VALXC[pwWheelIx]
				+ mod2Amount * P.VALXC[pwLfo2Ix] * lfo2Val + tmv * P.VALXC[pwTuringIx];

		final float ratio = ratio(P.VAL[ratioIx]) * FastCalc.exp2(P.VALXC[fineIx] * (100f / 1200f));
		final int modWave = FmWaves.index(P.VAL[modWaveIx]);
		final int carWave = FmWaves.index(P.VAL[carWaveIx]);
		final float carDc = FmWaves.CARRIER_DC[carWave];
		final float carGain = FmWaves.CARRIER_GAIN[carWave];
		// a pointy carrier's harmonics, weighted by how fast they fall off
		final float carHarmonics = 1 + HARMONIC_WEIGHT * (FmWaves.HARMONICS[carWave] - 1);

		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;

		// per buffer, from the pitch at its start: how much of a pointy carrier
		// wave fits, the jumps' width and the index cap. The carrier's harmonic
		// h carries h × the index; the top main sideband sits at
		// hc·fc + (hc·index + 1)·hm·fm (Carson), the cap no lower than INDEX_FLOOR
		final float f0 = Math.min(Math.max(effFreq * pitchBend, 1f), limitHz);
		final float fm0 = f0 * ratio;
		final float fit = limitHz / (f0 * carHarmonics) - 1;
		final float carShape = fit > 0 ? (fit < 1 ? fit : 1) : 0; // 1 = the wave, 0 = a sine
		final float fbNow = clamp01(feedbackCtl);
		final float hc = 1 + (carHarmonics - 1) * carShape;
		final float hm = 1 + HARMONIC_WEIGHT * (FmWaves.HARMONICS[modWave] - 1) + FEEDBACK_SPREAD * feedbackRadians(fbNow);
		final float capRad = ((limitHz - hc * f0) / (hm * fm0) - 1) / hc;
		final float cap = (capRad > INDEX_FLOOR ? capRad : INDEX_FLOOR) * INV_2PI; // cycles
		// a jump in the modulator is a jump in the carrier's phase: spread it so
		// the carrier's frequency swing over it (hc · index · fm / edge) fits too
		final float room = limitHz - hc * f0;
		final float modEdgeMin = room > 0 ? hc * cap * fm0 / room : .2f;
		final float modEdge = Math.max(FmWaves.edge(Math.min(fm0 * invSr, maxInc)), Math.min(modEdgeMin, .2f));

		// Key scaling (×¼ … ×4 over ±4 octaves at the ends) and the Contour:
		// a decay (the index halves every decaySec), or a swell (it rises
		// from 0, half the way left every swellSec); static: both at full. A
		// swell set while a note sounds leaves it at full (swellLeft 0).
		final float keyGain = FastCalc.exp2(-2f * P.VALC[keyIx] * kn);
		final float contour = P.VAL[contourIx];
		final float decaySec = decaySeconds(contour);
		final float swellSec = Contour.swellSeconds(contour);
		float decayNow = decaySec > 0 ? decayEnv * FastCalc.exp2(-n * invSr / decaySec) : 1;
		if (decayNow < 1e-4f) decayNow = 0;
		float swellNow = swellSec > 0 ? swellLeft * FastCalc.exp2(-n * invSr / swellSec) : 0;
		if (swellNow < 1e-4f) swellNow = 0;
		final float decayEnd = decayNow * (1 - swellNow);

		if (fresh) {
			amountPrev = amountCtl;
			feedbackPrev = feedbackCtl;
			capPrev = cap;
			// a swell starts from 0 (a static Contour leaves swellLeft unused)
			decayPrev = decayEnv * (1 - (swellSec > 0 ? swellLeft : 0));
			fresh = false;
		}
		float amtRamp = amountPrev;
		final float amtStep = (amountCtl - amountPrev) * invN;
		float fbRamp = feedbackPrev;
		final float fbStep = (feedbackCtl - feedbackPrev) * invN;
		float capRamp = capPrev;
		final float capStep = (cap - capPrev) * invN;
		float decRamp = decayPrev;
		final float decStep = (decayEnd - decayPrev) * invN;
		final float indexScale = INDEX_MAX * INV_2PI * keyGain;
		final float fbScale = feedbackRadians(1) * INV_2PI * .5f; // × Feedback² × the sum of the last two

		float pc = phC, pm = phM, y1 = fb1, y2 = fb2, push = carPush;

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
			// Pitch 2: octaves (P.PITCH2_OCTAVES); 0 on pair 1, whose depths are 0
			final float pitchAsymm = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal + 1) * modAmount * 0.5f * pitch2Depth)
					+ modEnvVal * pitch2ModEnvDepth + env2v * pitch2ModEnv2Depth
					+ pressure * pitch2ModPressDepth + kn * pitch2ModKeyDepth + wh * pitch2WheelDepth
					+ pitch2Lfo2Half));
			final float freq = effFreq * pitchLfo * pitchBend * pitchAsymm;
			final float incRaw = freq * invSr;
			final float incC = incRaw > 0 ? (incRaw < maxInc ? incRaw : maxInc) : 0;
			final float incMRaw = incC * ratio;
			final float incM = incMRaw < maxInc ? incMRaw : maxInc;

			final float a = clamp01(amtRamp + lfoVal * amtLfo + modEnvVal * amtEnv1);
			float idx = indexScale * a * a * decRamp;
			if (idx > capRamp) idx = capRamp;
			final float fbv = clamp01(fbRamp + lfoVal * fbLfo + modEnvVal * fbEnv1);
			amtRamp += amtStep;
			fbRamp += fbStep;
			capRamp += capStep;
			decRamp += decStep;

			// modulator, pushed by its own last two outputs
			float qm = pm + fbScale * fbv * fbv * (y1 + y2);
			qm -= (float) Math.floor(qm);
			final float m = FmWaves.eval(modWave, qm, modEdge);
			y2 = y1;
			y1 = m;
			// carrier, pushed by the modulator
			// (a pointy carrier's jumps spread over its actual phase step, which
			// the modulator speeds up)
			final float pushNow = idx * m;
			final float carEdge = FmWaves.edge(Math.abs(incC + pushNow - push));
			push = pushNow;
			float qc = pc + pushNow;
			qc -= (float) Math.floor(qc);
			float val = carrier(carWave, qc, carEdge, carShape, carDc, carGain);

			if (second) {
				if (syncIs && syncOnFrameBuffer[i]) {
					// restart both operators with OSC 1's cycle; fade the jump
					final float mAfter = FmWaves.eval(modWave, 0, modEdge);
					final float after = carrier(carWave, 0, carEdge, carShape, carDc, carGain);
					syncCorrection += val - after;
					syncFadeRemaining = SYNC_FADE_SAMPLES;
					syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
					pc = 0;
					pm = 0;
					y1 = mAfter;
					push = idx * mAfter;
					val = after;
				}
				final float ring = FastCalc.ensureRange(ringCtl + lfoVal * modAmount * lfoRingAmt + modEnvVal * ampModAmount, 0, 1);
				outBuf[i] = (val + applySyncCorrection()) * (1 + ring * (am_buffer[i] - 1)) * vol;
			}
			else {
				am_buffer[i] = val;
				outBuf[i] = val * vol;
			}

			pm += incM;
			if (pm >= 1) pm -= 1;
			pc += incC;
			if (pc >= 1) {
				pc -= 1;
				if (!second) {
					syncOnFrameBuffer[i] = true;
					syncFrac[i] = pc / incC;
				}
			}
			else if (!second) {
				syncOnFrameBuffer[i] = false;
			}
		}

		// a bounded modulator can't run away; this only keeps NaN out for good
		if (!(y1 <= 2 && y1 >= -2)) y1 = 0;
		if (!(y2 <= 2 && y2 >= -2)) y2 = 0;
		if (!(push <= 8 && push >= -8)) push = 0;
		phC = pc;
		phM = pm;
		fb1 = y1;
		fb2 = y2;
		carPush = push;
		effectiveFrequency = effFreq;
		amountPrev = amountCtl;
		feedbackPrev = feedbackCtl;
		capPrev = cap;
		decayPrev = decayEnd;
		decayEnv = decayNow;
		swellLeft = swellNow;
	}

	/** The carrier wave, DC taken off and at a sine's loudness, blended
	 * towards a sine (shape 0) where its harmonics wouldn't fit. */
	private static float carrier(final int w, final float q, final float edge, final float shape,
			final float dc, final float gain) {
		if (w == FmWaves.SINE) return FastCalc.sin2pi(q);
		final float y = (FmWaves.eval(w, q, edge) - dc) * gain;
		if (shape >= 1) return y;
		final float s = FastCalc.sin2pi(q);
		return s + shape * (y - s);
	}
}
