package de.privatepublic.pi.synth.tools;

import java.io.File;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import javax.sound.midi.ShortMessage;

import org.json.JSONArray;
import org.json.JSONObject;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.Randomizer;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * How hard sounds drive the limiter when played hard: eight single keys from
 * C2 to C6, then a six-note chord held until its attacks are over, all at
 * velocity 127, rendered far below the limiter and scaled back to the patch's
 * Volume. The single keys play with short attacks (amp and filter), so a slow
 * pad's reach their level too. "Over" is the peak in dB above full scale,
 * what the limiter would have to take away.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.RandomLevels [N] [SEED] [--list]
 *      ... --patches FILE.json    (a patch list, e.g. the factory bank, as the reference)
 *      ... --sound FILE           (one sound as "/path=value" lines, as the websocket sends it)
 *      ... --wheel                (with the mod wheel fully up)
 *      ... --why DB               (each sound over DB again with one thing at a time left out)
 * </pre>
 */
public final class RandomLevels {

	private static final int[] KEYS = { 36, 43, 50, 57, 64, 71, 78, 84 };
	private static final int[] CHORD = { 48, 55, 60, 64, 67, 72 };
	private static final double KEY_MS = 700, GAP_MS = 150, CHORD_MS = 2500, CHORD_MAX_MS = 9000, WIN_MS = 400;
	private static final float QUIET = .3f;
	private static double why = Double.NaN;
	private static int velocity = 127;
	private static boolean wheel = false;

	public static void main(final String[] args) throws Exception {
		int n = 300, plain = 0;
		long seed = 1;
		boolean list = false;
		String patches = null, sound = null;
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--list")) list = true;
			else if (args[i].equals("--patches")) patches = args[++i];
			else if (args[i].equals("--wheel")) wheel = true;
			else if (args[i].equals("--why")) why = Double.parseDouble(args[++i]);
			else if (args[i].equals("--sound")) sound = args[++i];
			else if (plain++ == 0) n = Integer.parseInt(args[i]);
			else seed = Long.parseLong(args[i]);
		}
		P.POLYPHONY = 8;
		P.FINAL_GAIN_FACTOR = 1.1f; // as SynthPiAudioClient sets it for JavaSound, before the first engine
		WaveTables.init();
		SampleLibrary.setSynchronous(true);
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		LFO.init();
		final Map<String, List<double[]>> groups = new TreeMap<>();
		if (sound != null) {
			final float[] v = P.defaultValues().clone();
			for (final String line : Files.readAllLines(new File(sound).toPath(), StandardCharsets.UTF_8)) {
				final int eq = line.indexOf('=');
				for (int ix = 0; eq > 0 && ix < v.length; ix++) {
					if (line.substring(0, eq).equals(P.OSC_PATH[ix])) v[ix] = Float.parseFloat(line.substring(eq + 1).trim());
				}
			}
			line(sound, v, measure(v));
			final StringBuilder stages = new StringBuilder("STAGES (peak, 1 = 0 dB)");
			for (int i = 0; i < AnalogSynth.STAGE_NAMES.length - 1; i++) stages.append(String.format(Locale.ROOT, "  %s %.2f", AnalogSynth.STAGE_NAMES[i], AnalogSynth.STAGE_PEAK[i]));
			System.out.println(stages);
			final double cut = Randomizer.trimLevel(v, new String[] { SampleLibrary.selected(1), SampleLibrary.selected(2) });
			line(String.format(Locale.ROOT, "with the randomiser's trim, -%.1f dB", cut), v, measure(v));
			System.exit(0);
		}
		if (patches != null) {
			final JSONArray in = new JSONArray(new String(Files.readAllBytes(new File(patches).toPath()), StandardCharsets.UTF_8));
			for (int i = 0; i < in.length(); i++) {
				final JSONObject p = in.getJSONObject(i);
				final float[] v = PresetHandler.valuesOf(p);
				PresetHandler.applySamples(PresetHandler.samplesOf(p));
				final double[] m = measure(v);
				groups.computeIfAbsent("all", k -> new ArrayList<>()).add(m);
				if (list) line(p.optString("name"), v, m);
			}
		}
		else {
			Randomizer.seed(seed);
			for (int i = 0; i < n; i++) {
				Randomizer.randomize();
				final float[] v = P.TARGET_VAL.clone();
				final String arch = Randomizer.lastArchetype(), name = P.LAST_LOADED_PATCH_NAME;
				final double[] m = measure(v);
				groups.computeIfAbsent("all", k -> new ArrayList<>()).add(m);
				groups.computeIfAbsent(arch, k -> new ArrayList<>()).add(m);
				if (list) line(i + " " + arch + " " + name, v, m);
			}
		}
		final String[] what = { "keys over", "chord over", "loudest 400 ms" };
		for (final Map.Entry<String, List<double[]>> g : groups.entrySet()) {
			System.out.printf(Locale.ROOT, "%s (%d)%n", g.getKey(), g.getValue().size());
			for (int k = 0; k < what.length; k++) {
				final int col = k;
				final double[] a = g.getValue().stream().mapToDouble(x -> x[col]).sorted().toArray();
				System.out.printf(Locale.ROOT, "  %-15s p10 %6.1f  median %6.1f  p90 %6.1f  p95 %6.1f  max %6.1f   > 6 dB %4.1f %%  > 12 dB %4.1f %%%n",
					what[k], at(a, .1), at(a, .5), at(a, .9), at(a, .95), a[a.length - 1], share(a, 6), share(a, 12));
			}
		}
		System.exit(0);
	}

	private static double at(final double[] sorted, final double q) {
		return sorted[Math.min(sorted.length - 1, (int) (q * sorted.length))];
	}

	private static double share(final double[] a, final double over) {
		return 100.0 * Arrays.stream(a).filter(x -> x > over).count() / a.length;
	}

	private static void line(final String name, final float[] v, final double[] m) {
		final StringBuilder b = new StringBuilder();
		final String[] types = { "LP24", "LP12", "BP", "HP", "Notch", "Allpass" };
		for (int f = 0; f < 2; f++) {
			if (v[f == 0 ? P.FILTER1_ON : P.FILTER2_ON] > 0) b.append(String.format(Locale.ROOT, " F%d %s %.0f Hz res %.2f", f + 1,
				types[Math.round(v[f == 0 ? P.FILTER1_TYPE : P.FILTER2_TYPE] * 5)],
				21600 * Math.pow(v[f == 0 ? P.FILTER1_FREQ : P.FILTER2_FREQ], 4), v[f == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE]));
		}
		if (Math.max(m[0], m[1]) > why) why(v, m);
		System.out.printf(Locale.ROOT, "LEVEL %6.1f %6.1f %6.1f  vol %.2f  %s/%s  lev %.2f %.2f noise %.2f drive %.2f delay %.2f/%.2f%s  %s%n", m[0], m[1], m[2], v[P.VOLUME],
			P.selectedOscillatorMode(v[P.OSC_MODE]).label(), P.selectedOscillatorMode(v[P.OSC2_MODE]).label(),
			v[P.OSC1_LEVEL], v[P.OSC2_LEVEL], v[P.OSC_NOISE_LEVEL], v[P.OVERDRIVE], v[P.DELAY_WET], v[P.DELAY_FEEDBACK], b, name);
	}

	/** the same sound with one thing at a time left out: dB against {@code m}, keys / chord */
	private static void why(final float[] v, final double[] m) {
		final StringBuilder b = new StringBuilder("  WHY");
		final int[][] out = { { P.FILTER1_RESONANCE }, { P.FILTER2_RESONANCE }, { P.FILTER1_ON }, { P.FILTER2_ON }, { P.OSC_NOISE_LEVEL }, { P.OVERDRIVE },
			{ P.DELAY_WET }, { P.REVERB_ONE_KNOB }, { P.CHORUS_DEPTH }, { P.OSC2_AM }, { P.OSC_SUB_VOLUME, P.OSC2_SUB_VOLUME } };
		final String[] names = { "res1", "res2", "filter1", "filter2", "noise", "drive", "delay", "reverb", "chorus", "ring", "sub" };
		for (int i = 0; i < out.length; i++) {
			final float[] w = v.clone();
			for (final int ix : out[i]) w[ix] = 0;
			if (Arrays.equals(v, w) || (i == 0 && v[P.FILTER1_ON] == 0) || (i == 1 && v[P.FILTER2_ON] == 0)) continue;
			final double[] x = measure(w);
			b.append(String.format(Locale.ROOT, "  %s %+.1f/%+.1f", names[i], x[0] - m[0], x[1] - m[1]));
		}
		velocity = 80;
		final double[] x = measure(v);
		velocity = 127;
		b.append(String.format(Locale.ROOT, "  velocity 80 %+.1f/%+.1f", x[0] - m[0], x[1] - m[1]));
		System.out.println(b);
	}

	/** dB over full scale of the single keys and of the chord, dBFS of the loudest 400 ms */
	private static double[] measure(final float[] patch) {
		final float[] v = patch.clone();
		final double scale = Math.pow(v[P.VOLUME] / QUIET, 4);
		v[P.VOLUME] = QUIET;
		if (wheel) v[P.MOD_WHEEL] = 1;
		Arrays.fill(AnalogSynth.STAGE_PEAK, 0);
		final double attack = 16000 * Math.pow(Math.max(v[P.AMP_ENV_A], v[P.FILTER1_ON] > 0 ? v[P.FILTER1_ENV_A] : 0), 4);
		final double[] chord = play(v, new int[][] { CHORD }, Math.min(CHORD_MAX_MS, CHORD_MS + attack));
		for (final int a : new int[] { P.AMP_ENV_A, P.FILTER1_ENV_A, P.FILTER2_ENV_A }) v[a] = Math.min(v[a], .25f); // 60 ms
		final int[][] single = new int[KEYS.length][];
		for (int k = 0; k < KEYS.length; k++) single[k] = new int[] { KEYS[k] };
		final double[] keys = play(v, single, KEY_MS);
		return new double[] { db(keys[0] * scale), db(chord[0] * scale), db(Math.max(keys[1], chord[1]) * scale) };
	}

	/** peak and RMS of the loudest 400 ms */
	private static double[] play(final float[] v, final int[][] steps, final double hold) {
		P.setToDefaults();
		Seeds.reset(0x5EEDL);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final int n = P.SAMPLE_BUFFER_SIZE;
		final FloatBuffer l = FloatBuffer.allocate(n), r = FloatBuffer.allocate(n);
		final List<FloatBuffer> out = List.of(l, r);
		final double bufMs = n * 1000.0 / P.SAMPLE_RATE_HZ;
		for (int i = 0; i < 8; i++) { l.rewind(); r.rewind(); P.interpolate(); s.process(out, n); }
		final int win = (int) (WIN_MS / bufMs);
		final List<Double> power = new ArrayList<>();
		double peak = 0, run = 0, best = 0;
		for (final int[] notes : steps) {
			for (final int k : notes) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, k, velocity, 0);
			boolean on = true;
			for (double ms = 0; ms < hold + GAP_MS; ms += bufMs) {
				if (on && ms >= hold) {
					for (final int k : notes) s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, k, 0, 0);
					on = false;
				}
				l.rewind(); r.rewind();
				P.interpolate();
				s.process(out, n);
				double sq = 0;
				for (int i = 0; i < n; i++) {
					final double x = l.get(i), y = r.get(i);
					peak = Math.max(peak, Math.max(Math.abs(x), Math.abs(y)));
					sq += (x * x + y * y) / 2;
				}
				power.add(sq / n);
				run += sq / n;
				if (power.size() > win) run -= power.get(power.size() - 1 - win);
				best = Math.max(best, run);
			}
		}
		ParamFuzz.forgetReceivers();
		return new double[] { peak, Math.sqrt(best / win) };
	}

	private static double db(final double x) {
		return 20 * Math.log10(x + 1e-9);
	}
}
