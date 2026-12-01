package de.privatepublic.pi.synth;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import org.apache.commons.io.FileUtils;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.ArrayUtils;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.comm.MidiHandler;


public class PresetHandler {

	private static final Logger log = LoggerFactory.getLogger(PresetHandler.class);
	
	public static enum PatchCategory {
		POLY, PAD, LEAD, BASS, KEYS, VOX, EFFECTS, PERC, PLUCKED, WHATEVER;
		
		public static PatchCategory find(String s) {
			for (PatchCategory p:PatchCategory.values()) {
				if (p.name().equals(s)) {
					return p;
				}
			}
			return WHATEVER;
		}
	};
	
	private static final File PATCH_DIR = new File(System.getProperty("user.home"), "synthpi");
	static {
		try {
			FileUtils.forceMkdir(PATCH_DIR);
			if (PATCH_DIR.exists()) {
				log.info("File directory for local patches and settings: {}", PATCH_DIR);
			}
			else {
				log.warn("Could not create file directory for local patches and settings: {}", PATCH_DIR);
			}
		} catch (IOException e) {
			log.error("Could not create patch directory {}", e, PATCH_DIR);
		}
	}
	
	public static void initPatch() {
		P.setToDefaults();
		P.LAST_LOADED_PATCH_NAME = "(INITIALIZED)";
		P.LAST_LOADED_PATCH_CATEGORY = PatchCategory.WHATEVER;
		SynthPi.uiMessage("Patch initialized to defaults");
	}
	
	/**
	 * Patch format version. Bumped when the parameter layout or interpretation
	 * changes in a way that needs migration on load.
	 *
	 * <ul>
	 *   <li>1 (implicit, no field) — original 3-mode oscillator selector
	 *       ({@code OSC_MODE} mapping 0/0.5/1.0 → VA/ADD/EXC).</li>
	 *   <li>2 — 4-mode selector with BLEP added at the end:
	 *       {@code OSC_MODE} 0/0.333/0.667/1.0 → VA/ADD/EXC/BLEP. Loads from
	 *       version 1 are remapped through {@link #migrateOscModeFromV1}.</li>
	 *   <li>3 — enum reordered + renamed for the rewritten UI:
	 *       {@code OSC_MODE} 0/0.333/0.667/1.0 → BLEP/WAVETABLE/ADDITIVE/EXITER.
	 *       Loads from version 2 are remapped through
	 *       {@link #migrateOscModeFromV2} so a v2 wavetable patch still loads
	 *       as wavetable, etc. v1 patches go through both migrations in order.
	 *       </li>
	 *   <li>4 — Exciter string 2 has its own Excite and Damping
	 *       ({@code EXC2_EXCITE}, {@code EXC2_DAMPING}); before, both strings
	 *       used string 1's. Older loads copy string 1's values over, and an
	 *       Exciter patch's LFO depth on Wave 1 (which excited both strings)
	 *       also goes to Wave 2. See {@link #migrate}.</li>
	 * </ul>
	 */
	private static final int CURRENT_PATCH_VERSION = 4;

	/** Brings a patch's assembled parameter values (defaults + its own) from
	 * {@code version} up to {@link #CURRENT_PATCH_VERSION}. */
	static void migrate(final float[] v, final int version) {
		// v1 → v2 expanded OSC_MODE from 3 modes to 4 (BLEP appended). v2 → v3
		// reordered to put BLEP first and renamed VIRTUAL_ANALOG → WAVETABLE.
		// v1 patches walk both steps in order.
		if (version < 2) {
			v[P.OSC_MODE] = migrateOscModeFromV1(v[P.OSC_MODE]);
		}
		if (version < 3) {
			v[P.OSC_MODE] = migrateOscModeFromV2(v[P.OSC_MODE]);
		}
		if (version < 4) {
			v[P.EXC2_EXCITE] = v[P.OSC1_WAVE];
			v[P.EXC2_DAMPING] = v[P.OSC2_WAVE];
			if (P.selectedOscillatorMode(v[P.OSC_MODE]) == P.OscillatorMode.EXITER) {
				// Wave 2 did nothing in Exciter mode
				v[P.MOD_WAVE2_AMOUNT] = v[P.MOD_WAVE1_AMOUNT];
			}
		}
	}

	private static JSONObject createJSONFromCurrentPatch(String name, PatchCategory category) {
		JSONObject preset = new JSONObject();
		preset.put(K.PATCH_NAME.key(), name);
		preset.put(K.PATCH_CATEGORY.key(), category);
		preset.put(K.PATCH_DATE.key(), System.currentTimeMillis());
		preset.put("version", CURRENT_PATCH_VERSION);
		JSONArray params = new JSONArray();
		for (int i=0; i<P.PARAM_STORE_SIZE;i++) {
			if (P.OSC_PATH[i]!=null) { // only performance parameters
				JSONObject param = new JSONObject();
				param.put(K.PATCH_PARAM_INDEX.key(), i);
				param.put(K.PATCH_PARAM_VAL.key(), P.VAL[i]);
				params.put(param);
			}
		}
		preset.put(K.PATCH_PARAMS_LIST.key(), params);
		return preset;
	}

	/**
	 * Remap a v1 OSC_MODE value (3-value selector, 0/0.5/1.0) into the v2
	 * 4-value space (0/0.333/0.667/1.0). VA stays 0, ADD goes 0.5 → 1/3,
	 * EXC goes 1.0 → 2/3. BLEP is unreachable from v1 patches by design,
	 * so old EXC patches remain EXC instead of accidentally landing on BLEP.
	 */
	private static float migrateOscModeFromV1(final float oldVal) {
		final int oldOrdinal = Math.round(oldVal * 2);  // 0=VA, 1=ADD, 2=EXC
		return oldOrdinal / 3f;
	}

	/**
	 * Remap a v2 OSC_MODE value (4-value selector, ordinals 0=VA, 1=ADD,
	 * 2=EXC, 3=BLEP) into the v3 ordinal space (0=BLEP, 1=WAVETABLE,
	 * 2=ADDITIVE, 3=EXITER). The transformation is a single rotation:
	 * (oldOrdinal + 1) % 4 — BLEP wraps from slot 3 back to slot 0,
	 * everything else shifts up one slot.
	 */
	private static float migrateOscModeFromV2(final float oldVal) {
		final int oldOrdinal = Math.round(oldVal * 3);
		final int newOrdinal = (oldOrdinal + 1) % 4;
		return newOrdinal / 3f;
	}
	
//	private static JSONObject createJSONFromCurrentPatch(String name) {
//		return createJSONFromCurrentPatch(name, PatchCategory.WHATEVER);
//	}
	
	public static void loadPatchFromProgramNumber(int programNo) {
		final PatchLists l = patchLists();
		if (programNo<64) {
			// 0-63 factory presets
			if (l.factory.length>0) {
				loadPatchWithId("f"+(programNo%l.factory.length));
			}
		}
		else {
			// 64-127 user presets
			if (l.user.length>0) {
				loadPatchWithId("u"+((programNo-64)%l.user.length));
			}
		}
	}

	/** One patch, parameters pre-parsed so loading touches no JSON. */
	private static final class Patch {
		final String name;
		final PatchCategory category;
		final int version;
		final int[] index;
		final float[] val;

		Patch(JSONObject p) {
			name = p.getString(K.PATCH_NAME.key());
			category = PatchCategory.find(p.getString(K.PATCH_CATEGORY.key()));
			version = p.optInt("version", 1);
			final JSONArray params = p.getJSONArray(K.PATCH_PARAMS_LIST.key());
			final int[] ix = new int[params.length()];
			final float[] v = new float[params.length()];
			int n = 0;
			for (int i=0;i<params.length();++i) {
				try {
					final JSONObject param = params.getJSONObject(i);
					ix[n] = param.getInt(K.PATCH_PARAM_INDEX.key());
					v[n] = (float) param.getDouble(K.PATCH_PARAM_VAL.key());
					n++;
				} catch (JSONException e) {
					log.debug("Error reading param at pos "+i, e);
				}
			}
			index = Arrays.copyOf(ix, n);
			val = Arrays.copyOf(v, n);
		}
	}

	/**
	 * Factory and user patch lists, sorted (ids are positions in these lists),
	 * parsed once. Loading a patch used to re-read and re-parse both files:
	 * ~110 ms and ~9 MB of garbage per load on the Pi 3B, which slowed the
	 * audio thread right while notes were held. The user list is re-read when
	 * its file changes, and after every save or delete.
	 */
	private static final class PatchLists {
		final JSONArray factoryJson, userJson;
		final Patch[] factory, user;
		final long userStamp;

		PatchLists(JSONArray factoryJson, Patch[] factory, JSONArray userJson, long userStamp) {
			this.factoryJson = factoryJson;
			this.factory = factory;
			this.userJson = userJson;
			this.user = parse(userJson);
			this.userStamp = userStamp;
		}
	}

	private static volatile PatchLists patchLists;

	private static PatchLists patchLists() {
		final long stamp = userFileStamp();
		PatchLists l = patchLists;
		if (l != null && l.userStamp == stamp) {
			return l;
		}
		synchronized (PresetHandler.class) {
			l = patchLists;
			if (l == null || l.userStamp != stamp) {
				final JSONArray factoryJson;
				final Patch[] factory;
				if (l != null) {
					factoryJson = l.factoryJson;
					factory = l.factory;
				} else {
					factoryJson = readContent(PresetHandler.class.getResourceAsStream("/factory-patches.json"));
					factory = parse(factoryJson);
				}
				JSONArray userJson = null;
				try {
					userJson = readContent(userDataInputStream());
				} catch (FileNotFoundException e) {
					log.warn("No user patches file found!");
				}
				l = new PatchLists(factoryJson, factory, userJson, stamp);
				patchLists = l;
			}
			return l;
		}
	}

	/** Forget the cached lists (after writing the user patch file). */
	private static void invalidatePatchLists() {
		patchLists = null;
	}

	private static long userFileStamp() {
		final File f = userDataFile();
		return f.exists() ? f.lastModified() * 31 + f.length() : -1;
	}

	private static Patch[] parse(JSONArray list) {
		if (list == null) {
			return new Patch[0];
		}
		final List<Patch> out = new ArrayList<>(list.length());
		for (int i=0;i<list.length();i++) {
			try {
				out.add(new Patch(list.getJSONObject(i)));
			} catch (JSONException e) {
				// keep the position: ids are list positions
				log.warn("Unreadable patch at position {}", i, e);
				out.add(null);
			}
		}
		return out.toArray(new Patch[0]);
	}

	public static boolean loadPatchWithId(String pid) {
		final Patch patch = findPatch(pid);
		if (patch == null) {
			return false;
		}
		P.setAllAtBufferStart(patchValues(patch));
		P.LAST_PATCH_LOAD_NANOS = System.nanoTime();
		P.LAST_LOADED_PATCH_NAME = patch.name;
		P.LAST_LOADED_PATCH_CATEGORY = patch.category;
		log.debug("Loaded patch {}", P.LAST_LOADED_PATCH_NAME);
		SynthPi.uiMessage("Loaded patch: "+P.LAST_LOADED_PATCH_NAME);
		return true;
	}

	private static Patch findPatch(String pid) {
		if (pid == null || pid.length() < 2) {
			return null;
		}
		final PatchLists l = patchLists();
		final Patch[] list = pid.charAt(0) == 'f' ? l.factory : pid.charAt(0) == 'u' ? l.user : null;
		if (list == null) {
			return null;
		}
		try {
			final int i = Integer.parseInt(pid.substring(1));
			return i >= 0 && i < list.length ? list[i] : null;
		} catch (NumberFormatException e) {
			return null;
		}
	}

	/** All parameter values of a patch: defaults, the patch's values, migrations. */
	private static float[] patchValues(Patch patch) {
		final float[] v = P.defaultValues().clone();
		for (int i=0;i<patch.index.length;++i) {
			final int ix = patch.index[i];
			if (ix >= 0 && ix < v.length) {
				v[ix] = patch.val[i];
			}
		}
		// migrations work on the final assembled state
		migrate(v, patch.version);
		return v;
	}

	/**
	 * JIT warm-up: queues every factory and user patch in turn (no UI
	 * message, no "last loaded" change) and runs {@code afterEach} after each,
	 * which must render: its first P.interpolate() applies the patch, the
	 * same way as a live patch load. The caller restores the current
	 * parameters afterwards.
	 */
	public static void forEachPatchQuietly(Runnable afterEach) {
		final PatchLists l = patchLists();
		try {
			for (Patch[] list : new Patch[][] { l.factory, l.user }) {
				for (Patch p : list) {
					if (p != null) {
						P.queueAllForNextBuffer(patchValues(p));
						afterEach.run();
					}
				}
			}
		} finally {
			P.discardQueuedValues(); // never let a warm-up patch reach the real engine
		}
	}
	
	public static boolean saveCurrentOrDeletePatch(String json) {
		JSONObject meta = new JSONObject(json);
		if (meta.getString(K.UI_ACTION.key()).equals(K.UI_ACTION_DELETE.key())) {
			return deletePatch(meta.getString(K.UI_OVERWRITE_ID.key()));
		}
		try {
			return saveCurrentPatch(meta.getString(K.PATCH_NAME.key()), meta.getString(K.PATCH_CATEGORY.key()), meta.optString(K.UI_OVERWRITE_ID.key()));
		} catch (JSONException e) {
			log.warn("Could not save with meta", json, e);
			return false;
		}
	}
	
	private static boolean deletePatch(String id) {
		JSONArray userData;
		try {
			userData = readContent(userDataInputStream());
		} catch (FileNotFoundException e) {
			userData = new JSONArray();
		}
		
		int deleteIndex = Integer.valueOf(id.substring(1));
		log.info("Deleting patch #{}", deleteIndex);
		JSONObject removed = (JSONObject)userData.remove(deleteIndex);
		
		// write file
		try {
			FileUtils.write(userDataFile(), userData.toString(2), "utf-8");
			invalidatePatchLists();
			SynthPi.uiMessage("Deleted patch: "+removed.getString(K.PATCH_NAME.key()));
			log.info("Saved user data");
			return true;
		} catch (IOException e) {
			log.error("Error writing patch file", e);
		}
		return false;
	}
	
	private static boolean saveCurrentPatch(String name, String category, String overWriteId) {
		JSONArray userData;
		try {
			userData = readContent(userDataInputStream());
		} catch (FileNotFoundException e) {
			userData = new JSONArray();
		}
		PatchCategory cat;
		try {
			cat = PatchCategory.valueOf(category);
		} catch (Exception e) {
			cat = PatchCategory.WHATEVER;
		}
		JSONObject patch = createJSONFromCurrentPatch(name, cat);
		
		int overWriteIndex = -1; // -1 = append to list end
		if (overWriteId!=null) {
			try {
				overWriteIndex = Integer.valueOf(overWriteId.substring(1));

			} catch (Exception e) {
				// in case of error add to end of list
			}
		}
		if (overWriteIndex>=0) {
			if (overWriteIndex>userData.length()) {
				userData.put(patch);	
			}
			else {
				userData.put(overWriteIndex, patch);
			}
		}
		else {
			userData.put(patch);
		}
		
		// write file
		try {
			FileUtils.write(userDataFile(), userData.toString(2), "utf-8");
			invalidatePatchLists();
			log.info("Saved patch: {} to user data",name);
			SynthPi.uiMessage("Saved patch: "+name+" ("+cat+")");
			P.LAST_LOADED_PATCH_NAME = name;
			P.LAST_LOADED_PATCH_CATEGORY = cat;
			ControlMessageDispatcher.INSTANCE.updateAllParams();
		} catch (IOException e) {
			log.error("Error writing patch file", e);
		}
		return false;
	}
	
	public static JSONObject patchSaveInfo() {
		JSONObject info = new JSONObject();
		try {
			InputStream userData = userDataInputStream();
			info.put(K.UI_EXISTINGPATCHES.key(), createPatchList(readContent(userData), "u", false));
		} catch (FileNotFoundException e) {
			log.warn("No user patches file found!");
		} catch (JSONException e) {
			log.warn("Error reading user patch file.");
		}
		JSONArray catlist = new JSONArray();
		for (PatchCategory cat:PatchCategory.values()) {
			catlist.put(cat.toString());
		}
		info.put(K.UI_CATEGORIES.key(), catlist);
		info.put(K.UI_SELECTED_CATEGORY.key(), P.LAST_LOADED_PATCH_CATEGORY.toString());
		return info;
	}
	
	public static JSONObject listPatchFiles(boolean complete) {
		JSONObject result = new JSONObject();
		final PatchLists l = patchLists();
		result.put(K.UI_FACTORY_PATCH_LIST.key(), createPatchList(l.factoryJson, "f", complete));
		if (l.userJson != null) {
			try {
				result.put(K.UI_USER_PATCH_LIST.key(), createPatchList(l.userJson, "u", complete));
			} catch (JSONException e) {
				log.warn("Error reading user patch file.");
			}
		}
		return result;
	}
	
	private static JSONArray createPatchList(JSONArray input, String prefix, boolean complete) {
		JSONArray outlist = new JSONArray();
		if (input!=null) {
			for (int i=0;i<input.length();i++) {
				JSONObject p = input.getJSONObject(i);
				JSONObject entry = new JSONObject();
				entry.put(K.PATCH_NAME.key(), p.getString(K.PATCH_NAME.key()));
				entry.put(K.PATCH_CATEGORY.key(), p.getString(K.PATCH_CATEGORY.key()));
				entry.put(K.UI_PATCH_ID.key(), prefix+i);
				if (complete) {
					entry.put("version", p.optInt("version", 1));
					entry.put(K.PATCH_PARAMS_LIST.key(), p.getJSONArray(K.PATCH_PARAMS_LIST.key()));
				}
				outlist.put(entry);
			}
		}
		return outlist;
	}
	
	private static JSONArray readContent(InputStream in) {
		JSONArray result = null;
		try {
			String data = IOUtils.toString(in, "utf-8");
			result = new JSONArray(data);
			// TODO sort here!
			List<JSONObject> list = new ArrayList<JSONObject>();
			for (int i=0;i<result.length();i++) {
				list.add(result.getJSONObject(i));
			}
			Collections.sort(list, new Comparator<JSONObject>() {
				@Override
				public int compare(JSONObject a, JSONObject b) {
					String aCat = a.getString(K.PATCH_CATEGORY.key());
					String bCat = b.getString(K.PATCH_CATEGORY.key());
					int catComp = aCat.compareTo(bCat);
					if (catComp!=0)
						return catComp;
					String aName = a.getString(K.PATCH_NAME.key());
					String bName = b.getString(K.PATCH_NAME.key());
					int nameComp = aName.compareTo(bName);
					return nameComp;
				}
			});
			return new JSONArray(list);
		} catch (Exception e) {
			log.error("Could not read patch file", e);
		} 
		return result;
	}
	
	private static InputStream userDataInputStream() throws FileNotFoundException {
		return new FileInputStream(userDataFile());
	}
	
	private static File userDataFile() {
		return new File(PATCH_DIR, "user-patches.json");
	}
	
	private static File userSettingsFile() {
		return new File(PATCH_DIR, "settings.json");
	}
	
	private static File userRecentFile() {
		return new File(PATCH_DIR, "recent.json");
	}

	public static String settingsJSON() {
		return settingsJSONObject().toString()+"\n";
	}
	
	private static JSONObject settingsJSONObject() {
		JSONObject settings = new JSONObject();
		settings.put(K.PREF_PITCH_BEND_RANGE.key(), (int)(P.BEND_RANGE_CENTS/100));
		settings.put(K.PREF_PITCH_BEND_FIX.key(), !P.FIX_STRANGE_MIDI_PITCH_BEND);
		settings.put(K.PREF_POLYPHONY_VOICES.key(), P.POLYPHONY);
		settings.put(K.PREF_AUDIO_BUFFER_SIZE.key(), P.SAMPLE_BUFFER_SIZE);
		settings.put(K.PREF_TRANSFER_PERFORMANCE_DATA.key(), P.HTTP_SEND_PERFORMACE_DATA);
		settings.put(K.PREF_LIMITER_ENABLED.key(), P.LIMITER_ENABLED);
		settings.put(K.PREF_AUDIO_DEVICE_NAME.key(), P.AUDIO_DEVICE_NAME);
		settings.put(K.PREF_DISPLAY_BRIGHTNESS.key(), DisplayDimmer.getBrightnessPercent());
		// UI shows the brightness control only when a backlight is controlled
		settings.put("displaybacklight", DisplayDimmer.isAvailable());
		// UI shows Shut down / Restart only when the synth may do that
		settings.put("systemcontrol", P.ALLOW_SHUTDOWN);
		JSONArray devices = new JSONArray();
		for (String name : SynthPiAudioClient.getAvailableOutputDeviceNames()) {
			devices.put(name);
		}
		settings.put("audiodevices", devices);
		JSONArray ports = new JSONArray();
		for (MidiHandler.PortConfig cfg : MidiHandler.INSTANCE.getPortInfos()) {
			JSONObject p = new JSONObject();
			p.put("key", cfg.key);
			p.put("name", cfg.name);
			p.put("vendor", cfg.vendor);
			p.put("enabled", cfg.enabled);
			p.put("channel", cfg.channel);
			p.put("available", cfg.available);
			ports.put(p);
		}
		settings.put(K.PREF_MIDI_PORT_CONFIGS.key(), ports);
		return settings;
	}
	
	public static void loadSettings() {
		try {
			String jsonString = IOUtils.toString(new FileInputStream(userSettingsFile()), "utf-8");
			updateSettings(jsonString);
		} catch (FileNotFoundException e) {
			log.info("No user settings found!");
		} catch (IOException e) {
			log.warn("Error reading user settings {}\n{}", userSettingsFile(), e);
		}
	}
	
	public static void saveSettings() {
		JSONObject settings = settingsJSONObject();
		settings.put(K.PREF_MIDI_CC_MAPPING_LIST.key(), Arrays.asList(ArrayUtils.toObject(MidiHandler.getMidiMappings())));
		settings.put(K.PREF_MIDI_CC_SELECT.key(), MidiHandler.CC_PARAM_SELECT);
		settings.put(K.PREF_MIDI_CC_VALUE.key(), MidiHandler.CC_PARAM_VALUE);
		// write file
		try {
			FileUtils.write(userSettingsFile(), settings.toString(2), "utf-8");
			log.info("Saved settings to {}", userSettingsFile());
			SynthPi.uiMessage("Saved settings");
		} catch (IOException e) {
			log.error("Error writing settings file", e);
		}
	}
	
	public static void updateSettings(String jsonString) {
		log.debug("Updating settings");
		JSONObject settings = new JSONObject(jsonString);
		if (settings.has(K.PREF_MIDI_CHANNEL.key())) {
			// Kept for backwards compatibility with old settings files; no longer written.
			P.MIDI_CHANNEL = settings.getInt(K.PREF_MIDI_CHANNEL.key())-1;
		}
		if (settings.has(K.PREF_MIDI_PORT_CONFIGS.key())) {
			try {
				JSONArray ports = settings.getJSONArray(K.PREF_MIDI_PORT_CONFIGS.key());
				List<MidiHandler.PortConfig> configs = new ArrayList<>();
				for (int i = 0; i < ports.length(); i++) {
					JSONObject p = ports.getJSONObject(i);
					if (p.has("key") && p.has("enabled") && p.has("channel")) {
						configs.add(new MidiHandler.PortConfig(
							p.getString("key"),
							p.optString("name", ""),
							p.optString("vendor", ""),
							p.getBoolean("enabled"),
							p.getInt("channel")
						));
					}
				}
				if (MidiHandler.INSTANCE != null) {
					MidiHandler.INSTANCE.applyPortConfig(configs);
				} else {
					MidiHandler.SAVED_PORT_CONFIGS = configs;
				}
			} catch (JSONException e) {
				log.warn("Error reading midi port configs", e);
			}
		}
		if (settings.has(K.PREF_PITCH_BEND_RANGE.key())) {
			int pbr = settings.getInt(K.PREF_PITCH_BEND_RANGE.key());
			// Values 1–12 are semitones (normal format). Values ≥100 are cents
			// written by a buggy UI that sent option values 100–1200 raw.
			P.BEND_RANGE_CENTS = pbr <= 12 ? pbr * 100f : Math.min(pbr, 1200f);
		}
		if (settings.has(K.PREF_PITCH_BEND_FIX.key())) {
			P.FIX_STRANGE_MIDI_PITCH_BEND = !settings.getBoolean(K.PREF_PITCH_BEND_FIX.key());
		}
		if (settings.has(K.PREF_POLYPHONY_VOICES.key())) {
			P.POLYPHONY = settings.getInt(K.PREF_POLYPHONY_VOICES.key());
		}
		if (settings.has(K.PREF_TRANSFER_PERFORMANCE_DATA.key())) {
			P.HTTP_SEND_PERFORMACE_DATA = settings.getBoolean(K.PREF_TRANSFER_PERFORMANCE_DATA.key());
		}
		if (settings.has(K.PREF_LIMITER_ENABLED.key())) {
			P.LIMITER_ENABLED = settings.getBoolean(K.PREF_LIMITER_ENABLED.key());
		}
		if (settings.has(K.PREF_AUDIO_BUFFER_SIZE.key())) {
			P.SAMPLE_BUFFER_SIZE = settings.getInt(K.PREF_AUDIO_BUFFER_SIZE.key());
		}
		if (settings.has(K.PREF_AUDIO_DEVICE_NAME.key())) {
			P.AUDIO_DEVICE_NAME = settings.getString(K.PREF_AUDIO_DEVICE_NAME.key());
		}
		if (settings.has(K.PREF_DISPLAY_BRIGHTNESS.key())) {
			DisplayDimmer.setBrightnessPercent(settings.getInt(K.PREF_DISPLAY_BRIGHTNESS.key()));
		}
		if (settings.has(K.PREF_MIDI_CC_SELECT.key())) {
			MidiHandler.CC_PARAM_SELECT = settings.getInt(K.PREF_MIDI_CC_SELECT.key());
		}
		if (settings.has(K.PREF_MIDI_CC_VALUE.key())) {
			MidiHandler.CC_PARAM_VALUE = settings.getInt(K.PREF_MIDI_CC_VALUE.key());
		}
		if (settings.has(K.PREF_MIDI_CC_MAPPING_LIST.key())) {
			try {
				JSONArray ja = settings.getJSONArray(K.PREF_MIDI_CC_MAPPING_LIST.key());
				for (int i=0;i<ja.length();i++) {
					MidiHandler.getMidiMappings()[i] = ja.getInt(i);
				}
			} catch (JSONException | ArrayIndexOutOfBoundsException e) {
				log.warn("Error reading midi mappings", e);
			}
		}
	}
	
	public static void updateAndSaveSettings(String jsonString) {
		updateSettings(jsonString);
		saveSettings();
	}
	
	public static void saveCurrentPatch() {
		log.info("Saving current patch ...");
		JSONObject current = createJSONFromCurrentPatch(P.LAST_LOADED_PATCH_NAME, P.LAST_LOADED_PATCH_CATEGORY);
		try {
			FileUtils.write(userRecentFile(), current.toString(2), "utf-8");
		} catch (JSONException | IOException e) {
			log.warn("Error writing current patch to {}: {}", userRecentFile(), e);
		}
	}
	
	public static void loadRecentPatch() {
		if (!userRecentFile().exists()) {
			// first start on a fresh install (e.g. a new Raspberry Pi card)
			log.info("No recent patch yet, starting with defaults");
			return;
		}
		try {
			JSONObject patch = new JSONObject(FileUtils.readFileToString(userRecentFile(), "utf-8"));

			JSONArray params = patch.getJSONArray(K.PATCH_PARAMS_LIST.key());
			final int patchVersion = patch.optInt("version", 1);
			final float[] v = P.defaultValues().clone();
			for (int ix=0;ix<params.length();++ix) {
				try {
					JSONObject param = params.getJSONObject(ix);
					int pindex = param.getInt(K.PATCH_PARAM_INDEX.key());
					float val = (float) param.getDouble(K.PATCH_PARAM_VAL.key());
					if (pindex >= 0 && pindex < v.length) {
						v[pindex] = val;
					}
				} catch (JSONException e) {
					log.debug("Error reading param at pos "+ix, e);
				}
			}
			// Same migration chain as loadPatchWithId — a recent.json written
			// by an older build must land on the same sound.
			migrate(v, patchVersion);
			P.setToDefaults();
			P.setAll(v);
			P.LAST_LOADED_PATCH_NAME = patch.getString(K.PATCH_NAME.key());
			P.LAST_LOADED_PATCH_CATEGORY = PatchCategory.find(patch.getString(K.PATCH_CATEGORY.key()));
			log.debug("Loaded recent patch {}", P.LAST_LOADED_PATCH_NAME);
			SynthPi.uiMessage("Loaded recent patch: "+P.LAST_LOADED_PATCH_NAME);
		} catch (JSONException | IOException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
		
	}
	
	public static enum K {
		PATCH_NAME("name"), 
		PATCH_CATEGORY("category"), 
		PATCH_DATE("date"), 
		PATCH_PARAM_INDEX("index"), 
		PATCH_PARAM_VAL("val"), 
		PATCH_PARAMS_LIST("params"), 
		
		PREF_MIDI_CHANNEL("midichannel"), 
		PREF_PITCH_BEND_RANGE("pitchbendrange"), 
		PREF_PITCH_BEND_FIX("pitchbendfix"), 
		PREF_POLYPHONY_VOICES("polyphonyvoices"),
		PREF_MIDI_CC_MAPPING_LIST("midiccmapping"),
		PREF_AUDIO_BUFFER_SIZE("audiobuffersize"),
		PREF_TRANSFER_PERFORMANCE_DATA("transferperformancedata"),
		PREF_LIMITER_ENABLED("limiterenabled"),
		PREF_DISPLAY_BRIGHTNESS("displaybrightness"),
		PREF_MIDI_CC_SELECT("midi_cc_select"),
		PREF_MIDI_CC_VALUE("midi_cc_value"),
		PREF_MIDI_PORT_CONFIGS("midiports"),
		PREF_AUDIO_DEVICE_NAME("audiodevicename"),

		UI_EXISTINGPATCHES("existingPatches"), 
		UI_CATEGORIES("categories"), 
		UI_SELECTED_CATEGORY("selectedcategory"), 
		UI_USER_PATCH_LIST("user"), 
		UI_FACTORY_PATCH_LIST("factory"), 
		UI_PATCH_ID("id"),
		UI_ACTION("action"),
		UI_ACTION_DELETE("delete"),
		UI_OVERWRITE_ID("overwrite");
		
		private String key;
		private K(String key) {
			this.key = key;
		}
		
		public String key() {
			return key;
		}
	}
	
	
	public static void main(String[] args) {
		String filepath = "./src/main/resources/factory-patches.json";
		try {
			String data = IOUtils.toString(new FileInputStream(filepath), java.nio.charset.StandardCharsets.UTF_8);
			JSONArray array = new JSONArray(data);
			JSONArray out = new JSONArray();
			for (int i=0;i<array.length();i++) {
				JSONObject patch = array.getJSONObject(i);
				JSONArray params = patch.getJSONArray(K.PATCH_PARAMS_LIST.key());
				JSONArray paramsOut = new JSONArray();
				for (int j=0;j<params.length();++j) {
					JSONObject param = params.getJSONObject(j);
					param.remove("description");
					param.remove("oscmsg");
					paramsOut.put(param);
				}
				patch.put(K.PATCH_PARAMS_LIST.key(), paramsOut);
				out.put(patch);
			}
			FileUtils.write(new File(filepath+"~"), out.toString(2), "utf-8");
		} catch (FileNotFoundException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		} catch (IOException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
	}
	
	
}
