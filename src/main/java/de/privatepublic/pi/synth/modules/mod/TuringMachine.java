package de.privatepublic.pi.synth.modules.mod;

import java.util.SplittableRandom;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.sync.NoteValues;
import de.privatepublic.pi.synth.sync.TempoClock;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * The Turing machine: a looping line of {@code Length} step values (-1..1)
 * that a clock walks through, one step at a time. When the line comes round
 * to a step, its value changes with the probability {@code Chance}, by
 * {@code Jitter} of the way towards a fresh random value (100 % = a new
 * value). At Chance 0 the loop repeats exactly; at Chance and Jitter 100 %
 * every step is new.
 *
 * <p>One line for the whole synth. The clock is the Rate fader (Hz), the
 * MIDI clock with Sync (one step per note value, counted from the bar), or
 * with Key each note-on: the voice takes the next step and holds it.
 *
 * <p>The step values live in P ({@link P#TURING_STEP_FIRST}, 0..1 = -1..1),
 * so they are saved and loaded with the patch; the engine writes them
 * directly (no messages, nothing allocated). The current step and the
 * output are state of this class.
 *
 * <p>Lag ({@link P#TURING_LAG}) slews the output from one step to the next
 * (one pole, a time constant from {@value #LAG_MIN_MS} ms to
 * {@value #LAG_MAX_MS} ms, exponential); at 0 a step only de-clicks. With
 * Key each voice slews its own value ({@link #lagCoef}): a voice that sounds
 * goes on from where it is, one from rest starts where the shared output is
 * ({@link #output}), which slews too; what is read at note-on takes the
 * note's step itself ({@link P#TURING_KEY_STEP}: the Exciter's Excite).
 *
 * <p>Audio thread, except {@link #keyStep},
 * which the voices call at note-on from the MIDI thread too: a step taken
 * there at the same moment as one on the audio thread may be lost, nothing
 * worse.
 */
public final class TuringMachine {

	public static final int MIN_LENGTH = 2;
	public static final int MAX_LENGTH = P.TURING_STEP_COUNT;
	/** Rate fader range, exponential: 0.05 .. 40 steps per second. */
	public static final float LOW_RATE = 0.05f;
	public static final float HI_RATE = 40f;
	/** De-click: per control chunk, the output moves this share of the way
	 * to a new step (~1.5 ms at 48 kHz and 16-sample chunks). */
	private static final float GLIDE = 0.25f;
	/** Lag fader range: the time constant (to 63 %) at the first step above 0
	 * and at the top, exponential in between. 0 = off (just the de-click). */
	public static final float LAG_MIN_MS = 5f;
	public static final float LAG_MAX_MS = 5000f;

	/** Share of the way to the step the output moves in this control chunk:
	 * {@link #GLIDE} without Lag. Set by {@link #process}, the voices read it
	 * for their own values under Key. */
	public static float lagCoef = GLIDE;
	/** The lag setting and chunk length {@link #lagCoef} was worked out for. */
	private static float lagFor = 0f;
	private static int lagFrames = -1;

	/** The step last played (0-based), for the UI's step display. */
	public static volatile int viewStep = 0;
	/** Increments with every step, for the UI's step display. */
	public static volatile int viewCount = 0;

	/** Repeatable in offline renders, but not drawn from the Seeds sequence:
	 * that would move every voice's seeds (and older reports) along. */
	private final SplittableRandom rng = Seeds.repeatable() ? new SplittableRandom(0x7E57L) : new SplittableRandom();
	private int step = 0;
	/** Free clock: fraction of the way to the next step. */
	private double phase = 0;
	/** Synced: index of the note value since beat 0 last stepped on. */
	private long syncedIndex = Long.MIN_VALUE;
	/** The value of the current step, and the output gliding towards it. */
	private float target = 0;
	private float out = 0;

	public TuringMachine() {
		target = out = stepValue(0);
	}

	/** Steps in the loop (Length fader). */
	public static int length() {
		return lengthOf(P.VAL[P.TURING_LENGTH]);
	}

	public static int lengthOf(final float v) {
		return MIN_LENGTH + Math.round(v * (MAX_LENGTH - MIN_LENGTH));
	}

	/** Steps per second of the Rate fader (free clock). */
	public static float rateHz(final float v) {
		return LOW_RATE * (float) Math.pow(HI_RATE / LOW_RATE, v);
	}

	/** Lag time constant in milliseconds; 0 at 0 (off). */
	public static float lagMs(final float v) {
		return v <= 0 ? 0f : LAG_MIN_MS * (float) Math.pow(LAG_MAX_MS / LAG_MIN_MS, v);
	}

	/** The share of the way a lagged value moves in a chunk of {@code nframes}:
	 * a one-pole slew, never faster than the de-click. Cached: the exp runs
	 * only when Lag or the chunk length changes. */
	private static float lagCoefFor(final float v, final int nframes) {
		if (v != lagFor || nframes != lagFrames) {
			lagFor = v;
			lagFrames = nframes;
			final double tauFrames = lagMs(v) * .001 * P.SAMPLE_RATE_HZ;
			lagCoef = v <= 0 ? GLIDE : (float) Math.min(GLIDE, 1 - Math.exp(-nframes / tauFrames));
		}
		return lagCoef;
	}

	/** The shared output now (-1..1): where a voice from rest starts its lag
	 * under Key. */
	public float output() {
		return out;
	}

	private static float stepValue(final int i) {
		return P.VALC[P.TURING_STEP_FIRST + i];
	}

	/**
	 * Start of a control chunk of {@code nframes}: walks the clock (unless
	 * Key), then sets {@link P#TURING_GLOBAL}.
	 */
	public void process(final int nframes) {
		if (!P.IS[P.TURING_KEY]) {
			if (P.IS[P.TURING_SYNC]) {
				syncedStep();
			} else {
				syncedIndex = Long.MIN_VALUE;
				phase += nframes * rateHz(ModMatrix.global01(P.VAL[P.TURING_RATE], ModMatrix.G_TURING_RATE)) / P.SAMPLE_RATE_HZ;
				if (phase >= 1) {
					phase -= Math.floor(phase);
					advance();
				}
			}
		}
		out += (target - out) * lagCoefFor(P.VAL[P.TURING_LAG], nframes);
		P.TURING_GLOBAL = out;
	}

	/** Synced: one step per note value of the Rate fader, step 1 on the bar. */
	private void syncedStep() {
		final float beats = NoteValues.BEATS[NoteValues.lfoIndex(P.VAL[P.TURING_RATE])];
		final long index = (long) Math.floor(TempoClock.beatPhase / beats);
		if (index != syncedIndex) {
			syncedIndex = index;
			step = (int) Math.floorMod(index - 1, (long) length()); // advance() moves on to the bar's step
			advance();
		}
	}

	/**
	 * Key: the next step for a note-on; the voice holds the value. Without
	 * Lag the shared output (delay time) moves there at once, with Lag it
	 * slews there in {@link #process}. {@link P#TURING_KEY_STEP} is the step
	 * itself (the exciter's excite, read at note-on).
	 */
	/** synchronized: note starts call it from the MIDI thread and from both voice threads */
	public synchronized float keyStep() {
		advance();
		P.TURING_KEY_STEP = target;
		if (P.VAL[P.TURING_LAG] <= 0) {
			out = target; // no glide: the note starts on its step
			P.TURING_GLOBAL = out;
		}
		return target;
	}

	/** On to the next step, which may change as it comes round. */
	private void advance() {
		final int len = length();
		final int at = step; // read once: keyStep may race the audio thread
		final int next = at + 1 >= len || at < 0 ? 0 : at + 1;
		step = next;
		final int ix = P.TURING_STEP_FIRST + next;
		float v = P.VALC[ix];
		if (rng.nextFloat() < ModMatrix.global01(P.VAL[P.TURING_CHANCE], ModMatrix.G_TURING_CHANCE)) {
			final float fresh = (float) (rng.nextDouble() * 2 - 1);
			v += (fresh - v) * ModMatrix.global01(P.VAL[P.TURING_JITTER], ModMatrix.G_TURING_JITTER);
			final float raw = Math.max(0f, Math.min(1f, (v + 1) * .5f));
			// as P.setDirectly would, for the fields that are read (no messages)
			P.VAL[ix] = P.TARGET_VAL[ix] = raw;
			P.VALC[ix] = v = (raw - .5f) * 2f;
		}
		target = v;
		viewStep = next;
		viewCount++;
	}
}
