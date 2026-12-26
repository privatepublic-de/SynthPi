package de.privatepublic.pi.synth.modules;

import java.lang.invoke.VarHandle;
import java.util.Arrays;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.OscLevels;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.fx.MultiModeFilter;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.EnvADSR.State;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.mod.TuringMachine;
import de.privatepublic.pi.synth.modules.osc.AdditiveOscillator;
import de.privatepublic.pi.synth.modules.osc.BlepOscillator;
import de.privatepublic.pi.synth.modules.osc.ExciterOscillator;
import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.modules.osc.IOscillator;
import de.privatepublic.pi.synth.modules.osc.OscillatorBase;
import de.privatepublic.pi.synth.modules.osc.WaveTableOscillator;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.modules.osc.OffOscillator;
import de.privatepublic.pi.synth.util.FastCalc;

public class AnalogSynthVoice {

	private final EnvADSR envelope;
	private final EnvADSR modEnvelope;
	/**
	 * Per-voice second mod envelope, parallel to {@link #modEnvelope}. Triggers
	 * with the amp envelope; advances per sample inside the chunk loop. Read by
	 * the BlepOscillator (Phase 5) via env2.outValue and the new MOD_ENV2_*
	 * mod-target depths in P. Existing oscillators don't read env2 — adding it
	 * here is inert behavior-wise; it's just kept up to date so it's ready when
	 * Blep mode lands.
	 */
	private final EnvADSR env2 = new EnvADSR(P.ENV_CONF_MOD_ENV2);
	/**
	 * Per-voice LFO, shared by all oscillator modes. Each voice accumulates its
	 * own phase independently of {@link LFO#GLOBAL}, so polyphonic notes diverge
	 * naturally over time. Reset to phase 0 on note-on when
	 * {@link P#MOD_LFO_RESET} is enabled.
	 */
	private final LFO lfo = new LFO(1);
	/** Per-voice LFO 2, as {@link #lfo} (key trig: {@link P#LFO2_RESET}). */
	private final LFO lfo2 = new LFO(2);
	{
		LFO.link(lfo, lfo2);
	}
	/** The synth's Turing machine; with Key the voice takes a step per
	 * note-on and holds it ({@link #turingHeld}). */
	private final TuringMachine turing;
	private float turingHeld = 0f;
	/** {@link #turingHeld} as the matrix reads it, slewed by the Lag: a note
	 * of a sounding voice goes on from where it is, one from rest starts
	 * where the shared output is. */
	private float turingOut = 0f;

	// All oscillator types receive the per-voice LFOs (declared above in source
	// order so it is already initialized when these field initializers run).
	private final WaveTableOscillator osc1_va = new WaveTableOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final WaveTableOscillator osc2_va = new WaveTableOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final AdditiveOscillator osc1_add = new AdditiveOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final AdditiveOscillator osc2_add = new AdditiveOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final ExciterOscillator osc1_pluck = new ExciterOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final ExciterOscillator osc2_pluck = new ExciterOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final BlepOscillator osc1_blep = new BlepOscillator(IOscillator.PRIMARY_OSC, env2, lfo, lfo2);
	private final BlepOscillator osc2_blep = new BlepOscillator(IOscillator.SECONDARY_OSC, env2, lfo, lfo2);
	private final FmOscillator osc1_fm = new FmOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final FmOscillator osc2_fm = new FmOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final GranularOscillator osc1_gran = new GranularOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final GranularOscillator osc2_gran = new GranularOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final WestOscillator osc1_west = new WestOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final WestOscillator osc2_west = new WestOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	private final OffOscillator osc1_off = new OffOscillator(IOscillator.PRIMARY_OSC);
	private final OffOscillator osc2_off = new OffOscillator(IOscillator.SECONDARY_OSC);
	private final ModalOscillator osc1_modal = new ModalOscillator(IOscillator.PRIMARY_OSC, lfo, lfo2);
	private final ModalOscillator osc2_modal = new ModalOscillator(IOscillator.SECONDARY_OSC, lfo, lfo2);
	
	private final MultiModeFilter filter1 = new MultiModeFilter(
			P.FILTER1_FREQ, 
			P.FILTER1_RESONANCE, 
			P.FILTER1_ENV_DEPTH, 
			0, 
			P.FILTER1_TRACK_KEYBOARD, 
			P.FILTER1_ENV_VELOCITY_SENS,
			P.FILTER1_OVERLOAD,
			P.ENV_CONF_FILTER1
		);
	private final MultiModeFilter filter2 = new MultiModeFilter(
			P.FILTER2_FREQ, 
			P.FILTER2_RESONANCE, 
			P.FILTER2_ENV_DEPTH, 
			1, 
			P.FILTER2_TRACK_KEYBOARD, 
			P.FILTER2_ENV_VELOCITY_SENS,
			P.FILTER2_OVERLOAD,
			P.ENV_CONF_FILTER2
		);
	
	private final float[] am_buffer = new float[P.SAMPLE_BUFFER_SIZE];
	private final boolean[] syncBuffer = new boolean[P.SAMPLE_BUFFER_SIZE];
	private final float[] modEnvBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] osc1OutBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] osc2OutBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] osc1MixBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] osc2MixBuf = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] envBuf = new float[P.SAMPLE_BUFFER_SIZE];
	
	private static final float NOISE_SCALE = (2.0f / 0xffffffff) / 4294967296.0f;
	private int noiseX1 = (int) 0x67452301;
	private int noiseX2 = (int) 0xefcdab89;
	
	public long lastTriggered = 0;
	public int lastMidiNote = 0;
	// Per-note modulation sources, valid regardless of oscillator mode.
	private float keyNorm = 0f;
	/** where a legato note takes keyNorm, and its step per frame */
	private float keyNormTo = 0f, keyNormStep = MIN_KEY_STEP;
	private static final float MIN_KEY_STEP = 1e-6f;
	/** a legato note's filter tracking and Key without Glide: short, but no click */
	private static final float MIN_FOLLOW_SECONDS = .003f;
	private float noteVelocity = 0f;
	/** the Pressure source: the channel's or this note's key's, whichever is higher; and the key's part, smoothed in two stages */
	private float pressure = 0f, keyPressure = 0f, keyPressure1 = 0f;
	/** each stage's time. A keyboard may stay silent at first and then start with a jump (CME Xkey: 217 ms
	 * after each note-on, then steps every 16 ms): 5 ms, as the channel's, made that a second attack. */
	private static final float KEY_PRESSURE_SECONDS = .03f;
	static float keyPressureCoef(final int nframes) {
		return 1f - (float) Math.exp(-nframes / (KEY_PRESSURE_SECONDS * P.SAMPLE_RATE_HZ));
	}

	/** Pressure for the next audio buffer, before any voice renders (audio
	 * thread). The key is the one the voice sounds, so it follows a legato
	 * line, and a unison's voices share it. No branch: the warm-up plays no
	 * aftertouch. @return the key's part */
	float pressureStep(final float coef) {
		final float k1 = keyPressure1 + (P.KEY_PRESSURE[lastMidiNote] - keyPressure1) * coef;
		keyPressure1 = (k1 + 1e-12f) - 1e-12f; // ends at 0, not in denormals
		final float k = keyPressure + (keyPressure1 - keyPressure) * coef;
		keyPressure = (k + 1e-12f) - 1e-12f;
		pressure = Math.max(P.CHANNEL_PRESSURE, keyPressure);
		return keyPressure;
	}

	/** The modulation depths (ModMatrix), filled each control chunk on the
	 * audio thread; and the note table, filled at note-on and note-off (on
	 * the MIDI thread too): what is read then (Excite, Amp Env times). */
	private final float[] dep = new float[ModMatrix.SIZE], noteDep = new float[ModMatrix.SIZE];
	/** this chunk's sources as the columns multiply them (ModMatrix.sum), shared with the oscillators */
	private final float[] src = new float[ModMatrix.SRC];
	/** per source code, for each table: what a column is multiplied by, the
	 * via's value 0..1 and inverted (ModMatrix.fill), and the cells written */
	private final float[] scale = new float[ModMatrix.SOURCES], via = new float[ModMatrix.SOURCES],
			viaInv = new float[ModMatrix.SOURCES];
	private final float[] noteScale = new float[ModMatrix.SOURCES], noteVia = new float[ModMatrix.SOURCES],
			noteViaInv = new float[ModMatrix.SOURCES];
	private final int[] touched = new int[3 * ModMatrix.SLOTS], noteTouched = new int[3 * ModMatrix.SLOTS];
	/** The Random source: one value per note, −1..1, drawn at note-on (kept
	 * under legato). Repeatable in offline renders, but not from the Seeds
	 * sequence: that would move every later seed (and older reports). */
	private final java.util.SplittableRandom rng;
	private float random = 0f;
	/** The Drift source: a slow wander of this voice, −1..1, smooth segments
	 * of 2–5 s from one random value to the next, eased (smoothstep). It runs
	 * all the time, the voice playing or not, never restarted at a note. A generator of its own, so Random's draws stay as they were. */
	private final java.util.SplittableRandom driftRng;
	private float drift, driftFrom, driftTo, driftT, driftInc;
	// Unison (P.UNISON): this voice's part in the note, taken at the note-on
	// (AnalogSynth.play) and kept until its next one. Alone (without Unison) its detune is 0 and its gains 1, exactly.
	/** the voice whose note this one plays: the one its key names (AnalogSynth.Key), itself when alone */
	AnalogSynthVoice leader = this;
	/** its place among AnalogSynth's voices */
	final int index;
	/** its detune (−1..1 of the outermost), its place at full Spread (−1 left … 1 right), its level */
	private float uniOffset = 0f, uniPan = 0f, uniLevel = 1f;
	/** 1 in unison, else 0: factors, no branches on the audio thread */
	private float uniF = 0f;
	/** the Random value the note's voices share */
	private float uniRandom = 0f;
	private float uniPhase = 0f;
	/** a note from silence: detune and gains go to their targets at once (1), not over UNI_SECONDS */
	private float uniSnap = 0f;
	/** its detune now, on the pitch rows' scale (1 = P.PITCH_OCTAVES) */
	private float uniPitch = 0f;
	/** its gains on the output pair at this chunk's start and end: AnalogSynth adds the voice with them */
	float gainL0 = 1f, gainR0 = 1f, gainL1 = 1f, gainR1 = 1f;
	private static final float UNI_SECONDS = .02f;
	/** a semitone on the pitch rows' scale: the furthest a detune moves in UNI_SECONDS */
	private static final float UNI_PITCH_SPAN = 1f / 12f / P.PITCH_OCTAVES;
	private static final int PITCH1_CELL = ModMatrix.R_PITCH1 * ModMatrix.W + ModMatrix.C_NEW,
			PITCH2_CELL = ModMatrix.R_PITCH2 * ModMatrix.W + ModMatrix.C_NEW;

	/** Its note is its own: no unison. */
	void solo() {
		leader = this;
		uniOffset = uniPan = uniPhase = uniF = 0f;
		uniLevel = 1f;
	}

	/**
	 * Voice {@code i} of the {@code n} (2 or more) that play one note, {@code
	 * lead}'s. Detunes are spaced closer towards the middle and not quite
	 * evenly, or the voices would beat as one; each pair from the outside in
	 * takes opposite sides, turn about, so neither side is the sharp one. The
	 * level keeps the note's power, and the start phases (quadratic in i) add
	 * up to √n of one voice, not n.
	 */
	void unison(final AnalogSynthVoice lead, final int i, final int n, final float sharedRandom) {
		leader = lead;
		final float u = 2f * i / (n - 1) - 1f;
		uniOffset = u * (.55f + .45f * Math.abs(u)) * (u < 0 ? .97f : 1f);
		uniPan = (Math.min(i, n - 1 - i) & 1) == 0 ? u : -u;
		uniLevel = (float) (1 / Math.sqrt(n));
		final float turns = (float) i * (i + (n & 1)) / (2 * n);
		uniPhase = turns - (int) turns;
		uniF = 1f;
		uniRandom = sharedRandom;
		if (lead != this) {
			lfo.follow(lead.lfo);
			lfo2.follow(lead.lfo2);
			// every voice's noise starts from the same seed: together they would be one loud mono noise
			noiseX1 += 0x9E3779B9 * i;
			noiseX2 ^= 0x7F4A7C15 * i;
		}
	}

	float sharedRandom() {
		return uniRandom;
	}

	/** its note was let go (noteOff) */
	boolean isReleased() {
		return released;
	}

	/** Drift's segments: 0.2–0.5 per second */
	private static final float DRIFT_HZ_LOW = .2f, DRIFT_HZ_HIGH = .5f;

	/** OSC 1 in the given engine. */
	private OscillatorBase osc1(final P.OscillatorMode mode) {
		switch (mode) {
		case ADDITIVE: return osc1_add;
		case EXITER:   return osc1_pluck;
		case BLEP:     return osc1_blep;
		case FM:       return osc1_fm;
		case GRANULAR: return osc1_gran;
		case WEST:     return osc1_west;
		case MODAL:    return osc1_modal;
		case OFF:      return osc1_off;
		case WAVETABLE: default: return osc1_va;
		}
	}

	/** OSC 2 in the given engine. */
	private OscillatorBase osc2(final P.OscillatorMode mode) {
		switch (mode) {
		case ADDITIVE: return osc2_add;
		case EXITER:   return osc2_pluck;
		case BLEP:     return osc2_blep;
		case FM:       return osc2_fm;
		case GRANULAR: return osc2_gran;
		case WEST:     return osc2_west;
		case MODAL:    return osc2_modal;
		case OFF:      return osc2_off;
		case WAVETABLE: default: return osc2_va;
		}
	}

	/** The oscillators that play this voice's note: another one than the
	 * current engine's means the engine changed under it (takeOver). */
	private OscillatorBase playing1 = osc1_blep, playing2 = osc2_blep;
	/** Where this voice's thread keeps its budget of engine take-overs in
	 * AnalogSynth.TAKEOVERS (one per thread and buffer, set by AnalogSynth.process):
	 * a string's burst is a whole note start, sixteen of them in one buffer
	 * would run over its deadline. */
	int takeOverSlot = 0;
	/** 1 when this chunk's process got past the rest test and set its LFOs'
	 * inputs: the global pair then reads this voice's if it is the last one
	 * (AnalogSynth.globalsFromLastVoice; reset there each chunk) */
	int rendered = 0;
	/** what the global pair reads of the last voice rendered */
	LFO voiceLfo() { return lfo; }

	/** A legato note: VA, FM, Granular and West take the new pitch only
	 * (operators, grains and playhead, phases run on), Modal strikes its
	 * ringing body again at the new pitch, the other engines (and one new to
	 * this note) are triggered. */
	private static void legato(final OscillatorBase osc, final OscillatorBase playing, final BlepOscillator va, final FmOscillator fm,
			final GranularOscillator gran, final WestOscillator west, final ModalOscillator modal,
			final float frequency, final float velocity) {
		osc.glideFrom = AnalogSynth.lastTriggeredFrequency; // every engine glides from the note before
		if (osc == va && osc == playing) va.legato(frequency, velocity);
		else if (osc == fm && osc == playing) fm.legato(frequency, velocity);
		else if (osc == gran && osc == playing) gran.legato(frequency, velocity);
		else if (osc == west && osc == playing) west.legato(frequency, velocity);
		else if (osc == modal && osc == playing) modal.legato(frequency, velocity);
		else osc.trigger(frequency, velocity);
	}

	/** The note waiting for the old one's fade: trigger's, or a legato note's
	 * that came during the fade (triggerFreq), from the MIDI thread */
	private volatile float pendingFreq;
	private float pendingVelocity;
	/** A queued note's Glide start and Turing step, taken at its note-on (in
	 * the order notes are played: two voice threads start queued notes in
	 * either order), applied when its voice is free */
	private float pendingGlideFrom;
	private float pendingStep;
	private boolean pendingKey;
	private final Runnable pendingTrigger = new Runnable() {
		@Override
		public void run() {
			final OscillatorBase osc1 = osc1(P.VAL_OSC1_MODE);
			final OscillatorBase osc2 = osc2(P.VAL_OSC2_MODE);
			final float freq = pendingFreq;
			noteVelocity = pendingVelocity;
			// the old note faded out: nothing left of the pressure on its key
			keyPressure = keyPressure1 = 0f;
			pressure = P.CHANNEL_PRESSURE;
			if (pendingKey) { // the voice was sounding: as keyStep(false), the step taken at note-on
				turingHeld = pendingStep;
				if (P.VAL[P.TURING_LAG] <= 0) turingOut = turingHeld;
			}
			keyNorm = keyNormTo = keyNormOf(freq);
			random = (float) (rng.nextDouble() * 2 - 1);
			random += uniF * (uniRandom - random); // one value for the note's unison voices
			fillNoteDepths();
			osc1.glideFrom = osc2.glideFrom = pendingGlideFrom;
			osc1.startPhase = osc2.startPhase = uniPhase;
			osc1.trigger(freq, pendingVelocity);
			osc2.trigger(freq, pendingVelocity);
			playing1 = osc1;
			playing2 = osc2;
			filter1.trigger(freq, pendingVelocity);
			filter2.trigger(freq, pendingVelocity);
			scaleAmpEnv(pendingVelocity);
			envelope.noteOn(pendingVelocity);
			modEnvelope.noteOn(P.IS[P.MOD_ENV1_VEL_SENS] ? pendingVelocity : 1);
			env2.noteOn(P.IS[P.MOD_ENV2_VEL_SENS] ? pendingVelocity : 1);
			if (P.IS[P.MOD_LFO_RESET]) lfo.reset();
			if (P.IS[P.LFO2_RESET]) lfo2.reset();
			// let go while it waited for the old note to fade: the envelopes
			// weren't running yet and ignored the note-off, so the note hung.
			// The fence pairs with noteOff's (another thread): one of the two
			// sees the other's write. The warm-up's settle tours take this too.
			VarHandle.fullFence();
			// a legato note that came in just now: its pitch (no if: the same pitch changes nothing)
			osc1.retune(pendingFreq);
			osc2.retune(pendingFreq);
			followKey(pendingFreq);
			if (released) noteOff();
		}
	};
	
	private RouteFilters filtersAllOff = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter1.processSample(in1, sampleNo);
			filter2.processSample(in2, sampleNo);
			outL[startPos+sampleNo] += (in1 + in2*width)*env;
			outR[startPos+sampleNo] += (in1*width + in2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				final float b = in2[sampleNo];
				filter1.processSample(a, sampleNo);
				filter2.processSample(b, sampleNo);
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (a + b*width)*env;
				outR[startPos+sampleNo] += (a*width + b)*env;
			}
		}
	};
	
	private RouteFilters filtersSerial1On2Off = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter2.processSample(in2, sampleNo);
			final float val = filter1.processSample(in1+in2, sampleNo);
			// serial is mono only
			outL[startPos+sampleNo] += val*env;
			outR[startPos+sampleNo] += val*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float b = in2[sampleNo];
				filter2.processSample(b, sampleNo);
				final float val = filter1.processSample(in1[sampleNo]+b, sampleNo);
				final float scaled = val*envBuf[sampleNo];
				outL[startPos+sampleNo] += scaled;
				outR[startPos+sampleNo] += scaled;
			}
		}
	};
	
	private RouteFilters filtersSerial1On2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			// serial is mono only
			final float val = filter2.processSample(filter1.processSample(in1+in2, sampleNo), sampleNo);
			outL[startPos+sampleNo] += val*env;
			outR[startPos+sampleNo] += val*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float val = filter2.processSample(filter1.processSample(in1[sampleNo]+in2[sampleNo], sampleNo), sampleNo);
				final float scaled = val*envBuf[sampleNo];
				outL[startPos+sampleNo] += scaled;
				outR[startPos+sampleNo] += scaled;
			}
		}
	};
	
	private RouteFilters filtersSerial1Off2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter1.processSample(in1, sampleNo);
			final float val = filter2.processSample(in1+in2, sampleNo);
			// serial is mono only
			outL[startPos+sampleNo] += val*env;
			outR[startPos+sampleNo] += val*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				filter1.processSample(a, sampleNo);
				final float val = filter2.processSample(a+in2[sampleNo], sampleNo);
				final float scaled = val*envBuf[sampleNo];
				outL[startPos+sampleNo] += scaled;
				outR[startPos+sampleNo] += scaled;
			}
		}
	};
	
	private RouteFilters filtersParallel1On2Off = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter2.processSample(in2, sampleNo);
			final float val = in1+in2;
			final float filtered1 = filter1.processSample(val, sampleNo)*filterMixHigh;
			outL[startPos+sampleNo] += (filtered1 + in2*width)*env;
			outR[startPos+sampleNo] += (filtered1*width + in2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixHigh = filterMixHigh;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				final float b = in2[sampleNo];
				filter2.processSample(b, sampleNo);
				final float filtered1 = filter1.processSample(a+b, sampleNo) * mixHigh;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (filtered1 + b*width)*env;
				outR[startPos+sampleNo] += (filtered1*width + b)*env;
			}
		}
	};
	
	private RouteFilters filtersParallel1On2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			final float val = in1+in2;
			final float filtered1 = filter1.processSample(val, sampleNo)*filterMixHigh;
			final float filtered2 = filter2.processSample(val, sampleNo)*filterMixLow;
			outL[startPos+sampleNo] += (filtered1 + filtered2*width)*env;
			outR[startPos+sampleNo] += (filtered1*width + filtered2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixHigh = filterMixHigh;
			final float mixLow = filterMixLow;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float val = in1[sampleNo] + in2[sampleNo];
				final float filtered1 = filter1.processSample(val, sampleNo) * mixHigh;
				final float filtered2 = filter2.processSample(val, sampleNo) * mixLow;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (filtered1 + filtered2*width)*env;
				outR[startPos+sampleNo] += (filtered1*width + filtered2)*env;
			}
		}
	};
	
	private RouteFilters filtersParallel1Off2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter1.processSample(in1, sampleNo);
			final float val = in1+in2;
			final float filtered2 = filter2.processSample(val, sampleNo)*filterMixLow;
			outL[startPos+sampleNo] += (in1 + filtered2*width)*env;
			outR[startPos+sampleNo] += (in1*width + filtered2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixLow = filterMixLow;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				final float b = in2[sampleNo];
				filter1.processSample(a, sampleNo);
				final float filtered2 = filter2.processSample(a+b, sampleNo) * mixLow;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (a + filtered2*width)*env;
				outR[startPos+sampleNo] += (a*width + filtered2)*env;
			}
		}
	};
	
	private RouteFilters filtersPerOsc1On2Off = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter2.processSample(in2, sampleNo);
			final float filtered1 = filter1.processSample(in1, sampleNo)*filterMixHigh;
			outL[startPos+sampleNo] += (filtered1 + in2*width)*env;
			outR[startPos+sampleNo] += (filtered1*width + in2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixHigh = filterMixHigh;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				final float b = in2[sampleNo];
				filter2.processSample(b, sampleNo);
				final float filtered1 = filter1.processSample(a, sampleNo) * mixHigh;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (filtered1 + b*width)*env;
				outR[startPos+sampleNo] += (filtered1*width + b)*env;
			}
		}
	};
	
	private RouteFilters filtersPerOsc1On2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			final float filtered1 = filter1.processSample(in1, sampleNo)*filterMixHigh;
			final float filtered2 = filter2.processSample(in2, sampleNo)*filterMixLow;
			outL[startPos+sampleNo] += (filtered1 + filtered2*width)*env;
			outR[startPos+sampleNo] += (filtered1*width + filtered2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixHigh = filterMixHigh;
			final float mixLow = filterMixLow;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float filtered1 = filter1.processSample(in1[sampleNo], sampleNo) * mixHigh;
				final float filtered2 = filter2.processSample(in2[sampleNo], sampleNo) * mixLow;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (filtered1 + filtered2*width)*env;
				outR[startPos+sampleNo] += (filtered1*width + filtered2)*env;
			}
		}
	};
	
	private RouteFilters filtersPerOsc1Off2On = new RouteFilters(filter1, filter2) {
		@Override
		public void process(final float in1, final float in2, final float env, final float width, final int sampleNo, final int startPos, final float[] outL, final float[] outR) {
			filter1.processSample(in1, sampleNo);
			final float filtered2 = filter2.processSample(in2, sampleNo)*filterMixLow;
			outL[startPos+sampleNo] += (in1 + filtered2*width)*env;
			outR[startPos+sampleNo] += (in1*width + filtered2)*env;
		}
		@Override
		public void processBuffer(final int chunkLen, final float[] in1, final float[] in2, final float[] envBuf, final float width, final int startPos, final float[] outL, final float[] outR) {
			final float mixLow = filterMixLow;
			for (int sampleNo=0; sampleNo<chunkLen; sampleNo++) {
				final float a = in1[sampleNo];
				filter1.processSample(a, sampleNo);
				final float filtered2 = filter2.processSample(in2[sampleNo], sampleNo) * mixLow;
				final float env = envBuf[sampleNo];
				outL[startPos+sampleNo] += (a + filtered2*width)*env;
				outR[startPos+sampleNo] += (a*width + filtered2)*env;
			}
		}
	};
	
	
	/** The note's Turing step: the leader takes it (it is triggered first), its unison voices share it. */
	private float nextStep() {
		if (leader == this) keyedStep = turing.keyStep();
		return leader.keyedStep;
	}
	private float keyedStep = 0f;

	/** Key: the next step for this note, held. Without Lag the voice's value
	 * is on the step at once; with Lag a voice from rest starts where the
	 * shared output is, a sounding one goes on from its own value. */
	private void keyStep(final boolean fromRest) {
		turingHeld = nextStep();
		if (P.VAL[P.TURING_LAG] <= 0) turingOut = turingHeld;
		else if (fromRest) turingOut = turing.output();
	}

	public AnalogSynthVoice(final TuringMachine turing, final int index) {
		this.turing = turing;
		this.index = index;
		rng = de.privatepublic.pi.synth.util.Seeds.repeatable() ? new java.util.SplittableRandom(0x52A9D0L + index)
				: new java.util.SplittableRandom();
		driftRng = de.privatepublic.pi.synth.util.Seeds.repeatable() ? new java.util.SplittableRandom(0xD21F70L + index)
				: new java.util.SplittableRandom();
		driftFrom = (float) (driftRng.nextDouble() * 2 - 1);
		driftTo = (float) (driftRng.nextDouble() * 2 - 1);
		driftT = (float) driftRng.nextDouble();
		driftInc = driftIncrement(driftRng.nextDouble());
		driftStep(0);
		for (int src = ModMatrix.S_LFO1; src <= ModMatrix.S_TURING; src++) {
			scale[src] = 1f; // their read sites multiply by the signal
			noteScale[src] = 1f;
		}
		envelope = new EnvADSR(P.ENV_CONF_AMP);
		modEnvelope = new EnvADSR(P.ENV_CONF_MOD_ENV);
		// OSC 1's cycle starts to the sample's fraction, for OSC 2's sync
		OscillatorBase.shareSyncFrac(new float[P.SAMPLE_BUFFER_SIZE],
				osc1_va, osc2_va, osc1_add, osc2_add, osc1_pluck, osc2_pluck,
				osc1_blep, osc2_blep, osc1_fm, osc2_fm, osc1_gran, osc2_gran, osc1_west, osc2_west,
				osc1_modal, osc2_modal);
		for (final OscillatorBase o : new OscillatorBase[] { osc1_va, osc2_va, osc1_add, osc2_add, osc1_pluck,
				osc2_pluck, osc1_blep, osc2_blep, osc1_fm, osc2_fm, osc1_gran, osc2_gran, osc1_west, osc2_west,
				osc1_modal, osc2_modal }) {
			o.dep = dep;
			o.noteDep = noteDep;
			o.src = src;
		}
	}
	
	/** How much a new note would take away with this voice, the lowest first:
	 * free, fading out (its level), then sounding with its key up (the pedal
	 * holds it, or a strike rings), then with its key down ({@code keyDown});
	 * of those the oldest first, so a bass note held stays under a pedalled run. */
	public double captureWeight(final long timestamp, final boolean keyDown) {
		if (envelope.state==State.REST) {
			return lpgLevel > LPG_END ? lpgLevel : 0; // the gate still rings: as a release
		}
		if (envelope.state==State.RELEASE) {
			return envelope.outValue;
		}
		if (envelope.state==State.QUEUE && keyDown) {
			return Double.MAX_VALUE; // don't use a queued voice, unless its note was let go already
		}
		final double seconds = Math.min((timestamp - lastTriggered) * 1e-9, 9e5);
		return (keyDown ? 3e6 : 1e6) - seconds;
	}
	
	// for the display only (ModView, read by P's timer)
	float env1Value() { return modEnvelope.outValue; }
	float env2Value() { return env2.outValue; }
	/** 0 Amp, 1 and 2 the filters', 3 and 4 Env 1 and 2: EnvADSR.viewPosition */
	float envPosition(final int n) {
		switch (n) {
		case 0: return envelope.viewPosition();
		case 1: return filter1.viewEnvPosition();
		case 2: return filter2.viewEnvPosition();
		case 3: return modEnvelope.viewPosition();
		default: return env2.viewPosition();
		}
	}
	float keyNorm() { return keyNorm; }
	float ampEnvValue() { return envelope.outValue; }
	float randomValue() { return random; }
	float driftValue() { return drift; }
	float gateValue() { return lpgVactrol; }
	float noteVelocity() { return noteVelocity; }
	float pressureValue() { return pressure; }
	float turingValue() { return P.IS[P.TURING_KEY] ? turingOut : P.TURING_GLOBAL; }
	LFO lfo(final int n) { return n == 1 ? lfo : lfo2; }
	MultiModeFilter filter(final int n) { return n == 1 ? filter1 : filter2; }

	/** how loud the voice is now: the amp envelope, or the gate's vactrol while it rings on */
	float envelopeValue() {
		return Math.max(envelope.outValue, lpgLevel);
	}

	/** Oscillator n's Granular oscillator while it plays this voice's note, else null (ModView). */
	public GranularOscillator granular(final int n) {
		final OscillatorBase o = n == 1 ? playing1 : playing2;
		return o == osc1_gran || o == osc2_gran ? (GranularOscillator) o : null;
	}

	/** sounding: the amp envelope runs, or the gate's vactrol still falls after it */
	public boolean isActive() {
		return envelope.state != EnvADSR.State.REST || lpgLevel > LPG_END;
	}
	
	public boolean isIdle() {
		return !isActive();
	}
	
	/** its key is down (a strike rings on after note-off, but isn't held) */
	public boolean isHeld() {
		return !released && (envelope.state==EnvADSR.State.HOLD 
				|| envelope.state==EnvADSR.State.ATTACK 
				|| envelope.state==EnvADSR.State.DECAY 
				|| envelope.state==EnvADSR.State.DECAY_LOOP);
	}
	
	public void trigger(final int midiNote, final float frequency, final float velocity, final long timestamp) {
		lastMidiNote = midiNote;
		lastTriggered = timestamp;
		noteVelocity = velocity;
		shed = false;
		shedF = 0f;
		shedI = 0;
		released = false;
		releasedI = 0;
		keyNorm = keyNormTo = keyNormOf(frequency);
		if (envelope.state==State.REST) {
			// from silence: nothing left of the pressure on the key before
			keyPressure = keyPressure1 = 0f;
			pressure = P.CHANNEL_PRESSURE;
			if (P.IS[P.TURING_KEY]) keyStep(true);
			final OscillatorBase osc1 = osc1(P.VAL_OSC1_MODE);
			final OscillatorBase osc2 = osc2(P.VAL_OSC2_MODE);
			random = (float) (rng.nextDouble() * 2 - 1);
			random += uniF * (uniRandom - random); // one value for the note's unison voices
			fillNoteDepths();
			osc1.glideFrom = osc2.glideFrom = AnalogSynth.lastTriggeredFrequency;
			osc1.startPhase = osc2.startPhase = uniPhase;
			osc1.trigger(frequency, velocity);
			osc2.trigger(frequency, velocity);
			if (uniF > 0) {
				osc1.startAtPhase();
				osc2.startAtPhase();
			}
			uniSnap = 1f;
			playing1 = osc1;
			playing2 = osc2;
			filter1.trigger(frequency, velocity);
			filter2.trigger(frequency, velocity);
			scaleAmpEnv(velocity);
			envelope.noteOn(velocity);
			modEnvelope.noteOn(P.IS[P.MOD_ENV1_VEL_SENS] ? velocity : 1);
			env2.noteOn(P.IS[P.MOD_ENV2_VEL_SENS] ? velocity : 1);
			if (P.IS[P.MOD_LFO_RESET]) lfo.reset();
			if (P.IS[P.LFO2_RESET]) lfo2.reset();
			AnalogSynth.lastTriggeredFrequency = frequency;
		}
		else {
			pendingFreq = frequency;
			pendingVelocity = velocity;
			pendingGlideFrom = AnalogSynth.lastTriggeredFrequency;
			AnalogSynth.lastTriggeredFrequency = frequency;
			pendingKey = P.IS[P.TURING_KEY];
			if (pendingKey) pendingStep = nextStep();
			envelope.queueNoteOn(velocity, pendingTrigger);
		}
	}

	/** The Key source of a pitch: 0 at A4, ±1 over ±4 octaves */
	private static float keyNormOf(final float frequency) {
		final float octaves = (float)(Math.log(frequency / 440.0) / Math.log(2.0)) / 4f;
		return Math.max(-1f, Math.min(1f, octaves));
	}

	/** A legato note takes the filters' key tracking and the Key source along,
	 * over the Glide's time. Velocity stays the first note's, as the envelopes. */
	private void followKey(final float frequency) {
		final float frames = P.SAMPLE_RATE_HZ * Math.max(P.VALX[P.OSC_GLIDE_RATE], MIN_FOLLOW_SECONDS);
		final float to = keyNormOf(frequency);
		keyNormStep = Math.max(Math.abs(to - keyNorm) / frames, MIN_KEY_STEP);
		keyNormTo = to;
		playing1.followKey(keyNorm, to, keyNormStep);
		playing2.followKey(keyNorm, to, keyNormStep);
		filter1.follow(frequency, frames);
		filter2.follow(frequency, frames);
	}

	public void triggerFreq(final int midiNote, final float frequency, final float velocity, final long timestamp) {
		lastMidiNote = midiNote;
		lastTriggered = timestamp;
		if (P.IS[P.TURING_KEY]) keyStep(false); // legato: a new note, a new step
		// the voice may still wait for an older note's fade: then this is the
		// note to start after it (it was the one before, and stayed). Written
		// always, before the oscillators: whichever thread is first, this pitch stays
		pendingVelocity = velocity;
		pendingGlideFrom = AnalogSynth.lastTriggeredFrequency;
		pendingStep = turingHeld;
		pendingFreq = frequency;
		VarHandle.fullFence();
		final OscillatorBase osc1 = osc1(P.VAL_OSC1_MODE);
		final OscillatorBase osc2 = osc2(P.VAL_OSC2_MODE);
		osc1.startPhase = osc2.startPhase = uniPhase;
		legato(osc1, playing1, osc1_blep, osc1_fm, osc1_gran, osc1_west, osc1_modal, frequency, velocity);
		legato(osc2, playing2, osc2_blep, osc2_fm, osc2_gran, osc2_west, osc2_modal, frequency, velocity);
		playing1 = osc1;
		playing2 = osc2;
		followKey(frequency);
		AnalogSynth.lastTriggeredFrequency = frequency;
	}
	
	/** Set by {@link #shed()}, cleared by the next trigger: keeps the overload
	 * guard from picking a voice that is already fading out. */
	boolean shed = false;
	/** {@link #shed} as 0 or 1, for the audio code: a fade-out the warm-up
	 * never sees must not be a branch C2 dropped (a shed threw the compiled
	 * voice away and caused more overload, Pi 4B 2026-12-21) */
	private float shedF = 0f;
	private int shedI = 0;

	/** Overload guard: fade this voice out within a few ms, held or not. */
	void shed() {
		shed = true;
		shedF = 1f;
		shedI = 1;
		envelope.kill();
		modEnvelope.noteOff();
		env2.noteOff();
		filter1.noteOff();
		filter2.noteOff();
	}

	/** This voice's LFO values with their Amount, from its last buffer: what
	 * the Amp Env's Attack / Time columns see at note-on and note-off. */
	private float lfoLast = 0f, lfo2Last = 0f;
	/** Amp Env Attack / Time column at full depth: ±6 octaves (÷64 … ×64). */
	private static final float ENV_TIME_OCTAVES = 6f;

	/** The note table now (note-on, note-off): what is read at those moments. */
	private void fillNoteDepths() {
		sources(noteScale, noteVia, noteViaInv, lfo.bufferedValueAt(0), lfo2.bufferedValueAt(0), modEnvelope.outValue,
				env2.outValue, P.IS[P.TURING_KEY] ? turingHeld : P.TURING_GLOBAL);
		ModMatrix.fillVoice(noteDep, noteTouched, noteScale, noteVia, noteViaInv);
	}

	/** The sources' values for a fill (ModMatrix.fill): the five newer ones
	 * as columns' factors, every one as a via (0..1, the bipolar ones as
	 * (x + 1) / 2, the LFOs as their shapes are named, without their Depth). */
	private void sources(final float[] sc, final float[] v, final float[] vi, final float lfoRaw, final float lfo2Raw,
			final float env1, final float env2v, final float tm) {
		final float amp = envelope.outValue, gate = lpgVactrol, fenv1 = filter1.viewEnv(), fenv2 = filter2.viewEnv();
		sc[ModMatrix.S_AMP_ENV] = amp;
		sc[ModMatrix.S_RANDOM] = random;
		sc[ModMatrix.S_GATE] = gate;
		sc[ModMatrix.S_FILTER_ENV1] = fenv1;
		sc[ModMatrix.S_FILTER_ENV2] = fenv2;
		sc[ModMatrix.S_DRIFT] = drift;
		v[ModMatrix.S_NONE] = 1f;
		v[ModMatrix.S_LFO1] = (1f - lfoRaw) * .5f;
		v[ModMatrix.S_LFO2] = (1f - lfo2Raw) * .5f;
		v[ModMatrix.S_ENV1] = env1;
		v[ModMatrix.S_ENV2] = env2v;
		v[ModMatrix.S_WHEEL] = P.VAL[P.MOD_WHEEL];
		v[ModMatrix.S_PRESS] = pressure;
		v[ModMatrix.S_VEL] = noteVelocity;
		v[ModMatrix.S_KEY] = (keyNorm + 1f) * .5f;
		v[ModMatrix.S_TURING] = (tm + 1f) * .5f;
		v[ModMatrix.S_AMP_ENV] = amp;
		v[ModMatrix.S_RANDOM] = (random + 1f) * .5f;
		v[ModMatrix.S_GATE] = gate;
		v[ModMatrix.S_FILTER_ENV1] = fenv1;
		v[ModMatrix.S_FILTER_ENV2] = fenv2;
		v[ModMatrix.S_DRIFT] = (drift + 1f) * .5f;
		vi[ModMatrix.S_NONE] = 1f;
		for (int src = 1; src < ModMatrix.SOURCES; src++) {
			vi[src] = 1f - v[src];
		}
	}

	/** Drift's segment phase per frame for a rate drawn as 0..1 */
	private static float driftIncrement(final double u) {
		return (float) ((DRIFT_HZ_LOW + (DRIFT_HZ_HIGH - DRIFT_HZ_LOW) * u) / P.SAMPLE_RATE_HZ);
	}

	/** Drift moves on by {@code nframes}. A segment's end is taken without a
	 * branch (it comes every few seconds: a branch the warm-up rarely sees
	 * deoptimises the voice when it is first taken), so the next segment's
	 * value and rate are drawn every chunk and kept only at its end. */
	private void driftStep(final int nframes) {
		final float t = driftT + driftInc * nframes;
		final float end = (float) (int) t; // 1 at a segment's end, else 0 (t stays below 2)
		final float next = (float) (driftRng.nextDouble() * 2 - 1);
		final float nextInc = driftIncrement(driftRng.nextDouble());
		driftFrom += end * (driftTo - driftFrom);
		driftTo += end * (next - driftTo);
		driftInc += end * (nextInc - driftInc);
		final float u = t - end;
		driftT = u;
		drift = driftFrom + (driftTo - driftFrom) * u * u * (3f - 2f * u);
	}

	/** The Amp Env's Attack and Time factors from the matrix, sampled now
	 * (before its note-on or note-off, the note table filled), with this
	 * note's velocity. */
	private void scaleAmpEnv(final float velocity) {
		envelope.strike = P.IS[P.AMP_ENV_STRIKE];
		final float tm = P.IS[P.TURING_KEY] ? turingHeld : P.TURING_GLOBAL;
		envelope.attackScale = timeFactor(ModMatrix.rowSum(noteDep, ModMatrix.R_AMP_ATTACK * ModMatrix.W, lfoLast, lfo2Last,
				modEnvelope.outValue, env2.outValue, pressure, velocity, keyNorm, tm));
		envelope.timeScale = timeFactor(ModMatrix.rowSum(noteDep, ModMatrix.R_AMP_TIME * ModMatrix.W, lfoLast, lfo2Last,
				modEnvelope.outValue, env2.outValue, pressure, velocity, keyNorm, tm));
		// Env 1 and 2 Time: their Decay and Release, as Amp Time
		modEnvelope.timeScale = timeFactor(ModMatrix.rowSum(noteDep, ModMatrix.R_ENV1_TIME * ModMatrix.W, lfoLast, lfo2Last,
				modEnvelope.outValue, env2.outValue, pressure, velocity, keyNorm, tm));
		env2.timeScale = timeFactor(ModMatrix.rowSum(noteDep, ModMatrix.R_ENV2_TIME * ModMatrix.W, lfoLast, lfo2Last,
				modEnvelope.outValue, env2.outValue, pressure, velocity, keyNorm, tm));
	}

	/** 2^(±6 octaves); no shortcut for 0: a branch the warm-up never takes
	 * deoptimises the voice at the first note that takes it */
	private static float timeFactor(final float sum) {
		return (float) Math.pow(2.0, ENV_TIME_OCTAVES * Math.max(-1f, Math.min(1f, sum)));
	}

	public void noteOff() {
		released = true;
		releasedI = 1;
		VarHandle.fullFence(); // before the envelope's state is read: see pendingTrigger
		final boolean strike = envelope.isStriking();
		fillNoteDepths();
		scaleAmpEnv(noteVelocity);
		envelope.strike = strike; // the note's own, not the switch's now
		envelope.noteOff();
		modEnvelope.noteOff();
		env2.noteOff();
		filter1.noteOff();
		filter2.noteOff();
	}
	
	private float noiseLevel = 0;
	/** this chunk's Filter 1·2 gains (P.mixGain of the modulated fader), the gate's Color and Response */
	private float filterMixLow = .7071f, filterMixHigh = .7071f, lpgColor = 0f, lpgResponse = 0f;
	/** the Filter 1·2 position the gains were computed for (NaN: none yet) */
	private float filterMixPos = Float.NaN;
	private float noiseModAmount = 0;
	
	public void process(final float[][] outbuffers, final int startPos, final int nframes) {
		// Drift runs on while the voice rests, so its next note is somewhere else
		driftStep(nframes);
		if (!isActive()) {
			return;
		}
		keyNorm = OscillatorBase.glideStep(keyNorm, keyNormTo, keyNormStep * nframes);
		filter1.glideTrack(nframes);
		filter2.glideTrack(nframes);
		final boolean filter1on = P.IS[P.FILTER1_ON];
		final boolean filter2on = P.IS[P.FILTER2_ON];
		final P.OscillatorMode mode1 = P.BUFFER_OSC1_MODE, mode2 = P.BUFFER_OSC2_MODE;
		final OscillatorBase osc1 = osc1(mode1);
		final OscillatorBase osc2 = osc2(mode2);
		// An oscillator whose engine changed while this note plays: the new one
		// takes the note over, or is silent until this voice's turn (a few ms)
		if ((osc1 != playing1 || osc2 != playing2) && AnalogSynth.TAKEOVERS[takeOverSlot] > 0) {
			AnalogSynth.TAKEOVERS[takeOverSlot]--;
			if (osc1 != playing1) osc1.takeOver(playing1);
			if (osc2 != playing2) osc2.takeOver(playing2);
			playing1 = osc1;
			playing2 = osc2;
		}
		osc1.glideKey(nframes);
		osc2.glideKey(nframes);
		final float on1 = osc1 == playing1 ? 1f : 0f, on2 = osc2 == playing2 ? 1f : 0f;
		// synced envelope loops: on the beat, as the synced LFOs
		envelope.followBeat();
		modEnvelope.followBeat();
		env2.followBeat();
		filter1.followBeat();
		filter2.followBeat();
		// Render per-voice LFOs for this chunk before any bufferedValueAt() reads below.
		lfo.renderBuffer(nframes);
		lfo2.renderBuffer(1); // control rate: the block's one value
		final float env2OutForMix = env2.outValue;
		final float lfoVal0 = lfo.bufferedValueAt(0);
		final float lfo2Val0 = lfo2.bufferedValueAt(0);
		// the Turing machine as this voice sees it (oscillators, filters, LFO rates read it from P)
		turingOut += (turingHeld - turingOut) * TuringMachine.lagCoef;
		final float tm = P.IS[P.TURING_KEY] ? turingOut : P.TURING_GLOBAL;
		lfo.turing = lfo2.turing = tm; // its oscillators and LFO rates read it from its LFOs
		// this chunk's depths from the slots
		sources(scale, via, viaInv, lfoVal0, lfo2Val0, modEnvelope.outValue, env2OutForMix, tm);
		dep[PITCH1_CELL] = dep[PITCH2_CELL] = 0f; // last chunk's detune, where no slot writes
		ModMatrix.fillVoice(dep, touched, scale, via, viaInv);
		// unison: the detune joins both oscillators' pitch (0 for a voice alone)
		final float uniStep = nframes / (UNI_SECONDS * P.SAMPLE_RATE_HZ) + uniSnap * 1e3f;
		final float uniSnapGain = uniSnap;
		uniSnap = 0f;
		uniPitch = OscillatorBase.glideStep(uniPitch,
				uniOffset * P.unisonCents(P.VAL[P.UNISON_DETUNE]) * (1f / 1200f / P.PITCH_OCTAVES), uniStep * UNI_PITCH_SPAN);
		dep[PITCH1_CELL] += uniPitch;
		dep[PITCH2_CELL] += uniPitch;
		final float[] d = dep;
		// Per-voice effective LFO amounts: base knob + additive modulations (each
		// LFO's amount also by both LFOs, from the amounts without those terms),
		// clamped to [0, 1]. Kept on the voice's LFOs (amount1 / amount2): its
		// oscillators read them from there, not from P, since two threads
		// render voices at once.
		final int r1 = ModMatrix.R_LFO1_DEPTH * ModMatrix.W, r2 = ModMatrix.R_LFO2_DEPTH * ModMatrix.W;
		final float amount1 = P.VAL[P.MOD_AMOUNT_BASE]
				+ modEnvelope.outValue * d[r1 + ModMatrix.C_ENV1]
				+ env2OutForMix       * d[r1 + ModMatrix.C_ENV2]
				+ pressure            * d[r1 + ModMatrix.C_PRESS]
				+ P.VAL[P.MOD_WHEEL]  * d[r1 + ModMatrix.C_WHEEL]
				+ keyNorm             * d[r1 + ModMatrix.C_KEY]
				+ noteVelocity        * d[r1 + ModMatrix.C_VEL]
				+ tm                  * d[r1 + ModMatrix.C_TURING]
				+ d[r1 + ModMatrix.C_NEW];
		final float amount2 = P.VAL[P.LFO2_AMOUNT_BASE]
				+ modEnvelope.outValue * d[r2 + ModMatrix.C_ENV1]
				+ env2OutForMix       * d[r2 + ModMatrix.C_ENV2]
				+ pressure            * d[r2 + ModMatrix.C_PRESS]
				+ P.VAL[P.MOD_WHEEL]  * d[r2 + ModMatrix.C_WHEEL]
				+ keyNorm             * d[r2 + ModMatrix.C_KEY]
				+ noteVelocity        * d[r2 + ModMatrix.C_VEL]
				+ tm                  * d[r2 + ModMatrix.C_TURING]
				+ d[r2 + ModMatrix.C_NEW];
		final float amount1Clamped = Math.max(0f, Math.min(1f, amount1));
		final float amount2Clamped = Math.max(0f, Math.min(1f, amount2));
		final float modAmount = Math.max(0f, Math.min(1f,
				amount1 + lfo2Val0 * amount2Clamped * d[r1 + ModMatrix.C_LFO2]
				+ lfoVal0 * amount1Clamped * d[r1 + ModMatrix.C_LFO1]));
		final float mod2Amount = Math.max(0f, Math.min(1f,
				amount2 + lfoVal0 * amount1Clamped * d[r2 + ModMatrix.C_LFO1]
				+ lfo2Val0 * amount2Clamped * d[r2 + ModMatrix.C_LFO2]));
		lfo.amount1 = lfo2.amount1 = modAmount;
		lfo.amount2 = lfo2.amount2 = mod2Amount;
		lfoLast = lfoVal0 * modAmount;
		lfo2Last = lfo2Val0 * mod2Amount;
		// the chunk's sources for the targets read once per chunk (ModMatrix.sum)
		final float[] sv = src;
		sv[ModMatrix.C_LFO1] = lfoLast;
		sv[ModMatrix.C_LFO2] = lfo2Last;
		sv[ModMatrix.C_ENV1] = modEnvelope.outValue;
		sv[ModMatrix.C_ENV2] = env2OutForMix;
		sv[ModMatrix.C_WHEEL] = P.VAL[P.MOD_WHEEL];
		sv[ModMatrix.C_PRESS] = pressure;
		sv[ModMatrix.C_VEL] = noteVelocity;
		sv[ModMatrix.C_KEY] = keyNorm;
		sv[ModMatrix.C_TURING] = tm;
		// Filter 1·2 (the routings' mix), Spread, the gate's Color and Response
		final float fmix = ModMatrix.sum01(P.VAL[P.FILTER_PARALLEL_MIX], d, ModMatrix.R_FILTER_MIX * ModMatrix.W, sv);
		if (fmix != filterMixPos) {
			// two sines: only when the position moves (Math.sin is dear on the Pi)
			filterMixPos = fmix;
			filterMixLow = P.mixGain(fmix);
			filterMixHigh = P.mixGain(1 - fmix);
		}
		lpgColor = ModMatrix.sum01(P.VAL[P.LPG_COLOR], d, ModMatrix.R_COLOR * ModMatrix.W, sv);
		lpgResponse = ModMatrix.sum01(P.VAL[P.LPG_RESPONSE], d, ModMatrix.R_RESPONSE * ModMatrix.W, sv);
		// OSC 1·2: turns the balance of the two levels, both oscillators moving complementarily
		final int rm = ModMatrix.R_MIX * ModMatrix.W;
		final float mixMod = lfoVal0 * modAmount * d[rm + ModMatrix.C_LFO1]
				+ modEnvelope.outValue * d[rm + ModMatrix.C_ENV1]
				+ env2OutForMix * d[rm + ModMatrix.C_ENV2]
				+ pressure * d[rm + ModMatrix.C_PRESS]
				+ keyNorm * d[rm + ModMatrix.C_KEY]
				+ noteVelocity * d[rm + ModMatrix.C_VEL]
				+ P.VAL[P.MOD_WHEEL] * d[rm + ModMatrix.C_WHEEL]
				+ lfo2Val0 * mod2Amount * d[rm + ModMatrix.C_LFO2]
				+ tm * d[rm + ModMatrix.C_TURING]
				+ d[rm + ModMatrix.C_NEW];
		// Level 1 and Level 2, then the crossfade: OscLevels.shifted, inline and
		// without a branch
		final float level1 = ModMatrix.sum01(P.VAL[P.OSC1_LEVEL], d, ModMatrix.R_OSC1_LEVEL * ModMatrix.W, sv);
		final float level2 = ModMatrix.sum01(P.VAL[P.OSC2_LEVEL], d, ModMatrix.R_OSC2_LEVEL * ModMatrix.W, sv);
		final double g1 = OscLevels.TOP * level1 * level1 * level1 * level1;
		final double g2 = OscLevels.TOP * level2 * level2 * level2 * level2;
		final double turn = Math.PI * .5 * Math.max(-OscLevels.SHIFT_MAX, Math.min(OscLevels.SHIFT_MAX, mixMod));
		final double cos = Math.cos(turn), sin = Math.sin(turn);
		final double x1 = Math.max(0, g1 * cos - g2 * sin), x2 = Math.max(0, g1 * sin + g2 * cos);
		final double power = Math.sqrt(g1 * g1 + g2 * g2) / (Math.sqrt(x1 * x1 + x2 * x2) + 1e-20);
		// A string is 12 dB quieter than the other engines' oscillators. Two of
		// them are trimmed at the master (AnalogSynth: the filters' Drive and
		// the Overdrive see them as they always did), one next to another
		// engine here, so the two sit level in the mix and the ring carrier.
		final boolean string1 = mode1 == P.OscillatorMode.EXITER;
		final boolean string2 = mode2 == P.OscillatorMode.EXITER;
		final float carrierTrim = string1 && !string2 ? P.EXCITER_OUTPUT_TRIM : 1f;
		final float osc2Vol = (float) (x2 * power) * (string2 && !string1 ? P.EXCITER_OUTPUT_TRIM : 1f) * on2;
		final float osc1Vol = (float) (x1 * power) * carrierTrim * on1;
		// the VA subs join after the crossfade, at a level of their own
		osc1_blep.subGain = OscLevels.TOP * on1;
		osc2_blep.subGain = OscLevels.TOP * on2;
		noiseLevel = P.VALX[P.OSC_NOISE_LEVEL];
		final int rn = ModMatrix.R_NOISE * ModMatrix.W;
		noiseModAmount = d[rn + ModMatrix.C_ENV1];
		// Hoist extra noise sources (control-rate; LFO is sampled per-sample in the loop)
		final float lfoNoiseAmt = d[rn + ModMatrix.C_LFO1];
		final float lfo2Noise = lfo2Val0 * mod2Amount * d[rn + ModMatrix.C_LFO2]
				+ tm * d[rn + ModMatrix.C_TURING];
		final float env2NoiseAmt = d[rn + ModMatrix.C_ENV2];
		final float pressNoiseAmt = d[rn + ModMatrix.C_PRESS];
		final float keyNoiseBase = keyNorm * d[rn + ModMatrix.C_KEY];
		final float velNoiseBase = noteVelocity * d[rn + ModMatrix.C_VEL];
		final float wheelNoiseBase = P.VAL[P.MOD_WHEEL] * d[rn + ModMatrix.C_WHEEL] + d[rn + ModMatrix.C_NEW];
		final float pressNoiseBase = pressure * pressNoiseAmt;
		RouteFilters filterRoute = filtersAllOff;
		if (filter1on || filter2on) {
			switch(P.VAL_FILTER_ROUTING) {
			case SERIAL:
				if (filter1on && filter2on) {
					filterRoute = filtersSerial1On2On;
				}
				else {
					if (filter1on) {
						filterRoute = filtersSerial1On2Off;
					}
					else {
						filterRoute = filtersSerial1Off2On;
					}
				}
				break;
			case PARALLEL:
				if (filter1on && filter2on) {
					filterRoute = filtersParallel1On2On;
				}
				else {
					if (filter1on) {
						filterRoute = filtersParallel1On2Off;
					}
					else {
						filterRoute = filtersParallel1Off2On;
					}
				}
				break;
			case PEROSC:
				if (filter1on && filter2on) {
					filterRoute = filtersPerOsc1On2On;
				}
				else {
					if (filter1on) {
						filterRoute = filtersPerOsc1On2Off;
					}
					else {
						filterRoute = filtersPerOsc1Off2On;
					}
				}
				break;
			}
		}
		float osc1_val;
		float osc2_val;
		float noise_val;
		final float[] outL = outbuffers[0];
		final float[] outR = outbuffers[1];
		final float width = 1 - ModMatrix.sum01(P.VAL[P.SPREAD], d, ModMatrix.R_SPREAD * ModMatrix.W, sv);
		// unison: Spread places the voices too, at equal power
		final float pan = uniPan * (1f - width);
		gainL0 = gainL1 + uniSnapGain * (uniLevel * (float) Math.sqrt(1f - pan) - gainL1);
		gainR0 = gainR1 + uniSnapGain * (uniLevel * (float) Math.sqrt(1f + pan) - gainR1);
		gainL1 = OscillatorBase.glideStep(gainL0, uniLevel * (float) Math.sqrt(1f - pan), uniStep);
		gainR1 = OscillatorBase.glideStep(gainR0, uniLevel * (float) Math.sqrt(1f + pan), uniStep);
		final int rl = ModMatrix.R_LEVEL * ModMatrix.W;
		final float modVol = d[rl + ModMatrix.C_LFO1];
		final float lfo2Vol = lfo2Val0 * mod2Amount * d[rl + ModMatrix.C_LFO2]
				+ tm * d[rl + ModMatrix.C_TURING];
		final float wheelVol = P.VAL[P.MOD_WHEEL] * d[rl + ModMatrix.C_WHEEL];
		final float env1Vol = d[rl + ModMatrix.C_ENV1];
		final float modEnv1Out = modEnvelope.outValue;
		filter1.updateFreqResponse(d, sv, modEnv1Out, env2OutForMix, keyNorm, noteVelocity, lfoVal0, lfo2Val0, tm, modAmount, mod2Amount);
		filter2.updateFreqResponse(d, sv, modEnv1Out, env2OutForMix, keyNorm, noteVelocity, lfoVal0, lfo2Val0, tm, modAmount, mod2Amount);

		{
			// Pre-render mod envelope and advance env2; snapshot env2 for oscillator use.
			for (int i=0; i<nframes; i++) {
				modEnvBuf[i] = modEnvelope.nextValue();
				env2.nextValue();
			}
			final float env2Snap = env2.outValue;
			// Each oscillator with its own engine; OSC 1 leaves its raw signal and
			// cycle starts for OSC 2 (ring, sync), the same way on every engine.
			// Direct calls per engine, not IOscillator, so the JIT inlines them.
			switch (mode1) {
			case ADDITIVE:
				osc1_add.env2Val = env2Snap;
				osc1_add.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case EXITER:
				osc1_pluck.env2Val = env2Snap;
				osc1_pluck.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case BLEP:
				// reads env2 directly via its injected reference; env2Val unused
				osc1_blep.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case FM:
				osc1_fm.env2Val = env2Snap;
				osc1_fm.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case GRANULAR:
				osc1_gran.env2Val = env2Snap;
				osc1_gran.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case WEST:
				osc1_west.env2Val = env2Snap;
				osc1_west.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case MODAL:
				osc1_modal.env2Val = env2Snap;
				osc1_modal.gateOff = releasedI | shedI;
				osc1_modal.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			case OFF:
				osc1_off.processBuffer1st(nframes, syncBuffer, am_buffer, osc1OutBuf);
				break;
			case WAVETABLE:
			default:
				osc1_va.env2Val = env2Snap;
				osc1_va.processBuffer1st(nframes, osc1Vol, syncBuffer, am_buffer, modEnvBuf, osc1OutBuf);
				break;
			}
			if (carrierTrim != 1f) {
				for (int i=0; i<nframes; i++) am_buffer[i] *= carrierTrim;
			}
			switch (mode2) {
			case ADDITIVE:
				osc2_add.env2Val = env2Snap;
				osc2_add.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case EXITER:
				osc2_pluck.env2Val = env2Snap;
				osc2_pluck.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case BLEP:
				// reads env2 directly via its injected reference; env2Val unused
				osc2_blep.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case FM:
				// OSC 1's signal into its operators: at its own level, not the Exciter's trim
				osc2_fm.env2Val = env2Snap;
				osc2_fm.extGain = 1f / carrierTrim;
				osc2_fm.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case GRANULAR:
				// OSC 1's signal as its sample: at its own level, not the Exciter's trim
				osc2_gran.env2Val = env2Snap;
				osc2_gran.extGain = 1f / carrierTrim;
				osc2_gran.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case WEST:
				// OSC 1's signal as its modulator: at its own level, not the Exciter's trim
				osc2_west.env2Val = env2Snap;
				osc2_west.extGain = 1f / carrierTrim;
				osc2_west.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case OFF:
				osc2_off.processBuffer2nd(nframes, osc2OutBuf);
				break;
			case MODAL:
				// OSC 1's signal as exciter: at its own level, not the Exciter's trim
				osc2_modal.env2Val = env2Snap;
				osc2_modal.gateOff = releasedI | shedI;
				osc2_modal.extGain = 1f / carrierTrim;
				osc2_modal.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			case WAVETABLE:
			default:
				osc2_va.env2Val = env2Snap;
				osc2_va.processBuffer2nd(nframes, osc2Vol, syncBuffer, am_buffer, modEnvBuf, osc2OutBuf);
				break;
			}
			// Pre-mix noise (all sources) and envelope*LFO into working buffers.
			final float env2NoiseTerm = env2Snap * env2NoiseAmt;
			// the level's sources apart from LFO 1, LFO 2, Turing, the wheel and Env 1
			final float levelRest = env2Snap * d[rl + ModMatrix.C_ENV2] + pressure * d[rl + ModMatrix.C_PRESS]
					+ noteVelocity * d[rl + ModMatrix.C_VEL] + keyNorm * d[rl + ModMatrix.C_KEY] + d[rl + ModMatrix.C_NEW];
			for (int i=0; i<nframes; i++) {
				noiseX2 += noiseX1;
				noiseX1 ^= noiseX2;
				final float lfoNoiseTerm = lfo.bufferedValueAt(i) * modAmount * lfoNoiseAmt
						+ lfo2Noise;
				noise_val = Math.max(0f, noiseLevel
						+ modEnvBuf[i]*noiseModAmount
						+ env2NoiseTerm
						+ lfoNoiseTerm
						+ pressNoiseBase
						+ keyNoiseBase
						+ velNoiseBase
						+ wheelNoiseBase) * (noiseX2 * NOISE_SCALE) * .5f;
				osc1MixBuf[i] = osc1OutBuf[i] + noise_val;
				osc2MixBuf[i] = osc2OutBuf[i] + noise_val;
				envBuf[i] = envelope.nextValue() * (1 + lfo.bufferedValueAt(i) * modAmount * modVol
						+ wheelVol
						+ lfo2Vol + modEnvBuf[i] * env1Vol + levelRest);
			}
			if (lpgVactrol(nframes)) {
				// the gate after the filters: the routing into the voice's own
				// pair, through the gate's lowpass into the mix
				Arrays.fill(lpgL, 0, nframes, 0f);
				Arrays.fill(lpgR, 0, nframes, 0f);
				filterRoute.processBuffer(nframes, osc1MixBuf, osc2MixBuf, envBuf, width, 0, lpgL, lpgR);
				// the subs are the VA's (ordinal 0) alone; no ?: in here (it would be a rare branch)
				final float sub1 = P.VALX[P.OSC_SUB_VOLUME] * osc1_blep.subGain * (1 - Math.min(1, mode1.ordinal()));
				final float sub2 = P.VALX[P.OSC2_SUB_VOLUME] * osc2_blep.subGain * (1 - Math.min(1, mode2.ordinal()));
				lpgMakeUp(osc1Vol, osc2Vol, sub1 * sub1 + sub2 * sub2);
				lpgLowpass(nframes, startPos, outL, outR);
			}
			else {
				filterRoute.processBuffer(nframes, osc1MixBuf, osc2MixBuf, envBuf, width, startPos, outL, outR);
			}
			// am_buffer is fully overwritten by OSC1 each buffer, no per-sample reset needed.
		}
		// what its LFOs' rates read (and the global pair's, if this voice is the last)
		lfo.setVoice(d, modEnvelope.outValue, env2.outValue, pressure, keyNorm, noteVelocity);
		lfo2.setVoice(d, modEnvelope.outValue, env2.outValue, pressure, keyNorm, noteVelocity);
		rendered = 1;
		// both rendered above before either advances (cross rate modulation)
		lfo.nextBufferSlice(nframes);
		lfo2.nextBufferSlice(nframes);
	}
	
	
	// The lowpass gate (P.LPG_MODE), the voice's last stage, after the
	// filters: a vactrol follows the amp level (the envelope with its LFO and
	// wheel terms): it rises fast and falls slowly, slower still as it closes,
	// as a vactrol's cell does. Its level opens a two-pole lowpass on the
	// voice's stereo output (20 Hz closed … Color's top open), and in LPG
	// mode it is the voice's gain too, in place of the envelope: the note
	// rings on as the vactrol falls, after the envelope has ended (isActive).
	// LP mode keeps the envelope's gain. VCA: nothing here, the voice as
	// before. The buffer path only (the per-sample fallback plays VCA).
	/** below this the gate counts as closed (−70 dB; a resting envelope still reads 1e-4) */
	private static final float LPG_END = 3e-4f;
	/** the lowpass's cutoff when closed, and its lowest top (Color 0) */
	private static final float LPG_CLOSED_HZ = 20f, LPG_TOP_MIN_HZ = 200f, LPG_TOP_SPAN = 100f;
	/** the vactrol's rise and fall time constants: rise 0.5 … 5 ms, fall 20 … 600 ms by Response */
	private static final float LPG_RISE_S = .0005f, LPG_RISE_SPAN = .0045f, LPG_FALL_S = .02f, LPG_FALL_SPAN = 30f;
	/** the overload guard's fade (shed): the vactrol falls with it */
	private static final float LPG_SHED_S = .003f;
	/** the Amp module's Mode names (P.LPG_MODE at 0, ½, 1) */
	public static final String[] LPG_MODE_NAMES = { "VCA", "LPG", "LP" };

	/** the vactrol's fall time constant (open) at Response r, in seconds */
	public static float lpgFallSeconds(final float r) {
		return LPG_FALL_S * (float) Math.pow(LPG_FALL_SPAN, r);
	}

	/** the lowpass's cutoff fully open at Color c, in Hz */
	public static float lpgTopHz(final float c) {
		return LPG_TOP_MIN_HZ * (float) Math.pow(LPG_TOP_SPAN, c);
	}

	/** the vactrol's level, 0..1 */
	private float lpgVactrol = 0;
	/** the voice's level the gate holds after its envelope (LPG mode: the vactrol; else 0) */
	private float lpgLevel = 0;
	/** how far the gate opens, in octaves above closed */
	private float lpgOctaves = 1f;
	/** the lowpass's states: two one-pole stages per channel */
	private float lpgLa = 0, lpgLb = 0, lpgRa = 0, lpgRb = 0;
	/** the voice's output before the gate's lowpass, and the lowpass's coefficient per sample */
	private final float[] lpgL = new float[P.SAMPLE_BUFFER_SIZE], lpgR = new float[P.SAMPLE_BUFFER_SIZE];
	private final float[] lpgG = new float[P.SAMPLE_BUFFER_SIZE];
	/** the note's key was let go (isHeld: a strike rings on) */
	private boolean released = false;
	/** {@link #released} as 0 / 1: handed to Modal's gate without a branch */
	private int releasedI = 0;

	/** The vactrol over this buffer: it follows the amp level in every Amp
	 * mode (the matrix's Gate source); in LPG and LP the lowpass's
	 * coefficient per sample (lpgG), and in LPG mode its level as the gain
	 * (envBuf). False in VCA mode: no gate in the signal. */
	private boolean lpgVactrol(final int n) {
		final int mode = Math.round(P.VAL[P.LPG_MODE] * 2); // 0 VCA, 1 LPG, 2 LP
		final float sr = P.SAMPLE_RATE_HZ;
		final float resp = lpgResponse;
		final float kRise = 1f - (float) Math.exp(-1.0 / ((LPG_RISE_S + LPG_RISE_SPAN * resp) * sr));
		final float fall = LPG_SHED_S * shedF + lpgFallSeconds(resp) * (1f - shedF);
		final float kFall = 1f - (float) Math.exp(-1.0 / (fall * sr));
		float v = lpgVactrol;
		if (mode == 0) {
			// VCA: the vactrol alone, as a source
			for (int i = 0; i < n; i++) {
				final float e = envBuf[i];
				v += (e - v) * (e > v ? kRise : kFall * (.5f + .5f * v));
			}
			lpgVactrol = v <= 4f && v >= 0 ? v : 0;
			lpgLevel = 0;
			lpgGain = lpgGainTo = 1f;
			return false;
		}
		final float topHz = lpgTopHz(lpgColor);
		final float octaves = lpgOctaves = (float) (Math.log(topHz / LPG_CLOSED_HZ) / Math.log(2));
		final float wPerHz = (float) Math.PI / sr;
		final boolean gain = mode == 1;
		for (int i = 0; i < n; i++) {
			final float e = envBuf[i];
			// rise fast, fall slowly, half as fast again near closed
			v += (e - v) * (e > v ? kRise : kFall * (.5f + .5f * v));
			// cutoff: exponential in the level; tan by its (5,2) Padé, wc < 1.4
			final float wc = Math.min(LPG_CLOSED_HZ * FastCalc.exp2(v * octaves) * wPerHz, 1.4f);
			final float wc2 = wc * wc;
			final float g = wc * (15f - wc2) / (15f - 6f * wc2);
			lpgG[i] = g / (1f + g);
			if (gain) envBuf[i] = v;
		}
		// NaN never stays; LP mode's voice ends with its envelope
		lpgVactrol = v <= 4f && v >= 0 ? v : 0;
		lpgLevel = gain ? lpgVactrol : 0;
		return true;
	}

	/** the make-up gain at the chunk's start and at its end */
	private float lpgGain = 1f, lpgGainTo = 1f;
	/** its way there: a share per chunk of 16 samples, ~1.5 ms */
	private static final float LPG_GAIN_STEP = .2f;
	/** the most it gives: +18 dB (as 1 / gain²) */
	private static final float LPG_GAIN_FLOOR = 1f / 64;
	/** how far above its pitch a sound is taken to lie, for its overtones */
	private static final float LPG_PITCH = 1.6f;
	/** white noise is taken as heard in full at this cutoff */
	private static final float LPG_NOISE_HZ = 10000f;

	/** the share of its power a sound at {@code hz} keeps in the gate's lowpass at {@code cutoff} */
	public static float lpgKept(final float hz, final float cutoff) {
		final float w = hz * LPG_PITCH / cutoff;
		final float p = 1f / (1f + w * w);
		return p * p;
	}

	/** how much of a sound at {@code hz} counts: a pitch routed out of hearing
	 * is not there to be lost, half at 5 kHz */
	private static float lpgHeard(final float hz) {
		final float w = hz * (1f / 5000f), w2 = w * w;
		return 1f / (1f + w2 * w2);
	}

	/** the gain that makes up for a share of the power {@code kept} */
	public static float lpgGainFor(final float kept) {
		return (float) Math.sqrt((1f + LPG_GAIN_FLOOR) / (kept + LPG_GAIN_FLOOR));
	}

	/** What the gate's lowpass takes from the sound at the level the note is
	 * held at (velocity, Sustain) is given back as gain, so LPG and LP are
	 * about as loud as VCA and only darker. Below that level (the note let
	 * go, a strike or a pluck falling, a tremolo's dips) the gain stands
	 * still: the gate closes as it always did. An estimate from the
	 * oscillators' pitches and levels, no follower: there at the first sample. */
	private void lpgMakeUp(final float vol1, final float vol2, final float subs) {
		final float open = Math.max(lpgVactrol, envelope.heldLevel());
		final float cutoff = LPG_CLOSED_HZ * FastCalc.exp2(Math.min(open, 1f) * lpgOctaves);
		final float hz1 = playing1.pitchHz(), own2 = playing2.pitchHz();
		// a synced OSC 2 repeats with OSC 1, whatever its own pitch
		final float sync = Math.min(1f, P.VAL[P.OSC2_SYNC] * 1e6f);
		final float hz2 = own2 + sync * (Math.min(own2, hz1) - own2);
		final float p1 = vol1 * vol1 * lpgHeard(hz1), p2 = vol2 * vol2 * lpgHeard(hz2), noise = noiseLevel * noiseLevel * .25f;
		final float kept = p1 * lpgKept(hz1, cutoff) + p2 * lpgKept(hz2, cutoff)
				+ subs * lpgKept(Math.min(hz1, hz2) * .5f, cutoff)
				+ noise * Math.min(1f, cutoff / LPG_NOISE_HZ) + 1e-12f;
		final float to = lpgGainFor(kept / (p1 + p2 + subs + noise + 1e-12f));
		lpgGain = lpgGainTo;
		final float next = lpgGain + (to - lpgGain) * LPG_GAIN_STEP;
		lpgGainTo = next >= 0 && next <= 16f ? next : 1f; // NaN never stays
	}

	/** The gate's lowpass on the voice's pair (lpgL, lpgR), with its make-up gain, added into the mix. */
	private void lpgLowpass(final int n, final int startPos, final float[] outL, final float[] outR) {
		float la = lpgLa, lb = lpgLb, ra = lpgRa, rb = lpgRb;
		float gain = lpgGain;
		final float step = (lpgGainTo - lpgGain) / n;
		for (int i = 0; i < n; i++) {
			final float G = lpgG[i];
			gain += step;
			// two one-pole stages (zero-delay feedback, trapezoidal) per channel
			float t = (lpgL[i] - la) * G;
			float y = t + la;
			la = y + t;
			t = (y - lb) * G;
			y = t + lb;
			lb = y + t;
			outL[startPos + i] += y * gain;
			t = (lpgR[i] - ra) * G;
			y = t + ra;
			ra = y + t;
			t = (y - rb) * G;
			y = t + rb;
			rb = y + t;
			outR[startPos + i] += y * gain;
		}
		lpgLa = la <= 1e3f && la >= -1e3f ? la : 0;
		lpgLb = lb <= 1e3f && lb >= -1e3f ? lb : 0;
		lpgRa = ra <= 1e3f && ra >= -1e3f ? ra : 0;
		lpgRb = rb <= 1e3f && rb >= -1e3f ? rb : 0;
	}

	@SuppressWarnings("unused")
	private static abstract class RouteFilters {

		private MultiModeFilter filter1;
		private MultiModeFilter filter2;

		public RouteFilters(MultiModeFilter filter1, MultiModeFilter filter2) {
			this.filter1 = filter1;
			this.filter2 = filter2;
		}

		/**
		 * Per-sample variant. {@code sampleNo} is the index within the current chunk
		 * (0..chunkLen-1); {@code startPos} is the chunk's offset into the full audio
		 * buffer, so writes to {@code outL/outR} use {@code startPos+sampleNo}.
		 */
		public abstract void process(float in1, float in2, float env, float width, int sampleNo, int startPos, float[] outL, float[] outR);

		/**
		 * Buffer-rate variant of {@link #process}. Reads pre-mixed oscillator+noise
		 * inputs and a pre-rendered envelope buffer (all indexed 0..chunkLen-1, since
		 * those are per-voice working buffers). Output buffers are full-size; indexing
		 * uses {@code startPos+sampleNo}.
		 */
		public abstract void processBuffer(int chunkLen, float[] in1, float[] in2, float[] envBuf, float width, int startPos, float[] outL, float[] outR);

	}

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(AnalogSynthVoice.class);
}
