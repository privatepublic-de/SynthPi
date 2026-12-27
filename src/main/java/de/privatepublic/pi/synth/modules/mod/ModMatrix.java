package de.privatepublic.pi.synth.modules.mod;

import de.privatepublic.pi.synth.P;

/**
 * The modulation matrix: 12 routing slots (patch format 23,
 * patches/MODMATRIX.md), each a source, a target, a depth, a via source that
 * scales the depth, and an Invert switch for the via. Parameters
 * {@link P#SLOT_FIRST}…, five per slot.
 *
 * <p>Source, target and via are stored as fixed codes, {@code round(v ·
 * 1023)}: a new source or target needs no patch migration. Codes are never
 * reused or renumbered.
 *
 * <p>The engine reads depths from tables, never from the slots: each voice
 * has one ({@link #ROWS} targets × {@link #W} columns), filled once per
 * control chunk by {@link #fill}; the read sites multiply a column by its
 * source's signal, as they read the grid's cells before. Columns 0–8 are the
 * first nine sources (the old grid's rows, in its order),
 * column 9 holds the ready contribution of the five newer sources (value ×
 * depth × via), column 10 that of Random alone (what Excite reads at
 * note-on), column 11 takes what nobody reads. The FX's global targets have
 * a table of their own ({@link #G}), filled once per audio buffer from the
 * global sources.
 *
 * <p>Audio thread, allocation-free, no branch on what is routed: every slot
 * always writes (an empty one into a spare row nobody reads).
 */
public final class ModMatrix {

	private ModMatrix() {}

	public static final int SLOTS = 12;
	/** parameters per slot: source, target, depth, via, invert */
	public static final int FIELDS = 5;
	public static final int F_SOURCE = 0, F_TARGET = 1, F_DEPTH = 2, F_VIA = 3, F_INVERT = 4;
	/** the largest code; stored values are code / CODE_MAX */
	public static final int CODE_MAX = 1023;

	// ---- sources (codes) --------------------------------------------------

	public static final int S_NONE = 0, S_LFO1 = 1, S_LFO2 = 2, S_ENV1 = 3, S_ENV2 = 4, S_WHEEL = 5,
			S_PRESS = 6, S_VEL = 7, S_KEY = 8, S_TURING = 9, S_AMP_ENV = 10, S_RANDOM = 11, S_GATE = 12,
			S_FILTER_ENV1 = 13, S_FILTER_ENV2 = 14, S_DRIFT = 15;
	public static final int SOURCES = 16;
	public static final String[] SOURCE_NAMES = { "None", "LFO 1", "LFO 2", "Env 1", "Env 2", "Wheel",
			"Pressure", "Velocity", "Key", "Turing", "Amp Env", "Random", "LPG", "Filter Env 1", "Filter Env 2", "Drift" };
	/** bipolar sources (−1..1): a via takes them as (x + 1) / 2 */
	public static final boolean[] BIPOLAR = { false, true, true, false, false, false, false, false, true, true,
			false, true, false, false, false, true };
	/** global sources: the only ones a global target takes */
	public static final boolean[] GLOBAL_SOURCE = { false, true, true, false, false, true, true, false, false, true,
			false, false, false, false, false, false };

	// ---- table columns ----------------------------------------------------

	public static final int C_LFO1 = 0, C_LFO2 = 1, C_ENV1 = 2, C_ENV2 = 3, C_WHEEL = 4, C_PRESS = 5, C_VEL = 6,
			C_KEY = 7, C_TURING = 8, C_NEW = 9, C_RANDOM = 10, C_JUNK = 11;
	/** columns per row */
	public static final int W = 12;

	// ---- target codes -----------------------------------------------------

	public static final int T_NONE = 0, T_PITCH = 1, T_PITCH2 = 2, T_MIX = 3, T_RING = 4, T_NOISE = 5,
			T_CUTOFF1 = 6, T_CUTOFF2 = 7, T_RESO1 = 8, T_RESO2 = 9, T_LFO1_DEPTH = 10, T_LFO1_RATE = 11,
			T_LFO2_DEPTH = 12, T_LFO2_RATE = 13, T_LEVEL = 14, T_AMP_ATTACK = 15, T_AMP_TIME = 16, T_PITCH1 = 27;
	/** phase 3's voice targets */
	public static final int T_ENV_AMOUNT1 = 17, T_ENV_AMOUNT2 = 18, T_DRIVE1 = 19, T_DRIVE2 = 20, T_FILTER_MIX = 21,
			T_SPREAD = 22, T_COLOR = 23, T_RESPONSE = 24, T_ENV1_TIME = 25, T_ENV2_TIME = 26;
	/** the oscillators' levels, before the crossfade T_MIX turns (OscLevels) */
	public static final int T_OSC1_LEVEL = 28, T_OSC2_LEVEL = 29;
	/** an oscillator's engine targets: OSC_BASE[osc] + ENGINE_SPAN · engine + k */
	public static final int OSC1_BASE = 128, OSC2_BASE = 512, ENGINE_SPAN = 32, GLOBAL_BASE = 896;
	public static final int T_DELAY_TIME = 896, T_DELAY_FEEDBACK = 897, T_DELAY_MIX = 898, T_CHORUS_MIX = 899,
			T_CHORUS_RATE = 900, T_CHORUS_DEPTH = 901, T_CHORUS_FEEDBACK = 902, T_REVERB_AMOUNT = 903, T_OVERDRIVE = 904,
			T_OUT_VOLUME = 905, T_TURING_RATE = 906, T_TURING_CHANCE = 907, T_TURING_JITTER = 908, T_REVERB_FREEZE = 909;
	/** the last global target */
	public static final int T_GLOBAL_LAST = T_REVERB_FREEZE;
	/** the global targets' names, from T_DELAY_TIME on */
	private static final String[] GLOBAL_TARGET_NAMES = { "Delay Time", "Delay Feedback", "Delay Amount", "Chorus Amount",
			"Chorus Rate", "Chorus Depth", "Chorus Feedback", "Reverb Amount", "FX Drive", "Out Volume", "Turing Rate",
			"Turing Chance", "Turing Jitter", "Reverb Freeze" };
	// k of each engine's targets (P.OscillatorMode order: VA 0, Table 1, Additive 2, Exciter 3, FM 4, Granular 5, West 6, Modal 7)
	public static final int K_VA_SHAPE = 0, K_TABLE_WAVE = 0, K_ADD_BRIGHT = 0, K_EXC_EXCITE = 0, K_EXC_POSITION = 1,
			K_FM_AMOUNT = 0, K_FM_FEEDBACK = 1, K_GRAN_POSITION = 0, K_GRAN_WIDTH = 1, K_WEST_TIMBRE = 0, K_WEST_INDEX = 1;
	/** phase 3's engine targets */
	public static final int K_VA_SUB = 1, K_ADD_SHIMMER = 6, K_EXC_DAMPING = 2, K_EXC_DECAY = 3, K_FM_FINE = 2,
			K_FM_OSC1 = 3, // OSC 2 only: OSC 1 In
			K_GRAN_DENSITY = 2, K_GRAN_MOVEMENT = 3, K_GRAN_SPRAY = 4,
			K_GRAN_FEEDBACK = 5, K_GRAN_REVERSE = 6, // OSC 2 only: with OSC 1 as the source
			K_WEST_SYMMETRY = 2, K_WEST_AM = 3;
	/** Modal's targets */
	public static final int K_MODAL_GEOMETRY = 0, K_MODAL_BRIGHTNESS = 1, K_MODAL_DAMPING = 2, K_MODAL_POSITION = 3,
			K_MODAL_TIMBRE = 4;
	/** Additive's six targets in order: Bright, Odd/Even, Formant, Focus, Stretch, Comb (k 0–5) */
	public static final int ADD_TARGETS = 6;

	/** the code of oscillator {@code osc}'s (1, 2) engine target k */
	public static int oscTarget(final int osc, final P.OscillatorMode engine, final int k) {
		return (osc == 1 ? OSC1_BASE : OSC2_BASE) + ENGINE_SPAN * engine.ordinal() + k;
	}

	private static final String[] VOICE_TARGET_NAMES = new String[GLOBAL_BASE];
	private static final String[][] ENGINE_TARGET_NAMES = {
		{ "Shape", "Sub" }, { "Wave" }, { "Bright", "Odd/Even", "Formant", "Focus", "Stretch", "Comb", "Shimmer" },
		{ "Excite", "Position", "Damping", "Decay" }, { "Amount", "Feedback", "Fine", "OSC 1 In" },
		{ "Position", "Width", "Density", "Movement", "Spray", "Feedback", "Reverse" }, { "Timbre", "Index", "Symmetry", "AM" },
		{ "Geometry", "Brightness", "Damping", "Position", "Timbre" }, {} }; // Off: none
	static {
		final String[] n = VOICE_TARGET_NAMES;
		n[T_PITCH] = "Pitch";
		n[T_PITCH1] = "Pitch 1";
		n[T_PITCH2] = "Pitch 2";
		n[T_MIX] = "OSC 1·2";
		n[T_RING] = "Ringmod";
		n[T_NOISE] = "Noise";
		n[T_CUTOFF1] = "Cutoff 1";
		n[T_CUTOFF2] = "Cutoff 2";
		n[T_RESO1] = "Reso 1";
		n[T_RESO2] = "Reso 2";
		n[T_LFO1_DEPTH] = "LFO 1 Depth";
		n[T_LFO1_RATE] = "LFO 1 Rate";
		n[T_LFO2_DEPTH] = "LFO 2 Depth";
		n[T_LFO2_RATE] = "LFO 2 Rate";
		n[T_LEVEL] = "Level";
		n[T_AMP_ATTACK] = "Amp Attack";
		n[T_AMP_TIME] = "Amp Decay/Release";
		n[T_ENV_AMOUNT1] = "Env Amount 1";
		n[T_ENV_AMOUNT2] = "Env Amount 2";
		n[T_DRIVE1] = "Drive 1";
		n[T_DRIVE2] = "Drive 2";
		n[T_FILTER_MIX] = "Filter 1·2";
		n[T_SPREAD] = "Spread";
		n[T_COLOR] = "LPG Color";
		n[T_RESPONSE] = "LPG Response";
		n[T_ENV1_TIME] = "Env 1 Decay/Release";
		n[T_ENV2_TIME] = "Env 2 Decay/Release";
		n[T_OSC1_LEVEL] = "Level 1";
		n[T_OSC2_LEVEL] = "Level 2";
	}

	/** A target's name as the UI shows it ("Cutoff 1", "Formant 2 · Additive"), "None" for 0. */
	public static String targetName(final int code) {
		if (code == T_NONE) return "None";
		if (code >= T_DELAY_TIME && code < T_DELAY_TIME + GLOBAL_TARGET_NAMES.length) return GLOBAL_TARGET_NAMES[code - T_DELAY_TIME];
		final int osc = oscOf(code);
		if (osc > 0) {
			final int e = engineOf(code), k = (code - OSC1_BASE) % (OSC2_BASE - OSC1_BASE) % ENGINE_SPAN;
			if (e < ENGINE_TARGET_NAMES.length && k < ENGINE_TARGET_NAMES[e].length) {
				return ENGINE_TARGET_NAMES[e][k] + " " + osc + " · " + P.OscillatorMode.values()[e].label();
			}
		}
		else if (code > 0 && code < GLOBAL_BASE && VOICE_TARGET_NAMES[code] != null) {
			return VOICE_TARGET_NAMES[code];
		}
		return "Target " + code;
	}

	/** Whether a target is a pitch (its depth reads in semitones). */
	public static boolean isPitch(final int code) {
		return code == T_PITCH || code == T_PITCH1 || code == T_PITCH2;
	}

	/** an engine target's oscillator (1, 2), 0 for any other code */
	public static int oscOf(final int code) {
		return code >= OSC1_BASE && code < OSC2_BASE ? 1 : (code >= OSC2_BASE && code < GLOBAL_BASE ? 2 : 0);
	}

	/** an engine target's engine (ordinal), -1 for any other code */
	public static int engineOf(final int code) {
		return oscOf(code) == 0 ? -1 : (code - OSC1_BASE) % (OSC2_BASE - OSC1_BASE) / ENGINE_SPAN;
	}

	// ---- rows -------------------------------------------------------------

	public static final int R_SPARE = 0, R_PITCH1 = 1, R_PITCH2 = 2, R_MIX = 3, R_RING = 4, R_NOISE = 5,
			R_CUTOFF1 = 6, R_CUTOFF2 = 7, R_RESO1 = 8, R_RESO2 = 9, R_LFO1_DEPTH = 10, R_LFO1_RATE = 11,
			R_LFO2_DEPTH = 12, R_LFO2_RATE = 13, R_LEVEL = 14, R_AMP_ATTACK = 15, R_AMP_TIME = 16,
			R_ENV_AMOUNT1 = 17, R_ENV_AMOUNT2 = 18, R_DRIVE1 = 19, R_DRIVE2 = 20, R_FILTER_MIX = 21, R_SPREAD = 22,
			R_COLOR = 23, R_RESPONSE = 24, R_ENV1_TIME = 25, R_ENV2_TIME = 26,
			R_OSC1_LEVEL = 27, R_OSC2_LEVEL = 28;
	/** the first oscillator row; each oscillator has OSC_ROWS from R_OSC + OSC_ROWS · (osc − 1) */
	public static final int R_OSC = 29, OSC_ROWS = 35;
	public static final int O_VA_SHAPE = 0, O_TABLE_WAVE = 1, O_ADD = 2, O_EXC_EXCITE = 8, O_EXC_POSITION = 9,
			O_FM_AMOUNT = 10, O_FM_FEEDBACK = 11, O_GRAN_POSITION = 12, O_GRAN_WIDTH = 13, O_WEST_TIMBRE = 14,
			O_WEST_INDEX = 15, O_VA_SUB = 16, O_ADD_SHIMMER = 17, O_EXC_DAMPING = 18, O_EXC_DECAY = 19, O_FM_FINE = 20,
			O_GRAN_DENSITY = 21, O_GRAN_MOVEMENT = 22, O_GRAN_SPRAY = 23, O_WEST_SYMMETRY = 24, O_WEST_AM = 25,
			O_MODAL = 26, // Modal's five, O_MODAL + K_MODAL_*
			// OSC 2's alone; O_GRAN_PITCH: Pitch 2 without Pitch, what transposes OSC 1's
			// signal in Granular's recording (Pitch is in it already)
			O_FM_OSC1 = 31, O_GRAN_FEEDBACK = 32, O_GRAN_REVERSE = 33, O_GRAN_PITCH = 34;
	public static final int ROWS = R_OSC + 2 * OSC_ROWS;
	/** a per-voice table's size */
	public static final int SIZE = ROWS * W;

	/** oscillator osc's (1, 2) row at offset o, × W: where its cells start */
	public static int oscRow(final int osc, final int o) {
		return (R_OSC + OSC_ROWS * (osc - 1) + o) * W;
	}

	/** the global table's rows */
	public static final int G_SPARE = 0, G_DELAY_TIME = 1, G_DELAY_FEEDBACK = 2, G_DELAY_MIX = 3, G_CHORUS_MIX = 4,
			G_CHORUS_RATE = 5, G_CHORUS_DEPTH = 6, G_CHORUS_FEEDBACK = 7, G_REVERB_AMOUNT = 8, G_OVERDRIVE = 9,
			G_OUT_VOLUME = 10, G_TURING_RATE = 11, G_TURING_CHANCE = 12, G_TURING_JITTER = 13,
			G_REVERB_FREEZE = 14, G_ROWS = 15;

	/** the global table (the FX's targets), filled by {@link #fillGlobal} once per audio buffer */
	public static final float[] G = new float[G_ROWS * W];

	// ---- lookups (by code, all CODE_MAX + 1 long: a code nobody knows goes to the spare row) ----

	/** a target's row in a voice's table, and a second one (Pitch reaches both oscillators) */
	private static final int[] ROW_A = new int[CODE_MAX + 1], ROW_B = new int[CODE_MAX + 1];
	/** a target's row in the global table */
	private static final int[] ROW_G = new int[CODE_MAX + 1];
	/** a source's column, and its second one (Random: its own) */
	private static final int[] COL = new int[CODE_MAX + 1], COL2 = new int[CODE_MAX + 1];
	/** a source's sign: the LFOs run upside down against their shapes' names */
	private static final float[] SIGN = new float[CODE_MAX + 1];
	/** a stored source code as the engine takes it: a code past the sources is none */
	private static final int[] SOURCE_CODE = new int[CODE_MAX + 1];

	static {
		for (int c = 0; c <= CODE_MAX; c++) {
			COL[c] = C_JUNK;
			COL2[c] = C_JUNK;
		}
		for (int s = 1; s < SOURCES; s++) {
			SOURCE_CODE[s] = s;
			COL[s] = s <= S_TURING ? s - 1 : C_NEW;
			SIGN[s] = s == S_LFO1 || s == S_LFO2 ? -1f : 1f;
		}
		// what Excite reads at note-on besides the grid's sources: Random and Drift
		COL2[S_RANDOM] = C_RANDOM;
		COL2[S_DRIFT] = C_RANDOM;
		ROW_A[T_PITCH] = R_PITCH1;
		ROW_B[T_PITCH] = R_PITCH2;
		ROW_A[T_PITCH1] = R_PITCH1;
		ROW_A[T_PITCH2] = R_PITCH2;
		ROW_A[T_MIX] = R_MIX;
		ROW_A[T_RING] = R_RING;
		ROW_A[T_NOISE] = R_NOISE;
		ROW_A[T_CUTOFF1] = R_CUTOFF1;
		ROW_A[T_CUTOFF2] = R_CUTOFF2;
		ROW_A[T_RESO1] = R_RESO1;
		ROW_A[T_RESO2] = R_RESO2;
		ROW_A[T_LFO1_DEPTH] = R_LFO1_DEPTH;
		ROW_A[T_LFO1_RATE] = R_LFO1_RATE;
		ROW_A[T_LFO2_DEPTH] = R_LFO2_DEPTH;
		ROW_A[T_LFO2_RATE] = R_LFO2_RATE;
		ROW_A[T_LEVEL] = R_LEVEL;
		ROW_A[T_AMP_ATTACK] = R_AMP_ATTACK;
		ROW_A[T_AMP_TIME] = R_AMP_TIME;
		for (int t = T_ENV_AMOUNT1; t <= T_ENV2_TIME; t++) {
			ROW_A[t] = R_ENV_AMOUNT1 + (t - T_ENV_AMOUNT1);
		}
		ROW_A[T_OSC1_LEVEL] = R_OSC1_LEVEL;
		ROW_A[T_OSC2_LEVEL] = R_OSC2_LEVEL;
		for (int osc = 1; osc <= 2; osc++) {
			final int r = R_OSC + OSC_ROWS * (osc - 1);
			ROW_A[oscTarget(osc, P.OscillatorMode.BLEP, K_VA_SHAPE)] = r + O_VA_SHAPE;
			ROW_A[oscTarget(osc, P.OscillatorMode.WAVETABLE, K_TABLE_WAVE)] = r + O_TABLE_WAVE;
			for (int k = 0; k < ADD_TARGETS; k++) {
				ROW_A[oscTarget(osc, P.OscillatorMode.ADDITIVE, k)] = r + O_ADD + k;
			}
			ROW_A[oscTarget(osc, P.OscillatorMode.EXITER, K_EXC_EXCITE)] = r + O_EXC_EXCITE;
			ROW_A[oscTarget(osc, P.OscillatorMode.EXITER, K_EXC_POSITION)] = r + O_EXC_POSITION;
			ROW_A[oscTarget(osc, P.OscillatorMode.FM, K_FM_AMOUNT)] = r + O_FM_AMOUNT;
			ROW_A[oscTarget(osc, P.OscillatorMode.FM, K_FM_FEEDBACK)] = r + O_FM_FEEDBACK;
			ROW_A[oscTarget(osc, P.OscillatorMode.GRANULAR, K_GRAN_POSITION)] = r + O_GRAN_POSITION;
			ROW_A[oscTarget(osc, P.OscillatorMode.GRANULAR, K_GRAN_WIDTH)] = r + O_GRAN_WIDTH;
			ROW_A[oscTarget(osc, P.OscillatorMode.WEST, K_WEST_TIMBRE)] = r + O_WEST_TIMBRE;
			ROW_A[oscTarget(osc, P.OscillatorMode.WEST, K_WEST_INDEX)] = r + O_WEST_INDEX;
			ROW_A[oscTarget(osc, P.OscillatorMode.BLEP, K_VA_SUB)] = r + O_VA_SUB;
			ROW_A[oscTarget(osc, P.OscillatorMode.ADDITIVE, K_ADD_SHIMMER)] = r + O_ADD_SHIMMER;
			ROW_A[oscTarget(osc, P.OscillatorMode.EXITER, K_EXC_DAMPING)] = r + O_EXC_DAMPING;
			ROW_A[oscTarget(osc, P.OscillatorMode.EXITER, K_EXC_DECAY)] = r + O_EXC_DECAY;
			ROW_A[oscTarget(osc, P.OscillatorMode.FM, K_FM_FINE)] = r + O_FM_FINE;
			ROW_A[oscTarget(osc, P.OscillatorMode.GRANULAR, K_GRAN_DENSITY)] = r + O_GRAN_DENSITY;
			ROW_A[oscTarget(osc, P.OscillatorMode.GRANULAR, K_GRAN_MOVEMENT)] = r + O_GRAN_MOVEMENT;
			ROW_A[oscTarget(osc, P.OscillatorMode.GRANULAR, K_GRAN_SPRAY)] = r + O_GRAN_SPRAY;
			ROW_A[oscTarget(osc, P.OscillatorMode.WEST, K_WEST_SYMMETRY)] = r + O_WEST_SYMMETRY;
			ROW_A[oscTarget(osc, P.OscillatorMode.WEST, K_WEST_AM)] = r + O_WEST_AM;
			for (int k = K_MODAL_GEOMETRY; k <= K_MODAL_TIMBRE; k++) {
				ROW_A[oscTarget(osc, P.OscillatorMode.MODAL, k)] = r + O_MODAL + k;
			}
		}
		ROW_A[oscTarget(2, P.OscillatorMode.FM, K_FM_OSC1)] = R_OSC + OSC_ROWS + O_FM_OSC1;
		ROW_A[oscTarget(2, P.OscillatorMode.GRANULAR, K_GRAN_FEEDBACK)] = R_OSC + OSC_ROWS + O_GRAN_FEEDBACK;
		ROW_A[oscTarget(2, P.OscillatorMode.GRANULAR, K_GRAN_REVERSE)] = R_OSC + OSC_ROWS + O_GRAN_REVERSE;
		ROW_B[T_PITCH2] = R_OSC + OSC_ROWS + O_GRAN_PITCH;
		for (int t = T_DELAY_TIME; t <= T_GLOBAL_LAST; t++) {
			ROW_G[t] = G_DELAY_TIME + (t - T_DELAY_TIME);
		}
	}

	/** a target's row in a voice's table (R_SPARE for none), and its second one (Pitch: OSC 2's) */
	public static int voiceRow(final int code) {
		return code >= 0 && code <= CODE_MAX ? ROW_A[code] : R_SPARE;
	}
	public static int voiceRow2(final int code) {
		return code >= 0 && code <= CODE_MAX ? ROW_B[code] : R_SPARE;
	}
	/** a target's row in the global table (G_SPARE for none) */
	public static int globalRow(final int code) {
		return code >= 0 && code <= CODE_MAX ? ROW_G[code] : G_SPARE;
	}

	/** Whether the engine reads target {@code code} (a voice or global row). */
	public static boolean isKnownTarget(final int code) {
		return code >= 0 && code <= CODE_MAX && (ROW_A[code] != R_SPARE || ROW_G[code] != G_SPARE);
	}

	/** Whether {@code code} is a global target (the FX). */
	public static boolean isGlobalTarget(final int code) {
		return code >= GLOBAL_BASE;
	}

	/** a stored source / target / via value as its code */
	public static int code(final float v) {
		final int c = Math.round(v * CODE_MAX);
		return c < 0 ? 0 : (c > CODE_MAX ? CODE_MAX : c);
	}

	/** a code as the stored value */
	public static float value(final int code) {
		return code / (float) CODE_MAX;
	}

	/** slot s's (0-based) parameter index of field f */
	public static int param(final int s, final int f) {
		return P.SLOT_FIRST + FIELDS * s + f;
	}

	// ---- the slots as the engine plays them (audio thread) ----------------

	/** the codes each slot plays now (they follow the stored ones through a fade) */
	static final int[] LIVE_SOURCE = new int[SLOTS], LIVE_TARGET = new int[SLOTS], LIVE_VIA = new int[SLOTS];
	/** Invert as the slot plays it, 0 or 1 */
	static final float[] LIVE_INVERT = new float[SLOTS];
	/** each slot's gain, 0..1: fades out and in when its codes change */
	static final float[] GAIN = new float[SLOTS];
	/** a slot's codes change over 6 buffers out, 6 in */
	private static final float FADE_STEP = 1f / 6f;

	/** The slots take the stored codes at once, at full gain (patch load, defaults, tools). */
	public static void snap() {
		for (int s = 0; s < SLOTS; s++) {
			take(s);
			GAIN[s] = 1f;
		}
	}

	private static void take(final int s) {
		LIVE_SOURCE[s] = SOURCE_CODE[code(P.VAL[param(s, F_SOURCE)])];
		LIVE_TARGET[s] = code(P.VAL[param(s, F_TARGET)]);
		LIVE_VIA[s] = SOURCE_CODE[code(P.VAL[param(s, F_VIA)])];
		LIVE_INVERT[s] = P.VAL[param(s, F_INVERT)] >= .5f ? 1f : 0f;
	}

	/** Once per audio buffer (P.interpolate): a slot whose stored codes
	 * differ from the ones it plays fades out, takes them, fades back in. */
	public static void step() {
		for (int s = 0; s < SLOTS; s++) {
			final boolean same = LIVE_SOURCE[s] == SOURCE_CODE[code(P.VAL[param(s, F_SOURCE)])]
					&& LIVE_TARGET[s] == code(P.VAL[param(s, F_TARGET)])
					&& LIVE_VIA[s] == SOURCE_CODE[code(P.VAL[param(s, F_VIA)])]
					&& LIVE_INVERT[s] == (P.VAL[param(s, F_INVERT)] >= .5f ? 1f : 0f);
			float g = GAIN[s];
			if (!same) {
				g -= FADE_STEP;
				if (g <= 0f) {
					g = 0f;
					take(s);
				}
			}
			else {
				g = Math.min(1f, g + FADE_STEP);
			}
			GAIN[s] = g;
		}
	}

	/**
	 * Fills a table from the slots. {@code scale}, {@code via} and
	 * {@code viaInv} are per source code ({@link #SOURCES} long): what a
	 * column is multiplied by (1 for the first nine sources, whose read sites
	 * multiply by the signal; the value for the newer ones), and the via's
	 * value 0..1 and inverted. {@code touched} ({@code 3 · SLOTS}) remembers
	 * the cells written, to clear them next time.
	 */
	public static void fill(final float[] d, final int[] touched, final float[] scale, final float[] via,
			final float[] viaInv, final int[] rowA, final int[] rowB) {
		for (int i = 0; i < touched.length; i++) {
			d[touched[i]] = 0f;
		}
		for (int s = 0; s < SLOTS; s++) {
			final int src = LIVE_SOURCE[s], tgt = LIVE_TARGET[s], v = LIVE_VIA[s];
			final float inv = LIVE_INVERT[s];
			final float v01 = via[v] + inv * (viaInv[v] - via[v]);
			final float val = P.VALXC[param(s, F_DEPTH)] * GAIN[s] * SIGN[src] * v01 * scale[src];
			final int ra = rowA[tgt] * W, rb = rowB[tgt] * W;
			final int i0 = ra + COL[src], i1 = rb + COL[src], i2 = ra + COL2[src];
			d[i0] += val;
			d[i1] += val;
			d[i2] += val;
			touched[3 * s] = i0;
			touched[3 * s + 1] = i1;
			touched[3 * s + 2] = i2;
		}
	}

	/** Row {@code r} (× W) summed in the grid's source order, plus
	 * the newer sources: the LFOs with their amounts, the wheel
	 * as it is now. */
	public static float rowSum(final float[] d, final int r, final float lfo, final float lfo2, final float env1,
			final float env2, final float pressure, final float velocity, final float key, final float turing) {
		return lfo * d[r + C_LFO1]
			+ lfo2 * d[r + C_LFO2]
			+ env1 * d[r + C_ENV1]
			+ env2 * d[r + C_ENV2]
			+ P.VAL[P.MOD_WHEEL] * d[r + C_WHEEL]
			+ pressure * d[r + C_PRESS]
			+ velocity * d[r + C_VEL]
			+ key * d[r + C_KEY]
			+ turing * d[r + C_TURING]
			+ d[r + C_NEW];
	}

	/** The chunk's sources as the read sites multiply the columns (C_LFO1 …
	 * C_TURING: the LFOs with their Depths), filled by the voice once per
	 * chunk and shared with its oscillators. */
	public static final int SRC = 9;

	/** {@code base} plus row {@code r} (× W) at control rate, every source at
	 * the chunk's value: the phase 3 targets, read once per chunk. */
	public static float sum(final float base, final float[] d, final int r, final float[] src) {
		return base + src[C_LFO1] * d[r + C_LFO1] + src[C_LFO2] * d[r + C_LFO2] + src[C_ENV1] * d[r + C_ENV1]
				+ src[C_ENV2] * d[r + C_ENV2] + src[C_WHEEL] * d[r + C_WHEEL] + src[C_PRESS] * d[r + C_PRESS]
				+ src[C_VEL] * d[r + C_VEL] + src[C_KEY] * d[r + C_KEY] + src[C_TURING] * d[r + C_TURING]
				+ d[r + C_NEW];
	}

	/** {@link #sum} clamped to 0..1 */
	public static float sum01(final float base, final float[] d, final int r, final float[] src) {
		return Math.max(0f, Math.min(1f, sum(base, d, r, src)));
	}

	/** A voice's table from the slots (see {@link #fill}). */
	public static void fillVoice(final float[] d, final int[] touched, final float[] scale, final float[] via,
			final float[] viaInv) {
		fill(d, touched, scale, via, viaInv, ROW_A, ROW_B);
	}

	private static final int[] TOUCHED_G = new int[3 * SLOTS];
	private static final float[] SCALE_G = new float[SOURCES], VIA_G = new float[SOURCES], VIA_INV_G = new float[SOURCES];
	static {
		SCALE_G[S_LFO1] = SCALE_G[S_LFO2] = SCALE_G[S_WHEEL] = SCALE_G[S_PRESS] = SCALE_G[S_TURING] = 1f;
		VIA_G[S_NONE] = VIA_INV_G[S_NONE] = 1f;
	}

	/** The global table, once per audio buffer before the FX: global sources
	 * only (a per-voice one scales by 0); the LFOs are the global pair. */
	public static void fillGlobal() {
		final float[] v = VIA_G, vi = VIA_INV_G;
		v[S_LFO1] = (1f - LFO.GLOBAL.bufferedValueAt(0)) * .5f;
		v[S_LFO2] = (1f - LFO.GLOBAL2.bufferedValueAt(0)) * .5f;
		v[S_WHEEL] = P.VAL[P.MOD_WHEEL];
		v[S_PRESS] = P.PRESSURE_GLOBAL;
		v[S_TURING] = (P.TURING_GLOBAL + 1f) * .5f;
		vi[S_LFO1] = 1f - v[S_LFO1];
		vi[S_LFO2] = 1f - v[S_LFO2];
		vi[S_WHEEL] = 1f - v[S_WHEEL];
		vi[S_PRESS] = 1f - v[S_PRESS];
		vi[S_TURING] = 1f - v[S_TURING];
		fill(G, TOUCHED_G, SCALE_G, v, vi, ROW_G, ROW_G_B);
		// the global sources as the columns multiply them (the LFOs at their Depth knobs)
		final float[] sg = SRC_G;
		sg[C_LFO1] = LFO.GLOBAL.bufferedValueAt(0) * P.VAL[P.MOD_AMOUNT_BASE];
		sg[C_LFO2] = LFO.GLOBAL2.bufferedValueAt(0) * P.VAL[P.LFO2_AMOUNT_BASE];
		sg[C_WHEEL] = P.VAL[P.MOD_WHEEL];
		sg[C_PRESS] = P.PRESSURE_GLOBAL;
		sg[C_TURING] = P.TURING_GLOBAL;
	}

	/** the global sources this buffer (C_LFO1 … C_TURING; the per-voice ones stay 0) */
	private static final float[] SRC_G = new float[SRC];

	/** A global target's control this buffer: {@code base} plus its row of the
	 * global table, clamped to 0..1 (the FX, Out Volume, Turing). */
	public static float global01(final float base, final int gRow) {
		return sum01(base, G, gRow * W, SRC_G);
	}
	/** global targets have one row each */
	private static final int[] ROW_G_B = new int[CODE_MAX + 1];
}
