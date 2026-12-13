package de.privatepublic.pi.synth.modules.fx;

/**
 * An effect whose lines the engine empties a slice per buffer (patch switch,
 * a type swap, All Sound Off) instead of all at once: emptying a delay and a
 * reverb in one buffer took 1.7–3.2 ms on the Pi 3B, more than a 128-frame
 * buffer, and one late buffer stalled the sound card for ~250 ms. The effect
 * is not processed until it is empty.
 */
public interface Clearable {
	/** The arrays to fill with zeros (the same instances every call). */
	float[][] lines();

	/** Called once all lines are zero: reset indices and filter states. */
	void afterClear();
}
