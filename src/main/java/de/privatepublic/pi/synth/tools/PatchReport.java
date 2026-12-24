package de.privatepublic.pi.synth.tools;

import de.privatepublic.pi.synth.sample.SampleLibrary;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import org.json.JSONArray;
import org.json.JSONObject;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PatchTags;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * Offline patch report for the factory bank tooling (tools/patches.py):
 * renders every patch of a patch list through the real engine with a fixed
 * phrase and measures what the bank's gate checks (tools/patches.py check).
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.PatchReport [--wav DIR] [--name NAME]... IN.json OUT.json
 * </pre>
 *
 * Phrase (6 voices, velocity 100, mod wheel at 0): a rising line of seven
 * notes, a low C held, a six-note chord held 2.6 s, a fast high run, then
 * the release tail until silence (at most 15 s). Per patch it reports the
 * engine, wave sets, automatic tags, output peak (before the soft clip),
 * RMS of the whole phrase and of the chord, the short-term loudness (the
	 * loudest 400 ms of the phrase, RMS: what a player hears when switching
	 * patches, fair to plucks, whose phrase RMS counts the decays), tail length, render load (render
 * time / audio time, phrase only, JIT warm) and which mod wheel, velocity
 * and pressure routings differ from the defaults, plus the patch's list
 * index and its {@code id} field if it has one (that also names the WAV,
 * since names aren't unique). Run it on the Pi for
 * meaningful load figures.
 */
public final class PatchReport {

	private static final int[][] LINE = { {40}, {45}, {52}, {57}, {64}, {69}, {76} };
	private static final int[] CHORD = { 48, 55, 60, 64, 67, 72 };
	private static final int[] HIGH = { 84, 88, 91, 96 };
	private static final double TAIL_MAX_S = 15, SILENCE_DB = -60, SHORT_TERM_MS = 400;

	/** Mean square of the loudest window of {@code win} consecutive buffers. */
	private static double shortTermMax(List<Double> bufSq, int n, int win) {
		double sum = 0, max = 0;
		for (int i = 0; i < bufSq.size(); i++) {
			sum += bufSq.get(i);
			if (i >= win) sum -= bufSq.get(i - win);
			if (i >= win - 1) max = Math.max(max, sum / ((double) win * n)); // full windows only
		}
		return max;
	}

	/** --perform: the phrase also plays the controllers (wheel and pressure
	 * ramps, varied velocity), so their matrix routings are heard in renders
	 * (format migrations' before / after null tests); the gate's renders keep
	 * them still. */
	private static boolean perform = false;
	/** --velocity N: how hard the phrase is played */
	private static int velocity = 100;

	public static void main(String[] args) throws Exception {
		File wavDir = null;
		boolean inits = false;
		final List<String> names = new ArrayList<>();
		final List<String> files = new ArrayList<>();
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--wav")) wavDir = new File(args[++i]);
			else if (args[i].equals("--inits")) inits = true;
			else if (args[i].equals("--perform")) perform = true;
			else if (args[i].equals("--velocity")) velocity = Integer.parseInt(args[++i]);
			else if (args[i].equals("--name")) names.add(args[++i]);
			else files.add(args[i]);
		}
		if (files.size() != (inits ? 1 : 2)) {
			System.err.println("usage: PatchReport [--wav DIR] [--perform] [--velocity N] [--name NAME]... IN.json OUT.json\n"
				+ "       PatchReport --inits [--wav DIR] [--name NAME]... OUT.json   (every engine × style of the Init picker,\n"
				+ "       from the factory bank the synth would read: bundled, or ~/synthpi's override)");
			System.exit(2);
		}
		if (wavDir != null) wavDir.mkdirs();
		final JSONArray in = inits ? initSounds()
			: new JSONArray(new String(Files.readAllBytes(new File(files.get(0)).toPath()), StandardCharsets.UTF_8));
		final String outFile = files.get(files.size() - 1);
		P.POLYPHONY = 6; // the Pi's setting
		WaveTables.init(); // as SynthPiAudioClient does at startup
		SampleLibrary.setSynchronous(true); // a render hears its samples from the start
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		LFO.init();
		final JSONArray out = new JSONArray();
		boolean warm = false;
		for (int i = 0; i < in.length(); i++) {
			final JSONObject patch = in.getJSONObject(i);
			final String name = patch.optString("name", "?");
			if (!names.isEmpty() && !names.contains(name)) continue;
			if (!warm) { // JIT: render once before measuring anything
				render(patch, null);
				render(patch, null);
				warm = true;
			}
			// a candidate id (tools/patches.py audition) names the file; names aren't unique
			final String id = patch.optString("id", "");
			final File wav = wavDir == null ? null : new File(wavDir,
				id.isEmpty() ? String.format(Locale.ROOT, "%03d-%s.wav", i, slug(name)) : slug(id) + ".wav");
			final JSONObject r = render(patch, wav);
			r.put("index", i);
			if (!id.isEmpty()) r.put("id", id);
			out.put(r);
			System.err.printf(Locale.ROOT, "%-24s %-9s rms %6.1f dB  peak %5.2f  tail %4.1f s  load %5.1f %%%n",
				name, r.getString("engine"), r.getDouble("rmsDb"), r.getDouble("peak"), r.getDouble("tailS"), r.getDouble("loadPct"));
		}
		Files.write(new File(outFile).toPath(), out.toString(1).getBytes(StandardCharsets.UTF_8));
		System.exit(0);
	}

	/** The Init picker's sounds as patches: each engine Plain, then with each
	 * style template there is (PresetHandler.initSound). */
	private static JSONArray initSounds() {
		final JSONArray in = new JSONArray();
		for (int e = 0; e < P.OscillatorMode.values().length; e++) {
			if (!P.OscillatorMode.values()[e].sounds()) continue; // Off has no Init
			for (int st = -1; st < PresetHandler.STYLE_COUNT; st++) {
				final int slot = st < 0 ? -1 : PresetHandler.STYLE_SLOT + st;
				final PresetHandler.InitSound s = PresetHandler.initSound(e, slot);
				if (st >= 0 && s.name.startsWith("Init ")) continue; // no template in that slot: Plain again
				final JSONObject p = new JSONObject();
				p.put("name", s.name);
				p.put("version", PresetHandler.CURRENT_PATCH_VERSION);
				p.put("tags", new JSONArray(Arrays.asList(s.tags)));
				final JSONArray params = new JSONArray();
				for (int i = 0; i < s.values.length; i++) {
					params.put(new JSONObject().put("index", i).put("val", s.values[i]));
				}
				p.put("params", params);
				in.put(p);
			}
		}
		return in;
	}

	private static JSONObject render(JSONObject patch, File wav) throws IOException {
		final float[] v = PresetHandler.valuesOf(patch);
		PresetHandler.applySamples(PresetHandler.samplesOf(patch)); // loaded at once (synchronous)
		P.setToDefaults();
		de.privatepublic.pi.synth.util.Seeds.reset(0x5EEDL); // same noise, drift and shimmer every run
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v); // as a live patch load: applied by the next interpolate()
		final int n = P.SAMPLE_BUFFER_SIZE;
		final FloatBuffer L = FloatBuffer.allocate(n), R = FloatBuffer.allocate(n);
		final List<FloatBuffer> bufs = List.of(L, R);
		P.CHANNEL_PRESSURE = P.CHANNEL_PRESSURE_TARGET = 0;
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, n); }

		// events: ms, note, on
		final List<int[]> ev = new ArrayList<>();
		int t = 0;
		for (int[] note : LINE) { ev.add(new int[] { t, note[0], 1 }); ev.add(new int[] { t + 330, note[0], 0 }); t += 330; }
		t += 300; ev.add(new int[] { t, 36, 1 }); ev.add(new int[] { t + 1400, 36, 0 }); t += 1600;
		final int chordStart = t, chordEnd = t + 2600;
		for (int note : CHORD) { ev.add(new int[] { t, note, 1 }); ev.add(new int[] { t + 2600, note, 0 }); }
		t += 4100;
		for (int note : HIGH) { ev.add(new int[] { t, note, 1 }); ev.add(new int[] { t + 250, note, 0 }); t += 250; }
		final int phraseEnd = t;
		ev.sort(Comparator.comparingInt(x -> x[0]));

		final double bufMs = n * 1000.0 / P.SAMPLE_RATE_HZ;
		final DataOutputStream pcm = wav == null ? null : new DataOutputStream(new BufferedOutputStream(new FileOutputStream(wav)));
		if (pcm != null) writeWavHeader(pcm, 0); // sizes patched below
		long frames = 0, renderNs = 0;
		double peak = 0, sq = 0, chordSq = 0; long cnt = 0, chordCnt = 0, over = 0;
		final List<Double> bufSq = new ArrayList<>(); // per buffer of the phrase, for the short-term loudness
		final double silence = Math.pow(10, SILENCE_DB / 20);
		double quietMs = 0, tailMs = 0;
		int k = 0;
		for (double ms = 0; ; ms += bufMs) {
			if (ms >= phraseEnd) {
				tailMs = ms - phraseEnd;
				if (quietMs >= 500 || tailMs >= TAIL_MAX_S * 1000) break;
			}
			while (k < ev.size() && ev.get(k)[0] <= ms) {
				final int[] e = ev.get(k++);
				final int vel = perform ? 30 + (k * 37) % 97 : velocity;
				s.onMidiNoteMessage(null, e[2] == 1 ? ShortMessage.NOTE_ON : ShortMessage.NOTE_OFF, e[1], e[2] == 1 ? vel : 0, 0);
			}
			if (perform) {
				// the wheel up and down twice over the phrase, pressure once
				final double x = Math.min(1, ms / phraseEnd);
				P.set(P.MOD_WHEEL, (float) Math.round(127 * (0.5 - 0.5 * Math.cos(4 * Math.PI * x))) / 127f);
				P.CHANNEL_PRESSURE_TARGET = (float) Math.sin(Math.PI * x);
			}
			L.rewind(); R.rewind();
			final long t0 = System.nanoTime();
			P.interpolate();
			s.process(bufs, n);
			if (ms < phraseEnd) renderNs += System.nanoTime() - t0;
			double bufPeak = 0, bufSum = 0;
			for (int i = 0; i < n; i++) {
				final double l = L.get(i), r = R.get(i);
				final double a = Math.max(Math.abs(l), Math.abs(r));
				bufPeak = Math.max(bufPeak, a);
				if (a > 1) over++;
				if (ms < phraseEnd) {
					sq += (l * l + r * r) / 2; cnt++; bufSum += (l * l + r * r) / 2;
					if (ms >= chordStart && ms < chordEnd) { chordSq += (l * l + r * r) / 2; chordCnt++; }
				}
				if (pcm != null) { writeSample(pcm, l); writeSample(pcm, r); }
			}
			if (ms < phraseEnd) bufSq.add(bufSum);
			peak = Math.max(peak, AnalogSynth.STAGE_PEAK[AnalogSynth.STAGE_PEAK.length - 1]);
			Arrays.fill(AnalogSynth.STAGE_PEAK, 0);
			peak = Math.max(peak, bufPeak);
			quietMs = ms >= phraseEnd && bufPeak < silence ? quietMs + bufMs : 0;
			frames += n;
		}
		if (pcm != null) { pcm.close(); patchWavSizes(wav, frames); }

		final JSONObject r = new JSONObject();
		r.put("name", patch.optString("name", "?"));
		if (patch.has("slot")) r.put("slot", patch.getInt("slot"));
		r.put("tags", new JSONArray(Arrays.asList(PatchTags.of(patch)))); // old category -> Type tag, as loaded
		final String[] auto = PresetHandler.autoTagsOf(patch);
		r.put("auto", new JSONArray(Arrays.asList(auto)));
		final P.OscillatorMode m1 = P.selectedOscillatorMode(v[P.OSC_MODE]), m2 = P.selectedOscillatorMode(v[P.OSC2_MODE]);
		r.put("engine", m1 == m2 ? m1.label() : m1.label() + "+" + m2.label());
		final List<String> sets = new ArrayList<>();
		if (m1 == P.OscillatorMode.WAVETABLE) sets.add(WaveTables.WAVE_SET_NAMES[WaveTables.setIndex(v[P.OSC1_WAVE_SET])]);
		if (m2 == P.OscillatorMode.WAVETABLE) sets.add(WaveTables.WAVE_SET_NAMES[WaveTables.setIndex(v[P.OSC2_WAVE_SET])]);
		if (!sets.isEmpty()) r.put("wavesets", String.join("/", sets));
		r.put("peak", round(peak, 3));
		r.put("clippedSamples", over);
		r.put("rmsDb", round(db(sq / Math.max(1, cnt)), 1));
		r.put("chordRmsDb", round(db(chordSq / Math.max(1, chordCnt)), 1));
		r.put("loudDb", round(db(shortTermMax(bufSq, n, Math.max(1, (int) Math.round(SHORT_TERM_MS / bufMs)))), 1));
		r.put("tailS", round((tailMs - quietMs) / 1000, 1));
		r.put("tailCapped", tailMs >= TAIL_MAX_S * 1000);
		r.put("loadPct", round(100.0 * renderNs / (phraseEnd * 1e6), 1));
		r.put("wheel", routes(v, ModMatrix.S_WHEEL));
		r.put("pressure", routes(v, ModMatrix.S_PRESS));
		final JSONArray vel = routes(v, ModMatrix.S_VEL);
		for (int ix : new int[] { P.AMP_ENV_VELOCITY_SENS, P.FILTER1_ENV_VELOCITY_SENS, P.FILTER2_ENV_VELOCITY_SENS }) {
			if (v[ix] > 0.02f) vel.put(P.OSC_PATH[ix]);
		}
		r.put("velocity", vel);
		return r;
	}

	/** The targets one source moves (the slots with it as source or via, a depth off the centre). */
	private static JSONArray routes(float[] v, int source) {
		final JSONArray a = new JSONArray();
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			final int src = ModMatrix.code(v[ModMatrix.param(s, ModMatrix.F_SOURCE)]);
			final int tgt = ModMatrix.code(v[ModMatrix.param(s, ModMatrix.F_TARGET)]);
			final int via = ModMatrix.code(v[ModMatrix.param(s, ModMatrix.F_VIA)]);
			if (tgt != ModMatrix.T_NONE && src != ModMatrix.S_NONE && (src == source || via == source)
					&& Math.abs(v[ModMatrix.param(s, ModMatrix.F_DEPTH)] - .5f) > 0.01f) {
				a.put(ModMatrix.targetName(tgt));
			}
		}
		return a;
	}

	private static double db(double meanSquare) {
		return meanSquare <= 0 ? -120 : 10 * Math.log10(meanSquare);
	}

	private static double round(double x, int digits) {
		final double f = Math.pow(10, digits);
		return Math.round(x * f) / f;
	}

	private static String slug(String name) {
		return name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
	}

	// ---- 16-bit stereo WAV ------------------------------------------------

	private static void writeSample(DataOutputStream o, double x) throws IOException {
		final int s = (int) Math.round(Math.max(-1, Math.min(1, x)) * 32767);
		o.write(s & 0xff);
		o.write((s >> 8) & 0xff);
	}

	private static void writeWavHeader(DataOutputStream o, long frames) throws IOException {
		final int rate = (int) P.SAMPLE_RATE_HZ;
		o.writeBytes("RIFF"); le32(o, 36 + frames * 4); o.writeBytes("WAVE");
		o.writeBytes("fmt "); le32(o, 16); le16(o, 1); le16(o, 2); le32(o, rate); le32(o, rate * 4L); le16(o, 4); le16(o, 16);
		o.writeBytes("data"); le32(o, frames * 4);
	}

	private static void patchWavSizes(File wav, long frames) throws IOException {
		try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(wav, "rw")) {
			f.seek(4); f.write(le32(36 + frames * 4));
			f.seek(40); f.write(le32(frames * 4));
		}
	}

	private static byte[] le32(long v) {
		return new byte[] { (byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24) };
	}

	private static void le32(DataOutputStream o, long v) throws IOException { o.write(le32(v)); }

	private static void le16(DataOutputStream o, int v) throws IOException { o.write(v & 0xff); o.write((v >> 8) & 0xff); }
}
