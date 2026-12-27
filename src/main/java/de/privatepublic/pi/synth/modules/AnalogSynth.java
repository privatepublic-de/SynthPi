package de.privatepublic.pi.synth.modules;

import java.nio.FloatBuffer;
import java.util.List;

import javax.sound.midi.ShortMessage;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IMidiNoteReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.fx.BassBooster;
import de.privatepublic.pi.synth.modules.fx.Chorus;
import de.privatepublic.pi.synth.modules.fx.Clearable;
import de.privatepublic.pi.synth.modules.fx.DelayBase;
import de.privatepublic.pi.synth.modules.fx.DigitalDelay;
import de.privatepublic.pi.synth.modules.fx.DistortionExp;
import de.privatepublic.pi.synth.modules.fx.TapeDelay;
import de.privatepublic.pi.synth.modules.fx.Freeverb;
import de.privatepublic.pi.synth.modules.fx.FrostReverb;
import de.privatepublic.pi.synth.modules.fx.PlateReverb;
import de.privatepublic.pi.synth.modules.fx.IProcessor;
import de.privatepublic.pi.synth.modules.fx.Limiter;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.TuringMachine;
import de.privatepublic.pi.synth.sync.TempoClock;

public class AnalogSynth implements ISynth, IMidiNoteReceiver {

	
	public static float lastTriggeredFrequency = 440;

	private final AnalogSynthVoice[] voices = new AnalogSynthVoice[P.POLYPHONY_MAX];
	/** One Turing machine for all voices. */
	private final TuringMachine turing = new TuringMachine();

	/** Diagnostics: peak magnitude after each stage since the last reset
	 * (headless load log): voices, overdrive, bass booster, chorus, delay,
	 * reverb, output (after volume and limiter). */
	public static final String[] STAGE_NAMES = {"voices", "drive", "bass", "chorus", "delay", "reverb", "out"};
	public static final float[] STAGE_PEAK = new float[STAGE_NAMES.length];

	private static void stagePeak(final int stage, final float[] l, final float[] r, final int n) {
		float p = STAGE_PEAK[stage];
		for (int i = 0; i < n; i++) {
			final float a = Math.abs(l[i]), b = Math.abs(r[i]);
			if (a > p || a != a) p = a; // NaN sticks: shows a broken stage
			if (b > p || b != b) p = b;
		}
		STAGE_PEAK[stage] = p;
	}

	/** Soft clip: linear up to this level, then bends smoothly towards ±1.0. */
	private static final float CLIP_KNEE = 0.9f;
	private static final float CLIP_RANGE = 1f - CLIP_KNEE;
	/** Samples of the last {@link #process} call that were beyond ±1.0 before the
	 * soft clip, i.e. would have hard-clipped at the converter. */
	public static int overFullScale = 0;

	/**
	 * Last stage before the converter, after the limiter. The limiter keeps
	 * the output at full scale; this catches what passes with it off (Settings'
	 * Output Limiter), which the 16 bit conversion would hard-clip, and rounds
	 * the top 1 dB under it. Anything above the knee is rounded off:
	 * y = knee + range·u/(1+u), u = (|x|−knee)/range — slope 1 at the knee,
	 * never reaching 1.0. Below the knee the signal is untouched.
	 */
	private static int softClip(final float[] buf, final int n) {
		int over = 0;
		for (int i = 0; i < n; i++) {
			final float x = buf[i];
			final float a = Math.abs(x);
			if (a > CLIP_KNEE) {
				if (a > 1f) over++;
				final float u = (a - CLIP_KNEE) * (1f / CLIP_RANGE);
				final float y = CLIP_KNEE + CLIP_RANGE * u / (1f + u);
				buf[i] = x < 0 ? -y : y;
			}
		}
		return over;
	}

	private static final float FINAL_GAIN = P.FINAL_GAIN_FACTOR;
		
	private final float[][] outputs = new float[][]{new float[P.SAMPLE_BUFFER_SIZE], new float[P.SAMPLE_BUFFER_SIZE]};

	// ---- Two voice threads (P.VOICE_THREADS, CLI -voicethreads) ------------------
	// Per control chunk the audio thread steps the global sources (LFOs, Turing),
	// hands the odd voices to a worker thread, renders the even ones, waits for
	// the worker, then adds every voice from a lane of its own, in voice order:
	// the sum one thread makes, bit for bit. Voices share nothing they write while they render: what a voice hands
	// its oscillators, filters and LFOs travels on its own LFOs (amount1/2,
	// turing, setVoice), and the global pair reads the last voice's after the
	// chunk (globalsFromLastVoice), as it read the statics that voice left. A
	// note queued behind a fading voice takes its Glide start and Turing step at
	// its note-on (AnalogSynthVoice.trigger), not when a thread starts it. The worker spins
	// WORKER_SPIN_NS after a chunk (the next one follows within microseconds),
	// then parks until the next hand-over wakes it (Pi 4B, Celestial Pluck at
	// buffer 64: 46 % of a buffer on one thread, 28 % on two).

	/** how long the worker spins for the next chunk before it parks */
	private static final long WORKER_SPIN_NS = Long.getLong("synthpi.workerspin", 50_000L);
	/** The one worker thread, made by the first engine on two threads (the
	 * warm-up's) and kept for the live one: a worker stopped after the warm-up
	 * threw its compiled loop away, and the live one started interpreted. */
	private static VoiceWorker sharedWorker;
	private final VoiceWorker worker;
	/** each voice's own output pair: added into outputs in voice order, with its unison gains */
	private final float[][][] lanes;
	/** each thread's budget of engine take-overs per buffer (one each; 16 apart: own cache line) */
	static final int[] TAKEOVERS = new int[32];
	/** chunks handed over / of them found the worker parked (diagnostics, the audio thread's) */
	public long handoffs = 0, wakes = 0;
	/** the voice worker, null on one thread (benchmarks, warm-up checks) */
	public Thread workerThread() { return worker == null ? null : worker.thread; }

	private static synchronized VoiceWorker worker() {
		if (sharedWorker == null) sharedWorker = new VoiceWorker();
		return sharedWorker;
	}

	/** one chunk of all voices: the even ones here, the odd ones on the worker
	 * (a free voice is taken lowest first, so a few notes are shared too), each
	 * into its lane, added in voice order: the sum one thread makes */
	private void chunkOnTwoThreads(final int chunkStart, final int n) {
		final VoiceWorker w = worker;
		final int poly = P.POLYPHONY;
		w.engine = this;
		w.start = chunkStart;
		w.len = n;
		w.to = poly;
		final int s = ++w.handed;
		w.seq = s;
		handoffs++;
		if (w.parked) {
			wakes++;
			java.util.concurrent.locks.LockSupport.unpark(w.thread);
		}
		for (int v = 0; v < poly; v += 2) voices[v].process(lanes[v], chunkStart, n);
		while (w.done != s) Thread.onSpinWait();
		addLanes(poly, chunkStart, n);
	}

	/** The voices' lanes into the output, emptied: each with its gains, 1
	 * (exactly the voice) but in unison, where they are its level and place. */
	private void addLanes(final int poly, final int chunkStart, final int n) {
		final float[] L = outputL, R = outputR;
		final float perFrame = 1f / n;
		for (int v = 0; v < poly; v++) {
			final AnalogSynthVoice vo = voices[v];
			final float[] lL = lanes[v][0], lR = lanes[v][1];
			final float gl = vo.gainL0, gr = vo.gainR0;
			final float dl = (vo.gainL1 - gl) * perFrame, dr = (vo.gainR1 - gr) * perFrame;
			for (int k = 0; k < n; k++) {
				final int i = chunkStart + k;
				L[i] += lL[i] * (gl + dl * k);
				lL[i] = 0f;
				R[i] += lR[i] * (gr + dr * k);
				lR[i] = 0f;
			}
		}
	}

	private static final class VoiceWorker implements Runnable {
		final Thread thread = new Thread(this, "VoiceWorker");
		volatile int seq = 0, done = 0;
		volatile boolean parked = false;
		/** the chunk handed over (written before seq, read after it), by one engine at a time */
		AnalogSynth engine;
		int start, len, to;
		/** the hand-over count (the audio thread's, or the warm-up's before it) */
		int handed = 0;

		VoiceWorker() {
			thread.setDaemon(true);
			thread.setPriority(Thread.MAX_PRIORITY);
			thread.start();
		}

		@Override
		public void run() {
			int seen = 0;
			boolean logged = false;
			while (true) {
				long t0 = System.nanoTime();
				int s;
				while ((s = seq) == seen) {
					if (System.nanoTime() - t0 > WORKER_SPIN_NS) {
						parked = true;
						if (seq == seen) java.util.concurrent.locks.LockSupport.park();
						parked = false;
						t0 = System.nanoTime();
					}
					else Thread.onSpinWait();
				}
				seen = s;
				try {
					final AnalogSynth e = engine;
					for (int v = 1; v < to; v += 2) e.voices[v].process(e.lanes[v], start, len);
				}
				catch (Throwable ex) {
					// the audio thread waits for done: never leave it waiting
					if (!logged) {
						org.slf4j.LoggerFactory.getLogger(AnalogSynth.class).error("Voice worker", ex);
						logged = true;
					}
				}
				done = s;
			}
		}
	}

	/** What the global LFO pair reads (rate modulation by the voice sources):
	 * the last voice rendered in this chunk, copied to the statics the voices
	 * wrote while one thread rendered them all (left as they are when none did). */
	private void globalsFromLastVoice() {
		for (int v = P.POLYPHONY - 1; v >= 0; v--) {
			final AnalogSynthVoice vo = voices[v];
			if (vo.rendered != 0) {
				final LFO l = vo.voiceLfo();
				P.MOD_ENV1_GLOBAL = l.vEnv1;
				P.MOD_ENV2_GLOBAL = l.vEnv2;
				P.KEY_NORM_GLOBAL = l.vKey;
				LFO.rateDepths = l.vDepths;
				LFO.velocityNow = l.vVel;
				P.MOD_AMOUNT_COMBINED = l.amount1;
				P.MOD2_AMOUNT_COMBINED = l.amount2;
				P.TURING_VOICE = l.turing;
				break;
			}
		}
		for (int v = 0; v < P.POLYPHONY; v++) voices[v].rendered = 0;
		setGlobalInputs(LFO.GLOBAL);
		setGlobalInputs(LFO.GLOBAL2);
	}

	private static void setGlobalInputs(final LFO g) {
		g.setVoice(LFO.rateDepths, P.MOD_ENV1_GLOBAL, P.MOD_ENV2_GLOBAL, P.PRESSURE_GLOBAL, P.KEY_NORM_GLOBAL, LFO.velocityNow);
		g.amount1 = P.MOD_AMOUNT_COMBINED;
		g.amount2 = P.MOD2_AMOUNT_COMBINED;
		g.turing = P.TURING_VOICE;
	}

	private final float[] outputL = outputs[0];
	private final float[] outputR = outputs[1];
	
	private final Chorus chorus = new Chorus(25);
	private final IProcessor distort = new DistortionExp();
	private final IProcessor bassBooster = new BassBooster();
	private final Freeverb reverb = new Freeverb(P.SAMPLE_RATE_HZ, P.SAMPLE_BUFFER_SIZE);
	private final PlateReverb plate = newPlate();
	private final FrostReverb frost;
	private P.ReverbType reverbActive = P.ReverbType.ROOM;
	// 1.5 ms lookahead (that much latency), so peaks never reach the soft
	// clip. 1 s release as in MK2: a short release rides low notes' waveforms
	// and sounds distorted; a long one acts like a gentle compressor on peaks.
	private final IProcessor limiter = new Limiter(1.5f, 1000);
	private final TapeDelay tapeDelay = new TapeDelay();
	private final DigitalDelay digitalDelay = new DigitalDelay();
	private DelayBase activeDelay = tapeDelay;
	
	private static PlateReverb newPlate() {
		final PlateReverb p = new PlateReverb(P.SAMPLE_RATE_HZ, P.SAMPLE_BUFFER_SIZE, 1f);
		P.plateObject = p;
		p.updateSettings();
		return p;
	}

	public AnalogSynth() {
		this(true);
	}

	/** @param receiveMidi false for a throw-away instance (JIT warm-up) */
	public AnalogSynth(boolean receiveMidi) {
		this(receiveMidi, receiveMidi ? P.VOICE_THREADS : 1, receiveMidi);
	}

	/**
	 * @param receiveMidi false for a throw-away instance (JIT warm-up, offline tools)
	 * @param voiceThreads 2: half the voices on the worker thread (the live
	 *        engine and its warm-up, one engine at a time)
	 * @param background the Frost's hops on a thread of their own (those two again)
	 */
	public AnalogSynth(boolean receiveMidi, int voiceThreads, boolean background) {
		frost = new FrostReverb(P.SAMPLE_RATE_HZ, P.SAMPLE_BUFFER_SIZE, background);
		worker = voiceThreads > 1 ? worker() : null;
		lanes = new float[P.POLYPHONY_MAX][][];
		for (int i = 0; i < lanes.length; i++) lanes[i] = new float[][] { new float[P.SAMPLE_BUFFER_SIZE], new float[P.SAMPLE_BUFFER_SIZE] };
		for (int i=0;i<P.POLYPHONY_MAX;++i) {
			voices[i] = new AnalogSynthVoice(turing, i);
		}
		TempoClock.reset(); // the sample rate is known now
		// the synth-wide LFOs and the held-key list are static: start them
		// from zero too, or an engine plays on where the last one stopped
		// (offline renders differed with what was rendered before them)
		LFO.GLOBAL.clear();
		LFO.GLOBAL2.clear();
		Key.releaseAll();
		if (receiveMidi) {
			MidiHandler.registerReceiver(this);
			ModView.engine = this;
		}
	}
	
	/** the voice {@link #shownVoice} shows, and the note it was picked for */
	private AnalogSynthVoice shown;
	private long shownNote = 0;

	/** for the display only (ModView, one thread at a time): the last note
	 * played, held or not, until it is silent; then the newest one still held,
	 * until that is silent; else null. Never another note's tail: letting go
	 * of a chord would step the display through its voices. */
	synchronized AnalogSynthVoice shownVoice() {
		AnalogSynthVoice held = null;
		for (int i = 0; i < P.POLYPHONY; i++) {
			final AnalogSynthVoice v = voices[i];
			if (!v.isActive()) continue;
			if (v.lastTriggered > shownNote) {
				shown = v;
				shownNote = v.lastTriggered;
			}
			if (v.isHeld() && (held == null || v.lastTriggered > held.lastTriggered)) held = v;
		}
		if (shown == null || !shown.isActive()) shown = held; // shownNote stays: only a newer note takes over
		return shown;
	}

	/** for the display only (ModView): voice i of {@link P#POLYPHONY_MAX} while it sounds, else null */
	AnalogSynthVoice soundingVoice(final int i) {
		final AnalogSynthVoice v = voices[i];
		return v.isActive() ? v : null;
	}

	/** All Sound Off: set from any thread, handled at the start of the next {@link #process}. */
	private volatile boolean soundOffRequested = false;
	/** Length of the All Sound Off output fade. 40 ms: voices are killed in 15 ms;
	 * then the chorus (the Flanger's feedback rings on), delay and reverb lines are emptied. */
	private final int soundOffFrames = Math.max(1, (int) (P.SAMPLE_RATE_HZ * 0.04f));
	/** Frames left in the All Sound Off fade (audio thread only). */
	/** P.EXPRESSION as played: ramped on the audio thread */
	private float expression = P.EXPRESSION;
	private int soundOffLeft = 0;
	/** Patch switch: the output dips for 2 × this (10 ms out, 10 ms in), and
	 * the delay and reverb lines are emptied at the bottom (silent for the
	 * ~4 buffers that takes), so the old patch's tails don't ring on in the
	 * new one. Voices keep playing. */
	private final int switchFrames = Math.max(1, (int) (P.SAMPLE_RATE_HZ * 0.01f));
	/** Patch switches seen ({@link P#PATCH_SWITCHES}). */
	private int switchesSeen = P.PATCH_SWITCHES;
	/** Frames left in the fade out (> 0), then in (< 0, counting up). */
	private int switchLeft = 0;
	/** Patch switch: silent between the fade out and in while the lines are emptied. */
	private boolean switchHold = false;

	/**
	 * Effects whose lines are being emptied, a slice per buffer (see
	 * {@link Clearable}); an effect in here is not processed. The first is
	 * the one being cleared, at line {@link #clearLine}, sample {@link #clearPos}.
	 */
	// a switch's chorus, delay and reverb, plus the other delay and reverb picked meanwhile
	/** a ring (a queue shifted down had the JIT recompile the engine's buffer
	 * loop at live patch switches: array type checks on mixed Clearables) */
	private final Clearable[] clearQueue = new Clearable[8];
	private int clearHead = 0, clearCount = 0, clearLine = 0, clearPos = 0;
	/** Samples zeroed per buffer: ~0.15 ms on the Pi 3B; a delay (2 × 120000)
	 * takes 4 buffers, a reverb 1. */
	private static final int CLEAR_PER_BUFFER = 65536;

	private void queueClear(final Clearable c) {
		for (int i = 0; i < clearCount; i++) {
			if (clearQueue[(clearHead + i) & 7] == c) return; // not processed since: it stays empty
		}
		clearQueue[(clearHead + clearCount++) & 7] = c;
	}

	private boolean isClearing(final Clearable c) {
		for (int i = 0; i < clearCount; i++) {
			if (clearQueue[(clearHead + i) & 7] == c) return true;
		}
		return false;
	}

	private void clearStep() {
		int budget = CLEAR_PER_BUFFER;
		while (budget > 0 && clearCount > 0) {
			final float[][] lines = clearQueue[clearHead].lines();
			if (clearLine >= lines.length) {
				clearQueue[clearHead].afterClear();
				clearQueue[clearHead] = null;
				clearHead = (clearHead + 1) & 7;
				clearCount--;
				clearLine = clearPos = 0;
				continue;
			}
			final float[] a = lines[clearLine];
			final int n = Math.min(budget, a.length - clearPos);
			java.util.Arrays.fill(a, clearPos, clearPos + n, 0f);
			clearPos += n;
			budget -= n;
			if (clearPos >= a.length) {
				clearLine++;
				clearPos = 0;
			}
		}
	}

	@Override
	public void process(final List<FloatBuffer> outbuffers, final int nframes) {
		if (soundOffRequested) {
			soundOffRequested = false;
			for (final AnalogSynthVoice v : voices) {
				v.shed();
			}
			soundOffLeft = soundOffFrames;
		}
		// one engine take-over per thread and buffer: each voice draws on its thread's budget
		TAKEOVERS[0] = 1;
		TAKEOVERS[16] = 1;
		for (int v = 0; v < P.POLYPHONY_MAX; v++) voices[v].takeOverSlot = worker == null ? 0 : (v & 1) << 4; // odd: the worker's
		P.BUFFER_OSC1_MODE = P.VAL_OSC1_MODE;
		P.BUFFER_OSC2_MODE = P.VAL_OSC2_MODE;
		// Control-rate chunking: slice the audio buffer into fixed CONTROL_BUFFER_SIZE
		// chunks. For each chunk, render LFO.GLOBAL / GLOBAL2 for the chunk's worth of samples,
		// run all voices on that chunk, then advance LFO state. This puts every voice's
		// per-chunk hoisted reads (in their processBuffer1st/2nd) at control rate
		// (~3 kHz at default settings) — a finer modulation grain than the previous
		// per-buffer rate (~375 Hz) — without changing the FX chain, which still runs
		// once per audio buffer on the assembled stereo output.
		clearStep();
		float pressure = P.CHANNEL_PRESSURE;
		final float keyCoef = AnalogSynthVoice.keyPressureCoef(nframes);
		for (int v = 0; v < P.POLYPHONY_MAX; v++) pressure = Math.max(pressure, voices[v].pressureStep(keyCoef));
		P.PRESSURE_GLOBAL = pressure;
		final int chunkLen = P.CONTROL_BUFFER_SIZE;
		TempoClock.beginBuffer(); // MIDI clock: beat position for synced LFOs, loops, delay
		for (int chunkStart = 0; chunkStart < nframes; chunkStart += chunkLen) {
			// Clamp the last chunk if nframes isn't a multiple of CONTROL_BUFFER_SIZE
			// (defaults are: 128 / 16 = 8 even chunks). Without this, a user-set
			// -audiobuffersize that isn't a multiple of 16 would write past nframes.
			final int thisChunkLen = Math.min(chunkLen, nframes - chunkStart);
			LFO.GLOBAL.renderBuffer(thisChunkLen);
			LFO.GLOBAL2.renderBuffer(1); // LFO 2 is control rate: one value per chunk
			turing.process(thisChunkLen);
			if (worker == null) {
				for (int v = 0; v < P.POLYPHONY; v++) {
					voices[v].process(lanes[v], chunkStart, thisChunkLen);
				}
				addLanes(P.POLYPHONY, chunkStart, thisChunkLen);
			}
			else {
				chunkOnTwoThreads(chunkStart, thisChunkLen);
			}
			globalsFromLastVoice();
			// both rendered before either advances (cross rate modulation)
			LFO.GLOBAL.nextBufferSlice(thisChunkLen);
			LFO.GLOBAL2.nextBufferSlice(thisChunkLen);
			TempoClock.advance(thisChunkLen);
		}
		ModMatrix.fillGlobal(); // the FX's modulation, from the global sources
		stagePeak(0, outputL, outputR, nframes);
		distort.process(nframes, outputs);
		stagePeak(1, outputL, outputR, nframes);
		bassBooster.process(nframes, outputs);
		stagePeak(2, outputL, outputR, nframes);
		if (!isClearing(chorus)) chorus.process(nframes, outputs);
		// the expression pedal, squared (as MIDI asks), at most 20 ms for its way:
		// before the delay and the reverb, so their tails ring on. No branch: 1
		// leaves every sample as it is.
		final float exprFrom = expression;
		final float exprStep = nframes / (.02f * P.SAMPLE_RATE_HZ);
		expression = exprFrom + Math.max(-exprStep, Math.min(exprStep, P.EXPRESSION - exprFrom));
		final float exprInc = (expression * expression - exprFrom * exprFrom) / nframes;
		for (int i = 0; i < nframes; i++) {
			final float g = exprFrom * exprFrom + exprInc * i;
			outputL[i] *= g;
			outputR[i] *= g;
		}
		stagePeak(3, outputL, outputR, nframes);
		// Select between tape and digital delay based on P.DELAY_TYPE.
		// On a swap, the newly-selected delay is emptied (a slice per buffer,
		// not processed meanwhile) so stale audio from a prior selection
		// can't leak through. Both instances are preallocated so the switch
		// itself never allocates.
		final DelayBase wantDelay = P.IS[P.DELAY_TYPE] ? digitalDelay : tapeDelay;
		if (activeDelay != wantDelay) {
			queueClear(wantDelay);
			activeDelay = wantDelay;
		}
		if (!isClearing(activeDelay)) activeDelay.process(nframes, outputs);
		stagePeak(4, outputL, outputR, nframes);
		// Room, Frost or Plate (P.REVERB_TYPE); only the selected one runs. On a swap
		// the newly selected one is emptied, as the delays are, so a tail it
		// held from before can't come back.
		final P.ReverbType wantReverb = P.VAL_REVERB_TYPE;
		final Clearable activeReverb = wantReverb == P.ReverbType.PLATE ? plate : wantReverb == P.ReverbType.FROST ? frost : reverb;
		if (wantReverb != reverbActive) {
			queueClear(activeReverb);
			reverbActive = wantReverb;
		}
		if (!isClearing(activeReverb)) {
			if (wantReverb == P.ReverbType.PLATE) plate.process(nframes, outputs);
			else if (wantReverb == P.ReverbType.FROST) frost.process(nframes, outputs);
			else reverb.process(nframes, outputs);
		}
		stagePeak(5, outputL, outputR, nframes);
		// Master volume first, then the limiter: it protects the output at
		// 0 dBFS. (Limiting before the volume squashed the internal mix as soon
		// as it exceeded 1.0 — at typical volume ~7 dB below full scale — and
		// its fast gain riding on bass-heavy patches sounded like distortion.)
		final float vol = ModMatrix.global01(P.VAL[P.VOLUME], ModMatrix.G_OUT_VOLUME); // with its row (Out Volume)
		final float gain = vol * vol * vol * vol * FINAL_GAIN
			* (P.BUFFER_OSC1_MODE == P.OscillatorMode.EXITER && P.BUFFER_OSC2_MODE == P.OscillatorMode.EXITER
				? P.EXCITER_OUTPUT_TRIM : 1f); // one string next to another engine: trimmed in the voice
		for (int i=0;i<nframes;i++) {
			outputL[i] *= gain;
			outputR[i] *= gain;
		}
		if (P.LIMITER_ENABLED) {
			limiter.process(nframes, outputs);
		}
		stagePeak(6, outputL, outputR, nframes);
		overFullScale = softClip(outputL, nframes) + softClip(outputR, nframes);
		if (soundOffLeft > 0) {
			// All Sound Off: fade the whole output to silence, then drop the
			// delay and reverb tails while nothing is audible.
			for (int i = 0; i < nframes; i++) {
				final float g = (float) soundOffLeft / soundOffFrames;
				outputL[i] *= g;
				outputR[i] *= g;
				if (soundOffLeft > 0) soundOffLeft--;
			}
			if (soundOffLeft == 0) {
				// the other reverb and delay are emptied when picked
				queueClear(chorus);
				queueClear(activeDelay);
				queueClear(activeReverb);
			}
		}
		if (switchesSeen != P.PATCH_SWITCHES) {
			switchesSeen = P.PATCH_SWITCHES;
			if (switchLeft <= 0 && !switchHold) { // in the hold: silent already, the lines are being emptied
				// from the current gain when a fade in was still running
				switchLeft = switchLeft < 0 ? Math.max(1, switchFrames + switchLeft) : switchFrames;
			}
		}
		if (switchLeft > 0) {
			// fade out, silent to the end of the buffer, then empty the lines
			for (int i = 0; i < nframes; i++) {
				final float g = (float) switchLeft / switchFrames;
				outputL[i] *= g;
				outputR[i] *= g;
				if (switchLeft > 0) switchLeft--;
			}
			if (switchLeft == 0) {
				// the other reverb and delay are emptied when picked
				queueClear(chorus);
				queueClear(activeDelay);
				queueClear(activeReverb);
				switchHold = true;
			}
		}
		else if (switchHold) {
			if (clearCount > 0) {
				java.util.Arrays.fill(outputL, 0, nframes, 0f);
				java.util.Arrays.fill(outputR, 0, nframes, 0f);
			}
			else {
				switchHold = false;
				switchLeft = -switchFrames;
			}
		}
		if (switchLeft < 0) {
			for (int i = 0; i < nframes; i++) {
				final float g = 1f - (float) -switchLeft / switchFrames;
				outputL[i] *= g;
				outputR[i] *= g;
				if (switchLeft < 0) switchLeft++;
			}
		}
		final FloatBuffer outL = outbuffers.get(0);
		final FloatBuffer outR = outbuffers.get(1);
		for (int i=0;i<nframes;i++) {
			outL.put(outputL[i]);
			outR.put(outputR[i]);
			// clear while copying
			outputL[i] = outputR[i] = 0;
		}
	}

	/**
	 * Picks the voice to give up under CPU overload: the quietest one already
	 * in its release, else the longest-held note. Voices fading out from an
	 * earlier shed are skipped. Allocation-free (audio thread).
	 */
	@Override
	public boolean shedVoice() {
		AnalogSynthVoice released = null, held = null;
		for (int i = 0; i < P.POLYPHONY; i++) {
			final AnalogSynthVoice v = voices[i];
			if (v.shed || v.isIdle()) {
				continue;
			}
			if (v.isHeld()) {
				// unison: the voices beside a note's leader first, so notes get thinner before one goes
				final boolean beside = v.leader != v;
				if (held == null || (beside == (held.leader != held) ? v.lastTriggered < held.lastTriggered : beside)) held = v;
			}
			else if (released == null || v.envelopeValue() < released.envelopeValue()) {
				released = v;
			}
		}
		final AnalogSynthVoice victim = released != null ? released : held;
		if (victim == null) {
			return false;
		}
		victim.shed();
		return true;
	}

	@Override
	public void onMidiNoteMessage(ShortMessage msg, int command, int noteNo, int midiVelocity, long timeStampMidi) {
		final boolean isMono = P.IS[P.OSC_MONO];
		final long timeStamp = System.nanoTime();
		if (command==ShortMessage.NOTE_ON) {
			float vel = midiVelocity/127f;
			if (P.VAL[P.MIDI_VELOCITY_CURVE]<.3334) {
				// linear
			} else if (P.VAL[P.MIDI_VELOCITY_CURVE]<.6667) {
				// soft
				vel = (float) (vel==0?vel:Math.pow(vel, 1/4f));
			} else {
				// hard
				vel = vel*vel*vel*vel;
			}
			final int unison = Math.min(P.unisonVoices(P.VAL[P.UNISON]), P.POLYPHONY);
			// find free oscillator
			AnalogSynthVoice selectedVoice = null;
			if (isMono) {
				selectedVoice = voices[0];
			}
			else {
				// Unison shares the voices out: groups of n, a note takes one (n = 1: every voice alone)
				final int groups = P.POLYPHONY / unison;
				// look if anyone is already playing this note
				for (int g=0;g<groups;g++) {
					if (voices[g*unison].lastMidiNote==noteNo) {
						selectedVoice = voices[g*unison];
						break;
					}
				}
				if (selectedVoice==null) {
					// now use weighting: a group counts as much as the voice in it that is missed most
					double min = Double.MAX_VALUE;
					selectedVoice = voices[0];
					for (int g=0;g<groups;++g) {
						double weight = 0;
						for (int i=g*unison;i<(g+1)*unison;i++) {
							weight = Math.max(weight, voices[i].captureWeight(timeStamp, Key.isHeld(voices[i])));
						}
						if (weight<=min) {
							selectedVoice = voices[g*unison];
							min = weight;
						}
					}
				}
			}
			Key pk = Key.pressKey(noteNo, selectedVoice, vel);
			if (isMono) {
				play(selectedVoice, unison, noteNo, pk.frequency, vel, timeStamp, Key.pressedKeyCount()>1);
			}
			else {
				play(selectedVoice, unison, noteNo, pk.frequency, vel, timeStamp, false);
//				log.debug("Triggered @", selectedVoice);
			}
			if (P.IS[P.MOD_LFO_RESET]) {
				LFO.GLOBAL.reset();
			}
			if (P.IS[P.LFO2_RESET]) {
				LFO.GLOBAL2.reset();
			}
//			lastTriggeredFrequency = pk.frequency;
		}
		else if (command==ShortMessage.NOTE_OFF) {
			//			log.debug("Note off @", AU.MIDI_NOTE_NAME[data1]);
			Key releasedKey = Key.releaseKey(noteNo);
			if (isMono && Key.pressedKeyCount()>0) {
				Key tk = Key.lastKey();
				tk.voice = tk.voice.leader; // its own voice may play along in another note's unison
				// back to a key still held, at the velocity it was played with; not when the note that sounds is that
				// key's already (an older key let go), which struck it again
				if (tk.midiNoteNumber != tk.voice.lastMidiNote) {
					play(tk.voice, tk.voice == voices[0] ? Math.min(P.unisonVoices(P.VAL[P.UNISON]), P.POLYPHONY) : 1, tk.midiNoteNumber, tk.frequency, tk.velocity, timeStamp, true);
					lastTriggeredFrequency = tk.frequency;
				}
				// a chord held while Mono came on (its switch, a mono patch): each key's voice ends with its key
				if (!P.PEDAL && releasedKey != null && !Key.isHeld(releasedKey.voice)) {
					releasedKey.voice.noteOff();
				}
			}
			else {
				if (!P.PEDAL) {
					if (releasedKey!=null && releasedKey.voice!=null) {
						releasedKey.voice.noteOff();
					}
				}
			}
			if (!P.PEDAL) releaseUnison();
		}
		
	}

	/** the value a unison note's voices share as Random */
	private final java.util.SplittableRandom unisonRandom = de.privatepublic.pi.synth.util.Seeds.repeatable()
			? new java.util.SplittableRandom(0x3C91E5L) : new java.util.SplittableRandom();

	/**
	 * A note on {@code lead}, struck or {@code legato} (Mono), and with Unison
	 * on the voices after it, {@code n} in all: in Mono the first ones, in
	 * poly one of the groups the voices are shared out in. All of them glide from the note
	 * before, on one Turing step; one that rests (Unison was raised, or the
	 * overload guard took it) joins a legato note with its own attack.
	 */
	private void play(final AnalogSynthVoice lead, final int n, final int note, final float frequency, final float velocity,
			final long timestamp, final boolean legato) {
		final float from = lastTriggeredFrequency;
		if (n > 1) lead.unison(lead, 0, n, (float) (unisonRandom.nextDouble() * 2 - 1));
		else lead.solo();
		final boolean sounding = lead.isActive() && !lead.isReleased() && !lead.shed;
		if (legato) lead.triggerFreq(note, frequency, velocity, timestamp);
		else lead.trigger(note, frequency, velocity, timestamp);
		for (int i = 1; i < n; i++) {
			final AnalogSynthVoice v = voices[lead.index + i];
			v.unison(lead, i, n, lead.sharedRandom());
			lastTriggeredFrequency = from;
			if (!legato || sounding && (v.isIdle() || v.isReleased() || v.shed)) v.trigger(note, frequency, velocity, timestamp);
			else v.triggerFreq(note, frequency, velocity, timestamp);
		}
		// voices of the note before that this one has no part for
		for (final AnalogSynthVoice v : voices) {
			if (v.leader == lead && (v.index < lead.index || v.index >= lead.index + n) && !v.isReleased()) v.noteOff();
		}
	}

	/** Ends the unison voices whose note no key holds any more, whatever Mono,
	 * Unison and Polyphony have become since it was played. */
	private void releaseUnison() {
		for (final AnalogSynthVoice v : voices) {
			if (v.leader != v && !v.isReleased() && !Key.isHeld(v)) v.noteOff();
		}
	}
	
	/** Only a key that is down has pressure: a message after its note-off
	 * would stay with the note (and its next voice). */
	@Override
	public void onKeyPressure(int note, float pressure) {
		if (Key.isDown(note)) P.KEY_PRESSURE[note] = pressure;
	}

	@Override
	public void onPedalUp() {
//		log.debug("Killing notes");
		for (int i=0;i<voices.length;++i) {
			if (!Key.isHeld(voices[i])) {
				voices[i].noteOff();
			}
		}
	}
	
	@Override
	public void onPedalDown() {
	}

	/**
	 * Forgets every held key (also stale ones left by duplicate note-ons) and
	 * releases all voices; with {@code soundOff} they are cut within a few ms
	 * and the effect tails cleared instead (on the audio thread).
	 */
	@Override
	public void onAllNotesOff(boolean soundOff) {
		Key.releaseAll();
		if (soundOff) {
			soundOffRequested = true;
		}
		else {
			for (final AnalogSynthVoice v : voices) {
				v.noteOff();
			}
		}
	}

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(AnalogSynth.class);


	private static class Key {

		public int midiNoteNumber;
		public float frequency;
		public AnalogSynthVoice voice;
		/** 0..1, after the velocity curve */
		public float velocity;

		/** every note there is: a key pushed out of a full list never ended its note */
		private static final int MAX_KEYS = 128;
		private static final Key[] KEY_POOL = new Key[MAX_KEYS];
		private static int keyCount = 0;

		static {
			for (int i = 0; i < MAX_KEYS; i++) {
				KEY_POOL[i] = new Key();
			}
		}

		public static Key pressKey(int midiNo, AnalogSynthVoice voice, float velocity) {
			P.KEY_PRESSURE[midiNo] = 0f;
			final int slot = keyCount < MAX_KEYS ? keyCount++ : MAX_KEYS - 1;
			final Key k = KEY_POOL[slot];
			k.midiNoteNumber = midiNo;
			k.voice = voice;
			k.velocity = velocity;
			k.frequency = P.MIDI_NOTE_FREQUENCY_HZ[midiNo];
			return k;
		}

		public static Key releaseKey(int midiNo) {
			P.KEY_PRESSURE[midiNo] = 0f;
			Key removek = null;
			int removeIdx = -1;
			for (int i = 0; i < keyCount; i++) {
				final Key k = KEY_POOL[i];
				if (k.midiNoteNumber == midiNo && k.voice.lastMidiNote == midiNo) {
					removek = k;
					removeIdx = i;
				}
			}
			if (removeIdx >= 0) {
				final Key freed = KEY_POOL[removeIdx];
				System.arraycopy(KEY_POOL, removeIdx + 1, KEY_POOL, removeIdx, keyCount - 1 - removeIdx);
				keyCount--;
				KEY_POOL[keyCount] = freed;
			}
			for (int i = 0; i < keyCount; i++) {
				if (KEY_POOL[i].midiNoteNumber == midiNo) {
					final Key freed = KEY_POOL[i];
					System.arraycopy(KEY_POOL, i + 1, KEY_POOL, i, keyCount - 1 - i);
					keyCount--;
					KEY_POOL[keyCount] = freed;
					break;
				}
			}
			return removek;
		}

		public static void releaseAll() {
			keyCount = 0;
			java.util.Arrays.fill(P.KEY_PRESSURE, 0f);
		}

		public static boolean isDown(int midiNo) {
			for (int i = 0; i < keyCount; i++) {
				if (KEY_POOL[i].midiNoteNumber == midiNo) return true;
			}
			return false;
		}

		public static int pressedKeyCount() {
			return keyCount;
		}

		/** The key of the note {@code voice} plays (or its unison's leader) is down (a key whose voice was
		 * taken for another note doesn't hold that one: it hung for good). */
		public static boolean isHeld(AnalogSynthVoice voice) {
			for (int i = 0; i < keyCount; i++) {
				if (KEY_POOL[i].voice == voice.leader && KEY_POOL[i].midiNoteNumber == voice.lastMidiNote) return true;
			}
			return false;
		}

		public static Key lastKey() {
			return keyCount > 0 ? KEY_POOL[keyCount - 1] : null;
		}
	}
	

}
