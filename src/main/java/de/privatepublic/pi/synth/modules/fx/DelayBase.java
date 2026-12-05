package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.IControlProcessor;
import de.privatepublic.pi.synth.sync.NoteValues;
import de.privatepublic.pi.synth.sync.TempoClock;

/**
 * Common base for the dual-delay implementations selected at runtime via
 * {@link de.privatepublic.pi.synth.P#DELAY_TYPE}. Implements the legacy
 * {@link IProcessor} interface so it slots into {@code AnalogSynth}'s current
 * FX chain unchanged. {@link IControlProcessor#controlTick()} is a no-op until
 * subclasses opt in (used by the chunked-dispatch path introduced in a later
 * phase).
 */
public abstract class DelayBase implements IProcessor, IControlProcessor {

	/**
	 * Reset internal delay-line state. Called by {@code AnalogSynth} when this
	 * delay is selected after another delay was active, so stale buffer content
	 * from the previous selection doesn't leak through.
	 */
	public abstract void initPatch();

	/** Largest value a delay line holds (16 × full scale). */
	protected static final float LINE_BOUND = 16f;

	/**
	 * What gets written into the line: at Feedback 1.0 every repeat adds the
	 * new input on top of the old, and the line grew without end (100× full
	 * scale after 30 s of noise). Normal levels pass unchanged; NaN becomes 0.
	 */
	protected static float bound(final float x) {
		return x <= LINE_BOUND ? (x >= -LINE_BOUND ? x : -LINE_BOUND) : (x > 0 ? LINE_BOUND : 0f);
	}

	/** Line length: 2 s for the free delay times as ever ({@link #FREE_SECONDS}),
	 * plus room for a synced bar down to 96 BPM. */
	protected static final float LINE_SECONDS = 2.5f;
	/** Free (unsynced) times scale to and stop at this, as before the line grew. */
	protected static final float FREE_SECONDS = 2f;

	/**
	 * Delay time in samples before modulation, for the Time ({@link P#DELAY_RATE})
	 * or Time R fader. Free: the fader over {@code freeUnder} samples, as ever.
	 * Synced to the MIDI clock: the fader's note value at the stable tempo,
	 * halved until it fits the line (a bar below 96 BPM). Reads the target
	 * value: Time R ramps, and would sweep through notes.
	 */
	protected static float baseRate(final int param, final int freeUnder, final int lineUnder) {
		if (!P.IS[P.DELAY_SYNC]) {
			return freeUnder*(.001f+.999f*P.VALX[param]);
		}
		double frames = NoteValues.BEATS[NoteValues.delayIndex(P.TARGET_VAL[param])] * TempoClock.samplesPerBeat;
		while (frames > lineUnder) {
			frames *= .5;
		}
		return (float) frames;
	}

	/** Longest delay time after modulation: the old 2 s while free, the line synced. */
	protected static int rateLimit(final int freeUnder, final int lineUnder) {
		return P.IS[P.DELAY_SYNC] ? lineUnder : freeUnder;
	}

	@Override
	public void controlTick() {
		// default no-op
	}
}
