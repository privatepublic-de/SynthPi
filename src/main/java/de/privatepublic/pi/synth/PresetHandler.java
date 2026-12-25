package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.sync.NoteValues;
import de.privatepublic.pi.synth.modules.mod.EnvADSR.EnvelopeParamConfig;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.modules.osc.AdditiveOscillator;
import de.privatepublic.pi.synth.modules.osc.Contour;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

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
import de.privatepublic.pi.synth.comm.web.SystemHttp;
import de.privatepublic.pi.synth.sync.ClockInput;


public class PresetHandler {

	private static final Logger log = LoggerFactory.getLogger(PresetHandler.class);
	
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
	
	/** F1 slots of the templates: engine Inits from 112 in P.OscillatorMode
	 * order (West 118, Modal 119), the eight style templates from 120 (patches/BANKING.md). */
	public static final int INIT_SLOT = 112, STYLE_SLOT = 120, STYLE_COUNT = 8;

	/** /command/initpatch without a choice: the current engine, Plain. */
	public static void initPatch() {
		// the engine that sounds: OSC 1's, or OSC 2's beside an Off OSC 1
		final P.OscillatorMode m1 = P.selectedOscillatorMode(P.VAL[P.OSC_MODE]);
		initPatch((m1.sounds() ? m1 : P.selectedOscillatorMode(P.VAL[P.OSC2_MODE])).ordinal(), -1);
	}

	/**
	 * The Init picker: the Init of {@code engine} (a P.OscillatorMode
	 * ordinal), with the style part of the style template in F1 slot
	 * {@code styleSlot} (120-127) laid over it, or Plain (-1). Not a stored
	 * patch: the bank stays, Save as New stores it. Without an Init patch in
	 * the factory bank the hard-coded defaults stand in; a missing style
	 * gives Plain.
	 */
	public static void initPatch(int engine, int styleSlot) {
		final InitSound init = initSound(engine, styleSlot);
		P.setAllAtBufferStart(init.values);
		applySamples(init.samples);
		P.markPatchClean();
		P.LAST_PATCH_LOAD_NANOS = System.nanoTime();
		P.LAST_LOADED_PATCH_NAME = init.name;
		P.LAST_LOADED_PATCH_TAGS = init.tags;
		P.LAST_LOADED_PATCH_ID = null;
		log.debug("Init: {}", init.name);
		SynthPi.uiMessage("Init: " + init.name);
	}

	/** What the Init picker loads: name, tags, every parameter value. */
	public static final class InitSound {
		public final String name;
		public final String[] tags;
		public final float[] values;
		public final String[] samples;
		InitSound(String name, String[] tags, float[] values, String[] samples) {
			this.name = name;
			this.tags = tags;
			this.values = values;
			this.samples = samples;
		}
	}

	/** The Init of {@code engine} with the style part of the template in
	 * F1 slot {@code styleSlot} (or Plain, -1), see {@link #initPatch(int, int)}.
	 * Also for offline renders (tools.PatchReport --inits). */
	public static InitSound initSound(int engine, int styleSlot) {
		final P.OscillatorMode[] modes = P.OscillatorMode.values();
		final P.OscillatorMode picked = modes[Math.max(0, Math.min(modes.length - 1, engine))];
		// Off has no Init (its slot would be the first style template's)
		final P.OscillatorMode mode = picked.sounds() ? picked : P.OscillatorMode.BLEP;
		final Patch init = factorySlot(INIT_SLOT + mode.ordinal());
		final Patch style = styleSlot >= STYLE_SLOT && styleSlot < STYLE_SLOT + STYLE_COUNT ? factorySlot(styleSlot) : null;
		float[] v;
		if (init != null) {
			v = patchValues(init);
		} else {
			v = P.defaultValues().clone();
			v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(mode);
		}
		String name = init != null ? init.name : "Init " + mode.label();
		String[] tags = PatchTags.NONE;
		if (style != null) {
			final Patch base = factorySlot(INIT_SLOT);
			final float[] s = patchValues(style);
			v = PatchParts.layer(v, s, base != null ? patchValues(base) : s);
			name = style.name + " " + mode.label();
			tags = withoutTemplate(style.tags);
		}
		return new InitSound(name, tags, v, init != null ? init.samples : NO_SAMPLES);
	}

	/** The patch in slot {@code slot} of F1, or null. */
	private static Patch factorySlot(int slot) {
		for (Patch p : patchLists().factory) {
			if (p != null && p.slot == slot && midiBankOf(p, false) == 0) {
				return p;
			}
		}
		return null;
	}

	private static String[] withoutTemplate(String[] tags) {
		return java.util.Arrays.stream(tags).filter(t -> !"Template".equals(t)).toArray(String[]::new);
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
	 *   <li>5 — Additive Decay turned around: 0 is still no decay, but higher
	 *       now means a longer decay (was: a faster one). Older loads are
	 *       converted to the same rate.</li>
	 *   <li>6 — an eighth Table set (Fold). The set is {@code (int)(v · count)},
	 *       so older loads are rescaled from 7 sets to 8 and keep their set
	 *       ({@link #waveSetFrom7}).</li>
	 *   <li>7 — Ringmod is a depth: OSC 2 crossfades from itself into
	 *       OSC 1 × OSC 2. Before, any value above 0 switched to the full
	 *       ring product and set OSC 2's pitch to value × 4 of its tuned
	 *       pitch, with Sync off. Older loads get depth 1, that ratio in
	 *       Tune / Fine, Sync off and their matrix Ring routings (which moved
	 *       the ratio) on Pitch 2 ({@link #ringFromV6}).</li>
	 *   <li>8 — the reverb's one knob is its Amount only; Size, Damp, Width
	 *       and Pre-delay are parameters of their own. Older loads with the
	 *       knob up get the room it set: Size = knob, Damp = 1 − .9 · knob.</li>
	 *   <li>9 — reverb Amount wet = v² (was v^0.7), the same wet level.</li>
	 *   <li>10 — Chorus and Delay Amount wet = v² (was v), the same wet level.</li>
	 *   <li>11 — a fifth engine, FM, appended: {@code OSC_MODE}
	 *       0/0.25/0.5/0.75/1.0 → BLEP/WAVETABLE/ADDITIVE/EXITER/FM. Older
	 *       loads are rescaled from four steps to five and keep their engine
	 *       ({@link #modeFrom10}); steps before read the four-step value
	 *       ({@link #isExciterBefore11}).</li>
	 *   <li>12 — the Exciter's output is ×4 (+12 dB, {@link P#EXCITER_OUTPUT_TRIM})
	 *       so it has the other engines' headroom. Older Exciter patches get
	 *       Volume × 4^-¼, the same level.</li>
	 *   <li>13 — the additive Formant is linear in partial number (1..24, was
	 *       2^(5v), 1..32) and its width counts in partials. Formant keeps its
	 *       centre partial, Focus stays; matrix depths on a Formant column keep
	 *       their reach at that centre ({@link #formantFrom12}).</li>
	 *   <li>14 — the VA sub's −2 oct switch became its divider
	 *       ({@link P#OSC_SUB_DIVIDE}: ÷2, ÷3, ÷4, ÷5 at 0, ⅓, ⅔, 1): a
	 *       switch that was on (−2 oct) is ⅔, ÷4.</li>
	 *   <li>15 — Pitch 2 is exponential, up to ±4 octaves
	 *       ({@link P#PITCH2_OCTAVES}; was linear, 1 + Σ source · depth, at
	 *       most +1 octave), and the VA sub joins after the OSC 1·2 mix, so it
	 *       no longer follows it. Older loads keep each Pitch 2 depth's reach
	 *       at source 1 ({@link #pitch2From14}) and get Sub × √(1 − Mix), the
	 *       level it had. Not kept: two sources stacked on Pitch 2 (they added
	 *       ratios, now octaves), depths below about −94 % (they went down to
	 *       0 Hz, now −4 octaves), and a sub under a modulated mix.</li>
	 *   <li>16 — an engine per oscillator: {@link P#OSC2_MODE} (older patches:
	 *       OSC 1's, {@code OSC_MODE}, which was both), and string 1's Damping
	 *       moved from {@code OSC2_WAVE} to {@link P#EXC1_DAMPING}.</li>
	 *   <li>17 — the matrix's PW n column moves an Exciter's Position
	 *       (ExciterOscillator); it did nothing there. Depths an older patch
	 *       has left in it go to neutral where oscillator n is an Exciter.</li>
	 *   <li>18 — a sixth engine, Granular, appended: {@code OSC_MODE} and
	 *       {@code OSC2_MODE} step in fifths (n/5, were n/4). Older loads
	 *       keep their engines ({@link #modeFrom17}); the steps before read
	 *       the five-engine value ({@link #modeBefore18}).</li>
	 *   <li>19 — the mix faders (OSC 1·2, Filter 1·2) follow a sine / cosine
	 *       law, {@link P#mixGain}, instead of √pos: stored positions move
	 *       so the gains stay ({@link #mixFrom18}).</li>
	 *   <li>20 — Additive's and FM's shared Decay became each oscillator's
	 *       Contour (decay … static … swell, {@code Contour}): both get the
	 *       old Decay at the same time ({@code Contour.fromDecay}), off =
	 *       static. Shimmer and FM Key split per oscillator the same way.</li>
	 *   <li>21 — the Chorus's Ensemble switch became its Type: Sweep,
	 *       Ensemble, Flanger at 0, ½, 1 ({@link P#CHORUS_TYPE}). A switch
	 *       that was on is ½, Ensemble.</li>
	 *   <li>22 — a seventh engine, West, appended: {@code OSC_MODE} and
	 *       {@code OSC2_MODE} step in sixths (n/6, were n/5); older loads keep
	 *       their engines ({@link #modeFrom21}).</li>
	 *   <li>23 — the modulation grid (174 cells) became 12 routing slots
	 *       (ModMatrix, patches/MODMATRIX.md): every cell with an effect is a
	 *       slot, in column order, the deepest 12 kept; LFO and Turing depths
	 *       turned over where the grid ran against the shape's name and the
	 *       bars, the plain-curve cells on the quartic one, Pitch All
	 *       (linear) and Pitch 2's LFOs and Turing (unipolar) on the
	 *       exponential pitch law, their constant half a shift of OSC 2's
	 *       Tune ({@link GridSlots#toSlots}).</li>
	 *   <li>24 — an eighth engine, Modal, appended: {@code OSC_MODE} and
	 *       {@code OSC2_MODE} step in sevenths (n/7, were n/6); older loads
	 *       keep their engines ({@link #modeFrom23}).</li>
	 *   <li>25 — Off appended (an oscillator a sound doesn't need): engine
	 *       values in eighths (n/8, were n/7), {@link #modeFrom24}.</li>
	 *   <li>26 — OSC 2's Modal Damping turned round (up = more damping) after
	 *       patches had been saved with the old default, .7 (now a 0.3 s thud):
	 *       .3, as long as the patch doesn't play it (OSC 2 isn't Modal).</li>
	 *   <li>27 — a level per oscillator instead of the mix and Gain, and the VA
	 *       subs' levels on the same law, no longer times Gain
	 *       ({@link OscLevels#from26}).</li>
	 *   <li>28 — Granular's samples are matched in loudness (sample.Loudness):
	 *       the quieter ones play up to 12 dB louder. Older loads get the
	 *       oscillator's level that much lower ({@link #sampleBoostFrom27}).</li>
	 *   <li>29 — Choke at 0 (Modal on OSC 2 with OSC 1 as exciter) is Free, no
	 *       limit on the held ring; older loads at 0 get a hair above it, the
	 *       10 ¢ it was.</li>
	 *   <li>30 — a synced envelope loop lasts the note values of Attack and
	 *       Decay together ({@link #syncedAttackFrom29}).</li>
	 * </ul>
	 */
	public static final int CURRENT_PATCH_VERSION = 30;

	/** What the last format 23 conversion did (the load's notice, the audit). */
	public static volatile GridSlots.Report lastMigration = null;

	/** Brings a patch's assembled parameter values (defaults + its own) from
	 * {@code version} up to {@link #CURRENT_PATCH_VERSION}; {@code samples}:
	 * the patch's, by file name. */
	static void migrate(final float[] v, final int version, final String[] samples) {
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
			if (isExciterBefore11(v[P.OSC_MODE])) {
				// Wave 2 did nothing in Exciter mode
				v[P.MOD_WAVE2_AMOUNT] = v[P.MOD_WAVE1_AMOUNT];
			}
		}
		if (version < 5) {
			// was rate = 40 v² halvings/s per octave of partial number
			final float old = v[P.ADD_DECAY_V19];
			v[P.ADD_DECAY_V19] = AdditiveOscillator.decayValue(40f * old * old);
		}
		if (version < 6) {
			v[P.OSC1_WAVE_SET] = waveSetFrom7(v[P.OSC1_WAVE_SET]);
			v[P.OSC2_WAVE_SET] = waveSetFrom7(v[P.OSC2_WAVE_SET]);
		}
		if (version < 7) {
			ringFromV6(v);
		}
		if (version < 8) {
			// at 0 the reverb is silent: keep the default room for whoever turns it up
			final float knob = v[P.REVERB_ONE_KNOB];
			if (knob > 0) {
				v[P.REVERB_SIZE] = knob;
				v[P.REVERB_DAMP] = 1f - .9f * knob;
			}
		}
		if (version < 9) {
			// Amount was wet = v^0.7, now v²: the same wet level
			v[P.REVERB_ONE_KNOB] = reverbAmountFrom8(v[P.REVERB_ONE_KNOB]);
		}
		if (version < 10) {
			// Chorus and Delay Amount were wet = v, now v²: the same wet level
			v[P.CHORUS_DEPTH] = wetFrom9(v[P.CHORUS_DEPTH]);
			v[P.DELAY_WET] = wetFrom9(v[P.DELAY_WET]);
		}
		if (version < 11) {
			// the steps above read the four-engine value
			v[P.OSC_MODE] = modeFrom10(v[P.OSC_MODE]);
		}
		if (version < 12 && modeBefore18(v[P.OSC_MODE]) == P.OscillatorMode.EXITER) {
			// the Exciter's output went up ×4 (P.EXCITER_OUTPUT_TRIM); master
			// gain is Volume⁴, so Volume × 4^-¼ keeps the patch's level
			v[P.VOLUME] *= EXCITER_VOLUME_FROM_11;
		}
		if (version < 13) {
			formantFrom12(v);
		}
		if (version < 14) {
			v[P.OSC_SUB_DIVIDE] = v[P.OSC_SUB_DIVIDE] > 0 ? 2f / 3f : 0f;
		}
		// after the others: earlier steps (ringFromV6) write Pitch 2 depths in the old law
		if (version < 15) {
			for (final int cell : PITCH2_CELLS) {
				// an LFO's swing is its depth times its Amount: keep the swing's reach
				final float amount = cell == P.MOD_PITCH2_AMOUNT ? v[P.MOD_AMOUNT_BASE]
						: cell == P.MOD_LFO2_PITCH2_AMOUNT ? v[P.LFO2_AMOUNT_BASE] : 1f;
				v[cell] = pitch2From14(v[cell], amount);
			}
			// the sub was scaled by OSC 1's share of the mix, √(1 − mix)
			final float mix = Math.max(0f, Math.min(1f, v[P.OSC_1_2_MIX]));
			v[P.OSC_SUB_VOLUME] *= (float) Math.sqrt(1 - mix);
		}
		if (version < 16) {
			// the steps above read OSC_MODE as both oscillators' engine
			v[P.OSC2_MODE] = v[P.OSC_MODE];
			v[P.EXC1_DAMPING] = v[P.OSC2_WAVE];
		}
		if (version < 17) {
			// the PW columns began to move the Exciter's Position
			neutralIfExciter(v, P.OSC_MODE, ADD_COLUMNS[1]);
			neutralIfExciter(v, P.OSC2_MODE, ADD_COLUMNS[3]);
		}
		if (version < 18) {
			// last: the steps above read the five-engine value
			v[P.OSC_MODE] = modeFrom17(v[P.OSC_MODE]);
			v[P.OSC2_MODE] = modeFrom17(v[P.OSC2_MODE]);
		}
		if (version < 19) {
			v[P.OSC_1_2_MIX] = mixFrom18(v[P.OSC_1_2_MIX]);
			v[P.FILTER_PARALLEL_MIX] = mixFrom18(v[P.FILTER_PARALLEL_MIX]);
		}
		if (version < 20) {
			v[P.ADD1_CONTOUR] = v[P.ADD2_CONTOUR] = Contour.fromDecay(v[P.ADD_DECAY_V19]);
			v[P.FM1_CONTOUR] = v[P.FM2_CONTOUR] = Contour.fromDecay(v[P.FM_DECAY_V19]);
			v[P.ADD2_SHIMMER] = v[P.ADD1_SHIMMER];
			v[P.FM2_KEY] = v[P.FM1_KEY];
		}
		if (version < 21) {
			v[P.CHORUS_TYPE] = v[P.CHORUS_TYPE] > 0 ? P.ChorusType.ENSEMBLE.value() : P.ChorusType.SWEEP.value();
		}
		if (version < 22) {
			// the steps above read the engine values of their own format
			v[P.OSC_MODE] = modeFrom21(v[P.OSC_MODE]);
			v[P.OSC2_MODE] = modeFrom21(v[P.OSC2_MODE]);
		}
		if (version < 24) {
			// before the format 23 step: it reads the engines with today's count
			v[P.OSC_MODE] = modeFrom23(v[P.OSC_MODE]);
			v[P.OSC2_MODE] = modeFrom23(v[P.OSC2_MODE]);
		}
		if (version < 25) {
			// also before the format 23 step
			v[P.OSC_MODE] = modeFrom24(v[P.OSC_MODE]);
			v[P.OSC2_MODE] = modeFrom24(v[P.OSC2_MODE]);
		}
		if (version < 26 && P.selectedOscillatorMode(v[P.OSC2_MODE]) != P.OscillatorMode.MODAL
				&& Math.abs(v[P.MODAL2_DAMPING] - .7f) < 1e-4f) {
			v[P.MODAL2_DAMPING] = .3f;
		}
		lastMigration = null;
		if (version < 23) {
			// reads the grid as format 22 has it (the engines as today's)
			final GridSlots.Report r = GridSlots.toSlots(v);
			lastMigration = r;
			if (r.dropped > 0) {
				log.warn("Patch format 23: {} ({})", r.notice(), String.join("; ", r.lines));
			}
		}
		if (version < 27) {
			OscLevels.from26(v);
		}
		if (version < 28) {
			sampleBoostFrom27(v, samples);
		}
		if (version < 29 && Math.round(v[P.MODAL2_EXCITER] * ModalOscillator.EXT) == ModalOscillator.EXT
				&& ModalOscillator.isFree(v[P.MODAL2_META])) {
			v[P.MODAL2_META] = .001f;
		}
		if (version < 30) {
			syncedAttackFrom29(v);
		}
	}

	/** Version 29 → 30: a synced loop lasted the Decay's note value, with the
	 * Attack a time in it. The loop stays as long: Attack and Decay become the
	 * two note values that add up to it, the rise nearest to the old one (at
	 * 120 BPM). A rise under two thirds of the shortest value, a pluck, gets
	 * the bottom step, and Decay stays. */
	private static void syncedAttackFrom29(final float[] v) {
		for (final EnvelopeParamConfig c : new EnvelopeParamConfig[] {P.ENV_CONF_AMP, P.ENV_CONF_FILTER1,
				P.ENV_CONF_FILTER2, P.ENV_CONF_MOD_ENV, P.ENV_CONF_MOD_ENV2}) {
			if (v[c.indexLoop] <= 0 || v[c.indexSync] <= 0) continue;
			final double rise = EnvADSR.riseMillis(v[c.indexA]) / 500;
			int attack = -1, decay = NoteValues.loopIndex(v[c.indexD]);
			final float loop = NoteValues.BEATS[decay];
			if (rise >= NoteValues.BEATS[0] * 2 / 3) {
				double nearest = Double.MAX_VALUE;
				for (int a = 0; a < NoteValues.COUNT; a++) {
					for (int d = 0; d < NoteValues.COUNT; d++) {
						final double off = Math.abs(Math.log(NoteValues.BEATS[a] / rise));
						if (Math.abs(NoteValues.BEATS[a] + NoteValues.BEATS[d] - loop) < 1e-3 && off < nearest) {
							nearest = off;
							attack = a;
							decay = d;
						}
					}
				}
			}
			v[c.indexA] = NoteValues.risePosition(attack);
			v[c.indexD] = decay / (float) (NoteValues.COUNT - 1);
		}
	}

	/**
	 * Version 27 → 28: a Granular's sample is raised by its boost, so its
	 * level goes down by as much. Where OSC 2 hears OSC 1's Granular, what it
	 * hears keeps its strength too: under Ringmod (plain · (1 − r) + ring · r)
	 * by r and OSC 2's level together, as Modal's exciter by OSC 2's level,
	 * as West's modulator by the Index (its square law; only about right,
	 * the modulator is clamped, and West's AM, which hears it too, gets
	 * stronger). Not kept: the reach of slots on these (Level 1 / 2,
	 * Ringmod), and a crossfade slot (OSC 1·2) between two samples raised
	 * differently.
	 */
	private static void sampleBoostFrom27(final float[] v, final String[] samples) {
		final P.OscillatorMode osc1 = P.selectedOscillatorMode(v[P.OSC_MODE]), osc2 = P.selectedOscillatorMode(v[P.OSC2_MODE]);
		if (osc2 == P.OscillatorMode.GRANULAR) {
			v[P.OSC2_LEVEL] *= quarter(1 / SampleLibrary.boostOf(samples[1]));
		}
		if (osc1 != P.OscillatorMode.GRANULAR) return;
		final float boost = SampleLibrary.boostOf(samples[0]);
		v[P.OSC1_LEVEL] *= quarter(1 / boost);
		if (osc2 == P.OscillatorMode.MODAL && Math.round(v[P.MODAL2_EXCITER] * ModalOscillator.EXT) == ModalOscillator.EXT) {
			v[P.OSC2_LEVEL] *= quarter(1 / boost);
		}
		if (osc2 == P.OscillatorMode.WEST && v[P.WEST2_MODSRC] > 0) {
			v[P.WEST2_INDEX] *= (float) Math.sqrt(1 / boost);
		}
		final float ring = Math.max(0, Math.min(1, v[P.OSC2_AM]));
		final float parts = ring + boost * (1 - ring);
		if (ring > 0) {
			v[P.OSC2_AM] = ring / parts;
			v[P.OSC2_LEVEL] *= quarter(parts / boost);
		}
	}

	/** A gain as a factor of a level's fader (v⁴). */
	private static float quarter(final float gain) {
		return (float) Math.sqrt(Math.sqrt(gain));
	}

	/** After a load: says so on the patch button when routings didn't fit into the slots. */
	private static void migrationNotice(final String name) {
		final GridSlots.Report r = lastMigration;
		lastMigration = null;
		if (r != null && r.notice() != null) {
			SynthPi.uiMessage(name + ": " + r.notice() + ".");
			ControlMessageDispatcher.INSTANCE.sendToAll("/patch/notice=" + r.notice());
		}
	}

	/** Version 18 → 19 mix position: sin(π/2 · p') = √p, so both sources keep
	 * their gains; 0, ½ and 1 stay where they are. */
	static float mixFrom18(final float v) {
		final double p = Math.max(0, Math.min(1, v));
		return (float) (Math.asin(Math.sqrt(p)) * 2 / Math.PI);
	}

	private static void neutralIfExciter(final float[] v, final int mode, final int[] cells) {
		if (modeBefore18(v[mode]) == P.OscillatorMode.EXITER) {
			for (final int cell : cells) v[cell] = .5f;
		}
	}

	/** the matrix cells of Pitch 2, one per source */
	private static final int[] PITCH2_CELLS = {
		P.MOD_PITCH2_AMOUNT, P.MOD_LFO2_PITCH2_AMOUNT, P.MOD_TURING_PITCH2_AMOUNT,
		P.MOD_ENV1_PITCH2_AMOUNT, P.MOD_ENV2_PITCH2_AMOUNT, P.MOD_PRESS_PITCH2_AMOUNT,
		P.MOD_KEY_PITCH2_AMOUNT, P.MOD_WHEEL_PITCH2_AMOUNT,
	};

	/**
	 * Version 14 → 15 Pitch 2 depth. A depth d (VALXC, signed quartic) moved
	 * OSC 2 to 1 + a · d at the source's top, a its LFO's Amount (1 for the
	 * other sources); now to 2^(PITCH2_OCTAVES · a · d'). d' keeps that ratio,
	 * clamped to ±1 (−4 octaves where the old one reached 0 Hz). A square LFO
	 * keeps its interval; values in between move to the exponential law.
	 */
	static float pitch2From14(final float v, final float amount) {
		final double c = 2.0 * v - 1.0;
		final double d = Math.copySign(c * c * c * c, c);
		final double a = Math.max(1e-3, Math.min(1, amount));
		final double ad = a * d;
		final double oct = ad > -1 ? Math.log(1 + ad) / Math.log(2) / a : -P.PITCH2_OCTAVES;
		final double d2 = Math.max(-1, Math.min(1, oct / P.PITCH2_OCTAVES));
		return (float) (.5 + Math.copySign(Math.pow(Math.abs(d2), .25), d2) / 2);
	}

	/** The matrix cells of each oscillator's Wave and PW columns (Additive's
	 * two picks, the Exciter's Excite and Position),
	 * {osc 1 wave, osc 1 pw, osc 2 wave, osc 2 pw}, in the order LFO, LFO 2,
	 * Turing (bipolar sources), Env 1, Env 2, pressure, key, velocity, wheel. */
	private static final int[][] ADD_COLUMNS = {
		{ P.MOD_WAVE1_AMOUNT, P.MOD_LFO2_WAVE1_AMOUNT, P.MOD_TURING_WAVE1_AMOUNT, P.MOD_ENV1_WAVE_AMOUNT, P.MOD_ENV2_WAVE1_AMOUNT,
			P.MOD_PRESS_WAVE1_AMOUNT, P.MOD_KEY_WAVE1_AMOUNT, P.MOD_VEL_WAVE1_AMOUNT, P.MOD_WHEEL_WAVE1_AMOUNT },
		{ P.MOD_PW1_AMOUNT, P.MOD_LFO2_PW1_AMOUNT, P.MOD_TURING_PW1_AMOUNT, P.MOD_ENV1_PW1_AMOUNT, P.MOD_ENV2_PW1_AMOUNT,
			P.MOD_PRESS_PW1_AMOUNT, P.MOD_KEY_PW1_AMOUNT, P.MOD_VEL_PW1_AMOUNT, P.MOD_WHEEL_PW1_AMOUNT },
		{ P.MOD_WAVE2_AMOUNT, P.MOD_LFO2_WAVE2_AMOUNT, P.MOD_TURING_WAVE2_AMOUNT, P.MOD_ENV1_WAVE2_AMOUNT, P.MOD_ENV2_WAVE2_AMOUNT,
			P.MOD_PRESS_WAVE2_AMOUNT, P.MOD_KEY_WAVE2_AMOUNT, P.MOD_VEL_WAVE2_AMOUNT, P.MOD_WHEEL_WAVE2_AMOUNT },
		{ P.MOD_PW2_AMOUNT, P.MOD_LFO2_PW2_AMOUNT, P.MOD_TURING_PW2_AMOUNT, P.MOD_ENV1_PW2_AMOUNT, P.MOD_ENV2_PW2_AMOUNT,
			P.MOD_PRESS_PW2_AMOUNT, P.MOD_KEY_PW2_AMOUNT, P.MOD_VEL_PW2_AMOUNT, P.MOD_WHEEL_PW2_AMOUNT },
	};
	/** the first three sources of a column swing both ways */
	private static final int ADD_BIPOLAR = 3;
	/** the additive matrix pick that is Formant (round(v · 5)) */
	private static final int ADD_DEST_FORMANT = 2;

	/**
	 * Version 12 → 13 additive formant. Old centre: partial k = 2^(5v); now
	 * partial 1 + v · 23. Formant moves to the same k (past 24 to the top).
	 * A matrix depth d on a Formant column (Additive patches only: the cells
	 * are the Wave / PW columns of the other engines) reached k · 2^(5d);
	 * now it is a linear d' · 23 partials. A one-way source keeps its far
	 * end, a bipolar one (LFO, LFO 2, Turing) its span from low to high.
	 * Env 1 / 2 on the PW columns are linear depths (VALC), the rest
	 * quartic (VALXC). Focus stays: its depth is the same, the width now
	 * counts in partials (close at the centres the bank uses).
	 */
	static void formantFrom12(final float[] v) {
		final int[] formant = { P.ADD1_FORMANT, P.ADD2_FORMANT };
		final int[] wDest = { P.ADD1_WAVE_DEST, P.ADD2_WAVE_DEST };
		final int[] pDest = { P.ADD1_PW_DEST, P.ADD2_PW_DEST };
		final boolean additive = modeBefore18(v[P.OSC_MODE]) == P.OscillatorMode.ADDITIVE;
		final int top = AdditiveOscillator.FORMANT_TOP - 1;
		for (int o = 0; o < 2; o++) {
			final double k = Math.pow(2, 5 * v[formant[o]]);
			v[formant[o]] = (float) Math.min(1, (k - 1) / top);
			if (!additive) continue;
			for (int col = 0; col < 2; col++) {
				final float dest = col == 0 ? v[wDest[o]] : v[pDest[o]];
				if (Math.round(dest * 5) != ADD_DEST_FORMANT) continue;
				final int[] cells = ADD_COLUMNS[o * 2 + col];
				for (int c = 0; c < cells.length; c++) {
					final int cell = cells[c];
					if (Math.abs(v[cell] - .5f) <= 1e-4f) continue;
					final boolean linear = col == 1 && (c == 3 || c == 4);
					final double d = linear ? (v[cell] - .5) * 2 : xc(v[cell]);
					final double up = Math.pow(2, 5 * Math.abs(d));
					final double reach = c < ADD_BIPOLAR
							? k * (up - 1 / up) / 2   // half the span low … high
							: k * (up - 1);           // the far end
					final double nd = Math.signum(d) * reach / top;
					v[cell] = linear ? (float) (.5 + Math.max(-1, Math.min(1, nd)) / 2) : fromXc(nd);
				}
			}
		}
	}

	/** Volume factor of an Exciter patch from format 11 or older: 4^-¼. */
	static final float EXCITER_VOLUME_FROM_11 = (float) Math.pow(P.EXCITER_OUTPUT_TRIM, -0.25);

	/** A format-10 OSC_MODE (four engines, n/3) as today's (n/4, FM appended). */
	static float modeFrom10(final float oldVal) {
		return Math.round(oldVal * 3) / 4f;
	}

	/** A format-17 engine value (five engines, n/4) as today's (n/5, Granular appended). */
	static float modeFrom17(final float oldVal) {
		return Math.round(oldVal * 4) / 5f;
	}

	/** A format-18-to-21 engine value (six engines, n/5) as today's (n/6, West appended). */
	static float modeFrom21(final float oldVal) {
		return Math.round(Math.max(0, Math.min(1, oldVal)) * 5) / 6f;
	}

	/** A format-22-or-23 engine value (seven engines, n/6) as today's (n/7, Modal appended). */
	static float modeFrom23(final float oldVal) {
		return Math.round(Math.max(0, Math.min(1, oldVal)) * 6) / 7f;
	}

	/** A format-24 engine value (eight engines, n/7) as today's (n/8, Off appended). */
	static float modeFrom24(final float oldVal) {
		return Math.round(Math.max(0, Math.min(1, oldVal)) * 7) / 8f;
	}

	/** The engine of a format-11-to-17 engine value (five engines, n/4):
	 * the migration steps before 18 read it. */
	static P.OscillatorMode modeBefore18(final float oldVal) {
		return P.OscillatorMode.values()[Math.max(0, Math.min(4, Math.round(oldVal * 4)))];
	}

	/** Whether a format-10-or-older OSC_MODE (four engines) is the Exciter. */
	private static boolean isExciterBefore11(final float oldVal) {
		return Math.round(oldVal * 3) == 3;
	}

	/** A format-8 reverb Amount (wet = v^0.7) as today's (wet = v²). */
	public static float reverbAmountFrom8(final float v) {
		return v <= 0 ? 0 : (float) Math.pow(v, 0.35);
	}

	/** A format-9 Chorus or Delay Amount (wet = v) as today's (wet = v²). */
	public static float wetFrom9(final float v) {
		return v <= 0 ? 0 : (float) Math.sqrt(v);
	}

	/** Matrix routings to Ring that sum linearly into Pitch 2, as
	 * {ring, pitch 2} cells (Env 1's Ring depth is VALC, the rest VALXC). */
	private static final int[][] RING_TO_PITCH2_LINEAR = {
		{ P.MOD_ENV1_AM_AMOUNT, P.MOD_ENV1_PITCH2_AMOUNT },
		{ P.MOD_ENV2_RING_AMOUNT, P.MOD_ENV2_PITCH2_AMOUNT },
		{ P.MOD_PRESS_RING_AMOUNT, P.MOD_PRESS_PITCH2_AMOUNT },
		{ P.MOD_KEY_RING_AMOUNT, P.MOD_KEY_PITCH2_AMOUNT },
		{ P.MOD_WHEEL_RING_AMOUNT, P.MOD_WHEEL_PITCH2_AMOUNT },
	};
	/** The same for the bipolar sources (LFO, LFO 2, Turing), whose Pitch 2
	 * depth d adds d/2 · (s + 1): unipolar, so they also raise the pitch. */
	private static final int[][] RING_TO_PITCH2_HALF = {
		{ P.MOD_LFO_RING_AMOUNT, P.MOD_PITCH2_AMOUNT },
		{ P.MOD_LFO2_RING_AMOUNT, P.MOD_LFO2_PITCH2_AMOUNT },
		{ P.MOD_TURING_RING_AMOUNT, P.MOD_TURING_PITCH2_AMOUNT },
	};
	/** each bipolar source's Amount (its offset scales with it; Turing has none) */
	private static final int[] RING_TO_PITCH2_HALF_AMOUNT = { P.MOD_AMOUNT_BASE, P.LFO2_AMOUNT_BASE, -1 };

	/**
	 * Version 6 → 7 ring mod. Old: with Ringmod {@code a} above 0, OSC 2 ran
	 * at {@code 4·(a + Σ mᵢ·sᵢ)} times its tuned pitch and put out only
	 * OSC 1 × OSC 2. That is the tuned pitch times {@code 4a} times
	 * {@code 1 + Σ (mᵢ/a)·sᵢ}: the first into Tune / Fine, the second into
	 * Pitch 2 where the cell is free. A bipolar source's Pitch 2 adds an
	 * offset too (times its Amount, the wheel at 0), so all depths are
	 * scaled by {@code K = 1/(1 − Σ aᵢ·amountᵢ)}
	 * over those sources and the pitch lowered by K. Depths past ±1 are
	 * clamped. Velocity has no Pitch 2 and the Exciter
	 * ignored matrix Ring: those routings stay (now on the depth). Patches
	 * with Ringmod at 0 are unchanged.
	 */
	static void ringFromV6(final float[] v) {
		final float am = v[P.OSC2_AM];
		if (!(am > 0)) return;
		final boolean exciter = isExciterBefore11(v[P.OSC_MODE]);
		double k = 1;
		if (!exciter) {
			double half = 0;
			for (int i = 0; i < RING_TO_PITCH2_HALF.length; i++) {
				final int[] c = RING_TO_PITCH2_HALF[i];
				final int amt = RING_TO_PITCH2_HALF_AMOUNT[i];
				if (movable(v, c)) half += xc(v[c[0]]) / am * (amt < 0 ? 1 : v[amt]);
			}
			if (half < .9) { // else too deep to fit: they stay on Ring
				k = 1 / (1 - half);
				for (int[] c : RING_TO_PITCH2_HALF) {
					if (movable(v, c)) {
						v[c[1]] = fromXc(2 * k * xc(v[c[0]]) / am);
						v[c[0]] = .5f;
					}
				}
			}
			for (int[] c : RING_TO_PITCH2_LINEAR) {
				if (movable(v, c)) {
					final double m = c[0] == P.MOD_ENV1_AM_AMOUNT ? (v[c[0]] - .5) * 2 : xc(v[c[0]]);
					v[c[1]] = fromXc(k * m / am);
					v[c[0]] = .5f;
				}
			}
		}
		// the ratio (and K) into Tune / Fine
		final double cents = Math.round((v[P.OSC2_TUNING] - .5) * 2 * 24) * 100
				+ xc(v[P.OSC2_TUNING_FINE]) * 100
				+ 1200 * Math.log(4 * am / k) / Math.log(2);
		final long st = Math.max(-24, Math.min(24, Math.round(cents / 100)));
		final double fine = Math.max(-100, Math.min(100, cents - st * 100));
		v[P.OSC2_TUNING] = .5f + st / 48f;
		v[P.OSC2_TUNING_FINE] = fromXc(fine / 100);
		v[P.OSC2_AM] = 1;
		v[P.OSC2_SYNC] = 0; // was ignored while ring modulating
	}

	/** a Ring routing set, and its Pitch 2 cell free */
	private static boolean movable(final float[] v, final int[] cell) {
		return Math.abs(v[cell[0]] - .5f) > 1e-4f && Math.abs(v[cell[1]] - .5f) <= 1e-4f;
	}

	/** VALXC of a raw value: centred, signed quartic */
	private static double xc(final float val) {
		final double c = (val - .5) * 2;
		return Math.signum(c) * c * c * c * c;
	}

	/** raw value with VALXC {@code x} (clamped to ±1) */
	private static float fromXc(final double x) {
		final double c = Math.min(1, Math.abs(x));
		return (float) (.5 + Math.signum(x) * Math.sqrt(Math.sqrt(c)) / 2);
	}

	/** A Wave Set value of the 7-set layout as the same set in the 8-set one,
	 * at the same place inside its slot (0 stays 0). */
	static float waveSetFrom7(final float old) {
		final int set = Math.max(0, Math.min(6, (int) (old * 7)));
		float v = old * 7f / 8f;
		if ((int) (v * 8) != set) v = (set + .5f) / 8f; // rounding at a slot edge
		return v;
	}

	private static JSONObject createJSONFromCurrentPatch(String name, String[] tags) {
		JSONObject preset = new JSONObject();
		preset.put(K.PATCH_NAME.key(), name);
		preset.put(K.PATCH_TAGS.key(), new JSONArray(Arrays.asList(tags)));
		preset.put(K.PATCH_DATE.key(), System.currentTimeMillis());
		preset.put("version", CURRENT_PATCH_VERSION);
		JSONArray params = new JSONArray();
		for (int i=0; i<P.PARAM_STORE_SIZE;i++) {
			if (P.OSC_PATH[i]!=null) { // only performance parameters
				JSONObject param = new JSONObject();
				param.put(K.PATCH_PARAM_INDEX.key(), i);
				// the mod wheel is played, not part of the sound: stored at 0
				// (the screen's Mod stays where it is left)
				param.put(K.PATCH_PARAM_VAL.key(), i == P.MOD_WHEEL ? 0f : P.VAL[i]);
				params.put(param);
			}
		}
		preset.put(K.PATCH_PARAMS_LIST.key(), params);
		// the samples of the oscillators that play one
		if (P.isGranular(1) || P.isGranular(2)) {
			final JSONArray samples = new JSONArray();
			for (int osc = 1; osc <= 2; osc++) samples.put(P.isGranular(osc) ? SampleLibrary.selected(osc) : "");
			preset.put(K.PATCH_SAMPLES.key(), samples);
		}
		return preset;
	}

	/** No samples: the fallback on both oscillators. */
	static final String[] NO_SAMPLES = { "", "" };

	/** A stored patch's samples, by file name ({@link #NO_SAMPLES} without any). */
	public static String[] samplesOf(JSONObject p) {
		final JSONArray a = p.optJSONArray(K.PATCH_SAMPLES.key());
		if (a == null) return NO_SAMPLES;
		return new String[] { a.optString(0, ""), a.optString(1, "") };
	}

	/** Gives each oscillator its sample (SampleLibrary loads what it hasn't yet). */
	public static void applySamples(final String[] samples) {
		SampleLibrary.select(1, samples[0]);
		SampleLibrary.select(2, samples[1]);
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
	
	/*
	 * Banks (patches/BANKING.md). A bank holds 128 slots; MIDI Bank Select
	 * (CC 0) numbers them: 0-3 are the factory banks F1-F4, 4-11 the user
	 * banks U1-U8. Patches store their bank as F/U number (1-based, factory
	 * patches without one are in F1) and their slot as the program number.
	 */
	public static final int FACTORY_BANKS = 4;
	public static final int USER_BANKS = 8;
	public static final int BANK_SLOTS = 128;

	/** MIDI bank the next program change uses: set by Bank Select and by
	 * loading a patch, kept in recent.json. */
	private static volatile int currentBank = 0;

	/** Bank Select (CC 0): latched until the next program change. */
	public static void selectBank(int midiBank) {
		currentBank = Math.max(0, Math.min(127, midiBank));
	}

	/** A slot as shown: "F1·13", "U2·7", counted from 1 unless Settings' Program
	 * Numbers From 0 is on ({@code slot} is the program number). The web UI has
	 * its own copy (banks.js), from the raw numbers. */
	public static String slotName(int midiBank, int slot) {
		final String bank = midiBank < FACTORY_BANKS ? "F" + (midiBank + 1)
				: midiBank < FACTORY_BANKS + USER_BANKS ? "U" + (midiBank - FACTORY_BANKS + 1)
				: "Bank " + (midiBank + 1);
		return bank + "·" + (P.PROGRAM_FROM_0 ? slot : slot + 1);
	}

	/** The loaded patch, if the list still has it at its id under its name:
	 * {user ? 1 : 0, index}, else null (init, random, deleted, list changed). */
	private static int[] loadedPatch(PatchLists l) {
		final String id = P.LAST_LOADED_PATCH_ID;
		if (id == null || id.length() < 2) {
			return null;
		}
		final boolean user = id.charAt(0) == 'u';
		final Patch[] in = user ? l.user : id.charAt(0) == 'f' ? l.factory : null;
		final int ix;
		try {
			ix = Integer.parseInt(id.substring(1));
		} catch (NumberFormatException e) {
			return null;
		}
		if (in == null || ix < 0 || ix >= in.length || in[ix] == null || !in[ix].name.equals(P.LAST_LOADED_PATCH_NAME)) {
			return null;
		}
		return new int[] { user ? 1 : 0, ix };
	}

	/** Where the loaded patch sits, "midibank slot", or "-" (none):
	 * /patch/slot for the patch button and the bank view. */
	public static String loadedPlace() {
		final PatchLists l = patchLists();
		final int[] at = loadedPatch(l);
		if (at == null) {
			return "-";
		}
		final Patch p = (at[0] == 1 ? l.user : l.factory)[at[1]];
		final int bank = midiBankOf(p, at[0] == 1);
		return bank >= 0 && p.slot >= 0 ? bank + " " + p.slot : "-";
	}

	/** The MIDI bank of a patch, or -1 (a user patch not given a slot yet). */
	private static int midiBankOf(Patch p, boolean user) {
		if (!user) {
			return Math.max(1, p.bank) - 1;
		}
		return p.bank >= 1 ? FACTORY_BANKS + p.bank - 1 : -1;
	}

	/**
	 * Program change: loads the patch in that slot of the current bank. An
	 * empty slot (or a bank that does not exist) leaves the sound as it is
	 * and says so. Returns whether a patch was loaded.
	 */
	public static boolean loadPatchFromProgramNumber(int programNo) {
		final int bank = currentBank;
		final PatchLists l = patchLists();
		final boolean user = bank >= FACTORY_BANKS;
		final Patch[] list = user ? l.user : l.factory;
		for (int i = 0; i < list.length; i++) {
			final Patch p = list[i];
			if (p != null && p.slot == programNo && midiBankOf(p, user) == bank) {
				return loadPatchWithId((user ? "u" : "f") + i);
			}
		}
		final String where = slotName(bank, programNo);
		log.info("Program change: {} is empty", where);
		SynthPi.uiMessage(where + " is empty");
		ControlMessageDispatcher.INSTANCE.sendToAll("/patch/empty=" + bank + " " + programNo);
		return false;
	}

	/** One patch, parameters pre-parsed so loading touches no JSON. */
	private static final class Patch {
		final String name;
		/** factory 1-4 (0 = none: F1) or user 1-8 (0 = none yet) */
		final int bank;
		/** slot in the bank = MIDI program number, or -1 (no slot) */
		final int slot;
		/** hand-set tags, normalised (PatchTags) */
		final String[] tags;
		/** tags derived from the values: engine, Mono, Glide */
		final String[] auto;
		final int version;
		final int[] index;
		final float[] val;
		/** each oscillator's sample by file name, "" for none */
		final String[] samples;

		Patch(JSONObject p) {
			name = p.getString(K.PATCH_NAME.key());
			bank = p.optInt(K.PATCH_BANK.key(), 0);
			slot = p.optInt(K.PATCH_SLOT.key(), -1);
			tags = PatchTags.of(p);
			version = p.optInt("version", 1);
			samples = samplesOf(p);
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
			auto = PatchTags.derived(patchValues(this));
		}
	}

	/**
	 * Factory and user patch lists, sorted (ids are positions in these lists),
	 * parsed once. Loading a patch used to re-read and re-parse both files:
	 * ~110 ms and ~9 MB of garbage per load on the Pi 3B, which slowed the
	 * audio thread right while notes were held. The user list is re-read when
	 * its file changes, and after every save or delete; the factory list when
	 * the factory override ({@link #factoryOverrideFile()}) appears, changes
	 * or goes away.
	 */
	private static final class PatchLists {
		final JSONArray factoryJson, userJson;
		final Patch[] factory, user;
		final long userStamp, factoryStamp;

		PatchLists(JSONArray factoryJson, Patch[] factory, long factoryStamp, JSONArray userJson, long userStamp) {
			this.factoryJson = factoryJson;
			this.factory = factory;
			this.factoryStamp = factoryStamp;
			this.userJson = userJson;
			this.user = parse(userJson);
			this.userStamp = userStamp;
		}
	}

	private static volatile PatchLists patchLists;

	private static PatchLists patchLists() {
		final long stamp = userFileStamp();
		final long fstamp = stampOf(factoryOverrideFile());
		PatchLists l = patchLists;
		if (l != null && l.userStamp == stamp && l.factoryStamp == fstamp) {
			return l;
		}
		synchronized (PresetHandler.class) {
			l = patchLists;
			if (l == null || l.userStamp != stamp || l.factoryStamp != fstamp) {
				final JSONArray factoryJson;
				final Patch[] factory;
				if (l != null && l.factoryStamp == fstamp) {
					factoryJson = l.factoryJson;
					factory = l.factory;
				} else {
					factoryJson = readFactoryPatches();
					factory = parse(factoryJson);
				}
				JSONArray userJson = null;
				long ustamp = stamp;
				try {
					final JSONArray stored = readUserFile();
					userJson = withUserSlots(stored);
					if (userJson != stored) {
						// patches got their bank and slot: keep them
						try {
							writeSafely(userDataFile(), userJson.toString(2));
							ustamp = userFileStamp();
						} catch (IOException e) {
							log.error("Could not write user patch slots", e);
						}
					}
				} catch (FileNotFoundException e) {
					log.warn("No user patches file found!");
				} catch (IOException e) {
					log.error("Could not read the user patches", e);
				}
				l = new PatchLists(factoryJson, factory, fstamp, userJson, ustamp);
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
		return stampOf(userDataFile());
	}

	private static long stampOf(File f) {
		return f.exists() ? f.lastModified() * 31 + f.length() : -1;
	}

	/**
	 * A draft factory bank for auditioning ({@code tools/patches.py stage}):
	 * while this file exists it replaces the bundled factory patches. A new
	 * copy takes effect at the next list or load, without a restart; delete
	 * it to go back to the bundled bank.
	 */
	static File factoryOverrideFile() {
		return new File(PATCH_DIR, "factory-patches.json");
	}

	private static JSONArray readFactoryPatches() {
		final File override = factoryOverrideFile();
		if (override.exists()) {
			JSONArray a = null;
			try (InputStream in = new FileInputStream(override)) {
				a = readContent(in);
			} catch (IOException e) {
				// gone or unreadable: bundled bank
			}
			if (a != null) {
				log.warn("Using factory patch override {} ({} patches); delete it to use the bundled bank", override, a.length());
				return a;
			}
			log.warn("Factory patch override {} unreadable, using the bundled bank", override);
		}
		return readContent(PresetHandler.class.getResourceAsStream("/factory-patches.json"));
	}

	/**
	 * All parameter values of a stored patch (defaults, its values,
	 * migrations), for offline tools such as PatchReport.
	 */
	public static float[] valuesOf(JSONObject patch) {
		return patchValues(new Patch(patch));
	}

	/** Tags derived from a stored patch's values (engine, Mono, Glide). */
	public static String[] autoTagsOf(JSONObject patch) {
		return new Patch(patch).auto;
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

	/** An edited sound that a load, Init or Randomize replaced: one, the
	 * latest. Values as set (TARGET_VAL), the baseline it was edited from
	 * (so it comes back edited, and Save still means its patch), name, tags,
	 * id and bank. */
	private record KeptSound(float[] values, float[] baseline, String[] samples, String[] baselineSamples,
			String name, String[] tags, String id, int bank) {}

	private static volatile KeptSound kept = null;

	/**
	 * Before the sound is replaced (a patch load, a program change, Init,
	 * Randomize): keeps it if it is edited, so the top bar can bring it back.
	 * An unedited sound leaves the kept one as it is, so stepping through
	 * patches doesn't lose it. Not for offline renders or the warm-up.
	 */
	public static synchronized void keepEditedSound() {
		if (!P.isPatchModified()) {
			return;
		}
		kept = new KeptSound(P.TARGET_VAL.clone(), P.PATCH_BASELINE, P.currentSamples(), P.PATCH_BASELINE_SAMPLES, P.LAST_LOADED_PATCH_NAME,
				P.LAST_LOADED_PATCH_TAGS, P.LAST_LOADED_PATCH_ID, currentBank);
	}

	/** The kept edited sound's name, or "" (/patch/kept). */
	public static String keptName() {
		final KeptSound k = kept;
		return k == null ? "" : k.name;
	}

	/** Which sounds play a sample: the stored patches by slot and name ("U1·3
	 * Dust Pad"), and whether the sound now or the kept edited one does. */
	public record SampleUse(List<String> patches, boolean now, boolean kept) {}

	/** How many stored patches play each sample, by file name (the sample
	 * picker's counts). Patches name a sample only where the oscillator is
	 * Granular. */
	public static java.util.Map<String, Integer> sampleUseCounts() {
		final java.util.Map<String, Integer> counts = new java.util.HashMap<>();
		final PatchLists l = patchLists();
		for (Patch[] list : new Patch[][] { l.factory, l.user }) {
			for (Patch p : list) {
				if (p == null) continue;
				for (int i = 0; i < 2; i++) {
					// a patch with the same sample on both oscillators counts once
					if (!p.samples[i].isEmpty() && (i == 0 || !p.samples[1].equals(p.samples[0]))) counts.merge(p.samples[i], 1, Integer::sum);
				}
			}
		}
		return counts;
	}

	/** Every sound that plays the sample {@code name} (before it is deleted). */
	public static SampleUse sampleUse(final String name) {
		final List<String> names = new ArrayList<>();
		final PatchLists l = patchLists();
		for (Patch[] list : new Patch[][] { l.user, l.factory }) {
			final boolean user = list == l.user;
			for (Patch p : list) {
				if (p == null || !(name.equals(p.samples[0]) || name.equals(p.samples[1]))) continue;
				final int bank = midiBankOf(p, user);
				names.add(bank >= 0 && p.slot >= 0 ? slotName(bank, p.slot) + " " + p.name : p.name);
			}
		}
		boolean now = false;
		for (int osc = 1; osc <= 2; osc++) now |= P.isGranular(osc) && SampleLibrary.selected(osc).equals(name);
		boolean inKept = false;
		final KeptSound k = kept;
		if (k != null) {
			for (int osc = 1; osc <= 2; osc++) {
				inKept |= P.selectedOscillatorMode(k.values[osc == 1 ? P.OSC_MODE : P.OSC2_MODE]) == P.OscillatorMode.GRANULAR
						&& name.equals(k.samples[osc - 1]);
			}
		}
		return new SampleUse(names, now, inKept);
	}

	/**
	 * Brings the kept edited sound back, still edited. A swap: the sound it
	 * replaces is kept in its place if that is edited too. Returns whether
	 * there was one.
	 */
	public static synchronized boolean restoreEditedSound() {
		final KeptSound k = kept;
		if (k == null) {
			return false;
		}
		kept = null;
		keepEditedSound();
		P.setAllAtBufferStart(k.values);
		applySamples(k.samples);
		P.PATCH_BASELINE = k.baseline;
		P.PATCH_BASELINE_SAMPLES = k.baselineSamples;
		P.LAST_PATCH_LOAD_NANOS = System.nanoTime();
		P.LAST_LOADED_PATCH_NAME = k.name;
		P.LAST_LOADED_PATCH_TAGS = k.tags;
		P.LAST_LOADED_PATCH_ID = k.id;
		currentBank = k.bank;
		log.debug("Restored edited sound {}", k.name);
		SynthPi.uiMessage("Back to edited sound: " + k.name);
		return true;
	}

	public static boolean loadPatchWithId(String pid) {
		final Patch patch = findPatch(pid);
		if (patch == null) {
			return false;
		}
		keepEditedSound();
		P.setAllAtBufferStart(patchValues(patch));
		migrationNotice(patch.name);
		applySamples(patch.samples);
		P.markPatchClean();
		P.LAST_PATCH_LOAD_NANOS = System.nanoTime();
		P.LAST_LOADED_PATCH_NAME = patch.name;
		P.LAST_LOADED_PATCH_TAGS = patch.tags;
		P.LAST_LOADED_PATCH_ID = pid;
		// the next program change stays in this patch's bank
		final int bank = midiBankOf(patch, pid.charAt(0) == 'u');
		if (bank >= 0) {
			currentBank = bank;
		}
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
		migrate(v, patch.version, patch.samples);
		return v;
	}

	/** Number of factory and user patches ({@link #forEachPatchQuietly} visits each). */
	public static int patchCount() {
		final PatchLists l = patchLists();
		int n = 0;
		for (Patch[] list : new Patch[][] { l.factory, l.user }) {
			for (Patch p : list) {
				if (p != null) n++;
			}
		}
		return n;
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
	
	/** Held while the user patches are read, changed and written back: two
	 * browsers, or a save during a backup's load, must not lose a patch. */
	private static final Object EDITING = new Object();

	public static boolean saveCurrentOrDeletePatch(String json) {
		synchronized (EDITING) {
			return saveOrDelete(json);
		}
	}

	private static boolean saveOrDelete(String json) {
		JSONObject meta = new JSONObject(json);
		if (meta.getString(K.UI_ACTION.key()).equals(K.UI_ACTION_DELETE.key())) {
			return deletePatch(meta.getString(K.UI_OVERWRITE_ID.key()), meta.optString(K.UI_OVERWRITE_NAME.key(), null));
		}
		try {
			return saveCurrentPatch(meta.getString(K.PATCH_NAME.key()), PatchTags.of(meta),
					meta.optString(K.UI_OVERWRITE_ID.key(), null), meta.optString(K.UI_OVERWRITE_NAME.key(), null),
					meta.optInt(K.UI_MIDI_BANK.key(), -1), meta.optInt(K.PATCH_SLOT.key(), -1));
		} catch (JSONException e) {
			log.warn("Could not save with meta", json, e);
			return false;
		}
	}
	
	/** Deletes user patch `id`; with `name`, only while it is still called
	 * that (ids are positions: a stale list must not hit another patch). */
	private static boolean deletePatch(String id, String name) {
		JSONArray userData;
		try {
			userData = readUserPatches();
		} catch (FileNotFoundException e) {
			userData = new JSONArray();
		} catch (IOException e) {
			log.error("Could not read the user patches", e);
			notSaved("Not deleted: can't read your patches");
			return false;
		}

		final int deleteIndex;
		try {
			deleteIndex = Integer.valueOf(id.substring(1));
		} catch (Exception e) {
			return false;
		}
		if (!id.startsWith("u") || deleteIndex < 0 || deleteIndex >= userData.length()) {
			return false;
		}
		if (name != null && !name.equals(userData.getJSONObject(deleteIndex).optString(K.PATCH_NAME.key(), ""))) {
			log.warn("Not deleted: patch {} is no longer \"{}\"", id, name);
			ControlMessageDispatcher.INSTANCE.sendToAll("/patch/notice=Not deleted: the list was out of date");
			return false;
		}
		log.info("Deleting patch #{}", deleteIndex);
		JSONObject removed = (JSONObject)userData.remove(deleteIndex);
		
		// write file
		try {
			writeSafely(userDataFile(), userData.toString(2));
			invalidatePatchLists();
			// later user patches move up one place
			final String loaded = P.LAST_LOADED_PATCH_ID;
			if (loaded != null && loaded.startsWith("u")) {
				final int li = userIndex(loaded);
				if (li == deleteIndex) {
					P.LAST_LOADED_PATCH_ID = null; // the sound stays, unsaved
					ControlMessageDispatcher.INSTANCE.sendToAll("/patch/slot=-");
				} else if (li > deleteIndex) {
					P.LAST_LOADED_PATCH_ID = "u" + (li - 1);
				}
			}
			SynthPi.uiMessage("Deleted patch: "+removed.getString(K.PATCH_NAME.key()));
			log.info("Saved user data");
			return true;
		} catch (IOException e) {
			log.error("Error writing patch file", e);
		}
		return false;
	}

	public static File patchDir() {
		return PATCH_DIR;
	}

	/** The stored user patches for a backup; none stored: an empty list. */
	public static JSONArray userPatchesForBackup() throws IOException {
		synchronized (EDITING) {
			try {
				return readUserPatches();
			} catch (FileNotFoundException e) {
				return new JSONArray();
			}
		}
	}

	/** Run between the checks and the write of {@link #addPatches}; returns the samples that failed. */
	interface SampleStore {
		List<String> run() throws IOException;
	}

	/** What {@link #addPatches} did; {@code moved}: added, but not in the slot they had. */
	record Added(int added, int moved, int skipped, int unreadable, List<String> badSamples) {}

	/**
	 * Adds a backup's patches to the user patches, replacing none: one that is
	 * here already (name, tags, values, samples) is skipped, the others keep
	 * their slot or, where it is taken, get the next free one.
	 * {@code renamed}: samples that got another name here. Refused as a whole,
	 * before anything is written, if a newer synth made it or slots run out.
	 */
	static Added addPatches(final JSONArray incoming, final java.util.Map<String, String> renamed, final SampleStore samples) throws IOException {
		synchronized (EDITING) {
			JSONArray userData;
			try {
				userData = readUserPatches();
			} catch (FileNotFoundException e) {
				userData = new JSONArray();
			}
			final java.util.Set<String> here = new java.util.HashSet<>();
			final boolean[] used = new boolean[USER_BANKS * BANK_SLOTS];
			final List<JSONObject> list = new ArrayList<>();
			for (int i = 0; i < userData.length(); i++) {
				final JSONObject p = userData.getJSONObject(i);
				list.add(p);
				final int at = userSlot(p);
				if (at >= 0) used[at] = true;
				try {
					here.add(fingerprint(new Patch(p)));
				} catch (JSONException e) {
					// unreadable: stays as it is
				}
			}
			final List<JSONObject> fresh = new ArrayList<>();
			int skipped = 0, unreadable = 0;
			for (int i = 0; i < incoming.length(); i++) {
				final JSONObject p = incoming.optJSONObject(i);
				if (p != null && p.optInt("version", 1) > CURRENT_PATCH_VERSION) {
					throw new PatchBackup.RefusedException("a newer version of SynthPi made it");
				}
				if (p == null || !readable(p)) {
					unreadable++;
					continue;
				}
				final JSONArray names = p.optJSONArray(K.PATCH_SAMPLES.key());
				for (int osc = 0; names != null && osc < names.length(); osc++) {
					final String n = names.optString(osc, "");
					names.put(osc, renamed.getOrDefault(n, n));
				}
				if (here.contains(fingerprint(new Patch(p)))) skipped++;
				else fresh.add(p);
			}
			if (fresh.isEmpty() && skipped == 0 && unreadable > 0) {
				throw new PatchBackup.RefusedException("its patches can't be read");
			}
			int free = 0;
			for (boolean u : used) if (!u) free++;
			if (fresh.size() > free) {
				throw new PatchBackup.RefusedException("it needs " + fresh.size() + " free slots, and " + free + " are left");
			}
			// first those whose slot is free, then the others around them
			final List<JSONObject> homeless = new ArrayList<>();
			for (JSONObject p : fresh) {
				final int at = userSlot(p);
				if (at >= 0 && !used[at]) used[at] = true;
				else homeless.add(p);
			}
			for (JSONObject p : homeless) {
				int at = Math.max(0, userSlot(p)) / BANK_SLOTS * BANK_SLOTS; // from the start of its bank
				while (used[at]) at = (at + 1) % used.length;
				used[at] = true;
				p.put(K.PATCH_BANK.key(), at / BANK_SLOTS + 1);
				p.put(K.PATCH_SLOT.key(), at % BANK_SLOTS);
			}
			final List<String> bad = samples.run();
			if (!fresh.isEmpty()) {
				final int li = userIndex(P.LAST_LOADED_PATCH_ID);
				final JSONObject loaded = li >= 0 && li < list.size() ? list.get(li) : null;
				list.addAll(fresh);
				Collections.sort(list, PATCH_ORDER);
				writeSafely(userDataFile(), new JSONArray(list).toString(2));
				invalidatePatchLists();
				// ids are positions: the loaded patch may have moved down
				for (int i = 0; loaded != null && i < list.size(); i++) {
					if (list.get(i) == loaded) P.LAST_LOADED_PATCH_ID = "u" + i;
				}
				SynthPi.uiMessage("Added " + fresh.size() + " patches from a file.");
				ControlMessageDispatcher.INSTANCE.sendToAll("/patchlist=" + listPatchFiles(false));
			}
			return new Added(fresh.size(), homeless.size(), skipped, unreadable, bad);
		}
	}

	/** A user patch's place, (bank − 1) · 128 + slot, or -1. */
	private static int userSlot(final JSONObject p) {
		final int b = p.optInt(K.PATCH_BANK.key(), 0), s = p.optInt(K.PATCH_SLOT.key(), -1);
		return b >= 1 && b <= USER_BANKS && s >= 0 && s < BANK_SLOTS ? (b - 1) * BANK_SLOTS + s : -1;
	}

	/** What makes two stored patches the same sound: name, tags, values (in
	 * today's format), samples. Not the slot or the date. */
	private static String fingerprint(final Patch p) {
		return p.name + "\n" + Arrays.toString(p.tags) + Arrays.toString(p.samples) + Arrays.toString(patchValues(p));
	}

	/** Whether a patch from a file is one: a name, and values the engine
	 * takes. Its name loses control characters (a line break would end a
	 * message to the browsers). */
	private static boolean readable(final JSONObject p) {
		try {
			final String name = p.getString(K.PATCH_NAME.key()).replaceAll("\\p{Cntrl}", " ").trim();
			if (name.isEmpty() || name.length() > 200 || p.optInt("version", 1) < 1) return false;
			p.put(K.PATCH_NAME.key(), name);
			final JSONArray params = p.getJSONArray(K.PATCH_PARAMS_LIST.key());
			for (int i = 0; i < params.length(); i++) {
				final double v = params.getJSONObject(i).getDouble(K.PATCH_PARAM_VAL.key());
				if (!(v >= 0 && v <= 1)) return false;
				params.getJSONObject(i).getInt(K.PATCH_PARAM_INDEX.key());
			}
			return params.length() > 0;
		} catch (JSONException e) {
			return false;
		}
	}

	/** Position of a "u&lt;n&gt;" id, or -1. */
	private static int userIndex(String id) {
		if (id == null || !id.startsWith("u")) {
			return -1;
		}
		try {
			return Integer.parseInt(id.substring(1));
		} catch (NumberFormatException e) {
			return -1;
		}
	}
	
	/**
	 * Saves the current sound as a new user patch, or over the user patch
	 * {@code overWriteId} if given. {@code overWriteName} is the name the
	 * client saw there: if the patch at that position has another name now
	 * (another browser saved or deleted, the list re-sorted), nothing is
	 * written. The loaded patch becomes the saved one, at its new position.
	 */
	private static boolean saveCurrentPatch(String name, String[] tags, String overWriteId, String overWriteName, int toBank, int toSlot) {
		JSONArray userData;
		try {
			userData = readUserPatches();
		} catch (FileNotFoundException e) {
			userData = new JSONArray();
		} catch (IOException e) {
			log.error("Could not read the user patches", e);
			notSaved("Not saved: can't read your patches");
			return false;
		}
		JSONObject patch = createJSONFromCurrentPatch(name, tags);

		final int overWriteIndex = userIndex(overWriteId); // -1 = new patch
		if ((overWriteId == null || overWriteId.isEmpty()) && toBank >= 0) {
			// into a slot picked in the dialog: it must still be a free user slot
			final int ub = toBank - FACTORY_BANKS + 1;
			boolean free = ub >= 1 && ub <= USER_BANKS && toSlot >= 0 && toSlot < BANK_SLOTS;
			for (int i = 0; free && i < userData.length(); i++) {
				final JSONObject p = userData.getJSONObject(i);
				free = !(p.optInt(K.PATCH_BANK.key(), 0) == ub && p.optInt(K.PATCH_SLOT.key(), -1) == toSlot);
			}
			if (!free) {
				log.warn("Not saved: {} is not a free user slot", slotName(toBank, toSlot));
				notSaved("Not saved: the list has changed");
				return false;
			}
			patch.put(K.PATCH_BANK.key(), ub);
			patch.put(K.PATCH_SLOT.key(), toSlot);
		}
		if (overWriteId != null && !overWriteId.isEmpty()) {
			if (overWriteIndex < 0 || overWriteIndex >= userData.length()
					|| (overWriteName != null && !overWriteName.equals(userData.getJSONObject(overWriteIndex).optString(K.PATCH_NAME.key(), "")))) {
				log.warn("Not saved: patch {} is no longer \"{}\"", overWriteId, overWriteName);
				notSaved("Not saved: the list has changed");
				return false;
			}
			// it takes the place of the patch it replaces
			final JSONObject old = userData.getJSONObject(overWriteIndex);
			patch.put(K.PATCH_BANK.key(), old.getInt(K.PATCH_BANK.key()));
			patch.put(K.PATCH_SLOT.key(), old.getInt(K.PATCH_SLOT.key()));
		} else if (toBank < 0) {
			final int free = newUserSlot(userData);
			if (free < 0) {
				log.warn("Not saved: all {} user slots are taken", USER_BANKS * BANK_SLOTS);
				notSaved("Not saved: all user slots are taken");
				return false;
			}
			patch.put(K.PATCH_BANK.key(), free / BANK_SLOTS + 1);
			patch.put(K.PATCH_SLOT.key(), free % BANK_SLOTS);
		}
		final List<JSONObject> list = new ArrayList<>(userData.length() + 1);
		for (int i = 0; i < userData.length(); i++) {
			list.add(i == overWriteIndex ? patch : userData.getJSONObject(i));
		}
		if (overWriteIndex < 0) {
			list.add(patch);
		}
		// stored in list order, so the saved patch's id is its position
		Collections.sort(list, PATCH_ORDER);
		int newIndex = -1;
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i) == patch) {
				newIndex = i;
			}
		}
		
		// write file
		try {
			writeSafely(userDataFile(), new JSONArray(list).toString(2));
			invalidatePatchLists();
			log.info("Saved patch: {} to user data",name);
			SynthPi.uiMessage("Saved patch: "+name);
			P.LAST_LOADED_PATCH_NAME = name;
			P.LAST_LOADED_PATCH_TAGS = tags;
			P.LAST_LOADED_PATCH_ID = "u" + newIndex;
			currentBank = FACTORY_BANKS + patch.getInt(K.PATCH_BANK.key()) - 1;
			P.markPatchClean();
			ControlMessageDispatcher.INSTANCE.updateAllParams();
		} catch (IOException e) {
			log.error("Error writing patch file", e);
			notSaved("Not saved: can't write the file");
		}
		return false;
	}
	
	public static JSONObject patchSaveInfo() {
		JSONObject info = new JSONObject();
		final PatchLists l = patchLists();
		info.put(K.UI_EXISTINGPATCHES.key(), createPatchList(l.userJson, l.user, "u", false));
		info.put(K.UI_TAG_VOCABULARY.key(), PatchTags.vocabulary());
		info.put(K.UI_SELECTED_TAGS.key(), new JSONArray(Arrays.asList(P.LAST_LOADED_PATCH_TAGS)));
		// the current sound's automatic tags (shown, not editable)
		info.put(K.UI_AUTO_TAGS.key(), new JSONArray(Arrays.asList(PatchTags.derived(P.VAL))));
		info.put(K.PREF_PROGRAM_FROM_0.key(), P.PROGRAM_FROM_0);
		// where Save as New puts it
		final int free = newUserSlot(l.userJson == null ? new JSONArray() : l.userJson);
		if (free >= 0) {
			JSONObject to = new JSONObject();
			to.put(K.UI_MIDI_BANK.key(), FACTORY_BANKS + free / BANK_SLOTS);
			to.put(K.PATCH_SLOT.key(), free % BANK_SLOTS);
			info.put("newslot", to);
		}
		// the loaded patch, if the list still has it at its id under its name
		final int[] at = loadedPatch(l);
		if (at != null) {
			final Patch p = (at[0] == 1 ? l.user : l.factory)[at[1]];
			JSONObject loaded = new JSONObject();
			loaded.put(K.UI_PATCH_ID.key(), P.LAST_LOADED_PATCH_ID);
			loaded.put(K.PATCH_NAME.key(), p.name);
			loaded.put("source", at[0] == 1 ? "user" : "factory");
			final int bank = midiBankOf(p, at[0] == 1);
			if (bank >= 0 && p.slot >= 0) {
				loaded.put(K.UI_MIDI_BANK.key(), bank);
				loaded.put(K.PATCH_SLOT.key(), p.slot);
			}
			info.put(K.UI_LOADED.key(), loaded);
		}
		return info;
	}
	
	public static JSONObject listPatchFiles(boolean complete) {
		JSONObject result = new JSONObject();
		final PatchLists l = patchLists();
		result.put(K.UI_FACTORY_PATCH_LIST.key(), createPatchList(l.factoryJson, l.factory, "f", complete));
		if (l.userJson != null) {
			result.put(K.UI_USER_PATCH_LIST.key(), createPatchList(l.userJson, l.user, "u", complete));
		}
		result.put(K.UI_TAG_VOCABULARY.key(), PatchTags.vocabulary());
		result.put(K.PREF_PROGRAM_FROM_0.key(), P.PROGRAM_FROM_0);
		return result;
	}
	
	/** UI list entries; {@code parsed} is {@code input} parsed (same positions). */
	private static JSONArray createPatchList(JSONArray input, Patch[] parsed, String prefix, boolean complete) {
		JSONArray outlist = new JSONArray();
		if (input!=null) {
			for (int i=0;i<input.length();i++) {
				final Patch pp = i < parsed.length ? parsed[i] : null;
				if (pp == null) {
					continue; // unreadable, logged when parsed
				}
				JSONObject p = input.getJSONObject(i);
				JSONObject entry = new JSONObject();
				entry.put(K.PATCH_NAME.key(), pp.name);
				entry.put(K.PATCH_TAGS.key(), new JSONArray(Arrays.asList(pp.tags)));
				entry.put(K.UI_AUTO_TAGS.key(), new JSONArray(Arrays.asList(pp.auto)));
				entry.put(K.UI_PATCH_ID.key(), prefix+i);
				final int bank = midiBankOf(pp, prefix.equals("u"));
				if (bank >= 0 && pp.slot >= 0) {
					entry.put(K.UI_MIDI_BANK.key(), bank);
					entry.put(K.PATCH_SLOT.key(), pp.slot);
				}
				// how to play it (factory patches): the browser's foot shows the loaded one's
				final String hint = p.optString("hint", "").replaceAll("\\p{Cntrl}", " ").trim();
				if (!hint.isEmpty()) {
					entry.put("hint", hint);
				}
				if (complete) {
					entry.put("version", p.optInt("version", 1));
					entry.put(K.PATCH_PARAMS_LIST.key(), p.getJSONArray(K.PATCH_PARAMS_LIST.key()));
				}
				outlist.put(entry);
			}
		}
		return outlist;
	}
	
	/** List order (ids are positions in it): bank and slot, then primary
	 * type, then name (patches without a slot go last). */
	private static final Comparator<JSONObject> PATCH_ORDER = new Comparator<JSONObject>() {
		@Override
		public int compare(JSONObject a, JSONObject b) {
			int bankComp = Integer.compare(bankKey(a), bankKey(b));
			if (bankComp!=0)
				return bankComp;
			int slotComp = Integer.compare(a.optInt(K.PATCH_SLOT.key(), Integer.MAX_VALUE), b.optInt(K.PATCH_SLOT.key(), Integer.MAX_VALUE));
			if (slotComp!=0)
				return slotComp;
			int typeComp = Integer.compare(PatchTags.typeRank(PatchTags.of(a)), PatchTags.typeRank(PatchTags.of(b)));
			if (typeComp!=0)
				return typeComp;
			String aName = a.optString(K.PATCH_NAME.key(), "");
			String bName = b.optString(K.PATCH_NAME.key(), "");
			return aName.compareTo(bName);
		}
	};

	private static int bankKey(JSONObject p) {
		return p.has(K.PATCH_SLOT.key()) ? Math.max(1, p.optInt(K.PATCH_BANK.key(), 1)) : Integer.MAX_VALUE;
	}

	/** The user patch file, sorted, every patch with a bank and slot of its own. */
	private static JSONArray readUserPatches() throws IOException {
		return withUserSlots(readUserFile());
	}

	/** The user patch file, sorted. A damaged one is set aside, never written
	 * over, and counts as none (FileNotFoundException). */
	private static JSONArray readUserFile() throws IOException {
		final File f = userDataFile();
		if (!f.exists()) {
			throw new FileNotFoundException(f.getPath());
		}
		final String data = FileUtils.readFileToString(f, "utf-8");
		try {
			return sorted(new JSONArray(data));
		} catch (JSONException e) {
			setAside(f, "Your patches file was damaged", e);
			throw new FileNotFoundException(f.getPath());
		}
	}

	/** Moves a file that can't be read out of the way (name.damaged-date.json,
	 * for a rescue by hand) and says so. */
	private static void setAside(File f, String what, Exception why) throws IOException {
		final String name = f.getName().replaceFirst("\\.json$", "")
				+ new java.text.SimpleDateFormat("'.damaged-'yyyyMMdd-HHmmss'.json'").format(new java.util.Date());
		Files.move(f.toPath(), new File(f.getParentFile(), name).toPath());
		log.error("{}: {}. Kept as {}", what, why.toString(), name);
		SynthPi.uiMessage(what + ", kept as " + name + ".");
		startNotice = what;
	}

	private static volatile String startNotice = null;

	/** A damaged file found since the last call, for the next page that connects, or null. */
	public static synchronized String takeStartNotice() {
		final String n = startNotice;
		startNotice = null;
		return n;
	}

	/** Writes a file in one step: the new content goes to the disk under
	 * another name first, so a power cut leaves the old file or the new one,
	 * never half of it. */
	private static synchronized void writeSafely(File file, String content) throws IOException {
		final File target = file.exists() ? file.getCanonicalFile() : file; // through a link
		final File tmp = new File(target.getParentFile(), target.getName() + ".new");
		try (FileOutputStream out = new FileOutputStream(tmp)) {
			out.write(content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
			out.getFD().sync();
		}
		Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
	}

	/**
	 * Gives each user patch without a valid bank and slot of its own (older
	 * files, two patches in one slot) the first free slot from U1·1 on, in
	 * list order, and sorts again. Returns {@code list} itself if every patch
	 * already had one.
	 */
	private static JSONArray withUserSlots(JSONArray list) {
		if (list == null) {
			return null;
		}
		final boolean[] used = new boolean[USER_BANKS * BANK_SLOTS];
		final List<JSONObject> all = new ArrayList<>(list.length());
		final List<JSONObject> placeless = new ArrayList<>();
		for (int i = 0; i < list.length(); i++) {
			final JSONObject p = list.getJSONObject(i);
			all.add(p);
			final int b = p.optInt(K.PATCH_BANK.key(), 0);
			final int s = p.optInt(K.PATCH_SLOT.key(), -1);
			if (b >= 1 && b <= USER_BANKS && s >= 0 && s < BANK_SLOTS && !used[(b - 1) * BANK_SLOTS + s]) {
				used[(b - 1) * BANK_SLOTS + s] = true;
			} else {
				placeless.add(p);
			}
		}
		if (placeless.isEmpty()) {
			return list;
		}
		int next = 0;
		for (JSONObject p : placeless) {
			while (next < used.length && used[next]) {
				next++;
			}
			if (next >= used.length) {
				log.warn("No free user slot for \"{}\"", p.optString(K.PATCH_NAME.key()));
				p.remove(K.PATCH_BANK.key());
				p.remove(K.PATCH_SLOT.key());
				continue;
			}
			used[next] = true;
			p.put(K.PATCH_BANK.key(), next / BANK_SLOTS + 1);
			p.put(K.PATCH_SLOT.key(), next % BANK_SLOTS);
			log.info("User patch \"{}\" is now in {}", p.optString(K.PATCH_NAME.key()),
					slotName(FACTORY_BANKS + next / BANK_SLOTS, next % BANK_SLOTS));
		}
		Collections.sort(all, PATCH_ORDER);
		return new JSONArray(all);
	}

	/** A save that was refused: the log window and, for a moment, the patch
	 * button of every browser (/patch/notice). */
	private static void notSaved(String why) {
		SynthPi.uiMessage(why + ".");
		ControlMessageDispatcher.INSTANCE.sendToAll("/patch/notice=" + why);
	}

	/** Where Save as New puts a patch: the first free slot of the current user
	 * bank (U1 while a factory bank is current), else of the banks after it;
	 * (bank − 1) · 128 + slot, or -1 if all are taken. */
	private static int newUserSlot(JSONArray userData) {
		final int cb = currentBank;
		final int from = cb >= FACTORY_BANKS && cb < FACTORY_BANKS + USER_BANKS ? cb - FACTORY_BANKS : 0;
		return freeUserSlot(userData, from * BANK_SLOTS);
	}

	/** First free user slot ((bank − 1) · 128 + slot) from {@code from} on,
	 * wrapping around once; -1 if all are taken. */
	private static int freeUserSlot(JSONArray userData, int from) {
		final boolean[] used = new boolean[USER_BANKS * BANK_SLOTS];
		for (int i = 0; i < userData.length(); i++) {
			final JSONObject p = userData.getJSONObject(i);
			final int b = p.optInt(K.PATCH_BANK.key(), 0);
			final int s = p.optInt(K.PATCH_SLOT.key(), -1);
			if (b >= 1 && b <= USER_BANKS && s >= 0 && s < BANK_SLOTS) {
				used[(b - 1) * BANK_SLOTS + s] = true;
			}
		}
		for (int k = 0; k < used.length; k++) {
			final int i = (from + k) % used.length;
			if (!used[i]) {
				return i;
			}
		}
		return -1;
	}

	private static JSONArray readContent(InputStream in) {
		JSONArray result = null;
		try {
			String data = IOUtils.toString(in, "utf-8");
			result = new JSONArray(data);
			return sorted(result);
		} catch (Exception e) {
			log.error("Could not read patch file", e);
		} 
		return result;
	}
	
	/** ids are positions in this order: slot (factory bank), then primary type, then name */
	private static JSONArray sorted(JSONArray patches) {
		final List<JSONObject> list = new ArrayList<JSONObject>();
		for (int i=0;i<patches.length();i++) {
			list.add(patches.getJSONObject(i));
		}
		Collections.sort(list, PATCH_ORDER);
		return new JSONArray(list);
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
		settings.put(K.PREF_VOICE_THREADS.key(), P.VOICE_THREADS);
		settings.put(K.PREF_TRANSFER_PERFORMANCE_DATA.key(), P.HTTP_SEND_PERFORMACE_DATA);
		settings.put(K.PREF_LIMITER_ENABLED.key(), P.LIMITER_ENABLED);
		settings.put(K.PREF_MIDI_CLOCK_FOLLOW.key(), P.MIDI_CLOCK_FOLLOW);
		settings.put(K.PREF_PROGRAM_FROM_0.key(), P.PROGRAM_FROM_0);
		settings.put(K.PREF_VELOCITY_CURVE.key(), P.VELOCITY_CURVE.key);
		settings.put(K.PREF_PRESSURE_CURVE.key(), P.PRESSURE_CURVE.key);
		settings.put(K.PREF_AUDIO_DEVICE_NAME.key(), P.AUDIO_DEVICE_NAME);
		settings.put(K.PREF_DISPLAY_BRIGHTNESS.key(), DisplayDimmer.getBrightnessPercent());
		// UI shows the brightness control only when a backlight is controlled
		settings.put("displaybacklight", DisplayDimmer.isAvailable());
		// UI shows Temperature and Load only where there is a sensor (the Pi)
		settings.put("systemload", SystemHttp.isAvailable());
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
			final File f = userSettingsFile();
			if (!f.exists()) {
				log.info("No user settings found!");
				return;
			}
			final String jsonString = FileUtils.readFileToString(f, "utf-8");
			try {
				updateSettings(jsonString);
			} catch (JSONException e) {
				setAside(f, "The settings file was damaged", e);
			}
		} catch (IOException e) {
			log.warn("Error reading user settings {}", userSettingsFile(), e);
		}
	}
	

	private static final ScheduledExecutorService SAVE_LATER = Executors.newSingleThreadScheduledExecutor(r -> {
		final Thread t = new Thread(r, "settings-save");
		t.setDaemon(true);
		return t;
	});
	private static ScheduledFuture<?> pendingSave = null;

	/** Saves the tempo and the CC mapping quietly a moment after the last call
	 * (the tempo is dragged, learning goes from control to control). */
	public static synchronized void saveSettingsSoon() {
		if (pendingSave != null) {
			pendingSave.cancel(false);
		}
		pendingSave = SAVE_LATER.schedule(PresetHandler::saveTempoAndMappings, 2, TimeUnit.SECONDS);
	}

	/** Writes only the tempo and the CC mapping into settings.json: the live values may hold
	 * command line overrides that must not end up in the file. */
	private static synchronized void saveTempoAndMappings() {
		try {
			final File f = userSettingsFile();
			final JSONObject settings = f.exists()
					? new JSONObject(FileUtils.readFileToString(f, "utf-8"))
					: new JSONObject();
			settings.put(K.PREF_TEMPO.key(), P.TEMPO_BPM);
			putMappings(settings);
			writeSafely(f, settings.toString(2));
		} catch (IOException | JSONException e) {
			log.warn("Error saving the tempo and CC mapping to {}: {}", userSettingsFile(), e.toString());
		}
	}

	private static void putMappings(final JSONObject settings) {
		settings.put(K.PREF_MIDI_CC_MAPPING_LIST.key(), Arrays.asList(ArrayUtils.toObject(MidiHandler.getMidiMappings())));
		settings.put(K.PREF_MIDI_CC_DEFAULTS.key(), MidiHandler.DEFAULTS_VERSION);
		settings.put(K.PREF_MIDI_CC_SELECT.key(), MidiHandler.CC_PARAM_SELECT);
		settings.put(K.PREF_MIDI_CC_VALUE.key(), MidiHandler.CC_PARAM_VALUE);
	}

	public static synchronized void saveSettings() {
		JSONObject settings = settingsJSONObject();
		// not in settingsJSONObject: the settings dialog sends back what it
		// was given, which would undo a tempo changed meanwhile
		settings.put(K.PREF_TEMPO.key(), P.TEMPO_BPM);
		putMappings(settings);
		// write file
		try {
			writeSafely(userSettingsFile(), settings.toString(2));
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
			P.POLYPHONY = Math.max(1, Math.min(P.POLYPHONY_MAX, settings.getInt(K.PREF_POLYPHONY_VOICES.key())));
		}
		if (settings.has(K.PREF_TRANSFER_PERFORMANCE_DATA.key())) {
			P.HTTP_SEND_PERFORMACE_DATA = settings.getBoolean(K.PREF_TRANSFER_PERFORMANCE_DATA.key());
		}
		if (settings.has(K.PREF_LIMITER_ENABLED.key())) {
			P.LIMITER_ENABLED = settings.getBoolean(K.PREF_LIMITER_ENABLED.key());
		}
		if (settings.has(K.PREF_AUDIO_BUFFER_SIZE.key())) {
			final int frames = settings.getInt(K.PREF_AUDIO_BUFFER_SIZE.key());
			if (frames >= 16 && frames <= 4096 && frames % P.CONTROL_BUFFER_SIZE == 0) {
				P.SAMPLE_BUFFER_SIZE = frames;
			} else {
				log.warn("Audio buffer size {} ignored", frames);
			}
		}
		if (settings.has(K.PREF_VOICE_THREADS.key())) { // read at start (the engine's worker), a change restarts
			P.VOICE_THREADS = Math.max(1, Math.min(2, settings.getInt(K.PREF_VOICE_THREADS.key())));
		}
		if (settings.has(K.PREF_AUDIO_DEVICE_NAME.key())) {
			P.AUDIO_DEVICE_NAME = settings.getString(K.PREF_AUDIO_DEVICE_NAME.key());
		}
		if (settings.has(K.PREF_DISPLAY_BRIGHTNESS.key())) {
			DisplayDimmer.setBrightnessPercent(settings.getInt(K.PREF_DISPLAY_BRIGHTNESS.key()));
		}
		if (settings.has(K.PREF_PROGRAM_FROM_0.key())) {
			P.PROGRAM_FROM_0 = settings.getBoolean(K.PREF_PROGRAM_FROM_0.key());
		}
		if (settings.has(K.PREF_PRESSURE_CURVE.key())) {
			P.PRESSURE_CURVE = P.PressureCurve.of(settings.getString(K.PREF_PRESSURE_CURVE.key()));
		}
		if (settings.has(K.PREF_VELOCITY_CURVE.key())) {
			P.VELOCITY_CURVE = P.VelocityCurve.of(settings.getString(K.PREF_VELOCITY_CURVE.key()));
		}
		if (settings.has(K.PREF_MIDI_CLOCK_FOLLOW.key())) {
			ClockInput.setFollow(settings.getBoolean(K.PREF_MIDI_CLOCK_FOLLOW.key()));
		}
		if (settings.has(K.PREF_TEMPO.key())) {
			P.TEMPO_BPM = ClockInput.clampTempo(settings.getDouble(K.PREF_TEMPO.key()));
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
					MidiHandler.getMidiMappings()[i] = ccTarget(i, ja.getInt(i));
				}
				if (settings.optInt(K.PREF_MIDI_CC_DEFAULTS.key(), 1) < MidiHandler.DEFAULTS_VERSION) {
					MidiHandler.migrateMappings();
				}
				MidiHandler.findDetuneControllers();
			} catch (JSONException | ArrayIndexOutOfBoundsException e) {
				log.warn("Error reading midi mappings", e);
			}
		}
	}
	
	/** A stored CC mapping as it is now: a CC on a cell of the old grid
	 * (patch format 22) is gone with the grid, but for the two the default
	 * map moved: LFO 1 on Cutoff 1 and on Pitch are slots 1 and 2. */
	public static int ccTarget(final int cc, final int index) {
		if (index == P.OSC_GAIN_V26) {
			if (cc >= 0) log.info("MIDI CC {} was learned on Gain: dropped (each oscillator has its own Level now)", cc);
			return P.UNUSED;
		}
		if (index <= 0 || index >= P.PARAM_STORE_SIZE || !GridSlots.isCell(index)) return index;
		if (index == P.MOD_FILTER1_AMOUNT) return P.SLOT1_DEPTH;
		if (index == P.MOD_PITCH_AMOUNT) return P.SLOT2_DEPTH;
		if (cc >= 0) log.info("MIDI CC {} was learned on a cell of the old modulation grid: dropped (route it in a slot and learn the slot's depth)", cc);
		return P.UNUSED;
	}

	public static void updateAndSaveSettings(String jsonString) {
		updateSettings(jsonString);
		saveSettings();
	}
	
	public static void saveCurrentPatch() {
		if (SynthPiAudioClient.isWarmingUp()) {
			// the parameter store holds the warm-up's random patches: a shutdown
			// now overwrote the last sound with one of them
			log.info("Shut down during the warm-up, keeping the last saved sound");
			return;
		}
		log.info("Saving current patch ...");
		JSONObject current = createJSONFromCurrentPatch(P.LAST_LOADED_PATCH_NAME, P.LAST_LOADED_PATCH_TAGS);
		if (P.LAST_LOADED_PATCH_ID != null) {
			current.put(K.UI_LOADED_ID.key(), P.LAST_LOADED_PATCH_ID);
		}
		current.put(K.RECENT_MIDI_BANK.key(), currentBank);
		try {
			writeSafely(userRecentFile(), current.toString(2));
		} catch (JSONException | IOException e) {
			log.warn("Error writing current patch to {}: {}", userRecentFile(), e);
		}
	}
	
	public static void loadRecentPatch() {
		if (!userRecentFile().exists()) {
			// first start on a fresh install (e.g. a new Raspberry Pi card):
			// Init VA, as the Init picker loads it, not the bare defaults
			// (filter off, a fast LFO at full depth, 2 ms release)
			final InitSound init = initSound(P.OscillatorMode.values()[0].ordinal(), -1);
			P.setToDefaults();
			P.setAll(init.values);
			applySamples(init.samples);
			P.markPatchClean();
			P.LAST_LOADED_PATCH_NAME = init.name;
			P.LAST_LOADED_PATCH_TAGS = init.tags;
			P.LAST_LOADED_PATCH_ID = null;
			log.info("No recent patch yet, starting with {}", init.name);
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
			migrate(v, patchVersion, samplesOf(patch));
			final String name = patch.getString(K.PATCH_NAME.key());
			final String id = patch.optString(K.UI_LOADED_ID.key(), null);
			// edited before the restart: compare with the patch as stored
			final Patch stored = id != null && id.length() > 1 ? findPatch(id) : null;
			if (stored != null && name.equals(stored.name)) {
				P.setToDefaults();
				P.setAll(patchValues(stored));
				applySamples(stored.samples);
				P.markPatchClean();
			}
			P.setToDefaults();
			P.setAll(v);
			applySamples(samplesOf(patch));
			if (stored == null || !name.equals(stored.name)) {
				P.markPatchClean();
			}
			P.LAST_LOADED_PATCH_NAME = name;
			P.LAST_LOADED_PATCH_TAGS = PatchTags.of(patch);
			// checked against the name before use (patchSaveInfo)
			P.LAST_LOADED_PATCH_ID = id;
			// older recent.json: the bank of the patch it names
			final int storedBank = stored != null && name.equals(stored.name) ? midiBankOf(stored, id.startsWith("u")) : -1;
			selectBank(patch.optInt(K.RECENT_MIDI_BANK.key(), Math.max(0, storedBank)));
			log.debug("Loaded recent patch {}", P.LAST_LOADED_PATCH_NAME);
			SynthPi.uiMessage("Loaded recent patch: "+P.LAST_LOADED_PATCH_NAME);
		} catch (JSONException | IOException e) {
			// TODO Auto-generated catch block
			e.printStackTrace();
		}
		
	}
	
	public static enum K {
		PATCH_NAME("name"), 
		PATCH_TAGS("tags"),
		/** factory 1-4 (missing: 1) or user 1-8 */
		PATCH_BANK("bank"),
		/** slot in the bank, 0-127 = MIDI program number */
		PATCH_SLOT("slot"),
		/** recent.json: the MIDI bank program changes use (0-3 F1-F4, 4-11 U1-U8) */
		RECENT_MIDI_BANK("midibank"),
		PATCH_DATE("date"), 
		PATCH_PARAM_INDEX("index"), 
		PATCH_PARAM_VAL("val"), 
		PATCH_PARAMS_LIST("params"),
		/** each oscillator's sample, by file name ("" where it isn't Granular); missing: none */
		PATCH_SAMPLES("samples"), 
		
		PREF_MIDI_CHANNEL("midichannel"), 
		PREF_PITCH_BEND_RANGE("pitchbendrange"), 
		PREF_PITCH_BEND_FIX("pitchbendfix"), 
		PREF_POLYPHONY_VOICES("polyphonyvoices"),
		PREF_MIDI_CC_MAPPING_LIST("midiccmapping"),
		PREF_AUDIO_BUFFER_SIZE("audiobuffersize"),
		PREF_VOICE_THREADS("voicethreads"),
		PREF_TRANSFER_PERFORMANCE_DATA("transferperformancedata"),
		PREF_LIMITER_ENABLED("limiterenabled"),
		PREF_DISPLAY_BRIGHTNESS("displaybrightness"),
		PREF_MIDI_CC_SELECT("midi_cc_select"),
		PREF_MIDI_CC_VALUE("midi_cc_value"),
		/** the defaults the mapping list started from (missing: 1) */
		PREF_MIDI_CC_DEFAULTS("midi_cc_defaults"),
		PREF_VELOCITY_CURVE("velocitycurve"),
		PREF_PRESSURE_CURVE("pressurecurve"),
		PREF_MIDI_PORT_CONFIGS("midiports"),
		PREF_AUDIO_DEVICE_NAME("audiodevicename"),
		PREF_TEMPO("tempo"),
		PREF_MIDI_CLOCK_FOLLOW("midiclock"),
		PREF_PROGRAM_FROM_0("programfrom0"),

		UI_EXISTINGPATCHES("existingPatches"), 
		UI_TAG_VOCABULARY("tagvocabulary"),
		UI_SELECTED_TAGS("selectedtags"),
		UI_AUTO_TAGS("auto"),
		UI_USER_PATCH_LIST("user"), 
		UI_FACTORY_PATCH_LIST("factory"), 
		UI_PATCH_ID("id"),
		UI_ACTION("action"),
		UI_ACTION_DELETE("delete"),
		UI_OVERWRITE_ID("overwrite"),
		/** the name the client saw at the overwrite id (a stale list must not hit another patch) */
		UI_OVERWRITE_NAME("overwritename"),
		/** save info: the loaded patch, if it is in a list ({id, name, source}) */
		UI_LOADED("loaded"),
		UI_LOADED_ID("loadedid"),
		/** lists and save: a bank as MIDI Bank Select numbers it (0-3 F1-F4, 4-11 U1-U8) */
		UI_MIDI_BANK("midibank");
		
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
