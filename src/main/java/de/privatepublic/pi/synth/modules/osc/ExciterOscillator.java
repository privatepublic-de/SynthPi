package de.privatepublic.pi.synth.modules.osc;

import java.util.Arrays;
import java.util.Random;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Plucked string (Karplus-Strong). On a note the string's delay line gets a
 * burst (Excite: sine + 2nd harmonic ← saw → lowpassed noise, faded out),
 * which then circulates through the loop:
 *
 * <pre>
 *   delay N (whole samples) → allpass (fraction) → one-pole lowpass (Damping) → back
 * </pre>
 *
 * Tuning: the loop must be exactly one period long. The lowpass delays the
 * fundamental by its phase delay ({@link #phaseDelay}, up to ~10 samples at
 * high Damping), so that is subtracted, and the first-order allpass supplies
 * the fraction of a sample the whole-sample delay can't. Without both, high
 * notes and high Damping were up to ~80 cents flat.
 *
 * The delay line is a circular buffer read {@code N} behind the write
 * position, so pitch can move anywhere (glide, bend, vibrato) and always
 * reads the string's own recent history. It is cleared on every note
 * (32 KB): older parts held the previous note.
 *
 * Each string has its own Excite and Damping: string 1 {@code OSC1_WAVE} /
 * {@code OSC2_WAVE}, string 2 {@code EXC2_EXCITE} / {@code EXC2_DAMPING}.
 * The matrix Wave n column (LFO, the global one) shifts string n's Excite at
 * note start.
 *
 * Sync (string 2): string 1 flags the start of each of its periods; string
 * 2 then jumps its output tap back to the point in its own period where it
 * was at the previous flag, so its waveform restarts at string 1's rate,
 * like hard sync on an oscillator. The string itself keeps ringing.
 */
public class ExciterOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** delay line length: MIDI note 0 at 48 kHz needs ~5870 samples */
	private static final int LEN = 8192;
	private static final int MASK = LEN - 1;
	/** whole + fraction never below this (allpass fraction stays in 0.5..1.5) */
	private static final float MIN_DELAY = 1.5f;
	private static final float MAX_DELAY = LEN - 4;
	/** Damping above this freezes the loop (1 = no new input at all) */
	private static final float MAX_DAMPING = 0.97f;

	private final float[] dly = new float[LEN];
	private int w = 0;
	private float apX1 = 0, apY1 = 0, lp = 0;
	/** string 1: samples into its current period (sync flags) */
	private float periodPos = 0;
	/** string 2 sync: output tap offset behind the newest sample, and samples since the last flag */
	private float tapOff = 0;
	private int sinceSync = 0;
	private boolean ampmod;

	private final Random random = new Random();
	private final LFO lfo;
	private final int exciteIndex, dampingIndex, exciteLfoIndex;
	/** per-sample fallback scratch (AnalogSynthVoice.USE_BUFFER_PATH = false) */
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public ExciterOscillator(boolean primaryOrSecondary, LFO lfo) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		exciteIndex = isBase ? P.OSC1_WAVE : P.EXC2_EXCITE;
		dampingIndex = isBase ? P.OSC2_WAVE : P.EXC2_DAMPING;
		exciteLfoIndex = isBase ? P.MOD_WAVE1_AMOUNT : P.MOD_WAVE2_AMOUNT;
		MidiHandler.registerReceiver(this);
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		// the pitch this string starts at (glide start, OSC 2 tuning / ring mod)
		ampmod = isSecond && P.IS[P.OSC2_AM];
		if (ampmod) {
			effectiveFrequency = targetFrequency * (P.VAL[P.OSC2_AM] * 4);
		}
		final float f0 = Math.max(effectiveFrequency, 1);
		final int len = Math.max(2, Math.min(Math.round(P.SAMPLE_RATE_HZ / f0), LEN - 8));

		Arrays.fill(dly, 0);
		w = 0;
		apX1 = apY1 = lp = 0;
		periodPos = 0;
		tapOff = 0;
		sinceSync = 0;
		syncCorrection = syncCorrectionStep = 0;
		syncFadeRemaining = 0;

		// the global LFO: a voice's own one isn't rendered while it rests
		float waveval = P.VALC[exciteIndex] + LFO.GLOBAL.bufferedValueAt(0) * P.MOD_AMOUNT_COMBINED * P.VALXC[exciteLfoIndex];
		waveval = waveval < -1 ? -1 : (waveval > 1 ? 1 : waveval);
		final float sinevol = Math.max(-waveval, 0);
		final float sawvol = 1 - Math.abs(waveval);
		final float noisevol = Math.max(waveval, 0);
		// the burst sits just behind the write position: the newest `len` samples
		final int start = LEN - len;
		float ramp = -1;
		final float rampinc = 2f / len;
		float prevnoise = 0;
		double sum = 0;
		for (int i = 0; i < len; ++i) {
			float val = ramp * sawvol * .67f;
			// noise with a simple lowpass (zero mean)
			final float noise = (float) (2 * random.nextGaussian()) * noisevol;
			val += (noise + prevnoise) * .5f;
			prevnoise = noise;
			final float quotient = i / (float) len;
			// sine: fundamental and 2nd harmonic
			val += (float) (Math.sin(PI2 * 2 * quotient) * sinevol * 0.34 + Math.sin(PI2 * quotient) * sinevol * .67);
			// fade out over the burst
			val *= (1 - quotient);
			dly[start + i] = val;
			sum += val;
			ramp += rampinc;
		}
		// no DC: the loop passes DC at full level, it would stay all note long
		final float mean = (float) (sum / len);
		float maxa = 0;
		for (int i = start; i < LEN; ++i) {
			final float v = dly[i] - mean;
			dly[i] = v;
			maxa = Math.max(maxa, Math.abs(v));
		}
		if (maxa > 1) {
			final float factor = 1.0f / maxa;
			for (int i = start; i < LEN; ++i) {
				dly[i] *= factor;
			}
		}
	}

	/**
	 * Phase delay of the loop's one-pole lowpass {@code y = (1-d)x + d·y[n-1]}
	 * at {@code freq}, in samples: atan2(d·sin ω, 1 − d·cos ω) / ω.
	 */
	static float phaseDelay(final float damping, final float freq, final float sampleRate) {
		final double om = 2 * Math.PI * Math.max(freq, 1) / sampleRate;
		return (float) (Math.atan2(damping * Math.sin(om), 1 - damping * Math.cos(om)) / om);
	}

	private void render(final int from, final int to, final float volume, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		final boolean second = isSecond;
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnvDepth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitchModEnv2Depth = P.VALXC[P.MOD_ENV2_PITCH_AMOUNT];
		final float pitchModPressDepth = P.VALXC[P.MOD_PRESS_PITCH_AMOUNT];
		final float pitchModKeyDepth = P.VALXC[P.MOD_KEY_PITCH1_AMOUNT];
		final float pitchWheelDepth = P.VALXC[P.MOD_WHEEL_PITCH1_AMOUNT];
		// OSC 2 only (zero depth on string 1: factor 1)
		final float pitch2Depth = second ? P.VALXC[P.MOD_PITCH2_AMOUNT] : 0;
		final float pitch2ModEnvDepth = second ? P.VALXC[P.MOD_ENV1_PITCH2_AMOUNT] : 0;
		final float pitch2ModEnv2Depth = second ? P.VALXC[P.MOD_ENV2_PITCH2_AMOUNT] : 0;
		final float pitch2ModPressDepth = second ? P.VALXC[P.MOD_PRESS_PITCH2_AMOUNT] : 0;
		final float pitch2ModKeyDepth = second ? P.VALXC[P.MOD_KEY_PITCH2_AMOUNT] : 0;
		final float pitch2WheelDepth = second ? P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT] : 0;
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float env2v = env2Val;
		final float pressure = P.CHANNEL_PRESSURE;
		final float kn = keyNorm;
		final float wh = P.VAL[P.MOD_WHEEL];
		final boolean osc2AmIs = second && P.IS[P.OSC2_AM];
		final boolean syncIs = second && !osc2AmIs && P.IS[P.OSC2_SYNC];
		final float osc2AmBase = P.VAL[P.OSC2_AM];
		final float sampleRate = P.SAMPLE_RATE_HZ;
		final float[] d = dly;

		final float damping = Math.min(P.VAL[dampingIndex], MAX_DAMPING);
		final float lpIn = 1 - damping;

		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		boolean ampmodLocal = ampmod;
		int wp = w;
		float ax1 = apX1, ay1 = apY1, s = lp;
		float pos = periodPos;
		float off = tapOff;
		int since = sinceSync;

		// the lowpass's phase delay, once per buffer at the unmodulated pitch
		final float baseFreq = Math.max(effFreq * pitchBend, 1);
		final float pd = phaseDelay(damping, baseFreq, sampleRate);
		// allpass coefficient for an exact delay `frac` at ω is
		// sin(ω(1−frac)/2) / sin(ω(1+frac)/2) ≈ (1−frac)/(1+frac) · (1 + ω²·frac/6):
		// the plain form is only exact at low frequencies (−8 cents at 3.5 kHz)
		final float om = (float) (2 * Math.PI) * baseFreq / sampleRate;
		final float apK = om * om / 6;
		float lastFreq = -1;
		float period = 0, a = 0;
		int n = 1;

		for (int i = from; i < to; i++) {
			if (second) {
				if (ampmodLocal && !osc2AmIs) {
					effFreq = targetFreq;
				}
				ampmodLocal = osc2AmIs;
			}
			if (ampmodLocal) {
				effFreq = targetFreq * (osc2AmBase * 4);
			}
			else if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else if (effFreq > targetFreq) effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(i);
			final float modEnvVal = modEnvBuf[i];
			final float pitchLfo = (1 - lfoVal*modAmount*pitchDepth)
					+ modEnvVal*pitchModEnvDepth + env2v*pitchModEnv2Depth
					+ pressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth;
			final float pitchAsymm = second
					? ((lfoVal+1)*modAmount*0.5f*pitch2Depth) + 1
						+ modEnvVal*pitch2ModEnvDepth + env2v*pitch2ModEnv2Depth
						+ pressure*pitch2ModPressDepth + kn*pitch2ModKeyDepth + wh*pitch2WheelDepth
					: 1;
			final float freq = effFreq * pitchLfo * pitchBend * pitchAsymm;
			if (freq != lastFreq) {
				// loop length = one period: whole samples + allpass fraction (0.5..1.5) + lowpass delay
				lastFreq = freq;
				period = sampleRate / (freq > 1 ? freq : 1);
				float dl = period - pd;
				dl = dl < MIN_DELAY ? MIN_DELAY : (dl > MAX_DELAY ? MAX_DELAY : dl);
				n = (int) (dl - 0.5f);
				final float frac = dl - n;
				a = (1 - frac) / (1 + frac) * (1 + apK * frac);
			}
			final float x = d[(wp - n) & MASK];
			final float ap = a * x + ax1 - a * ay1;
			ax1 = x;
			ay1 = ap;
			s = lpIn * ap + damping * s;
			d[wp] = s;
			final int newest = wp;
			wp = (wp + 1) & MASK;

			if (!second) {
				pos += 1;
				final boolean flag = pos >= period;
				if (flag) pos -= period;
				syncOnFrameBuffer[i] = flag;
				am_buffer[i] = s;
				outBuf[i] = s * volume;
			}
			else if (ampmodLocal) {
				outBuf[i] = am_buffer[i] * s * volume;
			}
			else if (syncIs) {
				since++;
				if (syncOnFrameBuffer[i]) {
					final float before = d[(newest - (int) off) & MASK];
					off += since;
					since = 0;
					if (off >= period) off %= period;
					final float after = d[(newest - (int) off) & MASK];
					syncCorrection += before - after;
					syncFadeRemaining = SYNC_FADE_SAMPLES;
					syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
				}
				outBuf[i] = (d[(newest - (int) off) & MASK] + applySyncCorrection()) * volume;
			}
			else {
				outBuf[i] = (s + applySyncCorrection()) * volume;
			}
		}

		effectiveFrequency = effFreq;
		ampmod = ampmodLocal;
		w = wp;
		apX1 = ax1;
		apY1 = ay1;
		lp = s;
		periodPos = pos;
		tapOff = off;
		sinceSync = since;
	}

	/** Buffer-rate render of string 1. Caller pre-renders {@code modEnvBuf}. */
	public void processBuffer1st(final int nframes, final float volume, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, volume, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	/** Buffer-rate render of string 2. See {@link #processBuffer1st}. */
	public void processBuffer2nd(final int nframes, final float volume, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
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

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

}
