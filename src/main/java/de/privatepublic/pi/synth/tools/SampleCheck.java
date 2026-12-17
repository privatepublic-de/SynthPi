package de.privatepublic.pi.synth.tools;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;

import de.privatepublic.pi.synth.sample.Sample;
import de.privatepublic.pi.synth.sample.SampleBuilder;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.sample.WavReader;

/**
 * Checks the Granular engine's sample handling: reads WAV files (default: the
 * bundled ones) and prints what the engine would get (length, root key, cut,
 * build time, an outline), compares 16-bit files with what javax.sound
 * reads, measures the octave levels' filters with test tones, and loads
 * through {@link SampleLibrary} on its loader thread, missing files included.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.SampleCheck [--rate HZ] [FILE.wav ...]
 * </pre>
 */
public final class SampleCheck {

	public static void main(String[] args) throws Exception {
		float rate = 48000;
		final List<String> files = new ArrayList<>();
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--rate")) rate = Float.parseFloat(args[++i]);
			else files.add(args[i]);
		}
		int problems = 0;
		System.out.println("== Files at " + (int) rate + " Hz");
		if (files.isEmpty()) {
			for (String b : SampleLibrary.BUNDLED) problems += check(b, () -> SampleCheck.class.getResourceAsStream("/audio/samples/" + b), null, rate);
		}
		else {
			for (String f : files) problems += check(new File(f).getName(), () -> new FileInputStream(f), new File(f), rate);
		}
		System.out.println("\n== Octave levels: a tone kept (0.35 of each level's rate) and one that would alias (0.60)");
		problems += levels(rate);
		System.out.println("\n== Library: loader thread, a missing file");
		problems += library(rate, files);
		System.out.println(problems == 0 ? "\nAll good." : "\n" + problems + " problem(s).");
		System.exit(problems == 0 ? 0 : 1);
	}

	interface Opener { InputStream open() throws Exception; }

	private static int check(String name, Opener o, File file, float rate) throws Exception {
		final long t0 = System.nanoTime();
		final WavReader.Decoded d;
		try (InputStream in = o.open()) {
			if (in == null) { System.out.println(name + ": MISSING"); return 1; }
			d = WavReader.read(in, SampleLibrary.MAX_SECONDS);
		}
		final long t1 = System.nanoTime();
		final Sample s = SampleBuilder.build(name, d, rate);
		final long t2 = System.nanoTime();
		System.out.printf(Locale.ROOT, "%-22s %6.2f s from %d Hz, root %s%s, read %d ms, build %d ms, %.1f MB%n",
				name, s.seconds, d.sampleRate(), d.rootNote() < 0 ? "none" : String.valueOf(d.rootNote()),
				d.truncated() ? ", CUT" : "", (t1 - t0) / 1000000, (t2 - t1) / 1000000, s.floats() * 4 / 1048576.0);
		System.out.println("  " + outline(s));
		int problems = 0;
		final float expectSeconds = d.mono().length / (float) d.sampleRate();
		if (Math.abs(s.seconds - expectSeconds) > 2f / d.sampleRate() + 2f / rate) {
			System.out.println("  PROBLEM: length " + s.seconds + " s, file " + expectSeconds + " s");
			problems++;
		}
		for (int k = 0; k < Sample.LEVELS; k++) {
			if (s.level[k].length != s.length[k] + Sample.GUARD_BEFORE + Sample.GUARD_AFTER) {
				System.out.println("  PROBLEM: level " + k + " guards");
				problems++;
			}
		}
		final float[] l0 = s.level[0];
		final int n = s.length[0];
		if (l0[0] != l0[n] || l0[n + 1] != l0[1] || l0[n + 3] != l0[3]) {
			System.out.println("  PROBLEM: guards don't wrap");
			problems++;
		}
		if (file != null) problems += compareJavaSound(file, d);
		return problems;
	}

	/** A 16-bit file must read as javax.sound reads it (averaged channels). */
	private static int compareJavaSound(File file, WavReader.Decoded d) throws Exception {
		try (AudioInputStream ais = AudioSystem.getAudioInputStream(file)) {
			final AudioFormat f = ais.getFormat();
			if (f.getEncoding() != AudioFormat.Encoding.PCM_SIGNED || f.getSampleSizeInBits() != 16 || f.isBigEndian()) {
				System.out.println("  (not 16-bit PCM: no javax.sound comparison)");
				return 0;
			}
			final int ch = f.getChannels();
			final byte[] all = ais.readAllBytes();
			final int frames = Math.min(d.mono().length, all.length / (2 * ch));
			double maxDiff = 0;
			for (int i = 0; i < frames; i++) {
				float sum = 0;
				for (int c = 0; c < ch; c++) {
					final int p = (i * ch + c) * 2;
					sum += (short) ((all[p] & 0xFF) | (all[p + 1] << 8)) / 32768f;
				}
				maxDiff = Math.max(maxDiff, Math.abs(sum / ch - d.mono()[i]));
			}
			System.out.printf(Locale.ROOT, "  javax.sound: %d frames, largest difference %.2e%n", frames, maxDiff);
			return maxDiff < 1e-6 ? 0 : 1;
		}
	}

	private static String outline(Sample s) {
		final String bars = " ▁▂▃▄▅▆▇█";
		final StringBuilder b = new StringBuilder();
		final int cols = 64, per = Sample.OUTLINE_BINS / cols;
		for (int c = 0; c < cols; c++) {
			float m = 0;
			for (int i = c * per; i < (c + 1) * per; i++) m = Math.max(m, Math.max(-s.outline[2 * i], s.outline[2 * i + 1]));
			b.append(bars.charAt(Math.min(8, Math.round(m * 8))));
		}
		return b.toString();
	}

	private static int levels(float rate) throws Exception {
		int problems = 0;
		final int n = (int) rate * 2;
		for (int k = 1; k < Sample.LEVELS; k++) {
			final double levelRate = rate / (1 << k);
			final double pass = gainAt(rate, k, .35 * levelRate, n);
			final double stop = gainAt(rate, k, .60 * levelRate, n);
			final boolean ok = pass > -0.5 && stop < -60;
			System.out.printf(Locale.ROOT, "  level %d (%6.0f Hz): %6.0f Hz %6.1f dB, %6.0f Hz %6.1f dB %s%n",
					k, levelRate, .35 * levelRate, pass, .60 * levelRate, stop, ok ? "" : "PROBLEM");
			if (!ok) problems++;
		}
		return problems;
	}

	/** Level of a full-scale sine in level k (guards dropped), in dB; the
	 * normalisation is undone by building next to an equally loud reference. */
	private static double gainAt(float rate, int k, double hz, int n) throws Exception {
		final float[] x = new float[n];
		// whole cycles, so the loop seam doesn't add a click
		final double f = Math.round(hz * n / rate) * rate / (double) n;
		for (int i = 0; i < n; i++) x[i] = (float) Math.sin(2 * Math.PI * f * i / rate);
		final Sample s = SampleBuilder.build("tone", new WavReader.Decoded(x, (int) rate, -1, false), rate);
		final float[] l = s.level[k];
		double sum = 0;
		final int from = Sample.GUARD_BEFORE, len = s.length[k];
		for (int i = from; i < from + len; i++) sum += l[i] * l[i];
		final double rms = Math.sqrt(sum / len);
		return 20 * Math.log10(Math.max(rms / Math.sqrt(.5), 1e-12));
	}

	private static int library(float rate, List<String> files) throws Exception {
		int problems = 0;
		SampleLibrary.init(rate);
		final CountDownLatch done = new CountDownLatch(2);
		final List<String> notices = new ArrayList<>();
		SampleLibrary.setListener(new SampleLibrary.Listener() {
			@Override public void sampleChanged(int osc, Sample s) {
				System.out.println("  OSC " + osc + " now plays " + s);
				done.countDown();
			}
			@Override public void notice(String text) {
				System.out.println("  notice: " + text);
				synchronized (notices) { notices.add(text); }
			}
		});
		SampleLibrary.select(1, SampleLibrary.BUNDLED[2]);
		SampleLibrary.select(2, "No Such File.wav"); // fallback: already current, so no change event
		done.countDown();
		if (!done.await(10, TimeUnit.SECONDS)) {
			System.out.println("  PROBLEM: loader didn't finish");
			problems++;
		}
		Thread.sleep(200);
		if (SampleLibrary.current(1) == null || !SampleLibrary.current(1).name.equals(SampleLibrary.BUNDLED[2])) {
			System.out.println("  PROBLEM: OSC 1 has " + SampleLibrary.current(1));
			problems++;
		}
		if (SampleLibrary.current(2) != SampleLibrary.fallback()) {
			System.out.println("  PROBLEM: OSC 2 has " + SampleLibrary.current(2));
			problems++;
		}
		synchronized (notices) {
			if (notices.isEmpty()) {
				System.out.println("  PROBLEM: no notice for the missing file");
				problems++;
			}
		}
		System.out.println("  " + SampleLibrary.list().size() + " samples to pick (" + SampleLibrary.DIR + ")");
		return problems;
	}
}
