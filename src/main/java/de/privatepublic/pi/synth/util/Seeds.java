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

	/** Repeatable seeds from now on ({@code base} != 0), or random again (0). */
	public static synchronized void reset(long base) {
		Seeds.base = base;
		count = 0;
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
}
