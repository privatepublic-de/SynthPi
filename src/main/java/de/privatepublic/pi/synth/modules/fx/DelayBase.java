package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.IControlProcessor;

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

	@Override
	public void controlTick() {
		// default no-op
	}
}
