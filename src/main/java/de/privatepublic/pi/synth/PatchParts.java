package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * The two parts of a patch the Init picker layers (patches/BANKING.md): the
 * OSC part, which belongs to an engine, and the style part, everything else.
 * Picking "Pad" on FM loads Init FM and lays the Pad template's style part
 * over it.
 *
 * <p>The OSC part is every parameter under {@code /osc/} except Mono and
 * Glide, plus the modulation slots aimed at oscillator targets (Pitch 1,
 * Pitch 2, Level 1, Level 2, OSC 1·2, Ringmod, Noise and every engine's own controls), which
 * mean something else on every engine. Pitch (vibrato, pitch drops) is the
 * style's. Parameters without a path (the Turing step values) are the
 * style's too.
 *
 * <p>{@code tools/patches.py} reads the two lists below from this file: keep
 * them plain literals.
 */
public final class PatchParts {

	/** Under /osc/ but the style's. */
	static final String[] STYLE_OSC_PATHS = { "/osc/gliderate", "/osc/mono", "/osc/unison", "/osc/unison/detune" };

	/** Slot targets (ModMatrix codes) that are the OSC part's, with every
	 * engine target (codes OSC1_BASE up to GLOBAL_BASE). */
	static final int[] OSC_SLOT_TARGETS = { 2, 3, 4, 5, 27, 28, 29 };

	/** Whether a slot aimed at {@code target} (a code) is the OSC part's. */
	public static boolean isOscTarget(final int target) {
		if (target >= ModMatrix.OSC1_BASE && target < ModMatrix.GLOBAL_BASE) return true;
		for (final int t : OSC_SLOT_TARGETS) {
			if (t == target) return true;
		}
		return false;
	}

	private static final boolean[] OSC = new boolean[P.PARAM_STORE_SIZE];
	static {
		for (int i = 0; i < OSC.length; i++) {
			OSC[i] = isOscPath(P.OSC_PATH[i]);
		}
	}

	private PatchParts() {}

	private static boolean isSlot(final int index) {
		return index >= P.SLOT_FIRST && index < P.SLOT_FIRST + ModMatrix.SLOTS * ModMatrix.FIELDS;
	}

	private static void copySlot(final float[] from, final int fs, final float[] to, final int ts) {
		for (int f = 0; f < ModMatrix.FIELDS; f++) {
			to[ModMatrix.param(ts, f)] = from[ModMatrix.param(fs, f)];
		}
	}

	/** Whether parameter {@code index} belongs to the engine (the OSC part). */
	public static boolean isOscPart(int index) {
		return index >= 0 && index < OSC.length && OSC[index];
	}

	static boolean isOscPath(String path) {
		if (path == null) {
			return false;
		}
		if (path.startsWith("/osc/")) {
			for (String s : STYLE_OSC_PATHS) {
				if (s.equals(path)) {
					return false;
				}
			}
			return true;
		}
		return false;
	}

	/**
	 * A style over an engine's Init: the Init's OSC part, the style's
	 * everything else. Volume is where the Inits are levelled against each
	 * other, so the style's Volume counts relative to Init VA's
	 * ({@code styleBase}): gain is v⁴, so an equal ratio is an equal dB
	 * offset. Capped at 1 (Init Exciter has no headroom).
	 */
	public static float[] layer(float[] init, float[] style, float[] styleBase) {
		final float[] v = init.clone();
		for (int i = 0; i < v.length; i++) {
			if (!OSC[i] && !isSlot(i)) {
				v[i] = style[i];
			}
		}
		// the slots: the style's own keep their numbers (slots 1 and 2 stay the
		// default CCs'), the Init's OSC slots fill the free ones, 12 at most
		GridSlots.clearSlots(v);
		final boolean[] taken = new boolean[ModMatrix.SLOTS];
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			final int t = ModMatrix.code(style[ModMatrix.param(s, ModMatrix.F_TARGET)]);
			if (t != ModMatrix.T_NONE && !isOscTarget(t)) {
				copySlot(style, s, v, s);
				taken[s] = true;
			}
		}
		int free = 0;
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			final int t = ModMatrix.code(init[ModMatrix.param(s, ModMatrix.F_TARGET)]);
			if (t == ModMatrix.T_NONE || !isOscTarget(t)) continue;
			while (free < ModMatrix.SLOTS && taken[free]) free++;
			if (free == ModMatrix.SLOTS) break;
			copySlot(init, s, v, free);
			taken[free] = true;
		}
		if (styleBase[P.VOLUME] > 0) {
			v[P.VOLUME] = Math.min(1f, init[P.VOLUME] * style[P.VOLUME] / styleBase[P.VOLUME]);
		}
		return v;
	}
}
