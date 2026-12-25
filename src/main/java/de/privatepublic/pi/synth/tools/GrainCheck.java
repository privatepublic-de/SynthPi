package de.privatepublic.pi.synth.tools;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.OscLevels;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * Checks the Granular engine offline through the real synth: pitch (a held
 * note's fundamental against the key), aliasing (a pure sine sample played
 * up to five octaves higher: what lies away from its pitch), level against
 * Init VA, render cost, repeatable renders, NaN and out-of-range values, a
 * sample swap under a held note. Writes WAVs to listen to with {@code --wav DIR}.
 *
 * <pre>
 * java -Duser.home=HOME -cp SynthPi.jar de.privatepublic.pi.synth.tools.GrainCheck [--live [1-4]] [--wav DIR] [--sample NAME.wav]
 * </pre>
 * It writes a test sine into HOME/synthpi/samples (use a throw-away home).
 */
public final class GrainCheck {

	private static int problems = 0;

	public static void main(String[] args) throws Exception {
		File wavDir = null;
		String extra = null;
		boolean liveOnly = false;
		int livePart = 0; // one of the four parts, to run them side by side
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--wav")) wavDir = new File(args[++i]);
			else if (args[i].equals("--live")) {
				liveOnly = true;
				if (i + 1 < args.length && args[i + 1].matches("[1-4]")) livePart = Integer.parseInt(args[++i]);
			}
			else if (args[i].equals("--sample")) extra = args[++i];
		}
		if (wavDir != null) wavDir.mkdirs();
		P.POLYPHONY = 8;
		WaveTables.init();
		LFO.init();
		SampleLibrary.setSynchronous(true);
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		liveChecks(wavDir, livePart);
		if (liveOnly) {
			System.out.println(problems == 0 ? "\nOK" : "\n" + problems + " PROBLEMS");
			System.exit(problems == 0 ? 0 : 1);
		}
		final String sine = writeSine("GrainCheck Sine.wav", P.MIDI_NOTE_FREQUENCY_HZ[48]);
		final String hiSine = writeSine("GrainCheck 15k.wav", 15000);
		// the 8th harmonic of the root: Key on aligns grains to root periods
		final String kSine = writeSine("GrainCheck C6.wav", 8 * P.MIDI_NOTE_FREQUENCY_HZ[48]);
		final float sr = P.SAMPLE_RATE_HZ;

		System.out.println("== Pitch (a sine sample, root C3, defaults; the sine is 2.5 ¢ sharp)");
		for (int note : new int[] { 36, 48, 60, 72, 84 }) {
			final float[] v = granular(sine, sine);
			final float[] y = render(v, new int[] { note }, 1.5, 0);
			final double want = P.MIDI_NOTE_FREQUENCY_HZ[note] * Math.pow(2, 2.5 / 1200);
			final double f = peak(y, (int) (.4 * sr), 32768, sr, want);
			final double cents = 1200 * Math.log(f / want) / Math.log(2);
			final boolean ok = Math.abs(cents) < 5;
			System.out.printf(Locale.ROOT, "  note %d: %.2f Hz, want %.2f Hz, %+.1f ¢ %s%n", note, f, want, cents, ok ? "" : "PROBLEM");
			if (!ok) problems++;
		}

		System.out.println("\n== Aliasing: a 15 kHz sine played above Nyquist must vanish, a C6 one played up must stay (against the root)");
		{
			final double ref = rmsDb(render(granular(hiSine, hiSine), new int[] { 48 }, 1.2, 0), (int) (.4 * sr));
			for (int note : new int[] { 51, 55, 60, 72, 84 }) {
				final double ratio = Math.pow(2, (note - 48) / 12.0);
				final double db = rmsDb(render(granular(hiSine, hiSine), new int[] { note }, 1.2, 0), (int) (.4 * sr)) - ref;
				final boolean above = 15000 * ratio > sr / 2;
				final boolean ok = !above || db < -60;
				System.out.printf(Locale.ROOT, "  15 kHz ×%.2f (%5.1f kHz%s): %6.1f dB %s%n", ratio, 15 * ratio,
						above ? ", above Nyquist" : "", db, ok ? "" : "PROBLEM");
				if (!ok) problems++;
			}
			final double kRef = rmsDb(render(granular(kSine, kSine), new int[] { 48 }, 1.2, 0), (int) (.4 * sr));
			for (int note : new int[] { 60, 72, 84 }) {
				final double ratio = Math.pow(2, (note - 48) / 12.0);
				final double db = rmsDb(render(granular(kSine, kSine), new int[] { note }, 1.2, 0), (int) (.4 * sr)) - kRef;
				final boolean ok = Math.abs(db) < 1.5;
				System.out.printf(Locale.ROOT, "  C6 sine ×%.0f (%5.0f Hz kept): %+5.1f dB %s%n", ratio, 1046.5 * ratio, db, ok ? "" : "PROBLEM");
				if (!ok) problems++;
			}
		}

		System.out.println("\n== Level: a held C3 against Init VA's, OSC 1 alone (two detuned oscillators beat)");
		final float[] va = P.defaultValues().clone();
		OscLevels.setMix(va, 0, .8f);
		final double vaDb = rmsDb(render(va, new int[] { 48 }, 1.5, 0), (int) (.5 * sr));
		for (String name : SampleLibrary.BUNDLED) {
			final float[] v = granular(name, name);
			final double db = rmsDb(render(v, new int[] { 48 }, 1.5, 0), (int) (.5 * sr)) - vaDb;
			System.out.printf(Locale.ROOT, "  %-12s %+5.1f dB%n", name, db);
		}
		for (String d : new String[] { "density .2", "density .95" }) {
			final float[] v = granular(SampleLibrary.BUNDLED[1], SampleLibrary.BUNDLED[1]);
			v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = Float.parseFloat(d.split(" ")[1]);
			final double db = rmsDb(render(v, new int[] { 48 }, 1.5, 0), (int) (.5 * sr)) - vaDb;
			System.out.printf(Locale.ROOT, "  %s, %-11s %+5.1f dB%n", SampleLibrary.displayName(SampleLibrary.BUNDLED[1]), d, db);
		}

		System.out.println("\n== Sync 2: OSC 2 alone (Granular, Voice) under OSC 1 (VA), level with Sync against without");
		for (int note : new int[] { 36, 48, 60, 72, 84 }) {
			final float[] v = granular(SampleLibrary.BUNDLED[0], SampleLibrary.BUNDLED[0]);
			v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.BLEP);
			OscLevels.setMix(v, 1, .8f);
			v[P.OSC2_TUNING] = .5f + 7 / 48f; // a fifth up: sync is heard against another pitch
			final float[] yp = render(v, new int[] { note }, 1.2, 0);
			final double plain = rmsDb(yp, (int) (.4 * sr));
			v[P.OSC2_SYNC] = 1;
			final float[] ys = render(v, new int[] { note }, 1.2, 0);
			final double synced = rmsDb(ys, (int) (.4 * sr));
			// synced, OSC 2 repeats at OSC 1's period
			final double lag = sr / P.MIDI_NOTE_FREQUENCY_HZ[note];
			final double rs = corrAt(ys, (int) (.4 * sr), (int) (1.1 * sr), lag), rp = corrAt(yp, (int) (.4 * sr), (int) (1.1 * sr), lag);
			final boolean ok = synced - plain > -6 && rs > .8 && rs > rp + .3;
			System.out.printf(Locale.ROOT, "  note %d: %+5.1f dB, repeats at OSC 1's period %.2f (unsynced %.2f) %s%n", note, synced - plain, rs, rp, ok ? "" : "PROBLEM");
			if (!ok) problems++;
		}

		System.out.println("\n== Once: Kalimba (2.5 s) held 6 s; what sounds after the playhead ran out, against the first second");
		for (String dir : new String[] { "forwards", "backwards" }) {
			for (float once : new float[] { 0, 1 }) {
				final float[] v = granular("Kalimba.wav", "Kalimba.wav");
				v[P.GRAN1_ONCE] = once;
				v[P.AMP_ENV_S] = 1;
				if (dir.equals("backwards")) { v[P.GRAN1_POSITION] = .5f; v[P.GRAN1_MOVEMENT] = .25f; } // from the middle at ×−1
				final float[] y = render(v, new int[] { 60 }, 6, 0);
				final double first = rmsDb(java.util.Arrays.copyOfRange(y, (int) (.05 * sr), (int) (1.0 * sr)), 0);
				final double after = rmsDb(java.util.Arrays.copyOfRange(y, (int) (3.2 * sr), (int) (5.9 * sr)), 0) - first;
				final boolean ok = once > 0 ? after < -60 : after > -40;
				System.out.printf(Locale.ROOT, "  %-9s Once %s: %6.1f dB %s%n", dir, once > 0 ? "on " : "off", after, ok ? "" : "PROBLEM");
				if (!ok) problems++;
			}
		}

		System.out.println("\n== Width past the stop: a grain longer than 8 grains' spacing is cut by the next in its slot (Voice, C3, held)");
		{
			final String[] winNames = GranularOscillator.WINDOW_NAMES;
			for (float dens : new float[] { .65f, .9f, 1f }) {
				final float stop = GranularOscillator.widthStop(dens);
				final float[] widths = { stop - .3f, stop - .02f, stop + .02f, stop + .15f, 1f };
				for (int wi = 0; wi < winNames.length; wi++) {
					final double[] db = new double[widths.length];
					for (int k = 0; k < widths.length; k++) {
						final float[] v = granular(SampleLibrary.BUNDLED[0], SampleLibrary.BUNDLED[0]);
						v[P.GRAN1_DENSITY] = dens;
						v[P.GRAN1_WIDTH] = Math.max(0, Math.min(1, widths[k]));
						v[P.GRAN1_WINDOW] = wi / (float) (winNames.length - 1);
						db[k] = rmsDb(render(v, new int[] { 48 }, 1.5, 0), (int) (.5 * sr));
					}
					final StringBuilder line = new StringBuilder();
					boolean ok = true;
					for (int k = 0; k < widths.length; k++) {
						final double d = db[k] - db[1]; // against just below the stop
						if (k > 1 && Math.abs(d) > 6) ok = false;
						line.append(String.format(Locale.ROOT, "  %.2f %s", Math.max(0, Math.min(1, widths[k])),
								k == 1 ? " ref " : String.format(Locale.ROOT, "%+5.1f", d)));
					}
					System.out.printf(Locale.ROOT, "  density %.2f (stop %.2f) %-7s%s dB %s%n", dens, stop, winNames[wi], line, ok ? "" : "PROBLEM");
					if (!ok) problems++;
				}
			}
			// clicks: a sine sample, the flattest window, just below and above the stop
			for (float dens : new float[] { .8f, 1f }) {
				final float stop = GranularOscillator.widthStop(dens);
				final double[] steps = new double[3];
				final float[] ws = { stop - .03f, stop + .03f, 1f };
				for (int k = 0; k < 3; k++) {
					final float[] v = granular(sine, sine);
					v[P.GRAN1_DENSITY] = dens;
					v[P.GRAN1_WIDTH] = ws[k];
					v[P.GRAN1_WINDOW] = 1;
					final float[] y = render(v, new int[] { 48 }, 1.2, 0);
					steps[k] = maxStep(y, (int) (.3 * sr), (int) (1.1 * sr)) / Math.sqrt(Math.pow(10, rmsDb(y, (int) (.3 * sr)) / 10));
				}
				final boolean ok = steps[1] < 1.5 * steps[0] && steps[2] < 1.5 * steps[0];
				System.out.printf(Locale.ROOT, "  clicks, Square, density %.2f: largest step per RMS %.3f below, %.3f above, %.3f at Width 1 %s%n",
						dens, steps[0], steps[1], steps[2], ok ? "" : "PROBLEM");
				if (!ok) problems++;
			}
		}

		System.out.println("\n== Repeatable, robust");
		{
			final float[] v = granular(SampleLibrary.BUNDLED[3], SampleLibrary.BUNDLED[1]);
			v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .6f;
			final float[] a = render(v, new int[] { 48, 55, 64 }, 1, 0), b = render(v, new int[] { 48, 55, 64 }, 1, 0);
			boolean same = a.length == b.length;
			for (int i = 0; same && i < a.length; i++) same = a[i] == b[i];
			System.out.println("  two renders with Spray " + (same ? "identical" : "DIFFER: PROBLEM"));
			if (!same) problems++;
		}
		for (float bad : new float[] { Float.NaN, -3, 7, Float.POSITIVE_INFINITY }) {
			final float[] v = granular(SampleLibrary.BUNDLED[1], SampleLibrary.BUNDLED[0]);
			for (int ix = P.GRAN1_POSITION; ix <= P.GRAN2_KEY; ix++) v[ix] = bad;
			// LFO 1 on OSC 1's Position and OSC 2's Width at that depth
			v[ModMatrix.param(2, ModMatrix.F_SOURCE)] = v[ModMatrix.param(3, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_LFO1);
			v[ModMatrix.param(2, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.oscTarget(1, P.OscillatorMode.GRANULAR, ModMatrix.K_GRAN_POSITION));
			v[ModMatrix.param(3, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.oscTarget(2, P.OscillatorMode.GRANULAR, ModMatrix.K_GRAN_WIDTH));
			v[ModMatrix.param(2, ModMatrix.F_DEPTH)] = v[ModMatrix.param(3, ModMatrix.F_DEPTH)] = bad;
			check("every Granular value " + bad, render(v, new int[] { 48, 96 }, 1, 0));
		}
		{
			final float[] v = granular(SampleLibrary.BUNDLED[0], SampleLibrary.BUNDLED[2]);
			OscLevels.setMix(v, .5f, .8f);
			v[P.OSC2_SYNC] = 1;
			v[P.OSC2_AM] = .7f;
			check("ring and sync, both Granular", render(v, new int[] { 48 }, 1, 0));
			v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.BLEP);
			check("ring and sync under VA", render(v, new int[] { 48 }, 1, 0));
			v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
			v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.FM);
			check("Granular carrier, FM ring and sync", render(v, new int[] { 48 }, 1, 0));
		}
		{
			final float[] v = granular(SampleLibrary.BUNDLED[0], SampleLibrary.BUNDLED[0]);
			final float[] y = render(v, new int[] { 48 }, 1.5, .5); // swaps OSC 1 to Bells after .5 s
			check("a sample swap under a held note", y);
			System.out.printf(Locale.ROOT, "  largest step around the swap: %.3f (elsewhere %.3f)%n",
					maxStep(y, (int) (.45 * sr), (int) (.6 * sr)), maxStep(y, (int) (.2 * sr), (int) (.4 * sr)));
		}

		System.out.println("\n== Render cost (8 voices, both oscillators Granular, render time / audio time, this machine)");
		for (String c : new String[] { "default", "8 grains each, long", "dense short" }) {
			final float[] v = granular(SampleLibrary.BUNDLED[1], SampleLibrary.BUNDLED[0]);
			if (c.startsWith("8")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = 1; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = .8f; }
			if (c.startsWith("dense")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = .2f; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = 1; }
			final int[] chord = { 36, 43, 48, 55, 60, 64, 67, 72 };
			render(v, chord, 4, 0); // JIT
			final long t0 = System.nanoTime();
			render(v, chord, 8, 0);
			final double load = (System.nanoTime() - t0) / 1e9 / 8 * 100;
			final float[] vaV = P.defaultValues().clone();
			render(vaV, chord, 4, 0);
			final long t1 = System.nanoTime();
			render(vaV, chord, 8, 0);
			final double vaLoad = (System.nanoTime() - t1) / 1e9 / 8 * 100;
			System.out.printf(Locale.ROOT, "  %-22s %5.1f %%  (Init VA %4.1f %%)%n", c, load, vaLoad);
		}

		if (wavDir != null) {
			System.out.println("\n== WAVs in " + wavDir);
			final String[] samples = extra != null
					? new String[] { extra, SampleLibrary.BUNDLED[0], SampleLibrary.BUNDLED[1], SampleLibrary.BUNDLED[2], SampleLibrary.BUNDLED[3] }
					: SampleLibrary.BUNDLED;
			for (String name : samples) {
				final String base = SampleLibrary.displayName(name).replace(' ', '-');
				float[] v = granular(name, name);
				OscLevels.setMix(v, .5f, .8f);
				save(wavDir, base + "-1-default-chord", render(v, new int[] { 48, 55, 60, 64 }, 5, 0));
				v = granular(name, name); OscLevels.setMix(v, .5f, .8f);
				v[P.GRAN1_MOVEMENT] = v[P.GRAN2_MOVEMENT] = .6f; // slow
				v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .35f;
				v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = .8f;
				v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = .55f;
				save(wavDir, base + "-2-slow-spray-cloud", render(v, new int[] { 48, 60, 67 }, 6, 0));
				v = granular(name, name); OscLevels.setMix(v, .5f, .8f);
				v[P.GRAN1_MOVEMENT] = v[P.GRAN2_MOVEMENT] = .5f; // freeze
				v[P.GRAN1_POSITION] = v[P.GRAN2_POSITION] = .3f;
				v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = .3f;
				v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = .9f;
				v[P.GRAN1_WINDOW] = v[P.GRAN2_WINDOW] = .67f;
				save(wavDir, base + "-3-frozen-buzz-notes", render(v, new int[] { 36 }, 1.2, 0, 48, 60, 72));
			}
		}
		System.out.println(problems == 0 ? "\nAll good." : "\n" + problems + " problem(s).");
		System.exit(problems == 0 ? 0 : 1);
	}

	/** Defaults with Granular on both oscillators, OSC 1 on {@code s1}, OSC 2 on {@code s2}, filters off. */
	/** OSC 1's engine into OSC 2's live grains, the grains alone; no filters. */
	private static float[] live(P.OscillatorMode osc1) {
		final float[] v = P.defaultValues().clone();
		v[P.OSC_MODE] = P.modeValue(osc1);
		v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
		v[P.FILTER1_ON] = v[P.FILTER2_ON] = 0;
		v[P.OSC1_LEVEL] = 0;
		v[P.OSC2_LEVEL] = .8f;
		v[P.AMP_ENV_S] = 1;
		v[P.GRAN2_SOURCE] = 1;
		v[P.OSC1_WAVE] = .5f;
		grains(v, .15f, 80, 30);
		sample1 = sample2 = SampleLibrary.BUNDLED[0];
		return v;
	}

	/** slot 1: the wheel on a target */
	private static void slotOne(float[] v, int target, float depth) {
		v[ModMatrix.param(0, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_WHEEL);
		v[ModMatrix.param(0, ModMatrix.F_TARGET)] = ModMatrix.value(target);
		v[ModMatrix.param(0, ModMatrix.F_DEPTH)] = depth;
	}

	private static void grains(float[] v, float position, double ms, double hz) {
		v[P.GRAN2_POSITION] = position;
		v[P.GRAN2_WIDTH] = (float) (Math.log(ms / 5) / Math.log(100));
		v[P.GRAN2_DENSITY] = (float) (Math.log(hz) / Math.log(200));
	}

	private static float moveValue(double m) { return (float) (.5 + .5 * Math.signum(m) * Math.sqrt(Math.abs(m) / 4)); }

	private static double db(float[] y, double a, double b) {
		return rmsDb(java.util.Arrays.copyOfRange(y, (int) (a * P.SAMPLE_RATE_HZ), (int) (b * P.SAMPLE_RATE_HZ)), 0);
	}

	/** level over windows of 10 ms, or two cycles of a lower note, dB between the 5th and the 95th percentile */
	private static double swing(float[] y, double a, double b, double hz) {
		final java.util.List<Double> l = new java.util.ArrayList<>();
		final double w = Math.max(.01, 2 / hz);
		for (double t = a; t + w < b; t += .01) l.add(db(y, t, t + w));
		java.util.Collections.sort(l);
		return l.get(l.size() * 95 / 100) - l.get(l.size() * 5 / 100);
	}

	private static double cents(float[] y, double from, double want) {
		return 1200 * Math.log(peak(y, (int) (from * P.SAMPLE_RATE_HZ), 32768, P.SAMPLE_RATE_HZ, want) / want) / Math.log(2);
	}

	/** the level of a steady tone near hz (1.5 % either way: the oscillators drift) */
	private static double tone(float[] y, double from, double to, double hz) {
		final int o = (int) (from * P.SAMPLE_RATE_HZ), n = (int) ((to - from) * P.SAMPLE_RATE_HZ);
		double best = 1e-9;
		for (double f = hz * .985; f <= hz * 1.015; f += .4) {
			double re = 0, im = 0;
			for (int i = 0; i < n; i++) {
				final double w = .5 - .5 * Math.cos(2 * Math.PI * i / n), p = 2 * Math.PI * f * i / P.SAMPLE_RATE_HZ;
				re += w * y[o + i] * Math.cos(p);
				im += w * y[o + i] * Math.sin(p);
			}
			best = Math.max(best, Math.hypot(re, im) * 4 / n);
		}
		return 20 * Math.log10(best);
	}

	private static void verdict(boolean ok, String f, Object... a) {
		System.out.printf(Locale.ROOT, "  " + f + (ok ? "%n" : " PROBLEM%n"), a);
		if (!ok) problems++;
	}

	/** OSC 1 as the source (LiveGrains, patches/GRANLIVE.md): --live runs these alone. */
	private static void liveChecks(File wavDir, int part) throws IOException {
		final P.OscillatorMode VA = P.OscillatorMode.BLEP, EXC = P.OscillatorMode.EXITER;
		final double a3 = P.MIDI_NOTE_FREQUENCY_HZ[57];
		if (part == 0 || part == 1) {
		System.out.println("\n== OSC 1 as source: a held A3, pitch and level swing by Tune and Reverse");
		for (P.OscillatorMode m : new P.OscillatorMode[] { VA, P.OscillatorMode.FM, P.OscillatorMode.ADDITIVE, P.OscillatorMode.WEST, P.OscillatorMode.WAVETABLE })
			for (float rev : new float[] { 0, 1 }) for (int st : m == VA || m == P.OscillatorMode.FM ? new int[] { -24, -12, 0, 7, 12, 24 } : new int[] { 0, 12 }) {
				final float[] v = live(m);
				v[P.GRAN2_REVERSE] = rev;
				v[P.OSC2_TUNING] = .5f + st / 48f;
				final float[] y = render(v, new int[] { 57 }, 3, 0);
				final double c = cents(y, 1, a3 * Math.pow(2, st / 12.)), sw = swing(y, 1, 2.9, a3 * Math.pow(2, st / 12.));
				verdict(Math.abs(c) < 3 && sw < 3, "%-9s reverse %.0f %+3d st: %+5.1f ¢, swing %4.1f dB, level %6.1f dB", m, rev, st, c, sw, db(y, 1, 2.9));
			}
		System.out.println("\n== Slots: the wheel on Pitch 2 transposes, on Pitch only what OSC 1 plays; on Feedback and Reverse as their faders");
		for (int t : new int[] { ModMatrix.T_PITCH2, ModMatrix.T_PITCH }) {
			final float[] v = live(VA);
			slotOne(v, t, (float) (.5 + .5 * Math.pow(.25, .25))); // an octave
			wheel = new double[][] { { 0, 1 } };
			final double c = cents(render(v, new int[] { 57 }, 3, 0), 1, a3 * 2);
			verdict(Math.abs(c) < 6, "%-8s %+5.1f ¢ from the octave", ModMatrix.targetName(t), c);
		}
		for (int k : new int[] { ModMatrix.K_GRAN_FEEDBACK, ModMatrix.K_GRAN_REVERSE }) {
			final float[] v = live(VA);
			final float[] plain = render(v, new int[] { 57 }, 2, 0);
			v[k == ModMatrix.K_GRAN_FEEDBACK ? P.GRAN2_FEEDBACK : P.GRAN2_REVERSE] = 1;
			final float[] fader = render(v, new int[] { 57 }, 2, 0);
			v[k == ModMatrix.K_GRAN_FEEDBACK ? P.GRAN2_FEEDBACK : P.GRAN2_REVERSE] = 0;
			slotOne(v, ModMatrix.oscTarget(2, P.OscillatorMode.GRANULAR, k), 1);
			wheel = new double[][] { { 0, 1 } };
			final float[] slot = render(v, new int[] { 57 }, 2, 0);
			verdict(Math.abs(db(slot, .5, 1.9) - db(fader, .5, 1.9)) < .5 && !java.util.Arrays.equals(slot, plain), "%-22s %6.1f dB, its fader %6.1f, without %6.1f",
				ModMatrix.targetName(ModMatrix.oscTarget(2, P.OscillatorMode.GRANULAR, k)), db(slot, .5, 1.9), db(fader, .5, 1.9), db(plain, .5, 1.9));
		}
		wheel = null;
		System.out.println("\n== Level: the grains against OSC 1 itself, both at the same Level");
		for (P.OscillatorMode m : P.OscillatorMode.values()) {
			if (m == P.OscillatorMode.OFF || m == EXC || m == P.OscillatorMode.MODAL) continue;
			final float[] v = live(m);
			final double g = db(render(v, new int[] { 57 }, 2, 0), .5, 1.9);
			v[P.OSC1_LEVEL] = .8f; v[P.OSC2_LEVEL] = 0;
			verdict(true, "%-9s %+5.1f dB", m, g - db(render(v, new int[] { 57 }, 2, 0), .5, 1.9));
		}
		}
		if (part == 0 || part == 2) {
		System.out.println("\n== Movement: a plucked A3 held 8 s (Exciter); level at 1, 3, 7 s");
		final float[] self = live(EXC);
		self[P.EXC1_DECAY] = PLUCK;
		self[P.OSC1_LEVEL] = .8f;
		self[P.OSC2_LEVEL] = 0;
		final float[] pluck = render(self, new int[] { 57 }, 8, 0);
		System.out.printf(Locale.ROOT, "  OSC 1 alone: %6.1f %6.1f %6.1f dB%n", db(pluck, .5, 1.5), db(pluck, 2.5, 3.5), db(pluck, 6.5, 7.5));
		for (double[] q : new double[][] { { 1, .1 }, { .5, .1 }, { .1, .1 }, { 0, .1 }, { 0, .25 }, { -.3, .4 }, { -1, .6 } }) for (float rev : new float[] { 0, 1 }) {
			final float[] v = live(EXC);
			v[P.EXC1_DECAY] = PLUCK;
			grains(v, (float) q[1], 150, 30);
			v[P.GRAN2_MOVEMENT] = moveValue(q[0]);
			v[P.GRAN2_REVERSE] = rev;
			final float[] y = render(v, new int[] { 57 }, 8, 0);
			final double late = db(y, 6.5, 7.5);
			verdict(q[0] == 1 ? late < db(pluck, 6.5, 7.5) + 6 : q[0] == 0 ? late > -45 && Math.abs(cents(y, 5, a3)) < 5 : late < 0,
				"×%+.1f Position %.2f reverse %.0f: %6.1f %6.1f %6.1f dB, largest step %.2f", q[0], q[1], rev, db(y, .5, 1.5), db(y, 2.5, 3.5), late, maxStep(y, (int) (.1 * P.SAMPLE_RATE_HZ), y.length));
		}
		System.out.println("\n== The wheel freezes a playing pluck (slot 1: Wheel to Movement, down at 0.6 s, back at 5 s)");
		for (P.OscillatorMode m : new P.OscillatorMode[] { VA, EXC }) {
			final float[] v = live(m);
			v[P.EXC1_DECAY] = PLUCK;
			grains(v, .2f, 150, 30);
			v[ModMatrix.param(0, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_WHEEL);
			v[ModMatrix.param(0, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.oscTarget(2, P.OscillatorMode.GRANULAR, ModMatrix.K_GRAN_MOVEMENT));
			v[ModMatrix.param(0, ModMatrix.F_DEPTH)] = (float) (.5 - .5 * Math.pow(.25, .25)); // a quarter of the travel down: ×1 to 0
			wheel = new double[][] { { .6, 1 }, { 5, 0 } };
			final float[] y = render(v, new int[] { 57 }, 7, 0);
			wheel = null;
			if (wavDir != null) save(wavDir, "live-wheel-" + m, y);
			// the splice must not step more than the sound does by itself
			final double around = Math.max(maxStep(y, (int) (.55 * 48000), (int) (.75 * 48000)), maxStep(y, (int) (4.95 * 48000), (int) (5.3 * 48000)));
			final double alone = maxStep(y, (int) (.2 * 48000), (int) (.5 * 48000));
			verdict(db(y, 4, 4.9) > -45 && around < 1.5 * alone + .02, "%-9s before %6.1f, frozen %6.1f, after %6.1f dB; largest step %.3f, before %.3f", m, db(y, .3, .6), db(y, 4, 4.9), db(y, 6, 6.9), around, alone);
		}
		System.out.println("\n== Once: ×0.5 from the start, held 8 s, the recording (2.5 s) lasts 5 s");
		for (float once : new float[] { 0, 1 }) {
			final float[] v = live(VA);
			grains(v, 0, 80, 30);
			v[P.GRAN2_MOVEMENT] = moveValue(.5);
			v[P.GRAN2_ONCE] = once;
			final float[] y = render(v, new int[] { 57 }, 8, 0);
			final double late = db(y, 6, 7.9);
			verdict(once > 0 ? late < -80 : late > -40, "Once %s: first second %6.1f, after the end %6.1f dB", once > 0 ? "on " : "off", db(y, .1, 1), late);
		}
		}
		if (part == 0 || part == 3) {
		System.out.println("\n== Feedback: a held A2, saw and pluck, 12 s; it must stay bounded");
		for (float fb : new float[] { .5f, .8333f, 1 }) for (int st : new int[] { 0, 12, -12 }) for (float rev : new float[] { 0, .5f, 1 }) {
			final StringBuilder b = new StringBuilder();
			boolean ok = true;
			for (P.OscillatorMode m : new P.OscillatorMode[] { VA, EXC }) {
				final float[] v = live(m);
				grains(v, .35f, 200, 20);
				v[P.GRAN2_FEEDBACK] = fb;
				v[P.GRAN2_REVERSE] = rev;
				v[P.OSC2_TUNING] = .5f + st / 48f;
				final float[] y = render(v, new int[] { 45 }, 12, 0);
				final double x = db(y, 1, 2), z = db(y, 10.5, 11.5);
				float pk = 0;
				for (float q : y) pk = Float.isFinite(q) ? Math.max(pk, Math.abs(q)) : 99;
				ok &= pk < 4 && z < x + 6;
				b.append(String.format(Locale.ROOT, "  %s %6.1f %6.1f %6.1f dB peak %.2f", m, x, db(y, 5, 6), z, pk));
			}
			verdict(ok, "%3.0f %% %+3d st reverse %.1f:%s", fb * 120, st, rev, b);
		}
		System.out.println("\n== Feedback climbs: a held sine, each pass transposed again; dB against the pass before (without the grains' fit: -7 and less)");
		for (int st : new int[] { 12, 7, 4, -5, -12 }) for (double[] g : new double[][] { { 50, 31 }, { 200, 20 } }) {
			final float[] v = live(P.OscillatorMode.FM);
			v[P.FM1_AMOUNT] = v[P.FM1_FEEDBACK] = 0;
			grains(v, .35f, g[0], g[1]);
			v[P.GRAN2_FEEDBACK] = .8333f;
			v[P.OSC2_TUNING] = .5f + st / 48f;
			final float[] y = render(v, new int[] { 57 }, 3.2, 0);
			final double r = Math.pow(2, st / 12.), a = tone(y, 2, 3, 220 * r), b = tone(y, 2, 3, 220 * r * r), c = tone(y, 2, 3, 220 * r * r * r);
			verdict(b - a > -5 && c - b > -5, "%+3d st, %3.0f ms: %5.1f %5.1f", st, g[0], b - a, c - b);
		}
		}
		if (part != 0 && part != 4) return;
		System.out.println("\n== Robust: extremes, out of range, NaN; repeatable; the source switched under a held note");
		final java.util.Random rr = new java.util.Random(5);
		for (int k = 0; k < 24; k++) {
			final P.OscillatorMode[] all = P.OscillatorMode.values();
			final float[] v = live(all[k % all.length]);
			for (int ix : new int[] { P.GRAN2_POSITION, P.GRAN2_WIDTH, P.GRAN2_DENSITY, P.GRAN2_MOVEMENT, P.GRAN2_SPRAY, P.GRAN2_WINDOW, P.GRAN2_FEEDBACK, P.GRAN2_REVERSE, P.OSC2_TUNING, P.OSC1_TUNING, P.OSC2_AM, P.GRAN2_ONCE })
				v[ix] = k < 8 ? rr.nextInt(3) / 2f : rr.nextFloat();
			if (k % 2 == 0) v[P.GRAN2_ONCE] = 0;
			if (k == 22) v[P.GRAN2_POSITION] = v[P.GRAN2_FEEDBACK] = Float.NaN;
			if (k == 23) { v[P.GRAN2_WIDTH] = 5; v[P.GRAN2_DENSITY] = -3; v[P.GRAN2_POSITION] = 9; }
			check("random " + k + " " + all[k % all.length] + String.format(Locale.ROOT, " pos %.1f move %+.1f once %.0f", v[P.GRAN2_POSITION], GranularOscillator.movement(v[P.GRAN2_MOVEMENT]), Math.ceil(v[P.GRAN2_ONCE])), render(v, new int[] { 33 + k, 57, 69, 81 }, 3.2, 0, 40, 88));
		}
		final float[] v = live(EXC);
		v[P.GRAN2_SPRAY] = v[P.GRAN2_REVERSE] = .5f;
		verdict(java.util.Arrays.equals(render(v, new int[] { 57 }, 2, 0), render(v, new int[] { 57 }, 2, 0)), "the same render twice");
		sourceAt = 1;
		final float[] y = render(live(VA), new int[] { 57 }, 2, 0);
		sourceAt = 0;
		if (wavDir != null) save(wavDir, "live-switch", y);
		verdict(maxStep(y, (int) (.98 * 48000), (int) (1.1 * 48000)) < 1.5 * maxStep(y, (int) (.3 * 48000), (int) (.9 * 48000)), "OSC 1 to the sample: largest step %.3f, before %.3f",
			maxStep(y, (int) (.98 * 48000), (int) (1.1 * 48000)), maxStep(y, (int) (.3 * 48000), (int) (.9 * 48000)));
	}

	/** the Exciter's Decay for a pluck that is soon gone */
	private static final float PLUCK = .55f;
	/** render moves the wheel: { second, value } */
	private static double[][] wheel = null;
	/** render switches OSC 2's Granular back to its sample then */
	private static double sourceAt = 0;

	private static float[] granular(String s1, String s2) {
		final float[] v = P.defaultValues().clone();
		v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
		v[P.FILTER1_ON] = v[P.FILTER2_ON] = 0;
		OscLevels.setMix(v, 0, .8f); // OSC 1 alone: two detuned oscillators beat
		sample1 = s1;
		sample2 = s2;
		return v;
	}

	private static String sample1, sample2;

	private static final int BUF = 64;

	/** Renders notes held for {@code seconds} (mono, L + R), the release cut. With {@code swapAt} > 0
	 * OSC 1's sample changes to Bells then. Later {@code more} notes: one after another, each 1.2 s. */
	private static float[] render(float[] v, int[] notes, double seconds, double swapAt, int... more) {
		P.setToDefaults();
		Seeds.reset(0x6EA1L);
		SampleLibrary.select(1, sample1);
		SampleLibrary.select(2, sample2);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(BUF), R = FloatBuffer.allocate(BUF);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, BUF); }
		final float sr = P.SAMPLE_RATE_HZ;
		final double total = seconds + more.length * 1.2;
		final float[] out = new float[(int) (total * sr / BUF) * BUF];
		for (int n : notes) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, n, 100, 0);
		int[] held = notes;
		int nextMore = 0;
		boolean swapped = false;
		for (int o = 0; o < out.length; o += BUF) {
			final double t = o / sr;
			if (!swapped && swapAt > 0 && t >= swapAt) { SampleLibrary.select(1, SampleLibrary.BUNDLED[2]); swapped = true; }
			if (nextMore < more.length && t >= seconds + nextMore * 1.2) {
				for (int n : held) s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, n, 0, 0);
				held = new int[] { more[nextMore++] };
				s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, held[0], 100, 0);
			}
			if (wheel != null) for (double[] q : wheel) if (t >= q[0] && t < q[0] + BUF / sr) P.set(P.MOD_WHEEL, (float) q[1]);
			if (sourceAt > 0 && t >= sourceAt) P.set(P.GRAN2_SOURCE, 0);
			L.rewind(); R.rewind();
			P.interpolate();
			s.process(bufs, BUF);
			for (int i = 0; i < BUF; i++) out[o + i] = L.get(i) + R.get(i);
		}
		return out;
	}

	private static void check(String what, float[] y) {
		double peak = 0;
		boolean finite = true;
		for (float x : y) { if (!Float.isFinite(x)) finite = false; else peak = Math.max(peak, Math.abs(x)); }
		final boolean ok = finite && peak < 8;
		System.out.printf(Locale.ROOT, "  %-40s peak %.2f %s%n", what, peak, finite ? (ok ? "" : "PROBLEM") : "NOT FINITE: PROBLEM");
		if (!ok) problems++;
	}

	/** Normalised correlation of y with itself {@code lag} samples later (fractional lag: linear). */
	private static double corrAt(float[] y, int from, int to, double lag) {
		final int l = (int) lag;
		final double f = lag - l;
		double xy = 0, xx = 0, yy = 0;
		for (int i = from; i < to - l - 1; i++) {
			final double b = y[i + l] * (1 - f) + y[i + l + 1] * f;
			xy += y[i] * b; xx += y[i] * y[i]; yy += b * b;
		}
		return xy / Math.sqrt(xx * yy + 1e-30);
	}

	private static double maxStep(float[] y, int from, int to) {
		double m = 0;
		for (int i = from + 1; i < to; i++) m = Math.max(m, Math.abs(y[i] - y[i - 1]));
		return m;
	}

	private static double rmsDb(float[] y, int from) {
		double acc = 0;
		for (int i = from; i < y.length; i++) acc += y[i] * y[i];
		return 10 * Math.log10(acc / (y.length - from) + 1e-30);
	}

	/** The strongest frequency within a semitone of {@code near} (Blackman-Harris FFT, parabolic on log magnitude). */
	private static double peak(float[] y, int from, int size, float sr, double near) {
		final double[] re = new double[size], im = new double[size];
		for (int i = 0; i < size; i++) {
			final double x = i / (double) (size - 1);
			re[i] = y[from + i] * (.35875 - .48829 * Math.cos(2 * Math.PI * x) + .14128 * Math.cos(4 * Math.PI * x) - .01168 * Math.cos(6 * Math.PI * x));
		}
		fft(re, im);
		final int lo = (int) (near / 1.06 * size / sr), hi = (int) Math.ceil(near * 1.06 * size / sr);
		int at = lo;
		for (int k = lo; k <= hi; k++) if (mag(re, im, k) > mag(re, im, at)) at = k;
		final double a = Math.log(mag(re, im, at - 1) + 1e-30), b = Math.log(mag(re, im, at) + 1e-30), c = Math.log(mag(re, im, at + 1) + 1e-30);
		final double shift = .5 * (a - c) / (a - 2 * b + c);
		return (at + (Double.isFinite(shift) ? shift : 0)) * sr / size;
	}

	private static double mag(double[] re, double[] im, int k) {
		return re[k] * re[k] + im[k] * im[k];
	}

	/** Fundamental by autocorrelation (parabolic peak) between 30 Hz and 2 kHz. */
	private static double pitch(float[] y, int from, int to, float sr) {
		final int minLag = (int) (sr / 2000), maxLag = (int) (sr / 30);
		final double[] r = new double[maxLag + 2];
		for (int lag = minLag - 1; lag <= maxLag + 1; lag++) {
			double acc = 0, e1 = 0, e2 = 0;
			for (int i = from; i < to - lag; i++) { acc += y[i] * y[i + lag]; e1 += y[i] * y[i]; e2 += y[i + lag] * y[i + lag]; }
			r[lag] = acc / Math.sqrt(e1 * e2 + 1e-30);
		}
		// the first lag that comes close to the best: the fundamental, not a multiple
		double best = 0;
		for (int lag = minLag; lag <= maxLag; lag++) best = Math.max(best, r[lag]);
		int at = minLag;
		for (int lag = minLag; lag <= maxLag; lag++) {
			if (r[lag] >= .9 * best && r[lag] >= r[lag - 1] && r[lag] >= r[lag + 1]) { at = lag; break; }
		}
		final double a = r[at - 1], b = r[at], c = r[at + 1];
		final double shift = .5 * (a - c) / (a - 2 * b + c);
		return sr / (at + (Double.isFinite(shift) ? shift : 0));
	}

	/** Energy more than 3 % (and 40 Hz) away from f0 and its 8 harmonics, against the whole, in dB (Blackman-Harris, one window). */
	private static double awayFrom(float[] y, int from, int size, float sr, double f0) {
		final double[] re = new double[size], im = new double[size];
		for (int i = 0; i < size; i++) {
			final double x = i / (double) (size - 1);
			final double w = .35875 - .48829 * Math.cos(2 * Math.PI * x) + .14128 * Math.cos(4 * Math.PI * x) - .01168 * Math.cos(6 * Math.PI * x);
			re[i] = y[from + i] * w;
		}
		fft(re, im);
		double all = 0, away = 0;
		for (int k = 1; k < size / 2; k++) {
			final double f = k * sr / (double) size, p = re[k] * re[k] + im[k] * im[k];
			all += p;
			boolean near = false;
			for (int h = 1; h <= 8; h++) if (Math.abs(f - h * f0) < Math.max(40, .03 * h * f0)) near = true;
			if (!near) away += p;
		}
		return 10 * Math.log10(away / all + 1e-30);
	}

	private static void fft(double[] re, double[] im) {
		final int n = re.length;
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) j ^= bit;
			j ^= bit;
			if (i < j) { double t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
		}
		for (int len = 2; len <= n; len <<= 1) {
			final double ang = -2 * Math.PI / len;
			for (int i = 0; i < n; i += len) {
				for (int k = 0; k < len / 2; k++) {
					final double c = Math.cos(ang * k), s = Math.sin(ang * k);
					final double xr = re[i + k + len / 2] * c - im[i + k + len / 2] * s;
					final double xi = re[i + k + len / 2] * s + im[i + k + len / 2] * c;
					re[i + k + len / 2] = re[i + k] - xr; im[i + k + len / 2] = im[i + k] - xi;
					re[i + k] += xr; im[i + k] += xi;
				}
			}
		}
	}

	/** A 2 s sine with root 48 into the samples folder (whole cycles: C3 comes out 2.5 ¢ sharp). */
	private static String writeSine(String name, double f) throws IOException {
		SampleLibrary.DIR.mkdirs();
		final int sr = 48000, n = sr * 2;
		final double fLoop = Math.round(f * 2) / 2.0; // whole cycles in 2 s
		final short[] pcm = new short[n];
		for (int i = 0; i < n; i++) pcm[i] = (short) Math.round(Math.sin(2 * Math.PI * fLoop * i / sr) * 30000);
		writeWav(new File(SampleLibrary.DIR, name), pcm, sr, 48);
		return name;
	}

	private static void save(File dir, String base, float[] y) throws IOException {
		double peak = 1e-9;
		for (float x : y) peak = Math.max(peak, Math.abs(x));
		final double g = .9 / peak;
		final short[] pcm = new short[y.length];
		for (int i = 0; i < y.length; i++) pcm[i] = (short) Math.round(y[i] * g * 32767);
		writeWav(new File(dir, base + ".wav"), pcm, (int) P.SAMPLE_RATE_HZ, -1);
		System.out.println("  " + base + ".wav");
	}

	private static void writeWav(File f, short[] pcm, int sr, int root) throws IOException {
		try (OutputStream o = new FileOutputStream(f)) {
			final int smpl = root >= 0 ? 8 + 36 : 0;
			final int data = pcm.length * 2;
			o.write("RIFF".getBytes());
			le(o, 4 + 24 + smpl + 8 + data, 4);
			o.write("WAVEfmt ".getBytes());
			le(o, 16, 4); le(o, 1, 2); le(o, 1, 2); le(o, sr, 4); le(o, sr * 2, 4); le(o, 2, 2); le(o, 16, 2);
			if (root >= 0) {
				o.write("smpl".getBytes());
				le(o, 36, 4);
				le(o, 0, 4); le(o, 0, 4); le(o, 1000000000 / sr, 4); le(o, root, 4);
				for (int i = 0; i < 5; i++) le(o, 0, 4);
			}
			o.write("data".getBytes());
			le(o, data, 4);
			final byte[] b = new byte[data];
			for (int i = 0; i < pcm.length; i++) { b[2 * i] = (byte) pcm[i]; b[2 * i + 1] = (byte) (pcm[i] >> 8); }
			o.write(b);
		}
	}

	private static void le(OutputStream o, int v, int bytes) throws IOException {
		for (int i = 0; i < bytes; i++) o.write(v >> (8 * i));
	}
}
