package de.privatepublic.pi.synth.tools;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.SplittableRandom;

import org.json.JSONArray;
import org.json.JSONObject;

import de.privatepublic.pi.synth.sample.SampleBuilder;

/**
 * Builds the Granular engine's bundled samples from a recipe
 * (tools/samples.json): each source is fetched (cached in
 * target/sample-cache) or read from a local "file", cut from its onset
 * (+ "skip" s) to at most "seconds" or where it falls below "tailDb" under
 * its peak, taken from one channel ("L", "R") or both ("mix"), retuned down
 * by "cents" (a source that is sharp of its note), resampled to 48 kHz
 * (windowed sinc, SampleBuilder.resample), DC removed, faded in over 3 ms
 * and out over up to 200 ms ("fadeOut" s: shorter for a loop), its peak at
 * -1 dBFS ("peakDb": another level, for a sample patches were voiced with
 * before it was bundled), written as 16-bit mono
 * (TPDF dither) with "root" (MIDI note) in a smpl chunk. Then SOURCES.md
 * beside them: what each is, where it is from, its licence, what was done.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.SampleBuild tools/samples.json [--out DIR] [--only NAME] [--compare DIR] [--sources]
 * </pre>
 * --only builds one sample and leaves SOURCES.md; --sources writes that alone.
 * --compare DIR: for every one-channel sample, its L, R and mix versions
 * there too, to choose by ear.
 */
public final class SampleBuild {

	private static final int RATE = 48000;

	public static void main(String[] args) throws Exception {
		String recipePath = null, only = null;
		File out = new File("src/main/resources/audio/samples"), compare = null;
		boolean sourcesOnly = false;
		for (int i = 0; i < args.length; i++) {
			switch (args[i]) {
			case "--out": out = new File(args[++i]); break;
			case "--only": only = args[++i]; break;
			case "--sources": sourcesOnly = true; break;
			case "--compare": compare = new File(args[++i]); break;
			default: recipePath = args[i];
			}
		}
		if (recipePath == null) {
			System.err.println("usage: SampleBuild RECIPE.json [--out DIR] [--only NAME] [--compare DIR] [--sources]");
			System.exit(2);
		}
		final JSONObject recipe = new JSONObject(new String(Files.readAllBytes(new File(recipePath).toPath()), StandardCharsets.UTF_8));
		final JSONArray samples = recipe.getJSONArray("samples");
		if (sourcesOnly) {
			writeSources(recipe, new File(out, "SOURCES.md"));
			return;
		}
		final File cache = new File("target/sample-cache");
		cache.mkdirs();
		out.mkdirs();
		if (compare != null) compare.mkdirs();
		long total = 0;
		for (int i = 0; i < samples.length(); i++) {
			final JSONObject s = samples.getJSONObject(i);
			final String name = s.getString("name");
			if (only != null && !only.equals(name)) continue;
			final Source src = decode(fetch(s, cache));
			final String channel = s.optString("channel", "mix");
			final File dst = new File(out, name);
			final Result r = process(src, channel, s);
			write(dst, r.data, s.isNull("root") ? -1 : s.getInt("root"));
			total += dst.length();
			System.out.printf(Locale.ROOT, "%-22s %5.1f s  from %5.1f s at %d Hz, %d ch, onset %.3f s%s%s  %4d KB%n",
					name, r.data.length / (double) RATE, src.ch[0].length / (double) src.rate, src.rate, src.ch.length, r.onset,
					s.optDouble("cents", 0) != 0 ? String.format(Locale.ROOT, ", retuned %+.0f ¢", -s.getDouble("cents")) : "",
					src.ch.length > 1 && !channel.equals("mix") ? ", channel " + channel : "", dst.length() / 1024);
			if (compare != null && src.ch.length > 1 && !channel.equals("mix")) {
				for (String c : new String[] { "L", "R", "mix" }) {
					final String base = name.substring(0, name.length() - 4);
					write(new File(compare, base + " - " + c + ".wav"), process(src, c, s).data, s.isNull("root") ? -1 : s.getInt("root"));
				}
			}
		}
		System.out.printf(Locale.ROOT, "%d KB in all%n", total / 1024);
		if (only == null) writeSources(recipe, new File(out, "SOURCES.md"));
	}

	// ---- fetch and decode

	private static File fetch(JSONObject s, File cache) throws Exception {
		if (s.has("file")) {
			final File f = new File(s.getString("file"));
			if (!f.getName().toLowerCase(Locale.ROOT).endsWith(".flac")) return f;
			// FLAC: through macOS's afconvert into the cache
			final File wav = new File(cache, f.getName() + ".wav");
			if (!wav.exists()) {
				final Process p = new ProcessBuilder("afconvert", "-f", "WAVE", "-d", "LEI24", f.getPath(), wav.getPath()).inheritIO().start();
				if (p.waitFor() != 0) throw new IOException("afconvert failed on " + f);
			}
			return wav;
		}
		final String url = s.getString("url");
		final File f = new File(cache, Integer.toHexString(url.hashCode()) + "-" + s.getString("name"));
		if (!f.exists()) {
			final HttpResponse<byte[]> r = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).build()
					.send(HttpRequest.newBuilder(URI.create(url)).build(), HttpResponse.BodyHandlers.ofByteArray());
			if (r.statusCode() != 200) throw new IOException(url + ": HTTP " + r.statusCode());
			Files.write(f.toPath(), r.body());
		}
		return f;
	}

	private record Source(float[][] ch, int rate) {}

	private static int u16(byte[] b, int p) { return (b[p] & 255) | ((b[p + 1] & 255) << 8); }
	private static int s32(byte[] b, int p) { return (b[p] & 255) | ((b[p + 1] & 255) << 8) | ((b[p + 2] & 255) << 16) | (b[p + 3] << 24); }

	/** Every channel of a PCM 16 / 24 / 32 or float 32 WAV. */
	private static Source decode(File f) throws IOException {
		final byte[] b = Files.readAllBytes(f.toPath());
		int i = 12, format = 0, ch = 0, rate = 0, bits = 0;
		while (i < b.length - 8) {
			final String id = new String(b, i, 4, StandardCharsets.ISO_8859_1);
			final long z = s32(b, i + 4) & 0xFFFFFFFFL;
			if (id.equals("fmt ")) {
				format = u16(b, i + 8);
				ch = u16(b, i + 10);
				rate = s32(b, i + 12);
				bits = u16(b, i + 22);
				if (format == 0xFFFE) format = u16(b, i + 32);
			}
			else if (id.equals("data")) {
				final int bp = bits / 8, n = (int) (Math.min(z, b.length - i - 8) / (bp * ch));
				final float[][] x = new float[ch][n];
				for (int k = 0; k < n; k++) {
					for (int c = 0; c < ch; c++) {
						final int p = i + 8 + (k * ch + c) * bp;
						x[c][k] = format == 3 ? Float.intBitsToFloat(s32(b, p))
								: bp == 2 ? (short) u16(b, p) / 32768f
								: bp == 3 ? ((b[p] & 255) | ((b[p + 1] & 255) << 8) | (b[p + 2] << 16)) / 8388608f
								: s32(b, p) / 2147483648f;
					}
				}
				return new Source(x, rate);
			}
			i += 8 + z + (z & 1);
		}
		throw new IOException(f + ": no audio");
	}

	// ---- processing

	private record Result(float[] data, double onset) {}

	private static Result process(Source src, String channel, JSONObject s) {
		final float[][] c = src.ch;
		final int n = c[0].length;
		final float[] x = new float[n];
		for (int i = 0; i < n; i++) {
			x[i] = channel.equals("L") || c.length == 1 ? c[0][i] : channel.equals("R") ? c[1][i] : (c[0][i] + c[1][i]) * .5f;
		}
		// onset and end from a 5 ms envelope: the first window within 40 dB of
		// the peak (5 ms before it), the last within tailDb
		final int w = Math.max(1, src.rate / 200), nw = n / w;
		final double[] env = new double[nw];
		double peak = 0;
		for (int k = 0; k < nw; k++) {
			double sum = 0;
			for (int i = k * w; i < (k + 1) * w; i++) sum += x[i] * x[i];
			env[k] = Math.sqrt(sum / w);
			peak = Math.max(peak, env[k]);
		}
		int on = 0;
		while (on < nw - 1 && env[on] < peak * 0.01) on++;
		final double tail = peak * Math.pow(10, s.optDouble("tailDb", -60) / 20);
		int last = nw - 1;
		while (last > on && env[last] < tail) last--;
		final int start = Math.max(0, (on - 1) * w) + (int) (s.optDouble("skip", 0) * src.rate);
		final int end = Math.min(Math.min(n, (last + 10) * w), start + (int) (s.getDouble("seconds") * src.rate));
		float[] y = java.util.Arrays.copyOfRange(x, start, Math.max(end, start + 1));
		// retune (a source sharp by c cents plays c cents lower) and resample
		final double from = src.rate * Math.pow(2, -s.optDouble("cents", 0) / 1200);
		y = SampleBuilder.resample(y, from, RATE);
		double mean = 0;
		for (float v : y) mean += v;
		mean /= y.length;
		float pk = 0;
		for (int i = 0; i < y.length; i++) {
			y[i] -= mean;
			pk = Math.max(pk, Math.abs(y[i]));
		}
		final float g = pk > 0 ? (float) (Math.pow(10, s.optDouble("peakDb", -1) / 20) / pk) : 1;
		final int fadeIn = Math.min(y.length / 4, RATE * 3 / 1000), fadeOut = Math.min(y.length / 4, (int) (RATE * s.optDouble("fadeOut", .2)));
		for (int i = 0; i < y.length; i++) {
			double f = 1;
			if (i < fadeIn) f = .5 - .5 * Math.cos(Math.PI * i / fadeIn);
			final int fromEnd = y.length - 1 - i;
			if (fromEnd < fadeOut) f *= .5 - .5 * Math.cos(Math.PI * fromEnd / fadeOut);
			y[i] = (float) (y[i] * g * f);
		}
		return new Result(y, start / (double) src.rate);
	}

	// ---- output

	private static void write(File f, float[] y, int root) throws IOException {
		final SplittableRandom rnd = new SplittableRandom(f.getName().hashCode()); // the same bytes on every build
		final ByteArrayOutputStream pcm = new ByteArrayOutputStream(y.length * 2);
		for (float v : y) {
			final double d = v * 32767.0 + (rnd.nextDouble() - rnd.nextDouble()); // TPDF dither, ±1 LSB
			final int q = (int) Math.max(-32768, Math.min(32767, Math.round(d)));
			pcm.write(q & 255);
			pcm.write((q >> 8) & 255);
		}
		final byte[] data = pcm.toByteArray();
		try (OutputStream o = new FileOutputStream(f)) {
			final int smpl = root >= 0 ? 8 + 36 : 0;
			o.write("RIFF".getBytes(StandardCharsets.US_ASCII));
			le(o, 4 + 24 + smpl + 8 + data.length);
			o.write("WAVEfmt ".getBytes(StandardCharsets.US_ASCII));
			le(o, 16); le2(o, 1); le2(o, 1); le(o, RATE); le(o, RATE * 2); le2(o, 2); le2(o, 16);
			if (root >= 0) {
				o.write("smpl".getBytes(StandardCharsets.US_ASCII));
				le(o, 36); le(o, 0); le(o, 0); le(o, 1000000000 / RATE); le(o, root);
				for (int i = 0; i < 5; i++) le(o, 0);
			}
			o.write("data".getBytes(StandardCharsets.US_ASCII));
			le(o, data.length);
			o.write(data);
		}
	}

	private static void le(OutputStream o, int v) throws IOException {
		for (int i = 0; i < 4; i++) o.write(v >> (8 * i));
	}

	private static void le2(OutputStream o, int v) throws IOException {
		o.write(v & 255);
		o.write((v >> 8) & 255);
	}

	private static final String[] NOTES = { "C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B" };

	private static void writeSources(JSONObject recipe, File f) throws IOException {
		final StringBuilder b = new StringBuilder("# Granular's bundled samples\n\n"
				+ "Built by `tools.SampleBuild` from `tools/samples.json`: cut from the source's onset, one channel or both mixed, "
				+ "retuned where the source was sharp, 48 kHz, peak −1 dBFS unless given, 16-bit mono, the root key in the file.\n\n"
				+ "| Sample | What | Root | Source | Licence | Changed |\n|---|---|---|---|---|---|\n");
		final JSONArray s = recipe.getJSONArray("samples");
		for (int i = 0; i < s.length(); i++) {
			final JSONObject e = s.getJSONObject(i);
			final String root = e.isNull("root") ? "–" : NOTES[e.getInt("root") % 12] + (e.getInt("root") / 12 - 1);
			final String changed = (e.optString("channel", "mix").equals("mix") ? "channels mixed" : e.getString("channel") + " channel")
					+ String.format(Locale.ROOT, ", at most %.1f s", e.getDouble("seconds"))
					+ (e.optDouble("cents", 0) != 0 ? String.format(Locale.ROOT, ", retuned %+.0f ¢", -e.getDouble("cents")) : "")
					+ (e.has("peakDb") ? String.format(Locale.ROOT, ", peak %.1f dBFS", e.getDouble("peakDb")) : "");
			final String origin = e.has("url") ? "[" + e.getString("origin") + "](" + e.getString("url") + ")" : e.getString("origin");
			b.append("| ").append(e.getString("name")).append(" | ").append(e.optString("about", "")).append(" | ").append(root)
					.append(" | ").append(origin).append(" | ")
					.append(e.getString("license")).append(" | ").append(changed).append(" |\n");
		}
		final JSONArray g = recipe.optJSONArray("generated");
		for (int i = 0; g != null && i < g.length(); i++) {
			final JSONObject e = g.getJSONObject(i);
			b.append("| ").append(e.getString("name")).append(" | ").append(e.optString("about", "")).append(" | C3 / – | ")
					.append(e.getString("origin")).append(" | ").append(e.getString("license")).append(" | – |\n");
		}
		b.append("\nCC0 sources need no credit; Versilian Studios' libraries are credited here with thanks: "
				+ "https://github.com/sgossner/VCSL, https://github.com/sgossner/VSCO-2-CE.\n");
		Files.write(f.toPath(), b.toString().getBytes(StandardCharsets.UTF_8));
	}
}
