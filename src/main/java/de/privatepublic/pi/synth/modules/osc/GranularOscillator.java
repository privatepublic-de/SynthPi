package de.privatepublic.pi.synth.modules.osc;

import java.util.SplittableRandom;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.sample.Sample;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.util.FastCalc;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * The Granular engine: short windowed grains read from a sample
 * ({@link Sample}, the oscillator's in {@link SampleLibrary}), pitched by the
 * note.
 * <p>
 * Density starts grains at a steady rate, each at Position plus the
 * playhead plus a random Spray offset; the playhead moves through the sample
 * at Movement × real time from note-on (the sample is read as a loop). A
 * grain lasts Width and plays at the note's pitch over Root (Key off: at the
 * sample's own pitch, the pitch modulation still applies), read with 4-point
 * interpolation from the sample's octave level that keeps it free of
 * aliasing. With Key on, a grain's start moves by under half a root period
 * so the sample's root pitch enters in phase with the note's cycle: grains
 * of a pitched sample add up instead of beating, and the note keeps its
 * pitch (pitch-synchronous, as PSOLA). At most {@link #GRAINS} sound at once: where Width × Density
 * asks for more, grains get shorter, so the oldest has always ended when a
 * new one needs its place (no cut grain, no click). The sum is scaled by
 * overlap^−¾ so Density doesn't change the level much.
 * <p>
 * Matrix: the Wave n column moves Position, the PW n column Width, read when
 * a grain starts. As OSC 1 it marks cycles at the note's pitch, so OSC 2's
 * Sync has something to follow; as OSC 2, Sync is hard sync: at each of
 * OSC 1's cycles every grain reads from its start again while its window
 * runs on.
 * <p>
 * Samples come at about one loudness (sample.Loudness). Even levels the
 * grains within one: each is raised by how much quieter its stretch of the
 * sample is than the loudest, so the tail of a struck sample plays as loud
 * as its attack.
 * <p>
 * A sample swap never cuts a grain: each keeps reading the sample it started
 * in.
 * <p>
 * Audio thread: allocation-free, no locks; one volatile read per buffer.
 */
public class GranularOscillator extends OscillatorBase implements IPitchBendReceiver {

	/** Grains that sound at once per oscillator. */
	public static final int GRAINS = 8;

	public static final float WIDTH_MIN_MS = 5, WIDTH_MAX_MS = 500;
	/** Grain length: 5 ms to 500 ms, exponential. */
	public static float widthMs(final float v) {
		return WIDTH_MIN_MS * (float) Math.pow(WIDTH_MAX_MS / WIDTH_MIN_MS, clamp01(v));
	}

	/** The longest grain that plays whole at Density v, in ms: GRAINS of them
	 * sound at once (render's lenMax, a sample short of it); a longer one is
	 * cut by the grain that takes its slot. */
	public static float longestMs(final float densityV) {
		return GRAINS * 1000f / densityHz(densityV);
	}

	/** The Width fader value from which grains are cut before their window
	 * ends (above it Width stretches the window, the cut stays: choppier);
	 * 1 or more: never. The UI marks it. */
	public static float widthStop(final float densityV) {
		return (float) (Math.log(longestMs(densityV) / WIDTH_MIN_MS) / Math.log(WIDTH_MAX_MS / WIDTH_MIN_MS));
	}

	public static final float DENSITY_MIN_HZ = 1, DENSITY_MAX_HZ = 200;
	/** Grains started per second: 1 to 200, exponential. */
	public static float densityHz(final float v) {
		return DENSITY_MIN_HZ * (float) Math.pow(DENSITY_MAX_HZ / DENSITY_MIN_HZ, clamp01(v));
	}

	public static final float MOVE_MAX = 4;
	/** Playhead speed in times real time: ±4, squared from the centre so
	 * slow speeds get room; 0 (freeze) at the centre, ×1 at ¾. */
	public static float movement(final float v) {
		final float c = 2 * clamp01(v) - 1;
		return Math.signum(c) * c * c * MOVE_MAX;
	}

	public static final float SPRAY_MAX_MS = 1000;
	/** Random offset of a grain's start, up to ± this many ms: 0 to 1 s, squared. */
	public static float sprayMs(final float v) {
		final float x = clamp01(v);
		return x * x * SPRAY_MAX_MS;
	}

	public static final int ROOT_LOW = 12, ROOT_HIGH = 108;
	/** Root key (MIDI note), 12 (C0) to 108 (C8) in semitone steps. */
	public static int rootNote(final float v) {
		return ROOT_LOW + Math.round(clamp01(v) * (ROOT_HIGH - ROOT_LOW));
	}

	/** The Root fader's value for a MIDI note. */
	public static float rootValue(final int note) {
		final int n = Math.max(ROOT_LOW, Math.min(ROOT_HIGH, note));
		return (n - ROOT_LOW) / (float) (ROOT_HIGH - ROOT_LOW);
	}

	/** Default root: C3. */
	public static final int ROOT_DEFAULT = 48;

	/** The Window fader's shapes, its steps in order (layout.js: steps 4): Hann,
	 * triangle, trapezoid, near-square; short, the Pi's fader caps are narrow. */
	public static final String[] WINDOW_NAMES = { "Hann", "Tri", "Trapezoid", "Square" };

	/** The shape a Window value selects: the nearest step. */
	public static int windowIndex(final float v) {
		return Math.round(clamp01(v) * (WINDOW_NAMES.length - 1));
	}

	public static String windowName(final float v) {
		return WINDOW_NAMES[windowIndex(v)];
	}

	private static final String[] NOTES = { "C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B" };

	/** A MIDI note as the UI names it: 60 is C4. */
	public static String noteName(final int note) {
		return NOTES[Math.floorMod(note, 12)] + (Math.floorDiv(note, 12) - 1);
	}

	// ---- windows: one table per shape (a stepped fader: no blends between them)

	static final int WIN_SIZE = 1024;
	/** [shape][WIN_SIZE + 2]: one guard point for the linear read at the end. */
	static final float[][] WINDOWS = new float[WINDOW_NAMES.length][];
	/** [shape][i]: the window's mean square over its first i of WIN_SIZE points
	 * (a grain cut there by the one that takes its slot) */
	private static final float[][] PREFIX_MS = new float[WINDOW_NAMES.length][];
	/** [shape]: its mean, what grains in step add up to per grain (LiveGrains' feedback) */
	static final float[] WINDOW_MEAN = new float[WINDOW_NAMES.length];
	static {
		for (int a = 0; a < WINDOWS.length; a++) {
			final float[] w = new float[WIN_SIZE + 2];
			double sq = 0;
			for (int i = 0; i <= WIN_SIZE; i++) {
				w[i] = (float) shape(a, i / (double) WIN_SIZE);
				sq += w[i] * w[i];
			}
			// every shape as loud as the Hann (mean square 3/8): Window
			// changes the sound, not the level
			final float g = (float) Math.sqrt(.375 / (sq / (WIN_SIZE + 1)));
			for (int i = 0; i <= WIN_SIZE; i++) w[i] *= g;
			w[WIN_SIZE + 1] = 0;
			WINDOWS[a] = w;
			final float[] pm = new float[WIN_SIZE + 1];
			double acc = 0;
			for (int i = 1; i <= WIN_SIZE; i++) {
				acc += w[i - 1] * w[i - 1];
				pm[i] = (float) (acc / i);
			}
			pm[0] = pm[1];
			PREFIX_MS[a] = pm;
			double sum = 0;
			for (int i = 0; i < WIN_SIZE; i++) sum += w[i];
			WINDOW_MEAN[a] = (float) (sum / WIN_SIZE);
		}
	}

	/** Hann, triangle, trapezoid (25 % ramps), near-square (3 % raised-cosine ramps). */
	private static double shape(final int a, final double x) {
		final double e = Math.min(x, 1 - x); // distance from the nearer end, 0..½
		switch (a) {
		case 0: return .5 - .5 * Math.cos(2 * Math.PI * x);
		case 1: return 2 * e;
		case 2: return Math.min(1, e / .25);
		default: return e >= .03 ? 1 : .5 - .5 * Math.cos(Math.PI * e / .03);
		}
	}

	/** Level of the grain sum at overlap 1 (a sample is normalised to peak 1, then raised to the bundled Voice's loudness). */
	private static final float GAIN = 2.5f;
	/** The sum is scaled by overlap^−OVERLAP_LAW: ½ would keep grains that
	 * read at random phases level, 1 grains that read in step (the key at
	 * Root, Movement ×1); between them, either moves less than 2 dB from
	 * overlap 1.5 to 7. */
	private static final double OVERLAP_LAW = .75;
	/** Octave levels: the one whose step is at most this (a little aliasing in the transition band, more top). */
	static final float LEVEL_STEP_MAX = 1.19f;
	/** A grain's step is capped: wraps at the end take one subtraction, and nothing reads far apart. */
	private static final float INC_MAX = 4f;
	/** A grain longer than GRAINS grains' spacing is cut by the grain that takes
	 * its slot: it fades out over this many samples (3 ms) before that. */
	static final float STEAL_FADE = 144f, INV_STEAL_FADE = 1f / STEAL_FADE;
	/** The most make-up gain for grains cut early in their window (+30 dB). The
	 * faders' ranges cut a window at 8 % at the earliest (40 ms of 500), where
	 * a Hann needs ×22: the sound is then the window's rising edge, cut. */
	private static final float STEAL_MAKEUP_MAX = 32f;

	/** Position with OSC 1 as the source, in ms ({@link LiveGrains}) */
	public static float livePositionMs(final float v) {
		return LiveGrains.positionFrames(v) * 1000f / P.SAMPLE_RATE_HZ;
	}
	/** whether the grains follow OSC 1's signal at that speed */
	public static boolean follows(final float move) {
		return move >= LiveGrains.FOLLOW;
	}

	/** The grain sum's level (as {@link #render}): by the overlap, louder for grains cut early in their window. */
	static float gain(final float len, final float lenMax, final float overlap, final int winIx) {
		final float[] prefix = PREFIX_MS[winIx];
		final float cut = Math.min(1f, lenMax / len);
		return GAIN * Math.min((float) Math.sqrt(prefix[WIN_SIZE] / prefix[(int) (WIN_SIZE * cut)]), STEAL_MAKEUP_MAX)
				/ (float) Math.pow(overlap, OVERLAP_LAW);
	}

	/** Grains from OSC 1's signal instead of the sample (OSC 2 only, else null). */
	final LiveGrains live;
	/** OSC 1's signal is recorded at this gain (the Exciter's trim taken back), set by the voice. */
	public float extGain = 1f;
	/** the source that plays, and its fade when it is switched under a note (0..1) */
	private int source = 0; // 0 the sample, 1 OSC 1
	private float sourceFade = 1f;
	private static final float SOURCE_FADE = 1f / 256f;
	private float[] positionBuf;

	private final LFO lfo;
	private final LFO lfo2;
	private final int osc;

	// the parameters and matrix depths of this oscillator
	private final int positionIx, widthIx, windowIx, densityIx, movementIx, sprayIx, rootIx, keyIx, onceIx, evenIx;

	// the grains: parallel arrays, preallocated
	private final boolean[] gOn = new boolean[GRAINS];
	private final float[][] gData = new float[GRAINS][];
	private final float[][] gWin = new float[GRAINS][];
	private final int[] gLen = new int[GRAINS];
	private final int[] gIdx = new int[GRAINS];
	private final float[] gFrac = new float[GRAINS];
	private final float[] gScale = new float[GRAINS];
	private final float[] gPh = new float[GRAINS];
	private final float[] gPhInc = new float[GRAINS];
	/** Even's gain, 1 with it off */
	private final float[] gAmp = new float[GRAINS];
	/** samples until the grain that takes this slot starts: the grain fades out before it */
	private final float[] gLeft = new float[GRAINS];
	/** Where OSC 2's sync sends a grain's read back to: its start, at the phase of a cycle's start. */
	private final float[] gRestart = new float[GRAINS];
	// a grain to start in this buffer, per slot (gStartAt: its sample, -1 none)
	private final int[] gStartAt = new int[GRAINS];
	private final float[][] nData = new float[GRAINS][];
	private final float[][] nWin = new float[GRAINS][];
	private final int[] nLen = new int[GRAINS];
	private final int[] nIdx = new int[GRAINS];
	private final float[] nFrac = new float[GRAINS];
	private final float[] nScale = new float[GRAINS];
	private final float[] nPhInc = new float[GRAINS];
	private final float[] nAmp = new float[GRAINS];
	private final float[] nLeft = new float[GRAINS];
	private final float[] nRestart = new float[GRAINS];
	// per buffer: each sample's read step, the grain sum, the sum after a sync
	private final float[] rateBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] accBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] afterBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private int next = 0;

	private float head = 0;       // playhead, share of the sample
	/** where grains start now (Position, its matrix column, the playhead), share
	 * of the sample, for the picture: written per buffer, read by {@link #view} */
	private volatile float viewStart = -1;
	private float spawnWait = 0;  // samples to the next grain
	private float vph = 0;        // the cycle marks for OSC 2's sync
	private float gainPrev = 0;
	private boolean fresh = true;
	private int rnd;


	public GranularOscillator(boolean primaryOrSecondary, LFO lfo, LFO lfo2) {
		super(primaryOrSecondary);
		this.lfo = lfo;
		this.lfo2 = lfo2;
		final boolean one = primaryOrSecondary;
		osc = one ? 1 : 2;
		positionIx = one ? P.GRAN1_POSITION : P.GRAN2_POSITION;
		widthIx = one ? P.GRAN1_WIDTH : P.GRAN2_WIDTH;
		windowIx = one ? P.GRAN1_WINDOW : P.GRAN2_WINDOW;
		densityIx = one ? P.GRAN1_DENSITY : P.GRAN2_DENSITY;
		movementIx = one ? P.GRAN1_MOVEMENT : P.GRAN2_MOVEMENT;
		sprayIx = one ? P.GRAN1_SPRAY : P.GRAN2_SPRAY;
		rootIx = one ? P.GRAN1_ROOT : P.GRAN2_ROOT;
		keyIx = one ? P.GRAN1_KEY : P.GRAN2_KEY;
		onceIx = one ? P.GRAN1_ONCE : P.GRAN2_ONCE;
		evenIx = one ? P.GRAN1_EVEN : P.GRAN2_EVEN;
		final SplittableRandom seed = Seeds.splittableApart(); // the other engines keep their seeds
		rnd = seed.nextInt() | 1;
		live = one ? null : new LiveGrains(rnd ^ 0x5bd1e995);
		positionBuf = one ? null : new float[P.SAMPLE_BUFFER_SIZE];
		MidiHandler.registerReceiver(this);
	}

	/** A new note on a silent voice: no grains, the playhead at Position, the first grain at once. */
	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		viewStart = -1;
		// gOn only: trigger may come from another thread than render (a
		// legato during an engine switch), which must never find a null sample
		for (int g = 0; g < GRAINS; g++) gOn[g] = false;
		head = 0;
		// unison: the first grain up to a cycle later, so the voices' grains don't add up
		spawnWait = startPhase * P.SAMPLE_RATE_HZ / Math.max(effectiveFrequency, 20f);
		vph = 0;
		fresh = true;
		syncCorrection = 0;
		syncCorrectionStep = 0;
		syncFadeRemaining = 0;
	}

	/** A legato note (mono, a key still held): the new pitch only; grains and playhead run on. */
	public void legato(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	/** Buffer-rate render for OSC 1: fills am_buffer and the sync flags for OSC 2. */
	public void processBuffer1st(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		render(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
	}

	/** Buffer-rate render for OSC 2: reads am_buffer and the sync flags OSC 1 left. */
	public void processBuffer2nd(final int nframes, final float vol, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		// a new note takes the source as it is; under a held one the old source
		// fades out first. No branch on the switch: it is rare in play, and
		// this runs for every sample patch too.
		final int want = (int) Math.ceil(clamp01(P.VAL[P.GRAN2_SOURCE]));
		if (fresh) {
			sourceFade = Math.max(sourceFade, Math.abs(want - source)); // after a switch it is fading in
			source = want;
		}
		if (source == 1) renderLive(nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
		else render(0, nframes, vol, syncOnFrameBuffer, am_buffer, modEnvBuf, outBuf);
		final int other = Math.abs(want - source);
		final float step = SOURCE_FADE * (1 - 2 * other);
		float f = sourceFade;
		for (int i = 0; i < nframes; i++) {
			f = clamp01(f + step);
			outBuf[i] *= f;
		}
		sourceFade = f;
		final int flip = other * (1 - (int) Math.ceil(f)); // faded out: the other one starts afresh
		source += flip * (want - source);
		fresh |= YES[flip];
		spawnWait *= 1 - flip;
		for (int g = 0; g < GRAINS; g++) gOn[g] &= YES[1 - flip];
	}
	/** a boolean from 0 or 1 without a comparison */
	private static final boolean[] YES = { false, true };

	/** The grains read OSC 1's signal ({@link LiveGrains}): the controls as
	 * {@link #render} reads them, but the pitch: key, bend, glide and vibrato
	 * are in the recording, only OSC 2's Tune and slots on Pitch 2 transpose it. Sync rests. */
	private void renderLive(final int n, final float vol, final boolean[] sync, final float[] am, final float[] modEnvBuf, final float[] outBuf) {
		final float sr = P.SAMPLE_RATE_HZ;
		final float[] d = dep;
		final float mod1 = lfo.amount1, mod2 = lfo.amount2, lfo2Val = lfo2.bufferedValueAt(0), tm = lfo.turing;
		final float pressure = src[ModMatrix.C_PRESS], wh = P.VAL[P.MOD_WHEEL];
		if (fresh) {
			live.begin(spawnWait);
			fresh = false;
		}
		// Position per sample, the rest once per chunk
		final int rPos = row(ModMatrix.O_GRAN_POSITION);
		final float posLfo = d[rPos + ModMatrix.C_LFO1] * mod1, posEnv1 = d[rPos + ModMatrix.C_ENV1];
		final float posCtl = chunkSum(P.VAL[positionIx], rPos, lfo2Val, mod2, tm, env2Val, pressure, keyNorm, noteVelocity, wh);
		final float[] p = positionBuf;
		for (int i = 0; i < n; i++) p[i] = clamp01(posCtl + lfo.bufferedValueAt(i) * posLfo + modEnvBuf[i] * posEnv1);
		final float width = widthMs(ModMatrix.sum01(P.VAL[widthIx], d, row(ModMatrix.O_GRAN_WIDTH), src)) * sr * .001f;
		final float interval = sr / densityHz(ModMatrix.sum01(P.VAL[densityIx], d, row(ModMatrix.O_GRAN_DENSITY), src));
		final float move = movement(ModMatrix.sum01(P.VAL[movementIx], d, row(ModMatrix.O_GRAN_MOVEMENT), src));
		final float spray = sprayMs(ModMatrix.sum01(P.VAL[sprayIx], d, row(ModMatrix.O_GRAN_SPRAY), src)) * sr * .001f;
		final float rate = FastCalc.exp2(P.detuneCents(true))
				* FastCalc.exp2Pitch(P.PITCH_OCTAVES * ModMatrix.sum(0f, d, row(ModMatrix.O_GRAN_PITCH), src));
		final float[] sum = live.render(n, am, extGain, sync, syncFrac, p, rate, width, interval, windowIndex(P.VAL[windowIx]), move, spray,
				LiveGrains.FEEDBACK_MAX * ModMatrix.sum01(P.VAL[P.GRAN2_FEEDBACK], d, row(ModMatrix.O_GRAN_FEEDBACK), src),
				ModMatrix.sum01(P.VAL[P.GRAN2_REVERSE], d, row(ModMatrix.O_GRAN_REVERSE), src), P.IS[onceIx]);
		viewStart = live.viewStart;
		// ring, as the sample's
		final int rr = ModMatrix.R_RING * ModMatrix.W;
		final float ringEnv1 = d[rr + ModMatrix.C_ENV1], ringLfo = d[rr + ModMatrix.C_LFO1] * mod1;
		final float ringCtl = chunkSum(P.VAL[P.OSC2_AM], rr, lfo2Val, mod2, tm, env2Val, pressure, keyNorm, noteVelocity, wh);
		for (int i = 0; i < n; i++) {
			final float ring = clamp01(ringCtl + lfo.bufferedValueAt(i) * ringLfo + modEnvBuf[i] * ringEnv1);
			outBuf[i] = sum[i] * (1 + ring * (am[i] - 1)) * vol;
		}
		// the pitch the voice reads (a glide from here to the next note)
		effectiveFrequency = glideStep(effectiveFrequency, targetFrequency, glideStepSize * n);
	}

	private static float clamp01(final float v) {
		return v > 0 ? (v < 1 ? v : 1) : 0; // NaN → 0
	}

	private void render(final int from, final int to, final float vol, final boolean[] syncOnFrameBuffer,
			final float[] am_buffer, final float[] modEnvBuf, final float[] outBuf) {
		final boolean second = isSecond;
		final int n = to - from;
		final float sr = P.SAMPLE_RATE_HZ;
		final float invSr = 1f / sr;
		final Sample s = SampleLibrary.current(osc);

		// pitch, as the other engines (OSC 2: plus its own Pitch 2 column)
		final float modAmount = lfo.amount1;
		final float mod2Amount = lfo.amount2;
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = lfo.turing;
		final float env2v = env2Val;
		final float pressure = src[ModMatrix.C_PRESS];
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		// Pitch, exponential (P.PITCH_OCTAVES at full depth): LFO 1 and Env 1 per sample, the rest per chunk
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final int rpt = pitchRow();
		final float pitchLfoDepth = dep[rpt + ModMatrix.C_LFO1] * modAmount;
		final float pitchEnv1Depth = dep[rpt + ModMatrix.C_ENV1];
		final float pitchChunk = chunkSum(0f, rpt, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh);

		// ring mod (OSC 2): 0 plain, 1 OSC 1 × OSC 2, AM between
		final float osc2AmBase = second ? P.VAL[P.OSC2_AM] : 0;
		final float[] d = dep;
		final int rr = ModMatrix.R_RING * ModMatrix.W;
		final float ampModAmount = second ? d[rr + ModMatrix.C_ENV1] : 0;
		final float lfoRingAmt = second ? d[rr + ModMatrix.C_LFO1] : 0;
		final float ringCtl = second ? chunkSum(osc2AmBase, rr, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh) : 0;
		final boolean syncIs = second && P.IS[P.OSC2_SYNC];

		// Position and Width: the fader plus its matrix column, read when a
		// grain starts (LFO 1 and Env 1 at that sample, the rest per buffer)
		final int rPos = row(ModMatrix.O_GRAN_POSITION), rWid = row(ModMatrix.O_GRAN_WIDTH);
		final float posLfo = d[rPos + ModMatrix.C_LFO1] * modAmount;
		final float posEnv1 = d[rPos + ModMatrix.C_ENV1];
		final float posCtl = chunkSum(P.VAL[positionIx], rPos, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh);
		final float widLfo = d[rWid + ModMatrix.C_LFO1] * modAmount;
		final float widEnv1 = d[rWid + ModMatrix.C_ENV1];
		final float widCtl = chunkSum(P.VAL[widthIx], rWid, lfo2Val, mod2Amount, tmv, env2v, pressure, kn, nv, wh);

		// grains per second, the longest grain that keeps GRAINS enough, the level
		final float interval = sr / densityHz(ModMatrix.sum01(P.VAL[densityIx], dep, row(ModMatrix.O_GRAN_DENSITY), src));
		// a grain lives until its slot comes round again: longer ones are cut
		// there (Width past the UI's stop), louder by what their cut window lost
		final float lenMax = GRAINS * interval - 1;
		final float lenFull = widthMs(clamp01(widCtl)) * sr * .001f;
		final float lenPlain = Math.min(lenFull, lenMax);
		final float overlap = lenPlain / interval;
		final int winIx = windowIndex(P.VAL[windowIx]);
		final float[] prefix = PREFIX_MS[winIx];
		final float makeup = lenFull > lenMax
				? Math.min((float) Math.sqrt(prefix[WIN_SIZE] / prefix[(int) (WIN_SIZE * lenMax / lenFull)]), STEAL_MAKEUP_MAX) : 1;
		final float gain = GAIN * makeup / (float) Math.pow(overlap > 1 ? overlap : 1, OVERLAP_LAW);
		if (fresh) {
			gainPrev = gain;
			fresh = false;
		}
		float gainRamp = gainPrev;
		final float gainStep = (gain - gainPrev) / n;
		final float[] win = WINDOWS[winIx];
		final float sprayShare = s != null ? sprayMs(ModMatrix.sum01(P.VAL[sprayIx], dep, row(ModMatrix.O_GRAN_SPRAY), src)) * .002f / s.seconds : 0; // ± → ×2, of the sample
		final boolean keyTrack = P.IS[keyIx];
		// Once: the playhead stops at the sample's end (backwards: its start), no grain reads past it
		final boolean once = P.IS[onceIx];
		// Even: a grain's level is taken over what it reads, with Once not past the end
		final float even = clamp01(P.VAL[evenIx]);
		final double evenEnd = once ? 1 : Double.MAX_VALUE;
		final float invFrames = s != null ? 1f / s.length[0] : 0;
		final float rootHz = P.MIDI_NOTE_FREQUENCY_HZ[rootNote(P.VAL[rootIx])];
		// the pitch a key gives, over the pitch the sample plays at as it is
		final float invBase = keyTrack ? 1f / rootHz : (frequency > 0 ? 1f / frequency : 0);
		final float headStep = s != null ? movement(ModMatrix.sum01(P.VAL[movementIx], dep, row(ModMatrix.O_GRAN_MOVEMENT), src)) / (sr * s.seconds) : 0;
		// the sample's length in root periods (Key on: grains align to them)
		final float periods = s != null ? s.seconds * rootHz : 1;
		final float invPeriods = 1f / periods;

		float effFreq = effectiveFrequency;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		float hd = head, wait = spawnWait, cyc = vph;
		boolean spawn = false;
		int seed = rnd;
		final boolean[] on = gOn;
		final float[][] data = gData;
		final float[][] wins = gWin;
		final int[] len = gLen, idx = gIdx;
		final float[] frac = gFrac, scale = gScale, ph = gPh, phInc = gPhInc, restart = gRestart;
		// a root period in level-0 samples
		final float rootPeriod = sr / rootHz;

		// pass 1, per sample: pitch, the note's cycle, where grains start.
		// A slot starts at most one grain per buffer: a slot comes round
		// every GRAINS grains, at least 8 × 240 samples apart.
		final float[] rates = rateBuf;
		final int[] startAt = gStartAt;
		final boolean[] sync = syncOnFrameBuffer;
		final boolean syncHere = syncIs;
		for (int g = 0; g < GRAINS; g++) startAt[g] = -1;
		for (int i = from; i < to; i++) {
			effFreq = glideStep(effFreq, targetFreq, glide); // without an if (OscillatorBase.glideStep)
			final float lfoVal = lfo.bufferedValueAt(i);
			final float modEnvVal = modEnvBuf[i];
			final float pitchMod = FastCalc.exp2Pitch(P.PITCH_OCTAVES * (lfoVal * pitchLfoDepth + modEnvVal * pitchEnv1Depth + pitchChunk));
			final float freq = effFreq * pitchBend * pitchMod;
			// the note's cycle: grain alignment, and OSC 1's marks for OSC 2's sync
			cyc += freq * invSr;
			final boolean wrapped = cyc >= 1;
			if (wrapped) cyc -= (int) cyc;
			if (!second) {
				sync[i] = wrapped;
				// read at marks only, where the step is above 0
				syncFrac[i] = cyc / Math.max(1e-9f, freq * invSr);
			}
			final float rateRaw = freq * invBase; // level-0 samples per output sample
			final float rate = rateRaw > 0 ? rateRaw : 0;
			rates[i] = rate;

			// a new grain
			wait -= 1;
			if (wait <= 0) {
				wait += interval;
				if (wait <= 0) wait = interval; // Density jumped up
				if (s != null) spawn = true;
			}
			grain: if (spawn) {
				spawn = false;
				final int g = next;
				next = (g + 1) & (GRAINS - 1);
				// where: Position + playhead + spray, wrapped into the sample
				seed ^= seed << 13;
				seed ^= seed >>> 17;
				seed ^= seed << 5;
				final float r = (seed >>> 8) * (1f / (1 << 24)) - .5f; // −½..½
				float at = posCtl + lfoVal * posLfo + modEnvVal * posEnv1 + hd + r * sprayShare;
				if (once && !(at >= 0 && at < 1)) break grain; // played through: no new grains
				at -= (float) Math.floor(at);
				if (!(at >= 0 && at < 1)) at = 0; // NaN
				if (keyTrack) {
					// in step with the note: moved by under half a root period so
					// the sample's root pitch enters at the phase the note's cycle
					// has now. Grains of a pitched sample then add up instead of
					// beating (pitch-synchronous, as PSOLA)
					final float rel = at * periods - cyc;
					at += (Math.round(rel) - rel) * invPeriods;
					at -= (float) Math.floor(at);
				}
				// the octave level that keeps it clean
				int k = 0;
				float sc = 1;
				while (k < Sample.LEVELS - 1 && rate * sc > LEVEL_STEP_MAX) {
					k++;
					sc *= .5f;
				}
				final int lk = s.length[k];
				final float pos = at * lk;
				int pi = (int) pos;
				if (pi >= lk) pi = lk - 1;
				final float glen = widthMs(clamp01(widCtl + lfoVal * widLfo + modEnvVal * widEnv1)) * sr * .001f;
				startAt[g] = i;
				nData[g] = s.level[k];
				nWin[g] = win;
				nLen[g] = lk;
				nIdx[g] = pi;
				nFrac[g] = pos - pi;
				nScale[g] = sc;
				nPhInc[g] = WIN_SIZE / (glen > 16 ? glen : 16);
				nAmp[g] = s.loudness.evenGain(at, Math.min(evenEnd, at + Math.min(glen, lenMax) * Math.min(rate, INC_MAX / sc) * invFrames), even);
				nLeft[g] = lenMax; // until its slot's next grain (at this Density)
				// sync: back to the start, less the cycle gone by (Key on aligned it to cyc)
				float rp = keyTrack ? pos - cyc * rootPeriod * sc : pos;
				rp -= (float) Math.floor(rp / lk) * lk;
				nRestart[g] = rp >= 0 && rp < lk ? rp : 0;
			}
			if (syncHere && sync[i]) cyc = 0; // the cycle starts over with OSC 1's
		}

		// pass 2, grain by grain over the buffer (its state stays in registers):
		// the sum before OSC 2's sync, and at a sync the sum after it
		final float[] acc = accBuf, aft = afterBuf;
		for (int i = from; i < to; i++) { acc[i] = 0; aft[i] = 0; }
		for (int g = 0; g < GRAINS; g++) {
			final int at = startAt[g];
			if (on[g]) {
				// the grain playing, until it ends (or a new one takes its place)
				playGrain(g, from, at >= 0 ? at : to, rates, sync, syncHere, once, acc, aft);
			}
			if (at >= 0) {
				on[g] = true;
				data[g] = nData[g];
				wins[g] = nWin[g];
				len[g] = nLen[g];
				idx[g] = nIdx[g];
				frac[g] = nFrac[g];
				scale[g] = nScale[g];
				ph[g] = 0;
				phInc[g] = nPhInc[g];
				gAmp[g] = nAmp[g];
				gLeft[g] = nLeft[g];
				restart[g] = nRestart[g];
				nData[g] = null; // no hold on a sample swapped out
				playGrain(g, at, to, rates, sync, syncHere, once, acc, aft);
			}
		}

		// pass 3: level, ring, sync's fade, out
		for (int i = from; i < to; i++) {
			float val = acc[i] * gainRamp;
			gainRamp += gainStep;
			if (second) {
				final float lfoVal = lfo.bufferedValueAt(i);
				if (syncHere && sync[i]) {
					// hard sync: with OSC 1's cycle every grain reads from its
					// start again (its window runs on); fade the jump
					final float after = aft[i] * gainRamp;
					syncCorrection += val - after;
					syncFadeRemaining = SYNC_FADE_SAMPLES;
					syncCorrectionStep = syncCorrection / SYNC_FADE_SAMPLES;
					val = after;
				}
				final float ring = clamp01(ringCtl + lfoVal * modAmount * lfoRingAmt + modEnvBuf[i] * ampModAmount);
				outBuf[i] = (val + applySyncCorrection()) * (1 + ring * (am_buffer[i] - 1)) * vol;
			}
			else {
				am_buffer[i] = val;
				outBuf[i] = val * vol;
			}
		}

		hd += headStep * n;
		if (once) {
			// not wrapped: past either end the grains stop (kept in range, NaN too)
			if (!(hd > -2 && hd < 2)) hd = hd > 0 ? 2 : -2;
		}
		else {
			hd -= (float) Math.floor(hd);
			if (!(hd >= 0 && hd < 1)) hd = 0; // NaN
		}
		if (s != null) {
			final float vs = posCtl + hd;
			viewStart = once ? (vs >= 0 && vs < 1 ? vs : -1) : vs - (float) Math.floor(vs);
		}
		if (!(cyc >= 0 && cyc < 1)) cyc = 0;
		head = hd;
		spawnWait = wait;
		vph = cyc;
		rnd = seed;
		gainPrev = gain;
		effectiveFrequency = effFreq;
	}

	/**
	 * The picture's live marks (ModView, the view timer: not the audio
	 * thread, reads what the last buffer left): "start|pos:phase,…", where
	 * grains start and each sounding grain's place in the sample and how far
	 * through its window it is (0..1), shares of the sample; "" before a
	 * buffer has played.
	 */
	/** Where grains start now, share of the sample, −1 before a buffer has played (ModView.heads). */
	public float viewStart() {
		return viewStart;
	}

	public void view(final StringBuilder b) {
		final float vs = viewStart;
		if (vs < 0) return;
		b.append(Math.round(vs * 1000) / 1000f).append('|');
		if (source == 1) {
			live.view(b);
			return;
		}
		boolean first = true;
		for (int g = 0; g < GRAINS; g++) {
			final int len = gLen[g];
			if (!gOn[g] || len <= 0) continue;
			final float at = (gIdx[g] + gFrac[g]) / len, ph = gPh[g] / WIN_SIZE;
			if (!(at >= 0 && at <= 1 && ph >= 0 && ph <= 1)) continue; // mid-update
			if (!first) b.append(',');
			first = false;
			b.append(Math.round(at * 1000) / 1000f).append(':').append(Math.round(ph * 20) / 20f);
		}
	}

	/**
	 * Grain g from sample {@code a} to {@code b} (or until its window ends):
	 * adds it to {@code acc}; at OSC 2's sync it reads from its restart and
	 * adds that to {@code aft}. Its state stays in locals for the run.
	 */
	private void playGrain(final int g, final int a, final int b, final float[] rates, final boolean[] sync,
			final boolean syncHere, final boolean once, final float[] acc, final float[] aft) {
		final float[] d = gData[g];
		final float[] w = gWin[g];
		final int len = gLen[g];
		final float amp = gAmp[g];
		final float sc = gScale[g], phInc = gPhInc[g], rp = gRestart[g];
		int j = gIdx[g];
		float t = gFrac[g], p = gPh[g], left = gLeft[g];
		for (int i = a; i < b; i++) {
			// fading out before the grain that takes the slot (1 until then), at Even's gain
			final float fade = Math.min(1f, left * INV_STEAL_FADE) * amp;
			left -= 1;
			// 4-point Catmull-Rom around frame j (padded: frame j at j + 1)
			final float xm1 = d[j], x0 = d[j + 1], x1 = d[j + 2], x2 = d[j + 3];
			final float c1 = .5f * (x1 - xm1);
			final float c2 = xm1 - 2.5f * x0 + 2 * x1 - .5f * x2;
			final float c3 = .5f * (x2 - xm1) + 1.5f * (x0 - x1);
			final float y = ((c3 * t + c2) * t + c1) * t + x0;
			final int wi = (int) p;
			acc[i] += y * fade * (w[wi] + (w[wi + 1] - w[wi]) * (p - wi));
			// on
			float inc = rates[i] * sc;
			if (inc > INC_MAX) inc = INC_MAX;
			final float f = t + inc;
			final int adv = (int) f;
			j += adv;
			if (j >= len) {
				if (once) { // the sample's end: the grain ends with it (it fades out there)
					gOn[g] = false;
					gData[g] = null;
					return;
				}
				j -= len;
			}
			t = f - adv;
			p += phInc;
			if (p >= WIN_SIZE || left <= 0) {
				gOn[g] = false;
				gData[g] = null;
				return;
			}
			if (syncHere && sync[i]) {
				j = (int) rp;
				t = rp - j;
				final float ya = d[j], y0 = d[j + 1], y1 = d[j + 2], y2 = d[j + 3];
				final float after = ((((.5f * (y2 - ya) + 1.5f * (y0 - y1)) * t + (ya - 2.5f * y0 + 2 * y1 - .5f * y2)) * t
						+ .5f * (y1 - ya)) * t) + y0;
				final int wa = (int) p;
				aft[i] += after * fade * (w[wa] + (w[wa + 1] - w[wa]) * (p - wa));
			}
		}
		gIdx[g] = j;
		gFrac[g] = t;
		gPh[g] = p;
		gLeft[g] = left;
	}
}
