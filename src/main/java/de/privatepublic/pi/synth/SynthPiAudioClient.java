package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.fx.FrostReverb;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import java.lang.management.CompilationMXBean;
import java.lang.management.ManagementFactory;
import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.ServiceLoader;

import javax.sound.midi.ShortMessage;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

import org.jaudiolibs.audioservers.AudioClient;
import org.jaudiolibs.audioservers.AudioConfiguration;
import org.jaudiolibs.audioservers.AudioServer;
import org.jaudiolibs.audioservers.AudioServerProvider;
import org.jaudiolibs.audioservers.ext.ClientID;
import org.jaudiolibs.audioservers.ext.Connections;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.comm.MidiPlayback;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.sync.TempoClock;
import de.privatepublic.pi.synth.modules.ISynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.FmWaves;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;

public class SynthPiAudioClient implements AudioClient {
	
	private static SynthPiAudioClient client;
	private static AudioServer server; 
	
	public static void start() throws Exception {
		if ("JavaSound".equals(P.AUDIO_SYSTEM_NAME)) {
			P.FINAL_GAIN_FACTOR = 1.1f; // JavaSound: limiter handles peaks, no scaledry boost needed
		}
		log.info("Configuring audio client with {}", P.AUDIO_SYSTEM_NAME);
		client = new SynthPiAudioClient();
		if ("JavaSound".equals(P.AUDIO_SYSTEM_NAME)) {
			// our own output loop: JAudioLibs' JSAudioServer never recovers its pacing after a stall
			server = new JavaSoundOutput(new AudioConfiguration((float) P.SAMPLE_RATE_HZ, 0, 2, P.SAMPLE_BUFFER_SIZE, true),
					client, P.AUDIO_DEVICE_NAME);
		}
		else {
			AudioServerProvider provider = null;
			for (AudioServerProvider p : ServiceLoader.load(AudioServerProvider.class)) {
				if (P.AUDIO_SYSTEM_NAME.equals(p.getLibraryName())) {
					provider = p;
					break;
				}
			}
			if (provider == null) {
				throw new NullPointerException(
						"No AudioServer found that matches : " + P.AUDIO_SYSTEM_NAME);
			}
			AudioConfiguration config = new AudioConfiguration((float)P.SAMPLE_RATE_HZ,
				0, // input channels
				2, // output channels
				P.SAMPLE_BUFFER_SIZE, // buffer size
				new Object[] { true, new ClientID("SynthPi"), Connections.OUTPUT }
			);
			server = provider.createServer(config, client);
		}

		// background threads that would inherit the audio thread's realtime
		// scheduling (synthpi-rt) if its warm-up started them
		FrostReverb.startWorker();
		SampleLibrary.startLoader();
		Thread runner = new Thread(new Runnable() {
			public void run() {
				try {
					server.run();
				} catch (Exception ex) {
					log.error("Error while running audio server", ex);
				}
			}
		}, "AudioServerRunner");
		runner.setPriority(Thread.MAX_PRIORITY);
		log.info("Starting audio ...");
		runner.start();
	}

	public static List<String> getAvailableOutputDeviceNames() {
		List<String> names = new ArrayList<>();
		AudioFormat fmt = new AudioFormat(P.SAMPLE_RATE_HZ, 16, 2, true, false);
		DataLine.Info lineInfo = new DataLine.Info(SourceDataLine.class, fmt);
		for (Mixer.Info info : AudioSystem.getMixerInfo()) {
			if (AudioSystem.getMixer(info).isLineSupported(lineInfo)) {
				names.add(info.getName());
			}
		}
		return names;
	}

	public static void shutdownAudio() {
		if (server!=null) {
			server.shutdown();
			log.info("Audio connection terminated.");
		}
	}

	private ISynth synthengine;
	
	public SynthPiAudioClient() {
		
	}
	
	@Override
	public void configure(AudioConfiguration context) throws Exception {
		log.info("Audio configured:\n{}", context);
		P.SAMPLE_BUFFER_SIZE = context.getMaxBufferSize();
		P.SAMPLE_RATE_HZ = context.getSampleRate();
		P.MILLIS_PER_SAMPLE_FRAME = 1000f/P.SAMPLE_RATE_HZ;
		bufferTimeNS = (long)(((double) context.getMaxBufferSize() / context.getSampleRate()) * 1e9);
		WaveTables.init();
		SampleLibrary.init(P.SAMPLE_RATE_HZ); // the fallback sample on both oscillators
		LFO.init();
		jitWarmup();
		synthengine = new AnalogSynth();
		STATE = STATE_READY;
		// UIs that connected during the warm-up got its random patches
		ControlMessageDispatcher.INSTANCE.updateAllParams();
		if (P.MIDI_FILE_NAME!=null) {
			MidiPlayback.INSTANCE.playMIDI(P.MIDI_FILE_NAME);
		}
		else {
			MidiPlayback.INSTANCE.stopMIDI();
		}
		SynthPi.uiMessage("Audio system: "+P.AUDIO_SYSTEM_NAME);
		SynthPi.uiMessage("Audio buffer size: "+P.SAMPLE_BUFFER_SIZE);
		SynthPi.uiMessage("Sample rate: "+(int)P.SAMPLE_RATE_HZ+" Hz");
		SynthPi.uiMessage("MIDI channel: "+(P.MIDI_CHANNEL+1));
		SynthPi.uiMessage("SynthPi is up and running!");
		log.info("Synth is up and running!");
	}

	/**
	 * JIT warm-up: play chords through a throw-away engine over the current
	 * patch and a series of random ones, so voices (all oscillator modes,
	 * filter types, envelopes) and every FX stage get compiled before the
	 * real-time deadline starts. Silent buffers alone left most of that code
	 * cold: the first notes after a start overloaded the Pi 3B (up to ~600%
	 * load) and crackled. All parameters are restored afterwards; the real
	 * engine is created fresh, so no warm-up audio lingers in delay/reverb.
	 */
	private void jitWarmup() {
		log.info("JIT warmup...");
		warmupBuffers = 0;
		warmupShown = 0f;
		warmupExpected = WARMUP_FIXED_BUFFERS + WARMUP_BUFFERS_PER_PATCH * PresetHandler.patchCount()
				+ WARMUP_TIMED_BUFFERS_128 * 128 / P.SAMPLE_BUFFER_SIZE
				+ warmupWrapBuffers() + 3 * SETTLE_TOUR_BUFFERS; // the delay wrap, usually three settle tours
		STATE = STATE_WARMING;
		final long t0 = System.nanoTime();
		final float[] snapshot = P.VAL.clone();
		// a ramped parameter of the restored patch is still on its way
		// (VAL = default, TARGET_VAL = the patch's value): keep where it goes
		for (int i = 0; i < P.SET_INTERPOLATED_SIZE; i++) {
			final int pi = P.SET_INTERPOLATED[i];
			snapshot[pi] = P.TARGET_VAL[pi];
		}
		// Randomizer also renames the patch: keep the loaded patch's name
		final String patchName = P.LAST_LOADED_PATCH_NAME;
		final String[] patchTags = P.LAST_LOADED_PATCH_TAGS;
		final String patchId = P.LAST_LOADED_PATCH_ID;
		final float[] patchBaseline = P.PATCH_BASELINE;
		final String[] patchBaselineSamples = P.PATCH_BASELINE_SAMPLES;
		// the random rounds pick samples too: the sound's own come back after
		final String[] samples = P.currentSamples();
		try {
			gridScratch = true;
			System.arraycopy(P.VAL, 0, cellsSeen, 0, cellsSeen.length);
			runWarmup();
		} catch (Throwable t) {
			// never let the warm-up keep the synth from starting
			log.warn("JIT warmup aborted", t);
		}
		for (int i = 0; i < snapshot.length; i++) {
			P.setDirectly(i, snapshot[i]);
			P.set(i, snapshot[i]); // target = value: nothing left to interpolate
		}
		// setDirectly wrote every raw MIDI value from the 0–1 value, the bend's
		// too: back to its centre, as setAll does (the UI's Bend strip reads it
		// on every tune change and showed −100)
		P.VAL_RAW_MIDI[P.PITCH_BEND] = 8192;
		ModMatrix.snap(); // the restored slots at once
		P.LAST_LOADED_PATCH_NAME = patchName;
		P.LAST_LOADED_PATCH_TAGS = patchTags;
		P.LAST_LOADED_PATCH_ID = patchId;
		P.PATCH_BASELINE = patchBaseline;
		P.PATCH_BASELINE_SAMPLES = patchBaselineSamples;
		PresetHandler.applySamples(samples);
		de.privatepublic.pi.synth.modules.osc.AdditiveOscillator.forgetPlayedNotes(); // the warm-up's notes
		log.info("JIT warmup complete in {} ms ({} buffers, {} estimated).",
				(System.nanoTime() - t0) / 1000000, warmupBuffers, warmupExpected);
	}

	private void runWarmup() {
		// as many voice threads as the live engine: the worker's hand-over and
		// its voices' lanes are compiled here, on the worker the live engine keeps
		final AnalogSynth warm = new AnalogSynth(false, P.VOICE_THREADS, true);
		final FloatBuffer wL = FloatBuffer.allocate(P.SAMPLE_BUFFER_SIZE);
		final FloatBuffer wR = FloatBuffer.allocate(P.SAMPLE_BUFFER_SIZE);
		final List<FloatBuffer> buffers = new ArrayList<>(2);
		buffers.add(wL);
		buffers.add(wR);
		final int[] chord = {36, 48, 55, 60, 64, 67, 72, 79};
		try {
			warmupRounds(warm, buffers, wL, wR, chord);
		} finally {
			// release everything, so no warm-up note stays in the static key
			// list (mono/legato) even if a round failed half-way
			for (int note : chord) {
				try {
					warm.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, note, 0, 0);
				} catch (Exception ignored) {
				}
			}
		}
	}

	/** The warm-up sections route through the old grid's cells (GridSlots.cellsToSlots); the slot tour doesn't. */
	private static boolean gridScratch = true;
	/** the grid's cells as last converted */
	private static final float[] cellsSeen = new float[P.PARAM_STORE_SIZE];

	private static boolean cellsChanged() {
		boolean changed = false;
		for (int i = 0; i < P.PARAM_STORE_SIZE; i++) {
			if (GridSlots.isCell(i) && P.VAL[i] != cellsSeen[i]) {
				cellsSeen[i] = P.VAL[i];
				changed = true;
			}
		}
		return changed;
	}

	private static void warmupRounds(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		for (int round = 0; round < 12; round++) {
			if (round > 0) {
				Randomizer.randomize(); // round 0: the patch as loaded
			}
			warmupChord(warm, buffers, wL, wR, chord, 120, 30);
		}
		warmupVa(warm, buffers, wL, wR, chord);
		warmupAdditive(warm, buffers, wL, wR, chord);
		warmupWavetable(warm, buffers, wL, wR, chord);
		warmupExciter(warm, buffers, wL, wR, chord);
		warmupFm(warm, buffers, wL, wR, chord);
		warmupGranular(warm, buffers, wL, wR, chord);
		warmupWest(warm, buffers, wL, wR, chord);
		warmupModal(warm, buffers, wL, wR, chord);
		warmupGate(warm, buffers, wL, wR, chord);
		warmupLfo2(warm, buffers, wL, wR, chord);
		warmupTuring(warm, buffers, wL, wR, chord);
		warmupSync(warm, buffers, wL, wR, chord);
		// Then every factory and user patch, switched while the chord is held,
		// as when playing. Random patches alone left real patches' code paths
		// out: switching patches with held notes then threw away compiled
		// voice code (seen on the Pi 3B: WaveTableOscillator recompiled,
		// ~250 ms near 100% load).
		noteAll(warm, chord, ShortMessage.NOTE_ON);
		PresetHandler.forEachPatchQuietly(() -> {
			renderBuffers(warm, buffers, wL, wR, 16); // held across the switch
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 12);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 4); // next switch during the attack
		});
		noteAll(warm, chord, ShortMessage.NOTE_OFF);
		warmupSettle(warm, buffers, wL, wR, chord);
	}

	/**
	 * Settle tours: every engine, with both reverbs, both choruses, both
	 * delays and every filter routing, until a tour passes without the JIT
	 * compiling anything or renders at the last one's speed.
	 * The sections above are a fixed script, and a branch one of them takes
	 * late throws away code an earlier one got compiled; nothing played that
	 * code again, so it stayed in its slow profiling version until a patch
	 * used it (Pi 3B: AdditiveOscillator.control, PlateReverb and Chorus left
	 * so after the patch run; the first Additive patch then ran ~1 s at full
	 * load while C2 recompiled it, the overload guard fading out voices). The
	 * tours play that code until it's compiled again; the profile still holds
	 * every branch seen so far, so the new code covers them.
	 */
	private static void warmupSettle(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final CompilationMXBean jit = ManagementFactory.getCompilationMXBean();
		final boolean timed = jit != null && jit.isCompilationTimeMonitoringSupported();
		gridScratch = false; // the slot tour sets the slots itself
		// The digital delay's line wraps only after 2 s (DelayBase.FREE_SECONDS)
		// without a switch to it, which resets it; every section above plays it
		// shorter, and its first wrap threw DigitalDelay.process away after
		// every start. Once here, so the tours recompile it.
		P.setToDefaults();
		P.setModes(P.OscillatorMode.BLEP, P.OscillatorMode.BLEP);
		P.setDirectly(P.AMP_ENV_S, 1f);
		P.setDirectly(P.DELAY_TYPE, 1f);
		P.setDirectly(P.DELAY_WET, .3f);
		noteAll(warm, chord, ShortMessage.NOTE_ON);
		renderBuffers(warm, buffers, wL, wR, warmupWrapBuffers() - SETTLE_RELEASED_BUFFERS);
		noteAll(warm, chord, ShortMessage.NOTE_OFF);
		renderBuffers(warm, buffers, wL, wR, SETTLE_RELEASED_BUFFERS);
		log.info("JIT warmup sections done: {} buffers, {} estimated (buffer {})", warmupBuffers,
				warmupExpected - 3 * SETTLE_TOUR_BUFFERS, P.SAMPLE_BUFFER_SIZE);
		long lastNanos = Long.MAX_VALUE / 2; // the first tour never matches
		for (int tour = 1; tour <= SETTLE_TOURS_MAX; tour++) {
			final long before = timed ? jit.getTotalCompilationTime() : 0;
			final long t0 = System.nanoTime();
			settleTour(warm, buffers, wL, wR, chord);
			final long nanos = System.nanoTime() - t0;
			final long spent = timed ? jit.getTotalCompilationTime() - before : -1;
			log.info("JIT warmup settle tour {}: {} ms rendering, {} ms compiling", tour, nanos / 1000000, spent);
			// Settled when nothing compiled, or when the tour rendered at the
			// last one's speed: code left slow, or thrown away during a tour,
			// makes one clearly slower than the next. (The JIT compiles web
			// and clock code meanwhile too: a UI connected during the warm-up.)
			final boolean sameSpeed = Math.abs(nanos - lastNanos) < lastNanos * SETTLE_SAME_SPEED;
			if ((timed && spent < SETTLE_QUIET_MS) || sameSpeed) {
				return;
			}
			lastNanos = nanos;
		}
	}

	private static void settleTour(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		int segment = 0;
		final P.OscillatorMode[] modes = P.OscillatorMode.values();
		for (P.OscillatorMode mode : modes) {
			for (int fx = 0; fx < 2; fx++) {
				// each segment another filter routing (the voice's RouteFilters
				// strategies are methods of their own: Shifter's was left slow)
				final float[] route = SETTLE_ROUTES[segment++ % SETTLE_ROUTES.length];
				P.setToDefaults();
				// one segment with the engine on both oscillators, one with
				// the next engine on OSC 2: every engine on either side of a
				// mixed pair (an engine's own branches are the sections above)
				P.setModes(mode, modes[(mode.ordinal() + fx) % modes.length]);
				// held below full: the amp envelope's decay runs for a while
				// first (at 1 it ended at once, and the envelope compiled here
				// knew no decay: the first real one deoptimised it, 2026-12-20)
				P.setDirectly(P.AMP_ENV_S, .7f);
				P.setDirectly(P.FILTER_PARALLEL, route[0]);
				P.setDirectly(P.FILTER1_ON, route[1]);
				P.setDirectly(P.FILTER2_ON, route[2]);
				// OSC 2's sub (VA), free on one pair and synced on the other
				P.setDirectly(P.OSC2_SUB_VOLUME, .6f);
				P.setDirectly(P.OSC2_SYNC, fx);
				// West on OSC 2: its own modulator on one pair, OSC 1's on the other
				P.setDirectly(P.WEST2_MODSRC, fx);
				// FM on OSC 2: OSC 1 into its carrier on one pair, into its modulator on the other
				P.setDirectly(P.FM2_OSC1, fx == 0 ? .8f : .2f);
				// Granular on OSC 2: its sample on one pair, OSC 1's signal on the other,
				// followed first and slowed down under the chord below
				P.setDirectly(P.GRAN2_SOURCE, fx);
				P.setDirectly(P.GRAN2_FEEDBACK, .5f * (segment & 1));
				P.setDirectly(P.GRAN2_REVERSE, .5f);
				// Modal (OSC 2 only): another exciter each segment; driven by OSC 1 on one pair
				P.setDirectly(P.MODAL2_EXCITER, ModalOscillator.exciterValue(fx == 1 ? ModalOscillator.EXT : (segment + 2) % 5, true));
				// the lowpass gate on one pair (LPG), the plain VCA on the other
				P.setDirectly(P.LPG_MODE, fx * .5f);
				// the envelopes' Delay in every other two segments, 62 ms: it runs
				// out under the held chord, and is let go in by the quick one below
				final float wait = (segment >> 1 & 1) * .25f;
				P.setDirectly(P.FILTER1_ENV_DELAY, wait);
				P.setDirectly(P.FILTER2_ENV_DELAY, wait);
				P.setDirectly(P.MOD_ENV1_DELAY, wait);
				P.setDirectly(P.MOD_ENV2_DELAY, wait);
				// their One Shot in every other four segments: with and without the
				// Delay, and with and without the quick chord below, whose note-off
				// it ignores
				final float oneShot = segment >> 2 & 1;
				P.setDirectly(P.FILTER1_ENV_ONESHOT, oneShot);
				P.setDirectly(P.FILTER2_ENV_ONESHOT, oneShot);
				P.setDirectly(P.MOD_ENV1_ONESHOT, oneShot);
				P.setDirectly(P.MOD_ENV2_ONESHOT, oneShot);
				P.setDirectly(P.CHORUS_DEPTH, .5f);
				P.setDirectly(P.DELAY_WET, .3f);
				P.setDirectly(P.REVERB_ONE_KNOB, .5f);
				// the three reverb types and the three chorus types in turn, not per fx pass: a third pass
				// would make the tours half as long again
				P.setDirectly(P.CHORUS_TYPE, P.ChorusType.values()[segment % P.ChorusType.values().length].value());
				P.setDirectly(P.REVERB_TYPE, P.ReverbType.values()[segment / 2 % P.ReverbType.values().length].value());
				P.setDirectly(P.CHORUS_FEEDBACK, .8f);
				P.setDirectly(P.DELAY_TYPE, fx);
				final P.OscillatorMode m1 = mode, m2 = modes[(mode.ordinal() + fx) % modes.length];
				slotTour(segment, m1, m2);
				// every VA wave on both oscillators within a VA segment: code compiled
				// before a wave first played (VA OSC 2's sine, 2026-12-20) is thrown
				// away here, not at the first patch that plays it
				P.setDirectly(P.OSC1_WAVE, SETTLE_WAVES[segment % 4]);
				P.setDirectly(P.OSC2_WAVE, SETTLE_WAVES[(segment + 3) % 4]);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, SETTLE_HELD_BUFFERS / 2);
				P.setDirectly(P.OSC1_WAVE, SETTLE_WAVES[(segment + 2) % 4]);
				P.setDirectly(P.OSC2_WAVE, SETTLE_WAVES[(segment + 1) % 4]);
				P.setDirectly(P.GRAN2_MOVEMENT, .6f);
				// a slot changes its target under the chord: the fade out and in
				final int moved = segment % (ModMatrix.SLOTS - 1);
				P.set(ModMatrix.param(moved, ModMatrix.F_TARGET), ModMatrix.value(SLOT_TOUR_VOICE[(segment + 5) % SLOT_TOUR_VOICE.length]));
				renderBuffers(warm, buffers, wL, wR, SETTLE_HELD_BUFFERS - SETTLE_HELD_BUFFERS / 2);
				// another engine on either side while the chord is held
				P.setModes(modes[(mode.ordinal() + 1) % modes.length], modes[(mode.ordinal() + fx + 2) % modes.length]);
				renderBuffers(warm, buffers, wL, wR, SETTLE_SWITCHED_BUFFERS);
				// every other segment the chord is struck again and let go while the
				// new notes wait for the old ones' fade (AnalogSynthVoice.pendingTrigger)
				final int again = segment % 2;
				if (again == 1) {
					// with Unison: every second time as one Mono note after the other,
					// eight voices each, else in poly, the voices shared out in pairs
					final float mono = (segment & 2) >> 1;
					P.setDirectly(P.OSC_MONO, mono);
					P.setDirectly(P.UNISON, Math.max(mono, 1 / 7f));
					P.setDirectly(P.SPREAD, 1f);
					noteAll(warm, chord, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, again);
				}
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, SETTLE_RELEASED_BUFFERS - again);
			}
		}
	}

	/** VA's four waves (sine, triangle, saw, pulse) as Wave values, for the settle tours */
	private static final float[] SETTLE_WAVES = { .1f, .4f, .6f, .9f };

	/** The voice targets every engine has (ModMatrix), for the slot tour. */
	private static final int[] SLOT_TOUR_VOICE = { ModMatrix.T_PITCH, ModMatrix.T_PITCH1, ModMatrix.T_PITCH2,
		ModMatrix.T_MIX, ModMatrix.T_RING, ModMatrix.T_NOISE, ModMatrix.T_CUTOFF1, ModMatrix.T_CUTOFF2,
		ModMatrix.T_RESO1, ModMatrix.T_RESO2, ModMatrix.T_LFO1_DEPTH, ModMatrix.T_LFO1_RATE, ModMatrix.T_LFO2_DEPTH,
		ModMatrix.T_LFO2_RATE, ModMatrix.T_LEVEL, ModMatrix.T_AMP_ATTACK, ModMatrix.T_AMP_TIME,
		ModMatrix.T_ENV_AMOUNT1, ModMatrix.T_ENV_AMOUNT2, ModMatrix.T_DRIVE1, ModMatrix.T_DRIVE2, ModMatrix.T_FILTER_MIX,
		ModMatrix.T_SPREAD, ModMatrix.T_COLOR, ModMatrix.T_RESPONSE, ModMatrix.T_ENV1_TIME, ModMatrix.T_ENV2_TIME,
		ModMatrix.T_OSC1_LEVEL, ModMatrix.T_OSC2_LEVEL };
	/** each engine's targets (k of ModMatrix.oscTarget), P.OscillatorMode order */
	private static final int[][] SLOT_TOUR_ENGINE = { { 0, 1 }, { 0 }, { 0, 1, 2, 3, 4, 5, 6 }, { 0, 1, 2, 3 }, { 0, 1, 2, 3 },
		{ 0, 1, 2, 3, 4, 5, 6 }, { 0, 1, 2, 3 }, { 0, 1, 2, 3, 4 }, {} }; // Off: none
	/** an oscillator's engine targets per segment at most (Additive's and Granular's seven go round) */
	private static final int SLOT_TOUR_PER_OSC = 5;
	private static final int[] SLOT_TOUR_GLOBAL_SOURCES = { ModMatrix.S_LFO1, ModMatrix.S_LFO2, ModMatrix.S_WHEEL,
		ModMatrix.S_PRESS, ModMatrix.S_TURING };

	/**
	 * The slot tour (ModMatrix): all 12 slots routed for a settle tour's
	 * segment, the sources, vias and Invert going round over the segments
	 * (every code the engine knows comes up, as source and as via), the
	 * engine targets of both oscillators first, then the voice's, the last
	 * slot on a global target. A code the tours never fill is a branch C2
	 * never saw: the fill and the read sites have none, but the slots' fade
	 * has (P.interpolate), and the depths' paths do.
	 */
	private static void slotTour(final int segment, final P.OscillatorMode m1, final P.OscillatorMode m2) {
		final List<Integer> targets = new ArrayList<>();
		for (int osc = 1; osc <= 2; osc++) {
			final P.OscillatorMode m = osc == 1 ? m1 : m2;
			final int[] ks = SLOT_TOUR_ENGINE[m.ordinal()];
			for (int i = 0; i < Math.min(ks.length, SLOT_TOUR_PER_OSC); i++) {
				targets.add(ModMatrix.oscTarget(osc, m, ks[(i + segment + osc) % ks.length]));
			}
		}
		for (int i = 0; targets.size() < ModMatrix.SLOTS - 1; i++) {
			targets.add(SLOT_TOUR_VOICE[(segment * 7 + i) % SLOT_TOUR_VOICE.length]);
		}
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			final boolean global = sl == ModMatrix.SLOTS - 1;
			final int source = global ? SLOT_TOUR_GLOBAL_SOURCES[segment % SLOT_TOUR_GLOBAL_SOURCES.length]
					: 1 + (sl + segment) % (ModMatrix.SOURCES - 1);
			final int via = global ? (segment % 2 == 0 ? ModMatrix.S_NONE : ModMatrix.S_WHEEL)
					: (sl * 5 + segment) % ModMatrix.SOURCES;
			P.setNow(ModMatrix.param(sl, ModMatrix.F_SOURCE), ModMatrix.value(source));
			P.setNow(ModMatrix.param(sl, ModMatrix.F_TARGET), ModMatrix.value(global
					? ModMatrix.T_DELAY_TIME + segment % (ModMatrix.T_GLOBAL_LAST - ModMatrix.T_DELAY_TIME + 1) : targets.get(sl)));
			P.setNow(ModMatrix.param(sl, ModMatrix.F_DEPTH), (sl + segment) % 2 == 0 ? .64f : .38f);
			P.setNow(ModMatrix.param(sl, ModMatrix.F_VIA), ModMatrix.value(via));
			P.setNow(ModMatrix.param(sl, ModMatrix.F_INVERT), (sl + segment) % 3 == 0 ? 1f : 0f);
		}
	}

	/** Filter routing (serial, parallel, per oscillator), Filter 1 on, Filter 2 on:
	 * the ten RouteFilters cases, one per settle tour segment (seven engines
	 * × two FX sets: fourteen segments, the first four cases twice). */
	private static final float[][] SETTLE_ROUTES = {
		{0f, 1f, 1f}, {0f, 1f, 0f}, {0f, 0f, 1f}, {0f, 0f, 0f},
		{.5f, 1f, 1f}, {.5f, 1f, 0f}, {.5f, 0f, 1f},
		{1f, 1f, 1f}, {1f, 1f, 0f}, {1f, 0f, 1f},
	};

	/** Buffers per engine and FX set in a settle tour. 120 held: long enough
	 * for the hot loops to reach C2 again (C2 itself needs up to ~1 s on the
	 * Pi 3B, while the tour goes on). */
	private static final int SETTLE_HELD_BUFFERS = 120, SETTLE_SWITCHED_BUFFERS = 12, SETTLE_RELEASED_BUFFERS = 10;
	private static final int SETTLE_TOUR_BUFFERS = P.OscillatorMode.values().length * 2 * (SETTLE_HELD_BUFFERS + SETTLE_SWITCHED_BUFFERS + SETTLE_RELEASED_BUFFERS);
	/** At most this many tours (~2 s each on the Pi 3B), so a JIT that keeps
	 * compiling other code (web UI, MIDI clock) can't hold up the start. */
	private static final int SETTLE_TOURS_MAX = 4;
	/** A tour with less compiling than this counts as quiet: the odd small
	 * compile of web or clock code goes on during the warm-up too. */
	private static final long SETTLE_QUIET_MS = 20;
	/** Two tours whose times differ by less than this share rendered at
	 * the same speed. */
	private static final double SETTLE_SAME_SPEED = 0.03;

	/**
	 * Additive spectrum stages (AdditiveOscillator), switched on one after the
	 * other with the chord held, then off again, twice. Random patches and the
	 * factory patches rarely use them all: C2 then compiled the control code
	 * without the branches it never saw taken, and the first patch that used
	 * them deoptimised it (Pi 3B: ~360% load for ~0.5 s, the overload guard
	 * faded out voices). Covers every stage on and off, every matrix
	 * destination, vibrato, sync, ring mod, glide and the mix extremes.
	 */
	private static void warmupAdditive(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final float[][] steps = {
			// {parameter, value, ...} applied together, cumulative
			{P.ADD1_FOCUS, .7f, P.ADD2_FOCUS, .4f},
			{P.ADD1_COMB, .4f, P.ADD2_COMB, .2f},
			{P.ADD1_STRETCH, .8f, P.ADD2_STRETCH, .2f},
			{P.ADD1_SHIMMER, .5f, P.ADD2_SHIMMER, .3f},
			{P.ADD1_CONTOUR, .2f, P.ADD2_CONTOUR, .8f},
			{P.ADD1_CONTOUR, .9f, P.ADD2_CONTOUR, .1f},
			{P.MOD_AMOUNT_BASE, .5f, P.MOD_PITCH_AMOUNT, .6f, P.MOD_PITCH2_AMOUNT, .6f},
			{P.MOD_WAVE1_AMOUNT, .8f, P.MOD_WAVE2_AMOUNT, .8f, P.MOD_PW1_AMOUNT, .7f, P.MOD_PW2_AMOUNT, .7f},
			{P.ADD1_WAVE_DEST, .2f, P.ADD2_WAVE_DEST, .4f, P.ADD1_PW_DEST, .6f, P.ADD2_PW_DEST, .8f},
			{P.ADD1_WAVE_DEST, .6f, P.ADD2_WAVE_DEST, .8f, P.ADD1_PW_DEST, 1f, P.ADD2_PW_DEST, 0f},
			{P.ADD1_WAVE_DEST, 1f, P.ADD2_WAVE_DEST, 0f, P.ADD1_PW_DEST, .2f, P.ADD2_PW_DEST, .4f},
			{P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f},
			{P.OSC2_SYNC, 0f, P.OSC2_AM, .4f},
			{P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f},
			{P.OSC2_LEVEL, 0f},
			{P.OSC1_LEVEL, 0f, P.OSC2_LEVEL, .8f},
		};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.ADDITIVE, P.OscillatorMode.ADDITIVE);
			P.setDirectly(P.AMP_ENV_S, 1f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 24);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 24);
				// retrigger: note start (decay clock, glide) with the stage on
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			// and everything off again, stage by stage
			final float[] d = P.defaultValues();
			for (int s = steps.length - 1; s >= 0; s--) {
				for (int i = 0; i < steps[s].length; i += 2) P.set((int) steps[s][i], d[(int) steps[s][i]]);
				renderBuffers(warm, buffers, wL, wR, 16);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
		}
	}

	/**
	 * Wavetable oscillator (WaveTableOscillator): every wave set on both
	 * oscillators, the Wave position pushed past both ends by the LFO, the
	 * frequency clamp at 0 and at Nyquist (pitch envelope down, ring mod on
	 * high notes), sync and ring mod on and off. Same reason as
	 * {@link #warmupAdditive}: branches C2 never saw taken deoptimise the
	 * oscillator the first time a patch takes them.
	 */
	private static void warmupWavetable(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final float[][] steps = {
			{P.MOD_AMOUNT_BASE, .6f, P.MOD_WAVE1_AMOUNT, 1f, P.MOD_WAVE2_AMOUNT, 0f},
			{P.OSC1_WAVE, 1f, P.OSC2_WAVE, 0f},
			{P.MOD_ENV1_PITCH_AMOUNT, 0f, P.MOD_PITCH_AMOUNT, 1f, P.MOD_KEY_PITCH1_AMOUNT, 1f},
			{P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f},
			{P.OSC2_SYNC, 0f, P.OSC2_AM, .6f},
			{P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f},
		};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.WAVETABLE, P.OscillatorMode.WAVETABLE);
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.set(P.OSC1_WAVE, .5f);
			P.set(P.OSC2_WAVE, .5f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			for (int set = 0; set < WaveTables.WAVE_SET_COUNT; set++) {
				P.set(P.OSC1_WAVE_SET, (set + .5f) / WaveTables.WAVE_SET_COUNT);
				P.set(P.OSC2_WAVE_SET, (WaveTables.WAVE_SET_COUNT - set - .5f) / WaveTables.WAVE_SET_COUNT);
				renderBuffers(warm, buffers, wL, wR, 12);
			}
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 16);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, high, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 12);
				noteAll(warm, high, ShortMessage.NOTE_OFF);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			final float[] d = P.defaultValues();
			for (int s = steps.length - 1; s >= 0; s--) {
				for (int i = 0; i < steps[s].length; i += 2) P.set((int) steps[s][i], d[(int) steps[s][i]]);
				renderBuffers(warm, buffers, wL, wR, 12);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
		}
	}

	/**
	 * VA (BlepOscillator): every wave at Width 0.5 (the plain shapes, the
	 * double saw's shortcut) and at both ends, low and high notes (the bent
	 * sine's steepness limit, the two-point BLEP / BLAMP above 12 kHz), then
	 * Width swept by the LFO, with sync, and both subs on: each wave with
	 * another division and the shapes alternating, so every division and
	 * both shapes play (the default has the subs off, random patches only
	 * sometimes turn it on). Random patches roll Width only between 0.35
	 * and 0.65: same reason as {@link #warmupAdditive}.
	 */
	private static void warmupVa(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final float[] waves = {.1f, .4f, .6f, .9f};
		final float[] widths = {.5f, .05f, .95f, .3f};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.BLEP, P.OscillatorMode.BLEP);
			P.setDirectly(P.AMP_ENV_S, 1f);
			for (final float wave : waves) {
				P.set(P.OSC1_WAVE, wave);
				P.set(P.OSC2_WAVE, waves[waves.length - 1 - (int) (wave * 4)]);
				for (final float width : widths) {
					P.set(P.OSC1_PULSE_WIDTH, width);
					P.set(P.OSC2_PULSE_WIDTH, 1f - width);
					noteAll(warm, chord, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, chord, ShortMessage.NOTE_OFF);
					noteAll(warm, high, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, high, ShortMessage.NOTE_OFF);
				}
				// Width swept through 0.5 and both ends, with sync and the sub
				final int k = (int) (wave * 4); // 0..3
				P.set(P.OSC_SUB_VOLUME, .7f);
				P.set(P.OSC_SUB_DIVIDE, k / 3f);
				P.set(P.OSC_SUB_WAVE, ((k + pass) % 3) / 2f); // every wave over the two passes
				P.set(P.OSC2_SUB_VOLUME, .7f);
				P.set(P.OSC2_SUB_DIVIDE, (3 - k) / 3f);
				P.set(P.OSC2_SUB_WAVE, ((k + pass + 1) % 3) / 2f);
				P.set(P.OSC1_PULSE_WIDTH, .5f);
				P.set(P.OSC2_PULSE_WIDTH, .5f);
				P.set(P.MOD_AMOUNT_BASE, 1f);
				P.set(P.MOD_PW1_AMOUNT, 1f);
				P.set(P.MOD_PW2_AMOUNT, 0f);
				P.set(P.OSC2_SYNC, 1f);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 16);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, high, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 12);
				noteAll(warm, high, ShortMessage.NOTE_OFF);
				// OSC 2's sub has a way of its own under sync: without it, and
				// a switch back and a smaller divider while the notes sound
				P.set(P.OSC2_SYNC, 0f);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 12);
				P.set(P.OSC2_SYNC, 1f);
				P.set(P.OSC2_SUB_DIVIDE, 1f);
				renderBuffers(warm, buffers, wL, wR, 8);
				P.set(P.OSC2_SUB_DIVIDE, 0f);
				renderBuffers(warm, buffers, wL, wR, 8);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				final float[] d = P.defaultValues();
				for (final int i : new int[] {P.MOD_AMOUNT_BASE, P.MOD_PW1_AMOUNT, P.MOD_PW2_AMOUNT, P.OSC2_SYNC,
						P.OSC_SUB_VOLUME, P.OSC_SUB_DIVIDE, P.OSC_SUB_WAVE,
						P.OSC2_SUB_VOLUME, P.OSC2_SUB_DIVIDE, P.OSC2_SUB_WAVE}) P.set(i, d[i]);
			}
			renderBuffers(warm, buffers, wL, wR, 30);
		}
	}

	private static void noteAll(AnalogSynth warm, int[] chord, int command) {
		for (int note : chord) {
			warm.onMidiNoteMessage(null, command, note, command == ShortMessage.NOTE_ON ? 100 : 0, 0);
		}
	}

	/**
	 * Exciter (ExciterOscillator): both strings with their own Excite,
	 * Damping, Decay (open and finite: the per-buffer pow) and Position (off,
	 * on, modulated) at the extremes, low and high notes (delay length clamps at
	 * both ends), vibrato (allpass recalculated per sample), pitch envelope
	 * down, glide, sync (output tap), ring mod. Same reason as
	 * {@link #warmupAdditive}.
	 */
	private static void warmupExciter(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final int[] low = {0, 7, 12, 19, 24, 28};
		final float[][] steps = {
			{P.OSC1_WAVE, 0f, P.EXC2_EXCITE, 1f, P.EXC1_DAMPING, 0f, P.EXC2_DAMPING, 1f},
			{P.OSC1_WAVE, 1f, P.EXC2_EXCITE, 0f, P.EXC1_DAMPING, 1f, P.EXC2_DAMPING, 0f},
			{P.EXC1_DECAY, 0f, P.EXC2_DECAY, .7f, P.EXC1_POSITION, 1f, P.EXC2_POSITION, .1f},
			{P.EXC1_DECAY, .5f, P.EXC2_DECAY, 1f, P.EXC1_POSITION, .02f, P.EXC2_POSITION, 0f},
			{P.MOD_AMOUNT_BASE, .6f, P.MOD_PITCH_AMOUNT, .8f, P.MOD_WAVE1_AMOUNT, 1f, P.MOD_WAVE2_AMOUNT, 0f},
			{P.MOD_ENV1_PITCH_AMOUNT, 0f, P.MOD_KEY_PITCH1_AMOUNT, 1f},
			// Position moving past both ends (its clamp), then back to the fader
			{P.MOD_PW1_AMOUNT, 1f, P.MOD_PW2_AMOUNT, 0f, P.MOD_ENV1_PW1_AMOUNT, 0f, P.MOD_ENV1_PW2_AMOUNT, 1f, P.EXC1_POSITION, .5f, P.EXC2_POSITION, .5f},
			{P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f},
			{P.OSC2_SYNC, 0f, P.OSC2_AM, .6f},
			{P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f, P.MOD_PW1_AMOUNT, .5f, P.MOD_PW2_AMOUNT, .5f, P.MOD_ENV1_PW1_AMOUNT, .5f, P.MOD_ENV1_PW2_AMOUNT, .5f},
		};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.EXITER, P.OscillatorMode.EXITER);
			P.setDirectly(P.AMP_ENV_S, 1f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 16);
				for (final int[] notes : new int[][] {high, low, chord}) {
					noteAll(warm, chord, ShortMessage.NOTE_OFF);
					noteAll(warm, notes, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, notes, ShortMessage.NOTE_OFF);
				}
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
		}
	}

	/**
	 * FM (FmOscillator): every wave on both operators of both pairs, feedback
	 * off and full, Decay off and on, Key scaling, the index cap (high notes,
	 * full Amount, high ratios) and carrier waves blended towards a sine,
	 * vibrato and Amount on the matrix (per-sample and per-buffer sources),
	 * sync, ring mod, glide and legato. Same reason as {@link #warmupAdditive}.
	 */
	private static void warmupFm(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final int[] low = {0, 7, 12, 19, 24, 28};
		final float[][] steps = new float[FmWaves.COUNT + 8][];
		for (int w = 0; w < FmWaves.COUNT; w++) {
			// every wave as modulator on one pair and carrier on the other
			final float v = FmWaves.value(w), u = FmWaves.value(FmWaves.COUNT - 1 - w);
			steps[w] = new float[] {P.FM1_MODWAVE, v, P.FM2_CARWAVE, v, P.FM1_CARWAVE, u, P.FM2_MODWAVE, u,
				P.FM1_FEEDBACK, (w & 1) == 0 ? 0f : 1f, P.FM2_FEEDBACK, (w & 1) == 0 ? .6f : 0f};
		}
		int k = FmWaves.COUNT;
		steps[k++] = new float[] {P.FM1_AMOUNT, 1f, P.FM2_AMOUNT, 0f, P.FM1_RATIO, 1f, P.FM2_RATIO, 0f, P.FM1_FINE, .9f};
		steps[k++] = new float[] {P.FM1_CONTOUR, .15f, P.FM2_CONTOUR, .8f, P.FM1_KEY, 1f, P.FM2_KEY, .2f, P.FM2_AMOUNT, .8f, P.FM2_FINE, .1f, P.FM2_OSC1, .1f};
		steps[k++] = new float[] {P.FM1_CONTOUR, .9f, P.FM2_CONTOUR, .3f, P.FM1_KEY, 0f, P.FM2_KEY, .8f, P.FM2_OSC1, .9f};
		steps[k++] = new float[] {P.FM1_CONTOUR, .5f, P.FM2_CONTOUR, .5f, P.FM1_KEY, .5f, P.FM2_KEY, .5f, P.FM1_RATIO, FmOscillator.ratioValue(1)};
		steps[k++] = new float[] {P.MOD_AMOUNT_BASE, .6f, P.MOD_PITCH_AMOUNT, .8f, P.MOD_WAVE1_AMOUNT, 1f, P.MOD_PW2_AMOUNT, 0f,
			P.MOD_ENV1_WAVE2_AMOUNT, .9f, P.MOD_ENV1_PW1_AMOUNT, .8f};
		steps[k++] = new float[] {P.MOD_ENV2_WAVE1_AMOUNT, .9f, P.MOD_VEL_WAVE2_AMOUNT, .9f, P.MOD_KEY_PW1_AMOUNT, .2f, P.MOD_ENV1_PITCH_AMOUNT, 0f};
		steps[k++] = new float[] {P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f, P.OSC2_AM, .6f};
		steps[k++] = new float[] {P.OSC2_SYNC, 0f, P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f, P.OSC_MONO, 1f};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.FM, P.OscillatorMode.FM);
			P.setDirectly(P.AMP_ENV_S, 1f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 16);
				for (final int[] notes : new int[][] {high, low, chord}) {
					noteAll(warm, chord, ShortMessage.NOTE_OFF);
					noteAll(warm, notes, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, notes, ShortMessage.NOTE_OFF);
				}
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			// the shortest Decay, held until the index has died out (its floor)
			P.set(P.FM1_CONTOUR, 0f);
			P.set(P.FM2_CONTOUR, 0f);
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, fmDecayFloorBuffers());
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
			// OSC 1 into OSC 2's operators, every engine there (an Exciter's trim
			// undone): the modulator in one pass, the carrier in the other
			P.setToDefaults();
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.FM2_OSC1, pass);
			for (final P.OscillatorMode mode : P.OscillatorMode.values()) {
				P.setModes(mode, P.OscillatorMode.FM);
				P.setDirectly(P.FM2_MODWAVE, FmWaves.value(mode.ordinal() % FmWaves.COUNT));
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 24);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
		}
	}

	/**
	 * West (WestOscillator): every modulator wave on both oscillators, with
	 * ratios from the free rates to ×32 (the band-limited corners and, on
	 * high notes, the sine the triangle and saw turn into), Index past
	 * through zero, Timbre, Symmetry and AM at their ends, the Contour's
	 * decay, swell and floor, Timbre and Index on the matrix (per-sample and
	 * per-buffer sources), sync, ring mod, glide and legato, and OSC 2
	 * modulated by OSC 1 in every engine. Same reason as {@link #warmupAdditive}.
	 */
	private static void warmupWest(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final int[] low = {0, 7, 12, 19, 24, 28};
		final int waves = WestOscillator.MOD_WAVE_NAMES.length;
		final float[][] steps = new float[waves * 2 + 7][];
		int k = 0;
		for (int w = 0; w < waves; w++) {
			final float v = w / (float) (waves - 1), u = (waves - 1 - w) / (float) (waves - 1);
			// every wave on both oscillators, at a ratio and at a free rate
			steps[k++] = new float[] {P.WEST1_MODWAVE, v, P.WEST2_MODWAVE, u, P.WEST1_RATIO, WestOscillator.ratioValue(1),
				P.WEST2_RATIO, WestOscillator.ratioValue(.25f), P.WEST1_INDEX, .5f, P.WEST2_INDEX, 1f};
			steps[k++] = new float[] {P.WEST1_RATIO, WestOscillator.freeValue(w), P.WEST2_RATIO, 1f,
				P.WEST1_TIMBRE, (w & 1) == 0 ? 1f : 0f, P.WEST2_TIMBRE, (w & 1) == 0 ? 0f : 1f};
		}
		steps[k++] = new float[] {P.WEST1_AM, 1f, P.WEST2_AM, .5f, P.WEST1_SYM, 1f, P.WEST2_SYM, 0f, P.WEST1_RATIO, WestOscillator.ratioValue(1.5f)};
		steps[k++] = new float[] {P.WEST1_CONTOUR, .15f, P.WEST2_CONTOUR, .8f, P.WEST1_AM, 0f, P.WEST2_AM, 1f, P.WEST1_TIMBRE, .7f, P.WEST2_TIMBRE, .7f};
		steps[k++] = new float[] {P.WEST1_CONTOUR, .9f, P.WEST2_CONTOUR, .3f, P.WEST1_SYM, .5f, P.WEST2_SYM, .5f};
		steps[k++] = new float[] {P.WEST1_CONTOUR, .5f, P.WEST2_CONTOUR, .5f, P.MOD_AMOUNT_BASE, .6f, P.MOD_PITCH_AMOUNT, .8f,
			P.MOD_WAVE1_AMOUNT, 1f, P.MOD_PW2_AMOUNT, 0f, P.MOD_ENV1_WAVE2_AMOUNT, .9f, P.MOD_ENV1_PW1_AMOUNT, .8f};
		steps[k++] = new float[] {P.MOD_ENV2_WAVE1_AMOUNT, .9f, P.MOD_VEL_WAVE2_AMOUNT, .9f, P.MOD_KEY_PW1_AMOUNT, .2f, P.MOD_ENV1_PITCH_AMOUNT, 0f};
		steps[k++] = new float[] {P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f, P.OSC2_AM, .6f};
		steps[k++] = new float[] {P.OSC2_SYNC, 0f, P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f, P.OSC_MONO, 1f};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.WEST, P.OscillatorMode.WEST);
			P.setDirectly(P.AMP_ENV_S, 1f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 16);
				for (final int[] notes : new int[][] {high, low, chord}) {
					noteAll(warm, chord, ShortMessage.NOTE_OFF);
					noteAll(warm, notes, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, notes, ShortMessage.NOTE_OFF);
				}
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			// the shortest decay, held until the fold has died out (its floor)
			P.set(P.WEST1_CONTOUR, 0f);
			P.set(P.WEST2_CONTOUR, 0f);
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, fmDecayFloorBuffers());
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
			// OSC 2 modulated by OSC 1, every engine there (an Exciter's trim undone)
			P.setToDefaults();
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.WEST2_MODSRC, 1f);
			P.setDirectly(P.WEST2_INDEX, .6f);
			P.setDirectly(P.WEST2_AM, .5f);
			for (final P.OscillatorMode mode : P.OscillatorMode.values()) {
				P.setModes(mode, P.OscillatorMode.WEST);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 24);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
		}
	}

	/**
	 * Modal (ModalOscillator, OSC 2's alone): every exciter (OSC 1's signal
	 * too) beside another OSC 1 engine each time, struck, held and released
	 * (the mallet's mute, the sustained exciters' ramps), Geometry from
	 * squeezed to glass, Damping, Brightness, Position, Timbre and the
	 * exciter's own control at their ends, Contour's decay, swell and floor,
	 * its targets on the matrix, high notes (few modes) and low ones (all),
	 * ring mod, glide and legato (a ringing body struck again), a struck chord
	 * left to die away (coefficients kept, died-away modes left out), and OSC
	 * 2 driven by OSC 1 in every engine. Same reason as {@link #warmupAdditive}.
	 */
	private static void warmupModal(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final int[] high = {96, 103, 108, 115, 120, 127};
		final int[] low = {0, 7, 12, 19, 24, 28};
		final P.OscillatorMode[] others = P.OscillatorMode.values();
		final int exciters = ModalOscillator.exciterSteps(true);
		final float[][] steps = new float[exciters + 6][];
		int k = 0;
		for (int e = 0; e < exciters; e++) {
			// every exciter, the body from one end to the other
			steps[k++] = new float[] {P.MODAL2_EXCITER, ModalOscillator.exciterValue(e, true),
				P.MODAL2_GEOMETRY, e / (exciters - 1f), P.MODAL2_DAMPING, (e & 1) == 0 ? 0f : .9f,
				P.MODAL2_META, (e & 1) == 0 ? 0f : 1f, P.MODAL2_TIMBRE, 1 - e / (exciters - 1f)};
		}
		steps[k++] = new float[] {P.MODAL2_BRIGHTNESS, 0f, P.MODAL2_POSITION, 1f, P.MODAL2_DAMPING, 1f};
		steps[k++] = new float[] {P.MODAL2_CONTOUR, .8f, P.MODAL2_BRIGHTNESS, .9f, P.MODAL2_POSITION, .5f};
		steps[k++] = new float[] {P.MODAL2_CONTOUR, .3f, P.MODAL2_POSITION, .3f};
		steps[k++] = new float[] {P.MODAL2_CONTOUR, .5f, P.MOD_AMOUNT_BASE, .6f, P.MOD_PITCH_AMOUNT, .8f,
			P.MOD_WAVE1_AMOUNT, 1f, P.MOD_PW2_AMOUNT, 0f, P.MOD_ENV1_WAVE2_AMOUNT, .9f, P.MOD_ENV1_PW1_AMOUNT, .8f};
		steps[k++] = new float[] {P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f, P.OSC2_AM, .6f};
		steps[k++] = new float[] {P.OSC2_SYNC, 0f, P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f, P.OSC_MONO, 1f};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setModes(P.OscillatorMode.BLEP, P.OscillatorMode.MODAL);
			P.setDirectly(P.AMP_ENV_S, 1f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			int s = pass;
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				P.set(P.OSC_MODE, P.modeValue(others[s++ % others.length]));
				// (the grid's Wave / PW columns land on Brightness and Position: GridSlots)
				renderBuffers(warm, buffers, wL, wR, 16);
				for (final int[] notes : new int[][] {high, low, chord}) {
					noteAll(warm, chord, ShortMessage.NOTE_OFF);
					noteAll(warm, notes, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
					noteAll(warm, notes, ShortMessage.NOTE_OFF);
					renderBuffers(warm, buffers, wL, wR, 4);
				}
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 30);
			// the shortest Contour held until Brightness's decay has reached its
			// floor; then a struck chord, no pitch modulation, left to die away:
			// the coefficients kept from block to block, the died-away modes left out
			P.setToDefaults();
			P.setModes(P.OscillatorMode.BLEP, P.OscillatorMode.MODAL);
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.set(P.MODAL2_CONTOUR, 0f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, fmDecayFloorBuffers());
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			P.set(P.MODAL2_CONTOUR, .5f);
			P.set(P.MODAL2_DAMPING, .7f); // a short ring (up = more damping)
			P.set(P.SLOT2_DEPTH, .5f); // no vibrato
			for (final int[] notes : new int[][] {chord, low, high}) {
				noteAll(warm, notes, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 600);
				noteAll(warm, notes, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			// OSC 2 driven by OSC 1, every engine there (an Exciter's trim undone)
			P.setToDefaults();
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.MODAL2_EXCITER, ModalOscillator.exciterValue(ModalOscillator.EXT, true));
			P.setDirectly(P.MODAL2_META, pass == 0 ? 0f : 1f); // Choke: Free, then 200 ¢
			for (final P.OscillatorMode mode : others) {
				P.setModes(mode, P.OscillatorMode.MODAL);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 24);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			// Modal on OSC 1 (since two voice threads): every OSC 1 exciter, the
			// body from end to end, beside every engine on OSC 2 (its ring, its
			// sync, OSC 2's Modal and West driven by it), struck, held, released
			P.setToDefaults();
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.OSC2_AM, .4f);
			P.setDirectly(P.WEST2_MODSRC, 1f);
			P.setDirectly(P.MODAL2_EXCITER, ModalOscillator.exciterValue(ModalOscillator.EXT, true));
			final int exc1 = ModalOscillator.exciterSteps(false);
			for (int m = 0; m < others.length; m++) {
				final int e = (m + pass) % exc1;
				P.set(P.MODAL1_EXCITER, ModalOscillator.exciterValue(e, false));
				P.set(P.MODAL1_GEOMETRY, (m % 5) / 4f);
				P.set(P.MODAL1_DAMPING, (m & 1) == 0 ? .1f : .9f);
				P.set(P.MODAL1_META, (m & 1) == 0 ? 0f : 1f);
				P.set(P.MODAL1_CONTOUR, m % 3 == 0 ? .2f : m % 3 == 1 ? .8f : .5f);
				P.set(P.OSC2_SYNC, (m & 2) == 0 ? 0f : 1f);
				P.setModes(P.OscillatorMode.MODAL, others[m]);
				for (final int[] notes : new int[][] {chord, high, low}) {
					noteAll(warm, notes, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 16);
					noteAll(warm, notes, ShortMessage.NOTE_OFF);
					renderBuffers(warm, buffers, wL, wR, 6);
				}
			}
		}
	}

	/**
	 * The lowpass gate (AnalogSynthVoice.lpg) and the Amp Env's Strike: LPG
	 * and LP mode, the vactrol's Response and Color at their ends, struck
	 * notes tapped and held (a strike ends by itself, its note-off is
	 * ignored), notes that ring on after their envelope has ended and are
	 * played again while they do, a strike with Loop on (Loop wins).
	 */
	private static void warmupGate(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final float[][] steps = {
			{P.LPG_MODE, .5f, P.LPG_RESPONSE, 0f, P.LPG_COLOR, 1f, P.AMP_ENV_STRIKE, 0f},
			{P.LPG_MODE, .5f, P.LPG_RESPONSE, 1f, P.LPG_COLOR, 0f, P.AMP_ENV_STRIKE, 1f},
			{P.LPG_MODE, 1f, P.LPG_RESPONSE, .4f, P.LPG_COLOR, .7f, P.AMP_ENV_STRIKE, 1f},
			{P.LPG_MODE, 1f, P.AMP_ENV_STRIKE, 0f},
			{P.LPG_MODE, .5f, P.AMP_ENV_STRIKE, 1f, P.AMP_ENV_LOOP, 1f},
			{P.LPG_MODE, 0f, P.AMP_ENV_STRIKE, 1f, P.AMP_ENV_LOOP, 0f},
		};
		for (int pass = 0; pass < 2; pass++) {
			P.setToDefaults();
			P.setDirectly(P.AMP_ENV_S, .7f);
			P.setDirectly(P.AMP_ENV_D, .3f);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				// held, let go, played again while it rings on, tapped
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 40);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 12);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 4);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 60);
			}
		}
	}

	/**
	 * Granular (GranularOscillator): every Window, Density and Width from
	 * sparse to more grains than there are slots (shortened grains), the
	 * playhead backwards, frozen and fast, Spray, Key on (grains aligned to
	 * the note) and off, grains wrapping at the sample's end, a sample swap
	 * under held notes, Position and Width on the matrix (per-sample and
	 * per-buffer sources), notes from the lowest to the highest octave level
	 * and pitch modulation past the read cap, sync, ring mod, glide and
	 * legato. Same reason as {@link #warmupAdditive}. Each oscillator gets
	 * its sample back afterwards.
	 */
	private static void warmupGranular(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final String keep1 = SampleLibrary.selected(1), keep2 = SampleLibrary.selected(2);
		SampleLibrary.setSynchronous(true);
		try {
			final int[] high = {96, 103, 108, 115, 120, 127};
			final int[] low = {0, 7, 12, 19, 24, 28};
			final float[][] steps = {
				{P.GRAN1_WINDOW, 0f, P.GRAN2_WINDOW, 1f, P.GRAN1_DENSITY, 1f, P.GRAN2_DENSITY, 0f},
				{P.GRAN1_WINDOW, .4f, P.GRAN2_WINDOW, .7f, P.GRAN1_WIDTH, 1f, P.GRAN2_WIDTH, 0f, P.GRAN2_DENSITY, 1f},
				{P.GRAN1_MOVEMENT, 0f, P.GRAN2_MOVEMENT, .5f, P.GRAN1_SPRAY, 1f, P.GRAN2_SPRAY, .3f, P.GRAN1_DENSITY, .3f, P.GRAN1_ONCE, 1f},
				{P.GRAN1_MOVEMENT, 1f, P.GRAN2_MOVEMENT, .2f, P.GRAN1_POSITION, .97f, P.GRAN2_POSITION, .99f, P.GRAN2_WIDTH, 1f, P.GRAN2_ONCE, 1f},
				{P.GRAN1_KEY, 0f, P.GRAN2_KEY, 0f, P.GRAN1_ROOT, 0f, P.GRAN2_ROOT, 1f, P.GRAN1_ONCE, 0f, P.GRAN2_ONCE, 0f},
				{P.GRAN1_KEY, 1f, P.GRAN2_KEY, 1f, P.GRAN1_ROOT, .5f, P.GRAN2_ROOT, .375f, P.GRAN1_SPRAY, 0f, P.GRAN1_EVEN, 1f, P.GRAN2_EVEN, .5f},
				{P.MOD_AMOUNT_BASE, .6f, P.MOD_PITCH_AMOUNT, .8f, P.MOD_WAVE1_AMOUNT, 1f, P.MOD_PW2_AMOUNT, 0f,
					P.MOD_ENV1_WAVE2_AMOUNT, .9f, P.MOD_ENV1_PW1_AMOUNT, .8f, P.MOD_ENV1_PITCH2_AMOUNT, 1f},
				{P.MOD_ENV2_WAVE1_AMOUNT, .9f, P.MOD_VEL_WAVE2_AMOUNT, .9f, P.MOD_KEY_PW1_AMOUNT, .2f, P.MOD_ENV1_PITCH_AMOUNT, 0f,
					P.MOD_ENV1_PITCH2_AMOUNT, .5f},
				{P.OSC2_SYNC, 1f, P.OSC2_TUNING, .7f, P.OSC2_AM, .6f},
				{P.OSC2_SYNC, 0f, P.OSC2_AM, 0f, P.OSC_GLIDE_RATE, .3f, P.OSC_MONO, 1f},
				// OSC 1 as OSC 2's source (LiveGrains), switched under held notes: following,
				// stretched and once, backwards, frozen, following an octave up, back to the sample
				{P.OSC_MONO, 0f, P.GRAN2_SOURCE, 1f, P.GRAN2_MOVEMENT, .75f, P.GRAN2_POSITION, .1f, P.GRAN2_WIDTH, .5f, P.GRAN2_FEEDBACK, .7f, P.GRAN2_REVERSE, .5f, P.OSC2_TUNING, .5f},
				{P.GRAN2_MOVEMENT, .6f, P.GRAN2_ONCE, 1f, P.GRAN2_REVERSE, 1f, P.OSC2_AM, .5f},
				{P.GRAN2_MOVEMENT, 0f, P.GRAN2_ONCE, 0f, P.GRAN2_REVERSE, 0f, P.OSC2_TUNING, .25f},
				{P.GRAN2_MOVEMENT, .5f, P.GRAN2_REVERSE, .5f, P.OSC2_TUNING, 1f, P.GRAN2_WIDTH, 1f, P.GRAN2_WINDOW, .4f},
				{P.GRAN2_MOVEMENT, .75f, P.GRAN2_FEEDBACK, 1f, P.OSC2_TUNING, .75f, P.GRAN2_WIDTH, .4f},
				{P.GRAN2_SOURCE, 0f},
			};
			for (int pass = 0; pass < 2; pass++) {
				P.setToDefaults();
				P.setModes(P.OscillatorMode.GRANULAR, P.OscillatorMode.GRANULAR);
				P.setDirectly(P.AMP_ENV_S, 1f);
				SampleLibrary.select(1, SampleLibrary.BUNDLED[pass]);
				SampleLibrary.select(2, SampleLibrary.BUNDLED[3 - pass]);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 16);
				for (int k = 0; k < steps.length; k++) {
					final float[] step = steps[k];
					for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
					if (k == 3) SampleLibrary.select(1, SampleLibrary.BUNDLED[2]); // a swap under held notes
					renderBuffers(warm, buffers, wL, wR, 24);
					for (final int[] notes : new int[][] {high, low, chord}) {
						noteAll(warm, chord, ShortMessage.NOTE_OFF);
						noteAll(warm, notes, ShortMessage.NOTE_ON);
						renderBuffers(warm, buffers, wL, wR, 8);
						noteAll(warm, notes, ShortMessage.NOTE_OFF);
					}
					noteAll(warm, chord, ShortMessage.NOTE_ON);
					renderBuffers(warm, buffers, wL, wR, 8);
				}
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				renderBuffers(warm, buffers, wL, wR, 30);
			}
		} finally {
			SampleLibrary.select(1, keep1);
			SampleLibrary.select(2, keep2);
			SampleLibrary.setSynchronous(false);
		}
	}

	/** Time for the shortest FM Contour decay (20 ms half-life) to fall below its
	 * floor of 1e-4 (about 13 half-lives, 0.27 s), with room to spare. */
	private static final float FM_DECAY_FLOOR_SECONDS = .43f;

	/** {@link #FM_DECAY_FLOOR_SECONDS} in buffers of the current size. A fixed
	 * 160 buffers fell short at buffer size 64 (0.21 s): the floor was never
	 * reached, and the first FM patch whose index died out (Nylon Pluck) threw
	 * FmOscillator.render away (~300% for three buffers on the Pi 4B). */
	private static int fmDecayFloorBuffers() {
		return (int) Math.ceil(FM_DECAY_FLOOR_SECONDS * P.SAMPLE_RATE_HZ / P.SAMPLE_BUFFER_SIZE);
	}

	private static void renderBuffers(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int count) {
		// the sections below still route by the old grid's cells (their
		// scratch): the slots follow them, through the fade, when a section
		// changed one (a loaded patch keeps its own slots)
		if (gridScratch && cellsChanged()) GridSlots.cellsToSlots(false);
		for (int i = 0; i < count; i++) {
			wL.rewind();
			wR.rewind();
			P.interpolate();
			warm.process(buffers, P.SAMPLE_BUFFER_SIZE);
		}
		warmupBuffers += count;
	}

	/**
	 * LFO 2 in every oscillator mode: all its matrix targets, ring mod, key
	 * trig, S&H, cross-modulation with LFO 1, on and off again. Patches rarely
	 * use all of it, and a branch C2 never saw taken (ring mod switch, key
	 * trig) deoptimises the voice code the first time one does
	 * ({@link #warmupAdditive}).
	 */
	private static void warmupLfo2(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final float[][] steps = {
			{P.LFO2_AMOUNT_BASE, .6f, P.LFO2_RATE, .6f, P.MOD_LFO2_PITCH_AMOUNT, .6f, P.MOD_LFO2_PITCH2_AMOUNT, .4f,
				P.MOD_LFO2_FILTER1_AMOUNT, .8f, P.MOD_LFO2_FILTER2_AMOUNT, .3f, P.MOD_LFO2_NOISE_AMOUNT, .7f,
				P.MOD_LFO2_OSC2VOL_AMOUNT, .7f, P.MOD_LFO2_VOL_AMOUNT, .7f, P.MOD_LFO2_DELAY_AMOUNT, .7f},
			{P.MOD_LFO2_WAVE1_AMOUNT, .9f, P.MOD_LFO2_WAVE2_AMOUNT, .1f, P.MOD_LFO2_PW1_AMOUNT, .8f, P.MOD_LFO2_PW2_AMOUNT, .2f},
			{P.MOD_LFO2_RING_AMOUNT, .8f, P.LFO2_RESET, 1f, P.LFO2_TYPE, 1f},
			{P.MOD_AMOUNT_BASE, .5f, P.MOD_LFO2_LFOAMT_AMOUNT, .9f, P.MOD_LFO2_LFORATE_AMOUNT, .8f,
				P.MOD_LFO_LFO2AMT_AMOUNT, .9f, P.MOD_LFO_LFO2RATE_AMOUNT, .8f, P.MOD_LFO2_LFO2RATE_AMOUNT, .7f},
			{P.MOD_ENV1_LFO2AMT_AMOUNT, .8f, P.MOD_KEY_LFO2RATE_AMOUNT, .8f, P.MOD_VEL_LFO2AMT_AMOUNT, .2f},
		};
		final float[] d = P.defaultValues();
		for (P.OscillatorMode mode : P.OscillatorMode.values()) {
			P.setToDefaults();
			P.setModes(mode, mode);
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.FILTER1_ON, 1f);
			P.setDirectly(P.FILTER2_ON, 1f);
			P.setDirectly(P.DELAY_WET, .3f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 24);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			for (int s = steps.length - 1; s >= 0; s--) {
				for (int i = 0; i < steps[s].length; i += 2) P.set((int) steps[s][i], d[(int) steps[s][i]]);
				renderBuffers(warm, buffers, wL, wR, 12);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 20);
		}
	}

	/**
	 * The Turing machine in every oscillator mode: all its matrix targets,
	 * ring mod, Chance and Jitter, the synced clock and Key, Lag, on and off again
	 * (as {@link #warmupLfo2}: no patch uses it yet).
	 */
	private static void warmupTuring(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final float[][] steps = {
			{P.TURING_RATE, .8f, P.TURING_CHANCE, .5f, P.MOD_TURING_PITCH_AMOUNT, .6f, P.MOD_TURING_PITCH2_AMOUNT, .4f,
				P.MOD_TURING_FILTER1_AMOUNT, .8f, P.MOD_TURING_FILTER2_AMOUNT, .3f, P.MOD_TURING_NOISE_AMOUNT, .7f,
				P.MOD_TURING_OSC2VOL_AMOUNT, .7f, P.MOD_TURING_VOL_AMOUNT, .7f, P.MOD_TURING_DELAY_AMOUNT, .7f},
			{P.MOD_TURING_WAVE1_AMOUNT, .9f, P.MOD_TURING_WAVE2_AMOUNT, .1f, P.MOD_TURING_PW1_AMOUNT, .8f, P.MOD_TURING_PW2_AMOUNT, .2f},
			{P.MOD_TURING_RING_AMOUNT, .8f, P.TURING_SYNC, 1f, P.TURING_LAG, .6f},
			{P.MOD_AMOUNT_BASE, .5f, P.LFO2_AMOUNT_BASE, .5f, P.MOD_TURING_LFOAMT_AMOUNT, .9f, P.MOD_TURING_LFORATE_AMOUNT, .8f,
				P.MOD_TURING_LFO2AMT_AMOUNT, .2f, P.MOD_TURING_LFO2RATE_AMOUNT, .7f},
			{P.TURING_KEY, 1f, P.TURING_JITTER, 1f},
			{P.TURING_LAG, 0f}, // Key with and without Lag
			// Res 1 / 2 and the Amp Env's Attack / Time (any source: one sum each)
			{P.MOD_TURING_RES1_AMOUNT, .95f, P.MOD_TURING_RES2_AMOUNT, .05f, P.MOD_TURING_ATTACK_AMOUNT, .9f,
				P.MOD_TURING_TIME_AMOUNT, .1f, P.MOD_LFO_RES1_AMOUNT, .8f},
		};
		final float[] d = P.defaultValues();
		for (P.OscillatorMode mode : P.OscillatorMode.values()) {
			P.setToDefaults();
			P.setModes(mode, mode);
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.FILTER1_ON, 1f);
			P.setDirectly(P.FILTER2_ON, 1f);
			P.setDirectly(P.DELAY_WET, .3f);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 24);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 8);
			}
			for (int s = steps.length - 1; s >= 0; s--) {
				for (int i = 0; i < steps[s].length; i += 2) P.set((int) steps[s][i], d[(int) steps[s][i]]);
				renderBuffers(warm, buffers, wL, wR, 12);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 20);
		}
	}

	/**
	 * MIDI clock sync: synced LFOs (S&H, Retrig), synced envelope loops of
	 * all five envelopes, synced delay times (tape and digital), at two tempi,
	 * on and off again. Off by default in every patch, so the first synced
	 * one would otherwise meet code C2 never saw ({@link #warmupAdditive}).
	 * Leaves the tempo clock as it found it.
	 */
	private static void warmupSync(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		final float[][] steps = {
			{P.LFO1_SYNC, 1f, P.LFO2_SYNC, 1f, P.MOD_AMOUNT_BASE, .5f, P.MOD_FILTER1_AMOUNT, .8f, P.LFO2_AMOUNT_BASE, .5f, P.MOD_LFO2_PITCH_AMOUNT, .6f},
			{P.MOD_LFO_TYPE, 1f, P.LFO2_TYPE, 1f, P.MOD_LFO_RESET, 1f, P.LFO2_RESET, 1f},
			{P.MOD_ENV1_LOOP, 1f, P.MOD_ENV1_SYNC, 1f, P.MOD_ENV2_LOOP, 1f, P.MOD_ENV2_SYNC, 1f, P.MOD_ENV1_PITCH_AMOUNT, .6f,
				P.FILTER1_ENV_LOOP, 1f, P.FILTER1_ENV_SYNC, 1f, P.FILTER2_ENV_LOOP, 1f, P.FILTER2_ENV_SYNC, 1f,
				P.AMP_ENV_LOOP, 1f, P.AMP_ENV_SYNC, 1f, P.AMP_ENV_D, .2f, P.MOD_ENV1_D, .1f},
			{P.DELAY_SYNC, 1f, P.DELAY_WET, .4f, P.DELAY_RATE, .9f, P.DELAY_RATE_RIGHT, .4f},
			{P.DELAY_TYPE, 1f},
			{P.CHORUS_TYPE, P.ChorusType.ENSEMBLE.value(), P.CHORUS_DEPTH, .5f, P.REVERB_ONE_KNOB, .5f, P.REVERB_PREDELAY, .5f},
			{P.CHORUS_TYPE, P.ChorusType.FLANGER.value(), P.CHORUS_DEPTH, .5f, P.CHORUS_FEEDBACK, .2f},
			{P.REVERB_TYPE, 1f, P.REVERB_ONE_KNOB, .5f, P.REVERB_PREDELAY, .5f},
			{P.REVERB_TYPE, P.ReverbType.FROST.value(), P.REVERB_ONE_KNOB, .5f, P.REVERB_SHIMMER, 1f},
		};
		final float[] d = P.defaultValues();
		for (P.OscillatorMode mode : new P.OscillatorMode[] {P.OscillatorMode.BLEP, P.OscillatorMode.WAVETABLE}) {
			P.setToDefaults();
			P.setModes(mode, mode);
			P.setDirectly(P.AMP_ENV_S, 1f);
			P.setDirectly(P.FILTER1_ON, 1f);
			P.setDirectly(P.FILTER2_ON, 1f);
			TempoClock.forceBpm(mode == P.OscillatorMode.BLEP ? 90 : 170);
			noteAll(warm, chord, ShortMessage.NOTE_ON);
			renderBuffers(warm, buffers, wL, wR, 16);
			for (final float[] step : steps) {
				for (int i = 0; i < step.length; i += 2) P.set((int) step[i], step[i + 1]);
				renderBuffers(warm, buffers, wL, wR, 40);
				noteAll(warm, chord, ShortMessage.NOTE_OFF);
				noteAll(warm, chord, ShortMessage.NOTE_ON);
				renderBuffers(warm, buffers, wL, wR, 24);
			}
			for (int s = steps.length - 1; s >= 0; s--) {
				for (int i = 0; i < steps[s].length; i += 2) P.set((int) steps[s][i], d[(int) steps[s][i]]);
				renderBuffers(warm, buffers, wL, wR, 12);
			}
			noteAll(warm, chord, ShortMessage.NOTE_OFF);
			renderBuffers(warm, buffers, wL, wR, 20);
		}
		TempoClock.reset();
	}

	private static void warmupChord(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR,
			int[] chord, int heldBuffers, int releasedBuffers) {
		// one block first, as in real use (notes never precede audio)
		wL.rewind();
		wR.rewind();
		P.interpolate();
		warm.process(buffers, P.SAMPLE_BUFFER_SIZE);
		for (int note : chord) {
			warm.onMidiNoteMessage(null, ShortMessage.NOTE_ON, note, 100, 0);
		}
		for (int i = 0; i < heldBuffers + releasedBuffers; i++) {
			if (i == heldBuffers) {
				for (int note : chord) {
					warm.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, note, 0, 0);
				}
			}
			wL.rewind();
			wR.rewind();
			P.interpolate();
			warm.process(buffers, P.SAMPLE_BUFFER_SIZE);
		}
	}

	/** Engine start-up state, for the status endpoint and the input lock. */
	public static final int STATE_STARTING = 0, STATE_WARMING = 1, STATE_READY = 2;
	public static volatile int STATE = STATE_STARTING;

	/**
	 * Buffers the warm-up renders besides the patch run (random rounds and
	 * the per-mode sections), and per patch in the patch run. Only used for
	 * the progress shown while warming up: update the first from the
	 * "JIT warmup sections done" log line when the warm-up changes (its
	 * buffers less the patches, less the timed part below).
	 */
	private static final int WARMUP_FIXED_BUFFERS = 26200; // measured 2026-12-25, with OSC 1 into Granular: the sections before the settle tours, less the patches and the timed part
	/** The part of those sections that renders a fixed time, not a fixed
	 * count: twice the buffers at 64 frames (644 at 128, 2026-12-20) */
	private static final int WARMUP_TIMED_BUFFERS_128 = 644;
	private static final int WARMUP_BUFFERS_PER_PATCH = 32;
	private static volatile int warmupBuffers = 0;
	private static int warmupExpected = 1;
	/** The highest progress reported: a fourth settle tour runs past the
	 * estimate, and the bar then holds rather than going back */
	private static volatile float warmupShown = 0f;

	/** Buffers of the digital delay's wrap before the settle tours (warmupSettle) */
	private static int warmupWrapBuffers() {
		return (int) Math.ceil(2.2 * P.SAMPLE_RATE_HZ / P.SAMPLE_BUFFER_SIZE) + SETTLE_RELEASED_BUFFERS;
	}

	/** True while the warm-up runs: UI and MIDI input are ignored then. */
	public static boolean isWarmingUp() {
		return STATE == STATE_WARMING;
	}

	/** Warm-up progress 0..1 (estimate; 1 once the synth is ready). */
	public static float warmupProgress() {
		if (STATE == STATE_READY) return 1f;
		if (STATE == STATE_STARTING) return 0f;
		final float p = Math.min(0.99f, warmupBuffers / (float) Math.max(1, warmupExpected));
		if (p > warmupShown) warmupShown = p;
		return warmupShown;
	}

	public static volatile float LOAD = 0;
	public static volatile int MISSED_DEADLINES = 0;
	/** Highest output sample magnitude since LoadLog last reset it (1.0 = 0 dBFS). */
	public static volatile float OUT_PEAK = 0;
	/** Output samples beyond ±1.0 before the engine's final soft clip (they would
	 * have hard-clipped at the 16 bit conversion), plus any still beyond it after. */
	public static volatile int CLIPPED_SAMPLES = 0;
	/** Per-channel output peak for the UI level meter (reset by the sender). */
	public static final float[] METER_PEAK = new float[2];
	private static long bufferTimeNS = 0;
	private long lastCallbackNanos = 0;
	
	@Override
	public boolean process(long time, List<FloatBuffer> inputs, List<FloatBuffer> outputs, int nframes) {
		final long nowNanos = System.nanoTime();
		if (lastCallbackNanos > 0) {
			// +1 when more than 1.5 buffers late, without an if: the first
			// miss after a start took a branch C2 had never seen taken and
			// threw the audio loop's compiled code away just when the audio
			// was struggling (Pi 3B: ~1.7 s of falling behind)
			MISSED_DEADLINES += (int) ((bufferTimeNS * 3 / 2 - (nowNanos - lastCallbackNanos)) >>> 63);
		}
		lastCallbackNanos = nowNanos;
		if (synthengine!=null) {
			try {
				long startnanos = System.nanoTime();
				P.interpolate();
				synthengine.process(outputs, nframes);
				final float load = (System.nanoTime()-startnanos)/(float)bufferTimeNS;
				LOAD = load;
				overloadGuard(load);
				// output level meter (index loops: no iterator allocation)
				float peak = OUT_PEAK;
				int clipped = 0;
				for (int c = 0; c < outputs.size(); c++) {
					final FloatBuffer out = outputs.get(c);
					float chPeak = c < 2 ? METER_PEAK[c] : 0;
					for (int i = 0; i < nframes; i++) {
						// No branches: the warm-up never runs this method, so C2
						// compiled it from silence, and an if never seen taken
						// threw the audio loop's compiled code away at the first
						// sound after a start (and would again at the first clip).
						// (A NaN sample, which ParamFuzz rules out, now shows as
						// NaN in the peaks instead of being skipped.)
						final float v = Math.abs(out.get(i));
						peak = Math.max(peak, v);
						chPeak = Math.max(chPeak, v);
						clipped += Float.floatToRawIntBits(1f - v) >>> 31; // v > 1
					}
					if (c < 2) METER_PEAK[c] = chPeak;
				}
				OUT_PEAK = peak;
				clipped += AnalogSynth.overFullScale;
				CLIPPED_SAMPLES += clipped; // no if: see the meter above
			}
			catch (Exception e) {
				log.error("Error processing", e);
				return true;
			}
		}
		return true;
	}

	/**
	 * Overload guard. When rendering takes most of the buffer time, the sound
	 * card underruns and keeps underrunning while rendering is slower than real
	 * time (with JAudioLibs' Estimated pacing the output even stayed silent until
	 * rendering was clearly faster again, seen on the Pi 3B with 8 voices). So above
	 * OVERLOAD_THRESHOLD (smoothed) one voice is faded out, then the guard waits
	 * SHED_COOLDOWN_BUFFERS for the load to settle before shedding another.
	 * Single spikes (patch load, GC) are capped so they alone can't trigger it.
	 */
	private void overloadGuard(final float load) {
		loadSmoothed += (Math.min(load, LOAD_SPIKE_CAP) - loadSmoothed) * LOAD_SMOOTHING;
		if (shedCooldown > 0) {
			shedCooldown--;
		}
		else if (loadSmoothed > OVERLOAD_THRESHOLD && synthengine.shedVoice()) {
			SHED_VOICES++;
			shedCooldown = SHED_COOLDOWN_BUFFERS;
		}
	}

	// Tuned on the Pi 3B: chord onsets (note messages, UI updates, kiosk repaint)
	// cost extra for ~100 ms; with 0.8 / 21 ms smoothing the guard already
	// faded out a voice of a 6-note chord, which then runs at ~75%.
	private static final float OVERLOAD_THRESHOLD = 0.85f;
	private static final float LOAD_SPIKE_CAP = 1.2f;
	/** ~16 buffers time constant (~43 ms at 128 frames, 48 kHz) */
	private static final float LOAD_SMOOTHING = 0.0625f;
	/** ~64 ms at 128 frames, 48 kHz: lets a fading voice (15 ms) and the smoothing settle */
	private static final int SHED_COOLDOWN_BUFFERS = 24;
	private float loadSmoothed = 0;
	private int shedCooldown = 0;
	/** Voices faded out by the overload guard since start (load log). */
	public static volatile int SHED_VOICES = 0;

	@Override
	public void shutdown() {
	}
	
	private static final Logger log = LoggerFactory.getLogger(SynthPiAudioClient.class);
}
