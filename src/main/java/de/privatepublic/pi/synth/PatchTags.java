package de.privatepublic.pi.synth;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Patch tags (PLAN.md §2a in patches/triage-2026-12-04.zip): a fixed vocabulary in three hand-set
 * facets plus tags derived from the parameters.
 *
 * <ul>
 *   <li><b>Type</b>: one or two per patch, equal: the patch browser lists
 *       a patch under each. Stored first; the first only breaks ties in
 *       the server's sort (patches without a slot).</li>
 *   <li><b>Character</b> and <b>Behaviour</b>: any number.</li>
 *   <li><b>Automatic</b> (engine, Mono, Glide): computed from the patch's
 *       values and never stored, so they can't go stale.</li>
 * </ul>
 *
 * Patches without a {@code tags} array (every patch saved before tags) get
 * one Type tag from their old {@code category}.
 */
public final class PatchTags {

	private PatchTags() {}

	public static final String[] TYPE = {
		"Bass", "Lead", "Pad", "Synth", "Keys", "Organ", "Pluck", "Bell",
		"Perc", "Brass", "Strings", "Voice", "FX", "Template" };
	public static final String[] CHARACTER = {
		"Bright", "Dark", "Warm", "Clean", "Dirty", "Metallic", "Airy", "Hollow" };
	public static final String[] BEHAVIOUR = {
		"Punchy", "Slow", "Evolving", "Expressive", "Rhythmic" };
	public static final String[] ENGINE = Arrays.stream(P.OscillatorMode.values()).filter(P.OscillatorMode::sounds).map(P.OscillatorMode::label).toArray(String[]::new); // as on the OSC page's Mode buttons
	public static final String MONO = "Mono";
	public static final String GLIDE = "Glide";

	public static final int MAX_TYPES = 2;

	/** Glide time (seconds, = VALX of the glide rate) from which a patch
	 * counts as gliding. Shorter glides are inaudible. */
	static final float GLIDE_MIN_SECONDS = 0.02f;

	public static final String[] NONE = new String[0];

	/** The pre-tags category → Type tag. WHATEVER and unknown → no tag. */
	static String typeForCategory(String category) {
		if (category == null) return null;
		switch (category) {
			case "POLY": return "Synth";
			case "PAD": return "Pad";
			case "LEAD": return "Lead";
			case "BASS": return "Bass";
			case "KEYS": return "Keys";
			case "VOX": return "Voice";
			case "EFFECTS": case "FX": return "FX";
			case "PERC": return "Perc";
			case "PLUCKED": return "Pluck";
			default: return null;
		}
	}

	/** The hand-set tags of a stored patch (or recent.json), normalised. */
	public static String[] of(JSONObject patch) {
		final JSONArray a = patch.optJSONArray("tags");
		if (a != null) {
			final String[] in = new String[a.length()];
			for (int i = 0; i < a.length(); i++) {
				in[i] = a.optString(i, "");
			}
			return normalise(in);
		}
		final String t = typeForCategory(patch.optString("category", null));
		return t == null ? NONE : new String[] { t };
	}

	/**
	 * Only known hand-set tags, in canonical spelling, no duplicates: Type
	 * tags first in the given order (at most {@link #MAX_TYPES}), then the
	 * others in vocabulary order. Automatic tags are dropped.
	 */
	public static String[] normalise(String[] in) {
		final List<String> types = new ArrayList<>();
		final boolean[] other = new boolean[CHARACTER.length + BEHAVIOUR.length];
		for (String s : in) {
			if (s == null) continue;
			final String t = canonical(TYPE, s);
			if (t != null) {
				if (!types.contains(t) && types.size() < MAX_TYPES) types.add(t);
				continue;
			}
			final int c = indexOf(CHARACTER, s);
			if (c >= 0) { other[c] = true; continue; }
			final int b = indexOf(BEHAVIOUR, s);
			if (b >= 0) other[CHARACTER.length + b] = true;
		}
		final List<String> out = new ArrayList<>(types);
		for (int i = 0; i < CHARACTER.length; i++) if (other[i]) out.add(CHARACTER[i]);
		for (int i = 0; i < BEHAVIOUR.length; i++) if (other[CHARACTER.length + i]) out.add(BEHAVIOUR[i]);
		return out.toArray(NONE);
	}

	/** The primary type (first Type tag) or "" for an untyped patch. */
	public static String primary(String[] tags) {
		return tags.length > 0 && indexOf(TYPE, tags[0]) >= 0 ? tags[0] : "";
	}

	/** Sort key of the primary type: vocabulary order, untyped last. */
	public static int typeRank(String[] tags) {
		final int i = indexOf(TYPE, primary(tags));
		return i < 0 ? TYPE.length : i;
	}

	/** Tags following from a patch's (migrated) parameter values. */
	public static String[] derived(float[] v) {
		final List<String> out = new ArrayList<>(4);
		final P.OscillatorMode osc1 = P.selectedOscillatorMode(v[P.OSC_MODE]), osc2 = P.selectedOscillatorMode(v[P.OSC2_MODE]);
		if (osc1.sounds()) out.add(osc1.label());
		if (osc2 != osc1 && osc2.sounds()) out.add(osc2.label()); // a mixed patch carries both; Off is no engine tag
		if (v[P.OSC_MONO] > 0) out.add(MONO);
		final float g = v[P.OSC_GLIDE_RATE];
		if (g * g * g * g >= GLIDE_MIN_SECONDS) out.add(GLIDE); // VALX
		return out.toArray(NONE);
	}

	/** The vocabulary for the UI: hand-set facets and the automatic tags. */
	public static JSONObject vocabulary() {
		final JSONObject o = new JSONObject();
		o.put("type", new JSONArray(Arrays.asList(TYPE)));
		o.put("character", new JSONArray(Arrays.asList(CHARACTER)));
		o.put("behaviour", new JSONArray(Arrays.asList(BEHAVIOUR)));
		final List<String> auto = new ArrayList<>(Arrays.asList(ENGINE));
		auto.add(MONO);
		auto.add(GLIDE);
		o.put("auto", new JSONArray(auto));
		o.put("maxtypes", MAX_TYPES);
		return o;
	}

	private static String canonical(String[] vocab, String s) {
		final int i = indexOf(vocab, s);
		return i < 0 ? null : vocab[i];
	}

	private static int indexOf(String[] vocab, String s) {
		final String k = s.trim().toLowerCase(Locale.ROOT);
		for (int i = 0; i < vocab.length; i++) {
			if (vocab[i].toLowerCase(Locale.ROOT).equals(k)) return i;
		}
		return -1;
	}
}
