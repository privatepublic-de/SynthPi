package de.privatepublic.pi.synth.comm;

import java.util.HashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.FancyParam;
import de.privatepublic.pi.synth.GridSlots;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * The old matrix UI on the slots (patch format 23, phase 1 of
 * patches/MODMATRIX.md): the grid's 174 cells stay as virtual parameters
 * under their old paths ({@link P#GRID_PATH}). A cell shows the slot with its
 * source and target (the Shape columns through the oscillators' engines and
 * Additive's picks) and no via, converted back onto the grid's curves and
 * signs ({@link GridSlots#cellValue}); a write updates that slot, takes a
 * free one, or clears it at the centre. With no slot free it is refused.
 * The views live in P's cell values ({@link P#setView}); the engine reads
 * none of them, and they are not stored with a patch.
 *
 * <p>What the grid can't show (the new sources, vias, global vias, slots on
 * another engine's controls) the old UI doesn't show. It goes with phase 2.
 */
public final class MatrixCompat {

	private MatrixCompat() {}

	private static final Logger log = LoggerFactory.getLogger(MatrixCompat.class);

	private static final HashMap<String, Integer> CELL_OF_PATH = new HashMap<>();
	static {
		for (int i = 0; i < P.PARAM_STORE_SIZE; i++) {
			if (P.GRID_PATH[i] != null) CELL_OF_PATH.put(P.GRID_PATH[i], i);
		}
	}

	/** The cell an old matrix path names, -1 for any other path. */
	public static int cellOf(final String path) {
		final Integer c = CELL_OF_PATH.get(path);
		return c == null ? -1 : c;
	}

	/** what each cell showed last ({@link #refresh}): NaN before the first */
	private static final float[] SENT = new float[P.PARAM_STORE_SIZE];
	static {
		java.util.Arrays.fill(SENT, Float.NaN);
	}

	private static int code(final int slot, final int field) {
		return ModMatrix.code(P.TARGET_VAL[ModMatrix.param(slot, field)]);
	}

	/** The slot a cell shows, -1 for none: its source and target, no via;
	 * where both Additive columns of an oscillator pick one control, the PW
	 * column shows the first such slot and the Wave column the second. */
	static int slotOf(final int cell) {
		final int col = GridSlots.columnOf(cell), row = GridSlots.rowOf(cell);
		final int target = targetOf(cell);
		if (target < 0) return -1;
		final int source = GridSlots.source(row);
		int skip = 0;
		final int osc = GridSlots.shapeOsc(col);
		if (osc > 0 && (col == GridSlots.COL_WAVE1 || col == GridSlots.COL_WAVE2)
				&& engine(osc) == P.OscillatorMode.ADDITIVE
				&& GridSlots.additivePick(P.TARGET_VAL, col) == GridSlots.additivePick(P.TARGET_VAL, osc == 1 ? GridSlots.COL_PW1 : GridSlots.COL_PW2)) {
			skip = 1;
		}
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			if (code(s, ModMatrix.F_SOURCE) == source && code(s, ModMatrix.F_TARGET) == target
					&& code(s, ModMatrix.F_VIA) == ModMatrix.S_NONE) {
				if (skip-- == 0) return s;
			}
		}
		return -1;
	}

	private static P.OscillatorMode engine(final int osc) {
		return P.selectedOscillatorMode(P.TARGET_VAL[osc == 1 ? P.OSC_MODE : P.OSC2_MODE]);
	}

	/** a cell's slot target now, -1 where the engine doesn't read it */
	private static int targetOf(final int cell) {
		return GridSlots.target(GridSlots.columnOf(cell), GridSlots.rowOf(cell), engine(1), engine(2), P.TARGET_VAL);
	}

	/** what a cell shows now: its slot's depth on the grid's curve, ½ for none */
	static float view(final int cell) {
		final int s = slotOf(cell);
		return s < 0 ? .5f : GridSlots.cellValue(cell, P.TARGET_VAL[ModMatrix.param(s, ModMatrix.F_DEPTH)]);
	}

	/**
	 * A write to a cell from the old UI or a learned CC. Returns false when
	 * refused (all 12 slots taken). The slot changes as a slot edit does:
	 * its depth ramps, new codes fade in.
	 */
	public static synchronized boolean write(final int cell, final float value) {
		if (!GridSlots.isCell(cell) || !(value >= 0f && value <= 1f)) return true;
		final int target = targetOf(cell);
		if (target < 0) return true; // a column the engine doesn't read: as before, nothing
		final boolean neutral = GridSlots.effect(cell, value) == 0f;
		int s = slotOf(cell);
		if (s >= 0) {
			if (neutral) {
				clear(s);
			}
			else {
				P.set(ModMatrix.param(s, ModMatrix.F_DEPTH), GridSlots.slotDepth(cell, value));
			}
			return true;
		}
		if (neutral) return true;
		for (s = 0; s < ModMatrix.SLOTS; s++) {
			if (code(s, ModMatrix.F_TARGET) == ModMatrix.T_NONE) break;
		}
		if (s == ModMatrix.SLOTS) {
			log.info("Matrix cell {} not routed: all {} slots are used", P.GRID_PATH[cell], ModMatrix.SLOTS);
			return false;
		}
		P.set(ModMatrix.param(s, ModMatrix.F_VIA), 0f);
		P.set(ModMatrix.param(s, ModMatrix.F_INVERT), 0f);
		P.set(ModMatrix.param(s, ModMatrix.F_SOURCE), ModMatrix.value(GridSlots.source(GridSlots.rowOf(cell))));
		P.set(ModMatrix.param(s, ModMatrix.F_TARGET), ModMatrix.value(target));
		P.set(ModMatrix.param(s, ModMatrix.F_DEPTH), GridSlots.slotDepth(cell, value));
		return true;
	}

	private static void clear(final int s) {
		P.set(ModMatrix.param(s, ModMatrix.F_TARGET), 0f);
		P.set(ModMatrix.param(s, ModMatrix.F_SOURCE), 0f);
		P.set(ModMatrix.param(s, ModMatrix.F_DEPTH), .5f);
		P.set(ModMatrix.param(s, ModMatrix.F_VIA), 0f);
		P.set(ModMatrix.param(s, ModMatrix.F_INVERT), 0f);
	}

	/**
	 * Additive's pick of a Shape column changes in the old UI: that column's
	 * slots (its sources on the control it picked, no via) move to the newly
	 * picked control, as the column's routings moved before. Call before the
	 * pick is set ({@code index}: ADD1_WAVE_DEST … ADD2_PW_DEST).
	 */
	public static synchronized void beforePick(final int index, final float newValue) {
		final int col = index == P.ADD1_WAVE_DEST ? GridSlots.COL_WAVE1 : index == P.ADD1_PW_DEST ? GridSlots.COL_PW1
				: index == P.ADD2_WAVE_DEST ? GridSlots.COL_WAVE2 : index == P.ADD2_PW_DEST ? GridSlots.COL_PW2 : -1;
		final int osc = GridSlots.shapeOsc(col);
		if (col < 0 || engine(osc) != P.OscillatorMode.ADDITIVE) return;
		final int now = Math.max(0, Math.min(5, Math.round(newValue * 5)));
		final int[] slots = new int[GridSlots.ROWS];
		for (int r = 0; r < GridSlots.ROWS; r++) {
			slots[r] = GridSlots.GRID[col][r] < 0 ? -1 : slotOf(GridSlots.GRID[col][r]);
		}
		for (final int s : slots) {
			if (s >= 0) P.set(ModMatrix.param(s, ModMatrix.F_TARGET), ModMatrix.value(ModMatrix.oscTarget(osc, P.OscillatorMode.ADDITIVE, now)));
		}
	}

	/**
	 * The cells whose view changed since the last call (all of them with
	 * {@code all}), as value and label messages; their views go into P.
	 */
	public static synchronized String refresh(final boolean all) {
		final StringBuilder b = new StringBuilder();
		for (int c = 0; c < GridSlots.COLUMNS; c++) {
			for (int r = 0; r < GridSlots.ROWS; r++) {
				final int cell = GridSlots.GRID[c][r];
				if (cell < 0) continue;
				final float v = view(cell);
				if (!all && v == SENT[cell]) continue;
				SENT[cell] = v;
				P.setView(cell, v);
				final String path = P.GRID_PATH[cell];
				b.append(path).append('=').append(v).append('\n');
				b.append("/label").append(path).append('=').append(FancyParam.valueOf(cell)).append('\n');
			}
		}
		return b.toString();
	}
}
