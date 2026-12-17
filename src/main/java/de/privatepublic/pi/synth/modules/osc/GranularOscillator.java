package de.privatepublic.pi.synth.modules.osc;

/**
 * The Granular engine: grains read from a sample ({@link de.privatepublic.pi.synth.sample.Sample}),
 * pitched by the note. This holds the parameters' laws, shared by the
 * engine, the labels (FancyParam) and ModView; the grain DSP follows.
 * <p>
 * Each oscillator has its own sample and controls ({@code GRAN1_*},
 * {@code GRAN2_*} in P): Position (where grains start, 0..1 of the sample),
 * Width (grain length), Window (Hann → triangle → trapezoid → near-square),
 * Density (grains per second), Movement (playhead speed, reverse – freeze –
 * forward), Spray (random offset), Root (the key that plays the sample as
 * it is) and Key (pitch follows the note).
 */
public final class GranularOscillator {

	private GranularOscillator() {}

	/** Grains that sound at once per oscillator; a new one takes the oldest's place. */
	public static final int GRAINS = 8;

	public static final float WIDTH_MIN_MS = 5, WIDTH_MAX_MS = 500;
	/** Grain length: 5 ms to 500 ms, exponential. */
	public static float widthMs(final float v) {
		return WIDTH_MIN_MS * (float) Math.pow(WIDTH_MAX_MS / WIDTH_MIN_MS, clamp01(v));
	}

	public static final float DENSITY_MIN_HZ = 1, DENSITY_MAX_HZ = 200;
	/** Grains started per second: 1 to 200, exponential. */
	public static float densityHz(final float v) {
		return DENSITY_MIN_HZ * (float) Math.pow(DENSITY_MAX_HZ / DENSITY_MIN_HZ, clamp01(v));
	}

	public static final float MOVE_MAX = 4;
	/** Playhead speed in times real time: ±4, squared from the centre so
	 * slow speeds get room; 0 (freeze) at the centre, ×1 at ¾. */
	public static float movement(final float v) {
		final float c = 2 * clamp01(v) - 1;
		return Math.signum(c) * c * c * MOVE_MAX;
	}

	public static final float SPRAY_MAX_MS = 1000;
	/** Random offset of a grain's start, up to ± this many ms: 0 to 1 s, squared. */
	public static float sprayMs(final float v) {
		final float x = clamp01(v);
		return x * x * SPRAY_MAX_MS;
	}

	public static final int ROOT_LOW = 12, ROOT_HIGH = 108;
	/** Root key (MIDI note), 12 (C0) to 108 (C8) in semitone steps. */
	public static int rootNote(final float v) {
		return ROOT_LOW + Math.round(clamp01(v) * (ROOT_HIGH - ROOT_LOW));
	}

	/** The Root fader's value for a MIDI note. */
	public static float rootValue(final int note) {
		final int n = Math.max(ROOT_LOW, Math.min(ROOT_HIGH, note));
		return (n - ROOT_LOW) / (float) (ROOT_HIGH - ROOT_LOW);
	}

	/** Default root: C3. */
	public static final int ROOT_DEFAULT = 48;

	/** The Window fader's shapes, in order: a value names the nearest. */
	public static final String[] WINDOW_NAMES = { "Hann", "Triangle", "Trapezoid", "Square" };

	public static String windowName(final float v) {
		return WINDOW_NAMES[Math.round(clamp01(v) * (WINDOW_NAMES.length - 1))];
	}

	private static final String[] NOTES = { "C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B" };

	/** A MIDI note as the UI names it: 60 is C4. */
	public static String noteName(final int note) {
		return NOTES[Math.floorMod(note, 12)] + (Math.floorDiv(note, 12) - 1);
	}

	private static float clamp01(final float v) {
		return v > 0 ? (v < 1 ? v : 1) : 0; // NaN → 0
	}
}
