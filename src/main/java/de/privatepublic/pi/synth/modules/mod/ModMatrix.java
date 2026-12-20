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
 * first nine sources (the old grid's rows, in {@link P#matrixSum} order),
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
			S_FILTER_ENV1 = 13, S_FILTER_ENV2 = 14;
	public static final int SOURCES = 15;
	public static final String[] SOURCE_NAMES = { "None", "LFO 1", "LFO 2", "Env 1", "Env 2", "Wheel",
			"Pressure", "Velocity", "Key", "Turing", "Amp Env", "Random", "Gate", "Filter Env 1", "Filter Env 2" };
	/** bipolar sources (−1..1): a via takes them as (x + 1) / 2 */
	public static final boolean[] BIPOLAR = { false, true, true, false, false, false, false, false, true, true,
			false, true, false, false, false };
	/** global sources: the only ones a global target takes */
	public static final boolean[] GLOBAL_SOURCE = { false, true, true, false, false, true, true, false, false, true,
			false, false, false, false, false };

	// ---- table columns ----------------------------------------------------

	public static final int C_LFO1 = 0, C_LFO2 = 1, C_ENV1 = 2, C_ENV2 = 3, C_WHEEL = 4, C_PRESS = 5, C_VEL = 6,
			C_KEY = 7, C_TURING = 8, C_NEW = 9, C_RANDOM = 10, C_JUNK = 11;
	/** columns per row */
	public static final int W = 12;

	// ---- target codes -----------------------------------------------------

	public static final int T_NONE = 0, T_PITCH = 1, T_PITCH2 = 2, T_MIX = 3, T_RING = 4, T_NOISE = 5,
			T_CUTOFF1 = 6, T_CUTOFF2 = 7, T_RESO1 = 8, T_RESO2 = 9, T_LFO1_DEPTH = 10, T_LFO1_RATE = 11,
			T_LFO2_DEPTH = 12, T_LFO2_RATE = 13, T_LEVEL = 14, T_AMP_ATTACK = 15, T_AMP_TIME = 16, T_PITCH1 = 27;
	/** an oscillator's engine targets: OSC_BASE[osc] + ENGINE_SPAN · engine + k */
	public static final int OSC1_BASE = 128, OSC2_BASE = 512, ENGINE_SPAN = 32, GLOBAL_BASE = 896;
	public static final int T_DELAY_TIME = 896;
	// k of each engine's targets (P.OscillatorMode order: VA 0, Table 1, Additive 2, Exciter 3, FM 4, Granular 5, West 6)
	public static final int K_VA_SHAPE = 0, K_TABLE_WAVE = 0, K_ADD_BRIGHT = 0, K_EXC_EXCITE = 0, K_EXC_POSITION = 1,
			K_FM_AMOUNT = 0, K_FM_FEEDBACK = 1, K_GRAN_POSITION = 0, K_GRAN_WIDTH = 1, K_WEST_TIMBRE = 0, K_WEST_INDEX = 1;
	/** Additive's six targets in order: Bright, Odd/Even, Formant, Focus, Stretch, Comb (k 0–5) */
	public static final int ADD_TARGETS = 6;

	/** the code of oscillator {@code osc}'s (1, 2) engine target k */
	public static int oscTarget(final int osc, final P.OscillatorMode engine, final int k) {
		return (osc == 1 ? OSC1_BASE : OSC2_BASE) + ENGINE_SPAN * engine.ordinal() + k;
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
			R_LFO2_DEPTH = 12, R_LFO2_RATE = 13, R_LEVEL = 14, R_AMP_ATTACK = 15, R_AMP_TIME = 16;
	/** the first oscillator row; each oscillator has OSC_ROWS from R_OSC + OSC_ROWS · (osc − 1) */
	public static final int R_OSC = 17, OSC_ROWS = 16;
	public static final int O_VA_SHAPE = 0, O_TABLE_WAVE = 1, O_ADD = 2, O_EXC_EXCITE = 8, O_EXC_POSITION = 9,
			O_FM_AMOUNT = 10, O_FM_FEEDBACK = 11, O_GRAN_POSITION = 12, O_GRAN_WIDTH = 13, O_WEST_TIMBRE = 14,
			O_WEST_INDEX = 15;
	public static final int ROWS = R_OSC + 2 * OSC_ROWS;
	/** a per-voice table's size */
	public static final int SIZE = ROWS * W;

	/** oscillator osc's (1, 2) row at offset o, × W: where its cells start */
	public static int oscRow(final int osc, final int o) {
		return (R_OSC + OSC_ROWS * (osc - 1) + o) * W;
	}

	/** the global table's rows */
	public static final int G_SPARE = 0, G_DELAY_TIME = 1, G_ROWS = 2;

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
		COL2[S_RANDOM] = C_RANDOM;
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
		}
		ROW_G[T_DELAY_TIME] = G_DELAY_TIME;
	}

	/** Whether the engine reads target {@code code} in phase 1 (a voice or global row). */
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

	/** Row {@code r} (× W) summed as {@link P#matrixSum} sums a column, plus
	 * the newer sources: the LFOs with their amounts, the wheel and pressure
	 * as they are now. */
	public static float rowSum(final float[] d, final int r, final float lfo, final float lfo2, final float env1,
			final float env2, final float velocity, final float key, final float turing) {
		return lfo * d[r + C_LFO1]
			+ lfo2 * d[r + C_LFO2]
			+ env1 * d[r + C_ENV1]
			+ env2 * d[r + C_ENV2]
			+ P.VAL[P.MOD_WHEEL] * d[r + C_WHEEL]
			+ P.CHANNEL_PRESSURE * d[r + C_PRESS]
			+ velocity * d[r + C_VEL]
			+ key * d[r + C_KEY]
			+ turing * d[r + C_TURING]
			+ d[r + C_NEW];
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
		v[S_PRESS] = P.CHANNEL_PRESSURE;
		v[S_TURING] = (P.TURING_GLOBAL + 1f) * .5f;
		vi[S_LFO1] = 1f - v[S_LFO1];
		vi[S_LFO2] = 1f - v[S_LFO2];
		vi[S_WHEEL] = 1f - v[S_WHEEL];
		vi[S_PRESS] = 1f - v[S_PRESS];
		vi[S_TURING] = 1f - v[S_TURING];
		fill(G, TOUCHED_G, SCALE_G, v, vi, ROW_G, ROW_G_B);
	}
	/** global targets have one row each */
	private static final int[] ROW_G_B = new int[CODE_MAX + 1];

	// ---- the grid as stage A's throwaway source (removed with format 23) ----

	/** The old grid's cells by column, sources LFO 1 … Turing; -1 none. */
	public static final int[][] GRID = {
		{ 30, 205, 57, 92, 160, 109, -1, 138, 248 },
		{ 45, 206, 58, 93, 161, 110, -1, 139, 249 },
		{ 107, 207, 100, 94, 162, 129, 150, 140, 250 },
		{ 108, 208, 101, 95, 163, 130, 151, 141, 251 },
		{ 47, 209, 59, 125, 164, 131, 152, 142, 252 },
		{ 77, 210, 120, 126, 165, 132, 153, 143, 253 },
		{ 20, 211, 121, 96, 166, 111, 154, 144, 254 },
		{ 37, 212, 122, 127, 167, 133, 155, 145, 255 },
		{ 118, 213, 60, 99, 171, 136, 158, 148, 256 },
		{ 117, 214, 79, 128, 170, 135, 157, 147, 257 },
		{ 86, 215, -1, -1, 173, 137, -1, -1, 258 },
		{ -1, 216, 174, 175, 177, 176, 179, 178, 259 },
		{ 119, 217, 124, 97, 172, 112, -1, 149, 260 },
		{ 116, 218, 123, 98, 169, 134, 156, 146, 261 },
		{ 78, 219, -1, -1, 168, -1, -1, -1, 262 },
		{ 221, -1, 222, 223, 224, 225, 226, 227, 263 },
		{ 228, 220, 229, 230, 231, 232, -1, 233, 264 },
		{ 288, 289, 290, 291, 292, 293, 294, 295, 296 },
		{ 297, 298, 299, 300, 301, 302, 303, 304, 305 },
		{ 306, 307, 308, 309, 310, 311, 312, 313, 314 },
		{ 315, 316, 317, 318, 319, 320, 321, 322, 323 },
	};
	public static final int GRID_COLUMNS = GRID.length;
	public static final int COL_PITCH_ALL = 0, COL_PITCH2 = 1, COL_PW1 = 2, COL_PW2 = 3, COL_WAVE1 = 4,
			COL_WAVE2 = 5, COL_CUTOFF1 = 6, COL_CUTOFF2 = 7, COL_NOISE = 8, COL_RING = 9, COL_DELAY = 10,
			COL_LFO1_DEPTH = 11, COL_LFO1_RATE = 12, COL_MIX = 13, COL_LEVEL = 14, COL_LFO2_DEPTH = 15,
			COL_LFO2_RATE = 16, COL_RESO1 = 17, COL_RESO2 = 18, COL_AMP_ATTACK = 19, COL_AMP_TIME = 20;

	/** STAGE A (throwaway): a voice's table and the global one copied from the grid's cells, as the old read sites read them. */
	public static void fillFromGrid(final float[] d, final P.OscillatorMode m1, final P.OscillatorMode m2) {
		java.util.Arrays.fill(d, 0f);
		for (int c = 0; c < GRID_COLUMNS; c++) {
			if (c == COL_PITCH_ALL || c == COL_PITCH2 || c == COL_DELAY) continue;
			for (int r = 0; r < 9; r++) {
				final int cell = GRID[c][r];
				if (cell < 0) continue;
				float v = isPlainCell(cell) ? P.VALC[cell] : P.VALXC[cell];
				if ((c == COL_CUTOFF1 || c == COL_CUTOFF2) && (r == 0 || r == 1 || r == 8)) v = -v;
				final int row = gridRow(c, c == COL_PW1 || c == COL_WAVE1 ? m1 : m2);
				if (row < 0) continue;
				d[row * W + r] += v;
			}
		}
	}

	/** STAGE A (throwaway): the global table from the grid. */
	public static void fillGlobalFromGrid() {
		java.util.Arrays.fill(G, 0f);
		for (int r = 0; r < 9; r++) {
			final int cell = GRID[COL_DELAY][r];
			if (cell >= 0) G[G_DELAY_TIME * W + r] = P.VALXC[cell];
		}
	}

	private static int gridRow(final int c, final P.OscillatorMode m) {
		final int osc = c == COL_PW1 || c == COL_WAVE1 ? 1 : 2;
		final int base = R_OSC + OSC_ROWS * (osc - 1);
		final boolean pw = c == COL_PW1 || c == COL_PW2;
		switch (c) {
		case COL_PW1: case COL_PW2: case COL_WAVE1: case COL_WAVE2:
			switch (m) {
			case BLEP: return pw ? base + O_VA_SHAPE : -1;
			case WAVETABLE: return pw ? -1 : base + O_TABLE_WAVE;
			case ADDITIVE: {
				final int pick = Math.round(P.VAL[osc == 1 ? (pw ? P.ADD1_PW_DEST : P.ADD1_WAVE_DEST)
						: (pw ? P.ADD2_PW_DEST : P.ADD2_WAVE_DEST)] * 5);
				return base + O_ADD + pick;
			}
			case EXITER: return base + (pw ? O_EXC_POSITION : O_EXC_EXCITE);
			case FM: return base + (pw ? O_FM_FEEDBACK : O_FM_AMOUNT);
			case GRANULAR: return base + (pw ? O_GRAN_WIDTH : O_GRAN_POSITION);
			case WEST: return base + (pw ? O_WEST_INDEX : O_WEST_TIMBRE);
			default: return -1;
			}
		case COL_CUTOFF1: return R_CUTOFF1;
		case COL_CUTOFF2: return R_CUTOFF2;
		case COL_NOISE: return R_NOISE;
		case COL_RING: return R_RING;
		case COL_LFO1_DEPTH: return R_LFO1_DEPTH;
		case COL_LFO1_RATE: return R_LFO1_RATE;
		case COL_MIX: return R_MIX;
		case COL_LEVEL: return R_LEVEL;
		case COL_LFO2_DEPTH: return R_LFO2_DEPTH;
		case COL_LFO2_RATE: return R_LFO2_RATE;
		case COL_RESO1: return R_RESO1;
		case COL_RESO2: return R_RESO2;
		case COL_AMP_ATTACK: return R_AMP_ATTACK;
		case COL_AMP_TIME: return R_AMP_TIME;
		default: return -1;
		}
	}

	/** the five cells read on the plain centred curve (VALC), not the quartic one */
	public static boolean isPlainCell(final int cell) {
		return cell == 100 || cell == 101 || cell == 94 || cell == 95 || cell == 79;
	}
}
