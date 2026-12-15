package de.privatepublic.pi.synth.modules.osc;

import java.util.Arrays;
import java.util.SplittableRandom;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.util.FastCalc;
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
 * {@code EXC1_DAMPING}, string 2 {@code EXC2_EXCITE} / {@code EXC2_DAMPING}.
 * The matrix Wave n column (LFO, the global one) shifts string n's Excite at
 * note start.
 *
 * Decay ({@code EXCn_DECAY}): an even loss per trip round the loop, set from
 * the pitch so the string falls 60 dB in {@link #decaySeconds} on every key
 * (Damping on top still shortens the highs, and high notes more). Fully up:
 * no extra loss, as before. One multiply per sample.
 *
 * Position ({@code EXCn_POSITION}): where the string is plucked, as a
 * fraction β of its length (0..½). The burst minus itself shifted by β of a
 * period (circularly: the string is periodic) cancels every harmonic that
 * has a node there: β = ⅕ removes the 5th, 10th, …; ½ every even one. Done
 * once at note-on; 0 = off. Notes with a period over half the delay line
 * (below ~12 Hz) skip it.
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
	/** largest sample on the string (a pluck at full velocity stays well below 1) */
	private static final float LOOP_BOUND = 4f;
	/** A string may not ring louder than this × its pluck's peak (see govern) */
	private static final float CEILING_OVER_PLUCK = 2f, CEILING_FLOOR = .01f;
	/** govern: falls by this × the overshoot per sample above the ceiling, recovers by
	 * GOVERN_RECOVER per sample (from 0 to 1 in ~2 s) */
	private static final float GOVERN_PULL = .01f, GOVERN_RECOVER = 1e-5f;
	/** Damping above this freezes the loop (1 = no new input at all) */
	private static final float MAX_DAMPING = 0.97f;

	private final float[] dly = new float[LEN];
	private int w = 0;
	private float apX1 = 0, apY1 = 0, lp = 0;
	/** the pluck's ceiling, and the loop gain that holds the string under it (1 = none) */
	private float ceiling = LOOP_BOUND, govern = 1;
	/** string 1: samples into its current period (sync flags) */
	private float periodPos = 0;
	/** string 2 sync: output tap offset behind the newest sample, and samples since the last flag */
	private float tapOff = 0;
	private int sinceSync = 0;
	/** Decay's gain per trip, kept until the fader or the pitch changes (a pow per buffer cost ~15%) */
	private float decayG = 1, decayForV = 1, decayForFreq = 0;

	/** The burst's noise. SplittableRandom, not java.util.Random: the same
	 * Gaussian noise, but Random is thread-safe (an atomic update per number)
	 * and its nextGaussian runs StrictMath log and sqrt. On the Pi 4B, 8 voices
	 * starting in one buffer (notes queued behind a stolen voice's fade all
	 * start together) spent ~0.7 ms of their ~1.2 ms in it, enough to miss
	 * the deadline at buffer 64; SplittableRandom takes ~0.08 ms. */
	private final SplittableRandom random = de.privatepublic.pi.synth.util.Seeds.splittable();
	private final LFO lfo;
	private final LFO lfo2;
	private final int exciteIndex, dampingIndex, exciteLfoIndex, exciteLfo2Index, exciteTuringIndex, decayIndex, positionIndex;
	/** per-sample fallback scratch (AnalogSynthVoice.USE_BUFFER_PATH = false) */
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public ExciterOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		exciteIndex = isBase ? P.OSC1_WAVE : P.EXC2_EXCITE;
		dampingIndex = isBase ? P.EXC1_DAMPING : P.EXC2_DAMPING;
		exciteLfoIndex = isBase ? P.MOD_WAVE1_AMOUNT : P.MOD_WAVE2_AMOUNT;
		exciteLfo2Index = isBase ? P.MOD_LFO2_WAVE1_AMOUNT : P.MOD_LFO2_WAVE2_AMOUNT;
		exciteTuringIndex = isBase ? P.MOD_TURING_WAVE1_AMOUNT : P.MOD_TURING_WAVE2_AMOUNT;
		decayIndex = isBase ? P.EXC1_DECAY : P.EXC2_DECAY;
		positionIndex = isBase ? P.EXC1_POSITION : P.EXC2_POSITION;
		MidiHandler.registerReceiver(this);
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		// the pitch this string starts at (glide start, OSC 2 tuning)
		final float f0 = Math.max(effectiveFrequency, 1);
		final int len = Math.max(2, Math.min(Math.round(P.SAMPLE_RATE_HZ / f0), LEN - 8));

		w = 0;
		periodPos = 0;
		tapOff = 0;
		sinceSync = 0;
		syncCorrection = syncCorrectionStep = 0;
		syncFadeRemaining = 0;

		// the global LFOs: a voice's own ones aren't rendered while it rests
		float waveval = P.VALC[exciteIndex] + LFO.GLOBAL.bufferedValueAt(0) * P.MOD_AMOUNT_COMBINED * P.VALXC[exciteLfoIndex]
				+ LFO.GLOBAL2.bufferedValueAt(0) * P.MOD2_AMOUNT_COMBINED * P.VALXC[exciteLfo2Index]
				+ P.TURING_GLOBAL * P.VALXC[exciteTuringIndex]; // with Key: this note's step
		waveval = waveval < -1 ? -1 : (waveval > 1 ? 1 : waveval);
		final float sinevol = Math.max(-waveval, 0);
		final float sawvol = 1 - Math.abs(waveval);
		final float noisevol = Math.max(waveval, 0);
		// the burst is made at 0..len-1, then placed (plucked at Position) just
		// behind the write position: the newest `len` samples
		final int start = LEN - len;
		float ramp = -1;
		final float rampinc = 2f / len;
		float prevnoise = 0;
		for (int i = 0; i < len; ++i) {
			float val = ramp * sawvol * .67f;
			// noise with a simple lowpass (zero mean)
			final float noise = (float) (2 * random.nextGaussian()) * noisevol;
			val += (noise + prevnoise) * .5f;
			prevnoise = noise;
			final float quotient = i / (float) len;
			// sine: fundamental and 2nd harmonic (the engine's polynomial sine:
			// Math.sin cost ~0.25 ms of a full 8-voice start on the Pi 4B)
			final float q2 = 2 * quotient - (int) (2 * quotient);
			val += FastCalc.sin2pi(q2) * sinevol * 0.34f + FastCalc.sin2pi(quotient) * sinevol * .67f;
			// fade out over the burst
			val *= (1 - quotient);
			dly[i] = val;
			ramp += rampinc;
		}
		// pluck position: minus itself β of a period later round the string
		// (fractional: whole-sample shifts left the notches 10-20 dB shallow);
		// the source (0..len-1) and target (start..) only overlap when len > LEN/2
		final float shift = len <= LEN / 2 ? positionFraction(P.VAL[positionIndex]) * len : 0;
		if (shift > 0) {
			final int k = (int) shift;
			final float t = shift - k;
			for (int i = 0; i < len; ++i) {
				int j = i - k;
				if (j < 0) j += len;
				final int j1 = j == 0 ? len - 1 : j - 1;
				dly[start + i] = dly[i] - (dly[j] * (1 - t) + dly[j1] * t);
			}
		}
		else {
			System.arraycopy(dly, 0, dly, start, len);
		}
		// everything before the burst is the silence before the note
		Arrays.fill(dly, 0, start, 0);
		double sum = 0;
		for (int i = start; i < LEN; ++i) {
			sum += dly[i];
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
		ceiling = CEILING_OVER_PLUCK * Math.max(Math.min(maxa, 1), CEILING_FLOOR);
		govern = 1;
		// filter state as if the string had been ringing: with it at zero the
		// first trip lost one burst sample, which spread a click over every
		// harmonic (and kept Position's notches 10-25 dB shallow). Loop length
		// at the unmodulated pitch, as render() starts.
		final float damping = Math.min(P.VAL[dampingIndex], MAX_DAMPING);
		final float base = Math.max(f0 * P.PITCH_BEND_FACTOR, 1);
		float dl = P.SAMPLE_RATE_HZ / base - phaseDelay(damping, base, P.SAMPLE_RATE_HZ);
		dl = dl < MIN_DELAY ? MIN_DELAY : (dl > MAX_DELAY ? MAX_DELAY : dl);
		final int n = (int) (dl - 0.5f);
		// allpass: its last input, and its last output ≈ the line read (n + 1 + frac) back
		apX1 = dly[(-n - 1) & MASK];
		final float back = 1 + dl;
		final int bi = (int) back;
		final float bt = back - bi;
		apY1 = dly[(-bi) & MASK] * (1 - bt) + dly[(-bi - 1) & MASK] * bt;
		// lowpass: its last output is the newest sample in the line
		lp = dly[LEN - 1];
	}

	/** Decay fader (0..1) → seconds to fall 60 dB: 0.05 s … ~30 s, fully up = ∞ (no extra loss) */
	public static float decaySeconds(final float v) {
		return v >= 1 ? Float.POSITIVE_INFINITY : (float) (0.05 * Math.pow(600, v));
	}

	/** Position fader (0..1) → pluck point as a fraction of the string, 0 (off) … ½ (middle) */
	public static float positionFraction(final float v) {
		return v * .5f;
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
		// LFO 2: its amount times each depth, hoisted (pitch 2: OSC 2 only)
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float pitch2Lfo2Half = second ? mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1) + 0.5f * P.VALXC[P.MOD_TURING_PITCH2_AMOUNT] * (tmv + 1) : 0;
		final float env2v = env2Val;
		final float pressure = P.CHANNEL_PRESSURE;
		final float kn = keyNorm;
		final float wh = P.VAL[P.MOD_WHEEL];
		final boolean syncIs = second && P.IS[P.OSC2_SYNC];
		// ring mod depth (string 2): 0 plain, 1 string 1 × string 2, AM between
		final float ring = second ? P.VAL[P.OSC2_AM] : 0;
		final float sampleRate = P.SAMPLE_RATE_HZ;
		final float[] d = dly;

		final float damping = Math.min(P.VAL[dampingIndex], MAX_DAMPING);
		final float lpIn = 1 - damping;

		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		int wp = w;
		float ax1 = apX1, ay1 = apY1, s = lp;
		float gov = govern;
		final float ceil = ceiling;
		float pos = periodPos;
		float off = tapOff;
		int since = sinceSync;

		// the lowpass's phase delay, once per buffer at the unmodulated pitch
		// pitch kept below Nyquist: above it the allpass coefficient leaves the unit circle and the string blows up
		final float maxFreq = sampleRate * 0.45f;
		final float bf = effFreq * pitchBend;
		final float baseFreq = bf > 1 ? (bf < maxFreq ? bf : maxFreq) : 1;
		final float pd = phaseDelay(damping, baseFreq, sampleRate);
		// allpass coefficient for an exact delay `frac` at ω is
		// sin(ω(1−frac)/2) / sin(ω(1+frac)/2) ≈ (1−frac)/(1+frac) · (1 + ω²·frac/6):
		// the plain form is only exact at low frequencies (−8 cents at 3.5 kHz)
		final float om = (float) (2 * Math.PI) * baseFreq / sampleRate;
		final float apK = om * om / 6;
		// Decay: gain per trip round the string, −60 dB after decaySeconds at this pitch
		final float decayV = P.VAL[decayIndex];
		if (decayV != decayForV || baseFreq != decayForFreq) {
			decayForV = decayV;
			decayForFreq = baseFreq;
			decayG = decayV >= 1 ? 1 : (float) Math.pow(0.001, 1 / (decaySeconds(decayV) * baseFreq));
		}
		final float g = decayG;
		float lastFreq = -1;
		float period = 0, a = 0;
		int n = 1;

		for (int i = from; i < to; i++) {
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else if (effFreq > targetFreq) effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(i);
			final float modEnvVal = modEnvBuf[i];
			final float pitchLfo = (1 - lfoVal*modAmount*pitchDepth)
					+ modEnvVal*pitchModEnvDepth + env2v*pitchModEnv2Depth
					+ pressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth
					- pitchLfo2;
			final float pitchAsymm = second
					// Pitch 2: octaves (P.PITCH2_OCTAVES)
					? FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal+1)*modAmount*0.5f*pitch2Depth)
						+ modEnvVal*pitch2ModEnvDepth + env2v*pitch2ModEnv2Depth
						+ pressure*pitch2ModPressDepth + kn*pitch2ModKeyDepth + wh*pitch2WheelDepth
						+ pitch2Lfo2Half))
					: 1;
			final float freq = effFreq * pitchLfo * pitchBend * pitchAsymm;
			if (freq != lastFreq) {
				// loop length = one period: whole samples + allpass fraction (0.5..1.5) + lowpass delay
				lastFreq = freq;
				period = sampleRate / (freq > 1 ? (freq < maxFreq ? freq : maxFreq) : 1); // NaN: 1 Hz
				float dl = period - pd;
				dl = dl < MIN_DELAY ? MIN_DELAY : (dl > MAX_DELAY ? MAX_DELAY : dl);
				n = (int) (dl - 0.5f);
				final float frac = dl - n;
				a = (1 - frac) / (1 + frac) * (1 + apK * frac);
			}
			final float x = d[(wp - n) & MASK] * g * gov;
			final float ap = a * x + ax1 - a * ay1;
			ax1 = x;
			ay1 = ap;
			s = lpIn * ap + damping * s;
			// Bound on the loop: with Damping 0 and Decay full the loop is lossless, and
			// pitch modulation (changing length and allpass every sample) pumps energy
			// in until it overflows (1e26 after ~10 s of vibrato). Normal strings stay
			// far below it. NaN fails both tests and is reset too.
			if (!(s <= LOOP_BOUND)) s = s > 0 ? LOOP_BOUND : 0;
			else if (s < -LOOP_BOUND) s = -LOOP_BOUND;
			// LOOP_BOUND only stops the overflow: the pumping still creeps a lossless
			// string up to it over a long held note. A string never rings louder than
			// twice its pluck: above that the loop gain eases off, and comes back
			// slowly. A normal string never gets there (gov stays exactly 1, so it
			// sounds as before). Branch-free: a branch the warm-up never took would
			// deopt the voice code on the Pi the first time a string got there.
			gov = Math.max(0, Math.min(1, gov + GOVERN_RECOVER - GOVERN_PULL * Math.max(0, Math.abs(s) - ceil)));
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
				outBuf[i] = (d[(newest - (int) off) & MASK] + applySyncCorrection()) * (1 + ring * (am_buffer[i] - 1)) * volume;
			}
			else {
				outBuf[i] = (s + applySyncCorrection()) * (1 + ring * (am_buffer[i] - 1)) * volume;
			}
		}

		effectiveFrequency = effFreq;
		w = wp;
		apX1 = ax1;
		apY1 = ay1;
		govern = gov;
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
