package de.privatepublic.pi.synth.tools;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import org.json.JSONArray;
import org.json.JSONObject;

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
 * </pre>
 */
public final class PatchMigrate {

	public static void main(String[] args) throws Exception {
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
}
