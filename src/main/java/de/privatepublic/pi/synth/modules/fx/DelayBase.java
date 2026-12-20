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
public abstract class DelayBase implements IProcessor, IControlProcessor, Clearable {

	/**
	 * Reset internal delay-line state. Called by {@code AnalogSynth} when this
	 * delay is selected after another delay was active, so stale buffer content
	 * from the previous selection doesn't leak through.
	 */
	public abstract void initPatch();

	/** Up to this the line takes what it gets. The delay sits before the
	 * output gain: loud patches put over 8 into it (Vortex). */
	protected static final float LINE_KNEE = 12f;
	/** Above the knee it eases towards this and never passes it (the old hard bound). */
	protected static final float LINE_CEILING = 16f;


	/**
	 * What gets written into the line: at Feedback 1.0 (an infinite hold, on
	 * purpose) every repeat adds the new input on top of the old, and a held
	 * sound grows for as long as it is held (100× full scale after 30 s of
	 * noise, unbounded). Normal levels pass unchanged; above {@link #LINE_KNEE}
	 * the loop saturates softly, as tape does, towards {@link #LINE_CEILING}
	 * (slope 1 at the knee, no click; was a hard clip at 16). ±∞ gives the
	 * ceiling, NaN 0.
	 */
	protected static float bound(final float x) {
		if (x != x) return 0f;
		// without a branch on the knee: a loud tail passing it for the first
		// time threw the delay's compiled code away (Pi 4B, 2026-12-20)
		final float a = Math.min(Math.abs(x), 1e30f); // ±∞: the ceiling
		final float over = Math.max(0f, a - LINE_KNEE);
		final float room = LINE_CEILING - LINE_KNEE;
		// a below the knee; above it KNEE + room·over / (room + over) = CEILING − room / (1 + over / room)
		return Math.copySign(Math.min(a, LINE_KNEE) + room * over / (room + over), x);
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
