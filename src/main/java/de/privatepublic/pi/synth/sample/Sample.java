package de.privatepublic.pi.synth.sample;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * A sample ready for the Granular engine: mono, at the engine's rate, its
 * level normalised (no DC, peak 1 times its {@link Loudness#boost}), and in {@link #LEVELS} octave levels
 * against aliasing when it is played higher. Level k is level k−1 low-passed
 * and kept at half its rate (pass band to 0.37 of the new rate, −80 dB from
 * 0.53), so it is half as long as level k−1 (all levels together take twice the
 * memory of level 0). Every level is padded with {@link #GUARD_BEFORE} and
 * {@link #GUARD_AFTER} samples from its other end, so a 4-point read around
 * frame j ({@code level[k][j .. j+3]}, frame j at index j+1) never needs a
 * bounds check and wraps over the end seamlessly.
 * <p>
 * Never changed once built: the audio thread reads it without locks, and a
 * grain keeps its sample until it ends, so a swap never cuts a grain.
 */
public final class Sample {

	/** Octave levels: playing 5 octaves above the root still reads clean. */
	public static final int LEVELS = 6;
	public static final int GUARD_BEFORE = 1, GUARD_AFTER = 3;
	/** Min / max pairs in {@link #outline}. */
	public static final int OUTLINE_BINS = 512;

	private static final AtomicInteger IDS = new AtomicInteger();

	/** File name, with its extension: what a patch stores. */
	public final String name;
	/** Root key from the file's sampler chunk (MIDI note), −1 if it has none. */
	public final int rootNote;
	/** The rate the levels were built for (level 0). */
	public final float sampleRate;
	/** Frames of level k, without the guards. */
	public final int[] length;
	/** The levels, each padded with the guards. */
	public final float[][] level;
	/** {@link #OUTLINE_BINS} pairs of min, max over level 0 at peak 1, for the picture. */
	public final float[] outline;
	/** Its gain, and how loud it is where. */
	public final Loudness loudness;
	/** Length of the sample in seconds. */
	public final float seconds;
	/** The file held more than the length limit and was cut. */
	public final boolean truncated;
	/** Different for every sample built: a cheap "has it changed" check. */
	public final int id = IDS.incrementAndGet();

	Sample(String name, int rootNote, float sampleRate, float[][] level, int[] length, float[] outline, Loudness loudness, boolean truncated) {
		this.name = name;
		this.rootNote = rootNote;
		this.sampleRate = sampleRate;
		this.level = level;
		this.length = length;
		this.outline = outline;
		this.loudness = loudness;
		this.truncated = truncated;
		this.seconds = length[0] / sampleRate;
	}

	/** Floats held, guards included: what the library counts against its budget. */
	public long floats() {
		long n = 0;
		for (float[] l : level) n += l.length;
		return n;
	}

	@Override
	public String toString() {
		return name + " (" + String.format(java.util.Locale.ROOT, "%.2f s", seconds)
				+ (rootNote >= 0 ? ", root " + rootNote : "") + (truncated ? ", cut" : "") + ")";
	}
}
