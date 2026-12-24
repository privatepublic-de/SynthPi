package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.util.FastCalc;


public abstract class OscillatorBase implements IOscillator {

	/** this oscillator's pitch row (× W): Pitch and Pitch 1, or Pitch and Pitch 2 */
	protected final int pitchRow() {
		return (isBase ? ModMatrix.R_PITCH1 : ModMatrix.R_PITCH2) * ModMatrix.W;
	}

	/** this oscillator's first row of engine targets (× W), as {@link ModMatrix#oscRow} */
	protected int row(final int o) {
		return ModMatrix.oscRow(isBase ? 1 : 2, o);
	}
	
	public static final float PI2 = (float) (2.0*Math.PI);
	
	protected float frequency = 440;
	protected float effectiveFrequency = 440;
	/** The pitch Glide starts from (the note played before this one), set by
	 * the voice before each trigger: a queued note takes it at its note-on, so
	 * notes glide in the order they were played, whichever voice thread starts them. */
	public float glideFrom = 440f;
	protected float targetFrequency = 440;
	/** Hz per sample towards the target; {@link #NO_GLIDE}: onto it at once */
	protected float glideStepSize = NO_GLIDE;
	/** Unison: where this voice's oscillator starts its cycle (0..1), so the
	 * voices of a note don't start as one loud wave; 0 outside unison. The
	 * voice sets it before each trigger. */
	public float startPhase = 0f;

	/** Unison, a note from silence: engines whose phase runs on from note to
	 * note start at {@link #startPhase} instead (the others do in trigger). */
	public void startAtPhase() {
	}

	/** Not 0: a legato note that comes (from the MIDI thread) while a buffer
	 * renders has its pitch overwritten with the old one at the buffer's end,
	 * and without a step the voice stayed there. */
	private static final float NO_GLIDE = Float.MAX_VALUE;

	/** The voice's modulation depths (ModMatrix): filled each control chunk
	 * ({@link #dep}) and at note-on / off ({@link #noteDep}, Excite). Shared
	 * by the voice's oscillators (AnalogSynthVoice). */
	public float[] dep = new float[ModMatrix.SIZE], noteDep = new float[ModMatrix.SIZE];
	/** the voice's sources this chunk as the columns multiply them (ModMatrix.sum): the targets read once per chunk */
	public float[] src = new float[ModMatrix.SRC];

	/** {@code base} plus row {@code r} (× W, as {@link ModMatrix#oscRow}) at
	 * control rate: every source but LFO 1 and Env 1, which the read site adds
	 * per sample; summed in the order the read sites always summed them.
	 * {@code mod2} is LFO 2's amount, {@code lfo2} its value. */
	protected final float chunkSum(final float base, final int r, final float lfo2, final float mod2, final float tm,
			final float env2, final float pressure, final float key, final float velocity, final float wheel) {
		final float[] d = dep;
		return base + env2 * d[r + ModMatrix.C_ENV2] + pressure * d[r + ModMatrix.C_PRESS] + key * d[r + ModMatrix.C_KEY]
				+ velocity * d[r + ModMatrix.C_VEL] + wheel * d[r + ModMatrix.C_WHEEL]
				+ mod2 * d[r + ModMatrix.C_LFO2] * lfo2 + tm * d[r + ModMatrix.C_TURING] + d[r + ModMatrix.C_NEW];
	}

	/** Control-rate env2 snapshot set by AnalogSynthVoice before each processBuffer call. */
	public float env2Val = 0f;
	/** Normalized keyboard position: 0 at A4 (440 Hz), ±1 over ±4 octaves. Set at trigger, moved on by a legato note. */
	public float keyNorm = 0f;
	/** where a legato note takes keyNorm, and its step per frame */
	private float keyNormTo = 0f, keyNormStep = 1e-6f;

	/** A legato note: Key goes from where the voice's is to the new note's,
	 * {@code step} per frame (an engine struck again was there at once). */
	public final void followKey(final float from, final float to, final float step) {
		keyNorm = from;
		keyNormStep = step;
		keyNormTo = to;
	}

	/** Key moves on by a chunk; there already, it stays exactly. */
	public final void glideKey(final int nframes) {
		keyNorm = glideStep(keyNorm, keyNormTo, keyNormStep * nframes);
	}
	/** Note velocity 0..1 captured at trigger time. */
	public float noteVelocity = 0f;

	// Sync anti-click: at the reset sample, accumulate (before - after) here and
	// decay linearly to zero so the output is continuous across the hard reset.
	protected static final int SYNC_FADE_SAMPLES = 8;
	protected float syncCorrection = 0;
	protected float syncCorrectionStep = 0;
	protected int syncFadeRemaining = 0;

	protected final float applySyncCorrection() {
		if (syncFadeRemaining > 0) {
			final float c = syncCorrection;
			syncCorrection -= syncCorrectionStep;
			if (--syncFadeRemaining == 0) {
				syncCorrection = 0;
				syncCorrectionStep = 0;
			}
			return c;
		}
		return 0;
	}

	/** OSC 1's cycle starts to the sample's fraction, beside the sync marks:
	 * where OSC 1 marks sample n, its cycle started this much of a sample
	 * before sample n + 1 (0..1). Written by every OSC 1 engine, read by the
	 * VA and Table OSC 2, which reset there with a band-limited step instead
	 * of at a whole sample (that jitter was heard as static on high notes).
	 * One per voice, shared by its oscillators ({@link #shareSyncFrac}). */
	protected float[] syncFrac = new float[P.SAMPLE_BUFFER_SIZE];

	/** The voice's oscillators write and read one {@link #syncFrac} buffer. */
	public static void shareSyncFrac(final float[] buf, final OscillatorBase... oscs) {
		for (final OscillatorBase o : oscs) o.syncFrac = buf;
	}

	// Band-limited sync (VA, Table OSC 2). A reset between samples n and n+1
	// needs its step's residual on n−1 and n as well, so under sync OSC 2
	// plays one sample late: sample n−1 is held back until n is known.
	/** the held-back sample, before ring and level */
	protected float syncHeld = 0;
	/** residuals still due on the next two samples */
	protected float syncPendA = 0, syncPendB = 0;
	/** the last buffer ran under sync (one sample late) */
	protected boolean syncLagging = false;
	/** the raw value of the last sample played, for the held sample when sync comes on */
	protected float syncLastRaw = 0;
	/** a reset's corrections for samples n−1, n, n+1 and n+2 */
	protected float syncC0, syncC1, syncC2, syncC3;

	/** Starts afresh under sync: nothing held, nothing due (a note on). */
	protected final void clearSyncLag() {
		syncHeld = 0;
		syncPendA = 0;
		syncPendB = 0;
		syncLastRaw = 0;
	}

	/** Sync came on or went off since the last buffer: on, the last sample
	 * is held once more (OSC 2 moves one sample late); off, the held one is
	 * dropped. Either way, residuals due are dropped. */
	protected final void followSyncLag(final boolean sync) {
		if (sync != syncLagging) {
			syncHeld = syncLastRaw;
			syncPendA = 0;
			syncPendB = 0;
			syncLagging = sync;
		}
	}

	/**
	 * Band-limited unit step at {@code y} samples from its edge (integrated
	 * cubic B-spline, as the VA's {@code polyBlep}): add {@code jump ×} this
	 * before the edge, subtract it after. 1/2 at the edge, 0 from two samples.
	 */
	protected static float stepTail(float y) {
		y = Math.min(2f, Math.max(0f, y));
		if (y < 1f) {
			final float y2 = y * y;
			return 0.5f - y * (2f / 3f) + y2 * y * (1f / 3f) - y2 * y2 * 0.125f;
		}
		final float u = 2f - y;
		final float u2 = u * u;
		return u2 * u2 * (1f / 24f);
	}

	/**
	 * Band-limited corner, {@code y} samples from it on either side, where the
	 * slope rises by one per sample (the integral of {@link #stepTail}, as the
	 * VA's {@code polyBlamp}); 0 from two samples.
	 */
	protected static float rampTail(float y) {
		y = Math.min(2f, Math.max(0f, y));
		if (y >= 1f) {
			final float u = 2f - y;
			final float u2 = u * u;
			return u2 * u2 * u * (1f / 120f);
		}
		final float d2 = y * y;
		return 7f / 30f - 0.5f * y + d2 * (1f / 3f) - d2 * d2 * (1f / 12f) + d2 * d2 * y * (1f / 40f);
	}

	/**
	 * Adds to {@link #syncC0}..{@link #syncC3} the residuals of a reset
	 * {@code e} of a sample after sample n (0..1): a step of {@code jump} and
	 * a slope change of {@code bend} per sample.
	 */
	protected final void addSyncReset(final float jump, final float bend, final float e) {
		syncC0 += jump * stepTail(1f + e) + bend * rampTail(1f + e);
		syncC1 += jump * stepTail(e) + bend * rampTail(e);
		syncC2 += bend * rampTail(1f - e) - jump * stepTail(1f - e);
		syncC3 += bend * rampTail(2f - e) - jump * stepTail(2f - e);
	}

	/** Where OSC 1 marked sample {@code i}: how far after sample {@code i}
	 * its cycle started, 0..1 of a sample. */
	protected final float syncEdgeAfter(final int i) {
		final float d = syncFrac[i];
		// clamped (NaN: on the sample, as before)
		return d > 0f ? (d < 1f ? 1f - d : 0f) : 1f;
	}

	protected final boolean isBase;
	protected final boolean isSecond;

	public OscillatorBase (boolean primaryOrSecondary) {
		this.isBase = primaryOrSecondary;
		this.isSecond = !primaryOrSecondary;
	}
	
	/** The oscillator {@link #takeOver} takes the note from, else null. */
	private OscillatorBase handover = null;

	/** Starts in the middle of a note that {@code from} was playing (its
	 * oscillator changed engine): the same key and velocity, from the pitch
	 * it had, a glide going on at its speed. Audio thread. */
	public final void takeOver(final OscillatorBase from) {
		handover = from;
		trigger(from.frequency, from.noteVelocity);
		handover = null;
	}

	/** In {@link #trigger}: the note is taken over from another engine
	 * ({@link #takeOver}), not struck afresh. */
	protected final boolean takingOver() {
		return handover != null;
	}

	public void trigger(final float frequency, final float velocity) {
		this.frequency = frequency;
		this.noteVelocity = velocity;
		// keyNorm: 0 at A4 (440 Hz), ±1 over ±4 octaves, clamped.
		final float octaves = (float)(Math.log(frequency / 440.0) / Math.log(2.0)) / 4f;
		this.keyNorm = this.keyNormTo = octaves < -1f ? -1f : (octaves > 1f ? 1f : octaves);
		final OscillatorBase from = handover;
		if (from != null) {
			keyNorm = from.keyNorm;
			keyNormTo = from.keyNormTo;
			keyNormStep = from.keyNormStep;
			effectiveFrequency = from.effectiveFrequency;
			glideStepSize = from.effectiveFrequency == from.targetFrequency ? NO_GLIDE : from.glideStepSize;
		}
		else if (P.IS[P.OSC_GLIDE_RATE]) {
			// from the note before as this oscillator plays it (its Tune, a fixed
			// pitch without Key Follow), so both oscillators arrive together
			glideStepSize = NO_GLIDE;
			setTargetFrequency(glideFrom);
			final float start = effectiveFrequency;
			setTargetFrequency(frequency);
			effectiveFrequency = start;
			final float step = Math.abs((start-targetFrequency)/(P.SAMPLE_RATE_HZ*P.VALX[P.OSC_GLIDE_RATE]));
			glideStepSize = step + NO_GLIDE * (1f - Math.signum(step)); // the same note again: NO_GLIDE, without an if
		}
		else {
			glideStepSize = NO_GLIDE;
		}
		setTargetFrequency(frequency);

	}
	
	/** The note's pitch, changed without striking it again (a glide goes on to it). */
	public final void retune(final float frequency) {
		this.frequency = frequency;
		setTargetFrequency(frequency);
	}

	/** the pitch it plays in this chunk, in Hz: glide, bend and pitch routings included */
	public final float pitchHz() {
		return effectiveFrequency * P.PITCH_BEND_FACTOR
				* FastCalc.exp2Pitch(P.PITCH_OCTAVES * ModMatrix.sum(0f, dep, pitchRow(), src));
	}

	protected void setTargetFrequency(final float frequency) {
		final float detunecents = P.detuneCents(isSecond);
		if (detunecents!=0) {
			targetFrequency =  (float) (Math.pow(2d, detunecents)*frequency);
		}
		else {
			targetFrequency = frequency;
		}
		if (glideStepSize==NO_GLIDE) {
			effectiveFrequency = targetFrequency;
		}
	}
	

	/**
	 * One sample of Glide: a step toward the target, and onto it once within a
	 * step. The same values as the ifs it replaces ({@code if (eff < target) eff
	 * += glide; … if (|eff − target| < glide) eff = target}), without them: the
	 * direction is the played line's, and an if one way only seen rarely threw
	 * the compiled render away when play took it (West, 2026-12-21).
	 */
	public static float glideStep(final float eff, final float target, final float glide) {
		final float stepped = eff + Math.max(-glide, Math.min(glide, target - eff));
		final int within = Float.floatToRawIntBits(Math.abs(target - stepped) - glide) >> 31; // -1: within a step
		return Float.intBitsToFloat((Float.floatToRawIntBits(target) & within) | (Float.floatToRawIntBits(stepped) & ~within));
	}
}
