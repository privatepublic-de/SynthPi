package de.privatepublic.pi.synth.modules.mod;

import java.util.Random;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.sync.NoteValues;
import de.privatepublic.pi.synth.sync.TempoClock;
import de.privatepublic.pi.synth.util.FastCalc;


public class LFO {

	private static final Logger log = LoggerFactory.getLogger(LFO.class); 

	public final static int WAVE_COUNT = 6;
	public final static int WAVE_COUNT_CALC = WAVE_COUNT-1;
	public final static String[] WAVE_NAMES = new String[] { "Sine", "Tri", "Down", "Up", "Square", "S&H" }; // as layout.js names them
	/** Index of the sample & hold wave in {@link #TABLES}. */
	private final static int WAVE_SH = 5;
	public static int WAVE_LENGHT = (int)P.SAMPLE_RATE_HZ;
	public final static float LOW_FREQ = 0.03f;
	public final static float HI_FREQ = 500;
	public final static float FREQ_RANGE = HI_FREQ-LOW_FREQ;
	private final static float[][] TABLES = new float[WAVE_COUNT][];
	
	public static void init() {
		if (TABLES[0]==null) {
			WAVE_LENGHT = (int)P.SAMPLE_RATE_HZ;
			float x, val, inc, val2;
			// sine
			TABLES[0] = new float[WAVE_LENGHT];
			float increment = (1 / P.SAMPLE_RATE_HZ);
			for (int i=0;i<WAVE_LENGHT;++i) {
				x = i/(float)WAVE_LENGHT;
				TABLES[0][i] = (float) Math.cos((2 * Math.PI)*x);
				x += increment;
			}

			// triangle
			TABLES[1] = new float[WAVE_LENGHT];
			for (int i=0;i<WAVE_LENGHT;++i) {
				x = i/(float)WAVE_LENGHT;
				val = (float) (2.0 * (x - Math.floor(x + 0.5)));
				if (val>= 0.0) 
					val = (float) (1.0 - (2.0 * val));
				else 
					val = (float) (1.0 + (2.0 * val));
				TABLES[1][i] = val;
			}

			// ramp up/down
			TABLES[2] = new float[WAVE_LENGHT];
			TABLES[3] = new float[WAVE_LENGHT];
			inc = 2*1f/WAVE_LENGHT;
			val = -1;
			val2 = 1;
			for (int i=0;i<WAVE_LENGHT;++i) {
				TABLES[2][i] = val;
				TABLES[3][i] = val2;
				val += inc;
				val2 -= inc;
			}

			// square
			TABLES[4] = new float[WAVE_LENGHT];
			for (int i=0;i<WAVE_LENGHT;++i) {
				val = i<WAVE_LENGHT/2?0:1;
				TABLES[4][i] = val;
			}

			// sample & hold
			TABLES[WAVE_SH] = new float[WAVE_LENGHT];
			Random rand = new Random(1234567);
			float a = 0.075f;
			float b = 1-a;
			float z = 0;
			for (int i=0;i<WAVE_LENGHT;++i) {
				z = (2*rand.nextFloat()-1) * b + (z * a); // simple lowpass
				TABLES[WAVE_SH][i] = z;
			}

			log.debug("Created LFO waves with {} samples", (int)P.SAMPLE_RATE_HZ);
		}
	}
	
	/** Table position. A double: S&H steps one entry per cycle, so at slow
	 * rates it advances by ~0.001 per chunk, which a float near index 16384
	 * rounds away (the S&H froze below ~2.7 Hz). */
	private double indexOffset = 0;
	private float tableIndexIncrement = 0;
	/** plain LFO only (chorus): its rate × this (Chorus Rate) */
	public float rateScale = 1f;
	private float[] currentWave = TABLES[0];
	private final int paraIndexLfoType;
	private final int paraIndexLfoRate;
	/** 1 = LFO 1, 2 = LFO 2 (matrix rate modulation, cross-modulation with
	 * {@link #other}); 0 = no rate modulation (chorus). */
	private final int slot;
	/** its Rate row in a voice's modulation table (× W), and the columns of its own and the other LFO */
	private final int rateRow, colSelf, colOther;
	/** The last rendered voice's modulation table and velocity (with
	 * P.MOD_ENV1_GLOBAL, KEY_NORM_GLOBAL and the others), which the global
	 * pair's rate reads: AnalogSynth copies them after each chunk's voices. */
	public static float[] rateDepths = new float[ModMatrix.SIZE];
	public static float velocityNow = 0f;
	// What the rate reads of its voice, per LFO (two voice threads render at
	// once, so not through statics): a voice sets its own pair's each chunk
	// before advancing them; the global pair gets what the last voice left
	// (AnalogSynth.globalsFromLastVoice), as it read the statics before.
	/** the voice's modulation table, envelopes, pressure, key and velocity (the rate's sources) */
	public float[] vDepths = new float[ModMatrix.SIZE];
	public float vEnv1, vEnv2, vPress, vKey, vVel;
	/** the voice's effective LFO 1 / LFO 2 amounts and its Turing value (its
	 * oscillators read them from their LFO 1, the rate code from either) */
	public float amount1 = 1f, amount2 = 0f, turing = 0f;
	public void setVoice(final float[] d, final float env1, final float env2, final float press, final float key, final float vel) {
		vDepths = d; vEnv1 = env1; vEnv2 = env2; vPress = press; vKey = key; vVel = vel;
	}	/** MIDI clock sync and key trig (Retrig) switches, -1 = none (chorus). */
	private final int paraIndexSync, paraIndexReset;
	/** Beat position of phase 0 while synced: 0 (the bar, shared by all voices)
	 * or the note-on with Retrig. Audio thread only. */
	private double syncOrigin = 0;
	/** {@link #reset} was called (note-on, any thread): synced, the audio
	 * thread moves {@link #syncOrigin} to the current beat. */
	private volatile boolean resetPending = false;
	/** {@link TempoClock#jumped} when {@link #syncOrigin} was last placed. */
	private double jumpedSeen = 0;
	/** The other LFO of the pair (LFO 1 ↔ LFO 2), for cross rate modulation. */
	private LFO other = this;
	/**
	 * Pre-rendered LFO values for the current audio buffer. Populated by
	 * {@link #renderBuffer(int)} at the start of each {@link de.privatepublic.pi.synth.modules.AnalogSynth#process}
	 * and read via {@link #bufferedValueAt(int)}. Lazy-grows on size changes; only
	 * the audio thread reads/writes it.
	 */
	// Large enough for any audio buffer from the start: a note-on before the
	// first rendered block (e.g. the JIT warm-up with an Exciter patch) read
	// index 0 of an empty array and killed the audio server.
	private float[] bufferValues = new float[4096];

	/** Synth-wide LFO 1 and 2 (delay time, exciter's excite at note start);
	 * voices run their own pair. */
	public static final LFO GLOBAL = new LFO(1);
	public static final LFO GLOBAL2 = new LFO(2);
	static {
		link(GLOBAL, GLOBAL2);
	}

	/** Pairs LFO 1 and LFO 2 for cross rate modulation. Render both before
	 * advancing either ({@link #nextBufferSlice} reads the other's block). */
	public static void link(final LFO lfo1, final LFO lfo2) {
		lfo1.other = lfo2;
		lfo2.other = lfo1;
	}

	/**
	 * Renders {@code nframes} of LFO output into {@link #bufferValues} using the
	 * current state. Call once at the start of an audio buffer; voices then read
	 * via {@link #bufferedValueAt(int)} instead of recomputing per call.
	 */
	public void renderBuffer(final int nframes) {
		if (paraIndexSync >= 0 && P.IS[paraIndexSync]) {
			locateSynced();
		}
		float[] buf = bufferValues;
		if (buf.length < nframes) {
			buf = new float[nframes];
			bufferValues = buf;
		}
		final float[] wave = currentWave;
		final double baseOffset = indexOffset;
		final float inc = tableIndexIncrement;
		final int waveLen = WAVE_LENGHT;
		for (int i=0; i<nframes; i++) {
			buf[i] = wave[(int)(baseOffset + inc*i) % waveLen];
		}
	}

	public final float bufferedValueAt(final int index) {
		return bufferValues[index];
	}

	/** LFO 1 ({@code slot} 1) or LFO 2 ({@code slot} 2) with its matrix rate
	 * modulation; pair them with {@link #link}. */
	public LFO(final int slot) {
		init();
		this.slot = slot;
		if (slot == 2) {
			paraIndexLfoRate = P.LFO2_RATE;
			paraIndexLfoType = P.LFO2_TYPE;
			rateRow = ModMatrix.R_LFO2_RATE * ModMatrix.W;
			colSelf = ModMatrix.C_LFO2;
			colOther = ModMatrix.C_LFO1;
			paraIndexSync = P.LFO2_SYNC;
			paraIndexReset = P.LFO2_RESET;
		} else {
			paraIndexLfoRate = P.MOD_RATE;
			paraIndexLfoType = P.MOD_LFO_TYPE;
			rateRow = ModMatrix.R_LFO1_RATE * ModMatrix.W;
			colSelf = ModMatrix.C_LFO1;
			colOther = ModMatrix.C_LFO2;
			paraIndexSync = P.LFO1_SYNC;
			paraIndexReset = P.MOD_LFO_RESET;
		}
		currentWave = TABLES[(int)(P.VAL[paraIndexLfoType]*WAVE_COUNT_CALC)];
	}
	
	/** Unison: goes on where {@code from} is, so a note's voices swing together. */
	public void follow(final LFO from) {
		indexOffset = from.indexOffset;
		tableIndexIncrement = from.tableIndexIncrement;
		syncOrigin = from.syncOrigin;
		bufferValues[0] = from.bufferValues[0]; // what a note-on reads
	}

	/** A plain LFO without matrix modulation (chorus). */
	public LFO(int paraIndexLfoRate, int paraIndexLfoType) {
		init();
		this.slot = 0;
		this.paraIndexLfoRate = paraIndexLfoRate;
		this.paraIndexLfoType = paraIndexLfoType;
		rateRow = colSelf = colOther = 0;
		paraIndexSync = paraIndexReset = -1;
		currentWave = TABLES[(int)(P.VAL[paraIndexLfoType]*WAVE_COUNT_CALC)];
	}
	
	public void nextBufferSlice(final int nframes) {
		currentWave = TABLES[(int)(P.VAL[paraIndexLfoType]*WAVE_COUNT_CALC)];
		if (paraIndexSync >= 0 && P.IS[paraIndexSync]) {
			return; // the phase comes from the beat at the next renderBuffer
		}
		tableIndexIncrement = LOW_FREQ * (float) Math.pow(HI_FREQ / LOW_FREQ, P.VAL[paraIndexLfoRate]);
		if (slot == 0) {
			tableIndexIncrement *= rateScale;
		}
		else {
			// amounts of this LFO and the other one (the voice's, see AnalogSynthVoice)
			final float ownAmount = slot == 1 ? amount1 : amount2;
			final float otherAmount = slot == 1 ? amount2 : amount1;
			final float[] d = vDepths;
			final int r = rateRow;
			tableIndexIncrement = FastCalc.ensureRange(
				tableIndexIncrement
					+ vPress * d[r + ModMatrix.C_PRESS] * FREQ_RANGE
					+ bufferValues[0] * ownAmount * d[r + colSelf] * FREQ_RANGE
					+ P.VAL[P.MOD_WHEEL] * d[r + ModMatrix.C_WHEEL] * FREQ_RANGE
					+ vEnv1 * d[r + ModMatrix.C_ENV1] * FREQ_RANGE
					+ vEnv2 * d[r + ModMatrix.C_ENV2] * FREQ_RANGE
					+ vKey * d[r + ModMatrix.C_KEY] * FREQ_RANGE
					+ other.bufferValues[0] * otherAmount * d[r + colOther] * FREQ_RANGE
					+ turing * d[r + ModMatrix.C_TURING] * FREQ_RANGE
					+ vVel * d[r + ModMatrix.C_VEL] * FREQ_RANGE
					+ d[r + ModMatrix.C_NEW] * FREQ_RANGE,
				LOW_FREQ, LOW_FREQ + FREQ_RANGE);
		}
		if (currentWave==TABLES[WAVE_SH]) {
			tableIndexIncrement /= P.SAMPLE_RATE_HZ;
		}
		indexOffset = (indexOffset + nframes*tableIndexIncrement) % WAVE_LENGHT;
	}
	
	/** The Rate fader in Hz, and back (clamped to the fader). */
	public static float rateHz(final float fader) {
		return LOW_FREQ * (float) Math.pow(HI_FREQ / LOW_FREQ, fader);
	}
	public static float ratePosition(final float hz) {
		return (float) (Math.log(Math.max(hz, LOW_FREQ) / LOW_FREQ) / Math.log(HI_FREQ / LOW_FREQ));
	}

	/** for the display only (ModView): cycles per second now; S&H: new values per second */
	public float viewHz() {
		if (paraIndexSync >= 0 && P.IS[paraIndexSync]) {
			return (float) (TempoClock.beatsPerSample * P.SAMPLE_RATE_HZ / NoteValues.BEATS[NoteValues.lfoIndex(P.VAL[paraIndexLfoRate])]);
		}
		return currentWave == TABLES[WAVE_SH] ? tableIndexIncrement * P.SAMPLE_RATE_HZ : tableIndexIncrement;
	}
	/** for the display only (ModView): how much of the cycle is over, 0..1;
	 * S&H: of the time its value holds */
	public float viewPhase() {
		final double at;
		if (paraIndexSync >= 0 && P.IS[paraIndexSync]) {
			// from the beat, as locateSynced (S&H keeps no part of a cycle in indexOffset)
			at = (TempoClock.beatPhase - syncOrigin) / NoteValues.BEATS[NoteValues.lfoIndex(P.VAL[paraIndexLfoRate])];
		} else {
			at = currentWave == TABLES[WAVE_SH] ? indexOffset : indexOffset / WAVE_LENGHT;
		}
		return (float) (at - Math.floor(at));
	}
	/** the lowest value of a wave (Type parameter): the square runs 0..1, the others -1..1 */
	public static float viewLow(final float type) {
		return (int) (type * WAVE_COUNT_CALC) == 4 ? 0f : -1f;
	}
	public float viewMiddle() {
		return (viewLow(P.VAL[paraIndexLfoType]) + 1f) * .5f;
	}

//	private float idx;
	
	public float valueAt(final int index) {
		return currentWave[(int)(indexOffset + tableIndexIncrement*index) % WAVE_LENGHT];
	}
	
	
	public void reset() {
		indexOffset = 0;
		resetPending = true;
	}

	/** Back to the state of a new LFO: phase, rate, wave, its rendered block
	 * and the sync origin. For {@link #GLOBAL} / {@link #GLOBAL2}, which
	 * outlive an engine: a new engine starts them from zero, so offline renders
	 * repeat (a patch sounded different after another one had run them on).
	 * Not while an engine is processing. */
	public void clear() {
		indexOffset = 0;
		tableIndexIncrement = 0;
		currentWave = TABLES[(int)(P.VAL[paraIndexLfoType]*WAVE_COUNT_CALC)];
		java.util.Arrays.fill(bufferValues, 0f);
		syncOrigin = 0;
		resetPending = false;
		jumpedSeen = 0;
	}

	/**
	 * Synced to the MIDI clock: the phase follows from the beat position, so
	 * every voice and the global LFO agree (a resting voice too, when it
	 * starts), and Start brings it back to the bar. One cycle lasts the note
	 * value of the Rate fader. With Retrig the cycle starts at the note-on
	 * instead (and stays in step with it when the beat jumps). The matrix rate modulation is left out (it adds Hz, which has
	 * no place on the grid). S&H: one new value per cycle.
	 */
	private void locateSynced() {
		currentWave = TABLES[(int)(P.VAL[paraIndexLfoType]*WAVE_COUNT_CALC)]; // a resting voice skips nextBufferSlice
		if (resetPending) {
			resetPending = false;
			syncOrigin = TempoClock.beatPhase;
		} else if (!P.IS[paraIndexReset]) {
			syncOrigin = 0;
		} else {
			// Retrig: when the beat jumped (Start, Song Position), the note-on moves along
			syncOrigin += TempoClock.jumped - jumpedSeen;
		}
		jumpedSeen = TempoClock.jumped;
		final float beats = NoteValues.BEATS[NoteValues.lfoIndex(P.VAL[paraIndexLfoRate])];
		final double cycles = (TempoClock.beatPhase - syncOrigin) / beats;
		final double whole = Math.floor(cycles);
		if (currentWave == TABLES[WAVE_SH]) {
			indexOffset = ((long) whole % WAVE_LENGHT + WAVE_LENGHT) % WAVE_LENGHT;
			tableIndexIncrement = 0;
		} else {
			indexOffset = (cycles - whole) * WAVE_LENGHT;
			tableIndexIncrement = (float) (WAVE_LENGHT * TempoClock.beatsPerSample / beats);
		}
	}
	
}
