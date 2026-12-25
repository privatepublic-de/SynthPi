package de.privatepublic.pi.synth.sync;

import java.util.Arrays;

/**
 * The note values a synced fader steps through: 1/32 to 4 bars, each
 * straight, triplet (T) and dotted (D), sorted by length. Lengths are in
 * beats (a quarter note = 1). One table for the LFOs, the envelope loops,
 * the delay and their value texts, so the sound and the label always agree.
 * A fader keeps its raw 0..1 value: the step is chosen when it is read.
 */
public final class NoteValues {

	private NoteValues() {}

	/** Lengths in beats, ascending. */
	public static final float[] BEATS;
	/** Value texts, parallel to {@link #BEATS}. */
	public static final String[] LABEL;
	public static final int COUNT;
	/** Steps of the delay: up to one bar (its line holds a bar down to 96 BPM). */
	public static final int DELAY_COUNT;

	static {
		final float[] bases = { .125f, .25f, .5f, 1f, 2f, 4f, 8f, 16f };
		final String[] names = { "1/32", "1/16", "1/8", "1/4", "1/2", "1 bar", "2 bars", "4 bars" };
		final float[] kinds = { 2f / 3f, 1f, 1.5f };
		final String[] marks = { "T", "", "D" };
		final int firstBar = 5; // names from here on are words: "1 bar T", not "1 barT"
		final int n = bases.length * kinds.length;
		final Integer[] order = new Integer[n];
		final float[] beats = new float[n];
		final String[] labels = new String[n];
		for (int b = 0; b < bases.length; b++) {
			for (int k = 0; k < kinds.length; k++) {
				final int i = b * kinds.length + k;
				beats[i] = bases[b] * kinds[k];
				final String mark = marks[k];
				labels[i] = mark.isEmpty() ? names[b] : (b < firstBar ? names[b] + mark : names[b] + " " + mark);
				order[i] = i;
			}
		}
		Arrays.sort(order, (a, c) -> Float.compare(beats[a], beats[c]));
		BEATS = new float[n];
		LABEL = new String[n];
		int delay = 0;
		for (int i = 0; i < n; i++) {
			BEATS[i] = beats[order[i]];
			LABEL[i] = labels[order[i]];
			if (BEATS[i] <= 4f) delay = i + 1;
		}
		COUNT = n;
		DELAY_COUNT = delay;
	}

	/** Step of a 0..1 fader value among {@code count} steps. */
	public static int step(final float v, final int count) {
		final int i = Math.round(v * (count - 1));
		return i < 0 ? 0 : (i >= count ? count - 1 : i);
	}

	/** LFO Rate: up is faster, as in Hz, so the top is the shortest note. */
	public static int lfoIndex(final float v) {
		return COUNT - 1 - step(v, COUNT);
	}

	/** A synced envelope loop's fall (Decay fader): up is longer. */
	public static int loopIndex(final float v) {
		return step(v, COUNT);
	}

	/** A synced envelope loop's rise (Attack fader): up is longer; -1, the
	 * fader's bottom step: none, as fast as an attack gets. */
	public static int riseIndex(final float v) {
		return step(v, COUNT + 1) - 1;
	}

	/** The Attack fader's position of a {@link #riseIndex}. */
	public static float risePosition(final int index) {
		return (index + 1) / (float) COUNT;
	}

	/** Delay Time: up is longer, up to one bar. */
	public static int delayIndex(final float v) {
		return step(v, DELAY_COUNT);
	}
}
