package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * Modal engine: a modal resonator after Mutable Instruments Elements
 * (resonator.cc, exciter.cc, tube.cc, voice.cc; stmlib's Svf and
 * CosineOscillator; MIT, Émilie Gillet, see THIRD-PARTY.md), ported to 48 kHz. Design and
 * measurements: patches/MODAL.md, prototype samples-audition/modal-proto.
 *
 * <pre>
 *   exciter (Mallet, Pluck, Rain, Blow, Bow; OSC 2: OSC 1's signal)
 *     → lowpass (Timbre) → {@link #MODES} band-pass modes, summed → out
 * </pre>
 *
 * Mode i sits at f · (i + 1) · stretch, the stretch growing by a stiffness
 * step per mode (Geometry: squeezed below .25, harmonic at .25–.3, stretched
 * above); every mode has the same bandwidth (Damping), the higher ones lose
 * Q faster (Brightness); Position weights mode i by ½ + ½ cos(2π·pos·i) (at
 * .5 only the odd partials: a closed tube). Modes at or above
 * {@link #MODE_LIMIT} of the sample rate are dropped: no aliasing, and high
 * notes use fewer. Bow also runs 8 banded waveguides with Elements' friction
 * curve.
 *
 * OSC 1 as exciter: each mode's output is scaled by 1/Q (unity gain at
 * resonance) and, while the key is down, its Q capped so it stays at least
 * {@link #widthCents} wide (Meta): a held in-tune signal no longer grows with
 * Damping, and a detuned or vibrato one isn't rejected (prototype: 5 cents
 * off lost 50 dB at Damping 1 without the cap). After note-off the modes
 * take their own Q again and ring out by Damping, their weight kept. Choke
 * at 0 is Free: no cap, Damping rules while the key is down too, as Elements'
 * external input does, for beats, noise and other struck signals; the modes
 * are weighted by 1/√Q then ({@link #FREE_Q}), so such a signal stays about as
 * loud at every Damping (a held in-tune one grows with the ring).
 *
 * Coefficients are worked out per block of {@link #BLOCK} samples, controls
 * interpolated over the buffer. A note clears the body (the voice fades a
 * sounding note before it restarts); a legato note strikes the ringing body
 * again at its new pitch; an engine change takes the note over silent (no
 * strike). Matrix: Geometry, Brightness, Damping, Position, Timbre.
 *
 * Audio thread: allocation-free; the exciter is picked per block, the rare
 * guards are branch-free or never taken by a finite signal.
 */
public class ModalOscillator extends OscillatorBase implements IPitchBendReceiver {

	public static final int MODES = 32;
	public static final int BLOCK = 16;
	private static final int BOWED = 8;
	/** Bow lines and the tube: powers of two (masks) */
	private static final int BOW_LEN = 2048, BOW_MASK = BOW_LEN - 1;
	private static final int TUBE_LEN = 4096, TUBE_MASK = TUBE_LEN - 1;
	/** highest mode, × the sample rate */
	public static final float MODE_LIMIT = .45f;
	/** Elements runs at 32 kHz: its q and sample counts scale by this */
	private static final float SR_SCALE = P.SAMPLE_RATE_HZ / 32000f;

	public static final String[] EXCITER_NAMES = { "Mallet", "Pluck", "Rain", "Blow", "Bow", "OSC 1" };
	/** each exciter's own control (Meta), named as the fader shows it */
	public static final String[] META_NAMES = { "Mute", "Pick", "Density", "Tube", "Pressure", "Choke" };
	public static final int MALLET = 0, PLUCK = 1, RAIN = 2, BLOW = 3, BOW = 4, EXT = 5;

	/** the Exciter fader's step count: OSC 2 has OSC 1 as a sixth */
	public static int exciterSteps(final boolean second) {
		return second ? 6 : 5;
	}

	/** The Exciter fader's exciter on OSC 1 or 2 (NaN → Mallet). */
	public static int exciter(final float v, final boolean second) {
		return FmWaves.step(v, exciterSteps(second));
	}

	/** The Exciter fader value of an exciter. */
	public static float exciterValue(final int e, final boolean second) {
		return Math.min(e, exciterSteps(second) - 1) / (float) (exciterSteps(second) - 1);
	}

	/** OSC 1 drive: Meta (Choke) at 0 is Free, the modes' width by Damping alone */
	public static boolean isFree(final float v) {
		return !(v > 0);
	}

	/** OSC 1 drive: the modes' least width in cents at Meta (Choke) v: 10 … 200 (above 0: {@link #isFree}) */
	public static float widthCents(final float v) {
		return 10f * (float) Math.pow(20, Math.max(0, Math.min(1, v)));
	}

	/** Geometry's value text: what the spacing sounds like, and the value (short: the fader's cap is 50 px wide) */
	public static String geometryName(final float g) {
		final String n = g < .2f ? "Plate" : g < .25f ? "Tight" : g <= .3f ? "String" : g < .55f ? "Stiff"
				: g < .8f ? "Bar" : g < .92f ? "Bell" : "Glass";
		return n + " " + Math.round(Math.max(0, Math.min(1, g)) * 100);
	}

	/** How long the fundamental rings at the Damping fader's v (60 dB, Brightness aside), in
	 * seconds: 0 rings longest, 1 is a thud */
	public static float ringSeconds(final float v) {
		final double q = 500 * SR_SCALE * Math.pow(10, 3.2 * (1 - Math.max(0, Math.min(1, v))));
		return (float) (6.908 * q / (Math.PI * P.SAMPLE_RATE_HZ));
	}

	/** The exciter's own control's value text (Meta), by exciter */
	public static String metaText(final float v, final int exciter) {
		final float c = Math.max(0, Math.min(1, v));
		switch (exciter) {
		case PLUCK: return Math.round((4096f * c * c + 64) / 32f) + " ms";
		case EXT: return isFree(c) ? "Free" : Math.round(widthCents(c)) + " ¢";
		default: return Integer.toString(Math.round(c * 100));
		}
	}

	/** Brightness's decay half-life in seconds for the Contour fader (FM's law); 0 = none */
	public static float decaySeconds(final float c) {
		return FmOscillator.decaySeconds(c);
	}

	/** The partial ratios at Geometry g (the first n), as the engine spaces them. */
	public static float[] ratios(final float g, final int n) {
		final float[] r = new float[n];
		float stiff = stiffness(g), stretch = 1;
		for (int i = 0; i < n; i++) {
			r[i] = (i + 1) * stretch;
			stretch += stiff;
			stiff *= stiff < 0 ? .93f : .98f;
		}
		return r;
	}

	// ---- Elements' tables

	private static final float[] STIFFNESS = new float[257];
	static {
		for (int i = 0; i <= 256; i++) {
			final double g = i / 256.0;
			double s;
			if (g < .25) s = -(.25 - g) * .25;
			else if (g < .3) s = 0;
			else if (g < .9) s = .01 * Math.pow(10, (g - .3) / .6 * 2.005) - .01;
			else {
				final double x = (g - .9) / .1;
				s = 1.5 - Math.cos(x * x * Math.PI) / 2;
			}
			STIFFNESS[i] = (float) s;
		}
		STIFFNESS[255] = STIFFNESS[256] = 2f;
	}

	/** lut_stiffness, interpolated (g clamped to 0..1) */
	static float stiffness(final float g) {
		final float x = Math.max(0f, Math.min(1f, g)) * 255.999f;
		final int i = (int) x;
		return STIFFNESS[i] + (STIFFNESS[i + 1] - STIFFNESS[i]) * (x - i);
	}

	/** stmlib OnePole::tan FREQUENCY_FAST (tuned for 16 Hz … 16 kHz at 48 kHz) */
	private static float tanFast(final float f) {
		final float a = 3.260e-01f * (float) (Math.PI * Math.PI * Math.PI);
		final float b = 1.823e-01f * (float) (Math.PI * Math.PI * Math.PI * Math.PI * Math.PI);
		final float f2 = f * f;
		return f * ((float) Math.PI + f2 * (a + b * f2));
	}

	/** log2(10) */
	private static final float LOG2_10 = 3.3219281f;
	/** a state below this is flushed to 0 each block (no subnormals) */
	private static final float FLUSH = 1e-15f;
	/** Output scale, fitted by ModalCheck: a Mallet on the harmonic body at C3
	 * about the Exciter engine's level (4–6 dB under Init VA, peaks near
	 * −3 dBFS); each exciter's trim evens them out (Pluck, Rain, Blow, Bow,
	 * OSC 1), and the stretched bodies (bells, glass) get up to +4 dB back. */
	private static final float OUT_GAIN = 2f;
	private static final float[] TRIM = { 1f, .8f, .8f, 1.4f, 1.4f, .7f };
	/** govern: the output may not peak above this; recovers per sample */
	private static final float CEILING = 4f, GOVERN_RECOVER = 2e-5f;
	/** OSC 1 drive, Free: a mode is weighted by 1/√(FREE_Q · Q); the Q of a 200 ¢
	 * wide mode, so a beat is about as loud as at the highest Choke */
	private static final float FREE_Q = 8.7f;
	/** OSC 1's signal as exciter is clamped to ±this */
	private static final float EXT_CLAMP = 2f;

	private final LFO lfo;
	private final LFO lfo2;
	private final int geometryIx, brightnessIx, dampingIx, positionIx, exciterIx, timbreIx, contourIx, metaIx;

	/** Set by the voice before each buffer: 0 while the key is down (released or faded out: 1) */
	public int gateOff = 1;
	/** Set by the voice before OSC 2 renders: undoes the level OSC 1's signal
	 * has in am_buffer (an Exciter's trim). */
	public float extGain = 1;

	// ---- the modes: coefficients (per block) and states
	// Each mode is the SVF band-pass's equivalent two-pole filter (the same
	// transfer function, stmlib's SVF is a bilinear band-pass):
	//   y = b0·(x − x[n−2]) + c1·y[n−1] − c2·y[n−2]
	// run with b0 (gain[]) taken out (z = y / b0, so x − x[n−2] is shared by every
	// mode) and put back in the output weight: 3 multiplies and 3 adds per
	// mode and sample where the SVF took 4 and 6 (Pi 4B: the engine's cost).
	// In double: low notes at high Q stay in tune, and the Pi's FPU takes
	// doubles at the same speed.
	private final double[] c1 = new double[MODES], c2 = new double[MODES], gain = new double[MODES],
			z1 = new double[MODES], z2 = new double[MODES], wd = new double[MODES];
	private final float[] amp = new float[MODES];
	/** the input's last two samples (× 1/8) */
	private double xIn1 = 0, xIn2 = 0;
	private int clock = 0;

	// ---- bowed modes
	private final float[] bg2 = new float[BOWED], brg = new float[BOWED], bgh = new float[BOWED], br = new float[BOWED],
			bs1 = new float[BOWED], bs2 = new float[BOWED];
	private final int[] bdelay = new int[BOWED];
	/** each bow line's length − 1: the power of two above its period, so a line
	 * touches no more memory than it needs (8 × 2048 floats per oscillator,
	 * walked whole, missed the Pi's cache) */
	private final int[] bmask = new int[BOWED];
	private final float[] bline = new float[BOWED * BOW_LEN];
	private int bw = 0;
	private float bowSignal = 0;

	// ---- the exciter
	private final float[] ex = new float[BLOCK], bowStrength = new float[BLOCK], out = new float[BLOCK];
	private boolean rising = false;
	private float env = 0, dampState = 0, particle = .5f, particleRange = 1f;
	private int plectrumDelay = 0, particleDelay = 0;
	private float lpS1 = 0, lpS2 = 0;
	private final float[] tube = new float[TUBE_LEN];
	private int td = 0;
	private float tubeZero = 0, tubePole = 0;
	private int rnd;

	// ---- controls as last rendered, Contour, sync phase, govern
	private float geoPrev, brightPrev, dampPrev, posPrev, timbrePrev;
	private boolean fresh = true;
	private float decayEnv = 1, swellLeft = 1;
	private float pf = 0;
	private float govern = 1;

	private final float[] incScratch = new float[P.SAMPLE_BUFFER_SIZE];

	public ModalOscillator(final boolean primaryOrSecondary, final LFO lfo, final LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		final int o = primaryOrSecondary ? 0 : 1;
		geometryIx = P.MODAL1_GEOMETRY + o;
		brightnessIx = P.MODAL1_BRIGHTNESS + o;
		dampingIx = P.MODAL1_DAMPING + o;
		positionIx = P.MODAL1_POSITION + o;
		exciterIx = P.MODAL1_EXCITER + o;
		timbreIx = P.MODAL1_TIMBRE + o;
		contourIx = P.MODAL1_CONTOUR + o;
		metaIx = P.MODAL1_META + o;
		rnd = (isBase ? de.privatepublic.pi.synth.util.Seeds.splittableModal1() : de.privatepublic.pi.synth.util.Seeds.splittableModal()).nextInt() | 1;
		java.util.Arrays.fill(gain, 1);
		MidiHandler.registerReceiver(this);
	}

	/** A new note: the body is cleared, the Contour starts over, and the
	 * exciter strikes (not when the note is taken over from another engine). */
	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		java.util.Arrays.fill(z1, 0);
		java.util.Arrays.fill(z2, 0);
		xIn1 = xIn2 = 0;
		java.util.Arrays.fill(bs1, 0f);
		java.util.Arrays.fill(bs2, 0f);
		// the bow lines and the tube (80 KB) only when that exciter plays: eight
		// notes in one buffer cleared 1.3 MB on the audio thread
		bowDirty = true;
		tubeDirty = true;
		bowSignal = 0;
		tubeZero = tubePole = 0;
		lpS1 = lpS2 = 0;
		env = 0;
		dampState = 0;
		pf = 0;
		decayEnv = 1;
		swellLeft = 1;
		govern = 1;
		fresh = true;
		live = MODES;
		cFreq = Float.NaN;
		rising = !takingOver();
		syncCorrection = 0;
		syncCorrectionStep = 0;
		syncFadeRemaining = 0;
	}

	/** A legato note (mono, a key still held): the new pitch, and the ringing body struck again. */
	public void legato(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		rising = true;
		live = MODES;
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	public void processBuffer1st(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	public void processBuffer2nd(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	private int nextRandom() {
		int x = rnd;
		x ^= x << 13;
		x ^= x >>> 17;
		x ^= x << 5;
		return rnd = x;
	}

	/** 0..1 */
	private float random() {
		return (nextRandom() >>> 8) * (1f / (1 << 24));
	}

	/** Elements' BowTable, branch-free */
	private static float bowTable(float x, final float velocity) {
		x = .13f * velocity - x;
		float bow = Math.abs(x * 6f) + .75f;
		bow *= bow;
		bow *= bow;
		bow = Math.max(.0025f, Math.min(.245f, .25f / bow));
		return x * bow;
	}

	private void render(final int n, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer,
			final float[] modEnvBuf, final float[] outBuf) {
		final boolean second = isSecond;
		final float invSr = 1f / P.SAMPLE_RATE_HZ;
		final float[] d = dep;
		final float[] sv = src;

		// pitch, as the other engines: LFO 1 and Env 1 per sample, the rest per chunk
		final float modAmount = lfo.amount1;
		final float mod2Amount = lfo.amount2;
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = lfo.turing;
		final float env2v = env2Val;
		final float pressure = src[ModMatrix.C_PRESS];
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final int rpt = pitchRow();
		final float pitchLfoDepth = d[rpt + ModMatrix.C_LFO1] * modAmount;
		final float pitchEnv1Depth = d[rpt + ModMatrix.C_ENV1];
		final float pitchChunk = chunkSum(0f, rpt, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh);

		// ring mod (OSC 2), as the other engines
		final int rr = ModMatrix.R_RING * ModMatrix.W;
		final float ampModAmount = second ? d[rr + ModMatrix.C_ENV1] : 0;
		final float lfoRingAmt = second ? d[rr + ModMatrix.C_LFO1] : 0;
		final float ringCtl = second ? chunkSum(P.VAL[P.OSC2_AM], rr, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh) : 0;

		// the controls with their matrix rows, at the buffer's end
		final float geoCtl = ModMatrix.sum01(P.VAL[geometryIx], d, row(ModMatrix.O_MODAL + ModMatrix.K_MODAL_GEOMETRY), sv);
		final float brightCtl = ModMatrix.sum01(P.VAL[brightnessIx], d, row(ModMatrix.O_MODAL + ModMatrix.K_MODAL_BRIGHTNESS), sv);
		// Damping: up is more damping (a shorter ring); inside, Elements' sense
		// (how long it rings), so the fader and its matrix row are turned round here
		final float dampCtl = 1f - ModMatrix.sum01(P.VAL[dampingIx], d, row(ModMatrix.O_MODAL + ModMatrix.K_MODAL_DAMPING), sv);
		final float posCtl = ModMatrix.sum01(P.VAL[positionIx], d, row(ModMatrix.O_MODAL + ModMatrix.K_MODAL_POSITION), sv);
		final float timbreCtl = ModMatrix.sum01(P.VAL[timbreIx], d, row(ModMatrix.O_MODAL + ModMatrix.K_MODAL_TIMBRE), sv);
		final float meta = Math.max(0f, Math.min(1f, P.VAL[metaIx])); // NaN → 0
		final int exc = exciter(P.VAL[exciterIx], second);

		// Contour on Brightness: a decay (it halves every decaySec) or a swell (it rises from none)
		final float contour = P.VAL[contourIx];
		final float decaySec = decaySeconds(contour);
		final float swellSec = Contour.swellSeconds(contour);
		float decayNow = Contour.fall(decayEnv, n * invSr, decaySec, 1f);
		decayNow = Contour.runOut(decayNow); // without an if (Contour.runOut)
		float swellNow = Contour.fall(swellLeft, n * invSr, swellSec, 0f);
		swellNow = Contour.runOut(swellNow);
		final float contourEnd = decayNow * (1 - swellNow);
		final float contourStart = decayEnv * (1 - swellLeft * Contour.on(swellSec));

		if (fresh) {
			geoPrev = geoCtl;
			brightPrev = brightCtl;
			dampPrev = dampCtl;
			posPrev = posCtl;
			timbrePrev = timbreCtl;
			fresh = false;
		}

		// A: pitch → phase steps; OSC 1 marks its note's cycles for OSC 2's sync
		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		float f = pf;
		for (int i = 0; i < n; i++) {
			effFreq = glideStep(effFreq, targetFreq, glide); // without an if (OscillatorBase.glideStep)
			final float pitchMod = FastCalc.exp2Pitch(P.PITCH_OCTAVES
					* (lfo.bufferedValueAt(i) * pitchLfoDepth + modEnvBuf[i] * pitchEnv1Depth + pitchChunk));
			final float incRaw = effFreq * pitchBend * pitchMod * invSr;
			final float inc = incRaw > 0 ? (incRaw < MODE_LIMIT ? incRaw : MODE_LIMIT) : 0; // NaN → 0
			incScratch[i] = inc;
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
		effectiveFrequency = effFreq;

		// B: block by block
		final float accent = .25f + nv; // velocity .75 = 1
		final float keyTrack = (float) Math.sqrt(Math.max(effFreq, 1f) / 261.63f);
		final float invN = 1f / n;
		float peak = 0;
		for (int b0 = 0; b0 < n; b0 += BLOCK) {
			final int len = Math.min(BLOCK, n - b0);
			final float t = (b0 + len) * invN;
			final float geo = geoPrev + (geoCtl - geoPrev) * t;
			final float cont = contourStart + (contourEnd - contourStart) * t;
			final float bright = (brightPrev + (brightCtl - brightPrev) * t) * cont;
			float damp = dampPrev + (dampCtl - dampPrev) * t;
			final float pos = posPrev + (posCtl - posPrev) * t;
			final float timbre = timbrePrev + (timbreCtl - timbrePrev) * t;
			final float freq = incScratch[b0];

			// the exciter's lowpass: 32 Hz … 16 kHz, following the key by half
			float fc = 32f * FastCalc.exp2(LOG2_10 * 2.7f * (exc == BOW ? timbre * (.4f + .6f * bright) : timbre)) * keyTrack * invSr;
			fc = Math.max(1e-4f, Math.min(.499f, fc));
			final float lg = tanFast(Math.min(fc, .45f));
			final float lh = 1f / (1f + 2f * lg + lg * lg);
			final float pulse = (.42f / fc) * FastCalc.exp2(2f * fc * fc); // Elements' approx_svf_gain

			// the exciter, into ex[]
			final boolean gt = gateOff == 0;
			final float envRate = (gt ? 1f / (.03f * P.SAMPLE_RATE_HZ) : 1f / (.15f * P.SAMPLE_RATE_HZ)) * len;
			final float envTarget = gt ? 1f : 0f;
			switch (exc) {
			case PLUCK: {
				float impulse = 0;
				if (rising) {
					impulse = -pulse * .05f;
					plectrumDelay = (int) ((4096f * meta * meta + 64) * SR_SCALE);
				}
				float ds = dampState;
				for (int k = 0; k < len; k++) {
					if (plectrumDelay > 0) {
						if (--plectrumDelay == 0) impulse = pulse;
						ds = 1f - .998f * (1f - ds);
					}
					else ds *= .93f;
					ex[k] = lowpass(impulse, lg, lh) * accent * .75f;
					impulse = 0;
				}
				dampState = ds;
				damp -= ds * .5f * .1875f;
				break;
			}
			case RAIN: {
				if (rising) {
					final float p = random();
					particle = 1f - .6f * p * p;
					particleDelay = 0;
					particleRange = 1f;
				}
				for (int k = 0; k < len; k++) {
					float x = 0;
					if (gt) {
						if (particleDelay == 0) {
							float amount = random();
							amount = 1.05f + .5f * amount * amount;
							if (random() > .7f) particle = Math.min(particle * amount, particleRange + .25f);
							else if (random() < .3f) particle = Math.max(particle / amount, .02f);
							particleDelay = (int) (particle * .15f * P.SAMPLE_RATE_HZ);
							float gn = 1f - particleRange;
							gn *= gn;
							x = particle * pulse * (1f - gn);
							final float decay = 1f - meta;
							particleRange *= 1f - decay * decay * .5f;
						}
						else --particleDelay;
					}
					ex[k] = lowpass(x, lg, lh) * accent * .75f;
				}
				break;
			}
			case BLOW: {
				if (tubeDirty) {
					java.util.Arrays.fill(tube, 0f);
					tubeDirty = false;
				}
				// noise (for Elements' granular noise sample), then the tube
				final float e0 = env;
				env = Math.max(0f, Math.min(1f, env + Math.max(-envRate, Math.min(envRate, envTarget - env))));
				final float tubeLevel = meta, tubeGain = meta * .5f;
				final float tdel = Math.min(1f / Math.max(freq, 1e-4f), TUBE_LEN - 2f);
				final int di = (int) tdel;
				final float df = tdel - di;
				final float breathDamp = 3.6f - damp * 1.8f;
				final float lpc = Math.min(.995f, freq * (1f + tubeLevel * tubeLevel * 256f));
				final float envStep = (env - e0) / len;
				float e = e0, zero = tubeZero, pole = tubePole;
				int dd = td;
				for (int k = 0; k < len; k++) {
					e += envStep;
					final float noise = random() - .5f;
					// the exciter's lowpass on the noise
					final float lhp = (noise - 2f * lpS1 - lg * lpS1 - lpS2) * lh;
					final float lbp = lg * lhp + lpS1;
					lpS1 = lg * lhp + lbp;
					final float llp = lg * lbp + lpS2;
					lpS2 = lg * lbp + llp;
					float io = llp;
					final float breath = io * breathDamp + .8f;
					final float a = tube[(dd + di) & TUBE_MASK], bb = tube[(dd + di + 1) & TUBE_MASK];
					final float in = a + (bb - a) * df;
					final float pd = -.95f * (in * e + zero) - breath;
					zero = in;
					final float reed = pd * -.2f + .8f;
					final float o = Math.max(-5f, Math.min(5f, pd * reed + breath));
					tube[dd] = o * .5f;
					dd = (dd - 1) & TUBE_MASK;
					pole += lpc * (o - pole);
					io += tubeGain * e * pole;
					ex[k] = io * .4f * e * accent * .5f;
				}
				td = dd;
				tubeZero = zero;
				tubePole = pole;
				break;
			}
			case BOW: {
				// Flow noise (Pressure: its density), the bow's strength from the envelope
				final float p = .3f + .7f * meta;
				final float scale = p * p * p * p, threshold = 1e-4f + scale * .125f;
				if (rising) particle = .5f;
				final float e0 = env;
				env = Math.max(0f, Math.min(1f, env + Math.max(-envRate, Math.min(envRate, envTarget - env))));
				final float envStep = (env - e0) / len;
				float e = e0, part = particle;
				for (int k = 0; k < len; k++) {
					e += envStep;
					final float s = random();
					part = s < threshold ? -part : part;
					final float x = part + (s - .5f - part) * scale;
					final float lhp = (x - 2f * lpS1 - lg * lpS1 - lpS2) * lh;
					final float lbp = lg * lhp + lpS1;
					lpS1 = lg * lhp + lbp;
					final float llp = lg * lbp + lpS2;
					lpS2 = lg * lbp + llp;
					bowStrength[k] = e;
					ex[k] = llp * e * .125f * accent * .5f;
				}
				particle = part;
				damp -= (1f - env) * .0625f;
				break;
			}
			case EXT: {
				final float e0 = env;
				env = Math.max(0f, Math.min(1f, env + Math.max(-envRate, Math.min(envRate, envTarget - env))));
				final float envStep = (env - e0) / len;
				final float gx = extGain;
				float e = e0;
				for (int k = 0; k < len; k++) {
					e += envStep;
					final float x = Math.max(-EXT_CLAMP, Math.min(EXT_CLAMP, am_buffer[b0 + k] * gx));
					final float lhp = (x - 2f * lpS1 - lg * lpS1 - lpS2) * lh;
					final float lbp = lg * lhp + lpS1;
					lpS1 = lg * lhp + lbp;
					final float llp = lg * lbp + lpS2;
					lpS2 = lg * lbp + llp;
					// the lowpass at full level from its cutoff down: Timbre colours, it doesn't mute
					ex[k] = llp * e * 4f;
				}
				break;
			}
			case MALLET:
			default: {
				float x0 = 0;
				if (rising) {
					dampState = 0;
					x0 = pulse;
				}
				if (!gt) dampState = 1f - .9664f * (1f - dampState);
				for (int k = 0; k < len; k++) {
					ex[k] = lowpass(k == 0 ? x0 : 0f, lg, lh) * accent * .75f;
				}
				damp -= dampState * meta * .25f;
				break;
			}
			}
			rising = false;

			// the resonator's coefficients (Elements' ComputeFilters)
			final boolean ext = exc == EXT;
			final boolean bow = exc == BOW;
			final int bowI = 1 - Math.min(1, Math.abs(exc - BOW));
			final float dampC = Math.max(0f, damp), cap = ext ? widthCents(meta) : 0f;
			// OSC 1 drive: the cap holds the modes wide while the key is down;
			// after it they ring out by Damping (their output weight kept).
			// Choke 0 (Free, 1): no cap, without an if (computeFilters)
			final float free = 1f - (float) Math.ceil(meta);
			final boolean capQ = ext && gt;
			// the coefficients only when something they depend on moved further
			// than can be heard: pitch 0.17 ¢, Brightness and Damping .001 (Q by
			// ≤ 3 % in the top mode, < 1 % in the low ones). Compared exactly,
			// Contour and vibrato recomputed all 32 modes every block (~3 % of a
			// Pi 4B core for 8 voices); the states follow the gain, so a step is smooth
			final int nm = Math.abs(freq - cFreq) <= cFreq * FREQ_TOL && Math.abs(bright - cBright) <= CTL_TOL
					&& Math.abs(dampC - cDamp) <= CTL_TOL && geo == cGeo && cap == cCap && bow == cBow
					&& capQ == cCapQ && free == cFree ? cModes : computeFilters(freq, geo, bright, dampC, cap, capQ, free, bow);
			// Position: ½ + ½ cos(2π·pos·i) by recurrence, once per block
			final float c = 2f * FastCalc.sin2pi(pos + .25f); // 2 cos(2π pos), pos 0..1
			float y0 = .5f, y1 = c * .25f;
			for (int i = 0; i < nm; i++) {
				final float a = y0 + .5f;
				final float yn = c * y0 - y1;
				y1 = y0;
				y0 = yn;
				amp[i] = a;
				wd[i] = (ext ? a * qInv[i] : a) * gain[i];
			}

			// the modes: two-pole band-passes, summed (sample by sample over
			// the modes: mode by mode over the block was ~10 % slower on the Pi 4B).
			// While the exciter is silent (a strike's tail), the modes above
			// the last one still sounding are left out: the high ones die first
			float exPeak = 0f;
			for (int k = 0; k < len; k++) exPeak = Math.max(exPeak, Math.abs(ex[k]));
			// branch-free (a bowed note's first block is silent, and the warm-up
			// never had one: that branch threw the compiled render away, 2026-12-21)
			final int loud = (int) Math.min(1f, Math.max(0f, (exPeak - SILENT_INPUT) * 1e30f)) | bowI;
			final int run = Math.max(Math.min(nm, live), nm * loud);
			final double[] C1 = c1, C2 = c2, Z1 = z1, Z2 = z2, WD = wd;
			double xa = xIn1, xb = xIn2;
			for (int k = 0; k < len; k++) {
				final double x = ex[k] * .125;
				final double dx = x - xb;
				xb = xa;
				xa = x;
				double sum = 0;
				for (int i = 0; i < run; i++) {
					final double z = dx + C1[i] * Z1[i] - C2[i] * Z2[i];
					Z2[i] = Z1[i];
					Z1[i] = z;
					sum += z * WD[i];
				}
				out[k] = (float) sum;
			}
			xIn1 = xa;
			xIn2 = xb;
			if (bow) {
				if (bowDirty) {
					// only each line's part in use (its mask), once per note
					for (int i = 0; i < BOWED; i++) java.util.Arrays.fill(bline, i * BOW_LEN, i * BOW_LEN + bmask[i] + 1, 0f);
					bowDirty = false;
				}
				bowModes(Math.min(BOWED, nm), len);
				// the bow's filters flushed too (subnormals)
				for (int i = 0; i < BOWED; i++) {
					bs1[i] = (bs1[i] + FLUSH) - FLUSH;
					bs2[i] = (bs2[i] + FLUSH) - FLUSH;
				}
			}
			lpS1 = (lpS1 + FLUSH) - FLUSH;
			lpS2 = (lpS2 + FLUSH) - FLUSH;
			tubePole = (tubePole + FLUSH) - FLUSH;

			// subnormals: the states flushed once per block; the last mode still sounding
			int lastLive = 0;
			for (int i = 0; i < run; i++) {
				final double a = (Z1[i] + FLUSH) - FLUSH, bb = (Z2[i] + FLUSH) - FLUSH;
				Z1[i] = a;
				Z2[i] = bb;
				lastLive = (Math.abs(a) + Math.abs(bb)) * gain[i] > SILENT_MODE ? i + 1 : lastLive;
			}
			live = run < nm ? Math.min(live, lastLive) : lastLive;

			// out, governed, ring (OSC 2) or left for OSC 2 (OSC 1)
			float gv = govern;
			final float outGain = OUT_GAIN * TRIM[exc] * (1f + .7f * Math.max(0f, geo - .6f) / .35f);
			for (int k = 0; k < len; k++) {
				final int i = b0 + k;
				gv = Math.min(1f, gv + GOVERN_RECOVER);
				final float raw = out[k] * outGain;
				final float m = Math.abs(raw);
				gv = Math.min(gv, CEILING / Math.max(m, 1e-9f));
				peak = Math.max(peak, m);
				final float y = raw * gv;
				if (second) {
					final float lfoVal = lfo.bufferedValueAt(i);
					final float ring = FastCalc.ensureRange(ringCtl + lfoVal * modAmount * lfoRingAmt + modEnvBuf[i] * ampModAmount, 0, 1);
					outBuf[i] = y * (1 + ring * (am_buffer[i] - 1)) * vol;
				}
				else {
					am_buffer[i] = y;
					outBuf[i] = y * vol;
				}
			}
			govern = gv;
		}

		// a non-finite body starts over (no finite signal reaches this: the govern holds it)
		if (!(peak < 1e30f)) {
			java.util.Arrays.fill(z1, 0);
			java.util.Arrays.fill(z2, 0);
			xIn1 = xIn2 = 0;
			java.util.Arrays.fill(bs1, 0f);
			java.util.Arrays.fill(bs2, 0f);
			java.util.Arrays.fill(bline, 0f);
			java.util.Arrays.fill(tube, 0f);
			lpS1 = lpS2 = tubeZero = tubePole = bowSignal = 0;
			govern = 1;
		}
		if (!(pf < 1 && pf >= 0)) pf = 0;
		geoPrev = geoCtl;
		brightPrev = brightCtl;
		dampPrev = dampCtl;
		posPrev = posCtl;
		timbrePrev = timbreCtl;
		decayEnv = decayNow;
		swellLeft = swellNow;
	}

	/** the exciter's lowpass (Elements' lp_, r = 2), one sample */
	private float lowpass(final float x, final float lg, final float lh) {
		final float lhp = (x - 2f * lpS1 - lg * lpS1 - lpS2) * lh;
		final float lbp = lg * lhp + lpS1;
		lpS1 = lg * lhp + lbp;
		final float llp = lg * lbp + lpS2;
		lpS2 = lg * lbp + llp;
		return llp;
	}

	/** below this the exciter counts as silent, and a mode whose states are below this as died away */
	private static final float SILENT_INPUT = 1e-9f, SILENT_MODE = 1e-6f;
	/** modes 0 … live − 1 may still sound (while the exciter is silent, the others are left out) */
	private int live = MODES;
	/** the bow lines / the tube still hold an older note */
	private boolean bowDirty = true, tubeDirty = true;
	/** how far pitch (relative) and Brightness / Damping may move before the coefficients follow */
	private static final float FREQ_TOL = 1e-4f, CTL_TOL = 1e-3f;
	/** what the coefficients were last worked out for, and how many modes play */
	private float cFreq = Float.NaN, cGeo, cBright, cDamp, cCap, cFree;
	private boolean cBow, cCapQ;
	private int cModes;

	/** each mode's 1/Q (OSC 1 drive: the modes normalized) */
	private final float[] qInv = new float[MODES];

	/**
	 * Elements' ComputeFilters at 48 kHz: the modes' coefficients for a
	 * fundamental of {@code freq} (× the sample rate); returns how many modes
	 * play. {@code capCents} > 0 (OSC 1 drive): the modes weighted by the 1/Q
	 * of that width, and with {@code capQ} (the key down) none narrower;
	 * {@code free} 1 (else 0): no such width, weighted by 1/√Q.
	 */
	private int computeFilters(final float freq, final float geo, final float bright, final float damp,
			final float capCents, final boolean capQ, final float free, final boolean bow) {
		++clock;
		float stiff = stiffness(geo);
		float harmonic = freq;
		float stretch = 1f;
		float q = 500f * SR_SCALE * FastCalc.exp2(LOG2_10 * 3.2f * Math.min(1f, damp));
		float ba = 1f - geo;
		ba *= ba;
		ba *= ba;
		ba *= ba;
		final float b = bright * (1f - .2f * ba);
		float qLoss = b * (2f - b) * .85f + .15f;
		final float qLossRate = geo * (2f - geo) * .1f;
		final float qMax = (capCents > 0 ? 1f / (FastCalc.exp2(capCents / 1200f) - 1f) : Float.MAX_VALUE) + free * 1e30f;
		cFreq = freq;
		cGeo = geo;
		cBright = bright;
		cDamp = damp;
		cCap = capCents;
		cCapQ = capQ;
		cFree = free;
		cBow = bow;
		int nm = 0;
		for (int i = 0; i < MODES; i++) {
			final float pf = harmonic * stretch;
			nm = pf < MODE_LIMIT ? i + 1 : nm;
			{ // every mode, each time (Elements refreshes the upper ones every second block; with the cache that left half of them stale)
				final float f = Math.min(pf, MODE_LIMIT);
				final float gg = tanFast(f);
				final float qFree = 1f + f * q, qCapped = Math.min(qFree, qMax);
				final float r = 1f / (capQ ? qCapped : qFree);
				final double g = gg, h = 1 / (1 + r * g + g * g), nb0 = Math.max(g * h, 1e-12);
				// b0 changes: the states (scaled by 1 / b0) follow, so the output
				// doesn't jump (gain starts at 1: a test for "none yet" was a branch
				// an oscillator takes on its first note only, live after the warm-up)
				final double keep = gain[i] / nb0;
				z1[i] *= keep;
				z2[i] *= keep;
				gain[i] = nb0;
				c1[i] = 2 * (1 - g * g) * h;
				c2[i] = (1 - g * r + g * g) * h;
				// the output weight under OSC 1: the capped Q's, held or not; Free: by the root
				qInv[i] = 1f / (qCapped + free * ((float) Math.sqrt(FREE_Q * qCapped) - qCapped));
				if (bow && i < BOWED) {
					final int period = Math.max(1, Math.min((int) (1f / f), BOW_LEN - 1));
					bdelay[i] = period;
					bmask[i] = Math.min(BOW_MASK, Integer.highestOneBit(period) * 2 - 1);
					final float r2 = 1f / (1f + f * 1500f * SR_SCALE);
					final float h2 = 1f / (1f + r2 * gg + gg * gg);
					bg2[i] = 2f * gg;
					brg[i] = r2 + gg;
					bgh[i] = gg * h2;
					br[i] = r2;
				}
			}
			stretch += stiff;
			stiff *= stiff < 0 ? .93f : .98f;
			qLoss += qLossRate * (1f - qLoss);
			harmonic += freq;
			q *= qLoss;
		}
		return cModes = nm;
	}

	/** Bow: the banded waveguides, added into out[] (Elements' bowed modes) */
	private void bowModes(final int nb, final int len) {
		final float[] line = bline;
		for (int k = 0; k < len; k++) {
			float input = ex[k] * .125f + bowSignal;
			float bs = 0f, sum = 0f;
			final int rd = bw;
			for (int i = 0; i < nb; i++) {
				final int base = i * BOW_LEN;
				final int m = bmask[i];
				float s = .99f * line[base + ((rd + bdelay[i]) & m)];
				bs += s;
				final float x = input + s, a = bs1[i], bb = bs2[i];
				final float tt = (x - brg[i] * a - bb) * bgh[i];
				final float bp = tt + a;
				bs1[i] = tt + bp;
				bs2[i] = bb + bg2[i] * bp;
				s = bp * br[i];
				line[base + (rd & m)] = s;
				sum += s * amp[i] * 8f;
			}
			bw = (rd - 1) & BOW_MASK;
			bowSignal = bowTable(bs, bowStrength[k]);
			out[k] += sum;
		}
	}
}
