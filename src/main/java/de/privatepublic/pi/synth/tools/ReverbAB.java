package de.privatepublic.pi.synth.tools;

import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import javax.sound.midi.ShortMessage;

import org.json.JSONArray;
import org.json.JSONObject;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.fx.Freeverb;
import de.privatepublic.pi.synth.modules.fx.PlateReverb;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;

/**
 * Prototype A/B of the reverbs: {@link Freeverb} against {@link PlateReverb}
 * (Elements' and Clouds' room lengths), on the same dry sources, with the same
 * Amount, Size, Damp and Width. Writes WAVs, measures the tails (RT60 from
 * the Schroeder curve, wet level) and times each reverb.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.ReverbAB [--wav DIR] [--patch NAME]...
 *      [--amount v] [--size v] [--damp v] [--width v] [--bench SECONDS]
 * </pre>
 * Sources: single clicks (the bare impulse response, where ringing shows),
 * a snare-like noise burst, and each named factory patch played with its
 * own reverb off. Run with {@code --wav} omitted and {@code --bench} on the Pi.
 */
public final class ReverbAB {

	private static final float RATE = 48000;

	public static void main(String[] args) throws Exception {
		File wavDir = null;
		final List<String> patches = new ArrayList<>();
		float amount = .6f, size = .6f, damp = .55f, width = 1f;
		double benchS = 0;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
				case "--wav": wavDir = new File(args[++i]); break;
				case "--patch": patches.add(args[++i]); break;
				case "--amount": amount = Float.parseFloat(args[++i]); break;
				case "--size": size = Float.parseFloat(args[++i]); break;
				case "--damp": damp = Float.parseFloat(args[++i]); break;
				case "--width": width = Float.parseFloat(args[++i]); break;
				case "--bench": benchS = Double.parseDouble(args[++i]); break;
				default: System.err.println("unknown option " + args[i]); System.exit(2);
			}
		}
		P.SAMPLE_RATE_HZ = RATE;
		P.MILLIS_PER_SAMPLE_FRAME = 1000f / RATE;
		P.setToDefaults();
		final int n = P.SAMPLE_BUFFER_SIZE;

		// tail measurements, wet only, at a few sizes
		System.out.println("wet-only tail (white noise burst 0.3 s), damp " + damp);
		System.out.println("size   reverb          RT60 s  target s   wet rms dB");
		for (float s : new float[] { 0f, .25f, .5f, .75f, 1f }) {
			final float[][] src = noiseBurst(0.3, 14);
			for (String v : VARIANTS) {
				final float[][] out = run(v, src, n, 1f, s, damp, 1f, true);
				System.out.printf(Locale.ROOT, "%.2f   %-14s %6.2f   %6.2f    %7.1f%n",
					s, v, rt60(out), Freeverb.decaySeconds(s), db(energy(out) / out[0].length));
			}
		}

		if (wavDir != null) {
			wavDir.mkdirs();
			final List<String> names = new ArrayList<>();
			final List<float[][]> srcs = new ArrayList<>();
			names.add("clicks"); srcs.add(clicks());
			names.add("snare"); srcs.add(snares());
			if (!patches.isEmpty()) {
				WaveTables.init();
				LFO.init();
				P.POLYPHONY = 6;
				final JSONArray bank = factoryBank();
				for (String name : patches) {
					JSONObject p = null;
					for (int i = 0; i < bank.length(); i++) {
						if (bank.getJSONObject(i).optString("name").equals(name)) p = bank.getJSONObject(i);
					}
					if (p == null) { System.err.println("no factory patch " + name); continue; }
					names.add(slug(name)); srcs.add(renderDry(p, n));
				}
			}
			for (int k = 0; k < names.size(); k++) {
				final float[][] src = srcs.get(k);
				writeWav(new File(wavDir, names.get(k) + "-0-dry.wav"), src);
				int vi = 1;
				for (String v : VARIANTS) {
					writeWav(new File(wavDir, names.get(k) + "-" + vi++ + "-" + v + ".wav"),
						run(v, src, n, amount, size, damp, width, false));
				}
			}
			System.out.println("WAVs in " + wavDir + " (amount " + amount + ", size " + size + ", damp " + damp + ", width " + width + ")");
		}

		if (benchS > 0) bench(n, benchS);
		System.exit(0);
	}

	private static final String[] VARIANTS = { "freeverb", "plate-elements", "plate-clouds" };

	private static IProc make(String v, int n) {
		switch (v) {
			case "freeverb": {
				final Freeverb f = new Freeverb(RATE, n);
				return new IProc() {
					public void process(int len, float[][] b) { f.process(len, b); }
					public void settings(boolean wetOnly) {
						f.updateSettings();
						if (wetOnly) { f.setDry(0); f.setWet(1); }
					}
				};
			}
			default: {
				final PlateReverb p = new PlateReverb(RATE, n, v.equals("plate-clouds") ? PlateReverb.ROOM_CLOUDS : 1f);
				return new IProc() {
					public void process(int len, float[][] b) { p.process(len, b); }
					public void settings(boolean wetOnly) {
						p.updateSettings();
						if (wetOnly) { p.setDry(0); p.setWet(1, 1); }
					}
				};
			}
		}
	}

	private interface IProc {
		void process(int len, float[][] b);
		void settings(boolean wetOnly);
	}

	private static float[][] run(String v, float[][] src, int n, float amount, float size, float damp, float width, boolean wetOnly) {
		setNow(P.REVERB_ONE_KNOB, amount);
		setNow(P.REVERB_SIZE, size);
		setNow(P.REVERB_DAMP, damp);
		setNow(P.REVERB_WIDTH, width);
		setNow(P.REVERB_PREDELAY, 0);
		final IProc r = make(v, n);
		r.settings(wetOnly);
		final int len = src[0].length;
		final float[][] out = { new float[len], new float[len] };
		final float[][] b = { new float[n], new float[n] };
		for (int o = 0; o + n <= len; o += n) {
			System.arraycopy(src[0], o, b[0], 0, n);
			System.arraycopy(src[1], o, b[1], 0, n);
			r.process(n, b);
			System.arraycopy(b[0], 0, out[0], o, n);
			System.arraycopy(b[1], 0, out[1], o, n);
		}
		return out;
	}

	/** Reverb parameters ramp (SET_INTERPOLATED): set and run the ramp out. */
	private static void setNow(int index, float v) {
		P.set(index, v);
		for (int i = 0; i < 64; i++) P.interpolate();
	}

	private static void bench(int n, double seconds) {
		final float[][] noise = noiseBurst(1, 1);
		final int buffers = (int) (seconds * RATE / n);
		final double bufNs = n * 1e9 / RATE;
		System.out.printf(Locale.ROOT, "bench: %d-frame buffers, %.0f s of audio each%n", n, seconds);
		for (int round = 0; round < 2; round++) { // round 0 warms the JIT
			for (String v : VARIANTS) {
				setNow(P.REVERB_ONE_KNOB, .6f); setNow(P.REVERB_SIZE, .6f); setNow(P.REVERB_DAMP, .55f);
				setNow(P.REVERB_WIDTH, 1); setNow(P.REVERB_PREDELAY, 0);
				final IProc r = make(v, n);
				r.settings(false);
				final float[][] b = { new float[n], new float[n] };
				long best = Long.MAX_VALUE, total = 0;
				int pos = 0;
				for (int k = 0; k < buffers; k++) {
					System.arraycopy(noise[0], pos, b[0], 0, n);
					System.arraycopy(noise[1], pos, b[1], 0, n);
					pos += n; if (pos + n > noise[0].length) pos = 0;
					final long t0 = System.nanoTime();
					r.process(n, b);
					final long dt = System.nanoTime() - t0;
					total += dt; best = Math.min(best, dt);
				}
				if (round == 1) {
					System.out.printf(Locale.ROOT, "  %-14s mean %6.1f µs/buffer = %5.2f %% of a core   (best %6.1f µs)%n",
						v, total / 1e3 / buffers, 100.0 * total / buffers / bufNs, best / 1e3);
				}
			}
		}
	}

	// --- sources ---

	private static float[][] clicks() {
		final float[][] s = new float[2][(int) (RATE * 12)];
		s[0][(int) (RATE * .2)] = .8f; s[1][(int) (RATE * .2)] = .8f; // centre
		s[0][(int) (RATE * 6.2)] = .8f;                              // left only
		return s;
	}

	private static float[][] snares() {
		final float[][] s = new float[2][(int) (RATE * 10)];
		final Random rnd = new Random(7);
		for (double t0 : new double[] { .2, 1.0, 1.8, 2.2, 2.6 }) {
			final int o = (int) (t0 * RATE);
			for (int i = 0; i < RATE * .25; i++) {
				final double t = i / RATE;
				final double x = (rnd.nextFloat() * 2 - 1) * .5 * Math.exp(-t / .045)
					+ Math.sin(2 * Math.PI * 190 * t) * .4 * Math.exp(-t / .03);
				s[0][o + i] += x; s[1][o + i] += x;
			}
		}
		return s;
	}

	private static float[][] noiseBurst(double burstS, double totalS) {
		final float[][] s = new float[2][(int) (RATE * totalS)];
		final Random rnd = new Random(3);
		for (int i = 0; i < RATE * burstS; i++) {
			s[0][i] = (rnd.nextFloat() * 2 - 1) * .3f;
			s[1][i] = (rnd.nextFloat() * 2 - 1) * .3f;
		}
		return s;
	}

	private static JSONArray factoryBank() throws IOException {
		try (InputStream in = ReverbAB.class.getResourceAsStream("/factory-patches.json")) {
			return new JSONArray(new String(in.readAllBytes(), StandardCharsets.UTF_8));
		}
	}

	/** The patch through the real engine, its reverb Amount at 0 (Freeverb then passes it dry). */
	private static float[][] renderDry(JSONObject patch, int n) {
		final float[] v = PresetHandler.valuesOf(patch);
		v[P.REVERB_ONE_KNOB] = 0;
		P.setToDefaults();
		de.privatepublic.pi.synth.util.Seeds.reset(0x5EEDL);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(n), R = FloatBuffer.allocate(n);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, n); }
		// ms, note, on: four short notes, then a chord held 1.5 s, then silence
		final int[][] ev = {
			{ 0, 60, 1 }, { 180, 60, 0 }, { 400, 67, 1 }, { 580, 67, 0 }, { 800, 72, 1 }, { 980, 72, 0 },
			{ 1200, 64, 1 }, { 1380, 64, 0 },
			{ 2000, 48, 1 }, { 2000, 55, 1 }, { 2000, 64, 1 }, { 2000, 71, 1 },
			{ 3500, 48, 0 }, { 3500, 55, 0 }, { 3500, 64, 0 }, { 3500, 71, 0 } };
		final int total = (int) (RATE * 11) / n * n;
		final float[][] out = new float[2][total];
		int k = 0;
		for (int o = 0; o < total; o += n) {
			final double ms = o * 1000.0 / RATE;
			while (k < ev.length && ev[k][0] <= ms) {
				final int[] e = ev[k++];
				s.onMidiNoteMessage(null, e[2] == 1 ? ShortMessage.NOTE_ON : ShortMessage.NOTE_OFF, e[1], e[2] == 1 ? 100 : 0, 0);
			}
			L.rewind(); R.rewind();
			P.interpolate();
			s.process(bufs, n);
			for (int i = 0; i < n; i++) { out[0][o + i] = L.get(i); out[1][o + i] = R.get(i); }
		}
		return out;
	}

	// --- measurements ---

	private static double energy(float[][] x) {
		double e = 0;
		for (int i = 0; i < x[0].length; i++) e += x[0][i] * x[0][i] + x[1][i] * x[1][i];
		return e / 2;
	}

	private static double db(double meanSquare) {
		return 10 * Math.log10(Math.max(1e-30, meanSquare));
	}

	/** RT60 from the Schroeder backward integral, fitted between −5 and −25 dB (T20 × 3). */
	private static double rt60(float[][] x) {
		final int len = x[0].length;
		final double[] edc = new double[len];
		double acc = 0;
		for (int i = len - 1; i >= 0; i--) {
			acc += x[0][i] * x[0][i] + x[1][i] * x[1][i];
			edc[i] = acc;
		}
		final double top = edc[0];
		int a = -1, b = -1;
		for (int i = 0; i < len; i++) {
			final double d = db(edc[i] / top);
			if (a < 0 && d <= -5) a = i;
			if (b < 0 && d <= -25) { b = i; break; }
		}
		if (a < 0 || b < 0) return Double.NaN;
		return (b - a) / RATE * 3;
	}

	// --- WAV ---

	private static String slug(String name) {
		return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
	}

	private static void writeWav(File f, float[][] x) throws IOException {
		final int frames = x[0].length, rate = (int) RATE;
		try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
			o.writeBytes("RIFF"); le32(o, 36 + frames * 4L); o.writeBytes("WAVE");
			o.writeBytes("fmt "); le32(o, 16); le16(o, 1); le16(o, 2); le32(o, rate); le32(o, rate * 4L); le16(o, 4); le16(o, 16);
			o.writeBytes("data"); le32(o, frames * 4L);
			for (int i = 0; i < frames; i++) {
				le16(o, pcm(x[0][i]));
				le16(o, pcm(x[1][i]));
			}
		}
	}

	private static int pcm(float v) {
		return Math.round(Math.max(-1f, Math.min(1f, v)) * 32767f);
	}

	private static void le32(DataOutputStream o, long v) throws IOException {
		o.write((int) v & 0xff); o.write((int) (v >> 8) & 0xff); o.write((int) (v >> 16) & 0xff); o.write((int) (v >> 24) & 0xff);
	}

	private static void le16(DataOutputStream o, int v) throws IOException {
		o.write(v & 0xff); o.write((v >> 8) & 0xff);
	}
}
