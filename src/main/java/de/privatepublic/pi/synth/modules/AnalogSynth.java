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
	private final float[] outputL = outputs[0];
	private final float[] outputR = outputs[1];
	
	private final Chorus chorus = new Chorus(25);
	private final IProcessor distort = new DistortionExp();
	private final IProcessor bassBooster = new BassBooster();
	private final Freeverb reverb = new Freeverb(P.SAMPLE_RATE_HZ, P.SAMPLE_BUFFER_SIZE);
	private final PlateReverb plate = newPlate();
	private boolean plateActive = false;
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
	
	/** for the display only (ModView): the newest held voice, else the newest
	 * still sounding, null in silence */
	AnalogSynthVoice newestVoice() {
		AnalogSynthVoice best = null;
		for (int i = 0; i < P.POLYPHONY; i++) {
			final AnalogSynthVoice v = voices[i];
			if (!v.isActive()) continue;
			if (best == null || (v.isHeld() == best.isHeld() ? v.lastTriggered > best.lastTriggered : v.isHeld())) best = v;
		}
		return best;
	}

	/** All Sound Off: set from any thread, handled at the start of the next {@link #process}. */
	private volatile boolean soundOffRequested = false;
	/** Length of the All Sound Off output fade. 40 ms: voices are killed in 15 ms;
	 * then the chorus (the Flanger's feedback rings on), delay and reverb lines are emptied. */
	private final int soundOffFrames = Math.max(1, (int) (P.SAMPLE_RATE_HZ * 0.04f));
	/** Frames left in the All Sound Off fade (audio thread only). */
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
	private final Clearable[] clearQueue = new Clearable[5];
	private int clearCount = 0, clearLine = 0, clearPos = 0;
	/** Samples zeroed per buffer: ~0.15 ms on the Pi 3B; a delay (2 × 120000)
	 * takes 4 buffers, a reverb 1. */
	private static final int CLEAR_PER_BUFFER = 65536;

	private void queueClear(final Clearable c) {
		for (int i = 0; i < clearCount; i++) {
			if (clearQueue[i] == c) return; // not processed since: it stays empty
		}
		clearQueue[clearCount++] = c;
	}

	private boolean isClearing(final Clearable c) {
		for (int i = 0; i < clearCount; i++) {
			if (clearQueue[i] == c) return true;
		}
		return false;
	}

	private void clearStep() {
		int budget = CLEAR_PER_BUFFER;
		while (budget > 0 && clearCount > 0) {
			final float[][] lines = clearQueue[0].lines();
			if (clearLine >= lines.length) {
				clearQueue[0].afterClear();
				clearCount--;
				for (int i = 0; i < clearCount; i++) clearQueue[i] = clearQueue[i + 1];
				clearQueue[clearCount] = null;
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
		AnalogSynthVoice.takeOversLeft = 1;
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
			for (int v = 0; v < P.POLYPHONY; v++) {
				voices[v].process(outputs, chunkStart, thisChunkLen);
			}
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
		// Room or Plate (P.REVERB_TYPE); only the selected one runs. On a swap
		// the newly selected one is emptied, as the delays are, so a tail it
		// held from before can't come back.
		final boolean wantPlate = P.IS[P.REVERB_TYPE];
		if (wantPlate != plateActive) {
			queueClear(wantPlate ? plate : reverb);
			plateActive = wantPlate;
		}
		final Clearable activeReverb = plateActive ? plate : reverb;
		if (!isClearing(activeReverb)) {
			if (plateActive) plate.process(nframes, outputs);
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
				if (held == null || v.lastTriggered < held.lastTriggered) held = v;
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
			// find free oscillator
			AnalogSynthVoice selectedVoice = null;
			if (isMono) {
				selectedVoice = voices[0];
			}
			else {
				// look if anyone is already playing this note
				for (int i=0;i<P.POLYPHONY;i++) {
					if (voices[i].lastMidiNote==noteNo) {
						selectedVoice = voices[i];
						break;
					}
				}
				if (selectedVoice==null) {
					// now use weighting
					float min = Float.MAX_VALUE;
					selectedVoice = voices[0];
					for (int i=0;i<P.POLYPHONY;++i) {
						float weight = voices[i].captureWeight(timeStamp);
						if (weight<=min) {
							selectedVoice = voices[i];
							min = weight;
						}
					}
				}
			}
			Key pk = Key.pressKey(noteNo, selectedVoice);
			if (isMono) {
				if (Key.pressedKeyCount()>1) {
					selectedVoice.triggerFreq(noteNo, pk.frequency, vel, timeStamp); // legato mode
//					log.debug("TriggeredFreq @", selectedVoice);
				}
				else {
					selectedVoice.trigger(noteNo, pk.frequency, vel, timeStamp);
//					log.debug("Triggered @", selectedVoice);
				}
			}
			else {
				selectedVoice.trigger(noteNo, pk.frequency, vel, timeStamp);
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
				tk.voice.triggerFreq(tk.midiNoteNumber, tk.frequency, 1, timeStamp);
				lastTriggeredFrequency = tk.frequency;
			}
			else {
				if (!P.PEDAL) {
					if (releasedKey!=null && releasedKey.voice!=null) {
						releasedKey.voice.noteOff();
					}
				}
			}
		}
		
	}
	
	@Override
	public void onPedalUp() {
//		log.debug("Killing notes");
		for (int i=0;i<voices.length;++i) {
			if (!Key.keyIsPressed(voices[i])) {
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

		private static final int MAX_KEYS = P.POLYPHONY_MAX + 4;
		private static final Key[] KEY_POOL = new Key[MAX_KEYS];
		private static int keyCount = 0;

		static {
			for (int i = 0; i < MAX_KEYS; i++) {
				KEY_POOL[i] = new Key();
			}
		}

		public static Key pressKey(int midiNo, AnalogSynthVoice voice) {
			final int slot = keyCount < MAX_KEYS ? keyCount++ : MAX_KEYS - 1;
			final Key k = KEY_POOL[slot];
			k.midiNoteNumber = midiNo;
			k.voice = voice;
			k.frequency = P.MIDI_NOTE_FREQUENCY_HZ[midiNo];
			return k;
		}

		public static Key releaseKey(int midiNo) {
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
		}

		public static int pressedKeyCount() {
			return keyCount;
		}

		public static boolean keyIsPressed(AnalogSynthVoice voice) {
			for (int i = 0; i < keyCount; i++) {
				if (KEY_POOL[i].voice == voice) return true;
			}
			return false;
		}

		public static Key lastKey() {
			return keyCount > 0 ? KEY_POOL[keyCount - 1] : null;
		}
	}
	

}
