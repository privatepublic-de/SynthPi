package de.privatepublic.pi.synth;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import org.json.JSONArray;
import org.json.JSONException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.sample.SampleLibrary;

/**
 * Your patches and samples as one file, to keep or to take to another synth: a
 * zip with {@code user-patches.json} and {@code samples/*.wav}. A plain
 * {@code user-patches.json} is read too.
 * <p>
 * Loading only ever adds: no patch or sample here is replaced or deleted.
 * What is here already is skipped, so the same file twice changes nothing. A
 * patch keeps its slot if that is free, else takes the next free one. A sample
 * that differs from the one of its name here gets a name of its own, and the
 * file's patches follow it.
 */
public final class PatchBackup {

	private PatchBackup() {}

	private static final String PATCHES = "user-patches.json";
	private static final String SAMPLES = "samples/";
	private static final int MAX_ENTRIES = 5000;
	private static final long MAX_PATCHES_BYTES = 64L << 20;
	/** left free on the disk, whatever is loaded */
	private static final long SPARE_BYTES = 200L << 20;

	/** A file that can't be loaded, with the reason for the user; nothing was changed. */
	public static final class RefusedException extends IOException {
		private static final long serialVersionUID = 1L;
		RefusedException(String reason) { super(reason); }
	}

	/** What a load did. */
	public record Result(int added, int moved, int skipped, int unreadable, int samples, List<String> renamed,
			List<String> badSamples) {}

	/** The folder's samples (not the built-in ones). */
	public static List<SampleLibrary.Entry> samples() {
		return SampleLibrary.list().stream().filter(e -> !e.bundled()).toList();
	}

	/** Writes the backup; {@code out} stays open. */
	public static void write(final OutputStream out) throws IOException {
		final JSONArray patches = PresetHandler.userPatchesForBackup();
		final ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8);
		zip.setLevel(1); // quick: the audio plays on beside it
		zip.putNextEntry(new ZipEntry(PATCHES));
		zip.write(patches.toString(2).getBytes(StandardCharsets.UTF_8));
		zip.closeEntry();
		for (SampleLibrary.Entry e : samples()) {
			final File f = new File(SampleLibrary.DIR, e.name());
			try (InputStream in = new FileInputStream(f)) {
				final ZipEntry z = new ZipEntry(SAMPLES + e.name());
				z.setTime(f.lastModified());
				zip.putNextEntry(z);
				in.transferTo(zip);
				zip.closeEntry();
			}
		}
		zip.finish();
	}

	/** Whether {@code bytes} more fit on the disk with room to spare. */
	public static boolean fits(final long bytes) {
		final File dir = PresetHandler.patchDir();
		return dir.getUsableSpace() - SPARE_BYTES > bytes;
	}

	/** Loads a backup, or a plain patches file; one at a time. */
	public static synchronized Result load(final File file) throws IOException {
		final byte[] head = new byte[2];
		try (InputStream in = new FileInputStream(file)) {
			if (in.readNBytes(head, 0, 2) < 2) throw new RefusedException("the file is empty");
		}
		if (head[0] != 'P' || head[1] != 'K') {
			if (file.length() > MAX_PATCHES_BYTES) throw new RefusedException("it isn't a SynthPi backup");
			try (InputStream in = new FileInputStream(file)) {
				return add(parse(in.readAllBytes()), null, List.of());
			}
		}
		try (ZipFile zip = new ZipFile(file, StandardCharsets.UTF_8)) {
			final ZipEntry patches = zip.getEntry(PATCHES);
			if (patches == null || zip.size() > MAX_ENTRIES) throw new RefusedException("it isn't a SynthPi backup");
			final JSONArray list;
			try (InputStream in = zip.getInputStream(patches)) {
				final byte[] data = in.readNBytes((int) MAX_PATCHES_BYTES + 1);
				if (data.length > MAX_PATCHES_BYTES) throw new RefusedException("it isn't a SynthPi backup");
				list = parse(data);
			}
			final List<ZipEntry> samples = new ArrayList<>();
			for (Enumeration<? extends ZipEntry> all = zip.entries(); all.hasMoreElements();) {
				final ZipEntry e = all.nextElement();
				if (!e.getName().startsWith(SAMPLES)) continue;
				final String name = e.getName().substring(SAMPLES.length());
				// a plain file name, so nothing lands outside the folder; the built-in ones are here
				if (SampleLibrary.isValidName(name) && !SampleLibrary.isBundled(name)) samples.add(e);
			}
			return add(list, zip, samples);
		} catch (java.util.zip.ZipException | IllegalArgumentException e) {
			log.warn("Backup not readable", e);
			throw new RefusedException("the file is damaged");
		}
	}

	private static JSONArray parse(final byte[] data) throws RefusedException {
		try {
			return new JSONArray(new String(data, StandardCharsets.UTF_8));
		} catch (JSONException e) {
			throw new RefusedException("it isn't a SynthPi backup");
		}
	}

	private static Result add(final JSONArray list, final ZipFile zip, final List<ZipEntry> samples) throws IOException {
		// where each new sample goes, before anything is written
		final Map<String, String> renamed = new HashMap<>();
		final Map<ZipEntry, String> store = new java.util.LinkedHashMap<>();
		final Set<String> taken = new HashSet<>();
		for (ZipEntry e : samples) {
			final String name = e.getName().substring(SAMPLES.length());
			String to = name;
			boolean here = false;
			for (int k = 2; SampleLibrary.exists(to) || SampleLibrary.isBundled(to) || taken.contains(to); k++) {
				here = !SampleLibrary.isBundled(to) && !taken.contains(to) && same(zip, e, new File(SampleLibrary.DIR, to));
				if (here) break;
				final String base = SampleLibrary.displayName(name);
				to = base.substring(0, Math.min(base.length(), 105)) + " " + k + ".wav";
			}
			if (!to.equals(name)) renamed.put(name, to);
			if (!here) {
				store.put(e, to);
				taken.add(to);
			}
		}
		final PresetHandler.Added added = PresetHandler.addPatches(list, renamed, () -> storeSamples(zip, store));
		final List<String> bad = added.badSamples();
		final List<String> names = new ArrayList<>();
		renamed.forEach((from, to) -> {
			if (store.containsValue(to) && !bad.contains(to)) names.add(SampleLibrary.displayName(to));
		});
		final Result r = new Result(added.added(), added.moved(), added.skipped(), added.unreadable(),
				store.size() - bad.size(), names, bad.stream().map(SampleLibrary::displayName).toList());
		log.info("Backup loaded: {}", r);
		return r;
	}

	/** Puts the new samples into the folder; returns those that can't be played. */
	private static List<String> storeSamples(final ZipFile zip, final Map<ZipEntry, String> store) throws IOException {
		final List<String> bad = new ArrayList<>();
		for (Map.Entry<ZipEntry, String> s : store.entrySet()) {
			SampleLibrary.DIR.mkdirs();
			final File tmp = File.createTempFile(".upload-", ".part", SampleLibrary.DIR);
			try {
				try (InputStream in = zip.getInputStream(s.getKey()); OutputStream out = new FileOutputStream(tmp)) {
					copy(in, out);
				}
				SampleLibrary.restore(s.getValue(), tmp);
				ControlMessageDispatcher.INSTANCE.sendToAll("/samples/changed=" + s.getValue() + "\n");
			} catch (de.privatepublic.pi.synth.sample.WavReader.WavException | java.util.zip.ZipException e) {
				log.warn("Sample {} not restored: {}", s.getValue(), e.getMessage());
				bad.add(s.getValue());
			} finally {
				tmp.delete(); // moved already when stored
			}
		}
		return bad;
	}

	/** Copies until the end, or refuses once the disk gets full. */
	public static void copy(final InputStream in, final OutputStream out) throws IOException {
		final byte[] buf = new byte[1 << 16];
		long total = 0;
		for (int n; (n = in.read(buf)) > 0;) {
			if ((total >> 20) != ((total + n) >> 20) && !fits(0)) throw new RefusedException("there isn't enough space on the disk");
			total += n;
			out.write(buf, 0, n);
		}
	}

	private static boolean same(final ZipFile zip, final ZipEntry e, final File f) throws IOException {
		if (e.getSize() >= 0 && e.getSize() != f.length()) return false;
		try (InputStream a = zip.getInputStream(e); InputStream b = new FileInputStream(f)) {
			final byte[] x = new byte[1 << 16], y = new byte[1 << 16];
			while (true) {
				final int n = a.readNBytes(x, 0, x.length), m = b.readNBytes(y, 0, y.length);
				if (n != m || !java.util.Arrays.equals(x, 0, n, y, 0, m)) return false;
				if (n < x.length) return true;
			}
		}
	}

	private static final Logger log = LoggerFactory.getLogger(PatchBackup.class);
}
