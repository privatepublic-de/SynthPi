package de.privatepublic.pi.synth.modules.osc;

import java.util.Random;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.util.FastCalc;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Additive oscillator: a bank of sine partials whose levels and frequencies
 * come from a parametric spectrum.
 *
 * <p>Each partial is a quadrature phasor (re, im) rotated every sample by its
 * own step (cos w, sin w): 4 multiplies and 2 adds, no sine call, no phase
 * wrap, no branch. Pitch, glide and spectrum are evaluated at control rate,
 * every {@link #BLOCK} samples (independent of the audio buffer size); partial
 * levels ramp linearly across the block. Rotation keeps the phase continuous
 * when the step changes; one Newton step per block keeps each phasor's length
 * at 1.
 *
 * <p>Spectrum, per oscillator (partial k = i+1):
 * <ul>
 * <li>Bright (Wave fader): level k^-alpha, flat … saw … almost sine</li>
 * <li>Odd/Even (PW fader): odd partials only … neutral … even only</li>
 * <li>Formant + Focus: a peak at a partial number 1..24 (linear, like the
 *   bars of the pad; follows the key); Focus 0 = off, 1 = one partial alone</li>
 * <li>Stretch (bipolar): partial k at k^(1+s), compressed … harmonic … bell</li>
 * <li>Comb: notches spaced across the partials (the fundamental stays)</li>
 * </ul>
 * and over the note: Contour (left: the upper partials die faster; right:
 * they bloom in from a dark start, {@link Contour}) and Shimmer (a small
 * fixed random detune per partial, the fundamental stays).
 * The matrix Wave / PW columns modulate the spectrum control their
 * destination pick names (default Bright / Odd/Even).
 *
 * <p>Partials fade out towards Nyquist and are skipped above it. The sum is
 * loudness-normalised (with a capped make-up gain, so a comb or a narrow
 * formant can't blow a tiny residue up to full level); Contour is applied after
 * the normalisation so it really decays (and blooms).
 *
 * <p>Allocation- and lock-free after construction.
 */
public class AdditiveOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** Partials per oscillator (P.ADDITIVE_PARTIALS), a multiple of 4: the kernel runs 4 at a time. */
	public static final int PARTIALS = Math.max(4, P.ADDITIVE_PARTIALS & ~3);
	/** Control rate in samples: pitch, glide, spectrum, level ramps. */
	private static final int BLOCK = 32;
	private static final float INV_BLOCK = 1f / BLOCK;
	/** Partials fade out between these fractions of the sample rate and are silent above. */
	private static final float NYQ_FADE_START = 0.34f, NYQ_FADE_END = 0.40f;
	/** Loudness normalisation: RMS of a full-scale saw, a cap on the worst-case peak,
	 * and the most make-up gain shaping (formant, comb) may add over the plain spectrum. */
	private static final float NORM_RMS = 0.8165f, NORM_PEAK = 3f, MAX_MAKEUP = 4f;
	/** Bright: alpha = MAX_TILT * (1 - bright)^2 → 0 flat … ~1 saw … 6 almost sine. */
	private static final float MAX_TILT = 6f;
	/** Formant position 0..1 spans partials 1..FORMANT_TOP, linear in partial
	 * number, whatever PARTIALS is (so a patch keeps its sound). */
	public static final int FORMANT_TOP = 24;
	/** Formant width in partials (the Gaussian's exp(-x²) scale) at Focus 0
	 * and 1: a broad hump of about ±6 partials … one partial alone (its
	 * neighbours at about −27 dB, before the depth's floor). */
	private static final float FORMANT_WIDE = 6f, FORMANT_NARROW = 0.45f;
	/** Focus 1 keeps the rest of the spectrum at −34 dB, so a dull sound with a
	 * high formant fades rather than going silent. */
	private static final float FOCUS_DEPTH = 0.98f;
	/** Stretch: exponent offset s = MAX_STRETCH * c^3, c = bipolar fader −1..1. */
	private static final float MAX_STRETCH = 0.35f;
	/** Shimmer: partial detune up to ±1 % at full. */
	private static final float MAX_SHIMMER = 0.01f;
	/** Contour's decay: halvings per second per octave of partial number, from the
	 * shortest to the longest. */
	private static final float MAX_DECAY = 40f, MIN_DECAY = 0.1f;
	/** Contour's swell: the darkness it starts from, in halvings per octave of
	 * partial number (partial 2 at −60 dB). It halves {@link #SWELL_SPEED}
	 * times per swell half-time, so that after one it is 1 (partial 2 at
	 * −6 dB, half open, as FM's index at half); below {@link #SWELL_DONE} it
	 * is open. */
	private static final float SWELL_DARK = 10f, SWELL_DONE = 1e-3f;
	private static final float SWELL_SPEED = (float) (Math.log(SWELL_DARK) / Math.log(2));
	private static final float LOG2E = 1.4426950f;

	/** The old Decay fader (patch format 19; Contour's decay side, {@link
	 * Contour#decayPos}) → halvings per second per octave of partial number:
	 * 0 = no decay, then from {@link #MAX_DECAY} (shortest) exponentially
	 * down to {@link #MIN_DECAY} (longest) at 1. */
	public static float decayRate(float v) {
		if (!(v > 0)) return 0;
		return MAX_DECAY * (float) Math.pow(MIN_DECAY / MAX_DECAY, Math.min(v, 1f));
	}

	/** Contour fader → decay rate as {@link #decayRate}; 0 off its decay side. */
	public static float contourDecayRate(final float c) {
		final float v = Contour.decayPos(c);
		return v >= 0 ? MAX_DECAY * (float) Math.pow(MIN_DECAY / MAX_DECAY, Math.min(v, 1f)) : 0;
	}

	/** Fader value for a decay rate (inverse of {@link #decayRate}); 0 for no decay. */
	public static float decayValue(float rate) {
		if (!(rate > 0)) return 0;
		final float v = (float) (Math.log(rate / MAX_DECAY) / Math.log(MIN_DECAY / MAX_DECAY));
		return Math.max(1e-3f, Math.min(1f, v));
	}

	// spectrum controls, index = matrix destination (pick order in layout.js)
	private static final int BRIGHT = 0, ODDEVEN = 1, FORMANT = 2, FOCUS = 3, STRETCH = 4, COMB = 5, CONTROLS = 6;

	private static final float[] LOG2K = new float[PARTIALS];
	static {
		for (int i = 0; i < PARTIALS; i++) LOG2K[i] = (float) (Math.log(i + 1) / Math.log(2));
	}
	private static int instances = 0;

	// phasor state and per-block coefficients, one slot per partial
	private final float[] re = new float[PARTIALS];
	private final float[] im = new float[PARTIALS];
	private final float[] cr = new float[PARTIALS];
	private final float[] ci = new float[PARTIALS];
	private final float[] amp = new float[PARTIALS];
	private final float[] dAmp = new float[PARTIALS];
	private final float[] target = new float[PARTIALS];
	/** normalised level before Decay */
	private final float[] level = new float[PARTIALS];
	/** Decay: current factor and its per-block multiplier */
	private final float[] decayFac = new float[PARTIALS];
	private final float[] decayMul = new float[PARTIALS];
	/** frequency ratio of partial k to the fundamental (stretch, shimmer) */
	private final float[] ratio = new float[PARTIALS];
	/** fixed random −1..1 per partial for Shimmer (0 for the fundamental) */
	private final float[] shimmerRnd = new float[PARTIALS];

	private final LFO lfo;
	private final LFO lfo2;
	/** Raw (pre-volume) sum for OSC 2; OSC 1 renders straight into am_buffer. */
	private final float[] accBuf = new float[P.SAMPLE_BUFFER_SIZE];
	/** OSC 2: output value just before a sync reset, per sample. */
	private final float[] syncJump = new float[P.SAMPLE_BUFFER_SIZE];
	/** per-sample fallback path: mod-envelope value and output scratch */
	private final float[] modEnvScratch = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] outScratch = new float[P.SAMPLE_BUFFER_SIZE];

	/** spectrum controls after modulation, and as of the last recompute */
	private final float[] ctl = new float[CONTROLS];
	private final float[] lastCtl = new float[CONTROLS];

	private int active = 0;          // partials rendered this block (multiple of 4)
	private int blockLeft = 0;       // samples until the next control step
	private float fundPhase = 0;     // OSC 1: fundamental cycle 0..1 for hard sync
	private float fundInc = 0;
	private float lastF0 = -1, lastStretch = -1, lastShimmer = -1, lastDecayRate = -1, lastDecayVal = -1;
	private float noteTime = 0;      // seconds since the note started (Contour)
	/** Contour's swell: darkness left (halvings per octave), and its last value applied */
	private float swellDark = SWELL_DARK, lastSwellDark = 0;
	/** partials with a level (before Contour) as of the last recompute */
	private int levelTop = 0;
	private final int contourIx, shimmerIx;
	/** OSC 2: ring mod depth of the current control block (0 plain, 1 OSC 1 × OSC 2) */
	private float ring;
	/** OSC 2: ring mod depth per sample (held per control block) */
	private final float[] ringBuf = new float[P.SAMPLE_BUFFER_SIZE];

	/** Highest fundamental (Hz) oscillator 1 / 2 played since the display last
	 * looked ({@link #nyquistView}), written at control rate by every
	 * sounding voice; the display resets it. Index 0 unused. */
	private static final float[] PEAK_F0 = new float[3];
	/** the fundamental the display shows the cut for: the highest of the last
	 * look that heard a note, so it stays after the notes end */
	private static final float[] VIEW_F0 = new float[3];
	/** 1 for OSC 1, 2 for OSC 2 (PEAK_F0's index) */
	private final int oscNo;

	public AdditiveOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		oscNo = primaryOrSecondary ? 1 : 2;
		contourIx = primaryOrSecondary ? P.ADD1_CONTOUR : P.ADD2_CONTOUR;
		shimmerIx = primaryOrSecondary ? P.ADD1_SHIMMER : P.ADD2_SHIMMER;
		this.lfo = lfo;
		this.lfo2 = lfo2;
		MidiHandler.registerReceiver(this);
		final Random rnd = de.privatepublic.pi.synth.util.Seeds.repeatable() ? de.privatepublic.pi.synth.util.Seeds.random() : new Random(0x5EED + 31L * instances++);
		for (int i = 0; i < PARTIALS; i++) {
			re[i] = 1f;
			ratio[i] = i + 1;
			decayFac[i] = 1f;
			decayMul[i] = 1f;
			shimmerRnd[i] = i == 0 ? 0f : rnd.nextFloat() * 2 - 1;
		}
		// "last" values outside every range: the first block sees a change
		// through the ordinary comparisons (no first-call flag: a branch the
		// JIT warm-up only takes once deoptimises on every new engine)
		java.util.Arrays.fill(lastCtl, -1f);
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		blockLeft = 0; // new pitch and key/velocity mods from the first sample
		noteTime = 0;
		for (int i = 0; i < PARTIALS; i++) decayFac[i] = 1f;
		lastDecayRate = -1; // re-derive the decay multipliers and levels
		swellDark = SWELL_DARK;
		lastSwellDark = -1; // and the swell's start (or none)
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

	/** cos(2π q) for any q >= 0 */
	private static float cos2pi(final float q) {
		float f = q + 0.25f;
		f -= (float) Math.floor(f);
		return sin2pi(f);
	}

	/** 2^x for x <= 0 (and small positive x), relative error ~1e-4; 0 below 2^-126. */
	private static float exp2(final float x) {
		if (x < -126f) return 0f;
		final float fl = (float) Math.floor(x);
		final float f = x - fl;
		final float p = 1f + f * (0.6951786f + f * (0.2261850f + f * 0.0780237f));
		return Float.intBitsToFloat(((int) fl + 127) << 23) * p;
	}

	/** Branch-free (Math.min / max compile to fmin / fmax): a branch here that
	 * the warm-up never took (a control above 1) threw control() away the
	 * first time a patch did (Aurora at buffer 64, Pi 4B). */
	private static float clamp01(final float v) { return Math.max(0f, Math.min(1f, v)); }

	// --------------------------------------------------------------- spectrum
	// Shared by the engine (control()) and the display (renderVolumes()).

	private static float alphaOf(final float bright) {
		final float d = 1f - bright;
		return MAX_TILT * d * d;
	}

	/** odd/even fader 0..1 → gain of odd partials (k ≥ 3) */
	private static float oddGainOf(final float oddEven) {
		final float b = (oddEven - 0.5f) * 2;
		return b > 0 ? 1 - b : 1;
	}

	/** odd/even fader 0..1 → gain of even partials */
	private static float evenGainOf(final float oddEven) {
		final float b = (oddEven - 0.5f) * 2;
		return b < 0 ? 1 + b : 1;
	}

	/** Plain spectrum: tilt and odd/even balance. */
	private static float baseLevel(final int i, final float alpha, final float oddGain, final float evenGain) {
		float a = exp2(-alpha * LOG2K[i]);
		if (i > 0) a *= ((i & 1) == 1) ? evenGain : oddGain; // i odd ↔ k even
		return a;
	}

	/** Shaping on top: formant peak (Focus 0 = off) and comb (0 = off). */
	private static float shapeGain(final int i, final float fmCenter, final float focus, final float fmInvW, final float combP) {
		float g = 1f;
		if (focus > 0) {
			final float x = (i - fmCenter) * fmInvW;
			final float d = focus * FOCUS_DEPTH;
			g = (1 - d) + d * exp2(-LOG2E * x * x);
		}
		if (combP > 0) g *= 0.5f + 0.5f * cos2pi(i * combP);
		return g;
	}

	/** Formant fader → centre as a partial index (0 = the fundamental). */
	private static float formantCenterOf(final float formant) { return formant * (FORMANT_TOP - 1); }
	private static float formantInvWidthOf(final float focus) {
		return 1f / (FORMANT_WIDE + (FORMANT_NARROW - FORMANT_WIDE) * focus);
	}
	/** comb fader → notch frequency in cycles per partial (0.5 = every other) */
	private static float combOf(final float comb) { return 0.5f * comb * comb; }
	private static float stretchOf(final float stretch) {
		final float c = (stretch - 0.5f) * 2;
		return MAX_STRETCH * c * c * c;
	}

	// ------------------------------------------------------------ parameters

	// hoisted once per render call (see hoist())
	private float sr, invSr, pitchBend, pitchDepth, pitchEnv1, pitchEnv2, pitchPress, pitchKey, pitchWheel;
	private float pitch2Depth, pitch2Env1, pitch2Env2, pitch2Press, pitch2Key, pitch2Wheel;
	private float wfLfo, wfEnv1, wfEnv2, wfPress, wfKey, wfVel, wfWheel;
	private float pwLfo, pwEnv1, pwEnv2, pwPress, pwKey, pwVel, pwWheel;
	private final float[] ctlBase = new float[CONTROLS];
	private int waveDest, pwDest;
	private float shimmer, decayRate, swellSec;
	private float modAmount, env2v, pressure, wheel;
	private float amBase, amEnv1, amLfo, amEnv2, amPress, amKey, amVel, amWheel;
	private boolean syncIs;
	// LFO 2: its amount times each depth
	private float pitchLfo2, pitch2Lfo2Half, wfLfo2, pwLfo2, amLfo2;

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
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		env2v = env2Val;
		pressure = P.CHANNEL_PRESSURE;
		wheel = P.VAL[P.MOD_WHEEL];
		final float shim = P.VAL[shimmerIx];
		shimmer = MAX_SHIMMER * shim * shim;
		final float con = P.VAL[contourIx];
		if (con != lastDecayVal) {
			decayRate = contourDecayRate(con);
			swellSec = Contour.swellSeconds(con);
			lastDecayVal = con;
		}
		final float[] b = ctlBase;
		if (isBase) {
			b[BRIGHT] = P.VAL[P.OSC1_WAVE];
			b[ODDEVEN] = P.VAL[P.OSC1_PULSE_WIDTH];
			b[FORMANT] = P.VAL[P.ADD1_FORMANT];
			b[FOCUS] = P.VAL[P.ADD1_FOCUS];
			b[STRETCH] = P.VAL[P.ADD1_STRETCH];
			b[COMB] = P.VAL[P.ADD1_COMB];
			waveDest = Math.round(P.VAL[P.ADD1_WAVE_DEST] * (CONTROLS - 1));
			pwDest = Math.round(P.VAL[P.ADD1_PW_DEST] * (CONTROLS - 1));
			wfLfo = P.VALXC[P.MOD_WAVE1_AMOUNT];
			wfEnv1 = P.VALXC[P.MOD_ENV1_WAVE_AMOUNT];
			wfEnv2 = P.VALXC[P.MOD_ENV2_WAVE1_AMOUNT];
			wfPress = P.VALXC[P.MOD_PRESS_WAVE1_AMOUNT];
			wfKey = P.VALXC[P.MOD_KEY_WAVE1_AMOUNT];
			wfVel = P.VALXC[P.MOD_VEL_WAVE1_AMOUNT];
			wfWheel = P.VALXC[P.MOD_WHEEL_WAVE1_AMOUNT];
			pwLfo = P.VALXC[P.MOD_PW1_AMOUNT];
			pwEnv1 = P.VALC[P.MOD_ENV1_PW1_AMOUNT];
			pwEnv2 = P.VALC[P.MOD_ENV2_PW1_AMOUNT];
			pwPress = P.VALXC[P.MOD_PRESS_PW1_AMOUNT];
			pwKey = P.VALXC[P.MOD_KEY_PW1_AMOUNT];
			pwVel = P.VALXC[P.MOD_VEL_PW1_AMOUNT];
			pwWheel = P.VALXC[P.MOD_WHEEL_PW1_AMOUNT];
			wfLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_WAVE1_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_WAVE1_AMOUNT];
			pwLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PW1_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PW1_AMOUNT];
		}
		else {
			pitch2Depth = P.VALXC[P.MOD_PITCH2_AMOUNT];
			pitch2Env1 = P.VALXC[P.MOD_ENV1_PITCH2_AMOUNT];
			pitch2Env2 = P.VALXC[P.MOD_ENV2_PITCH2_AMOUNT];
			pitch2Press = P.VALXC[P.MOD_PRESS_PITCH2_AMOUNT];
			pitch2Key = P.VALXC[P.MOD_KEY_PITCH2_AMOUNT];
			pitch2Wheel = P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT];
			b[BRIGHT] = P.VAL[P.OSC2_WAVE];
			b[ODDEVEN] = P.VAL[P.OSC2_PULSE_WIDTH];
			b[FORMANT] = P.VAL[P.ADD2_FORMANT];
			b[FOCUS] = P.VAL[P.ADD2_FOCUS];
			b[STRETCH] = P.VAL[P.ADD2_STRETCH];
			b[COMB] = P.VAL[P.ADD2_COMB];
			waveDest = Math.round(P.VAL[P.ADD2_WAVE_DEST] * (CONTROLS - 1));
			pwDest = Math.round(P.VAL[P.ADD2_PW_DEST] * (CONTROLS - 1));
			wfLfo = P.VALXC[P.MOD_WAVE2_AMOUNT];
			wfEnv1 = P.VALXC[P.MOD_ENV1_WAVE2_AMOUNT];
			wfEnv2 = P.VALXC[P.MOD_ENV2_WAVE2_AMOUNT];
			wfPress = P.VALXC[P.MOD_PRESS_WAVE2_AMOUNT];
			wfKey = P.VALXC[P.MOD_KEY_WAVE2_AMOUNT];
			wfVel = P.VALXC[P.MOD_VEL_WAVE2_AMOUNT];
			wfWheel = P.VALXC[P.MOD_WHEEL_WAVE2_AMOUNT];
			pwLfo = P.VALXC[P.MOD_PW2_AMOUNT];
			pwEnv1 = P.VALC[P.MOD_ENV1_PW2_AMOUNT];
			pwEnv2 = P.VALC[P.MOD_ENV2_PW2_AMOUNT];
			pwPress = P.VALXC[P.MOD_PRESS_PW2_AMOUNT];
			pwKey = P.VALXC[P.MOD_KEY_PW2_AMOUNT];
			pwVel = P.VALXC[P.MOD_VEL_PW2_AMOUNT];
			pwWheel = P.VALXC[P.MOD_WHEEL_PW2_AMOUNT];
			amBase = P.VAL[P.OSC2_AM];
			amEnv1 = P.VALC[P.MOD_ENV1_AM_AMOUNT];
			amLfo = P.VALXC[P.MOD_LFO_RING_AMOUNT];
			amEnv2 = P.VALXC[P.MOD_ENV2_RING_AMOUNT];
			amPress = P.VALXC[P.MOD_PRESS_RING_AMOUNT];
			amKey = P.VALXC[P.MOD_KEY_RING_AMOUNT];
			amVel = P.VALXC[P.MOD_VEL_RING_AMOUNT];
			amWheel = P.VALXC[P.MOD_WHEEL_RING_AMOUNT];
			pitch2Lfo2Half = mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1) + 0.5f * P.VALXC[P.MOD_TURING_PITCH2_AMOUNT] * (tmv + 1);
			wfLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_WAVE2_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_WAVE2_AMOUNT];
			pwLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PW2_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PW2_AMOUNT];
			amLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_RING_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_RING_AMOUNT];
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
		final float lfoMod = lfoVal * modAmount;
		final float kn = keyNorm, nv = noteVelocity;
		final float pitchLfo = (1 - lfoMod * pitchDepth)
				+ modEnvVal * pitchEnv1 + env2v * pitchEnv2
				+ pressure * pitchPress + kn * pitchKey + wheel * pitchWheel
				- pitchLfo2;

		float pitch;
		if (isBase) {
			glide();
			pitch = effectiveFrequency * pitchLfo * pitchBend;
		}
		else {
			ring = clamp01(amBase + lfoMod * amLfo + modEnvVal * amEnv1
					+ env2v * amEnv2 + pressure * amPress + kn * amKey + nv * amVel + wheel * amWheel
					+ amLfo2);
			glide();
			// Pitch 2: octaves (P.PITCH2_OCTAVES)
			final float pitch2 = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal + 1) * modAmount * 0.5f * pitch2Depth)
					+ modEnvVal * pitch2Env1 + env2v * pitch2Env2
					+ pressure * pitch2Press + kn * pitch2Key + wheel * pitch2Wheel
					+ pitch2Lfo2Half));
			pitch = effectiveFrequency * pitchLfo * pitchBend * pitch2;
		}
		final float f0 = pitch > 0 ? pitch : 0;
		fundInc = f0 * invSr;
		PEAK_F0[oscNo] = Math.max(PEAK_F0[oscNo], f0); // for the display (no branch)

		// spectrum controls: fader + the Wave / PW matrix columns at their destinations
		final float waveMod = lfoMod * wfLfo + modEnvVal * wfEnv1 + env2v * wfEnv2
				+ pressure * wfPress + kn * wfKey + nv * wfVel + wheel * wfWheel
				+ wfLfo2;
		final float pwMod = lfoMod * pwLfo + modEnvVal * pwEnv1 + env2v * pwEnv2
				+ pressure * pwPress + kn * pwKey + nv * pwVel + wheel * pwWheel
				+ pwLfo2;
		boolean shapeChanged = false;
		for (int c = 0; c < CONTROLS; c++) {
			float v = ctlBase[c];
			if (c == waveDest) v += waveMod;
			if (c == pwDest) v += pwMod;
			v = clamp01(v);
			ctl[c] = v;
			if (v != lastCtl[c]) shapeChanged = true;
		}
		final float stretch = ctl[STRETCH];
		final boolean ratioChanged = stretch != lastStretch || shimmer != lastShimmer;
		final boolean freqChanged = ratioChanged || f0 != lastF0;

		if (ratioChanged) {
			final float s1 = 1f + stretchOf(stretch);
			for (int i = 0; i < PARTIALS; i++) {
				ratio[i] = exp2(s1 * LOG2K[i]) * (1f + shimmer * shimmerRnd[i]);
			}
			lastStretch = stretch;
			lastShimmer = shimmer;
		}

		int last = sounding;
		if (shapeChanged || freqChanged) {
			// normalised level of every partial (before Decay)
			final float alpha = alphaOf(ctl[BRIGHT]);
			final float oddGain = oddGainOf(ctl[ODDEVEN]), evenGain = evenGainOf(ctl[ODDEVEN]);
			final float fmCenter = formantCenterOf(ctl[FORMANT]);
			final float focus = ctl[FOCUS];
			final float fmInvW = formantInvWidthOf(focus);
			final float combP = combOf(ctl[COMB]);
			final float fadeStart = NYQ_FADE_START * sr, fadeEnd = NYQ_FADE_END * sr;
			final float fadeScale = 1f / (fadeEnd - fadeStart);
			float sumSqBase = 0, sumSq = 0, sumA = 0;
			last = 0;
			for (int i = 0; i < PARTIALS; i++) {
				final float fk = f0 * ratio[i];
				float a = 0;
				if (fk < fadeEnd) {
					float b = baseLevel(i, alpha, oddGain, evenGain);
					if (fk > fadeStart) b *= (fadeEnd - fk) * fadeScale;
					sumSqBase += b * b;
					a = b * shapeGain(i, fmCenter, focus, fmInvW, combP);
					if (a > 0) last = i + 1;
				}
				level[i] = a;
				sumSq += a * a;
				sumA += a;
			}
			float norm = 0;
			if (sumSq > 0) {
				norm = Math.min(NORM_RMS / (float) Math.sqrt(sumSq), NORM_PEAK / sumA);
				norm = Math.min(norm, MAX_MAKEUP * NORM_RMS / (float) Math.sqrt(sumSqBase));
			}
			for (int i = 0; i < last; i++) level[i] *= norm;
			for (int i = last; i < PARTIALS; i++) level[i] = 0;
			levelTop = last;
			System.arraycopy(ctl, 0, lastCtl, 0, CONTROLS);
			lastF0 = f0;
			last = Math.max(last, sounding); // keep partials that are still fading out
		}

		// Contour, decay: per-partial factor, advanced by a fixed multiplier per block
		final boolean decaying = decayRate > 0;
		if (decayRate != lastDecayRate) {
			final float perBlock = -decayRate * BLOCK * invSr;
			for (int i = 0; i < PARTIALS; i++) {
				decayMul[i] = exp2(perBlock * LOG2K[i]);
				decayFac[i] = exp2(-decayRate * noteTime * LOG2K[i]);
			}
			lastDecayRate = decayRate;
			shapeChanged = true;
		}
		// Contour, swell: partial k at k^−dark, the darkness halving every
		// swellSec (off the swell side it is open: a swell set mid-note
		// leaves the note as it is)
		final float dark = swellSec > 0 ? swellDark : 0;
		if (dark != lastSwellDark) {
			for (int i = 0; i < PARTIALS; i++) decayFac[i] = exp2(-(decayRate * noteTime + dark) * LOG2K[i]);
			lastSwellDark = dark;
			shapeChanged = true;
			last = Math.max(last, levelTop); // partials the swell brings in
		}
		final float darkNext = swellSec > 0 ? swellDark * exp2(-SWELL_SPEED * BLOCK * invSr / swellSec) : 0;
		swellDark = darkNext < SWELL_DONE ? 0 : darkNext;

		final int prevActive = active;
		if (shapeChanged || freqChanged || decaying) {
			active = Math.min(PARTIALS, (last + 3) & ~3);
			for (int i = 0; i < active; i++) {
				float t = level[i] * decayFac[i];
				if (t < 1e-6f) t = 0; // decayed away (−120 dB): leaves the loop next block
				target[i] = t;
				dAmp[i] = (t - amp[i]) * INV_BLOCK;
			}
			for (int i = active; i < PARTIALS; i++) target[i] = 0;
			if (decaying) {
				for (int i = 0; i < PARTIALS; i++) decayFac[i] *= decayMul[i];
			}
		}
		else {
			// nothing moved: hold levels; shrink the loop once fades have finished
			for (int i = 0; i < active; i++) dAmp[i] = 0;
			active = (sounding + 3) & ~3;
		}
		noteTime += BLOCK * invSr;

		// step coefficients: all of them on a pitch/ratio change, else only new partials
		final int from = freqChanged ? 0 : prevActive;
		for (int i = from; i < active; i++) {
			float q = f0 * ratio[i] * invSr;
			q -= (float) Math.floor(q);
			ci[i] = sin2pi(q);
			float qc = q + 0.25f;
			if (qc >= 1f) qc -= 1f;
			cr[i] = sin2pi(qc);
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
		// blockLeft through a local: trigger() runs on the MIDI thread and sets
		// it to 0. Read and written back around a block, a reset between the
		// two drove it to -16; s then walked backwards and the buffer was
		// indexed at -16 (an exception per occurrence, the buffer lost and the
		// kernel's compiled code thrown away: dropouts on the Pi 4B, any
		// polyphony and buffer size). Now a reset in that window is overwritten
		// at worst, and the next control step comes at the block's end (<1 ms).
		int left = blockLeft;
		while (s < to) {
			if (left <= 0) {
				control(s, modEnvBuf[s]);
				left = BLOCK;
			}
			int end = Math.min(to, s + left);
			if (isSecond) {
				syncNow = syncIs;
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
			if (isSecond) {
				final float r = ring;
				for (int k = s; k < end; k++) ringBuf[k] = r;
			}
			if (isBase) {
				float p = fundPhase;
				final float inc = fundInc;
				for (int k = s; k < end; k++) {
					p += inc;
					if (p >= 1f) { p -= 1f; sync[k] = true; syncFrac[k] = p / inc; }
					else sync[k] = false;
				}
				fundPhase = p;
			}
			left -= end - s;
			s = end;
		}
		blockLeft = left;
		if (isBase) {
			for (int k = from; k < to; k++) outBuf[k] = acc[k] * volume;
		}
		else {
			for (int k = from; k < to; k++) {
				if (syncNow && sync[k]) {
					// the bank restarted at 0: bridge the jump, fading out over a few samples
					syncCorrection += syncJump[k];
					syncFadeRemaining = SYNC_FADE_SAMPLES;
					syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
				}
				// ring mod depth: 0 plain OSC 2, 1 OSC 1 × OSC 2, AM between
				outBuf[k] = (acc[k] + applySyncCorrection()) * (1 + ringBuf[k] * (am_buffer[k] - 1)) * volume;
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
	 * Which oscillator's spectrum display a parameter change redraws in
	 * additive mode: 1, 2, or 0 for none.
	 */
	public static int displayOscFor(final int paramIndex) {
		switch (paramIndex) {
		case P.OSC1_WAVE: case P.OSC1_WAVE_SET: case P.OSC1_PULSE_WIDTH:
		case P.ADD1_FORMANT: case P.ADD1_FOCUS: case P.ADD1_COMB:
			return 1;
		case P.OSC2_WAVE: case P.OSC2_WAVE_SET: case P.OSC2_PULSE_WIDTH:
		case P.ADD2_FORMANT: case P.ADD2_FOCUS: case P.ADD2_COMB:
			return 2;
		default:
			return 0;
		}
	}

	/**
	 * Partial levels for the spectrum display behind the OSC fader: one
	 * negative value per partial (the client draws negative CSV values as
	 * bars scaled to the strongest), from the unmodulated settings. Reads
	 * TARGET_VAL: interpolated parameters are still ramping when this runs.
	 */
	/**
	 * "/add/nyquist=a,b,…;a,b,…": per oscillator, how much of each partial the
	 * Nyquist fade lets through (10 = all, 0 = nothing, in tenths) for the
	 * highest note it played since the last call, or the last one heard
	 * before (all 10 until a note is played). Stretch from the fader, as in
	 * {@link #renderVolumes}; Shimmer's ±1 % ignored. Resets the peaks: one
	 * caller (P's display timer) and the full update.
	 */
	public static String nyquistView() {
		final StringBuilder b = new StringBuilder(16 + PARTIALS * 6).append("/add/nyquist=");
		final float fadeStart = NYQ_FADE_START * P.SAMPLE_RATE_HZ, fadeEnd = NYQ_FADE_END * P.SAMPLE_RATE_HZ;
		for (int n = 1; n <= 2; n++) {
			final float peak = PEAK_F0[n];
			PEAK_F0[n] = 0;
			if (peak > 0) VIEW_F0[n] = peak;
			if (n == 2) b.append(';');
			final double s1 = 1 + stretchOf(P.TARGET_VAL[n == 1 ? P.ADD1_STRETCH : P.ADD2_STRETCH]);
			for (int i = 0; i < PARTIALS; i++) {
				if (i > 0) b.append(',');
				final float fk = VIEW_F0[n] * (float) Math.pow(i + 1, s1);
				final float g = fk <= fadeStart ? 1 : fk >= fadeEnd ? 0 : (fadeEnd - fk) / (fadeEnd - fadeStart);
				b.append(Math.round(g * 10));
			}
		}
		return b.append('\n').toString();
	}

	/** The display forgets the notes played so far (after the JIT warm-up). */
	public static void forgetPlayedNotes() {
		java.util.Arrays.fill(PEAK_F0, 0);
		java.util.Arrays.fill(VIEW_F0, 0);
	}

	public static int[] renderVolumes(int oscno) {
		final boolean one = oscno == 1;
		final float alpha = alphaOf(P.TARGET_VAL[one ? P.OSC1_WAVE : P.OSC2_WAVE]);
		final float oe = P.TARGET_VAL[one ? P.OSC1_PULSE_WIDTH : P.OSC2_PULSE_WIDTH];
		final float oddGain = oddGainOf(oe), evenGain = evenGainOf(oe);
		final float fmCenter = formantCenterOf(P.TARGET_VAL[one ? P.ADD1_FORMANT : P.ADD2_FORMANT]);
		final float focus = P.TARGET_VAL[one ? P.ADD1_FOCUS : P.ADD2_FOCUS];
		final float fmInvW = formantInvWidthOf(focus);
		final float combP = combOf(P.TARGET_VAL[one ? P.ADD1_COMB : P.ADD2_COMB]);
		final float[] a = new float[PARTIALS];
		float max = 0;
		for (int i = 0; i < PARTIALS; i++) {
			a[i] = baseLevel(i, alpha, oddGain, evenGain) * shapeGain(i, fmCenter, focus, fmInvW, combP);
			max = Math.max(max, a[i]);
		}
		final int[] result = new int[PARTIALS];
		for (int i = 0; i < PARTIALS; i++) result[i] = -1 - Math.round(max > 0 ? a[i] / max * 100 : 0);
		return result;
	}

}
