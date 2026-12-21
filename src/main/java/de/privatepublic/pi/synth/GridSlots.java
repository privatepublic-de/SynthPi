package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.P.OscillatorMode;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * The old fixed modulation grid (patch formats up to 22: 9 sources × 21
 * target columns, 174 depth parameters) and how its cells become routing
 * slots (format 23, {@link ModMatrix}). One place for the conversion, used
 * by the migration ({@link PresetHandler}), the audit (tools.PatchMigrate),
 * the settings' learned CCs, the random patches and the JIT warm-up.
 *
 * <p>A cell's value converts to a slot depth with the same effect: the
 * plain-curve cells onto the quartic curve, LFO and Turing depths turned
 * over where the grid ran against the shape's name and Turing's bars, and
 * Pitch All (linear) and Pitch 2's LFOs and Turing (unipolar) onto the
 * exponential pitch law (patches/MODMATRIX.md, "Grid to slots").
 */
public final class GridSlots {

	private GridSlots() {}

	/** The grid's cells by column, sources LFO 1 … Turing (rows 0–8); -1: none. */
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
	public static final int COLUMNS = GRID.length, ROWS = 9;
	public static final int COL_PITCH_ALL = 0, COL_PITCH2 = 1, COL_PW1 = 2, COL_PW2 = 3, COL_WAVE1 = 4,
			COL_WAVE2 = 5, COL_CUTOFF1 = 6, COL_CUTOFF2 = 7, COL_NOISE = 8, COL_RING = 9, COL_DELAY = 10,
			COL_LFO1_DEPTH = 11, COL_LFO1_RATE = 12, COL_MIX = 13, COL_LEVEL = 14, COL_LFO2_DEPTH = 15,
			COL_LFO2_RATE = 16, COL_RESO1 = 17, COL_RESO2 = 18, COL_AMP_ATTACK = 19, COL_AMP_TIME = 20;
	/** the grid's rows as slot source codes (LFO 1 … Turing are codes 1–9) */
	public static int source(final int row) {
		return row + 1;
	}
	public static final int ROW_LFO1 = 0, ROW_LFO2 = 1, ROW_ENV1 = 2, ROW_ENV2 = 3, ROW_WHEEL = 4,
			ROW_PRESS = 5, ROW_VEL = 6, ROW_KEY = 7, ROW_TURING = 8;
	/** the columns' names, as the old UI named them */
	public static final String[] COLUMN_NAMES = { "Pitch All", "Pitch 2", "PW 1", "PW 2", "Wave 1", "Wave 2",
		"Cutoff 1", "Cutoff 2", "Noise", "Ring", "Delay Time", "LFO 1 Depth", "LFO 1 Rate", "OSC 1·2", "Level",
		"LFO 2 Depth", "LFO 2 Rate", "Res 1", "Res 2", "Amp Attack", "Amp Time" };

	/** every cell, for lookups: its column and row, -1 for other indices */
	private static final int[] COL_OF = new int[P.PARAM_STORE_SIZE], ROW_OF = new int[P.PARAM_STORE_SIZE];
	static {
		java.util.Arrays.fill(COL_OF, -1);
		java.util.Arrays.fill(ROW_OF, -1);
		for (int c = 0; c < COLUMNS; c++) {
			for (int r = 0; r < ROWS; r++) {
				if (GRID[c][r] >= 0) {
					COL_OF[GRID[c][r]] = c;
					ROW_OF[GRID[c][r]] = r;
				}
			}
		}
	}

	/** Whether {@code index} is one of the grid's 174 cells. */
	public static boolean isCell(final int index) {
		return index >= 0 && index < COL_OF.length && COL_OF[index] >= 0;
	}
	public static int columnOf(final int cell) { return COL_OF[cell]; }
	public static int rowOf(final int cell) { return ROW_OF[cell]; }

	/** the five cells read on the plain centred curve (VALC), not the quartic one */
	public static boolean isPlainCell(final int cell) {
		return cell == 100 || cell == 101 || cell == 94 || cell == 95 || cell == 79;
	}

	/** A cell's effect: its value on its curve (VALXC, or VALC for the plain cells). */
	public static float effect(final int cell, final float v) {
		final float c = (v - .5f) * 2f;
		return isPlainCell(cell) ? c : Math.signum(c) * (c * c * c * c);
	}

	/** Additive's pick for a Shape column (round(v · 5): Bright … Comb), from a patch's values. */
	public static int additivePick(final float[] v, final int col) {
		final int ix = col == COL_PW1 ? P.ADD1_PW_DEST : col == COL_WAVE1 ? P.ADD1_WAVE_DEST
				: col == COL_PW2 ? P.ADD2_PW_DEST : P.ADD2_WAVE_DEST;
		return Math.max(0, Math.min(5, Math.round(v[ix] * 5)));
	}

	/** The oscillator (1, 2) of a Shape column, 0 for the others. */
	public static int shapeOsc(final int col) {
		return col == COL_PW1 || col == COL_WAVE1 ? 1 : col == COL_PW2 || col == COL_WAVE2 ? 2 : 0;
	}

	/**
	 * The slot target of a cell in a patch with these engines and Additive
	 * picks ({@code v}: the patch's values), or -1 where the engine doesn't
	 * read the cell (a VA's Wave column, a Table's PW column, Excite from
	 * Env 1 / 2 or Pressure).
	 */
	public static int target(final int col, final int row, final OscillatorMode m1, final OscillatorMode m2, final float[] v) {
		final int osc = shapeOsc(col);
		if (osc > 0) {
			final OscillatorMode m = osc == 1 ? m1 : m2;
			final boolean pw = col == COL_PW1 || col == COL_PW2;
			switch (m) {
			case BLEP: return pw ? ModMatrix.oscTarget(osc, m, ModMatrix.K_VA_SHAPE) : -1;
			case WAVETABLE: return pw ? -1 : ModMatrix.oscTarget(osc, m, ModMatrix.K_TABLE_WAVE);
			case ADDITIVE: return ModMatrix.oscTarget(osc, m, additivePick(v, col));
			case EXITER:
				if (pw) return ModMatrix.oscTarget(osc, m, ModMatrix.K_EXC_POSITION);
				return row == ROW_ENV1 || row == ROW_ENV2 || row == ROW_PRESS ? -1
						: ModMatrix.oscTarget(osc, m, ModMatrix.K_EXC_EXCITE);
			case FM: return ModMatrix.oscTarget(osc, m, pw ? ModMatrix.K_FM_FEEDBACK : ModMatrix.K_FM_AMOUNT);
			case GRANULAR: return ModMatrix.oscTarget(osc, m, pw ? ModMatrix.K_GRAN_WIDTH : ModMatrix.K_GRAN_POSITION);
			case WEST: return ModMatrix.oscTarget(osc, m, pw ? ModMatrix.K_WEST_INDEX : ModMatrix.K_WEST_TIMBRE);
			case MODAL: return ModMatrix.oscTarget(osc, m, pw ? ModMatrix.K_MODAL_POSITION : ModMatrix.K_MODAL_BRIGHTNESS);
			default: return -1;
			}
		}
		switch (col) {
		case COL_PITCH_ALL:
			// a VA OSC 2 took Pitch All from LFO 1, LFO 2, Turing and Env 1 only
			return m2 == OscillatorMode.BLEP && (row == ROW_ENV2 || row == ROW_WHEEL || row == ROW_PRESS || row == ROW_KEY)
					? ModMatrix.T_PITCH1 : ModMatrix.T_PITCH;
		case COL_PITCH2: return ModMatrix.T_PITCH2;
		case COL_CUTOFF1: return ModMatrix.T_CUTOFF1;
		case COL_CUTOFF2: return ModMatrix.T_CUTOFF2;
		case COL_NOISE: return ModMatrix.T_NOISE;
		case COL_RING: return ModMatrix.T_RING;
		case COL_DELAY: return ModMatrix.T_DELAY_TIME;
		case COL_LFO1_DEPTH: return ModMatrix.T_LFO1_DEPTH;
		case COL_LFO1_RATE: return ModMatrix.T_LFO1_RATE;
		case COL_MIX: return ModMatrix.T_MIX;
		case COL_LEVEL: return ModMatrix.T_LEVEL;
		case COL_LFO2_DEPTH: return ModMatrix.T_LFO2_DEPTH;
		case COL_LFO2_RATE: return ModMatrix.T_LFO2_RATE;
		case COL_RESO1: return ModMatrix.T_RESO1;
		case COL_RESO2: return ModMatrix.T_RESO2;
		case COL_AMP_ATTACK: return ModMatrix.T_AMP_ATTACK;
		case COL_AMP_TIME: return ModMatrix.T_AMP_TIME;
		default: return -1;
		}
	}

	/** Whether a cell's depth turns over (Decision 1, 12): the LFOs ran
	 * upside down against their names everywhere but Pitch All and the
	 * cutoffs (Pitch 2's turn over with their bipolar half), Turing against
	 * its bars on Pitch All and the cutoffs. */
	public static boolean flips(final int col, final int row) {
		final boolean pitchOrCutoff = col == COL_PITCH_ALL || col == COL_CUTOFF1 || col == COL_CUTOFF2;
		if (row == ROW_LFO1 || row == ROW_LFO2) {
			return !pitchOrCutoff;
		}
		return row == ROW_TURING && pitchOrCutoff;
	}

	/** the bipolar sources (Pitch All's linear law converts by slope for them) */
	private static boolean bipolar(final int row) {
		return row == ROW_LFO1 || row == ROW_LFO2 || row == ROW_KEY || row == ROW_TURING;
	}

	/** Pitch 2's unipolar sources: LFO 1, LFO 2 and Turing entered as (x + 1) / 2 */
	public static boolean pitch2Unipolar(final int col, final int row) {
		return col == COL_PITCH2 && (row == ROW_LFO1 || row == ROW_LFO2 || row == ROW_TURING);
	}

	private static final float LN2X4 = (float) (4 * Math.log(2));

	/** Whether the cell's law changes with the slots (anything but a plain
	 * curve and a sign): Pitch All, and Pitch 2's unipolar sources. */
	public static boolean lawChanges(final int col, final int row) {
		return col == COL_PITCH_ALL || pitch2Unipolar(col, row);
	}

	/** The slot's effect (its VALXC) for a cell's effect {@code d} (after
	 * {@link #effect}, before any flip). Pitch 2's unipolar sources give
	 * the bipolar half here; the constant half is a Tune shift (migration). */
	public static float slotEffect(final int col, final int row, final float d) {
		float e = flips(col, row) ? -d : d;
		if (col == COL_PITCH_ALL) {
			e = bipolar(row) ? e / LN2X4 : (e <= -1f ? -1f : (float) (Math.log1p(e) / Math.log(2) / 4));
		}
		else if (pitch2Unipolar(col, row)) {
			e *= .5f;
		}
		return Math.max(-1f, Math.min(1f, e));
	}

	/** The cell's effect for a slot's effect (the inverse of {@link #slotEffect}; Pitch only approximately). */
	public static float cellEffect(final int col, final int row, final float e) {
		float d = e;
		if (col == COL_PITCH_ALL) {
			d = bipolar(row) ? e * LN2X4 : (float) (Math.pow(2, 4 * e) - 1);
		}
		else if (pitch2Unipolar(col, row)) {
			d *= 2f;
		}
		return flips(col, row) ? -d : d;
	}

	/** A depth value (0..1, centre ½) with quartic effect {@code e}: 0.5 + 0.5·sign(e)·|e|^¼. */
	public static float depthValue(final float e) {
		return .5f + .5f * Math.signum(e) * (float) Math.pow(Math.abs(Math.max(-1f, Math.min(1f, e))), .25);
	}

	/** A cell's value as the slot's stored depth. Quartic cells without a
	 * law change keep their value (or 1 − it, turned over), exactly. */
	public static float slotDepth(final int cell, final float v) {
		final int col = COL_OF[cell], row = ROW_OF[cell];
		if (!isPlainCell(cell) && !lawChanges(col, row)) {
			return flips(col, row) ? 1f - v : v;
		}
		return depthValue(slotEffect(col, row, effect(cell, v)));
	}

	/** A slot's stored depth as the cell's value (the old UI's view). */
	public static float cellValue(final int cell, final float w) {
		final int col = COL_OF[cell], row = ROW_OF[cell];
		if (!isPlainCell(cell) && !lawChanges(col, row)) {
			return flips(col, row) ? 1f - w : w;
		}
		final float c = (w - .5f) * 2f;
		final float d = cellEffect(col, row, Math.signum(c) * (c * c * c * c));
		final float clamped = Math.max(-1f, Math.min(1f, d));
		return isPlainCell(cell) ? .5f + .5f * clamped : depthValue(clamped);
	}

	// ---- patch format 22 → 23 ------------------------------------------

	/** What the conversion of one patch did (the audit's lines). */
	public static final class Report {
		/** slots written, routings dropped for lack of room */
		public int slots, dropped;
		public final java.util.List<String> lines = new java.util.ArrayList<>();
		/** Pitch conversions whose sound changes (not only the slope at the centre) */
		public final java.util.List<String> pitch = new java.util.ArrayList<>();
		/** routings the global LFOs' Depth rule changes (Decision 6) */
		public final java.util.List<String> global = new java.util.ArrayList<>();
		/** what didn't fit: "N routings didn't fit" on load */
		public String notice() {
			return dropped == 0 ? null : dropped + (dropped == 1 ? " routing didn't fit" : " routings didn't fit")
					+ " (patch format 23 has 12 slots)";
		}
	}

	private static final class Route {
		final int col, row, order;
		final int source, target;
		final float depth;
		Route(final int col, final int row, final int order, final int source, final int target, final float depth) {
			this.col = col;
			this.row = row;
			this.order = order;
			this.source = source;
			this.target = target;
			this.depth = depth;
		}
		float size() {
			final float c = (depth - .5f) * 2f;
			return Math.abs(c * c * c * c);
		}
	}

	/** pitch conversions further apart than this (cents, anywhere in the source's range) are listed as changes */
	public static final double PITCH_AUDIBLE_CENTS = 3;

	private static final String[] ROW_NAMES = { "LFO 1", "LFO 2", "Env 1", "Env 2", "Wheel", "Pressure", "Velocity", "Key", "Turing" };

	private static String cellName(final int col, final int row) {
		return ROW_NAMES[row] + " → " + COLUMN_NAMES[col];
	}

	/** an old cell's effect on Pitch All in cents at its source's ends (the linear factor) */
	private static String linearCents(final float d, final boolean bipolar) {
		final double up = 1200 * Math.log(1 + d) / Math.log(2);
		if (!bipolar) return String.format(java.util.Locale.ROOT, "%+.0f", up);
		final double down = 1 - d > 0 ? 1200 * Math.log(1 - d) / Math.log(2) : Double.NEGATIVE_INFINITY;
		return String.format(java.util.Locale.ROOT, "%+.0f / %+.0f", up, down);
	}

	/**
	 * Patch format 23: the grid's cells (format 22, {@code v}: a patch's
	 * assembled values) become slots; the 174 cells go to their defaults, the
	 * slots are written in column order, then row order (Pitch first, Amp Time
	 * last), at most 12, the deepest kept. Pitch 2's LFOs and Turing shift
	 * OSC 2's Tune by their constant half; a Turing line that only plays
	 * Pitch All with Chance 0 gets its steps rewritten. Returns what it did.
	 */
	public static Report toSlots(final float[] v) {
		final Report rep = new Report();
		final OscillatorMode m1 = P.selectedOscillatorMode(v[P.OSC_MODE]), m2 = P.selectedOscillatorMode(v[P.OSC2_MODE]);
		final java.util.List<Route> routes = new java.util.ArrayList<>();
		// Turing on a fixed line, feeding Pitch All alone: its steps take the law
		boolean turingLine = v[P.TURING_CHANCE] <= 0f && effect(GRID[COL_PITCH_ALL][ROW_TURING], v[GRID[COL_PITCH_ALL][ROW_TURING]]) != 0f;
		for (int c = 0; c < COLUMNS && turingLine; c++) {
			if (c != COL_PITCH_ALL && GRID[c][ROW_TURING] >= 0 && effect(GRID[c][ROW_TURING], v[GRID[c][ROW_TURING]]) != 0f) {
				turingLine = false;
			}
		}
		float tuneShift = 0; // semitones for OSC 2
		for (int c = 0; c < COLUMNS; c++) {
			for (int r = 0; r < ROWS; r++) {
				final int cell = GRID[c][r];
				if (cell < 0) continue;
				final float d = effect(cell, v[cell]);
				if (d == 0f) continue;
				final int t = target(c, r, m1, m2, v);
				if (t < 0) {
					rep.lines.add("not read by its engine, dropped: " + cellName(c, r));
					continue;
				}
				float w = slotDepth(cell, v[cell]);
				if (c == COL_PITCH_ALL && r == ROW_TURING && turingLine) {
					// step' = log2(1 − step · d) / 4 at depth +1: each step plays the ratio it played
					w = 1f;
					boolean clamped = false;
					for (int i = 0; i < P.TURING_STEP_COUNT; i++) {
						final float step = (v[P.TURING_STEP_FIRST + i] - .5f) * 2f;
						final double ratio = 1 - step * d;
						double s2 = ratio > 0 ? Math.log(ratio) / Math.log(2) / 4 : -1;
						if (s2 < -1 || s2 > 1) {
							clamped = true;
							s2 = Math.max(-1, Math.min(1, s2));
						}
						v[P.TURING_STEP_FIRST + i] = (float) (.5 + .5 * s2);
					}
					rep.lines.add("Turing line rewritten for the exponential pitch (Chance 0, Pitch All only)"
							+ (clamped ? ", steps clamped" : ""));
				}
				else if (c == COL_PITCH_ALL) {
					final boolean bi = bipolar(r);
					final float e = slotEffect(c, r, d);
					// the old factor 1 + dn · x, x the source as the new law reads it (Turing turned over)
					final float dn = flips(c, r) ? -d : d;
					final double cents = 1200 * 4 * e;
					final String was = linearCents(dn, bi);
					final String now = bi ? String.format(java.util.Locale.ROOT, "±%.0f", Math.abs(cents))
							: String.format(java.util.Locale.ROOT, "%+.0f", cents);
					// the largest difference between the old linear law and the new one over the source's range
					double dev = 0;
					for (int k = 0; k <= 100; k++) {
						final double x = bi ? -1 + k / 50.0 : k / 100.0;
						final double old = 1 + dn * x;
						final double was1 = old > 0 ? 1200 * Math.log(old) / Math.log(2) : -4800;
						dev = Math.max(dev, Math.abs(was1 - 1200 * 4 * e * x));
					}
					final String line = String.format(java.util.Locale.ROOT, "%s %.1f %%: %s cents, now %s (at most %.1f cents apart)",
							cellName(c, r), 100 * d, was, now, dev);
					// a few cents apart: the same sound
					if (dev > PITCH_AUDIBLE_CENTS) rep.pitch.add(line);
					else rep.lines.add("pitch, the same: " + line);
					if (!bi && d <= -1f) rep.lines.add("clamped at −4 octaves: " + cellName(c, r));
				}
				else if (pitch2Unipolar(c, r)) {
					final float amount = r == ROW_LFO1 ? v[P.MOD_AMOUNT_BASE] : r == ROW_LFO2 ? v[P.LFO2_AMOUNT_BASE] : 1f;
					tuneShift += 2 * 12 * amount * d;
					// a routed Depth moved the constant half too: a slot from each of its sources
					if (r != ROW_TURING) {
						final int depthCol = r == ROW_LFO1 ? COL_LFO1_DEPTH : COL_LFO2_DEPTH;
						for (int r2 = 0; r2 < ROWS; r2++) {
							final int dc = GRID[depthCol][r2];
							if (dc < 0 || r2 == ROW_LFO1 || r2 == ROW_LFO2) {
								if (dc >= 0 && effect(dc, v[dc]) != 0f) {
									rep.lines.add("Pitch 2's shift doesn't follow " + cellName(depthCol, r2) + " (an LFO on an LFO's Depth)");
								}
								continue;
							}
							final float da = effect(dc, v[dc]);
							if (da == 0f) continue;
							routes.add(new Route(c, r2, 1, source(r2), ModMatrix.T_PITCH2, depthValue(d * da / 2f)));
							rep.lines.add("added " + ROW_NAMES[r2] + " → Pitch 2 for " + cellName(depthCol, r2)
									+ " (Pitch 2's shift by " + ROW_NAMES[r] + ")");
						}
					}
				}
				if ((r == ROW_LFO1 || r == ROW_LFO2) && (c == COL_DELAY)) {
					final int depthCol = r == ROW_LFO1 ? COL_LFO1_DEPTH : COL_LFO2_DEPTH;
					for (int r2 = 0; r2 < ROWS; r2++) {
						final int dc = GRID[depthCol][r2];
						if (dc >= 0 && effect(dc, v[dc]) != 0f) {
							rep.global.add(cellName(c, r) + " no longer follows " + cellName(depthCol, r2));
						}
					}
				}
				if ((r == ROW_LFO1 || r == ROW_LFO2) && t == ModMatrix.oscTarget(c == COL_WAVE1 ? 1 : 2, P.OscillatorMode.EXITER, ModMatrix.K_EXC_EXCITE)) {
					final int depthCol = r == ROW_LFO1 ? COL_LFO1_DEPTH : COL_LFO2_DEPTH;
					for (int r2 = 0; r2 < ROWS; r2++) {
						final int dc = GRID[depthCol][r2];
						if (dc >= 0 && effect(dc, v[dc]) != 0f) {
							rep.global.add(cellName(c, r) + " (Excite) no longer follows " + cellName(depthCol, r2));
						}
					}
				}
				routes.add(new Route(c, r, 0, source(r), t, w));
			}
		}
		// OSC 2's Tune takes Pitch 2's constant half
		if (tuneShift != 0f) {
			final double cents = Math.round(((v[P.OSC2_TUNING] - .5f) * 2f) * 24) * 100.0
					+ effect(-1, v[P.OSC2_TUNING_FINE]) * 100.0 + tuneShift * 100.0;
			int semi = (int) Math.round(cents / 100);
			final int semiClamped = Math.max(-24, Math.min(24, semi));
			double fine = cents - semiClamped * 100;
			final boolean clamped = semi != semiClamped || Math.abs(fine) > 100;
			fine = Math.max(-100, Math.min(100, fine));
			v[P.OSC2_TUNING] = .5f + semiClamped / 48f;
			v[P.OSC2_TUNING_FINE] = depthValue((float) (fine / 100));
			rep.lines.add(String.format(java.util.Locale.ROOT, "OSC 2 Tune %+.2f semitones (Pitch 2's constant half)%s",
					tuneShift, clamped ? ", clamped at ±24 st + 100 cents" : ""));
		}
		// at most 12: the deepest
		if (routes.size() > ModMatrix.SLOTS) {
			final java.util.List<Route> bySize = new java.util.ArrayList<>(routes);
			bySize.sort((a, b) -> Float.compare(b.size(), a.size()));
			for (final Route gone : bySize.subList(ModMatrix.SLOTS, bySize.size())) {
				rep.lines.add(String.format(java.util.Locale.ROOT, "dropped (no slot left): %s %.1f %%",
						cellName(gone.col, gone.row), 100 * gone.size()));
				routes.remove(gone);
				rep.dropped++;
			}
		}
		routes.sort((a, b) -> a.col != b.col ? a.col - b.col : a.order != b.order ? a.order - b.order : a.row - b.row);
		clearSlots(v);
		for (int s = 0; s < routes.size(); s++) {
			final Route r = routes.get(s);
			v[ModMatrix.param(s, ModMatrix.F_SOURCE)] = ModMatrix.value(r.source);
			v[ModMatrix.param(s, ModMatrix.F_TARGET)] = ModMatrix.value(r.target);
			v[ModMatrix.param(s, ModMatrix.F_DEPTH)] = r.depth;
		}
		rep.slots = routes.size();
		for (int c = 0; c < COLUMNS; c++) {
			for (int r = 0; r < ROWS; r++) {
				if (GRID[c][r] >= 0) v[GRID[c][r]] = .5f;
			}
		}
		return rep;
	}

	/** Every slot empty: no source, no target, depth ½, no via, Invert off. */
	public static void clearSlots(final float[] v) {
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			v[ModMatrix.param(s, ModMatrix.F_SOURCE)] = 0f;
			v[ModMatrix.param(s, ModMatrix.F_TARGET)] = 0f;
			v[ModMatrix.param(s, ModMatrix.F_DEPTH)] = .5f;
			v[ModMatrix.param(s, ModMatrix.F_VIA)] = 0f;
			v[ModMatrix.param(s, ModMatrix.F_INVERT)] = 0f;
		}
	}

	/**
	 * The slots from the grid cells now in P, which the random patches and
	 * the JIT warm-up still write as their scratch (their picks and their
	 * random draws stay as they were). {@code whole}: as a patch's
	 * migration, OSC 2's Tune and the Turing steps too, and the cells back
	 * to neutral (random patches); else the slots alone, set as an edit
	 * would (the warm-up: the slots' fade runs too).
	 */
	public static void cellsToSlots(final boolean whole) {
		final float[] v = P.VAL.clone();
		toSlots(v);
		for (int i = P.SLOT_FIRST; i < P.SLOT_FIRST + ModMatrix.SLOTS * ModMatrix.FIELDS; i++) {
			if (whole) P.setNow(i, v[i]);
			else if (P.VAL[i] != v[i]) P.set(i, v[i]);
		}
		if (whole) {
			P.setNow(P.OSC2_TUNING, v[P.OSC2_TUNING]);
			P.setNow(P.OSC2_TUNING_FINE, v[P.OSC2_TUNING_FINE]);
			for (int i = 0; i < P.TURING_STEP_COUNT; i++) {
				P.setNow(P.TURING_STEP_FIRST + i, v[P.TURING_STEP_FIRST + i]);
			}
			for (int c = 0; c < COLUMNS; c++) {
				for (int r = 0; r < ROWS; r++) {
					if (GRID[c][r] >= 0) P.setNow(GRID[c][r], .5f);
				}
			}
		}
	}
}
