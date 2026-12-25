package de.privatepublic.pi.synth.tools;

import de.privatepublic.pi.synth.sample.SampleLibrary;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.Randomizer;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;

/**
 * How the random patch generator turns out: rolls N seeded random patches,
 * plays one held note (C4, velocity 100, 3 s) through the real engine and
 * sorts each by what is left of it while the key is still held.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.RandomReport [N] [SEED] [--list]
 * </pre>
 *
 * Classes, from the level in 50 ms windows against the loudest window:
 * <b>silent</b> (loudest window under −48.3 dBFS), <b>blip</b> (under −30 dB
 * one second into the held note and gone within 0.4 s of the release),
 * <b>decay</b> (under −20 dB at 2.9 s: a pluck, a strike, a bell that rings),
 * <b>sustain</b>. Also: audible length (until the level last falls under
 * −30 dB, release included), clipped patches (peak > 1) and the counts by
 * the generator's archetype and engine.
 */
public final class RandomReport {

	/** silent under this: −45 dBFS at the output gain of 1.6 the report ran at until 2026-12-24, 3.3 dB more than now */
	private static final double SILENT_DB = -48.3;
	private static final int NOTE = 60, HOLD_MS = 3000, TAIL_MAX_MS = 8000, WIN_MS = 50;

	public static void main(String[] args) {
		int n = 300;
		long seed = 1;
		boolean list = false;
		final List<String> rest = new ArrayList<>();
		for (String a : args) {
			if (a.equals("--list")) list = true; else rest.add(a);
		}
		if (rest.size() > 0) n = Integer.parseInt(rest.get(0));
		if (rest.size() > 1) seed = Long.parseLong(rest.get(1));
		P.POLYPHONY = 6;
		P.FINAL_GAIN_FACTOR = 1.1f; // the output gain of a playing synth (JavaSound), which the rolls' level is trimmed for
		WaveTables.init();
		SampleLibrary.setSynchronous(true); // a render hears its samples from the start
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		LFO.init();
		Randomizer.seed(seed);

		final Map<String, int[]> byClass = new TreeMap<>();
		final Map<String, int[]> byArch = new TreeMap<>();
		final Map<String, int[]> byEngine = new TreeMap<>();
		final String[] classes = { "silent", "blip", "decay", "sustain" };
		final double[] lengths = new double[n], loud = new double[n];
		final Map<String, int[]> spice = new TreeMap<>();
		// the slots: how often each source and target comes up, and routings that play nothing
		final Map<String, int[]> sources = new TreeMap<>(), targets = new TreeMap<>();
		int idle = 0, routings = 0;
		int clipped = 0, wheelDead = 0, wheelSilent = 0, wheelClipped = 0;
		final double[] wheelChange = new double[n];
		for (int i = 0; i < n; i++) {
			Randomizer.randomize();
			final String arch = Randomizer.lastArchetype();
			final float[] v = P.TARGET_VAL.clone();
			final double[] r = render(v);
			final float[] atRest = out.clone();
			// the wheel, by sound: the same note at full wheel (renders are seeded, so a dead wheel is identical)
			final float[] vw = v.clone();
			vw[P.MOD_WHEEL] = 1;
			final double[] w = render(vw);
			double diff = 0, sig = 0;
			for (int k = 0; k < out.length; k++) { final double d = out[k] - atRest[k]; diff += d * d; sig += atRest[k] * atRest[k]; }
			final double wheelDb = 10 * Math.log10((diff + 1e-30) / (sig + 1e-30));
			if (wheelDb < -40) wheelDead++;
			if (w[0] < SILENT_DB) wheelSilent++;
			if (w[5] > 1) wheelClipped++;
			wheelChange[i] = wheelDb;
			final double maxDb = r[0], at1 = r[1], at29 = r[2], tailS = r[3], lenS = r[4], peak = r[5];
			final String c = maxDb < SILENT_DB ? "silent" : (at1 < -30 && tailS < 0.4) ? "blip" : at29 < -20 ? "decay" : "sustain";
			final String engine = engineName(v);
			final int ci = Arrays.asList(classes).indexOf(c);
			byClass.computeIfAbsent(c, k -> new int[1])[0]++;
			byArch.computeIfAbsent(arch, k -> new int[4])[ci]++;
			byEngine.computeIfAbsent(engine, k -> new int[4])[ci]++;
			lengths[i] = lenS;
			loud[i] = maxDb;
			for (String k : spiceOf(v)) spice.computeIfAbsent(k, x -> new int[1])[0]++;
			for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
				final int src = ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_SOURCE)]);
				final int tgt = ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_TARGET)]);
				if (tgt == ModMatrix.T_NONE || src == ModMatrix.S_NONE || v[ModMatrix.param(sl, ModMatrix.F_DEPTH)] == 0.5f) continue;
				routings++;
				sources.computeIfAbsent(ModMatrix.SOURCE_NAMES[src], x -> new int[1])[0]++;
				targets.computeIfAbsent(ModMatrix.targetName(tgt), x -> new int[1])[0]++;
				final String why = idleWhy(v, src, tgt);
				if (why != null) {
					idle++;
					if (list) System.out.printf(Locale.ROOT, "       idle slot %d: %s -> %s (%s)%n", sl + 1,
						ModMatrix.SOURCE_NAMES[src], ModMatrix.targetName(tgt), why);
				}
			}
			if (peak > 1) clipped++;
			if (list) {
				System.out.printf(Locale.ROOT, "%4d %-8s %-9s %-7s max %6.1f  1s %6.1f  2.9s %6.1f  tail %4.1f  len %4.1f  peak %4.2f  %s%n",
					i, arch, engine, c, maxDb, at1, at29, tailS, lenS, peak, P.LAST_LOADED_PATCH_NAME);
				if (c.equals("silent")) System.out.println("       " + describe(v));
			}
		}
		Arrays.sort(lengths);
		Arrays.sort(loud);
		System.out.printf(Locale.ROOT, "%d random patches, seed %d%n", n, seed);
		for (String c : classes) {
			final int k = byClass.getOrDefault(c, new int[1])[0];
			System.out.printf(Locale.ROOT, "  %-8s %4d  %5.1f %%%n", c, k, 100.0 * k / n);
		}
		System.out.printf(Locale.ROOT, "  audible length: median %.1f s, lower quartile %.1f s; clipped %d%n",
			lengths[n / 2], lengths[n / 4], clipped);
		System.out.printf(Locale.ROOT, "  loudest 50 ms: p10 %.1f dBFS, median %.1f, p90 %.1f%n", loud[n / 10], loud[n / 2], loud[n * 9 / 10]);
		Arrays.sort(wheelChange);
		System.out.printf(Locale.ROOT, "  wheel at full: dead %d (under -40 dB of change), silent %d, clipped %d; change median %.1f dB, p10 %.1f dB%n",
			wheelDead, wheelSilent, wheelClipped, wheelChange[n / 2], wheelChange[n / 10]);
		final StringBuilder sb = new StringBuilder("  spice:");
		for (Map.Entry<String, int[]> e : spice.entrySet()) {
			sb.append(String.format(Locale.ROOT, " %s %.0f %%", e.getKey(), 100.0 * e.getValue()[0] / n));
		}
		System.out.println(sb);
		System.out.printf(Locale.ROOT, "  routings: %d (%.1f a patch), idle %d%n", routings, (double) routings / n, idle);
		System.out.println("  sources:" + tally(sources));
		System.out.println("  targets:" + tally(targets));
		table("archetype", byArch, classes);
		table("engine", byEngine, classes);
		System.exit(0);
	}

	private static void table(String title, Map<String, int[]> m, String[] classes) {
		System.out.printf(Locale.ROOT, "  %-10s %7s %7s %7s %7s%n", title, classes[0], classes[1], classes[2], classes[3]);
		for (Map.Entry<String, int[]> e : m.entrySet()) {
			final int[] a = e.getValue();
			System.out.printf(Locale.ROOT, "  %-10s %7d %7d %7d %7d%n", e.getKey(), a[0], a[1], a[2], a[3]);
		}
	}

	/** The settings a silent roll is usually down to. */
	private static String describe(float[] v) {
		final String[] types = { "LP24", "LP12", "BP", "HP", "Notch", "Allpass" };
		final StringBuilder b = new StringBuilder();
		for (int f = 0; f < 2; f++) {
			final int on = f == 0 ? P.FILTER1_ON : P.FILTER2_ON, fr = f == 0 ? P.FILTER1_FREQ : P.FILTER2_FREQ;
			final int ty = f == 0 ? P.FILTER1_TYPE : P.FILTER2_TYPE, rs = f == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE;
			if (v[on] > 0) b.append(String.format(Locale.ROOT, "F%d %s %.0f Hz res %.2f  ", f + 1, types[Math.round(v[ty] * 5)],
				21600 * Math.pow(v[fr], 4), v[rs]));
		}
		if (v[P.FILTER1_ON] > 0) b.append(String.format(Locale.ROOT, "env %.2f  ", v[P.FILTER1_ENV_DEPTH]));
		b.append(String.format(Locale.ROOT, "route %.2f levels %.2f/%.2f am %.2f sync %.0f wave %.2f/%.2f set %.2f/%.2f",
			v[P.FILTER_PARALLEL], v[P.OSC1_LEVEL], v[P.OSC2_LEVEL], v[P.OSC2_AM], v[P.OSC2_SYNC], v[P.OSC1_WAVE], v[P.OSC2_WAVE], v[P.OSC1_WAVE_SET], v[P.OSC2_WAVE_SET]));
		return b.toString();
	}

	/** The rough edges of a roll: what makes random patches strange. */
	private static List<String> spiceOf(float[] v) {
		final List<String> a = new ArrayList<>();
		if (v[P.OSC2_SYNC] > 0) a.add("sync");
		boolean ring = v[P.OSC2_AM] > 0, turing = false, wheel = false;
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			final int src = ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_SOURCE)]);
			final int tgt = ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_TARGET)]);
			if (tgt == ModMatrix.T_NONE || src == ModMatrix.S_NONE || v[ModMatrix.param(sl, ModMatrix.F_DEPTH)] == 0.5f) continue;
			if (tgt == ModMatrix.T_RING && (src == ModMatrix.S_WHEEL || src == ModMatrix.S_LFO1 || src == ModMatrix.S_LFO2
					|| src == ModMatrix.S_VEL || src == ModMatrix.S_ENV2)) ring = true;
			if (src == ModMatrix.S_TURING) turing = true;
			if (src == ModMatrix.S_WHEEL) wheel = true;
		}
		if (ring) a.add("ring");
		if (v[P.OVERDRIVE] > 0 || v[P.FILTER1_OVERLOAD] > 0 || v[P.FILTER2_OVERLOAD] > 0) a.add("drive");
		if ((v[P.FILTER1_ON] > 0 && v[P.FILTER1_RESONANCE] > 0.75f) || (v[P.FILTER2_ON] > 0 && v[P.FILTER2_RESONANCE] > 0.75f)) a.add("hires");
		if (v[P.OSC_NOISE_LEVEL] > 0.4f) a.add("noisy");
		if ((P.selectedOscillatorMode(v[P.OSC_MODE]) == P.OscillatorMode.GRANULAR && v[P.GRAN1_EVEN] > 0)
				|| (P.selectedOscillatorMode(v[P.OSC2_MODE]) == P.OscillatorMode.GRANULAR && v[P.GRAN2_EVEN] > 0)) a.add("even");
		if (v[P.AMP_ENV_LOOP] > 0 || v[P.FILTER1_ENV_LOOP] > 0) a.add("loop");
		final boolean f1 = v[P.FILTER1_ON] > 0, env1 = routedFrom(v, ModMatrix.S_ENV1);
		if ((f1 && v[P.FILTER1_ENV_DELAY] > 0) || (env1 && v[P.MOD_ENV1_DELAY] > 0)) a.add("env-delay");
		if ((f1 && v[P.FILTER1_ENV_ONESHOT] > 0) || (env1 && v[P.MOD_ENV1_ONESHOT] > 0)) a.add("one-shot");
		if (v[P.MOD_AMOUNT_BASE] > 0 && v[P.MOD_RATE] > 0.6f) a.add("lfo-fast");
		if (P.selectedOscillatorMode(v[P.OSC2_MODE]) == P.OscillatorMode.FM && P.selectedOscillatorMode(v[P.OSC_MODE]).sounds()
				&& (v[P.FM2_OSC1] != .5f || routedTo(v, ModMatrix.oscTarget(2, P.OscillatorMode.FM, ModMatrix.K_FM_OSC1)))) {
			a.add("4-op"); // OSC 1 into OSC 2's FM
			if (v[P.OSC1_LEVEL] == 0) a.add("4-op-unheard"); // OSC 1 as a modulator alone
		}
		if (turing) a.add("turing");
		if (wheel) a.add("wheel");
		return a;
	}

	/** " name n" entries, most first */
	private static String tally(Map<String, int[]> m) {
		final StringBuilder b = new StringBuilder();
		m.entrySet().stream().sorted((x, y) -> y.getValue()[0] - x.getValue()[0])
			.forEach(e -> b.append(' ').append(e.getKey()).append(' ').append(e.getValue()[0]).append(','));
		return b.length() > 0 ? b.substring(0, b.length() - 1) : "";
	}

	/** why a slot of this roll plays nothing, or null: another engine's
	 * control, an oscillator that is Off, a global target from a per-voice source, an LFO at Depth 0 */
	private static String idleWhy(float[] v, int src, int tgt) {
		if (tgt >= ModMatrix.OSC1_BASE && tgt < ModMatrix.GLOBAL_BASE) {
			final int osc = tgt < ModMatrix.OSC2_BASE ? 1 : 2;
			final int engine = (tgt - (osc == 1 ? ModMatrix.OSC1_BASE : ModMatrix.OSC2_BASE)) / ModMatrix.ENGINE_SPAN;
			if (P.selectedOscillatorMode(v[osc == 1 ? P.OSC_MODE : P.OSC2_MODE]).ordinal() != engine) return "another engine";
		}
		final boolean on1 = P.selectedOscillatorMode(v[P.OSC_MODE]).sounds(), on2 = P.selectedOscillatorMode(v[P.OSC2_MODE]).sounds();
		if (!on1 && (tgt == ModMatrix.T_PITCH1 || tgt == ModMatrix.T_OSC1_LEVEL)) return "OSC 1 is Off";
		if (!on2 && (tgt == ModMatrix.T_PITCH2 || tgt == ModMatrix.T_OSC2_LEVEL)) return "OSC 2 is Off";
		if (!(on1 && on2) && (tgt == ModMatrix.T_MIX || tgt == ModMatrix.T_RING)) return "an oscillator is Off";
		if (ModMatrix.isGlobalTarget(tgt) && !ModMatrix.GLOBAL_SOURCE[src]) return "per-voice source on a global target";
		if (src == ModMatrix.S_LFO1 && !(v[P.MOD_AMOUNT_BASE] > 0) && !routedTo(v, ModMatrix.T_LFO1_DEPTH)) return "LFO 1 at Depth 0";
		if (src == ModMatrix.S_LFO2 && !(v[P.LFO2_AMOUNT_BASE] > 0) && !routedTo(v, ModMatrix.T_LFO2_DEPTH)) return "LFO 2 at Depth 0";
		return null;
	}

	/** whether a slot takes this source anywhere */
	private static boolean routedFrom(float[] v, int source) {
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			if (ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_SOURCE)]) == source
					&& ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_TARGET)]) != ModMatrix.T_NONE
					&& v[ModMatrix.param(sl, ModMatrix.F_DEPTH)] != 0.5f) return true;
		}
		return false;
	}

	/** whether a slot moves this target (an LFO's Depth brought in by the wheel) */
	private static boolean routedTo(float[] v, int target) {
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			if (ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_TARGET)]) == target
					&& ModMatrix.code(v[ModMatrix.param(sl, ModMatrix.F_SOURCE)]) != ModMatrix.S_NONE
					&& v[ModMatrix.param(sl, ModMatrix.F_DEPTH)] != 0.5f) return true;
		}
		return false;
	}

	/** "VA", or "mixed" for two engines (their 20 pairs would swamp the table). */
	private static String engineName(float[] v) {
		final P.OscillatorMode osc1 = P.selectedOscillatorMode(v[P.OSC_MODE]);
		return osc1 == P.selectedOscillatorMode(v[P.OSC2_MODE]) ? osc1.label() : "mixed";
	}

	/** The last render, L+R per sample. */
	private static float[] out = new float[0];

	/** max window dBFS, level at 1 s and 2.9 s against it, tail s, audible length s, peak */
	private static double[] render(float[] v) {
		P.setToDefaults();
		de.privatepublic.pi.synth.util.Seeds.reset(0x5EEDL);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final int n = P.SAMPLE_BUFFER_SIZE;
		final FloatBuffer L = FloatBuffer.allocate(n), R = FloatBuffer.allocate(n);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, n); }
		final double bufMs = n * 1000.0 / P.SAMPLE_RATE_HZ;
		final int perWin = Math.max(1, (int) Math.round(WIN_MS / bufMs));
		final List<Double> win = new ArrayList<>();
		final int total = (int) Math.ceil((HOLD_MS + TAIL_MAX_MS) / bufMs) * n;
		if (out.length != total) out = new float[total];
		int o = 0;
		double acc = 0, peak = 0;
		int inWin = 0;
		boolean on = false, off = false;
		for (double ms = 0; ms < HOLD_MS + TAIL_MAX_MS; ms += bufMs) {
			if (!on) { s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, NOTE, 100, 0); on = true; }
			if (!off && ms >= HOLD_MS) { s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, NOTE, 0, 0); off = true; }
			L.rewind(); R.rewind();
			P.interpolate();
			s.process(bufs, n);
			peak = Math.max(peak, AnalogSynth.STAGE_PEAK[AnalogSynth.STAGE_PEAK.length - 1]);
			Arrays.fill(AnalogSynth.STAGE_PEAK, 0);
			for (int i = 0; i < n; i++) {
				final double l = L.get(i), r = R.get(i);
				peak = Math.max(peak, Math.max(Math.abs(l), Math.abs(r)));
				acc += (l * l + r * r) / 2;
				if (o < out.length) out[o++] = (float) (l + r);
			}
			if (++inWin == perWin) { win.add(db(acc / (perWin * n))); acc = 0; inWin = 0; }
		}
		final double winMs = perWin * bufMs;
		double max = -200;
		for (double d : win) max = Math.max(max, d);
		final double at1 = win.get((int) (1000 / winMs)) - max;
		final double at29 = win.get((int) (2900 / winMs)) - max;
		int last = 0;
		for (int i = 0; i < win.size(); i++) if (win.get(i) > max - 30) last = i;
		final double lenS = (last + 1) * winMs / 1000;
		final double tailS = Math.max(0, lenS - HOLD_MS / 1000.0);
		return new double[] { max, at1, at29, tailS, lenS, peak };
	}

	private static double db(double ms) {
		return ms <= 0 ? -200 : 10 * Math.log10(ms);
	}
}
