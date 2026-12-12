package de.privatepublic.pi.synth;

/**
 * The two parts of a patch the Init picker layers (patches/BANKING.md): the
 * OSC part, which belongs to an engine, and the style part, everything else.
 * Picking "Pad" on FM loads Init FM and lays the Pad template's style part
 * over it.
 *
 * <p>The OSC part is every parameter under {@code /osc/} except Mono and
 * Glide, plus the matrix depths on oscillator targets (Pitch 2, PW, Wave,
 * OSC 1·2, Ringmod, Noise), which mean something else on every engine. Pitch
 * All (vibrato, pitch drops) is the style's. Parameters without a path (the
 * Turing step values) are the style's too.
 *
 * <p>{@code tools/patches.py} reads the two lists below from this file: keep
 * them plain string literals.
 */
public final class PatchParts {

	/** Under /osc/ but the style's. */
	static final String[] STYLE_OSC_PATHS = { "/osc/gliderate", "/osc/mono" };

	/** Matrix targets (the path after /depth/) that are the OSC part's. */
	static final String[] OSC_DEPTH_TARGETS = {
		"pitch/2", "pw/1", "pw/2", "wave", "wave/1", "wave/2", "osc2vol", "ring", "noise", "am" };

	private static final boolean[] OSC = new boolean[P.PARAM_STORE_SIZE];
	static {
		for (int i = 0; i < OSC.length; i++) {
			OSC[i] = isOscPath(P.OSC_PATH[i]);
		}
	}

	private PatchParts() {}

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
		final int d = path.indexOf("/depth/");
		if (d >= 0) {
			final String target = path.substring(d + 7);
			for (String t : OSC_DEPTH_TARGETS) {
				if (t.equals(target)) {
					return true;
				}
			}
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
			if (!OSC[i]) {
				v[i] = style[i];
			}
		}
		if (styleBase[P.VOLUME] > 0) {
			v[P.VOLUME] = Math.min(1f, init[P.VOLUME] * style[P.VOLUME] / styleBase[P.VOLUME]);
		}
		return v;
	}
}
