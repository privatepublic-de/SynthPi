package de.privatepublic.pi.synth;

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
import org.jaudiolibs.audioservers.ext.Device;
import org.jaudiolibs.audioservers.javasound.JSTimingMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.MidiPlayback;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.ISynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;

public class SynthPiAudioClient implements AudioClient {
	
	private static SynthPiAudioClient client;
	private static AudioServer server; 
	
	public static void start() throws Exception {
		if ("JavaSound".equals(P.AUDIO_SYSTEM_NAME)) {
			P.FINAL_GAIN_FACTOR = 1.1f; // JavaSound: limiter handles peaks, no scaledry boost needed
		}
		log.info("Configuring audio client with {}", P.AUDIO_SYSTEM_NAME);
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

		client = new SynthPiAudioClient();

		// JSAudioServerProvider.findOutputDevice() searches the AudioConfiguration
		// extensions for a Device instance. JSDevice is package-private, so we
		// retrieve it via the provider's own findAll() rather than constructing one.
		Device selectedDevice = null;
		if ("JavaSound".equals(P.AUDIO_SYSTEM_NAME) && P.AUDIO_DEVICE_NAME != null && !P.AUDIO_DEVICE_NAME.isEmpty()) {
			for (Device d : provider.findAll(Device.class)) {
				if (P.AUDIO_DEVICE_NAME.equals(d.getName())) {
					selectedDevice = d;
					break;
				}
			}
			if (selectedDevice == null) {
				log.warn("Audio device '{}' not found, using default", P.AUDIO_DEVICE_NAME);
			} else {
				log.info("Using audio device: {}", selectedDevice.getName());
			}
		}

		Object[] extensions = selectedDevice != null
			? new Object[] { true, new ClientID("SynthPi"), selectedDevice, Connections.OUTPUT, JSTimingMode.Estimated }
			: new Object[] { true, new ClientID("SynthPi"), Connections.OUTPUT, JSTimingMode.Estimated };

		AudioConfiguration config = new AudioConfiguration((float)P.SAMPLE_RATE_HZ,
			0, // input channels
			2, // output channels
			P.SAMPLE_BUFFER_SIZE, // buffer size
			extensions
		);

		server = provider.createServer(config, client);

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
		LFO.init();
		jitWarmup();
		synthengine = new AnalogSynth();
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
		final long t0 = System.nanoTime();
		final float[] snapshot = P.VAL.clone();
		// Randomizer also renames the patch: keep the loaded patch's name
		final String patchName = P.LAST_LOADED_PATCH_NAME;
		final PresetHandler.PatchCategory patchCategory = P.LAST_LOADED_PATCH_CATEGORY;
		try {
			runWarmup();
		} catch (Throwable t) {
			// never let the warm-up keep the synth from starting
			log.warn("JIT warmup aborted", t);
		}
		for (int i = 0; i < snapshot.length; i++) {
			P.setDirectly(i, snapshot[i]);
			P.set(i, snapshot[i]); // target = value: nothing left to interpolate
		}
		P.LAST_LOADED_PATCH_NAME = patchName;
		P.LAST_LOADED_PATCH_CATEGORY = patchCategory;
		log.info("JIT warmup complete in {} ms.", (System.nanoTime() - t0) / 1000000);
	}

	private void runWarmup() {
		final AnalogSynth warm = new AnalogSynth(false);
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

	private static void warmupRounds(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int[] chord) {
		for (int round = 0; round < 12; round++) {
			if (round > 0) {
				Randomizer.randomize(); // round 0: the patch as loaded
			}
			warmupChord(warm, buffers, wL, wR, chord, 120, 30);
		}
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
	}

	private static void noteAll(AnalogSynth warm, int[] chord, int command) {
		for (int note : chord) {
			warm.onMidiNoteMessage(null, command, note, command == ShortMessage.NOTE_ON ? 100 : 0, 0);
		}
	}

	private static void renderBuffers(AnalogSynth warm, List<FloatBuffer> buffers, FloatBuffer wL, FloatBuffer wR, int count) {
		for (int i = 0; i < count; i++) {
			wL.rewind();
			wR.rewind();
			P.interpolate();
			warm.process(buffers, P.SAMPLE_BUFFER_SIZE);
		}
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

	public static volatile float LOAD = 0;
	public static volatile int MISSED_DEADLINES = 0;
	/** Highest output sample magnitude since LoadLog last reset it (1.0 = 0 dBFS). */
	public static volatile float OUT_PEAK = 0;
	/** Output samples beyond ±1.0, i.e. hard-clipped by the 16 bit conversion. */
	public static volatile int CLIPPED_SAMPLES = 0;
	/** Per-channel output peak for the UI level meter (reset by the sender). */
	public static final float[] METER_PEAK = new float[2];
	private static long bufferTimeNS = 0;
	private long lastCallbackNanos = 0;
	
	@Override
	public boolean process(long time, List<FloatBuffer> inputs, List<FloatBuffer> outputs, int nframes) {
		final long nowNanos = System.nanoTime();
		if (lastCallbackNanos > 0 && (nowNanos - lastCallbackNanos) > bufferTimeNS * 3 / 2) {
			MISSED_DEADLINES++;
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
						final float v = Math.abs(out.get(i));
						if (v > peak) peak = v;
						if (v > chPeak) chPeak = v;
						if (v > 1f) clipped++;
					}
					if (c < 2) METER_PEAK[c] = chPeak;
				}
				OUT_PEAK = peak;
				if (clipped > 0) CLIPPED_SAMPLES += clipped;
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
	 * card underruns, and with JSTimingMode.Estimated the loop only refills the
	 * card's buffer once rendering is clearly faster than real time again: until
	 * then the output stays silent (seen on the Pi 3B with 8 voices). So above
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
