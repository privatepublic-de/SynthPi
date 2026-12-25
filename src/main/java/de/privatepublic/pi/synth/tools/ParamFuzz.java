package de.privatepublic.pi.synth.tools;

import de.privatepublic.pi.synth.sample.SampleLibrary;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

import javax.sound.midi.ShortMessage;

import org.json.JSONArray;

import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.FmWaves;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * Robustness fuzzer: plays parameter settings through the real engine,
 * offline, and looks for settings that break it.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.ParamFuzz [--phase P] [--seed N]
 *     [--random N] [--live N] [--long N] [--hold SECONDS] [--match TEXT]
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.ParamFuzz --set /path=value,/path=value [--hold SECONDS]
 * </pre>
 *
 * Phases ({@code --phase}, default all):
 * <ul>
 * <li>single: every parameter alone at 0, ½ and 1, on the defaults and on
 * the first factory patch of each engine, and on patches made up to use all
 * of FM (OSC 1 into OSC 2's too), West and Modal</li>
 * <li>random: whole random patches, half the values at 0 or 1, any two
 * engines, slots on sources and targets that exist; each broken
 * one is shrunk to the few parameters it needs to break</li>
 * <li>live: a chord held while random parameters jump every buffer (engine,
 * filter type, routing, delay type switched mid-note)</li>
 * <li>range: values the UI never sends (below 0, above 1, NaN, infinity),
 * through {@link P#set} while playing and in a loaded patch</li>
 * <li>long: random patches held 30 s, for slow divergence</li>
 * </ul>
 *
 * Every run plays a phrase: a 7-note chord on 6 voices (velocity 127 and
 * 1) held {@code --hold} seconds with bend up and down, wheel and pressure
 * full, then notes 0 and 127. A run is broken if it throws, puts out a
 * non-finite sample, goes above 10⁴ × full scale anywhere inside, keeps
 * growing (holds of 10 s and more: the loudest stage in the last quarter of
 * the hold above 4 × the first, and above 4 × full scale, and still so when
 * played again with a hold {@link #RECHECK_HOLDS} times as long), or if the same
 * engine doesn't play a clean note after the defaults are loaded again
 * (state poisoned until restart). Loud but bounded sounds are listed as
 * "hot" and slow renders as "slow", without failing the run. Exit code 1 if
 * any run broke.
 */
public final class ParamFuzz {

	/** A stage level above this (× full scale, before the soft clip) is listed as hot. */
	private static final float HOT = 64f;
	/** Growth over a long hold that counts as divergence, and the level it must reach. */
	private static final float GROWTH = 4f, GROWTH_MIN = 4f;
	/** A run that grows over its hold is played again with a hold this many
	 * times as long, and is broken only if it still grows there: a slow fill-up
	 * (a long delay with high feedback, an endless tape loop saturating at its
	 * ceiling, a Turing line landing on resonant steps) takes longer than 30 s
	 * to reach its level, then holds it. */
	private static final int RECHECK_HOLDS = 4;
	/** Holds at least this long are judged for growth (shorter ones change wheel and pressure inside the windows). */
	private static final int GROWTH_HOLD_MS = 10000;
	/** No sound reaches this inside the engine (× full scale): exploded, whatever the hold. */
	private static final float EXPLODED = 1e4f;
	/** Render time above this factor times the median is listed as slow. */
	private static final double SLOW_FACTOR = 3;

	private static final int N = P.SAMPLE_BUFFER_SIZE;
	private static final double BUF_MS = N * 1000.0 / P.SAMPLE_RATE_HZ;
	private static final FloatBuffer L = FloatBuffer.allocate(N), R = FloatBuffer.allocate(N);
	private static final List<FloatBuffer> BUFS = List.of(L, R);

	/** Chord hold time. */
	private static int holdMs = 1000;
	/** set while a run is played again with a longer hold: that one isn't rechecked */
	private static boolean rechecking = false;
	/** Only runs whose label contains this (to look at one case). */
	private static String match = null;
	private static final List<Double> TIMES = new ArrayList<>();

	static final class Result {
		String label;
		boolean skipped;
		float[] values;
		String exception;
		long nonFinite;
		final float[] stage = new float[AnalogSynth.STAGE_NAMES.length];
		float peak, early, late;
		double renderMs;
		String recovery; // null = fine

		boolean longHold;
		/** the same run with a {@link #RECHECK_HOLDS} times longer hold, made when this one grew */
		Result recheck;
		boolean grows() { return longHold && late > GROWTH_MIN && late > GROWTH * Math.max(early, 0.25f); }
		boolean diverging() { return grows() && (recheck == null || recheck.grows()); }
		boolean exploded() { return peak > EXPLODED; }
		boolean bad() { return !skipped && (exception != null || nonFinite > 0 || exploded() || diverging() || recovery != null
				|| (recheck != null && recheck.bad())); }
		boolean hot() { return !skipped && peak > HOT; }

		String problems() {
			final List<String> p = new ArrayList<>();
			if (exception != null) p.add("exception " + exception);
			if (nonFinite > 0) p.add("non-finite output");
			if (exploded() && nonFinite == 0) p.add("exploded");
			if (diverging()) p.add("diverging");
			if (recovery != null) p.add("no recovery: " + recovery);
			if (recheck != null && recheck.bad() && !diverging()) p.add("×" + RECHECK_HOLDS + " hold: " + recheck.problems());
			return String.join(", ", p);
		}

		String levels() {
			final StringBuilder b = new StringBuilder(String.format(Locale.ROOT, "hold %.3g → %.3g |", early, late));
			for (int i = 0; i < stage.length; i++) b.append(String.format(Locale.ROOT, " %s %.3g", AnalogSynth.STAGE_NAMES[i], stage[i]));
			if (recheck != null) b.append(String.format(Locale.ROOT, " | ×%d hold %.3g → %.3g", RECHECK_HOLDS, recheck.early, recheck.late));
			return b.toString();
		}
	}

	interface Automation { void apply(int buffer, Random rnd); }

	public static void main(String[] args) throws Exception {
		long seed = 1;
		int randomRuns = 400, liveRuns = 150, longRuns = 60;
		String phase = "all";
		float[] custom = null;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
			case "--seed": seed = Long.parseLong(args[++i]); break;
			case "--random": randomRuns = Integer.parseInt(args[++i]); break;
			case "--live": liveRuns = Integer.parseInt(args[++i]); break;
			case "--long": longRuns = Integer.parseInt(args[++i]); break;
			case "--phase": phase = args[++i]; break;
			case "--match": match = args[++i]; break;
			case "--hold": holdMs = (int) (Double.parseDouble(args[++i]) * 1000); break;
			case "--set":
				custom = P.defaultValues().clone();
				for (String e : args[++i].split(",")) {
					final String[] kv = e.split("=");
					final int ix = indexOf(kv[0]);
					if (ix < 0) { System.err.println("unknown parameter " + kv[0]); System.exit(2); }
					custom[ix] = Float.parseFloat(kv[1]);
				}
				break;
			default: System.err.println("unknown option " + args[i]); System.exit(2);
			}
		}
		P.POLYPHONY = 6; // the Pi's setting
		WaveTables.init();
		SampleLibrary.setSynchronous(true); // a render hears its samples from the start
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		LFO.init();
		final float[] defaults = P.defaultValues().clone();
		for (int i = 0; i < 3; i++) run("warm", defaults, null, new Random(0)); // JIT

		if (custom != null) {
			final Result r = run("custom", custom, null, new Random(0));
			System.out.println((r.bad() ? r.problems() : "ok") + "  " + r.levels());
			System.exit(r.bad() ? 1 : 0);
		}

		final Map<String, float[]> bases = new LinkedHashMap<>();
		bases.put("defaults", defaults);
		bases.putAll(enginePatches());
		final boolean every = phase.equals("all");
		final List<Result> all = new ArrayList<>();

		if (every || phase.equals("single")) {
			final List<Result> rs = new ArrayList<>();
			for (Map.Entry<String, float[]> b : bases.entrySet()) {
				for (int ix = 0; ix < P.PARAM_STORE_SIZE; ix++) {
					if (ix == P.CHORUS_LFO_RATE || ix == P.CHORUS_LFO_TYPE) continue;
					for (float x : new float[] { 0f, 0.5f, 1f }) {
						final float[] v = b.getValue().clone();
						v[ix] = x;
						rs.add(run("single " + b.getKey() + " " + name(ix) + "=" + x, v, null, new Random(ix)));
					}
				}
			}
			report("single", rs);
			all.addAll(rs);
		}
		if (every || phase.equals("random")) {
			final List<Result> rs = new ArrayList<>();
			final Random rnd = new Random(seed);
			for (int r = 0; r < randomRuns; r++) {
				rs.add(run("random #" + r, randomPatch(rnd, defaults), null, new Random(seed + r)));
			}
			report("random", rs);
			shrinkAll(rs, defaults);
			all.addAll(rs);
		}
		if (every || phase.equals("live")) {
			final List<Result> rs = new ArrayList<>();
			final Random rnd = new Random(seed * 31);
			final float[][] baseList = bases.values().toArray(new float[0][]);
			for (int r = 0; r < liveRuns; r++) {
				final float[] v = r % 2 == 0 ? baseList[r / 2 % baseList.length] : randomPatch(rnd, defaults);
				final int perBuffer = 1 + rnd.nextInt(8);
				rs.add(run("live #" + r + " (" + perBuffer + " changes/buffer)", v, (buf, rr) -> {
					for (int k = 0; k < perBuffer; k++) {
						final int ix = rr.nextInt(P.PARAM_STORE_SIZE);
						P.set(ix, isCode(ix) ? randomCode(ix, rr, P.TARGET_VAL) : rr.nextBoolean() ? (rr.nextBoolean() ? 0f : 1f) : rr.nextFloat());
					}
				}, new Random(seed * 7 + r)));
			}
			report("live", rs);
			all.addAll(rs);
		}
		if (every || phase.equals("range")) {
			final List<Result> rs = new ArrayList<>();
			final float[] odd = { -1f, -0.001f, 1.001f, 2f, 127f, 1e30f, -1e30f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY };
			for (int ix = 0; ix < P.PARAM_STORE_SIZE; ix++) {
				if (ix == P.CHORUS_LFO_RATE || ix == P.CHORUS_LFO_TYPE) continue;
				for (float x : odd) {
					final int fix = ix;
					rs.add(run("range set " + name(ix) + "=" + x, defaults, (buf, rr) -> { if (buf == 2) P.set(fix, x); }, new Random(ix)));
					final float[] v = defaults.clone();
					v[ix] = x;
					rs.add(run("range patch " + name(ix) + "=" + x, v, null, new Random(ix)));
				}
			}
			// OSC 1 into OSC 2's FM is read by FM alone, the slots only where one is routed
			for (Map.Entry<String, float[]> b : bases.entrySet()) {
				if (!b.getKey().startsWith("FM fed")) continue;
				for (int ix : new int[] { P.FM2_OSC1, P.FM2_AMOUNT, P.FM2_FEEDBACK, ModMatrix.param(0, ModMatrix.F_SOURCE),
						ModMatrix.param(0, ModMatrix.F_TARGET), ModMatrix.param(0, ModMatrix.F_DEPTH), ModMatrix.param(0, ModMatrix.F_VIA) }) {
					for (float x : odd) {
						rs.add(run("range set " + b.getKey() + " " + name(ix) + "=" + x, b.getValue(), (buf, rr) -> { if (buf == 2) P.set(ix, x); }, new Random(ix)));
						final float[] v = b.getValue().clone();
						v[ix] = x;
						rs.add(run("range patch " + b.getKey() + " " + name(ix) + "=" + x, v, null, new Random(ix)));
					}
				}
			}
			report("range", rs);
			all.addAll(rs);
		}
		if (every || phase.equals("long")) {
			final List<Result> rs = new ArrayList<>();
			final int keep = holdMs;
			holdMs = Math.max(holdMs, 30000);
			final Random rnd = new Random(seed * 131);
			final float[][] baseList = bases.values().toArray(new float[0][]);
			for (float[] b : baseList) rs.add(run("long base " + P.selectedOscillatorMode(b[P.OSC_MODE]), b, null, new Random(0)));
			for (int r = 0; r < longRuns; r++) {
				rs.add(run("long #" + r, randomPatch(rnd, defaults), null, new Random(seed + r)));
			}
			report("long (" + holdMs / 1000 + " s)", rs);
			shrinkAll(rs, defaults);
			holdMs = keep;
			all.addAll(rs);
		}
		final long bad = all.stream().filter(Result::bad).count();
		System.out.printf(Locale.ROOT, "%n%d runs, %d broken%n", all.stream().filter(r -> !r.skipped).count(), bad);
		System.exit(bad > 0 ? 1 : 0);
	}

	private static float[] randomPatch(Random rnd, float[] defaults) {
		final float[] v = defaults.clone();
		for (int i = 0; i < v.length; i++) {
			final double p = rnd.nextDouble();
			v[i] = p < 0.25 ? 0f : p < 0.5 ? 1f : rnd.nextFloat();
		}
		v[P.OSC_MODE] = randomCode(P.OSC_MODE, rnd, v);
		v[P.OSC2_MODE] = randomCode(P.OSC2_MODE, rnd, v);
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			for (int field : new int[] { ModMatrix.F_SOURCE, ModMatrix.F_TARGET, ModMatrix.F_VIA }) {
				final int ix = ModMatrix.param(s, field);
				v[ix] = randomCode(ix, rnd, v);
			}
		}
		return v;
	}

	/** Whether a parameter stores a code or an engine: a random float (or 0
	 * and 1) there is no routing at all, and mostly VA or Off. */
	private static boolean isCode(int ix) {
		if (ix == P.OSC_MODE || ix == P.OSC2_MODE) return true;
		final int field = (ix - P.SLOT_FIRST) % ModMatrix.FIELDS;
		return ix >= P.SLOT_FIRST && ix < P.SLOT_FIRST + ModMatrix.SLOTS * ModMatrix.FIELDS
			&& (field == ModMatrix.F_SOURCE || field == ModMatrix.F_TARGET || field == ModMatrix.F_VIA);
	}

	/** Any engine; any source, every third time none; every third via; any
	 * target, half of them a control of the engines in {@code v}. */
	private static float randomCode(int ix, Random rnd, float[] v) {
		final P.OscillatorMode[] engines = P.OscillatorMode.values();
		if (ix == P.OSC_MODE || ix == P.OSC2_MODE) return P.modeValue(engines[rnd.nextInt(engines.length)]);
		final int field = (ix - P.SLOT_FIRST) % ModMatrix.FIELDS;
		if (field == ModMatrix.F_SOURCE) return rnd.nextInt(3) == 0 ? 0 : ModMatrix.value(1 + rnd.nextInt(ModMatrix.SOURCES - 1));
		if (field == ModMatrix.F_VIA) return rnd.nextInt(3) > 0 ? 0 : ModMatrix.value(1 + rnd.nextInt(ModMatrix.SOURCES - 1));
		final boolean own = rnd.nextBoolean();
		final int[] fit = java.util.stream.IntStream.rangeClosed(1, ModMatrix.CODE_MAX).filter(ModMatrix::isKnownTarget)
			.filter(c -> ModMatrix.oscOf(c) == 0 ? !own
				: P.selectedOscillatorMode(v[ModMatrix.oscOf(c) == 1 ? P.OSC_MODE : P.OSC2_MODE]).ordinal() == ModMatrix.engineOf(c)).toArray();
		return fit.length == 0 ? 0 : ModMatrix.value(fit[rnd.nextInt(fit.length)]);
	}

	/** One factory patch of each engine, the first in the bank. */
	private static Map<String, float[]> enginePatches() throws Exception {
		final Map<String, float[]> m = new LinkedHashMap<>();
		// from the jar: by path, a run from another folder silently lost every base but the defaults
		final JSONArray a;
		try (InputStream in = ParamFuzz.class.getResourceAsStream("/factory-patches.json")) {
			a = new JSONArray(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
		for (int i = 0; i < a.length(); i++) {
			final float[] v = PresetHandler.valuesOf(a.getJSONObject(i));
			m.putIfAbsent(P.selectedOscillatorMode(v[P.OSC_MODE]).name(), v);
		}
		// an engine without a factory patch (FM, voiced later): a made-up one
		// that uses all of it, so the single, live and long phases cover it
		if (!m.containsKey(P.OscillatorMode.FM.name())) {
			final float[] v = P.defaultValues().clone();
			v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.FM);
			v[P.AMP_ENV_S] = 1;
			v[P.FM1_AMOUNT] = .6f;
			v[P.FM2_AMOUNT] = .8f;
			v[P.FM1_RATIO] = FmOscillator.ratioValue(2);
			v[P.FM2_RATIO] = FmOscillator.ratioValue(7);
			v[P.FM1_FEEDBACK] = .5f;
			v[P.FM2_MODWAVE] = FmWaves.value(FmWaves.SQUARE);
			v[P.FM1_CARWAVE] = FmWaves.value(FmWaves.LOGSAW);
			v[P.FM1_CONTOUR] = .25f;
			v[P.FM2_CONTOUR] = .8f;
			v[P.FM1_KEY] = .7f;
			v[P.FM2_KEY] = .3f;
			v[P.FM2_OSC1] = .1f;
			m.put(P.OscillatorMode.FM.name(), v);
		}
		// West: its Init is gentle; one that uses all of it beside it (deep
		// FM through zero, a saw and a triangle, full fold, ring, OSC 1 as
		// OSC 2's modulator, a free rate, Contour both ways)
		{
			final float[] v = P.defaultValues().clone();
			v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.WEST);
			v[P.AMP_ENV_S] = 1;
			v[P.WEST1_INDEX] = .7f;
			v[P.WEST2_INDEX] = .9f;
			v[P.WEST1_MODWAVE] = 1;
			v[P.WEST2_MODWAVE] = .5f;
			v[P.WEST1_TIMBRE] = .8f;
			v[P.WEST2_TIMBRE] = 1;
			v[P.WEST1_SYM] = .2f;
			v[P.WEST2_SYM] = .9f;
			v[P.WEST1_AM] = .5f;
			v[P.WEST2_AM] = 1;
			v[P.WEST1_RATIO] = WestOscillator.freeValue(5);
			v[P.WEST2_RATIO] = WestOscillator.ratioValue(7);
			v[P.WEST1_CONTOUR] = .25f;
			v[P.WEST2_CONTOUR] = .8f;
			v[P.WEST2_MODSRC] = 1;
			m.put(P.OscillatorMode.WEST.name() + " deep", v);
		}
		// Modal (OSC 2's alone): a long ring and a bright body, bowed, beside
		// an FM OSC 1; and one driven by OSC 1 at its narrowest Width (the
		// highest Q it allows)
		{
			final float[] v = P.defaultValues().clone();
			v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.FM);
			v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.MODAL);
			v[P.AMP_ENV_S] = 1;
			v[P.MODAL2_EXCITER] = ModalOscillator.exciterValue(ModalOscillator.BOW, true);
			v[P.MODAL2_DAMPING] = .05f; // a long ring (up = more damping)
			v[P.MODAL2_BRIGHTNESS] = 1;
			v[P.MODAL2_GEOMETRY] = .27f;
			v[P.MODAL2_META] = 1;
			v[P.MODAL2_CONTOUR] = .8f;
			m.put(P.OscillatorMode.MODAL.name() + " deep", v);
			final float[] w = v.clone();
			w[P.OSC_MODE] = P.modeValue(P.OscillatorMode.BLEP);
			w[P.MODAL2_EXCITER] = ModalOscillator.exciterValue(ModalOscillator.EXT, true);
			w[P.MODAL2_GEOMETRY] = .8f;
			w[P.MODAL2_META] = 0;
			w[P.MODAL2_CONTOUR] = .25f;
			m.put(P.OscillatorMode.MODAL.name() + " driven", w);
		}
		// OSC 1 into OSC 2's FM (four operators), into the modulator and into
		// the carrier, from an FM pair, a string (its ×4 undone), grains and a
		// body; synced, fed back, pointy waves, the feed swept by slots
		m.put("FM fed by FM", fed(P.OscillatorMode.FM, 0));
		m.put("FM fed by Exciter", fed(P.OscillatorMode.EXITER, 1));
		m.put("FM fed by Granular", fed(P.OscillatorMode.GRANULAR, 0));
		m.put("FM fed by Modal", fed(P.OscillatorMode.MODAL, 1));
		return m;
	}

	private static float[] fed(P.OscillatorMode osc1, float feed) {
		final float[] v = P.defaultValues().clone();
		v[P.OSC_MODE] = P.modeValue(osc1);
		v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.FM);
		v[P.AMP_ENV_S] = 1;
		v[P.OSC1_LEVEL] = feed == 0 ? 0 : v[P.OSC1_LEVEL]; // unheard, and heard as well
		v[P.OSC2_SYNC] = 1;
		v[P.OSC2_AM] = .5f;
		v[P.FM1_AMOUNT] = .8f;
		v[P.FM1_FEEDBACK] = 1;
		v[P.FM2_AMOUNT] = .8f;
		v[P.FM2_FEEDBACK] = 1;
		v[P.FM2_RATIO] = FmOscillator.ratioValue(7);
		v[P.FM2_MODWAVE] = FmWaves.value(FmWaves.LOGSAW);
		v[P.FM2_CARWAVE] = FmWaves.value(FmWaves.SQUARE);
		v[P.FM2_OSC1] = feed;
		final int[] sources = { ModMatrix.S_LFO1, ModMatrix.S_ENV1, ModMatrix.S_WHEEL, ModMatrix.S_PRESS };
		for (int s = 0; s < sources.length; s++) {
			v[ModMatrix.param(s, ModMatrix.F_SOURCE)] = ModMatrix.value(sources[s]);
			v[ModMatrix.param(s, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.oscTarget(2, P.OscillatorMode.FM, ModMatrix.K_FM_OSC1));
			v[ModMatrix.param(s, ModMatrix.F_DEPTH)] = (s & 1) == 0 ? 1 - feed : feed; // across to the other side, and back
		}
		return v;
	}

	/** Shrinks broken runs to the parameters they need to break (8 distinct ones at most). */
	private static void shrinkAll(List<Result> rs, float[] defaults) {
		final List<String> seen = new ArrayList<>();
		for (Result r : rs) {
			if (!r.bad() || seen.size() >= 8) continue;
			final float[] cur = r.values.clone();
			boolean changed = true;
			while (changed) {
				changed = false;
				for (int i = 0; i < cur.length; i++) {
					if (cur[i] == defaults[i]) continue;
					final float keep = cur[i];
					cur[i] = defaults[i];
					if (run("shrink", cur, null, new Random(0)).bad()) changed = true;
					else cur[i] = keep;
				}
			}
			final StringBuilder b = new StringBuilder();
			for (int i = 0; i < cur.length; i++) {
				if (cur[i] != defaults[i]) b.append(b.length() == 0 ? "" : ",").append(String.format(Locale.ROOT, "%s=%.3f", name(i), cur[i]));
			}
			if (seen.contains(b.toString())) continue;
			seen.add(b.toString());
			System.out.println("  shrunk " + r.label + ": --set " + b + "  → " + run("shrunk", cur, null, new Random(0)).problems());
		}
	}

	private static Result run(String label, float[] values, Automation auto, Random rnd) {
		final Result r = new Result();
		r.label = label;
		r.values = values;
		if (match != null && !label.equals("warm") && !label.equals("shrink") && !label.equals("shrunk") && !label.contains(match)) {
			r.skipped = true;
			return r;
		}
		// growth: the first quarter of the hold after the phrase's changes (1 s) against the last quarter
		r.longHold = holdMs >= GROWTH_HOLD_MS;
		final int holdBufs = (int) (holdMs / BUF_MS);
		final int q = Math.max(1, holdBufs / 4);
		final int attack = (int) Math.ceil(1000 / BUF_MS);
		AnalogSynth s = null;
		try {
			P.setToDefaults();
			P.PITCH_BEND_FACTOR = 1;
			P.CHANNEL_PRESSURE = P.CHANNEL_PRESSURE_TARGET = 0;
			Seeds.reset(0x5EEDL);
			s = new AnalogSynth(false);
			s.onAllNotesOff(false); // the key list is static: release the last run's
			P.queueAllForNextBuffer(values); // applied by the next interpolate(), as a live patch load
			render(s, new Result());
			final int total = (int) Math.ceil((holdMs + 1200) / BUF_MS);
			final long t0 = System.nanoTime();
			for (int b = 0; b < total; b++) {
				final double ms = b * BUF_MS;
				phraseEvents(s, ms, ms + BUF_MS);
				if (auto != null) auto.apply(b, rnd);
				final float p = render(s, r);
				if (b >= attack && b < attack + q) r.early = Math.max(r.early, p);
				if (b >= holdBufs - q && b < holdBufs) r.late = Math.max(r.late, p);
			}
			r.renderMs = (System.nanoTime() - t0) / 1e6;
		}
		catch (Throwable t) {
			r.exception = describe(t);
		}
		P.discardQueuedValues();
		if (s != null) r.recovery = recovery(s);
		forgetReceivers();
		if (r.exception == null && !r.skipped && !label.startsWith("warm") && !label.startsWith("shr") && holdMs == 1000) TIMES.add(r.renderMs);
		// grew: still growing over a longer hold, or only filling up slowly?
		// (not with automation: its changes are timed in buffers)
		if (r.grows() && auto == null && !rechecking) {
			final int keep = holdMs;
			rechecking = true;
			holdMs = keep * RECHECK_HOLDS;
			try {
				r.recheck = run(label, values, null, rnd);
			}
			finally {
				holdMs = keep;
				rechecking = false;
			}
		}
		return r;
	}

	/**
	 * Oscillators register with {@link MidiHandler} for pitch bend when they
	 * are made and never leave: thousands of throw-away engines ran out of
	 * heap. Nothing else registers in this tool.
	 */
	@SuppressWarnings("unchecked")
	static void forgetReceivers() {
		for (String f : new String[] { "noteReceivers", "pitchbendReceivers" }) {
			try {
				final java.lang.reflect.Field field = MidiHandler.class.getDeclaredField(f);
				field.setAccessible(true);
				((List<Object>) field.get(null)).clear();
			}
			catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}
	}

	/** Same engine, defaults back: one note must sound clean. Null if it does. */
	private static String recovery(AnalogSynth s) {
		try {
			P.setAll(P.defaultValues());
			P.PITCH_BEND_FACTOR = 1;
			P.CHANNEL_PRESSURE = P.CHANNEL_PRESSURE_TARGET = 0;
			s.onAllNotesOff(true);
			final Result rec = new Result();
			for (int b = 0; b < (int) (500 / BUF_MS); b++) render(s, rec); // fade, tails, limiter release
			s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, 60, 100, 0);
			float peak = 0, level = 0;
			for (int b = 0; b < (int) (300 / BUF_MS); b++) {
				level = Math.max(level, render(s, rec));
				for (int i = 0; i < N; i++) peak = Math.max(peak, Math.abs(L.get(i)));
			}
			s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, 60, 0, 0);
			if (rec.nonFinite > 0) return "non-finite output";
			if (peak < 1e-3f) return String.format(Locale.ROOT, "silent (peak %.2g)", peak);
			if (level > HOT) return String.format(Locale.ROOT, "still at %.3g", level);
			return null;
		}
		catch (Throwable t) {
			return describe(t);
		}
	}

	/** Renders one buffer; returns the loudest stage of it (before the soft clip), ∞ for NaN. */
	private static float render(AnalogSynth s, Result r) {
		L.clear(); R.clear();
		Arrays.fill(AnalogSynth.STAGE_PEAK, 0);
		P.interpolate();
		s.process(BUFS, N);
		for (int i = 0; i < N; i++) {
			if (!Float.isFinite(L.get(i)) || !Float.isFinite(R.get(i))) r.nonFinite++;
		}
		float max = 0;
		for (int k = 0; k < AnalogSynth.STAGE_PEAK.length; k++) {
			final float p = Float.isNaN(AnalogSynth.STAGE_PEAK[k]) ? Float.POSITIVE_INFINITY : AnalogSynth.STAGE_PEAK[k];
			if (p > r.stage[k]) r.stage[k] = p;
			if (p > max) max = p;
		}
		if (max > r.peak) r.peak = max;
		return max;
	}

	private static final int[] CHORD = { 36, 48, 60, 64, 67, 72, 96 };

	/** The phrase's events in [from, to) ms. */
	private static void phraseEvents(AnalogSynth s, double from, double to) {
		if (in(0, from, to)) {
			for (int k = 0; k < CHORD.length; k++) {
				s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, CHORD[k], k == CHORD.length - 1 ? 1 : 127, 0);
			}
		}
		if (in(300, from, to)) bend(1);
		if (in(450, from, to)) bend(-1);
		if (in(600, from, to)) { bend(0); P.set(P.MOD_WHEEL, 1f); }
		if (in(700, from, to)) P.CHANNEL_PRESSURE_TARGET = 1f;
		final int rel = holdMs;
		if (in(rel, from, to)) {
			for (int note : CHORD) s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, note, 0, 0);
			P.set(P.MOD_WHEEL, 0f);
			P.CHANNEL_PRESSURE_TARGET = 0f;
		}
		if (in(rel + 100, from, to)) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, 0, 127, 0);
		if (in(rel + 200, from, to)) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, 127, 127, 0);
		if (in(rel + 400, from, to)) {
			s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, 0, 0, 0);
			s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, 127, 0, 0);
		}
	}

	private static boolean in(double t, double from, double to) { return t >= from && t < to; }

	private static void bend(float x) {
		P.VAL[P.PITCH_BEND] = x;
		P.PITCH_BEND_FACTOR = (float) Math.pow(2d, (P.BEND_RANGE_CENTS * x) / P.OCTAVE_CENTS);
	}

	private static int indexOf(String path) {
		for (int i = 0; i < P.PARAM_STORE_SIZE; i++) if (path.equals(P.OSC_PATH[i])) return i;
		return -1;
	}

	private static String name(int ix) {
		return P.OSC_PATH[ix] != null ? P.OSC_PATH[ix] : "#" + ix;
	}

	private static String describe(Throwable t) {
		String where = "";
		for (StackTraceElement e : t.getStackTrace()) {
			if (e.getClassName().startsWith("de.privatepublic")) {
				where = " at " + e.getClassName().replace("de.privatepublic.pi.synth.", "") + "." + e.getMethodName() + ":" + e.getLineNumber();
				break;
			}
		}
		return t.getClass().getSimpleName() + (t.getMessage() != null ? " (" + t.getMessage() + ")" : "") + where;
	}

	private static void report(String phase, List<Result> rs) {
		final double[] ts = TIMES.stream().mapToDouble(Double::doubleValue).sorted().toArray();
		final double median = ts.length == 0 ? 0 : ts[ts.length / 2];
		final Map<String, List<Result>> groups = new LinkedHashMap<>();
		int bad = 0, hot = 0, slow = 0, ran = 0, levels = 0;
		for (Result r : rs) {
			if (r.skipped) continue;
			ran++;
			if (r.bad()) { bad++; groups.computeIfAbsent(r.problems(), k -> new ArrayList<>()).add(r); }
			else if (r.recheck != null) { levels++; groups.computeIfAbsent(String.format(Locale.ROOT, "levels off (grew over the hold, not over ×%d, not broken)", RECHECK_HOLDS), k -> new ArrayList<>()).add(r); }
			else if (r.hot()) { hot++; groups.computeIfAbsent(String.format(Locale.ROOT, "hot (above %.0f× full scale inside, bounded)", HOT), k -> new ArrayList<>()).add(r); }
			else if (match != null) System.out.printf(Locale.ROOT, "  ok: %s  %.0f ms  %s%n", r.label, r.renderMs, r.levels());
			if (holdMs == 1000 && median > 0 && r.renderMs > SLOW_FACTOR * median) slow++;
		}
		System.out.printf(Locale.ROOT, "%n== %s: %d runs, %d broken, %d hot, %d slow%s (median render %.0f ms)%n", phase, ran, bad, hot, slow,
			levels > 0 ? ", " + levels + " levelling off" : "", median);
		for (Map.Entry<String, List<Result>> g : groups.entrySet()) {
			System.out.printf(Locale.ROOT, "  %s  [%d]%n", g.getKey(), g.getValue().size());
			g.getValue().stream().limit(10).forEach(r -> System.out.println("      " + r.label + "  " + r.levels()));
			if (g.getValue().size() > 10) System.out.println("      …");
		}
		if (slow > 0) {
			System.out.printf(Locale.ROOT, "  slow (> %.0f× median)%n", SLOW_FACTOR);
			rs.stream().filter(r -> !r.skipped && r.renderMs > SLOW_FACTOR * median)
				.sorted(Comparator.comparingDouble((Result r) -> -r.renderMs)).limit(10)
				.forEach(r -> System.out.printf(Locale.ROOT, "      %s  %.0f ms%n", r.label, r.renderMs));
		}
	}
}
