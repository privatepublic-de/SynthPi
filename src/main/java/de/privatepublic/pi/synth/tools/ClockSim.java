package de.privatepublic.pi.synth.tools;

import java.util.Random;

import de.privatepublic.pi.synth.sync.ClockEstimator;

/**
 * Feeds {@link ClockEstimator} made-up MIDI clock arrival times (jitter,
 * bunched ticks, lost ticks, tempo steps and drifts, dropouts) and prints
 * how close the measured tempi stay and how often the stable tempo moved.
 *
 * <pre>java -cp target/SynthPi-1.0.0-SNAPSHOT-boxed.jar de.privatepublic.pi.synth.tools.ClockSim</pre>
 */
public class ClockSim {

	interface Tempo { double at(double seconds); }

	public static void main(final String[] args) {
		run("steady 120, ±1 ms jitter", s -> 120, 1.0, 0, 0, 20);
		run("steady 128, ±3 ms jitter", s -> 128, 3.0, 0, 0, 20);
		run("steady 90, ±1 ms, bursts (RTP-MIDI)", s -> 90, 1.0, 0.05, 0, 20);
		run("steady 140, ±1 ms, 2% ticks lost", s -> 140, 1.0, 0, 0.02, 20);
		run("wobbly 120 ±1.5% at 0.3 Hz", s -> 120 * (1 + 0.015 * Math.sin(2 * Math.PI * 0.3 * s)), 1.0, 0, 0, 30);
		run("step 120 -> 132 at 10 s", s -> s < 10 ? 120 : 132, 1.0, 0, 0, 20);
		run("ramp 100 -> 140 over 20 s", s -> 100 + 2 * s, 1.0, 0, 0, 20);
		dropout();
		lateTicks();
		slowClock();
	}

	/** A tick a whole period late, the next one on time (network MIDI): every
	 * tick must count once, or the beat position runs ahead for good. */
	private static void lateTicks() {
		final ClockEstimator e = new ClockEstimator();
		final double period = 60e9 / (24 * 120);
		long last = -1;
		final int sent = 24 * 40;
		for (int k = 0; k < sent; k++) {
			final boolean late = k % 10 == 5;
			last = e.onTick((long) ((late ? k + 1 : k) * period));
		}
		System.out.printf("%-40s %d ticks sent, counted %d %s%n", "late ticks (every 10th a period late)",
			sent, last + 1, last + 1 == sent ? "(ok)" : "(WRONG)");
	}

	/** 25 BPM: ticks 100 ms apart, slower than the 120 BPM default assumes. */
	private static void slowClock() {
		final ClockEstimator e = new ClockEstimator();
		final double period = 60e9 / (24 * 25);
		for (int k = 0; k < 24 * 2; k++) e.onTick((long) (k * period));
		System.out.printf("%-40s locked %b, %.2f BPM%n", "slow clock 25 BPM", e.locked, e.trackBpm);
	}

	private static void run(final String name, final Tempo tempo, final double jitterMs, final double burstChance, final double lossChance, final double seconds) {
		final Random r = new Random(42);
		final ClockEstimator e = new ClockEstimator();
		double t = 0;
		double maxTrackErr = 0, maxStableErr = 0, sumTrack = 0;
		int n = 0, stableMoves = 0;
		double lastStable = e.stableBpm;
		final long[] held = new long[3];
		int heldCount = 0;
		long sent = 0, counted = 0;
		while (t < seconds) {
			final double bpm = tempo.at(t);
			t += 60.0 / (24 * bpm);
			sent++;
			if (r.nextDouble() < lossChance) continue;
			final long at = (long) (t * 1e9 + r.nextGaussian() * jitterMs * 1e6 / 2);
			if (burstChance > 0 && (heldCount > 0 || r.nextDouble() < burstChance)) {
				// a late batch: two ticks held back, released with the third
				held[heldCount++] = at;
				if (heldCount < held.length) continue;
				for (int k = 0; k < heldCount; k++) counted = e.onTick(at + k * 100_000L) + 1;
				heldCount = 0;
			} else {
				counted = e.onTick(at) + 1;
			}
			if (t > 2 && e.locked) {
				final double te = Math.abs(e.trackBpm - bpm) / bpm;
				final double se = Math.abs(e.stableBpm - bpm) / bpm;
				maxTrackErr = Math.max(maxTrackErr, te);
				maxStableErr = Math.max(maxStableErr, se);
				sumTrack += te;
				n++;
			}
			if (e.stableBpm != lastStable) {
				stableMoves++;
				lastStable = e.stableBpm;
			}
		}
		System.out.printf("%-40s track err avg %.3f%% max %.3f%%  stable err max %.3f%%  stable moves %d (now %.2f)  ticks %+d%n",
			name, 100 * sumTrack / Math.max(1, n), 100 * maxTrackErr, 100 * maxStableErr, stableMoves, e.stableBpm, counted - sent + heldCount);
	}

	private static void dropout() {
		final ClockEstimator e = new ClockEstimator();
		double t = 0;
		for (int i = 0; i < 24 * 8; i++) { t += 60.0 / (24 * 125); e.onTick((long) (t * 1e9)); }
		final double before = e.stableBpm;
		t += 2.0; // 2 s silence (Stop)
		e.onTick((long) (t * 1e9));
		final double during = e.stableBpm;
		for (int i = 0; i < 24 * 4; i++) { t += 60.0 / (24 * 125); e.onTick((long) (t * 1e9)); }
		System.out.printf("%-40s before %.2f, right after %.2f (kept), after 4 beats %.2f%n",
			"dropout 2 s at 125", before, during, e.stableBpm);
	}
}
