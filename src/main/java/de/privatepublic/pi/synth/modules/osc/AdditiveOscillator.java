package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Additive oscillator: a bank of sine partials whose levels come from a
 * parametric spectrum instead of fixed drawbar tables.
 *
 * <p>Each partial is a quadrature phasor (re, im) rotated every sample by its
 * own step (cos w, sin w): 4 multiplies and 2 adds, no sine call, no phase
 * wrap, no branch. Pitch, glide and spectrum are evaluated at control rate,
 * every {@link #BLOCK} samples (independent of the audio buffer size); partial
 * levels ramp linearly across the block. Rotation keeps the phase continuous
 * when the step changes; one Newton step per block keeps each phasor's length
 * at 1.
 *
 * <p>Spectrum (step 1): partial k has level k^-alpha (Bright, on the Wave
 * fader, modulated by the matrix "Wave" column) times an odd/even balance
 * (on the PW fader, modulated by the "PW" column). Partials fade out towards
 * Nyquist and are skipped above it, and the sum is loudness-normalised.
 *
 * <p>Allocation- and lock-free after construction.
 */
public class AdditiveOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** Partials per oscillator, a multiple of 4 (the kernel runs 4 at a time). */
	public static final int PARTIALS = P.LOW_BUDGET_ADDITIVE ? 24 : 32;
	/** Control rate in samples: pitch, glide, spectrum, level ramps. */
	private static final int BLOCK = 32;
	private static final float INV_BLOCK = 1f / BLOCK;
	/** Partials fade out between these fractions of the sample rate and are silent above. */
	private static final float NYQ_FADE_START = 0.34f, NYQ_FADE_END = 0.40f;
	/** Loudness normalisation: RMS of a full-scale saw, and a cap on the worst-case peak. */
	private static final float NORM_RMS = 0.8165f, NORM_PEAK = 3f;
	/** Bright fader: alpha = MAX_TILT * (1 - bright)^2 → 0 flat … ~1 saw … 6 almost sine. */
	private static final float MAX_TILT = 6f;

	private static final float[] LOG2K = new float[PARTIALS];
	static {
		for (int i = 0; i < PARTIALS; i++) LOG2K[i] = (float) (Math.log(i + 1) / Math.log(2));
	}

	// phasor state and per-block coefficients, one slot per partial
	private final float[] re = new float[PARTIALS];
	private final float[] im = new float[PARTIALS];
	private final float[] cr = new float[PARTIALS];
	private final float[] ci = new float[PARTIALS];
	private final float[] amp = new float[PARTIALS];
	private final float[] dAmp = new float[PARTIALS];
	private final float[] target = new float[PARTIALS];
	/** frequency ratio of partial k to the fundamental (k for now; stretch later) */
	private final float[] ratio = new float[PARTIALS];

	private final LFO lfo;
	/** Raw (pre-volume) sum for OSC 2; OSC 1 renders straight into am_buffer. */
	private final float[] accBuf = new float[P.SAMPLE_BUFFER_SIZE];
	/** OSC 2: output value just before a sync reset, per sample. */
	private final float[] syncJump = new float[P.SAMPLE_BUFFER_SIZE];
	/** per-sample fallback path: mod-envelope value and output scratch */
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	private int active = 0;          // partials rendered this block (multiple of 4)
	private int blockLeft = 0;       // samples until the next control step
	private float fundPhase = 0;     // OSC 1: fundamental cycle 0..1 for hard sync
	private float fundInc = 0;
	private float lastF0 = -1, lastBright = -1, lastOddEven = -2;
	private boolean ampmod;

	public AdditiveOscillator(boolean primaryOrSecondary, LFO lfo) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		MidiHandler.registerReceiver(this);
		for (int i = 0; i < PARTIALS; i++) {
			re[i] = 1f;
			ratio[i] = i + 1;
		}
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		blockLeft = 0; // new pitch and key/velocity mods from the first sample
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	// ------------------------------------------------------------------ math

	/** sin(2π q) for q in [0, 1): quadrant fold + degree-9 polynomial, |err| < 4e-6. */
	private static float sin2pi(float q) {
		if (q >= 0.5f) q -= 1f;
		if (q > 0.25f) q = 0.5f - q;
		else if (q < -0.25f) q = -0.5f - q;
		final float x = PI2 * q;
		final float x2 = x * x;
		return x * (1f - x2 * (1f / 6f - x2 * (1f / 120f - x2 * (1f / 5040f - x2 * (1f / 362880f)))));
	}

	/** 2^x for x <= 0, relative error ~1e-4; 0 below 2^-126. */
	private static float exp2(final float x) {
		if (x < -126f) return 0f;
		final float fl = (float) Math.floor(x);
		final float f = x - fl;
		final float p = 1f + f * (0.6951786f + f * (0.2261850f + f * 0.0780237f));
		return Float.intBitsToFloat(((int) fl + 127) << 23) * p;
	}

	/**
	 * Un-normalised level of partial i (0-based) for the given Bright (0..1)
	 * and Odd/Even (-1 odd only … 0 neutral … +1 even only) settings.
	 */
	private static float spectrum(final int i, final float alpha, final float oddGain, final float evenGain) {
		float a = exp2(-alpha * LOG2K[i]);
		if (i > 0) a *= ((i & 1) == 1) ? evenGain : oddGain; // i odd ↔ k even
		return a;
	}

	private static float alphaOf(final float bright) {
		final float d = 1f - bright;
		return MAX_TILT * d * d;
	}

	// ------------------------------------------------------------ parameters

	// hoisted once per render call (see hoist())
	private float sr, invSr, pitchBend, pitchDepth, pitchEnv1, pitchEnv2, pitchPress, pitchKey, pitchWheel;
	private float pitch2Depth, pitch2Env1, pitch2Env2, pitch2Press, pitch2Key, pitch2Wheel;
	private float wfBase, wfLfo, wfEnv1, wfEnv2, wfPress, wfKey, wfVel, wfWheel;
	private float oeBase, oeLfo, oeEnv1, oeEnv2, oePress, oeKey, oeVel, oeWheel;
	private float modAmount, env2v, pressure, wheel;
	private float amBase, amEnv1, amLfo, amEnv2, amPress, amKey, amVel, amWheel;
	private boolean amIs, syncIs;

	private void hoist() {
		sr = P.SAMPLE_RATE_HZ;
		invSr = 1f / sr;
		pitchBend = P.PITCH_BEND_FACTOR;
		pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		pitchEnv1 = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		pitchEnv2 = P.VALXC[P.MOD_ENV2_PITCH_AMOUNT];
		pitchPress = P.VALXC[P.MOD_PRESS_PITCH_AMOUNT];
		pitchKey = P.VALXC[P.MOD_KEY_PITCH1_AMOUNT];
		pitchWheel = P.VALXC[P.MOD_WHEEL_PITCH1_AMOUNT];
		modAmount = P.MOD_AMOUNT_COMBINED;
		env2v = env2Val;
		pressure = P.CHANNEL_PRESSURE;
		wheel = P.VAL[P.MOD_WHEEL];
		if (isBase) {
			wfBase = P.VAL[P.OSC1_WAVE];
			wfLfo = P.VALXC[P.MOD_WAVE1_AMOUNT];
			wfEnv1 = P.VALXC[P.MOD_ENV1_WAVE_AMOUNT];
			wfEnv2 = P.VALXC[P.MOD_ENV2_WAVE1_AMOUNT];
			wfPress = P.VALXC[P.MOD_PRESS_WAVE1_AMOUNT];
			wfKey = P.VALXC[P.MOD_KEY_WAVE1_AMOUNT];
			wfVel = P.VALXC[P.MOD_VEL_WAVE1_AMOUNT];
			wfWheel = P.VALXC[P.MOD_WHEEL_WAVE1_AMOUNT];
			oeBase = P.VAL[P.OSC1_PULSE_WIDTH];
			oeLfo = P.VALXC[P.MOD_PW1_AMOUNT];
			oeEnv1 = P.VALC[P.MOD_ENV1_PW1_AMOUNT];
			oeEnv2 = P.VALC[P.MOD_ENV2_PW1_AMOUNT];
			oePress = P.VALXC[P.MOD_PRESS_PW1_AMOUNT];
			oeKey = P.VALXC[P.MOD_KEY_PW1_AMOUNT];
			oeVel = P.VALXC[P.MOD_VEL_PW1_AMOUNT];
			oeWheel = P.VALXC[P.MOD_WHEEL_PW1_AMOUNT];
		}
		else {
			pitch2Depth = P.VALXC[P.MOD_PITCH2_AMOUNT];
			pitch2Env1 = P.VALXC[P.MOD_ENV1_PITCH2_AMOUNT];
			pitch2Env2 = P.VALXC[P.MOD_ENV2_PITCH2_AMOUNT];
			pitch2Press = P.VALXC[P.MOD_PRESS_PITCH2_AMOUNT];
			pitch2Key = P.VALXC[P.MOD_KEY_PITCH2_AMOUNT];
			pitch2Wheel = P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT];
			wfBase = P.VAL[P.OSC2_WAVE];
			wfLfo = P.VALXC[P.MOD_WAVE2_AMOUNT];
			wfEnv1 = P.VALXC[P.MOD_ENV1_WAVE2_AMOUNT];
			wfEnv2 = P.VALXC[P.MOD_ENV2_WAVE2_AMOUNT];
			wfPress = P.VALXC[P.MOD_PRESS_WAVE2_AMOUNT];
			wfKey = P.VALXC[P.MOD_KEY_WAVE2_AMOUNT];
			wfVel = P.VALXC[P.MOD_VEL_WAVE2_AMOUNT];
			wfWheel = P.VALXC[P.MOD_WHEEL_WAVE2_AMOUNT];
			oeBase = P.VAL[P.OSC2_PULSE_WIDTH];
			oeLfo = P.VALXC[P.MOD_PW2_AMOUNT];
			oeEnv1 = P.VALC[P.MOD_ENV1_PW2_AMOUNT];
			oeEnv2 = P.VALC[P.MOD_ENV2_PW2_AMOUNT];
			oePress = P.VALXC[P.MOD_PRESS_PW2_AMOUNT];
			oeKey = P.VALXC[P.MOD_KEY_PW2_AMOUNT];
			oeVel = P.VALXC[P.MOD_VEL_PW2_AMOUNT];
			oeWheel = P.VALXC[P.MOD_WHEEL_PW2_AMOUNT];
			amBase = P.VAL[P.OSC2_AM];
			amIs = P.IS[P.OSC2_AM];
			amEnv1 = P.VALC[P.MOD_ENV1_AM_AMOUNT];
			amLfo = P.VALXC[P.MOD_LFO_RING_AMOUNT];
			amEnv2 = P.VALXC[P.MOD_ENV2_RING_AMOUNT];
			amPress = P.VALXC[P.MOD_PRESS_RING_AMOUNT];
			amKey = P.VALXC[P.MOD_KEY_RING_AMOUNT];
			amVel = P.VALXC[P.MOD_VEL_RING_AMOUNT];
			amWheel = P.VALXC[P.MOD_WHEEL_RING_AMOUNT];
			syncIs = P.IS[P.OSC2_SYNC];
		}
	}

	// ----------------------------------------------------------- control rate

	/** Control step at sample s: pitch, glide, spectrum, level ramps. */
	private void control(final int s, final float modEnvVal) {
		// the previous block's ramps have arrived: snap to their targets
		int sounding = 0;
		for (int i = 0; i < active; i++) {
			final float t = target[i];
			amp[i] = t;
			if (t != 0) sounding = i + 1;
		}

		final float lfoVal = lfo.bufferedValueAt(s);
		final float kn = keyNorm, nv = noteVelocity;
		final float pitchLfo = (1 - lfoVal * modAmount * pitchDepth)
				+ modEnvVal * pitchEnv1 + env2v * pitchEnv2
				+ pressure * pitchPress + kn * pitchKey + wheel * pitchWheel;

		float pitch;
		if (isBase) {
			glide();
			pitch = effectiveFrequency * pitchLfo * pitchBend;
		}
		else {
			if (ampmod && !amIs) effectiveFrequency = targetFrequency;
			final float ampamt = clamp01(amBase + lfoVal * modAmount * amLfo + modEnvVal * amEnv1
					+ env2v * amEnv2 + pressure * amPress + kn * amKey + nv * amVel + wheel * amWheel);
			ampmod = ampamt > 0 || amEnv1 != 0 || amLfo != 0 || amEnv2 != 0 || amPress != 0
					|| amKey != 0 || amVel != 0 || amWheel != 0;
			if (ampmod) effectiveFrequency = targetFrequency * (ampamt * 4);
			else glide();
			final float pitch2 = ((lfoVal + 1) * modAmount * 0.5f * pitch2Depth) + 1
					+ modEnvVal * pitch2Env1 + env2v * pitch2Env2
					+ pressure * pitch2Press + kn * pitch2Key + wheel * pitch2Wheel;
			pitch = effectiveFrequency * pitchLfo * pitchBend * pitch2;
		}
		final float f0 = pitch > 0 ? pitch : 0;
		fundInc = f0 * invSr;

		final float bright = clamp01(wfBase + lfoVal * modAmount * wfLfo + modEnvVal * wfEnv1 + env2v * wfEnv2
				+ pressure * wfPress + kn * wfKey + nv * wfVel + wheel * wfWheel);
		final float oddEven = clampPM1((oeBase - 0.5f) * 2 + lfoVal * modAmount * oeLfo + modEnvVal * oeEnv1
				+ env2v * oeEnv2 + pressure * oePress + kn * oeKey + nv * oeVel + wheel * oeWheel);

		final int prevActive = active;
		if (f0 != lastF0 || bright != lastBright || oddEven != lastOddEven) {
			final float alpha = alphaOf(bright);
			final float oddGain = oddEven > 0 ? 1 - oddEven : 1;
			final float evenGain = oddEven < 0 ? 1 + oddEven : 1;
			final float fadeStart = NYQ_FADE_START * sr, fadeEnd = NYQ_FADE_END * sr;
			final float fadeScale = 1f / (fadeEnd - fadeStart);
			float sumSq = 0, sumA = 0;
			int last = 0;
			for (int i = 0; i < PARTIALS; i++) {
				final float fk = f0 * ratio[i];
				float a = 0;
				if (fk < fadeEnd) {
					a = spectrum(i, alpha, oddGain, evenGain);
					if (fk > fadeStart) a *= (fadeEnd - fk) * fadeScale;
					if (a > 0) last = i + 1;
				}
				target[i] = a;
				sumSq += a * a;
				sumA += a;
			}
			if (sumSq > 0) {
				final float norm = Math.min(NORM_RMS / (float) Math.sqrt(sumSq), NORM_PEAK / sumA);
				for (int i = 0; i < last; i++) target[i] *= norm;
			}
			// keep partials that are still fading out in the loop for this block
			final int need = Math.max(last, sounding);
			active = Math.min(PARTIALS, (need + 3) & ~3);
			if (f0 != lastF0) {
				for (int i = 0; i < active; i++) {
					float q = f0 * ratio[i] * invSr;
					q -= (float) Math.floor(q);
					ci[i] = sin2pi(q);
					float qc = q + 0.25f;
					if (qc >= 1f) qc -= 1f;
					cr[i] = sin2pi(qc);
				}
			}
			else if (active > prevActive) {
				for (int i = prevActive; i < active; i++) {
					float q = f0 * ratio[i] * invSr;
					q -= (float) Math.floor(q);
					ci[i] = sin2pi(q);
					float qc = q + 0.25f;
					if (qc >= 1f) qc -= 1f;
					cr[i] = sin2pi(qc);
				}
			}
			lastF0 = f0;
			lastBright = bright;
			lastOddEven = oddEven;
			for (int i = 0; i < active; i++) dAmp[i] = (target[i] - amp[i]) * INV_BLOCK;
		}
		else {
			// nothing moved: hold levels; shrink the loop once fades have finished
			for (int i = 0; i < active; i++) dAmp[i] = 0;
			active = (sounding + 3) & ~3;
		}
		// one Newton step keeps every phasor on the unit circle
		for (int i = 0; i < active; i++) {
			final float r = re[i], m = im[i];
			final float g = 1.5f - 0.5f * (r * r + m * m);
			re[i] = r * g;
			im[i] = m * g;
		}
	}

	private void glide() {
		final float eff = effectiveFrequency, tgt = targetFrequency;
		if (eff != tgt) {
			final float step = glideStepSize * BLOCK;
			if (Math.abs(tgt - eff) <= step) effectiveFrequency = tgt;
			else effectiveFrequency = eff < tgt ? eff + step : eff - step;
		}
	}

	private static float clamp01(final float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
	private static float clampPM1(final float v) { return v < -1 ? -1 : (v > 1 ? 1 : v); }

	// ------------------------------------------------------------- audio rate

	/** Sum of all active partials into acc[from, to): rotate, weight, ramp. */
	private void kernel(final int from, final int to, final float[] acc) {
		for (int s = from; s < to; s++) acc[s] = 0f;
		final int n = active;
		for (int i = 0; i < n; i += 4) {
			float r0 = re[i],   i0 = im[i],   c0 = cr[i],   s0 = ci[i],   a0 = amp[i],   d0 = dAmp[i];
			float r1 = re[i+1], i1 = im[i+1], c1 = cr[i+1], s1 = ci[i+1], a1 = amp[i+1], d1 = dAmp[i+1];
			float r2 = re[i+2], i2 = im[i+2], c2 = cr[i+2], s2 = ci[i+2], a2 = amp[i+2], d2 = dAmp[i+2];
			float r3 = re[i+3], i3 = im[i+3], c3 = cr[i+3], s3 = ci[i+3], a3 = amp[i+3], d3 = dAmp[i+3];
			for (int s = from; s < to; s++) {
				acc[s] += i0 * a0 + i1 * a1 + i2 * a2 + i3 * a3;
				float t;
				t = r0 * c0 - i0 * s0; i0 = r0 * s0 + i0 * c0; r0 = t;
				t = r1 * c1 - i1 * s1; i1 = r1 * s1 + i1 * c1; r1 = t;
				t = r2 * c2 - i2 * s2; i2 = r2 * s2 + i2 * c2; r2 = t;
				t = r3 * c3 - i3 * s3; i3 = r3 * s3 + i3 * c3; r3 = t;
				a0 += d0; a1 += d1; a2 += d2; a3 += d3;
			}
			re[i] = r0;   im[i] = i0;   amp[i] = a0;
			re[i+1] = r1; im[i+1] = i1; amp[i+1] = a1;
			re[i+2] = r2; im[i+2] = i2; amp[i+2] = a2;
			re[i+3] = r3; im[i+3] = i3; amp[i+3] = a3;
		}
	}

	/** Value the bank outputs at the current state (before a sync reset). */
	private float currentValue() {
		float v = 0;
		for (int i = 0; i < active; i++) v += im[i] * amp[i];
		return v;
	}

	/**
	 * Renders samples [from, to). OSC 1 writes its raw sum to am_buffer and
	 * its fundamental cycle starts to syncOnFrameBuffer; OSC 2 reads both.
	 */
	private void render(final int from, final int to, final float volume, final boolean[] sync,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		if (isSecond && volume == 0f) {
			// Mix fader fully on OSC 1: every OSC 2 output term is scaled by volume.
			// The bank pauses until it returns.
			for (int s = from; s < to; s++) outBuf[s] = 0f;
			return;
		}
		hoist();
		final float[] acc = isBase ? am_buffer : accBuf;
		boolean syncNow = false;
		int s = from;
		while (s < to) {
			if (blockLeft == 0) {
				control(s, modEnvBuf[s]);
				blockLeft = BLOCK;
			}
			int end = Math.min(to, s + blockLeft);
			if (isSecond) {
				syncNow = syncIs && !ampmod;
				if (syncNow) {
					if (sync[s]) {
						syncJump[s] = currentValue();
						for (int i = 0; i < PARTIALS; i++) { re[i] = 1f; im[i] = 0f; }
					}
					for (int k = s + 1; k < end; k++) {
						if (sync[k]) { end = k; break; }
					}
				}
			}
			kernel(s, end, acc);
			if (isBase) {
				float p = fundPhase;
				final float inc = fundInc;
				for (int k = s; k < end; k++) {
					p += inc;
					if (p >= 1f) { p -= 1f; sync[k] = true; }
					else sync[k] = false;
				}
				fundPhase = p;
			}
			blockLeft -= end - s;
			s = end;
		}
		if (isBase) {
			for (int k = from; k < to; k++) outBuf[k] = acc[k] * volume;
		}
		else if (ampmod) {
			for (int k = from; k < to; k++) outBuf[k] = am_buffer[k] * acc[k] * volume;
		}
		else {
			for (int k = from; k < to; k++) {
				if (syncNow && sync[k]) {
					// the bank restarted at 0: bridge the jump, fading out over a few samples
					syncCorrection += syncJump[k];
					syncFadeRemaining = SYNC_FADE_SAMPLES;
					syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
				}
				outBuf[k] = (acc[k] + applySyncCorrection()) * volume;
			}
		}
	}

	/** Buffer-rate render for OSC 1; the caller pre-renders {@code modEnvBuf}. */
	public void processBuffer1st(final int nframes, final float volume, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, volume, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	/** Buffer-rate render for OSC 2. */
	public void processBuffer2nd(final int nframes, final float volume, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, volume, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	// Per-sample fallback (AnalogSynthVoice.USE_BUFFER_PATH = false): one-sample renders.
	@Override
	public float processSample1st(int sampleNo, float volume, boolean[] syncOnFrameBuffer, float[] am_buffer, EnvADSR modEnvelope) {
		modEnvScratch[sampleNo] = modEnvelope.outValue;
		render(sampleNo, sampleNo + 1, volume, syncOnFrameBuffer, am_buffer, modEnvScratch, outScratch);
		return outScratch[sampleNo];
	}

	@Override
	public float processSample2nd(int sampleNo, float volume, boolean[] syncOnFrameBuffer, float[] am_buffer, EnvADSR modEnvelope) {
		modEnvScratch[sampleNo] = modEnvelope.outValue;
		render(sampleNo, sampleNo + 1, volume, syncOnFrameBuffer, am_buffer, modEnvScratch, outScratch);
		return outScratch[sampleNo];
	}

	// -------------------------------------------------------------- display

	/**
	 * Partial levels for the spectrum display behind the OSC fader: one
	 * negative value per partial (the client draws negative CSV values as
	 * bars scaled to the strongest), from the unmodulated settings.
	 */
	public static int[] renderVolumes(int oscno) {
		// TARGET_VAL: the PW parameter is interpolated, VAL is still ramping when this runs
		final float bright = P.TARGET_VAL[oscno == 1 ? P.OSC1_WAVE : P.OSC2_WAVE];
		final float oddEven = clampPM1((P.TARGET_VAL[oscno == 1 ? P.OSC1_PULSE_WIDTH : P.OSC2_PULSE_WIDTH] - 0.5f) * 2);
		final float alpha = alphaOf(clamp01(bright));
		final float oddGain = oddEven > 0 ? 1 - oddEven : 1;
		final float evenGain = oddEven < 0 ? 1 + oddEven : 1;
		final float[] a = new float[PARTIALS];
		float max = 0;
		for (int i = 0; i < PARTIALS; i++) {
			a[i] = spectrum(i, alpha, oddGain, evenGain);
			max = Math.max(max, a[i]);
		}
		final int[] result = new int[PARTIALS];
		for (int i = 0; i < PARTIALS; i++) result[i] = -1 - Math.round(max > 0 ? a[i] / max * 100 : 0);
		return result;
	}

}
