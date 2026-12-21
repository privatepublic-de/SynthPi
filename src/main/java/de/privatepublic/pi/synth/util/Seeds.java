package de.privatepublic.pi.synth.util;

import java.util.Random;
import java.util.SplittableRandom;

/**
 * Random generators of the sound engine (exciter burst, BLEP drift,
 * additive shimmer). Normally unseeded, as always. Offline tools
 * (tools.PatchReport) call {@link #reset} before building an engine, so a
 * patch renders the same every time and level checks don't jitter.
 * Not for the audio thread: generators are created up front.
 */
public final class Seeds {

	private Seeds() {}

	private static volatile long base = 0;
	private static long count = 0;
	private static long countApart = 0;
	private static long countModal = 0, countModal1 = 0;

	/** Repeatable seeds from now on ({@code base} != 0), or random again (0). */
	public static synchronized void reset(long base) {
		Seeds.base = base;
		count = 0;
		countApart = 0;
		countModal = 0;
		countModal1 = 0;
	}

	/** True when an offline tool asked for repeatable seeds. */
	public static boolean repeatable() {
		return base != 0;
	}

	private static synchronized long next() {
		return base + 0x9E3779B97F4A7C15L * ++count;
	}

	public static Random random() {
		return base == 0 ? new Random() : new Random(next());
	}

	public static SplittableRandom splittable() {
		return base == 0 ? new SplittableRandom() : new SplittableRandom(next());
	}

	/** As {@link #splittable}, from a stream of its own: an engine added later
	 * takes its seeds here, so the others keep theirs (and renders of older
	 * patches stay as they were). */
	public static synchronized SplittableRandom splittableApart() {
		return base == 0 ? new SplittableRandom() : new SplittableRandom(~base + 0x632BE59BD9B4E019L * ++countApart);
	}

	/** The Modal engine's seeds, a stream of their own (it came after
	 * Granular, whose draws from {@link #splittableApart} stay as they were). */
	public static synchronized SplittableRandom splittableModal() {
		return base == 0 ? new SplittableRandom() : new SplittableRandom((base ^ 0x5DEECE66DL) + 0x2545F4914F6CDD1DL * ++countModal);
	}

	/** OSC 1's Modal (both oscillators since two voice threads): a stream of its
	 * own, so OSC 2's instances keep the seeds they had (renders stay identical) */
	public static synchronized SplittableRandom splittableModal1() {
		return base == 0 ? new SplittableRandom() : new SplittableRandom((base ^ 0x2F3A1C5BL) + 0x9E3779B97F4A7C15L * ++countModal1);
	}
}
