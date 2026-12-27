package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.fx.Freeverb;
import de.privatepublic.pi.synth.modules.fx.PlateReverb;
import de.privatepublic.pi.synth.modules.mod.EnvADSR.EnvelopeParamConfig;
import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.sample.SampleLibrary;


public class P {

	/** how often the display timer sends meter, limiter and live views */
	public static final int VIEW_HZ = 30;

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(P.class);
	
	/** The oscillator engines, in the order their 0..1 value steps through
	 * (selectedOscillatorMode, modeValue), with the names the synth shows.
	 * Append new engines at the end: patches store the value, and adding an
	 * engine needs a patch format step (PresetHandler, version 11 for FM, 18 for
	 * Granular, 22 for West, 24 for Modal, 25 for Off). */
	public static enum OscillatorMode {
		BLEP("VA"),
		WAVETABLE("Table"),
		ADDITIVE("Additive"),
		EXITER("Exciter"),
		FM("FM"),
		GRANULAR("Granular"),
		WEST("West"),
		MODAL("Modal"),
		/** no sound: an oscillator a patch doesn't need (format 25) */
		OFF("Off");

		private final String label;
		OscillatorMode(String label) { this.label = label; }
		/** the engine's name in the UI, patch tags and reports */
		public String label() { return label; }
		/** an engine that sounds (every one but Off): it has an Init, tags, targets */
		public boolean sounds() { return this != OFF; }
	}
	
	/** Filter types */
	public static enum FilterType { 
		LOWPASS24("LOW24"), 
		LOWPASS("LOW  "), 
		BANDPASS("BAND "), 
		HIGHPASS("HIGH "), 
		NOTCH("NOTCH"), 
		ALLPASS("ALLP ");
		
		private final String shortName;
		FilterType(String s) {
			shortName = s;
		}
		public String shortName() {
			return shortName;
		}
	}
	
	/** Available filter routings */
	public static enum FilterRouting { 
		SERIAL("Serial", "serial"), 
		PARALLEL("Parallel", "parall"), 
		PEROSC("Per Oscillator", "osc   ");
		
		private final String descName;
		private final String shortName;
		FilterRouting(String s, String sShort) {
			descName = s;
			shortName = sShort;
		}
		public String descName() {
			return descName;
		}
		public String shortName() {
			return shortName;
		}
	}

	/** The reverb's Type ({@link #REVERB_TYPE}): 0, ½, 1. Frost came between
	 * the two there were, so stored patches kept their values. */
	public static enum ReverbType {
		ROOM("Room"), FROST("Frost"), PLATE("Plate");
		private final String label;
		ReverbType(String label) {
			this.label = label;
		}
		@Override
		public String toString() {
			return label;
		}
		private static final ReverbType[] ALL = values();
		/** the type a stored value selects */
		public static ReverbType of(final float val) {
			return ALL[Math.max(0, Math.min(ALL.length - 1, Math.round(val * (ALL.length - 1))))];
		}
		/** the stored value of this type */
		public float value() {
			return ordinal() / (float) (ALL.length - 1);
		}
	}

	/** The Chorus's Type ({@link #CHORUS_TYPE}), stored as ordinal / 2 since patch format 21. */
	public static enum ChorusType {
		SWEEP("Sweep"), ENSEMBLE("Ensemble"), FLANGER("Flanger");
		private final String label;
		ChorusType(String label) {
			this.label = label;
		}
		@Override
		public String toString() {
			return label;
		}
		/** the type a stored value selects */
		public static ChorusType of(final float val) {
			final ChorusType[] all = values();
			return all[Math.max(0, Math.min(all.length - 1, Math.round(val * (all.length - 1))))];
		}
		/** the stored value of this type */
		public float value() {
			return ordinal() / (float) (values().length - 1);
		}
	}
	
	
	public static String AUDIO_SYSTEM_NAME = "JavaSound";
	public static String AUDIO_DEVICE_NAME = "";
	public static float SAMPLE_RATE_HZ = 48000;
	public static float MILLIS_PER_SAMPLE_FRAME = 1000f/SAMPLE_RATE_HZ;
	public static float FINAL_GAIN_FACTOR = 1.6f;
	/** The Exciter's strings are about 12 dB quieter than the other engines
	 * at full Gain: its output is raised ×4 at the master (after the FX, so
	 * nothing it drives changes). Patch format 12 lowered the Volume of older
	 * Exciter patches to match (PresetHandler.migrate). */
	public static final float EXCITER_OUTPUT_TRIM = 4f;
	/** The matrix's pitch targets (Pitch, Pitch 1, Pitch 2) are exponential:
	 * an oscillator runs at 2^(PITCH_OCTAVES · Σ source · depth) of its tuned
	 * pitch, depth the quartic VALXC. A depth of 100 % at source 1 is +4
	 * octaves (wide enough for sync sweeps), 75 % +3 semitones, 60 % +8 cents
	 * (vibrato). Pitch 2 since patch format 15, Pitch and Pitch 1 since 23
	 * (Pitch All was linear, 1 + Σ source · depth). */
	public static final float PITCH_OCTAVES = 4f;
	/** Pitch 2's octaves at full depth, as {@link #PITCH_OCTAVES} (the patch migrations of formats 15 and 23) */
	public static final float PITCH2_OCTAVES = PITCH_OCTAVES;
	public static int SAMPLE_BUFFER_SIZE = 128;
	/** Number of samples per control-rate tick. Must divide {@link #SAMPLE_BUFFER_SIZE} evenly. */
	public static final int CONTROL_BUFFER_SIZE = 16;
	public static float CONTROL_RATE_HZ = SAMPLE_RATE_HZ / CONTROL_BUFFER_SIZE;
	public static float MILLIS_PER_CONTROL_FRAME = 1000f / CONTROL_RATE_HZ;
	public static float BEND_RANGE_CENTS = 200f;
	public static final int POLYPHONY_MAX  = 8;
	public static int POLYPHONY = POLYPHONY_MAX;
	// The new vanilla-JS UI relies on /play/note/N=1|0 echoes and
	// /play/mod/pitchbend pushes to drive the on-screen piano highlight
	// and the pitch wheel display. Default true so external MIDI input
	// produces visible UI feedback out of the box; old Pi setups can
	// override via the settings dialog if the extra websocket traffic
	// matters.
	public static boolean HTTP_SEND_PERFORMACE_DATA = true;
	public static boolean LIMITER_ENABLED = true;
	/** Settings' Program Numbers From 0: slots are shown as the MIDI program number (0-127), else counted from 1. */
	public static boolean PROGRAM_FROM_0 = false;

	/** The expression pedal (CC 11), 0..1: the level before the delay and the
	 * reverb, so their tails ring on. The synth's, not the patch's; back to 1
	 * with Reset All Controllers and Panic. Ramped in AnalogSynth. */
	public static volatile float EXPRESSION = 1;

	/** How a MIDI keyboard's velocities are read (settings.json "velocitycurve",
	 * by {@link VelocityCurve#key}). */
	public static volatile VelocityCurve VELOCITY_CURVE = VelocityCurve.NORMAL;

	public enum VelocityCurve {
		SOFTER("softer", .5), SOFT("soft", .7), NORMAL("normal", 1), HARD("hard", 1.4), HARDER("harder", 2), FIXED("fixed", 0);

		/** what Fixed plays */
		private static final int FIXED_VELOCITY = 100;
		public final String key;
		private final double exponent;

		VelocityCurve(final String key, final double exponent) {
			this.key = key;
			this.exponent = exponent;
		}

		/** @param velocity 1-127 */
		public int apply(final int velocity) {
			if (this == FIXED) return FIXED_VELOCITY;
			return Math.max(1, (int) Math.round(127 * Math.pow(velocity / 127d, exponent)));
		}

		/** the curve of that key, NORMAL for an unknown one */
		public static VelocityCurve of(final String key) {
			for (final VelocityCurve c : values()) {
				if (c.key.equals(key)) return c;
			}
			return NORMAL;
		}
	}
	/** How a MIDI keyboard's aftertouch is read, of the channel and of a key
	 * (settings.json "pressurecurve", by {@link PressureCurve#key}). */
	public static volatile PressureCurve PRESSURE_CURVE = PressureCurve.NORMAL;

	/** The hard ones are steeper than the velocity's: their flat start is what
	 * leaves out the pressure of a finger that only holds its key (CME Xkey:
	 * 3–40 of 127, which Harder takes to 0–4). Both ends stay where they are. */
	public enum PressureCurve {
		SOFTER("softer", .5), SOFT("soft", .7), NORMAL("normal", 1), HARD("hard", 2), HARDER("harder", 3);

		public final String key;
		private final double exponent;

		PressureCurve(final String key, final double exponent) {
			this.key = key;
			this.exponent = exponent;
		}

		/** @param pressure 0-127 */
		public int apply(final int pressure) {
			return (int) Math.round(127 * Math.pow(pressure / 127d, exponent));
		}

		/** the curve of that key, NORMAL for an unknown one */
		public static PressureCurve of(final String key) {
			for (final PressureCurve c : values()) {
				if (c.key.equals(key)) return c;
			}
			return NORMAL;
		}
	}
	/** Internal tempo in BPM (settings.json "tempo"): synced LFOs, loops and
	 * delay run at it while no MIDI clock is followed ({@link
	 * de.privatepublic.pi.synth.sync.ClockInput}). Offline renders keep the
	 * default, as the tools never load settings. */
	public static volatile double TEMPO_BPM = 120;
	/** Follow an incoming MIDI clock (settings.json "midiclock"); off: the
	 * internal tempo always runs and clock / transport messages are ignored. */
	public static volatile boolean MIDI_CLOCK_FOLLOW = true;
	/** -allowshutdown: the UI may power off / reboot the machine (Pi kiosk). */
	public static boolean ALLOW_SHUTDOWN = false;
	/** Additive oscillator: sine partials per oscillator (-additivepartials,
	 * multiple of 4). The same count everywhere keeps patches sounding the
	 * same on the Mac and the Pi; 24 fits the Pi 3B with every spectrum stage
	 * on, 32 doesn't. */
	public static int ADDITIVE_PARTIALS = 24;
	/** Threads that render the voices: 2 puts half of them on a worker thread
	 * (AnalogSynth.VoiceWorker); the live engine only, offline renders use one.
	 * Default: 2 on Linux (the Pi) with 4 cores or more; elsewhere 1 (the Mac
	 * has room on one, and two weren't tried live there). CLI -voicethreads. */
	public static int VOICE_THREADS = Runtime.getRuntime().availableProcessors() >= 4
			&& System.getProperty("os.name", "").toLowerCase().contains("linux") ? 2 : 1;

	public static final float ROOT_FREQUENCY = 440;	
	public static final float OCTAVE_CENTS = 1200f;
	
	public static String MIDI_FILE_NAME;
	
	public static final float[] MIDI_NOTE_FREQUENCY_HZ = new float[128];
	public static final String[] MIDI_NOTE_NAME = new String[128];

	/** Last used (loaded or saved) patch name */
	public static String LAST_LOADED_PATCH_NAME = "Init patch";
	/** System.nanoTime() of the last patch load (diagnostics). */
	public static volatile long LAST_PATCH_LOAD_NANOS = 0;
	/** Counts patch loads applied at a buffer start (audio thread only):
	 * AnalogSynth drops the delay and reverb tails of the old patch when it
	 * changes. */
	public static int PATCH_SWITCHES = 0;
	/** Hand-set tags of the last loaded or saved patch (PatchTags). */
	public static String[] LAST_LOADED_PATCH_TAGS = PatchTags.NONE;
	/** Id ("u3", "f12") of the last loaded or saved patch, null for a sound
	 * that is in no list (init, randomize). Ids are list positions: check the
	 * name before trusting it (PresetHandler.patchSaveInfo). */
	public static String LAST_LOADED_PATCH_ID = null;
	/** The values the current sound started from (patch load, save, init,
	 * randomize): {@link #isPatchModified()} compares against it. Replaced,
	 * never changed in place. */
	public static volatile float[] PATCH_BASELINE = null;

	/** The current sound is now the unedited one. */
	public static void markPatchClean() {
		PATCH_BASELINE = TARGET_VAL.clone();
		PATCH_BASELINE_SAMPLES = currentSamples();
	}

	/** The sample names the sound started from, with {@link #PATCH_BASELINE}. */
	public static volatile String[] PATCH_BASELINE_SAMPLES = { "", "" };

	/** Each oscillator's sample name now (SampleLibrary): what a patch stores. */
	public static String[] currentSamples() {
		return new String[] { SampleLibrary.selected(1), SampleLibrary.selected(2) };
	}

	/** Whether oscillator 1 or 2 plays a sample: Granular, and not from OSC 1's signal. */
	public static boolean playsSample(final int osc) {
		return playsSample(TARGET_VAL, osc);
	}
	/** … with the values {@code v} */
	public static boolean playsSample(final float[] v, final int osc) {
		return selectedOscillatorMode(v[osc == 1 ? OSC_MODE : OSC2_MODE]) == OscillatorMode.GRANULAR
				&& (osc == 1 || !(v[GRAN2_SOURCE] > 0));
	}

	/** True if a stored parameter of the sound differs from what it started
	 * from. The mod wheel is playing, not editing; it is left out. */
	public static boolean isPatchModified() {
		final float[] base = PATCH_BASELINE;
		if (base == null) {
			return false;
		}
		for (int i=0;i<PARAM_STORE_SIZE;i++) {
			if (OSC_PATH[i] != null && i != MOD_WHEEL && !isTuringStep(i)
					&& Math.abs(TARGET_VAL[i] - base[i]) > 1e-4f) {
				return true;
			}
		}
		// a sample counts where its oscillator plays it
		final String[] samples = PATCH_BASELINE_SAMPLES;
		for (int osc = 1; osc <= 2; osc++) {
			if (playsSample(osc) && !SampleLibrary.selected(osc).equals(samples[osc - 1])) {
				return true;
			}
		}
		return false;
	}

	/** A Turing machine step value: the engine changes these while it plays
	 * (Chance), so they are kept with the patch but are no edit. */
	public static boolean isTuringStep(final int index) {
		return index >= TURING_STEP_FIRST && index < TURING_STEP_FIRST + TURING_STEP_COUNT;
	}

	/** The modulation slots' first parameter (ModMatrix): slot n (1–12) at
	 * SLOT_FIRST + 5 · (n − 1), its source, target, depth, via, invert. */
	public static final int SLOT_FIRST = 391;

	/** Whether a parameter is a modulation slot's field (391–450; Modal's follow them). */
	public static boolean isSlotParam(final int index) {
		return index >= SLOT_FIRST && index < SLOT_FIRST + ModMatrix.SLOTS * ModMatrix.FIELDS;
	}
	/** Slot 1's and slot 2's depth: what the default CC map moves (the Inits
	 * and the defaults hold LFO 1 → Cutoff 1 and LFO 1 → Pitch there) */
	public static final int SLOT1_DEPTH = 393;
	public static final int SLOT2_DEPTH = 398;

	/** Number of available parameters */
	public static final int PARAM_STORE_SIZE = 487;
	
	/** float value of parameter (0 - 1) */
	public static final float[] VAL = new float[PARAM_STORE_SIZE];
	/** Centered float value of parameter (-1 - 0 - 1) */
	public static final float[] VALC = new float[PARAM_STORE_SIZE];
	/** Quadratic float value of parameter (0 - 1) */
	public static final float[] VALX = new float[PARAM_STORE_SIZE];
	/** Centered quadratic float value of parameter (-1 - 0 - 1) */
	public static final float[] VALXC = new float[PARAM_STORE_SIZE];
	/** 
	 * Low mix amount of parameter (0 - 1). Works like this, based on
	 * the centered quadratic value of the parameter.
	 * <pre>
	 * valxc   -1  -0.25  0  0.25  1
	 * _____________________________
	 * lowmix   1   1     1  0.25  0
	 * highmix  0   0.25  1  1     1</pre>
	 * Exception: FILTER_PARALLEL_MIX is a sine / cosine
	 * equal-power pair: sin(π/2 · val) here, cos in {@link #VALMIXHIGH}
	 * (see {@link #mixGain}).
	 * @see VALMIXHIGH, VALXC
	 */
	public static final float[] VALMIXLOW = new float[PARAM_STORE_SIZE];
	/** 
	 * High mix amount of parameter (0 - 1). Works like this, based on
	 * the centered quadratic value of the parameter.
	 * <pre>
	 * valxc   -1  -0.25  0  0.25  1
	 * _____________________________
	 * lowmix   1   1     1  0.25  0
	 * highmix  0   0.25  1  1     1</pre>
	 * @see VALMIXLOW, VALXC
	 */
	public static final float[] VALMIXHIGH = new float[PARAM_STORE_SIZE];
	/** The mix faders' law (OSC 1·2, Filter 1·2, patch format 19): the gain
	 * of the second source at position {@code pos} 0..1, of the first at
	 * {@code 1 − pos}. Equal power, sin(π/2 · pos); until format 18 √pos,
	 * which left the far source at −19 dB at 1 %. */
	public static float mixGain(final float pos) {
		return (float) Math.sin(Math.PI * 0.5 * Math.max(0f, Math.min(1f, pos)));
	}
	/** Parameter value is >0 */
	public static final boolean[] IS = new boolean[PARAM_STORE_SIZE];
	/** 7-Bit MIDI value of parameter (0 - 127) */
	public static final int[] VAL_RAW_MIDI = new int[PARAM_STORE_SIZE];
	
	public static final float[] TARGET_VAL = new float[PARAM_STORE_SIZE];
	private static final int[] TARGET_STEP_COUNT = new int[PARAM_STORE_SIZE];
	private static final float TARGET_STEPS = 12f; // 1536 / BUFFERSIZE
	
	public static boolean FIX_STRANGE_MIDI_PITCH_BEND = true;
	public static boolean PEDAL = false;
	/** Pitch bend frequency factor. No pitch bend=1. This factor can be applied directly to a frequency. */
	public static float PITCH_BEND_FACTOR = 1;
	/** LFO output scale applied to all depth formulas. Fixed at 1.0 — the mod matrix
	 *  depth knobs are the sole control of per-target amount. */
	public static float MOD_AMOUNT_COMBINED = 1.0f;
	/** LFO 2's effective amount, as {@link #MOD_AMOUNT_COMBINED} for LFO 1:
	 * written per voice by AnalogSynthVoice before its oscillators run. */
	public static float MOD2_AMOUNT_COMBINED = 0f;
	/** MIDI channel pressure (aftertouch) value, smoothed. */
	public static float CHANNEL_PRESSURE = 0;
	/** Raw target for channel pressure; smoothed into {@link #CHANNEL_PRESSURE} by {@link #interpolate()}. */
	public static float CHANNEL_PRESSURE_TARGET = 0;
	/** Polyphonic aftertouch: each held key's own pressure, 0..1, raw, from the
	 * MIDI thread; 0 for a key that is up. A voice takes its key's, smoothed, or
	 * the channel's, whichever is higher (AnalogSynthVoice.pressureStep). */
	public static final float[] KEY_PRESSURE = new float[128];
	/** What everything there is once (FX, the global LFOs) reads as Pressure: the
	 * channel's, or the hardest pressed key's if that is higher. Set by the
	 * audio thread at each buffer's start (AnalogSynth.process). */
	public static float PRESSURE_GLOBAL = 0;

	/** No key is pressed into the keyboard any more, whatever a lost message says. */
	public static void releasePressure() {
		CHANNEL_PRESSURE_TARGET = 0;
		java.util.Arrays.fill(KEY_PRESSURE, 0f);
	}
	/** Last-active-voice snapshot of mod envelope 1 output, for global LFO rate modulation. */
	public static float MOD_ENV1_GLOBAL = 0f;
	/** Last-active-voice snapshot of mod envelope 2 output, for global LFO rate modulation. */
	public static float MOD_ENV2_GLOBAL = 0f;
	/** Last-active-voice keyboard position (keyNorm), for global LFO rate modulation. */
	public static float KEY_NORM_GLOBAL = 0f;
	/** The Turing machine's output (-1..1) as the voice being rendered sees
	 * it: written by AnalogSynthVoice before its oscillators, filters and
	 * LFOs run; after the voices, the last one's (global LFO rate). */
	public static float TURING_VOICE = 0f;
	/** The Turing machine's shared output (-1..1): delay time, the exciter's
	 * excite at note start. */
	public static float TURING_GLOBAL = 0f;
	/** With Key: the last note's step itself, not lagged: what is read at
	 * note-on (the exciter's excite). */
	public static float TURING_KEY_STEP = 0f;
	
	public static final String[] OSC_PATH = new String[PARAM_STORE_SIZE];
	
	public static FilterType[] VAL_FILTER_TYPE_FOR = new FilterType[] {FilterType.LOWPASS, FilterType.ALLPASS};
	public static FilterRouting VAL_FILTER_ROUTING = FilterRouting.SERIAL;
	/** The reverb's Type, decoded from {@link #REVERB_TYPE}. */
	public static ReverbType VAL_REVERB_TYPE = ReverbType.ROOM;
	/** The Chorus's Type, decoded from {@link #CHORUS_TYPE}. */
	public static ChorusType VAL_CHORUS_TYPE = ChorusType.SWEEP;
	/** Each oscillator's engine (OSC_MODE, OSC2_MODE). */
	public static OscillatorMode VAL_OSC1_MODE = OscillatorMode.WAVETABLE;
	public static OscillatorMode VAL_OSC2_MODE = OscillatorMode.WAVETABLE;
	/** The two as the audio buffer now rendered uses them (audio thread; set
	 * once per buffer in AnalogSynth.process): a switch in the middle of one
	 * would give an oscillator another engine's level. */
	public static OscillatorMode BUFFER_OSC1_MODE = VAL_OSC1_MODE;
	public static OscillatorMode BUFFER_OSC2_MODE = VAL_OSC2_MODE;
	
	public static int MIDI_CHANNEL = 1 -1; // CAUTION 0-based
	public static int PORT_HTTP = 31415;
	public static String CUSTOM_BROWSER_COMMAND = null;
	
	/** Unused property (always 0) */
	public static final int UNUSED = 0;
	/** Mod wheel amount */
	public static final int MOD_WHEEL = 1;
	/** Oscillator 1 wave form */
	public static final int OSC1_WAVE = 2;
	/** Oscillator 2 wave form */
	public static final int OSC2_WAVE = 3;
	/** Oscillator 2 coarse tuning */
	public static final int OSC2_TUNING = 4;
	/** Noise level mixed to oscillator sounds */
	public static final int OSC_NOISE_LEVEL = 5;
	/** Filter1 cut off frequency */
	public static final int FILTER1_FREQ = 6;
	/** Filter1 resonance (Q) level */
	public static final int FILTER1_RESONANCE = 7;
	/** Filter1 envelope modulation depth (use centered) */
	public static final int FILTER1_ENV_DEPTH = 8;
	/** Filter1 type 
	 * @see FilterType */
	public static final int FILTER1_TYPE = 9;
	/** Filter1 mod envelope attack time */
	public static final int FILTER1_ENV_A = 10;
	/** Filter1 mod envelope decay time */
	public static final int FILTER1_ENV_D = 11;
	/** Filter1 mod envelope sustain level */
	public static final int FILTER1_ENV_S = 12;
	/** Filter1 mod envelope release time */
	public static final int FILTER1_ENV_R = 13;
	/** Amp envelope attack time */
	public static final int AMP_ENV_A = 14;
	/** Amp envelope decay time */
	public static final int AMP_ENV_D = 15;
	/** Amp envelope sustain level */
	public static final int AMP_ENV_S = 16;
	/** Amp envelope release time */
	public static final int AMP_ENV_R = 17;
	/** Until patch format 26 the mix of oscillators 1 and 2; since then the
	 * levels are {@link #OSC1_LEVEL} and {@link #OSC2_LEVEL}. No path and no
	 * stored value: read by the migrations, and the name of the crossfade
	 * control for a CC ({@link OscLevels#crossfade}). */
	public static final int OSC_1_2_MIX = 18;
	/** Pitch bend amount */
	public static final int PITCH_BEND = 19;
	/** Filter1 LFO modulation amount (use centered) */
	public static final int MOD_FILTER1_AMOUNT = 20;
//	public static final int MOD_PULSEWIDTH_AMOUNT = 21; // THIS IS A GAP!
	/** LFO modulation rate */
	public static final int MOD_RATE = 22;
	/** Amplifier master volume */
	public static final int VOLUME = 23;
	/** Amplifier envelope velocity sensitivity >0 = true*/
	public static final int AMP_ENV_VELOCITY_SENS = 24;
	/** Filter1 mod envelope velocity sensitivity >0 = true*/
	public static final int FILTER1_ENV_VELOCITY_SENS = 25;
	/** Hard sync oscillator 2 to oscillator 1 */
	public static final int OSC2_SYNC = 26;
	/** Oscillator 2 amplitude (ring) modulation with oscillator 1 */
	public static final int OSC2_AM = 27;
	/** Filter1 cut off frequency keyboard tracking amount */
	public static final int FILTER1_TRACK_KEYBOARD = 28;
	/** Amplifier distortion (overdrive) */
	public static final int OVERDRIVE = 29;
	/** LFO pitch modulation amount */
	public static final int MOD_PITCH_AMOUNT = 30;
	/** Oscillators frequency glide (portamento) rate */
	public static final int OSC_GLIDE_RATE = 31;
	/** Play monophonic (use only one synth voice) */
	public static final int OSC_MONO = 32;
	/** Filter2 cut-off frequency */
	public static final int FILTER2_FREQ = 33;
	/** Filter2 resonance (Q) level */
	public static final int FILTER2_RESONANCE = 34;
	/** Filter2 envelope modulation depth (use centered) */
	public static final int FILTER2_ENV_DEPTH = 35;
	/** Filter2 type 
	 * @see FilterType */
	public static final int FILTER2_TYPE = 36;
	/** Filter2 LFO modulation amount (use centered) */
	public static final int MOD_FILTER2_AMOUNT = 37;
	/** Filter2 is enabled */
	public static final int FILTER2_ON = 38;
	/** Filter2 cut off frequency keyboard tracking amount */
	public static final int FILTER2_TRACK_KEYBOARD = 39;
	/** Filter2 mod envelope attack time */
	public static final int FILTER2_ENV_A = 40;
	/** Filter2 mod envelope decay time */
	public static final int FILTER2_ENV_D = 41;
	/** Filter2 mod envelope sustain level */
	public static final int FILTER2_ENV_S = 42;
	/** Filter2 mod envelope release time */
	public static final int FILTER2_ENV_R = 43;
	/** Filter2 mod envelope velocity sensitivity >0 = true*/
	public static final int FILTER2_ENV_VELOCITY_SENS = 44;
	/** LFO pitch of oscillator2 modulation amount (use centered) */
	public static final int MOD_PITCH2_AMOUNT = 45;
	/** Oscillator2 fine tuning -/+100 cents (use centered) */
	public static final int OSC2_TUNING_FINE = 46;
	/** Oscillator1+2 wave form modulation amount */
	public static final int MOD_WAVE1_AMOUNT = 47;
	/** Selected wave set for oscillator 1 */
	public static final int OSC1_WAVE_SET = 48;
	/** Selected wave set for oscillator 2 */
	public static final int OSC2_WAVE_SET = 49;
	/** Filter1 enabled */
	public static final int FILTER1_ON = 50;
	/** Filter chain is parallel (>0) */
	public static final int FILTER_PARALLEL = 51;
	/** Filter parallel mix level 
	 * @see VALMIXLOW, VALMIXHIGH */
	public static final int FILTER_PARALLEL_MIX = 52;
	/** Mod envelope attack time */
	public static final int MOD_ENV1_A = 53;
	/** Mod envelope decay time */
	public static final int MOD_ENV1_D = 54;
	/** Mod envelope sustain level */
	public static final int MOD_ENV1_S = 55;
	/** Mod envelope release time */
	public static final int MOD_ENV1_R = 56;
	/** Mod envelope pitch modulation amount (use centered) */
	public static final int MOD_ENV1_PITCH_AMOUNT = 57;
	/** Mod envelope pitch of oscillator 2 modulation amount (use centered) */
	public static final int MOD_ENV1_PITCH2_AMOUNT = 58;
	/** Mod envelope wave form modulation amount (use centered) */
	public static final int MOD_ENV1_WAVE_AMOUNT = 59;
	/** Mod envelope noise level modulation amount (use centered) */
	public static final int MOD_ENV1_NOISE_AMOUNT = 60;
	/** LFO wave form */
	public static final int MOD_LFO_TYPE = 61;
	/** LFO resets on every note on (key stroke) */
	public static final int MOD_LFO_RESET = 62;
	/** Chorus modulation rate */
	public static final int CHORUS_LFO_RATE = 63;
	/** Chorus modulation wave form rate */
	public static final int CHORUS_LFO_TYPE = 64;
	/** Chorus depth */
	public static final int CHORUS_DEPTH = 65;
	/** LFO base amount */
	public static final int MOD_AMOUNT_BASE = 66;
	/** Mod envelope loop mode */
	public static final int MOD_ENV1_LOOP = 67;
	/** Filter 1 envelope loop mode */
	public static final int FILTER1_ENV_LOOP = 68;
	/** Filter 2 envelope loop mode */
	public static final int FILTER2_ENV_LOOP = 69;
	/** Amp envelope loop mode */
	public static final int AMP_ENV_LOOP = 70;
	
	public static final int DELAY_WET = 71;
	/** OSC 1's engine; OSC 2's is {@link #OSC2_MODE} (one for both before patch format 16) */
	public static final int OSC_MODE = 72;
	/** Both oscillators' Gain until patch format 26, only read by the migration (OscLevels) */
	public static final int OSC_GAIN_V26 = 73;
	public static final int MIDI_VELOCITY_CURVE = 74;
	public static final int REVERB_ONE_KNOB = 75;
	public static final int SPREAD = 76;
	public static final int MOD_WAVE2_AMOUNT = 77;
	public static final int MOD_VOL_AMOUNT = 78;
	public static final int MOD_ENV1_AM_AMOUNT = 79;
	public static final int DELAY_RATE = 80;
	public static final int DELAY_FEEDBACK = 81;
	
	public static final int FILTER1_OVERLOAD = 82;
	public static final int FILTER2_OVERLOAD = 83;

	// Indices 84+ added for the control-rate / BlepOscillator / dual-delay migration.
	// All default to 0; existing patches load with these zero defaults transparently.

	/** Delay implementation switch: 0 = tape, >0 = digital */
	public static final int DELAY_TYPE = 84;
	/** Right-channel delay rate (stereo delay). Decoupled from {@link #DELAY_RATE}. */
	public static final int DELAY_RATE_RIGHT = 85;
	/** LFO modulation depth on delay time (use centered) */
	public static final int MOD_DELAY_TIME_AMOUNT = 86;

	/** Mod envelope 2 attack time */
	public static final int MOD_ENV2_A = 87;
	/** Mod envelope 2 decay time */
	public static final int MOD_ENV2_D = 88;
	/** Mod envelope 2 sustain level */
	public static final int MOD_ENV2_S = 89;
	/** Mod envelope 2 release time */
	public static final int MOD_ENV2_R = 90;
	/** Mod envelope 2 loop mode */
	public static final int MOD_ENV2_LOOP = 91;
	/** Mod envelope 2 osc1 pitch modulation depth (use centered) */
	public static final int MOD_ENV2_PITCH_AMOUNT = 92;
	/** Mod envelope 2 osc2 pitch modulation depth (use centered) */
	public static final int MOD_ENV2_PITCH2_AMOUNT = 93;
	/** Mod envelope 2 osc1 pulse-width modulation depth (use centered) */
	public static final int MOD_ENV2_PW1_AMOUNT = 94;
	/** Mod envelope 2 osc2 pulse-width modulation depth (use centered) */
	public static final int MOD_ENV2_PW2_AMOUNT = 95;
	/** Mod envelope 2 filter cutoff modulation depth (use centered) */
	public static final int MOD_ENV2_FILTER_AMOUNT = 96;
	/** Mod envelope 2 LFO rate modulation depth (use centered) */
	public static final int MOD_ENV2_LFORATE_AMOUNT = 97;
	/** Mod envelope 2 OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_ENV2_OSC2_VOL_AMOUNT = 98;
	/** Mod envelope 2 noise level modulation depth (use centered) */
	public static final int MOD_ENV2_NOISE_AMOUNT = 99;

	/** Mod envelope 1 osc1 pulse-width modulation depth (use centered) */
	public static final int MOD_ENV1_PW1_AMOUNT = 100;
	/** Mod envelope 1 osc2 pulse-width modulation depth (use centered) */
	public static final int MOD_ENV1_PW2_AMOUNT = 101;

	/** BlepOscillator OSC1 pulse width (0..1) */
	public static final int OSC1_PULSE_WIDTH = 102;
	/** BlepOscillator OSC2 pulse width (0..1) */
	public static final int OSC2_PULSE_WIDTH = 103;
	/** BlepOscillator sub-oscillator level, the law of {@link #OSC1_LEVEL} */
	public static final int OSC_SUB_VOLUME = 104;
	/** BlepOscillator sub-oscillator divider, 4 steps 0, ⅓, ⅔, 1: ÷2 (−1 oct),
	 * ÷3 (an octave and a fifth down), ÷4 (−2 oct), ÷5 (two octaves and a
	 * major third down); patch format 14, was the −2 oct switch */
	public static final int OSC_SUB_DIVIDE = 105;
	/** BlepOscillator sub-oscillator wave, 3 steps 0, ½, 1: triangle, saw,
	 * square (was the Square switch: its 0 and 1 kept their waves) */
	public static final int OSC_SUB_WAVE = 106;

	/** LFO osc1 pulse-width modulation amount (use centered) */
	public static final int MOD_PW1_AMOUNT = 107;
	/** LFO osc2 pulse-width modulation amount (use centered) */
	public static final int MOD_PW2_AMOUNT = 108;

	/** Channel pressure -> osc1 pitch modulation amount (use centered) */
	public static final int MOD_PRESS_PITCH_AMOUNT = 109;
	/** Channel pressure -> osc2 pitch modulation amount (use centered) */
	public static final int MOD_PRESS_PITCH2_AMOUNT = 110;
	/** Channel pressure -> filter cutoff modulation amount (use centered) */
	public static final int MOD_PRESS_FILTER_AMOUNT = 111;
	/** Channel pressure -> LFO depth (additive to MOD_AMOUNT_COMBINED) */
	public static final int MOD_PRESS_LFO_AMOUNT = 112;

	/** OSC2 keyboard tracking: 0 = OSC2 fixed-frequency (ring-mod use), >0 = follows pitch */
	public static final int OSC2_KEYTRACKING = 113;

	// Indices 114+ — expanded mod matrix: new sources (keyboard, velocity) and
	// filled-in cells for existing sources. All depth params use centered convention (0.5 = no mod).

	/** Mod envelope 1 velocity sensitivity: >0 = scale by note velocity */
	public static final int MOD_ENV1_VEL_SENS = 114;
	/** Mod envelope 2 velocity sensitivity: >0 = scale by note velocity */
	public static final int MOD_ENV2_VEL_SENS = 115;

	/** LFO → OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_LFO_OSC2VOL_AMOUNT = 116;
	/** LFO → ring mod depth modulation amount (use centered) */
	public static final int MOD_LFO_RING_AMOUNT = 117;
	/** LFO → noise level modulation depth (use centered) */
	public static final int MOD_LFO_NOISE_AMOUNT = 118;
	/** LFO → LFO rate self-modulation depth (use centered) */
	public static final int MOD_LFO_LFORATE_AMOUNT = 119;

	/** Mod envelope 1 → OSC2 wave form modulation depth (use centered) */
	public static final int MOD_ENV1_WAVE2_AMOUNT = 120;
	/** Mod envelope 1 → filter 1 cutoff modulation depth (use centered) */
	public static final int MOD_ENV1_FILTER1_AMOUNT = 121;
	/** Mod envelope 1 → filter 2 cutoff modulation depth (use centered) */
	public static final int MOD_ENV1_FILTER2_AMOUNT = 122;
	/** Mod envelope 1 → OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_ENV1_OSC2VOL_AMOUNT = 123;
	/** Mod envelope 1 → LFO rate modulation depth (use centered) */
	public static final int MOD_ENV1_LFORATE_AMOUNT = 124;

	/** Mod envelope 2 → OSC1 wave form modulation depth (use centered) */
	public static final int MOD_ENV2_WAVE1_AMOUNT = 125;
	/** Mod envelope 2 → OSC2 wave form modulation depth (use centered) */
	public static final int MOD_ENV2_WAVE2_AMOUNT = 126;
	/** Mod envelope 2 → filter 2 cutoff modulation depth (use centered) */
	public static final int MOD_ENV2_FILTER2_AMOUNT = 127;
	/** Mod envelope 2 → ring mod depth modulation amount (use centered) */
	public static final int MOD_ENV2_RING_AMOUNT = 128;

	/** Channel pressure → OSC1 pulse-width modulation depth (use centered) */
	public static final int MOD_PRESS_PW1_AMOUNT = 129;
	/** Channel pressure → OSC2 pulse-width modulation depth (use centered) */
	public static final int MOD_PRESS_PW2_AMOUNT = 130;
	/** Channel pressure → OSC1 wave form modulation depth (use centered) */
	public static final int MOD_PRESS_WAVE1_AMOUNT = 131;
	/** Channel pressure → OSC2 wave form modulation depth (use centered) */
	public static final int MOD_PRESS_WAVE2_AMOUNT = 132;
	/** Channel pressure → filter 2 cutoff modulation depth (use centered) */
	public static final int MOD_PRESS_FILTER2_AMOUNT = 133;
	/** Channel pressure → OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_PRESS_OSC2VOL_AMOUNT = 134;
	/** Channel pressure → ring mod depth modulation amount (use centered) */
	public static final int MOD_PRESS_RING_AMOUNT = 135;
	/** Channel pressure → noise level modulation depth (use centered) */
	public static final int MOD_PRESS_NOISE_AMOUNT = 136;
	/** Channel pressure → delay time modulation depth (use centered) */
	public static final int MOD_PRESS_DELAY_AMOUNT = 137;

	/** Keyboard tracking → OSC1 pitch modulation depth (use centered; center = A4) */
	public static final int MOD_KEY_PITCH1_AMOUNT = 138;
	/** Keyboard tracking → OSC2 pitch modulation depth (use centered) */
	public static final int MOD_KEY_PITCH2_AMOUNT = 139;
	/** Keyboard tracking → OSC1 pulse-width modulation depth (use centered) */
	public static final int MOD_KEY_PW1_AMOUNT = 140;
	/** Keyboard tracking → OSC2 pulse-width modulation depth (use centered) */
	public static final int MOD_KEY_PW2_AMOUNT = 141;
	/** Keyboard tracking → OSC1 wave form modulation depth (use centered) */
	public static final int MOD_KEY_WAVE1_AMOUNT = 142;
	/** Keyboard tracking → OSC2 wave form modulation depth (use centered) */
	public static final int MOD_KEY_WAVE2_AMOUNT = 143;
	/** Keyboard tracking → filter 1 cutoff modulation depth (use centered) */
	public static final int MOD_KEY_FILTER1_AMOUNT = 144;
	/** Keyboard tracking → filter 2 cutoff modulation depth (use centered) */
	public static final int MOD_KEY_FILTER2_AMOUNT = 145;
	/** Keyboard tracking → OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_KEY_OSC2VOL_AMOUNT = 146;
	/** Keyboard tracking → ring mod depth modulation amount (use centered) */
	public static final int MOD_KEY_RING_AMOUNT = 147;
	/** Keyboard tracking → noise level modulation depth (use centered) */
	public static final int MOD_KEY_NOISE_AMOUNT = 148;
	/** Keyboard tracking → LFO rate modulation depth (use centered) */
	public static final int MOD_KEY_LFORATE_AMOUNT = 149;

	/** Velocity → OSC1 pulse-width modulation depth (use centered) */
	public static final int MOD_VEL_PW1_AMOUNT = 150;
	/** Velocity → OSC2 pulse-width modulation depth (use centered) */
	public static final int MOD_VEL_PW2_AMOUNT = 151;
	/** Velocity → OSC1 wave form modulation depth (use centered) */
	public static final int MOD_VEL_WAVE1_AMOUNT = 152;
	/** Velocity → OSC2 wave form modulation depth (use centered) */
	public static final int MOD_VEL_WAVE2_AMOUNT = 153;
	/** Velocity → filter 1 cutoff modulation depth (use centered) */
	public static final int MOD_VEL_FILTER1_AMOUNT = 154;
	/** Velocity → filter 2 cutoff modulation depth (use centered) */
	public static final int MOD_VEL_FILTER2_AMOUNT = 155;
	/** Velocity → OSC 1/2 mix modulation depth (use centered) */
	public static final int MOD_VEL_OSC2VOL_AMOUNT = 156;
	/** Velocity → ring mod depth modulation amount (use centered) */
	public static final int MOD_VEL_RING_AMOUNT = 157;
	/** Velocity → noise level modulation depth (use centered) */
	public static final int MOD_VEL_NOISE_AMOUNT = 158;

	// index 159 reserved

	// LFO output amount as a mod target (indices 174-179).
	// All sources modulate MOD_AMOUNT_COMBINED additively on top of MOD_AMOUNT_BASE.
	public static final int MOD_ENV1_LFOAMT_AMOUNT  = 174;
	public static final int MOD_ENV2_LFOAMT_AMOUNT  = 175;
	public static final int MOD_PRESS_LFOAMT_AMOUNT = 176;
	public static final int MOD_WHEEL_LFOAMT_AMOUNT = 177;
	public static final int MOD_KEY_LFOAMT_AMOUNT   = 178;
	public static final int MOD_VEL_LFOAMT_AMOUNT   = 179;

	// MK2 bass booster: 80 Hz band-pass added to the voice mix (see BassBooster).
	public static final int BASS_BOOSTER_LEVEL = 180;

	// Additive spectrum (AdditiveOscillator), per oscillator: formant position
	// and focus, stretch (bipolar), comb spacing, and which spectrum control
	// the matrix Wave / PW columns modulate (6 choices, see ADD_MOD_DESTS).
	public static final int ADD1_FORMANT = 181;
	public static final int ADD2_FORMANT = 182;
	public static final int ADD1_FOCUS = 183;
	public static final int ADD2_FOCUS = 184;
	public static final int ADD1_STRETCH = 185;
	public static final int ADD2_STRETCH = 186;
	public static final int ADD1_COMB = 187;
	public static final int ADD2_COMB = 188;
	// 189–192: Additive's old picks, what its two grid columns modulated:
	// no path since the slots (patch format 23), read by its migration only
	public static final int ADD1_WAVE_DEST = 189;
	public static final int ADD2_WAVE_DEST = 190;
	public static final int ADD1_PW_DEST = 191;
	public static final int ADD2_PW_DEST = 192;
	// Shimmer: a fixed random detune per partial (OSC 2's: ADD2_SHIMMER).
	// 193 was the shared spectral Decay, read only by the migration to
	// patch format 20 (ADD1_CONTOUR, ADD2_CONTOUR took over): no path.
	public static final int ADD_DECAY_V19 = 193;
	public static final int ADD1_SHIMMER = 194;

	// Exciter (ExciterOscillator), string 2's own burst and damping. String 1
	// keeps OSC1_WAVE (Excite); its Damping is EXC1_DAMPING (OSC2_WAVE before
	// patch format 16). Patches before version 4 have one Excite and Damping
	// for both strings (PresetHandler.migrate).
	public static final int EXC2_EXCITE = 195;
	public static final int EXC2_DAMPING = 196;
	// Exciter, per string: Decay = ring time independent of Damping (1 = no
	// extra loss, ExciterOscillator.decaySeconds), Position = pluck point along the
	// string (0 = off, 1 = the middle). Defaults keep the sound of older patches.
	public static final int EXC1_DECAY = 197;
	public static final int EXC2_DECAY = 198;
	public static final int EXC1_POSITION = 199;
	public static final int EXC2_POSITION = 200;

	// LFO 2 (indices 201-233): its own rate / shape / key trig / amount, its
	// matrix row (as LFO 1's, plus LFO 1 amount and rate as cross-modulation
	// targets) and the matrix columns "LFO 2 amt" / "LFO 2 rate". Depths are
	// centred (0.5 = no modulation); amount 0 keeps older patches unchanged.
	public static final int LFO2_RATE = 201;
	public static final int LFO2_TYPE = 202;
	public static final int LFO2_RESET = 203;
	public static final int LFO2_AMOUNT_BASE = 204;
	public static final int MOD_LFO2_PITCH_AMOUNT = 205;
	public static final int MOD_LFO2_PITCH2_AMOUNT = 206;
	public static final int MOD_LFO2_PW1_AMOUNT = 207;
	public static final int MOD_LFO2_PW2_AMOUNT = 208;
	public static final int MOD_LFO2_WAVE1_AMOUNT = 209;
	public static final int MOD_LFO2_WAVE2_AMOUNT = 210;
	public static final int MOD_LFO2_FILTER1_AMOUNT = 211;
	public static final int MOD_LFO2_FILTER2_AMOUNT = 212;
	public static final int MOD_LFO2_NOISE_AMOUNT = 213;
	public static final int MOD_LFO2_RING_AMOUNT = 214;
	public static final int MOD_LFO2_DELAY_AMOUNT = 215;
	/** LFO 2 → LFO 1 amount */
	public static final int MOD_LFO2_LFOAMT_AMOUNT = 216;
	/** LFO 2 → LFO 1 rate */
	public static final int MOD_LFO2_LFORATE_AMOUNT = 217;
	public static final int MOD_LFO2_OSC2VOL_AMOUNT = 218;
	public static final int MOD_LFO2_VOL_AMOUNT = 219;
	/** LFO 2 → its own rate */
	public static final int MOD_LFO2_LFO2RATE_AMOUNT = 220;
	// sources → LFO 2 amount
	public static final int MOD_LFO_LFO2AMT_AMOUNT = 221;
	public static final int MOD_ENV1_LFO2AMT_AMOUNT = 222;
	public static final int MOD_ENV2_LFO2AMT_AMOUNT = 223;
	public static final int MOD_WHEEL_LFO2AMT_AMOUNT = 224;
	public static final int MOD_PRESS_LFO2AMT_AMOUNT = 225;
	public static final int MOD_VEL_LFO2AMT_AMOUNT = 226;
	public static final int MOD_KEY_LFO2AMT_AMOUNT = 227;
	// sources → LFO 2 rate
	public static final int MOD_LFO_LFO2RATE_AMOUNT = 228;
	public static final int MOD_ENV1_LFO2RATE_AMOUNT = 229;
	public static final int MOD_ENV2_LFO2RATE_AMOUNT = 230;
	public static final int MOD_WHEEL_LFO2RATE_AMOUNT = 231;
	public static final int MOD_PRESS_LFO2RATE_AMOUNT = 232;
	public static final int MOD_KEY_LFO2RATE_AMOUNT = 233;
	// MIDI clock sync switches (sync.TempoClock), all off by default: the
	// rate / loop length / delay time faders step through note values
	public static final int LFO1_SYNC = 234;
	public static final int LFO2_SYNC = 235;
	public static final int MOD_ENV1_SYNC = 236;
	public static final int MOD_ENV2_SYNC = 237;
	public static final int FILTER1_ENV_SYNC = 238;
	public static final int FILTER2_ENV_SYNC = 239;
	public static final int AMP_ENV_SYNC = 240;
	public static final int DELAY_SYNC = 241;

	// Turing machine (indices 242-280, modules.mod.TuringMachine): a looping
	// line of step values, its clock and change controls, its matrix row (the
	// targets of LFO 2's row plus LFO 2 amount) and the step values themselves
	// (kept with the patch, written by the engine). Depths are centred (0.5 =
	// no modulation), so older patches sound the same.
	public static final int TURING_LENGTH = 242;
	public static final int TURING_CHANCE = 243;
	public static final int TURING_JITTER = 244;
	public static final int TURING_RATE = 245;
	public static final int TURING_SYNC = 246;
	/** Step on each note-on instead of the clock; the voice holds its step. */
	public static final int TURING_KEY = 247;
	public static final int MOD_TURING_PITCH_AMOUNT = 248;
	public static final int MOD_TURING_PITCH2_AMOUNT = 249;
	public static final int MOD_TURING_PW1_AMOUNT = 250;
	public static final int MOD_TURING_PW2_AMOUNT = 251;
	public static final int MOD_TURING_WAVE1_AMOUNT = 252;
	public static final int MOD_TURING_WAVE2_AMOUNT = 253;
	public static final int MOD_TURING_FILTER1_AMOUNT = 254;
	public static final int MOD_TURING_FILTER2_AMOUNT = 255;
	public static final int MOD_TURING_NOISE_AMOUNT = 256;
	public static final int MOD_TURING_RING_AMOUNT = 257;
	public static final int MOD_TURING_DELAY_AMOUNT = 258;
	public static final int MOD_TURING_LFOAMT_AMOUNT = 259;
	public static final int MOD_TURING_LFORATE_AMOUNT = 260;
	public static final int MOD_TURING_OSC2VOL_AMOUNT = 261;
	public static final int MOD_TURING_VOL_AMOUNT = 262;
	public static final int MOD_TURING_LFO2AMT_AMOUNT = 263;
	public static final int MOD_TURING_LFO2RATE_AMOUNT = 264;
	/** First of the 16 step values (0..1 = -1..1); not a control. */
	public static final int TURING_STEP_FIRST = 265;
	public static final int TURING_STEP_COUNT = 16;
	/** Chorus Type ({@link ChorusType}): Sweep, Ensemble, Flanger at 0, ½, 1
	 * (Chorus.java). Until patch format 20 a switch: > 0 was Ensemble. The path
	 * keeps its old name, stored patches carry it. */
	public static final int CHORUS_TYPE = 281;
	// Reverb (Freeverb): REVERB_ONE_KNOB is its Amount (wet/dry) since patch
	// format 8; the room it also set is in Size / Damp now (PresetHandler.migrate
	// derives them from the old knob). Width and Pre-delay are new (1 and 0 =
	// as before).
	public static final int REVERB_SIZE = 282;
	public static final int REVERB_DAMP = 283;
	public static final int REVERB_WIDTH = 284;
	public static final int REVERB_PREDELAY = 285;
	// Chorus Rate / Depth: factors on the mode's own LFO rates and delay
	// swings (Chorus.rateFactor, depthFactor); .5 = ×1 = as before they existed
	public static final int CHORUS_RATE = 286;
	public static final int CHORUS_MOD_DEPTH = 287;

	// Matrix targets Res 1 / Res 2 (filter resonance) and the Amp Env's Attack
	// and Time (Decay and Release together), one depth per source in the
	// matrix's source order (LFO 1, LFO 2, Env 1, Env 2, Wheel, Pressure,
	// Velocity, Key, Turing). Bipolar, .5 = no modulation, so older patches
	// sound the same. The envelope times take their sources at note-on
	// (Attack, Decay) and note-off (Release).
	public static final int MOD_LFO_RES1_AMOUNT = 288;
	public static final int MOD_LFO2_RES1_AMOUNT = 289;
	public static final int MOD_ENV1_RES1_AMOUNT = 290;
	public static final int MOD_ENV2_RES1_AMOUNT = 291;
	public static final int MOD_WHEEL_RES1_AMOUNT = 292;
	public static final int MOD_PRESS_RES1_AMOUNT = 293;
	public static final int MOD_VEL_RES1_AMOUNT = 294;
	public static final int MOD_KEY_RES1_AMOUNT = 295;
	public static final int MOD_TURING_RES1_AMOUNT = 296;
	public static final int MOD_LFO_RES2_AMOUNT = 297;
	public static final int MOD_LFO2_RES2_AMOUNT = 298;
	public static final int MOD_ENV1_RES2_AMOUNT = 299;
	public static final int MOD_ENV2_RES2_AMOUNT = 300;
	public static final int MOD_WHEEL_RES2_AMOUNT = 301;
	public static final int MOD_PRESS_RES2_AMOUNT = 302;
	public static final int MOD_VEL_RES2_AMOUNT = 303;
	public static final int MOD_KEY_RES2_AMOUNT = 304;
	public static final int MOD_TURING_RES2_AMOUNT = 305;
	public static final int MOD_LFO_ATTACK_AMOUNT = 306;
	public static final int MOD_LFO2_ATTACK_AMOUNT = 307;
	public static final int MOD_ENV1_ATTACK_AMOUNT = 308;
	public static final int MOD_ENV2_ATTACK_AMOUNT = 309;
	public static final int MOD_WHEEL_ATTACK_AMOUNT = 310;
	public static final int MOD_PRESS_ATTACK_AMOUNT = 311;
	public static final int MOD_VEL_ATTACK_AMOUNT = 312;
	public static final int MOD_KEY_ATTACK_AMOUNT = 313;
	public static final int MOD_TURING_ATTACK_AMOUNT = 314;
	public static final int MOD_LFO_TIME_AMOUNT = 315;
	public static final int MOD_LFO2_TIME_AMOUNT = 316;
	public static final int MOD_ENV1_TIME_AMOUNT = 317;
	public static final int MOD_ENV2_TIME_AMOUNT = 318;
	public static final int MOD_WHEEL_TIME_AMOUNT = 319;
	public static final int MOD_PRESS_TIME_AMOUNT = 320;
	public static final int MOD_VEL_TIME_AMOUNT = 321;
	public static final int MOD_KEY_TIME_AMOUNT = 322;
	public static final int MOD_TURING_TIME_AMOUNT = 323;

	// FM (FmOscillator, indices 324-337): each oscillator is a modulator ->
	// carrier pair. Ratio = modulator : carrier in steps (FmOscillator.RATIOS),
	// Fine detunes the modulator, Amount is the modulation index (matrix: the
	// Wave n column), Feedback the modulator's self-modulation (matrix: the PW
	// n column), Mod / Car Wave one of eight wave shapes each (FmWaves). Decay
	// lets the index fall after note-on (0 = off), Key scales it across the
	// keyboard (centre = off). Only the FM engine reads them.
	public static final int FM1_RATIO = 324;
	public static final int FM2_RATIO = 325;
	public static final int FM1_FINE = 326;
	public static final int FM2_FINE = 327;
	public static final int FM1_AMOUNT = 328;
	public static final int FM2_AMOUNT = 329;
	public static final int FM1_FEEDBACK = 330;
	public static final int FM2_FEEDBACK = 331;
	public static final int FM1_MODWAVE = 332;
	public static final int FM2_MODWAVE = 333;
	public static final int FM1_CARWAVE = 334;
	public static final int FM2_CARWAVE = 335;
	/** the shared index Decay before patch format 20 (FM1_CONTOUR,
	 * FM2_CONTOUR took over): read only by the migration, no path */
	public static final int FM_DECAY_V19 = 336;
	/** Key scaling of OSC 1's index (OSC 2's: FM2_KEY) */
	public static final int FM1_KEY = 337;
	/** Reverb type ({@link ReverbType}): 0 Room (Freeverb), ½ Frost
	 * (FrostReverb, spectral snippets), 1 Plate (PlateReverb, Mutable
	 * Instruments Elements' plate); 0 keeps older patches unchanged. */
	public static final int REVERB_TYPE = 338;
	/** OSC 2's engine, as OSC_MODE (values: {@link #modeValue}) */
	public static final int OSC2_MODE = 339;
	/** Exciter: string 1's Damping, a parameter of its own since OSC 2 can be
	 * another engine, whose Wave OSC2_WAVE is */
	public static final int EXC1_DAMPING = 340;

	/** OSC 2's own VA sub: level, divider and wave as {@link #OSC_SUB_VOLUME},
	 * {@link #OSC_SUB_DIVIDE}, {@link #OSC_SUB_WAVE} (OSC 1's); it divides OSC
	 * 2's cycles, with OSC 2's hard sync on OSC 1's */
	public static final int OSC2_SUB_VOLUME = 341;
	public static final int OSC2_SUB_DIVIDE = 342;
	public static final int OSC2_SUB_WAVE = 343;

	// Granular (GranularOscillator, indices 344-359): each oscillator's own
	// grain controls, laws in GranularOscillator. Position is where grains
	// start in the sample (matrix: the Wave n column), Width the grain length
	// (matrix: the PW n column), Window its shape, Density grains per second,
	// Movement the playhead's speed (centre = freeze), Spray a random offset,
	// Root the key that plays the sample as it is, Key on: pitch follows the
	// note. The sample itself is a file name, kept with the patch, not here
	// (SampleLibrary). Only the Granular engine reads them.
	public static final int GRAN1_POSITION = 344;
	public static final int GRAN2_POSITION = 345;
	public static final int GRAN1_WIDTH = 346;
	public static final int GRAN2_WIDTH = 347;
	public static final int GRAN1_WINDOW = 348;
	public static final int GRAN2_WINDOW = 349;
	public static final int GRAN1_DENSITY = 350;
	public static final int GRAN2_DENSITY = 351;
	public static final int GRAN1_MOVEMENT = 352;
	public static final int GRAN2_MOVEMENT = 353;
	public static final int GRAN1_SPRAY = 354;
	public static final int GRAN2_SPRAY = 355;
	public static final int GRAN1_ROOT = 356;
	public static final int GRAN2_ROOT = 357;
	public static final int GRAN1_KEY = 358;
	public static final int GRAN2_KEY = 359;
	/** Granular: Movement plays the sample once (the playhead stops at its end,
	 * backwards at its start; no grain reads past it). Off (0) in older patches: they loop. */
	public static final int GRAN1_ONCE = 360;
	public static final int GRAN2_ONCE = 361;
	/** OSC 1's tuning against the played key, as OSC 2's (OSC2_TUNING,
	 * OSC2_TUNING_FINE): ±24 semitones, fine ±100 cents. 0.5 in older
	 * patches: untuned. */
	public static final int OSC1_TUNING = 362;
	public static final int OSC1_TUNING_FINE = 363;
	/** Contour (Additive, FM; laws in {@link de.privatepublic.pi.synth.modules.osc.Contour}):
	 * each oscillator's timbre over the note, one bipolar fader. Left of the
	 * centre a decay (Additive: the upper partials die away; FM: the index
	 * falls), the centre static, right of it a swell (Additive: the upper
	 * partials bloom in; FM: the index rises from 0). Patch format 20 split the
	 * shared Decay (ADD_DECAY_V19, FM_DECAY_V19) into these, and Shimmer and
	 * FM Key into ADD1/2_SHIMMER, FM1/2_KEY. */
	public static final int ADD1_CONTOUR = 364;
	public static final int ADD2_CONTOUR = 365;
	public static final int FM1_CONTOUR = 366;
	public static final int FM2_CONTOUR = 367;
	public static final int ADD2_SHIMMER = 368;
	public static final int FM2_KEY = 369;
	/** The Flanger's feedback (Chorus Type Flanger only): bipolar, .5 = none,
	 * the ends ±{@link de.privatepublic.pi.synth.modules.fx.Chorus#FLANGER_MAX_FEEDBACK}. */
	public static final int CHORUS_FEEDBACK = 370;
	/** The Turing machine's Lag: slews its output from step to step
	 * ({@link de.privatepublic.pi.synth.modules.mod.TuringMachine#lagMs}); 0 =
	 * off, so older patches play as before. */
	public static final int TURING_LAG = 371;

	// West (WestOscillator, indices 372-386): a complex oscillator after the
	// Buchla 259. An internal modulator (Mod Wave: sine, triangle, saw; Ratio:
	// free rates 0.1-16 Hz on the lowest steps, then FM's ratios to the note)
	// drives through-zero FM (Index; matrix: the PW n column) and AM (1 = ring)
	// of a sine, then a sine wavefolder (Timbre; matrix: the Wave n column) with
	// Symmetry (bipolar). Contour moves the fold depth over the note. OSC 2 can
	// take OSC 1's signal as its modulator (WEST2_MODSRC). Only the West engine
	// reads them; patch format 22.
	public static final int WEST1_RATIO = 372;
	public static final int WEST2_RATIO = 373;
	public static final int WEST1_INDEX = 374;
	public static final int WEST2_INDEX = 375;
	public static final int WEST1_MODWAVE = 376;
	public static final int WEST2_MODWAVE = 377;
	public static final int WEST1_TIMBRE = 378;
	public static final int WEST2_TIMBRE = 379;
	public static final int WEST1_SYM = 380;
	public static final int WEST2_SYM = 381;
	public static final int WEST1_AM = 382;
	public static final int WEST2_AM = 383;
	public static final int WEST1_CONTOUR = 384;
	public static final int WEST2_CONTOUR = 385;
	/** OSC 2's modulator: 0 its own, on = OSC 1's signal */
	public static final int WEST2_MODSRC = 386;

	// The lowpass gate (AnalogSynthVoice.lpgVactrol), the voice's last stage:
	// a vactrol follows the amp envelope and opens a lowpass on the voice's
	// output after the filters and, in LPG mode, the level too. 0 in older patches: VCA, as
	// before.
	/** 0 VCA (the amp envelope alone), ½ LPG (gain and lowpass), 1 LP (lowpass only) */
	public static final int LPG_MODE = 387;
	/** the vactrol's speed: its fall from 20 ms (0) to 600 ms (1), slower near closed */
	public static final int LPG_RESPONSE = 388;
	/** how far the lowpass opens at full level: 200 Hz (0) … 20 kHz (1) */
	public static final int LPG_COLOR = 389;
	/** the Amp Env plays attack and decay to zero on every note: note-off and Sustain ignored (not with Loop) */
	public static final int AMP_ENV_STRIKE = 390;

	// Modal (ModalOscillator, indices 451-466, patches/MODAL.md): a modal
	// resonator after Mutable Instruments Elements, 32 band-pass modes struck,
	// plucked, rained on, blown or bowed, or (OSC 2) driven by OSC 1's signal.
	// Geometry spaces the partials (plate … string at .27 … bar … glass),
	// Brightness damps the high modes, Damping sets the ring, Position the
	// pickup (.5: odd partials only, a closed tube); Exciter is a stepped
	// fader, Timbre the exciter's brightness, Contour moves Brightness over the
	// note, Meta is the exciter's own control (Mute, Pick, Density, Tube,
	// Pressure, Width). Only the Modal engine reads them; patch format 24.
	// Both oscillators since two voice threads (2026-12-21; OSC 2's alone
	// before: OSC 1's indices had no path, older patches don't carry them).
	public static final int MODAL1_GEOMETRY = 451;
	public static final int MODAL2_GEOMETRY = 452;
	public static final int MODAL1_BRIGHTNESS = 453;
	public static final int MODAL2_BRIGHTNESS = 454;
	public static final int MODAL1_DAMPING = 455;
	public static final int MODAL2_DAMPING = 456;
	public static final int MODAL1_POSITION = 457;
	public static final int MODAL2_POSITION = 458;
	public static final int MODAL1_EXCITER = 459;
	public static final int MODAL2_EXCITER = 460;
	public static final int MODAL1_TIMBRE = 461;
	public static final int MODAL2_TIMBRE = 462;
	public static final int MODAL1_CONTOUR = 463;
	public static final int MODAL2_CONTOUR = 464;
	public static final int MODAL1_META = 465;
	public static final int MODAL2_META = 466;

	/** Unison: how many voices play each note, 1..8 on eight even steps
	 * ({@link #unisonVoices}); in poly the voices are shared out in groups of that many. 0 = 1 voice: off, as in older patches. */
	public static final int UNISON = 467;
	/** Unison: how far apart the voices are tuned ({@link #unisonCents}). */
	public static final int UNISON_DETUNE = 468;
	/** The oscillators' levels, gain 0.75 · v⁴ each ({@link OscLevels}) */
	public static final int OSC1_LEVEL = 469;
	public static final int OSC2_LEVEL = 470;
	/** The filter and mod envelopes' Delay: the wait from the note-on to the
	 * attack, 16 s · v⁴, 0 = none (as in older patches). Once a note, not per
	 * loop; a note let go before it is over never starts the envelope. */
	public static final int FILTER1_ENV_DELAY = 471;
	public static final int FILTER2_ENV_DELAY = 472;
	public static final int MOD_ENV1_DELAY = 473;
	public static final int MOD_ENV2_DELAY = 474;
	/** The filter and mod envelopes' One Shot: every note plays the envelope
	 * once from its Delay to the end of its release, Sustain only the level
	 * where decay turns into release, whatever the key does; not with Loop.
	 * The Amp Env has its Strike. */
	public static final int FILTER1_ENV_ONESHOT = 475;
	public static final int FILTER2_ENV_ONESHOT = 476;
	public static final int MOD_ENV1_ONESHOT = 477;
	public static final int MOD_ENV2_ONESHOT = 478;
	/** Granular's Even: how far each grain is raised to the level of the
	 * sample's loudest stretch (sample.Loudness.evenGain), at most +24 dB;
	 * 0 = as recorded, as in older patches. */
	public static final int GRAN1_EVEN = 479;
	public static final int GRAN2_EVEN = 480;
	/** OSC 1's signal into OSC 2's FM, for four operators (with FM on OSC 1:
	 * two pairs in one voice): bipolar, below ½ into OSC 2's modulator (a
	 * stack), above it into its carrier, beside its own modulator; ½ = off,
	 * as in older patches (FmOscillator.osc1Radians). OSC 2 only. */
	public static final int FM2_OSC1 = 481;
	/** Granular on OSC 2 reads OSC 1's signal instead of a sample (LiveGrains;
	 * 0 = the sample, as in older patches), how much of the grains goes back
	 * into its recording (0 … 120 %), and the share of them that play backwards. */
	public static final int GRAN2_SOURCE = 482;
	public static final int GRAN2_FEEDBACK = 483;
	public static final int GRAN2_REVERSE = 484;
	/** Frost's Shimmer (the reverb Type; bipolar, ½ = off): snippets an octave
	 * up, then a fifth, a seventh, a ninth above that; to the left an octave
	 * down. Its Freeze: on from FrostReverb.FREEZE_AT, by its switch or a slot. */
	public static final int REVERB_SHIMMER = 485;
	public static final int REVERB_FREEZE = 486;
	/** the outermost unison voices at full Detune, in cents either way */
	private static final float UNISON_CENTS = 50f;

	/** The Unison fader's voices, before the Polyphony setting caps them. */
	public static int unisonVoices(final float val) {
		return 1 + Math.round(Math.max(0f, Math.min(1f, val)) * (POLYPHONY_MAX - 1));
	}

	/** The outermost unison voices' distance from the note at Detune {@code val}, in cents. */
	public static float unisonCents(final float val) {
		return val * val * UNISON_CENTS;
	}


	// Mod wheel as independent matrix source (indices 160-173).
	// Wheel signal = VAL[MOD_WHEEL] (0..1). Depth knobs are bipolar (0.5 = no mod).
	// MOD_AMOUNT_COMBINED is now driven by MOD_AMOUNT_BASE only; the wheel no longer
	// scales all LFO targets globally — it routes through these dedicated depth params.
	public static final int MOD_WHEEL_PITCH1_AMOUNT  = 160;
	public static final int MOD_WHEEL_PITCH2_AMOUNT  = 161;
	public static final int MOD_WHEEL_PW1_AMOUNT     = 162;
	public static final int MOD_WHEEL_PW2_AMOUNT     = 163;
	public static final int MOD_WHEEL_WAVE1_AMOUNT   = 164;
	public static final int MOD_WHEEL_WAVE2_AMOUNT   = 165;
	public static final int MOD_WHEEL_FILTER1_AMOUNT = 166;
	public static final int MOD_WHEEL_FILTER2_AMOUNT = 167;
	public static final int MOD_WHEEL_VOL_AMOUNT     = 168;
	public static final int MOD_WHEEL_OSC2VOL_AMOUNT = 169;
	public static final int MOD_WHEEL_RING_AMOUNT    = 170;
	public static final int MOD_WHEEL_NOISE_AMOUNT   = 171;
	public static final int MOD_WHEEL_LFORATE_AMOUNT = 172;
	public static final int MOD_WHEEL_DELAY_AMOUNT   = 173;

	public static final int[] SET_INTERPOLATED = new int[] {
		FILTER1_FREQ,
		FILTER2_FREQ,
		FILTER1_RESONANCE,
		FILTER2_RESONANCE,
		OSC1_LEVEL,
		OSC2_LEVEL,
		OSC2_AM,
		VOLUME,
		OVERDRIVE,
		CHORUS_DEPTH,
		REVERB_ONE_KNOB,
		REVERB_SIZE,
		REVERB_DAMP,
		REVERB_WIDTH,
		CHORUS_MOD_DEPTH,
		CHORUS_FEEDBACK,
		FILTER_PARALLEL_MIX,
		OSC_NOISE_LEVEL,
		DELAY_WET,
		DELAY_FEEDBACK,
		DELAY_RATE_RIGHT,
		OSC_SUB_VOLUME,
		OSC2_SUB_VOLUME,
		OSC1_PULSE_WIDTH,
		OSC2_PULSE_WIDTH,
		ADD1_FORMANT,
		ADD2_FORMANT,
		ADD1_FOCUS,
		ADD2_FOCUS,
		ADD1_STRETCH,
		ADD2_STRETCH,
		ADD1_COMB,
		ADD2_COMB,
		ADD1_SHIMMER,
		ADD2_SHIMMER,
		FM1_FINE,
		FM2_FINE,
		FM1_AMOUNT,
		FM2_AMOUNT,
		FM1_FEEDBACK,
		FM2_FEEDBACK,
		FM2_OSC1,
		GRAN2_FEEDBACK,
		WEST1_INDEX,
		WEST2_INDEX,
		WEST1_TIMBRE,
		WEST2_TIMBRE,
		WEST1_SYM,
		WEST2_SYM,
		WEST1_AM,
		WEST2_AM,
		MODAL1_GEOMETRY,
		MODAL2_GEOMETRY,
		MODAL1_BRIGHTNESS,
		MODAL2_BRIGHTNESS,
		MODAL1_DAMPING,
		MODAL2_DAMPING,
		MODAL1_POSITION,
		MODAL2_POSITION,
		MODAL1_TIMBRE,
		MODAL2_TIMBRE,
		LPG_COLOR,
		UNISON_DETUNE,
		// the slots' depths: an edit ramps, a patch load doesn't (setAll)
		SLOT_FIRST + 2, SLOT_FIRST + 7, SLOT_FIRST + 12, SLOT_FIRST + 17, SLOT_FIRST + 22, SLOT_FIRST + 27,
		SLOT_FIRST + 32, SLOT_FIRST + 37, SLOT_FIRST + 42, SLOT_FIRST + 47, SLOT_FIRST + 52, SLOT_FIRST + 57
	};
	public static final int SET_INTERPOLATED_SIZE = SET_INTERPOLATED.length;
	private static final boolean[] IS_INTERPOLATED = new boolean[PARAM_STORE_SIZE];
	static {
		for (int p : SET_INTERPOLATED) IS_INTERPOLATED[p] = true;
	}
	
	public static final EnvelopeParamConfig ENV_CONF_AMP = new EnvelopeParamConfig(AMP_ENV_A, AMP_ENV_D, AMP_ENV_S, AMP_ENV_R, AMP_ENV_VELOCITY_SENS, AMP_ENV_LOOP, AMP_ENV_SYNC, -1, -1);
	public static final EnvelopeParamConfig ENV_CONF_FILTER1 = new EnvelopeParamConfig(FILTER1_ENV_A, FILTER1_ENV_D, FILTER1_ENV_S, FILTER1_ENV_R, FILTER1_ENV_VELOCITY_SENS, FILTER1_ENV_LOOP, FILTER1_ENV_SYNC, FILTER1_ENV_DELAY, FILTER1_ENV_ONESHOT);
	public static final EnvelopeParamConfig ENV_CONF_FILTER2 = new EnvelopeParamConfig(FILTER2_ENV_A, FILTER2_ENV_D, FILTER2_ENV_S, FILTER2_ENV_R, FILTER2_ENV_VELOCITY_SENS, FILTER2_ENV_LOOP, FILTER2_ENV_SYNC, FILTER2_ENV_DELAY, FILTER2_ENV_ONESHOT);
	public static final EnvelopeParamConfig ENV_CONF_MOD_ENV = new EnvelopeParamConfig(MOD_ENV1_A, MOD_ENV1_D, MOD_ENV1_S, MOD_ENV1_R, MOD_ENV1_VEL_SENS, MOD_ENV1_LOOP, MOD_ENV1_SYNC, MOD_ENV1_DELAY, MOD_ENV1_ONESHOT);
	public static final EnvelopeParamConfig ENV_CONF_MOD_ENV2 = new EnvelopeParamConfig(MOD_ENV2_A, MOD_ENV2_D, MOD_ENV2_S, MOD_ENV2_R, MOD_ENV2_VEL_SENS, MOD_ENV2_LOOP, MOD_ENV2_SYNC, MOD_ENV2_DELAY, MOD_ENV2_ONESHOT);
	public static final String VERSION_STRING = "0.9";
	
	public static Freeverb reverbObject = null; // TODO more generic with interface and receiver handler!?
	public static PlateReverb plateObject = null;
	
	public static float limiterReductionValue = 0;
//	public static Limiter limiterObject = null;
	
	static {
		
		final String[] basenames = new String[]{"A-","A#","B-","C-","C#","D-","D#","E-","F-","F#","G-","G#"};
		for (int i=0;i<128;++i) {
			MIDI_NOTE_FREQUENCY_HZ[i] = (float) (ROOT_FREQUENCY*Math.pow(Math.pow(2d, i-69d), 1/12d));
			if (i<21) {
				MIDI_NOTE_NAME[i] = "---";
			}
			else {
				MIDI_NOTE_NAME[i] = basenames[(i-21)%basenames.length]+((i-12)/basenames.length);
			}
		}
		
		// map osc paths to params
		
		// amplifier
		OSC_PATH[VOLUME] = "/amp/volume"; // TODO paths as constants!
		OSC_PATH[OVERDRIVE] = "/fx/overdrive";
		OSC_PATH[CHORUS_DEPTH] = "/fx/chorus/drywet";
		OSC_PATH[REVERB_ONE_KNOB] = "/fx/reverb/oneknob";
		OSC_PATH[SPREAD] = "/fx/spread";
		OSC_PATH[BASS_BOOSTER_LEVEL] = "/amp/bassboost";
		OSC_PATH[DELAY_WET] = "/fx/delay/wet";
		OSC_PATH[DELAY_RATE] = "/fx/delay/rate";
		OSC_PATH[DELAY_FEEDBACK] = "/fx/delay/feedback";
		OSC_PATH[AMP_ENV_A] = "/amp/env/1";
		OSC_PATH[AMP_ENV_D] = "/amp/env/2";
		OSC_PATH[AMP_ENV_S] = "/amp/env/3";
		OSC_PATH[AMP_ENV_R] = "/amp/env/4";
		OSC_PATH[AMP_ENV_VELOCITY_SENS] = "/amp/velocity";
		OSC_PATH[AMP_ENV_LOOP] = "/amp/env/loop";
		
		// oscillators
		OSC_PATH[OSC1_LEVEL] = "/osc/1/level";
		OSC_PATH[OSC2_LEVEL] = "/osc/2/level";
		OSC_PATH[OSC_NOISE_LEVEL] = "/osc/noiselevel";
		OSC_PATH[OSC1_WAVE] = "/osc/1/wave";
		OSC_PATH[OSC1_WAVE_SET] = "/osc/1/waveset";
		OSC_PATH[OSC2_WAVE] = "/osc/2/wave";
		OSC_PATH[OSC2_WAVE_SET] = "/osc/2/waveset";
		OSC_PATH[OSC2_TUNING] = "/osc/2/tuning";
		OSC_PATH[OSC2_TUNING_FINE] = "/osc/2/tuning/fine";
		OSC_PATH[OSC1_TUNING] = "/osc/1/tuning";
		OSC_PATH[OSC1_TUNING_FINE] = "/osc/1/tuning/fine";
		OSC_PATH[OSC2_SYNC] = "/osc/2/sync";
		OSC_PATH[OSC2_AM] = "/osc/2/am";
		OSC_PATH[OSC_GLIDE_RATE] = "/osc/gliderate";
		OSC_PATH[OSC_MONO] = "/osc/mono";
		OSC_PATH[UNISON] = "/osc/unison";
		OSC_PATH[UNISON_DETUNE] = "/osc/unison/detune";
//		OSC_PATH[UNUSED_RELIC] = "/osc/mode/va";
		OSC_PATH[OSC_MODE] = "/osc/mode"; // OSC 1
		OSC_PATH[OSC2_MODE] = "/osc/2/mode";
		
		// modulation
		OSC_PATH[MOD_RATE] = "/mod/1/rate";
		OSC_PATH[MOD_AMOUNT_BASE] = "/mod/1/amount";
		OSC_PATH[MOD_LFO_TYPE] = "/mod/1/type";
		OSC_PATH[MOD_LFO_RESET] = "/mod/1/reset";
		OSC_PATH[MOD_ENV1_A] = "/mod/env/1";
		OSC_PATH[MOD_ENV1_D] = "/mod/env/2";
		OSC_PATH[MOD_ENV1_S] = "/mod/env/3";
		OSC_PATH[MOD_ENV1_R] = "/mod/env/4";
		OSC_PATH[MOD_ENV1_LOOP] = "/mod/env/loop";
		OSC_PATH[MOD_WHEEL] = "/play/mod/wheel";
		
		// filters
		OSC_PATH[FILTER1_TYPE] = "/filter/1/type";
		OSC_PATH[FILTER1_FREQ] = "/filter/1/freq";
		OSC_PATH[FILTER1_RESONANCE] = "/filter/1/res";
		OSC_PATH[FILTER1_ON] = "/filter/1/enable";
		OSC_PATH[FILTER1_TRACK_KEYBOARD] = "/filter/1/kbdtracking";
		OSC_PATH[FILTER1_ENV_A] = "/filter/1/env/1";
		OSC_PATH[FILTER1_ENV_D] = "/filter/1/env/2";
		OSC_PATH[FILTER1_ENV_S] = "/filter/1/env/3";
		OSC_PATH[FILTER1_ENV_R] = "/filter/1/env/4";
		OSC_PATH[FILTER1_ENV_DEPTH] = "/filter/1/env/amount";
		OSC_PATH[FILTER1_ENV_LOOP] = "/filter/1/env/loop";
		OSC_PATH[FILTER1_ENV_VELOCITY_SENS] = "/filter/1/velocity";
		OSC_PATH[FILTER1_OVERLOAD] = "/filter/1/overload";
		
		OSC_PATH[FILTER2_TYPE] = "/filter/2/type"; 
		OSC_PATH[FILTER2_FREQ] = "/filter/2/freq";
		OSC_PATH[FILTER2_RESONANCE] = "/filter/2/res";
		OSC_PATH[FILTER2_ON] = "/filter/2/enable";
		OSC_PATH[FILTER2_TRACK_KEYBOARD] = "/filter/2/kbdtracking";
		OSC_PATH[FILTER2_ENV_A] = "/filter/2/env/1";
		OSC_PATH[FILTER2_ENV_D] = "/filter/2/env/2";
		OSC_PATH[FILTER2_ENV_S] = "/filter/2/env/3";
		OSC_PATH[FILTER2_ENV_R] = "/filter/2/env/4";
		OSC_PATH[FILTER2_ENV_DEPTH] = "/filter/2/env/amount";
		OSC_PATH[FILTER2_ENV_LOOP] = "/filter/2/env/loop";
		OSC_PATH[FILTER2_ENV_VELOCITY_SENS] = "/filter/2/velocity";
		OSC_PATH[FILTER2_OVERLOAD] = "/filter/2/overload";
		
		OSC_PATH[FILTER_PARALLEL] = "/filter/parallel";
		OSC_PATH[FILTER_PARALLEL_MIX] = "/filter/parallelmix";

		// new params for control-rate / BlepOscillator / dual-delay migration
		OSC_PATH[DELAY_TYPE] = "/fx/delay/type";
		OSC_PATH[DELAY_RATE_RIGHT] = "/fx/delay/rateright";

		OSC_PATH[MOD_ENV2_A] = "/mod/env/2/1";
		OSC_PATH[MOD_ENV2_D] = "/mod/env/2/2";
		OSC_PATH[MOD_ENV2_S] = "/mod/env/2/3";
		OSC_PATH[MOD_ENV2_R] = "/mod/env/2/4";
		OSC_PATH[MOD_ENV2_LOOP] = "/mod/env/2/loop";


		OSC_PATH[OSC1_PULSE_WIDTH] = "/osc/1/pw";
		OSC_PATH[OSC2_PULSE_WIDTH] = "/osc/2/pw";
		OSC_PATH[OSC_SUB_VOLUME] = "/osc/sub/volume";
		OSC_PATH[OSC_SUB_DIVIDE] = "/osc/sub/divide";
		OSC_PATH[OSC_SUB_WAVE] = "/osc/sub/wave";
		OSC_PATH[OSC2_SUB_VOLUME] = "/osc/2/sub/volume";
		OSC_PATH[OSC2_SUB_DIVIDE] = "/osc/2/sub/divide";
		OSC_PATH[OSC2_SUB_WAVE] = "/osc/2/sub/wave";



		OSC_PATH[OSC2_KEYTRACKING] = "/osc/2/keytrack";

		// expanded mod matrix (indices 114+)
		OSC_PATH[MOD_ENV1_VEL_SENS] = "/mod/env/velsens";
		OSC_PATH[MOD_ENV2_VEL_SENS] = "/mod/env/2/velsens";









		OSC_PATH[ADD1_FORMANT] = "/osc/1/add/formant";
		OSC_PATH[ADD2_FORMANT] = "/osc/2/add/formant";
		OSC_PATH[ADD1_FOCUS] = "/osc/1/add/focus";
		OSC_PATH[ADD2_FOCUS] = "/osc/2/add/focus";
		OSC_PATH[ADD1_STRETCH] = "/osc/1/add/stretch";
		OSC_PATH[ADD2_STRETCH] = "/osc/2/add/stretch";
		OSC_PATH[ADD1_COMB] = "/osc/1/add/comb";
		OSC_PATH[ADD2_COMB] = "/osc/2/add/comb";
		OSC_PATH[ADD1_SHIMMER] = "/osc/1/add/shimmer";
		OSC_PATH[ADD2_SHIMMER] = "/osc/2/add/shimmer";
		OSC_PATH[ADD1_CONTOUR] = "/osc/1/add/contour";
		OSC_PATH[ADD2_CONTOUR] = "/osc/2/add/contour";
		OSC_PATH[EXC1_DAMPING] = "/osc/1/exc/damping";
		OSC_PATH[EXC2_EXCITE] = "/osc/2/exc/excite";
		OSC_PATH[EXC2_DAMPING] = "/osc/2/exc/damping";
		OSC_PATH[EXC1_DECAY] = "/osc/1/exc/decay";
		OSC_PATH[EXC2_DECAY] = "/osc/2/exc/decay";
		OSC_PATH[EXC1_POSITION] = "/osc/1/exc/position";
		OSC_PATH[EXC2_POSITION] = "/osc/2/exc/position";
		OSC_PATH[FM1_RATIO] = "/osc/1/fm/ratio";
		OSC_PATH[FM2_RATIO] = "/osc/2/fm/ratio";
		OSC_PATH[FM1_FINE] = "/osc/1/fm/fine";
		OSC_PATH[FM2_FINE] = "/osc/2/fm/fine";
		OSC_PATH[FM1_AMOUNT] = "/osc/1/fm/amount";
		OSC_PATH[FM2_AMOUNT] = "/osc/2/fm/amount";
		OSC_PATH[FM1_FEEDBACK] = "/osc/1/fm/feedback";
		OSC_PATH[FM2_FEEDBACK] = "/osc/2/fm/feedback";
		OSC_PATH[FM1_MODWAVE] = "/osc/1/fm/modwave";
		OSC_PATH[FM2_MODWAVE] = "/osc/2/fm/modwave";
		OSC_PATH[FM1_CARWAVE] = "/osc/1/fm/carwave";
		OSC_PATH[FM2_CARWAVE] = "/osc/2/fm/carwave";
		OSC_PATH[FM1_KEY] = "/osc/1/fm/key";
		OSC_PATH[FM2_KEY] = "/osc/2/fm/key";
		OSC_PATH[FM2_OSC1] = "/osc/2/fm/osc1";
		OSC_PATH[FM1_CONTOUR] = "/osc/1/fm/contour";
		OSC_PATH[FM2_CONTOUR] = "/osc/2/fm/contour";
		OSC_PATH[WEST1_RATIO] = "/osc/1/west/ratio";
		OSC_PATH[WEST2_RATIO] = "/osc/2/west/ratio";
		OSC_PATH[WEST1_INDEX] = "/osc/1/west/index";
		OSC_PATH[WEST2_INDEX] = "/osc/2/west/index";
		OSC_PATH[WEST1_MODWAVE] = "/osc/1/west/modwave";
		OSC_PATH[WEST2_MODWAVE] = "/osc/2/west/modwave";
		OSC_PATH[WEST1_TIMBRE] = "/osc/1/west/timbre";
		OSC_PATH[WEST2_TIMBRE] = "/osc/2/west/timbre";
		OSC_PATH[WEST1_SYM] = "/osc/1/west/symmetry";
		OSC_PATH[WEST2_SYM] = "/osc/2/west/symmetry";
		OSC_PATH[WEST1_AM] = "/osc/1/west/am";
		OSC_PATH[WEST2_AM] = "/osc/2/west/am";
		OSC_PATH[WEST1_CONTOUR] = "/osc/1/west/contour";
		OSC_PATH[WEST2_CONTOUR] = "/osc/2/west/contour";
		OSC_PATH[WEST2_MODSRC] = "/osc/2/west/modsrc";
		for (int o = 0; o < 2; o++) {
			final String m = "/osc/" + (o + 1) + "/modal/";
			OSC_PATH[MODAL1_GEOMETRY + o] = m + "geometry";
			OSC_PATH[MODAL1_BRIGHTNESS + o] = m + "brightness";
			OSC_PATH[MODAL1_DAMPING + o] = m + "damping";
			OSC_PATH[MODAL1_POSITION + o] = m + "position";
			OSC_PATH[MODAL1_EXCITER + o] = m + "exciter";
			OSC_PATH[MODAL1_TIMBRE + o] = m + "timbre";
			OSC_PATH[MODAL1_CONTOUR + o] = m + "contour";
			OSC_PATH[MODAL1_META + o] = m + "meta";
		}
		OSC_PATH[LPG_MODE] = "/amp/lpg/mode";
		OSC_PATH[LPG_RESPONSE] = "/amp/lpg/response";
		OSC_PATH[LPG_COLOR] = "/amp/lpg/color";
		OSC_PATH[AMP_ENV_STRIKE] = "/amp/env/strike";
		OSC_PATH[REVERB_TYPE] = "/fx/reverb/type";
		OSC_PATH[REVERB_SHIMMER] = "/fx/reverb/shimmer";
		OSC_PATH[REVERB_FREEZE] = "/fx/reverb/freeze";
		OSC_PATH[GRAN1_POSITION] = "/osc/1/gran/position";
		OSC_PATH[GRAN2_POSITION] = "/osc/2/gran/position";
		OSC_PATH[GRAN1_WIDTH] = "/osc/1/gran/width";
		OSC_PATH[GRAN2_WIDTH] = "/osc/2/gran/width";
		OSC_PATH[GRAN1_WINDOW] = "/osc/1/gran/window";
		OSC_PATH[GRAN2_WINDOW] = "/osc/2/gran/window";
		OSC_PATH[GRAN1_DENSITY] = "/osc/1/gran/density";
		OSC_PATH[GRAN2_DENSITY] = "/osc/2/gran/density";
		OSC_PATH[GRAN1_MOVEMENT] = "/osc/1/gran/movement";
		OSC_PATH[GRAN2_MOVEMENT] = "/osc/2/gran/movement";
		OSC_PATH[GRAN1_SPRAY] = "/osc/1/gran/spray";
		OSC_PATH[GRAN2_SPRAY] = "/osc/2/gran/spray";
		OSC_PATH[GRAN1_ROOT] = "/osc/1/gran/root";
		OSC_PATH[GRAN2_ROOT] = "/osc/2/gran/root";
		OSC_PATH[GRAN1_KEY] = "/osc/1/gran/key";
		OSC_PATH[GRAN2_KEY] = "/osc/2/gran/key";
		OSC_PATH[GRAN1_ONCE] = "/osc/1/gran/once";
		OSC_PATH[GRAN2_ONCE] = "/osc/2/gran/once";
		OSC_PATH[GRAN1_EVEN] = "/osc/1/gran/even";
		OSC_PATH[GRAN2_EVEN] = "/osc/2/gran/even";
		OSC_PATH[GRAN2_SOURCE] = "/osc/2/gran/source";
		OSC_PATH[GRAN2_FEEDBACK] = "/osc/2/gran/feedback";
		OSC_PATH[GRAN2_REVERSE] = "/osc/2/gran/reverse";

		// LFO 2
		OSC_PATH[LFO2_RATE] = "/mod/2/rate";
		OSC_PATH[LFO2_TYPE] = "/mod/2/type";
		OSC_PATH[LFO2_RESET] = "/mod/2/reset";
		OSC_PATH[LFO2_AMOUNT_BASE] = "/mod/2/amount";
		OSC_PATH[LFO1_SYNC] = "/mod/1/sync";
		OSC_PATH[LFO2_SYNC] = "/mod/2/sync";
		OSC_PATH[MOD_ENV1_SYNC] = "/mod/env/sync";
		OSC_PATH[MOD_ENV1_DELAY] = "/mod/env/delay";
		OSC_PATH[MOD_ENV1_ONESHOT] = "/mod/env/oneshot";
		OSC_PATH[MOD_ENV2_SYNC] = "/mod/env/2/sync";
		OSC_PATH[MOD_ENV2_DELAY] = "/mod/env/2/delay";
		OSC_PATH[MOD_ENV2_ONESHOT] = "/mod/env/2/oneshot";
		OSC_PATH[FILTER1_ENV_SYNC] = "/filter/1/env/sync";
		OSC_PATH[FILTER1_ENV_DELAY] = "/filter/1/env/delay";
		OSC_PATH[FILTER1_ENV_ONESHOT] = "/filter/1/env/oneshot";
		OSC_PATH[FILTER2_ENV_SYNC] = "/filter/2/env/sync";
		OSC_PATH[FILTER2_ENV_DELAY] = "/filter/2/env/delay";
		OSC_PATH[FILTER2_ENV_ONESHOT] = "/filter/2/env/oneshot";
		OSC_PATH[AMP_ENV_SYNC] = "/amp/env/sync";
		OSC_PATH[DELAY_SYNC] = "/fx/delay/sync";
		OSC_PATH[TURING_LENGTH] = "/turing/length";
		OSC_PATH[TURING_CHANCE] = "/turing/chance";
		OSC_PATH[TURING_JITTER] = "/turing/jitter";
		OSC_PATH[TURING_RATE] = "/turing/rate";
		OSC_PATH[TURING_SYNC] = "/turing/sync";
		OSC_PATH[TURING_KEY] = "/turing/key";
		OSC_PATH[TURING_LAG] = "/turing/lag";
		for (int i = 0; i < TURING_STEP_COUNT; i++) {
			OSC_PATH[TURING_STEP_FIRST + i] = "/turing/step/" + (i + 1);
		}
		OSC_PATH[CHORUS_TYPE] = "/fx/chorus/ensemble";
		OSC_PATH[REVERB_SIZE] = "/fx/reverb/size";
		OSC_PATH[REVERB_DAMP] = "/fx/reverb/damp";
		OSC_PATH[REVERB_WIDTH] = "/fx/reverb/width";
		OSC_PATH[REVERB_PREDELAY] = "/fx/reverb/predelay";
		OSC_PATH[CHORUS_RATE] = "/fx/chorus/rate";
		OSC_PATH[CHORUS_MOD_DEPTH] = "/fx/chorus/depth";
		OSC_PATH[CHORUS_FEEDBACK] = "/fx/chorus/feedback";

		// the modulation slots (ModMatrix): slot n at SLOT_FIRST + 5·(n − 1),
		// its source, target, depth, via and invert; one line each (tools/patches.py reads them)
		OSC_PATH[391] = "/mtx/1/source";
		OSC_PATH[392] = "/mtx/1/target";
		OSC_PATH[393] = "/mtx/1/depth";
		OSC_PATH[394] = "/mtx/1/via";
		OSC_PATH[395] = "/mtx/1/invert";
		OSC_PATH[396] = "/mtx/2/source";
		OSC_PATH[397] = "/mtx/2/target";
		OSC_PATH[398] = "/mtx/2/depth";
		OSC_PATH[399] = "/mtx/2/via";
		OSC_PATH[400] = "/mtx/2/invert";
		OSC_PATH[401] = "/mtx/3/source";
		OSC_PATH[402] = "/mtx/3/target";
		OSC_PATH[403] = "/mtx/3/depth";
		OSC_PATH[404] = "/mtx/3/via";
		OSC_PATH[405] = "/mtx/3/invert";
		OSC_PATH[406] = "/mtx/4/source";
		OSC_PATH[407] = "/mtx/4/target";
		OSC_PATH[408] = "/mtx/4/depth";
		OSC_PATH[409] = "/mtx/4/via";
		OSC_PATH[410] = "/mtx/4/invert";
		OSC_PATH[411] = "/mtx/5/source";
		OSC_PATH[412] = "/mtx/5/target";
		OSC_PATH[413] = "/mtx/5/depth";
		OSC_PATH[414] = "/mtx/5/via";
		OSC_PATH[415] = "/mtx/5/invert";
		OSC_PATH[416] = "/mtx/6/source";
		OSC_PATH[417] = "/mtx/6/target";
		OSC_PATH[418] = "/mtx/6/depth";
		OSC_PATH[419] = "/mtx/6/via";
		OSC_PATH[420] = "/mtx/6/invert";
		OSC_PATH[421] = "/mtx/7/source";
		OSC_PATH[422] = "/mtx/7/target";
		OSC_PATH[423] = "/mtx/7/depth";
		OSC_PATH[424] = "/mtx/7/via";
		OSC_PATH[425] = "/mtx/7/invert";
		OSC_PATH[426] = "/mtx/8/source";
		OSC_PATH[427] = "/mtx/8/target";
		OSC_PATH[428] = "/mtx/8/depth";
		OSC_PATH[429] = "/mtx/8/via";
		OSC_PATH[430] = "/mtx/8/invert";
		OSC_PATH[431] = "/mtx/9/source";
		OSC_PATH[432] = "/mtx/9/target";
		OSC_PATH[433] = "/mtx/9/depth";
		OSC_PATH[434] = "/mtx/9/via";
		OSC_PATH[435] = "/mtx/9/invert";
		OSC_PATH[436] = "/mtx/10/source";
		OSC_PATH[437] = "/mtx/10/target";
		OSC_PATH[438] = "/mtx/10/depth";
		OSC_PATH[439] = "/mtx/10/via";
		OSC_PATH[440] = "/mtx/10/invert";
		OSC_PATH[441] = "/mtx/11/source";
		OSC_PATH[442] = "/mtx/11/target";
		OSC_PATH[443] = "/mtx/11/depth";
		OSC_PATH[444] = "/mtx/11/via";
		OSC_PATH[445] = "/mtx/11/invert";
		OSC_PATH[446] = "/mtx/12/source";
		OSC_PATH[447] = "/mtx/12/target";
		OSC_PATH[448] = "/mtx/12/depth";
		OSC_PATH[449] = "/mtx/12/via";
		OSC_PATH[450] = "/mtx/12/invert";

		// defaults!
		setToDefaults();
		
		// the display timer: meter, limiter, Turing line, live modulation marks,
		// VIEW_HZ times a second (30: measured on the Pi 4B 2026-12-17, +25-35 % of
		// one core in the kiosk and no dropouts; 60 Hz or CSS transitions cost twice that)

		Timer timer = new Timer("LimiterState", true);
		timer.schedule(new TimerTask() {
			private boolean lastWasGood = false;
			private boolean meterWasSilent = false;
			@Override
			public void run() {
				if (HTTP_SEND_PERFORMACE_DATA) {
					// output level meter: per-channel peak since the last tick
					final float l = SynthPiAudioClient.METER_PEAK[0], r = SynthPiAudioClient.METER_PEAK[1];
					SynthPiAudioClient.METER_PEAK[0] = SynthPiAudioClient.METER_PEAK[1] = 0;
					final boolean silent = l < 0.0005f && r < 0.0005f;
					if (!silent || !meterWasSilent) {
						ControlMessageDispatcher.INSTANCE.sendToAll(String.format(java.util.Locale.ROOT, "/meter/out=%.4f,%.4f\n", l, r));
					}
					meterWasSilent = silent;
					// Turing machine step display (desktop): the line and the step
					// last played, when either changed
					final String tm = turingView();
					if (!tm.equals(turingViewSent)) {
						turingViewSent = tm;
						ControlMessageDispatcher.INSTANCE.sendToAll(tm);
					}
					// live modulation marks (modview.js): where the matrix puts the
					// controls now, and how far it can
					final String mv = de.privatepublic.pi.synth.modules.ModView.view(!silent);
					if (!mv.equals(modViewSent)) {
						modViewSent = mv;
						ControlMessageDispatcher.INSTANCE.sendToAll(mv);
					}
					final String ev = de.privatepublic.pi.synth.modules.ModView.envelopes();
					if (!ev.equals(envViewSent)) {
						envViewSent = ev;
						ControlMessageDispatcher.INSTANCE.sendToAll(ev);
					}
					final String mr = de.privatepublic.pi.synth.modules.ModView.range();
					if (!mr.equals(modRangeSent)) {
						modRangeSent = mr;
						ControlMessageDispatcher.INSTANCE.sendToAll(mr);
					}
					// the LFO module's header: where each LFO is in its cycle
					final String lv = de.privatepublic.pi.synth.modules.ModView.lfos();
					if (!lv.equals(lfoViewSent)) {
						lfoViewSent = lv;
						ControlMessageDispatcher.INSTANCE.sendToAll(lv);
					}
					// aftertouch on the desktop's keys (keyboard.js)
					final String pv = pressureView();
					if (!pv.equals(pressureViewSent)) {
						pressureViewSent = pv;
						ControlMessageDispatcher.INSTANCE.sendToAll(pv);
					}
					// Granular's picture: where its grains are (desktop), where they
					// start in steps (the Pi page: changes only when that line moves)
					final String gv = de.privatepublic.pi.synth.modules.ModView.grains();
					if (!gv.equals(granViewSent)) {
						granViewSent = gv;
						ControlMessageDispatcher.INSTANCE.sendToAll(gv);
					}
					// (at most GRAN_HEAD_HZ: the kiosk's cost follows its repaints)
					if (++granHeadTick >= VIEW_HZ / GRAN_HEAD_HZ) {
						granHeadTick = 0;
						final String gh = de.privatepublic.pi.synth.modules.ModView.heads();
						if (!gh.equals(granHeadSent)) {
							granHeadSent = gh;
							ControlMessageDispatcher.INSTANCE.sendToAll(gh);
						}
					}
					// additive pad: which partials the sounding note's Nyquist
					// fade cuts, when that changed (most notes cut nothing)
					final String nq = de.privatepublic.pi.synth.modules.osc.AdditiveOscillator.nyquistView();
					if (!nq.equals(nyquistViewSent)) {
						nyquistViewSent = nq;
						ControlMessageDispatcher.INSTANCE.sendToAll(nq);
					}
					float val = limiterReductionValue;
					if (val>1) {
						val = (val-1)*.2f+1;
						ControlMessageDispatcher.INSTANCE.sendToAll("/label/limiter/reduction="+val);
						lastWasGood = false;
					}
					else {
						if (!lastWasGood) {
							ControlMessageDispatcher.INSTANCE.sendToAll("/label/limiter/reduction=1");
							lastWasGood = true;	
						}
					}
				}
			}
		}, 2000, 1000 / VIEW_HZ);

		
	}
	
	private static float[] DEFAULT_VALUES;

	/** Default value of every parameter (shared: clone before modifying). */
	public static float[] defaultValues() {
		if (DEFAULT_VALUES == null) {
			final float[] d = new float[PARAM_STORE_SIZE];
			d[VOLUME] = 0.79f;
			d[FILTER1_FREQ] = 0.5f;
			d[FILTER2_FREQ] = 0.5f;
			d[FILTER1_TYPE] = 0;
			d[FILTER2_TYPE] = 1f/6;
			d[FILTER1_ENV_DEPTH] = 0.5f;
			d[FILTER2_ENV_DEPTH] = 0.5f;
			d[OSC_MODE] = 0;
			d[OSC2_MODE] = 0;
			d[OSC_NOISE_LEVEL] = 0;
			d[OSC_GAIN_V26] = .8f;
			d[OSC1_WAVE] = 0.3333334f;
			d[OSC2_WAVE] = 0.5f;
			d[OSC2_TUNING_FINE] = 0.66667f;
			d[AMP_ENV_S] = 1;
			d[OSC_1_2_MIX] = .5f;
			OscLevels.setMix(d, .5f, .8f);
			d[MOD_RATE] = .666667f;
			d[MOD_FILTER1_AMOUNT] = .5f;
			d[MOD_FILTER2_AMOUNT] = .5f;
			d[MOD_WAVE1_AMOUNT] = .5f;
			d[MOD_WAVE2_AMOUNT] = .5f;
			d[MOD_PITCH_AMOUNT] = .5f;
			d[MOD_PITCH2_AMOUNT] = .5f;
			d[FILTER1_ENV_VELOCITY_SENS] = 0;
			d[OSC2_TUNING] = .5f;
			d[OSC1_TUNING] = .5f;
			d[OSC1_TUNING_FINE] = .5f;
			d[FILTER1_TRACK_KEYBOARD] = .5f;
			d[FILTER2_TRACK_KEYBOARD] = .5f;
			d[FILTER1_ON] = 0;
			d[FILTER_PARALLEL_MIX] = .5f;
			d[FILTER_PARALLEL] = 0;
			d[MOD_ENV1_PITCH_AMOUNT] = .5f;
			d[MOD_ENV1_PITCH2_AMOUNT] = .5f;
			d[MOD_ENV1_WAVE_AMOUNT] = .5f;
			d[MOD_ENV1_NOISE_AMOUNT] = .5f;
			d[MOD_ENV1_AM_AMOUNT] = .5f;
			d[DELAY_RATE] = .66f;
			// the room the old one-knob reverb had at .5
			d[REVERB_SIZE] = .5f;
			d[REVERB_DAMP] = .55f;
			d[REVERB_WIDTH] = 1f;
			d[REVERB_SHIMMER] = .5f;
			d[CHORUS_RATE] = .5f;
			d[CHORUS_MOD_DEPTH] = .5f;
			d[CHORUS_FEEDBACK] = .5f;
			d[DELAY_RATE_RIGHT] = .66f;
			d[MIDI_VELOCITY_CURVE] = 0.0f;

			// new defaults: centered mod depths at 0.5 (= 0 effective), PW at 0.5 (= square),
			// env2 has sustain=1 so it doesn't gate signal when introduced later, sub osc off.
			d[OSC1_PULSE_WIDTH] = .5f;
			d[OSC2_PULSE_WIDTH] = .5f;
			d[OSC_SUB_VOLUME] = 0;
			d[OSC2_SUB_VOLUME] = 0;
			d[OSC2_KEYTRACKING] = 1f;
			d[MOD_ENV2_S] = 1f;
			d[MOD_ENV2_PITCH_AMOUNT] = .5f;
			d[MOD_ENV2_PITCH2_AMOUNT] = .5f;
			d[MOD_ENV2_PW1_AMOUNT] = .5f;
			d[MOD_ENV2_PW2_AMOUNT] = .5f;
			d[MOD_ENV2_FILTER_AMOUNT] = .5f;
			d[MOD_ENV2_LFORATE_AMOUNT] = .5f;
			d[MOD_ENV2_OSC2_VOL_AMOUNT] = .5f;
			d[MOD_ENV2_NOISE_AMOUNT] = .5f;
			d[MOD_ENV1_PW1_AMOUNT] = .5f;
			d[MOD_ENV1_PW2_AMOUNT] = .5f;
			d[MOD_PW1_AMOUNT] = .5f;
			d[MOD_PW2_AMOUNT] = .5f;
			d[MOD_PRESS_PITCH_AMOUNT] = .5f;
			d[MOD_PRESS_PITCH2_AMOUNT] = .5f;
			d[MOD_PRESS_FILTER_AMOUNT] = .5f;
			d[MOD_PRESS_LFO_AMOUNT] = .5f;
			d[MOD_VOL_AMOUNT] = .5f;
			d[MOD_DELAY_TIME_AMOUNT] = .5f;

			// expanded mod matrix defaults (all depth params center at 0.5 = no modulation)
			d[MOD_LFO_OSC2VOL_AMOUNT] = .5f;
			d[MOD_LFO_RING_AMOUNT] = .5f;
			d[MOD_LFO_NOISE_AMOUNT] = .5f;
			d[MOD_LFO_LFORATE_AMOUNT] = .5f;

			d[MOD_ENV1_WAVE2_AMOUNT] = .5f;
			d[MOD_ENV1_FILTER1_AMOUNT] = .5f;
			d[MOD_ENV1_FILTER2_AMOUNT] = .5f;
			d[MOD_ENV1_OSC2VOL_AMOUNT] = .5f;
			d[MOD_ENV1_LFORATE_AMOUNT] = .5f;

			d[MOD_ENV2_WAVE1_AMOUNT] = .5f;
			d[MOD_ENV2_WAVE2_AMOUNT] = .5f;
			d[MOD_ENV2_FILTER2_AMOUNT] = .5f;
			d[MOD_ENV2_RING_AMOUNT] = .5f;

			d[MOD_PRESS_PW1_AMOUNT] = .5f;
			d[MOD_PRESS_PW2_AMOUNT] = .5f;
			d[MOD_PRESS_WAVE1_AMOUNT] = .5f;
			d[MOD_PRESS_WAVE2_AMOUNT] = .5f;
			d[MOD_PRESS_FILTER2_AMOUNT] = .5f;
			d[MOD_PRESS_OSC2VOL_AMOUNT] = .5f;
			d[MOD_PRESS_RING_AMOUNT] = .5f;
			d[MOD_PRESS_NOISE_AMOUNT] = .5f;
			d[MOD_PRESS_DELAY_AMOUNT] = .5f;

			d[MOD_KEY_PITCH1_AMOUNT] = .5f;
			d[MOD_KEY_PITCH2_AMOUNT] = .5f;
			d[MOD_KEY_PW1_AMOUNT] = .5f;
			d[MOD_KEY_PW2_AMOUNT] = .5f;
			d[MOD_KEY_WAVE1_AMOUNT] = .5f;
			d[MOD_KEY_WAVE2_AMOUNT] = .5f;
			d[MOD_KEY_FILTER1_AMOUNT] = .5f;
			d[MOD_KEY_FILTER2_AMOUNT] = .5f;
			d[MOD_KEY_OSC2VOL_AMOUNT] = .5f;
			d[MOD_KEY_RING_AMOUNT] = .5f;
			d[MOD_KEY_NOISE_AMOUNT] = .5f;
			d[MOD_KEY_LFORATE_AMOUNT] = .5f;

			d[MOD_VEL_PW1_AMOUNT] = .5f;
			d[MOD_VEL_PW2_AMOUNT] = .5f;
			d[MOD_VEL_WAVE1_AMOUNT] = .5f;
			d[MOD_VEL_WAVE2_AMOUNT] = .5f;
			d[MOD_VEL_FILTER1_AMOUNT] = .5f;
			d[MOD_VEL_FILTER2_AMOUNT] = .5f;
			d[MOD_VEL_OSC2VOL_AMOUNT] = .5f;
			d[MOD_VEL_RING_AMOUNT] = .5f;
			d[MOD_VEL_NOISE_AMOUNT] = .5f;

			// LFO Depth: full by default, so a matrix cell works as soon as it is
			// set; turn it down for a source (e.g. the wheel) to bring the LFO in
			d[MOD_AMOUNT_BASE] = 1f;
			d[LFO2_AMOUNT_BASE] = 1f;
			d[MOD_ENV1_LFOAMT_AMOUNT] = .5f;
			d[MOD_ENV2_LFOAMT_AMOUNT] = .5f;
			d[MOD_PRESS_LFOAMT_AMOUNT] = .5f;
			d[MOD_WHEEL_LFOAMT_AMOUNT] = .5f;
			d[MOD_KEY_LFOAMT_AMOUNT] = .5f;
			d[MOD_VEL_LFOAMT_AMOUNT] = .5f;

			d[MOD_WHEEL_PITCH1_AMOUNT] = .5f;
			d[MOD_WHEEL_PITCH2_AMOUNT] = .5f;
			d[MOD_WHEEL_PW1_AMOUNT] = .5f;
			d[MOD_WHEEL_PW2_AMOUNT] = .5f;
			d[MOD_WHEEL_WAVE1_AMOUNT] = .5f;
			d[MOD_WHEEL_WAVE2_AMOUNT] = .5f;
			d[MOD_WHEEL_FILTER1_AMOUNT] = .5f;
			d[MOD_WHEEL_FILTER2_AMOUNT] = .5f;
			d[MOD_WHEEL_VOL_AMOUNT] = .5f;
			d[MOD_WHEEL_OSC2VOL_AMOUNT] = .5f;
			d[MOD_WHEEL_RING_AMOUNT] = .5f;
			d[MOD_WHEEL_NOISE_AMOUNT] = .5f;
			d[MOD_WHEEL_LFORATE_AMOUNT] = .5f;
			d[MOD_WHEEL_DELAY_AMOUNT] = .5f;
			d[ADD1_FORMANT] = .5f;
			d[ADD2_FORMANT] = .5f;
			d[ADD1_STRETCH] = .5f;
			d[ADD2_STRETCH] = .5f;
			// Wave column -> Bright (0), PW column -> Odd/Even (1 of 5)
			d[ADD1_PW_DEST] = .2f;
			d[ADD2_PW_DEST] = .2f;
			// string 2 starts like string 1
			d[EXC2_EXCITE] = d[OSC1_WAVE];
			d[EXC1_DAMPING] = .5f;
			d[EXC2_DAMPING] = d[EXC1_DAMPING];
			// no extra loss, plucked nowhere in particular: the sound before these existed
			d[EXC1_DECAY] = 1;
			d[EXC2_DECAY] = 1;
			// FM: both pairs at ratio 1, a moderate index, no feedback, sines;
			// Contour static, no key scaling
			d[FM1_RATIO] = FmOscillator.ratioValue(1);
			d[FM2_RATIO] = FmOscillator.ratioValue(1);
			d[FM1_FINE] = .5f;
			d[FM2_FINE] = .5f;
			d[FM1_AMOUNT] = .35f;
			d[FM2_AMOUNT] = .35f;
			d[FM1_KEY] = .5f;
			d[FM2_KEY] = .5f;
			d[FM2_OSC1] = .5f; // off
			// Contour static (Additive, FM)
			d[ADD1_CONTOUR] = .5f;
			d[ADD2_CONTOUR] = .5f;
			d[FM1_CONTOUR] = .5f;
			d[FM2_CONTOUR] = .5f;
			// Granular: 50 ms Hann grains, ~30 a second, the playhead at
			// ×1 from the start, no spray, root C3, following the keys
			for (int o = 0; o < 2; o++) {
				d[GRAN1_WIDTH + o] = .5f;
				d[GRAN1_DENSITY + o] = .65f;
				d[GRAN1_MOVEMENT + o] = .75f;
				d[GRAN1_ROOT + o] = GranularOscillator.rootValue(GranularOscillator.ROOT_DEFAULT);
				d[GRAN1_KEY + o] = 1;
			}
			// West: a ×1 modulator, a little FM, a gentle fold, Symmetry
			// and Contour centred, no AM, its own modulator
			for (int o = 0; o < 2; o++) {
				d[WEST1_RATIO + o] = WestOscillator.ratioValue(1);
				d[WEST1_INDEX + o] = .2f;
				d[WEST1_TIMBRE + o] = .3f;
				d[WEST1_SYM + o] = .5f;
				d[WEST1_CONTOUR + o] = .5f;
			}
			// Modal: a stiff bar struck by a mallet, ringing a few seconds,
			// struck off-centre; Contour static, every exciter's own control
			// in its middle
			for (int o = 0; o < 2; o++) {
				d[MODAL1_GEOMETRY + o] = .6f;
				d[MODAL1_BRIGHTNESS + o] = .6f;
				d[MODAL1_DAMPING + o] = .3f; // up = more damping: ~6 s
				d[MODAL1_POSITION + o] = .3f;
				d[MODAL1_TIMBRE + o] = .6f;
				d[MODAL1_CONTOUR + o] = .5f;
				d[MODAL1_META + o] = .5f;
			}
			// the lowpass gate: VCA (off); a medium vactrol, opening to ~5 kHz
			d[LPG_RESPONSE] = .4f;
			d[LPG_COLOR] = .7f;
			d[UNISON_DETUNE] = .5f; // unheard until Unison is on
			// LFO 2: off (amount 0), a few Hz, every depth neutral
			d[LFO2_RATE] = .5f;
			d[MOD_LFO2_PITCH_AMOUNT] = .5f;
			d[MOD_LFO2_PITCH2_AMOUNT] = .5f;
			d[MOD_LFO2_PW1_AMOUNT] = .5f;
			d[MOD_LFO2_PW2_AMOUNT] = .5f;
			d[MOD_LFO2_WAVE1_AMOUNT] = .5f;
			d[MOD_LFO2_WAVE2_AMOUNT] = .5f;
			d[MOD_LFO2_FILTER1_AMOUNT] = .5f;
			d[MOD_LFO2_FILTER2_AMOUNT] = .5f;
			d[MOD_LFO2_NOISE_AMOUNT] = .5f;
			d[MOD_LFO2_RING_AMOUNT] = .5f;
			d[MOD_LFO2_DELAY_AMOUNT] = .5f;
			d[MOD_LFO2_LFOAMT_AMOUNT] = .5f;
			d[MOD_LFO2_LFORATE_AMOUNT] = .5f;
			d[MOD_LFO2_OSC2VOL_AMOUNT] = .5f;
			d[MOD_LFO2_VOL_AMOUNT] = .5f;
			d[MOD_LFO2_LFO2RATE_AMOUNT] = .5f;
			d[MOD_LFO_LFO2AMT_AMOUNT] = .5f;
			d[MOD_ENV1_LFO2AMT_AMOUNT] = .5f;
			d[MOD_ENV2_LFO2AMT_AMOUNT] = .5f;
			d[MOD_WHEEL_LFO2AMT_AMOUNT] = .5f;
			d[MOD_PRESS_LFO2AMT_AMOUNT] = .5f;
			d[MOD_VEL_LFO2AMT_AMOUNT] = .5f;
			d[MOD_KEY_LFO2AMT_AMOUNT] = .5f;
			d[MOD_LFO_LFO2RATE_AMOUNT] = .5f;
			d[MOD_ENV1_LFO2RATE_AMOUNT] = .5f;
			d[MOD_ENV2_LFO2RATE_AMOUNT] = .5f;
			d[MOD_WHEEL_LFO2RATE_AMOUNT] = .5f;
			d[MOD_PRESS_LFO2RATE_AMOUNT] = .5f;
			d[MOD_KEY_LFO2RATE_AMOUNT] = .5f;
			// LFO1_SYNC .. DELAY_SYNC: 0 (off), so older patches sound the same
			d[TURING_LENGTH] = (8 - 2) / 14f;
			d[TURING_CHANCE] = 0f;
			d[TURING_JITTER] = .5f;
			d[TURING_RATE] = .6f;
			for (int i = MOD_TURING_PITCH_AMOUNT; i <= MOD_TURING_LFO2RATE_AMOUNT; i++) {
				d[i] = .5f;
			}
			for (int i = MOD_LFO_RES1_AMOUNT; i <= MOD_TURING_TIME_AMOUNT; i++) {
				d[i] = .5f;
			}
			// the slots: empty (depth ½), but slot 1 LFO 1 → Cutoff 1 and slot 2
			// LFO 1 → Pitch, at depth ½: the default CC map moves those two depths
			for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
				d[ModMatrix.param(sl, ModMatrix.F_DEPTH)] = .5f;
			}
			d[ModMatrix.param(0, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_LFO1);
			d[ModMatrix.param(0, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.T_CUTOFF1);
			d[ModMatrix.param(1, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_LFO1);
			d[ModMatrix.param(1, ModMatrix.F_TARGET)] = ModMatrix.value(ModMatrix.T_PITCH);
			// a fixed line, so a fresh sound has steps to play
			final java.util.Random line = new java.util.Random(0x7E57L);
			for (int i = 0; i < TURING_STEP_COUNT; i++) {
				d[TURING_STEP_FIRST + i] = line.nextFloat();
			}
			DEFAULT_VALUES = d;
		}
		return DEFAULT_VALUES;
	}

	private static String turingViewSent = "";
	private static String nyquistViewSent = "";
	private static String envViewSent = "/env/view=\n";
	private static String lfoViewSent = "/lfo/view=\n";
	private static final String NO_PRESSURE = "/play/pressure=0;\n";
	private static String pressureViewSent = NO_PRESSURE;
	private static String granViewSent = "/gran/view=;\n";
	private static String granHeadSent = "/gran/head=;\n";
	private static int granHeadTick = 0;
	/** Updates of the Pi page's Granular line a second (/gran/head): the kiosk
	 * repaints each one; at 30 a fast playhead cost it ~35 points of a core
	 * (Pi 4B, 2026-12-17) */
	public static final int GRAN_HEAD_HZ = 10;
	private static String modViewSent = "/mod/view=\n", modRangeSent = "/mod/range=\n";

	/** "/play/pressure=channel;note:v,note:v,...": aftertouch as it came in, after
	 * the Pressure Curve, 0..127; only keys with pressure of their own are listed. */
	public static String pressureView() {
		final int channel = Math.round(CHANNEL_PRESSURE_TARGET * 127);
		StringBuilder b = null;
		for (int n = 0; n < KEY_PRESSURE.length; n++) {
			final int v = Math.round(KEY_PRESSURE[n] * 127);
			if (v == 0) continue;
			if (b == null) b = new StringBuilder(64).append("/play/pressure=").append(channel).append(';');
			else b.append(',');
			b.append(n).append(':').append(v);
		}
		if (b != null) return b.append('\n').toString();
		return channel == 0 ? NO_PRESSURE : "/play/pressure=" + channel + ";\n";
	}

	/** "/turing/view=step;v1,v2,..." (the loop's values, -1..1, two decimals). */
	public static String turingView() {
		final int len = de.privatepublic.pi.synth.modules.mod.TuringMachine.length();
		final StringBuilder b = new StringBuilder(24 + len * 6).append("/turing/view=")
				.append(Math.min(de.privatepublic.pi.synth.modules.mod.TuringMachine.viewStep, len - 1)).append(';');
		for (int i = 0; i < len; i++) {
			if (i > 0) b.append(',');
			b.append(Math.round(VALC[TURING_STEP_FIRST + i] * 100) / 100f);
		}
		return b.append('\n').toString();
	}

	public static void setToDefaults() {
		final float[] d = defaultValues();
		for (int i=0;i<PARAM_STORE_SIZE;++i) {
			setDirectly(i, d[i]);
		}
		P.VAL[P.PITCH_BEND] = 0;
		P.VAL_RAW_MIDI[P.PITCH_BEND] = 8192;
		P.VAL[P.CHORUS_LFO_RATE] = 1/12f;
		P.VALX[P.CHORUS_LFO_RATE] =  (float) Math.pow(P.VAL[P.CHORUS_LFO_RATE], 4);
		P.VAL[P.CHORUS_LFO_TYPE] = 0;
		ModMatrix.snap();
	}
	
	public static void set(int index, float val) {
		if (index==CHORUS_LFO_RATE || index==CHORUS_LFO_TYPE) {
			return; // ugly, but these are immutable and only set by defaults
		}
		// Every parameter is 0..1. A value from outside (a websocket frame, an
		// edited patch file) beyond that threw on the enum lookups (filter type,
		// routing, engine) or drove the DSP to infinity; NaN keeps the old value.
		if (!(val >= 0f)) {
			if (val != val) return;
			val = 0f;
		}
		else if (val > 1f) {
			val = 1f;
		}
		// Wave-set index is computed as (int)(val * WAVE_SET_COUNT) at every
		// audio buffer; val == 1.0 would multiply to WAVE_SET_COUNT and walk
		// off the end of the WAVES array. The MIDI path already caps inputs
		// at 126/127; mirror that here so the websocket UI's 0..1 rotaries
		// can't push the engine into an OOB read.
		if (index==OSC1_WAVE_SET || index==OSC2_WAVE_SET) {
			val = Math.min(val, 126f/127f);
		}
		TARGET_VAL[index] = val;
		if (!isSetInterpolated(index)) {
			setDirectly(index, val);
		}
		else {
			TARGET_STEP_COUNT[index] = 0;
		}
	}
	
	/**
	 * Sets every parameter (a whole patch) as with {@link #set}: interpolated
	 * ones ramp from their current value, the rest switch at once.
	 */
	public static void setAll(final float[] values) {
		for (int i=0;i<PARAM_STORE_SIZE;++i) {
			set(i, values[i]);
		}
		// the slots: depths at once (no ramp from the last patch's), the codes
		// taken without a fade (a switch is silent for a few buffers anyway)
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			final int ix = ModMatrix.param(s, ModMatrix.F_DEPTH);
			setDirectly(ix, TARGET_VAL[ix]);
		}
		ModMatrix.snap();
		VAL_RAW_MIDI[PITCH_BEND] = 8192; // as after setToDefaults()
	}

	/** Sets a parameter at once, as a patch load does (tools, random patches,
	 * the warm-up): a slot's codes are taken without the fade. */
	public static void setNow(final int index, final float val) {
		setDirectly(index, val);
		if (isSlotParam(index)) ModMatrix.snap();
	}

	private static final AtomicReference<float[]> PENDING_PATCH = new AtomicReference<>();

	/**
	 * Patch load: hands all values to the audio thread, which applies them
	 * at the start of its next buffer, so no buffer is rendered with half a
	 * patch. (Setting parameters one by one from the loader thread let the
	 * audio thread render buffers in states no patch has, e.g. everything
	 * at its default: on the Pi 3B that threw away compiled voice code and
	 * overloaded the audio for ~250 ms while notes were held.) Waits until
	 * applied; without running audio it applies the values itself.
	 */
	public static synchronized void setAllAtBufferStart(final float[] values) {
		// Wait for APPLIED_PATCH, not for PENDING_PATCH to empty: the audio
		// thread takes the values before it has set them, and a caller that
		// went on at once (markPatchClean) saw half the old patch and marked
		// the freshly loaded one as edited. Synchronized: a second load must
		// not replace values the first one is still waiting for.
		PENDING_PATCH.set(values);
		final long t0 = System.nanoTime();
		while (APPLIED_PATCH != values) {
			final long waited = System.nanoTime() - t0;
			if (waited > 50_000_000L && PENDING_PATCH.compareAndSet(values, null)) {
				setAll(values); // no audio thread took it
				break;
			}
			if (waited > 1_000_000_000L) {
				break; // taken but never finished (audio thread died)
			}
			LockSupport.parkNanos(500_000);
		}
		APPLIED_PATCH = null;
	}

	/** The values the audio thread last finished applying from {@link #PENDING_PATCH}. */
	private static volatile float[] APPLIED_PATCH = null;

	/**
	 * JIT warm-up (no audio thread yet): queues the values like
	 * {@link #setAllAtBufferStart} but doesn't wait; the warm-up's own next
	 * {@link #interpolate()} applies them, so that path gets compiled too.
	 */
	public static void queueAllForNextBuffer(final float[] values) {
		PENDING_PATCH.set(values);
	}

	/** Drops values queued by {@link #queueAllForNextBuffer} and not yet applied. */
	public static void discardQueuedValues() {
		PENDING_PATCH.set(null);
	}

	public static void interpolate() {
		if (PENDING_PATCH.get() != null) {
			final float[] patch = PENDING_PATCH.getAndSet(null);
			if (patch != null) {
				setAll(patch);
				PATCH_SWITCHES++;
				APPLIED_PATCH = patch;
			}
		}
		for (int i=0;i<SET_INTERPOLATED_SIZE;i++) {
			final int pi = SET_INTERPOLATED[i];
			if (VAL[pi]!=TARGET_VAL[pi] && TARGET_STEP_COUNT[pi]<TARGET_STEPS) {
				final float y1 = VAL[pi];
				final float y2 = TARGET_VAL[pi];
				final float stepfactor = (++TARGET_STEP_COUNT[pi])/TARGET_STEPS;
				setDirectly(pi, (y1*(1-stepfactor)+y2*stepfactor), false);
			}
		}
		// the slots whose source, target, via or invert changed fade over
		ModMatrix.step();
		// Smooth CHANNEL_PRESSURE toward its target. One-pole low-pass (per audio
		// buffer ~= 375 Hz at default settings) to take the edge off MIDI 7-bit
		// staircase (each voice smooths its key's itself, slower: pressureStep).
		CHANNEL_PRESSURE += (CHANNEL_PRESSURE_TARGET - CHANNEL_PRESSURE) * 0.25f;
	}
	
	
	
	private static boolean isSetInterpolated(int index) {
		return IS_INTERPOLATED[index];
	}
	
	protected static void setDirectly(int index, float val) {
		if (index==CHORUS_LFO_RATE || index==CHORUS_LFO_TYPE) {
			return; // ugly, but these are immutable and only set by defaults
		}
		setDirectly(index, val, true);
	}
	
	private static void setDirectly(int index, float val, boolean setTarget) {
		if (setTarget) {
			TARGET_VAL[index] = val;
		}
		VAL[index] = val;
		VALC[index] = (val-.5f)*2f;
		VALX[index] = val*val*val*val; // val^4 for exponential approximation
		VALXC[index] = Math.signum(VALC[index])*(VALC[index]*VALC[index]*VALC[index]*VALC[index]);
		IS[index] = (val>0);
		VAL_RAW_MIDI[index] = (int)Math.round(val*127);
		// Equal-power crossfade pair. The mix fader (Filter 1·2)
		// is a sine / cosine pair (-3 dB each at the centre, the far side
		// fading out gently towards either end: -34 dB at 1 %); the dry/wet
		// blends (filter drive, overdrive) keep their steep-at-the-centre curve.
		if (index==FILTER_PARALLEL_MIX) {
			VALMIXLOW[index] = mixGain(val);
			VALMIXHIGH[index] = mixGain(1-val);
		}
		else {
			final float x2 = Math.abs(VALC[index])-1;
			final float cv = Math.signum(VALC[index])*(-(x2*x2*x2*x2) + 1);
			VALMIXLOW[index] = (float) Math.sqrt(0.5*(1+cv));
			VALMIXHIGH[index]  = (float) Math.sqrt(0.5*(1-cv));
		}
		
		switch (index) {
		case FILTER1_TYPE:
			VAL_FILTER_TYPE_FOR[0] = selectedFilterType(val);
			break;
		case FILTER2_TYPE:
			VAL_FILTER_TYPE_FOR[1] = selectedFilterType(val);
			break;
		case FILTER_PARALLEL:
			VAL_FILTER_ROUTING = FilterRouting.values()[(int)Math.round(val * (FilterRouting.values().length-1))];
			break;
		case CHORUS_TYPE:
			VAL_CHORUS_TYPE = ChorusType.of(val);
			break;
		case REVERB_TYPE:
			VAL_REVERB_TYPE = ReverbType.of(val);
			break;
		case OSC_MODE:
			VAL_OSC1_MODE = selectedOscillatorMode(val);
			break;
		case OSC2_MODE:
			VAL_OSC2_MODE = selectedOscillatorMode(val);
			break;
		case REVERB_ONE_KNOB:
		case REVERB_SIZE:
		case REVERB_DAMP:
		case REVERB_WIDTH:
		case REVERB_PREDELAY:
			// notify the reverb objects (Room and Plate: Frost reads its own; switching the type needs no update)
			if (reverbObject!=null) {
				reverbObject.updateSettings();
			}
			if (plateObject!=null) {
				plateObject.updateSettings();
			}
			break;
		case MOD_AMOUNT_BASE:
			MOD_AMOUNT_COMBINED = VAL[MOD_AMOUNT_BASE]; // per-voice mods are added on top in AnalogSynthVoice
			break;
		case LFO2_AMOUNT_BASE:
			MOD2_AMOUNT_COMBINED = VAL[LFO2_AMOUNT_BASE]; // as MOD_AMOUNT_BASE
			break;
		}
	}
	
	public static void setFromMIDI(int index, int val) {
		if (index==P.OSC_1_2_MIX) {
			OscLevels.crossfade(val==64?.5f:val/127f);
			return;
		}
		float v;
		if (index==P.OSC2_TUNING) {
			// consider range for midi device
			v = val/(float)MidiHandler.CC_OSC2_DETUNE_VALUE_RANGE;
		} else 
		if (index==P.OSC1_WAVE_SET || index==P.OSC2_WAVE_SET) {
			v = (val<127?val/127f:126f/127f); // mustn't reach 1
		}
		else {
			v = val==64?.5f:val/127f;
		}
		set(index, v);
		VAL_RAW_MIDI[index] = (int)val;
	}
	
	public static void resetPerformanceControllers() {
		set(P.MOD_WHEEL, 0);
		EXPRESSION = 1;
		P.VAL[P.PITCH_BEND] = 0;
		P.VAL_RAW_MIDI[P.PITCH_BEND] = 8192; // 0 - 8192 - 16383
		P.PITCH_BEND_FACTOR = 1;
		MidiHandler.sendPitchBendNotification();
	}
	
	
	
	public static FilterType selectedFilterType(float val) {
		return FilterType.values()[(int)Math.round(val * (FilterType.values().length-1))];
	}
	
	public static OscillatorMode selectedOscillatorMode(float val) {
		return OscillatorMode.values()[(int)Math.round(val * (OscillatorMode.values().length-1))];
	}

	/** the parameter value that selects mode (the inverse of selectedOscillatorMode) */
	public static float modeValue(OscillatorMode mode) {
		return mode.ordinal() / (float)(OscillatorMode.values().length - 1);
	}
	
	/** Sets both oscillators' engines (tools, warm-up, random patches). */
	public static void setModes(OscillatorMode osc1, OscillatorMode osc2) {
		setDirectly(OSC_MODE, modeValue(osc1));
		setDirectly(OSC2_MODE, modeValue(osc2));
	}

	/** An oscillator's tuning in octaves: Semi in whole semitones plus Fine
	 * (quartic, ±100 cents). */
	public static float detuneCents(final boolean second) {
		final int semi = second ? OSC2_TUNING : OSC1_TUNING;
		final int fine = second ? OSC2_TUNING_FINE : OSC1_TUNING_FINE;
		return (Math.round(VALC[semi]*24)*100+VALXC[fine]*100)/OCTAVE_CENTS;
	}
	
}
