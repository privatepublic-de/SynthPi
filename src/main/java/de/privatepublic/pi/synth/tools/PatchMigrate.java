package de.privatepublic.pi.synth.tools;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.json.JSONArray;
import org.json.JSONObject;

import de.privatepublic.pi.synth.GridSlots;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PresetHandler;

/**
 * Brings every patch of a patch list to the current format, the way the
 * synth would store it after loading and saving it: defaults filled in,
 * migrations applied, every performance parameter written, version set to
 * {@link PresetHandler#CURRENT_PATCH_VERSION}. All other fields (name, tags,
 * category, slot, tool metadata) are kept. Used by tools/patches.py pull.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.PatchMigrate IN.json OUT.json
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.PatchMigrate --audit IN.json...
 * </pre>
 *
 * {@code --audit} migrates without writing and says, per patch older than
 * format 23, what the slot conversion did (GridSlots.toSlots): the slots
 * used, routings dropped, the pitch routings whose sound changes with the
 * exponential law, the routings the global LFOs' Depth rule changes, Tune
 * shifts and Turing step rewrites (patches/MODMATRIX.md, "Audit").
 */
public final class PatchMigrate {

	public static void main(String[] args) throws Exception {
		if (args.length >= 1 && args[0].equals("--audit")) {
			audit(java.util.Arrays.copyOfRange(args, 1, args.length));
			System.exit(0);
		}
		if (args.length != 2) {
			System.err.println("usage: PatchMigrate IN.json OUT.json");
			System.exit(2);
		}
		final JSONArray in = new JSONArray(new String(Files.readAllBytes(new File(args[0]).toPath()), StandardCharsets.UTF_8));
		for (int i = 0; i < in.length(); i++) {
			final JSONObject p = in.getJSONObject(i);
			final float[] v = PresetHandler.valuesOf(p);
			final JSONArray params = new JSONArray();
			for (int ix = 0; ix < P.PARAM_STORE_SIZE; ix++) {
				if (P.OSC_PATH[ix] != null) { // only performance parameters, as a save
					final JSONObject q = new JSONObject();
					q.put("index", ix);
					q.put("val", v[ix]);
					params.put(q);
				}
			}
			p.put("params", params);
			p.put("version", PresetHandler.CURRENT_PATCH_VERSION);
		}
		Files.write(new File(args[1]).toPath(), in.toString(1).getBytes(StandardCharsets.UTF_8));
		System.exit(0);
	}

	private static void audit(final String[] files) throws Exception {
		int patches = 0, changed = 0, maxSlots = 0, dropped = 0;
		for (final String f : files) {
			final JSONArray in = new JSONArray(new String(Files.readAllBytes(new File(f).toPath()), StandardCharsets.UTF_8));
			System.out.println("== " + f + " (" + in.length() + " patches)");
			for (int i = 0; i < in.length(); i++) {
				final JSONObject p = in.getJSONObject(i);
				PresetHandler.valuesOf(p);
				final GridSlots.Report r = PresetHandler.lastMigration;
				PresetHandler.lastMigration = null;
				patches++;
				final String name = p.optString("name", "?") + " (v" + p.optInt("version", 1) + ")";
				if (r == null) {
					System.out.println(name + ": format 23 already");
					continue;
				}
				maxSlots = Math.max(maxSlots, r.slots + r.dropped);
				dropped += r.dropped;
				final boolean sounds = !r.pitch.isEmpty() || !r.global.isEmpty() || r.dropped > 0;
				if (sounds) changed++;
				System.out.println(name + ": " + r.slots + " slots" + (r.dropped > 0 ? ", " + r.dropped + " dropped" : "")
						+ (sounds ? "  << CHANGES" : ""));
				for (final String l : r.pitch) System.out.println("    pitch: " + l);
				for (final String l : r.global) System.out.println("    global LFO: " + l);
				for (final String l : r.lines) System.out.println("    " + l);
			}
		}
		System.out.println(patches + " patches, " + changed + " change in sound (pitch law, global LFOs, dropped), most routings "
				+ maxSlots + ", " + dropped + " dropped");
	}
}
