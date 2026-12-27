package de.privatepublic.pi.synth.sample;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The samples the Granular engine plays, and which one each oscillator has.
 * <p>
 * Samples are the WAV files in {@code ~/synthpi/samples/} and those bundled
 * in the jar ({@code /audio/samples/}, {@link #BUNDLED}); a bundled name wins,
 * so factory patches sound the same on every machine. A patch stores the
 * file name only.
 * <p>
 * {@link #select} picks an oscillator's sample. Loading runs on one
 * background thread (or at once, {@link #setSynchronous}, for offline tools
 * and the warm-up); the finished {@link Sample} is published by one volatile
 * write, which the audio thread reads once per buffer ({@link #current}).
 * Until then the oscillator keeps what it had. A missing or unreadable file
 * plays the fallback (the first bundled sample) and says so through the
 * {@link Listener}. Loaded samples are kept, least recently used dropped
 * first above a memory budget (never one in use).
 */
public final class SampleLibrary {

	private SampleLibrary() {}

	/** Longer files are cut there. */
	public static final double MAX_SECONDS = 60;
	/** The samples in the jar, the first is the fallback (src/main/resources/audio/samples/SOURCES.md). */
	public static final String[] BUNDLED = { "Voice.wav", "Piano.wav", "Viola.wav", "Violin Tremolo.wav", "Contrabass.wav",
			"Kalimba.wav", "Nyunga Nyunga.wav", "Dan Tranh.wav", "Dan Tranh Glide.wav", "Sitar.wav", "Vibraphone.wav",
			"Bowed Vibraphone.wav", "Wine Glass.wav", "Didgeridoo.wav", "Lueh.wav", "Kazoo.wav", "Broken Beat.wav",
			"Kitchen.wav", "Coffee Sputter.wav", "Lift Rattle.wav", "Lift Squeak.wav", "Fire.wav", "Wind.wav" };
	public static final File DIR = new File(new File(System.getProperty("user.home"), "synthpi"), "samples");
	/** Loaded samples kept, in floats: ~128 MB, five 60 s samples or many short ones. */
	private static final long BUDGET_FLOATS = 32L << 20;

	/** Told when an oscillator's sample changes and when a file couldn't be played. Not the audio thread. */
	public interface Listener {
		void sampleChanged(int osc, Sample sample);
		void notice(String text);
	}

	/** A sample to pick: its file name, from the jar or the folder, its size on disk. */
	public record Entry(String name, boolean bundled, long bytes) {
		public String label() { return displayName(name); }
	}

	private static volatile Sample current1, current2;
	private static volatile Listener listener;

	private static final String[] wanted = new String[2];
	private static final LinkedHashMap<String, Sample> cache = new LinkedHashMap<>(16, .75f, true);
	private static Sample fallback;
	private static float engineRate;
	private static boolean synchronous;
	private static ExecutorService loader;

	/** The sample of oscillator 1 or 2 now. Audio thread: one volatile read, no locks. */
	public static Sample current(final int osc) {
		return osc == 1 ? current1 : current2;
	}

	public static void setListener(Listener l) {
		listener = l;
	}

	/** Loads samples on the calling thread from now on (offline tools, warm-up). */
	public static synchronized void setSynchronous(boolean sync) {
		synchronous = sync;
	}

	/**
	 * Builds the fallback for this engine rate and gives it to both
	 * oscillators, then loads what they were given before (a sound restored
	 * at startup). Again with another rate: every sample is built anew.
	 */
	public static synchronized void init(final float rate) {
		if (rate == engineRate && fallback != null) return;
		engineRate = rate;
		final String[] before = wanted.clone();
		cache.clear();
		try {
			fallback = loadNow(BUNDLED[0]);
		}
		catch (IOException e) {
			// the jar is broken: a sine, so the engine still has something to read
			log.error("Fallback sample {} unreadable: {}", BUNDLED[0], e.getMessage());
			final float[] sine = new float[4800];
			for (int i = 0; i < sine.length; i++) sine[i] = (float) Math.sin(2 * Math.PI * 100 * i / 4800.0);
			try {
				fallback = SampleBuilder.build(BUNDLED[0], new WavReader.Decoded(sine, 48000, 48, false), rate);
			}
			catch (WavReader.WavException never) {
				throw new IllegalStateException(never);
			}
		}
		cache.put(fallback.name, fallback);
		for (int osc = 1; osc <= 2; osc++) {
			wanted[osc - 1] = fallback.name;
			publish(osc, fallback);
			if (before[osc - 1] != null && !before[osc - 1].equals(fallback.name)) select(osc, before[osc - 1]);
		}
	}

	public static synchronized Sample fallback() {
		return fallback;
	}

	/**
	 * Picks the sample of oscillator 1 or 2 by file name (null or empty: the
	 * fallback). Loaded already: at once; else when the loader has it.
	 */
	public static synchronized void select(final int osc, final String requested) {
		if (fallback == null) {
			// before init (a sound restored at startup): init loads it
			wanted[osc - 1] = requested == null || requested.isEmpty() ? null : requested;
			return;
		}
		final String name = requested == null || requested.isEmpty() ? fallback.name : requested;
		wanted[osc - 1] = name;
		final Sample s = cache.get(name);
		if (s != null) {
			publish(osc, s);
			return;
		}
		if (synchronous) {
			load(name);
			return;
		}
		startLoader();
		loader.execute(() -> load(name));
	}

	/** Starts the loading thread. Before the audio thread (SynthPiAudioClient):
	 * a thread takes on the scheduling of the one that starts it, and that is
	 * realtime on the Pi. */
	public static synchronized void startLoader() {
		if (loader != null) return;
		loader = Executors.newSingleThreadExecutor(r -> {
			final Thread t = new Thread(r, "SampleLoader");
			t.setDaemon(true);
			t.setPriority(Thread.MIN_PRIORITY);
			return t;
		});
		loader.execute(() -> { }); // the thread comes with the first job
	}

	/** The sample name oscillator 1 or 2 asked for last (it may be loading,
	 * or missing and the fallback playing): what a patch stores. */
	public static synchronized String selected(final int osc) {
		final String w = wanted[osc - 1];
		return w != null ? w : BUNDLED[0];
	}

	/** Loads a sample for whoever still wants it; the fallback and a notice if it can't. */
	private static void load(final String name) {
		synchronized (SampleLibrary.class) {
			if (!name.equals(wanted[0]) && !name.equals(wanted[1])) return; // picked past it
			final Sample s = cache.get(name);
			if (s != null) {
				publishWanted(name, s);
				return;
			}
		}
		Sample s;
		String problem = null;
		final long t0 = System.nanoTime();
		try {
			s = loadNow(name);
			log.info("Loaded sample {} in {} ms", s, (System.nanoTime() - t0) / 1000000);
			if (s.truncated) problem = "Sample “" + displayName(name) + "” is cut at " + (int) MAX_SECONDS + " s";
		}
		catch (IOException e) {
			log.warn("Sample {} not played: {}", name, e.getMessage());
			problem = (e instanceof java.io.FileNotFoundException ? "“" + displayName(name) + "” not found"
					: "Can't play “" + displayName(name) + "” (" + e.getMessage() + ")")
					+ ", playing “" + displayName(BUNDLED[0]) + "”";
			s = null;
		}
		synchronized (SampleLibrary.class) {
			if (s != null) {
				cache.put(name, s);
				trim();
			}
			publishWanted(name, s != null ? s : fallback);
		}
		final Listener l = listener;
		if (problem != null && l != null) l.notice(problem);
	}

	private static void publishWanted(final String name, final Sample s) {
		for (int osc = 1; osc <= 2; osc++) {
			if (name.equals(wanted[osc - 1])) publish(osc, s);
		}
	}

	private static void publish(final int osc, final Sample s) {
		if (current(osc) == s) return;
		if (osc == 1) current1 = s; else current2 = s;
		final Listener l = listener;
		if (l != null) l.sampleChanged(osc, s);
	}

	/** Drops the least recently used samples above the budget, never one in use. */
	private static void trim() {
		long total = 0;
		for (Sample s : cache.values()) total += s.floats();
		for (Iterator<Map.Entry<String, Sample>> it = cache.entrySet().iterator(); it.hasNext() && total > BUDGET_FLOATS;) {
			final Sample s = it.next().getValue();
			if (s == fallback || s == current1 || s == current2) continue;
			total -= s.floats();
			it.remove();
		}
	}

	/**
	 * An uploaded file into the samples folder under {@code name}: read and
	 * built first (a file that isn't a playable WAV, or runs longer than
	 * {@link #MAX_SECONDS}, is refused with the reason), then moved in place
	 * in one step. Kept loaded, and played at once where an oscillator
	 * wanted that name (a replaced file). Not the audio thread.
	 */
	public static Sample store(final String name, final File upload) throws IOException {
		return store(name, upload, false);
	}

	/** {@link #store} for a sample from a backup: a longer one is taken, and
	 * played cut, as when it was copied into the folder. */
	public static Sample restore(final String name, final File file) throws IOException {
		return store(name, file, true);
	}

	private static Sample store(final String name, final File upload, final boolean cut) throws IOException {
		if (!isValidName(name)) throw new WavReader.WavException("not a plain .wav file name");
		if (isBundled(name)) throw new WavReader.WavException("that name belongs to a built-in sample");
		final Sample s;
		try (InputStream in = new java.io.BufferedInputStream(new FileInputStream(upload), 1 << 16)) {
			final WavReader.Decoded d = WavReader.read(in, MAX_SECONDS);
			if (d.truncated() && !cut) throw new WavReader.WavException("longer than " + (int) MAX_SECONDS + " s: trim it first");
			s = SampleBuilder.build(name, d, engineRate > 0 ? engineRate : 48000);
		}
		DIR.mkdirs();
		java.nio.file.Files.move(upload.toPath(), new File(DIR, name).toPath(),
				java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
		synchronized (SampleLibrary.class) {
			cache.remove(name);
			loudness.remove(name);
			cache.put(name, s);
			trim();
			publishWanted(name, s);
		}
		log.info("Stored sample {}", s);
		return s;
	}

	/**
	 * Deletes a sample from the samples folder (never a built-in one). An
	 * oscillator playing it goes on wanting the name and plays the fallback,
	 * with a notice, as for a patch whose file is missing: a file uploaded
	 * under that name later plays again. Not the audio thread.
	 */
	public static void delete(final String name) throws IOException {
		if (!isValidName(name) || isBundled(name)) throw new IOException("not one of your samples");
		final File f = new File(DIR, name);
		if (!f.isFile()) throw new java.io.FileNotFoundException("“" + displayName(name) + "” is gone already");
		java.nio.file.Files.delete(f.toPath());
		synchronized (SampleLibrary.class) {
			cache.remove(name);
			loudness.remove(name);
			for (int osc = 1; osc <= 2; osc++) {
				// not found: the fallback and one notice (the load serves both oscillators)
				if (name.equals(wanted[osc - 1])) {
					select(osc, name);
					break;
				}
			}
		}
		log.info("Deleted sample {}", name);
	}

	/** A sample's root key (MIDI note, −1: none, or no such file): from the
	 * loaded sample, else from the file's header. Not the audio thread. */
	public static int rootOf(final String name) {
		synchronized (SampleLibrary.class) {
			final Sample s = cache.get(name);
			if (s != null) return s.rootNote;
		}
		try (InputStream in = open(name)) {
			return WavReader.rootNote(in);
		} catch (IOException e) {
			return -1;
		}
	}

	/** How loud each sample is and where, by name; read from its file once. */
	private static final Map<String, Loudness> loudness = new java.util.concurrent.ConcurrentHashMap<>();

	/** A sample's loudness, null for a file it can't read. The first call for
	 * a sample reads the file: not on the audio thread. */
	private static Loudness loudnessOf(final String name) {
		Loudness l = loudness.get(name);
		if (l == null) {
			try (InputStream in = open(name)) {
				l = Loudness.of(WavReader.read(in, MAX_SECONDS));
			} catch (IOException e) {
				return null;
			}
			loudness.put(name, l);
		}
		return l;
	}

	/** What a sample is scaled by over its peak at 1 ({@link Loudness#boost});
	 * empty or unreadable: the fallback's, which plays instead. */
	public static float boostOf(final String name) {
		final Loudness l = name == null || name.isEmpty() ? null : loudnessOf(name);
		if (l != null) return l.boost;
		final Loudness f = loudnessOf(BUNDLED[0]);
		return f != null ? f.boost : 1;
	}

	/**
	 * The RMS level (dB, 0 the peak of a sample that isn't raised) of what a playhead passes
	 * that starts at {@code position} (0–1) and moves by {@code seconds}
	 * (negative: backwards), and {@code width} seconds on; around the
	 * sample's end as a loop, or with {@code once} silent past it; {@code even}: Granular's Even. −90 at least, −20 for a file it can't read. The
	 * first call for a sample reads the file, not on the audio thread.
	 */
	public static double levelOf(final String name, final double position, final double seconds, final double width,
			final boolean once, final float even) {
		final Loudness l = loudnessOf(name);
		return l == null ? -20 : l.levelOver(position, seconds, width, once, even);
	}

	/** Whether the samples folder has a file of that name. */
	public static boolean exists(final String name) {
		return isValidName(name) && new File(DIR, name).isFile();
	}

	/** Reads and builds a sample on this thread, without keeping or publishing it. */
	public static Sample loadNow(final String name) throws IOException {
		try (InputStream in = open(name)) {
			return SampleBuilder.build(name, WavReader.read(in, MAX_SECONDS), engineRate > 0 ? engineRate : 48000);
		}
	}

	private static InputStream open(final String name) throws IOException {
		if (isBundled(name)) {
			final InputStream in = SampleLibrary.class.getResourceAsStream("/audio/samples/" + name);
			if (in == null) throw new java.io.FileNotFoundException(name);
			return in;
		}
		if (!isValidName(name)) throw new java.io.FileNotFoundException(name);
		return new FileInputStream(new File(DIR, name));
	}

	public static boolean isBundled(final String name) {
		for (String b : BUNDLED) if (b.equals(name)) return true;
		return false;
	}

	/** A plain file name ending in .wav: no folders, nothing hidden. */
	public static boolean isValidName(final String name) {
		return name != null && name.length() <= 120 && !name.startsWith(".")
				&& name.matches("[\\p{L}\\p{N} _.,()+'&-]+") && name.toLowerCase(Locale.ROOT).endsWith(".wav");
	}

	/** The name without ".wav", as the UI shows it. */
	public static String displayName(final String name) {
		return name.toLowerCase(Locale.ROOT).endsWith(".wav") ? name.substring(0, name.length() - 4) : name;
	}

	/** The bundled samples, then the folder's by name (a bundled name in the folder is hidden). */
	public static List<Entry> list() {
		final List<Entry> out = new ArrayList<>();
		for (String b : BUNDLED) out.add(new Entry(b, true, 0));
		final File[] files = DIR.listFiles();
		if (files != null) {
			Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
			for (File f : files) {
				if (f.isFile() && isValidName(f.getName()) && !isBundled(f.getName())) {
					out.add(new Entry(f.getName(), false, f.length()));
				}
			}
		}
		return out;
	}

	private static final Logger log = LoggerFactory.getLogger(SampleLibrary.class);
}
