package de.privatepublic.pi.synth.sync;

import java.util.Arrays;

/**
 * Tempo from MIDI clock ticks (24 per beat) that may arrive late, bunched,
 * wobbly or not at all. The tick period is the median of the slopes
 * between each tick of the last two beats and the tick one beat later, so
 * a late tick or a bunch of them moves it very little where the time
 * between two ticks would jump. Gaps of a few ticks count the ticks lost;
 * a longer gap (stop, unplugged cable) starts over and keeps the tempo.
 *
 * Two tempi: {@link #trackBpm} follows the clock (beat phase), {@link
 * #stableBpm} is its average over a few beats and moves only beyond a dead
 * band (envelope loops and delay times, which shouldn't retune with every
 * wobble); a real tempo change of more than 4% is taken over after a beat.
 *
 * Not thread-safe: {@link ClockInput} calls it under its lock. Pure, so
 * {@code tools.ClockSim} can feed it made-up arrival times.
 */
public final class ClockEstimator {

	public static final double DEFAULT_BPM = 120;
	static final double MIN_BPM = 20, MAX_BPM = 300;
	/** Ticks kept: two beats. */
	static final int WINDOW = 48;
	/** Ticks before a tempo is published after a start-over. */
	static final int MIN_TICKS = 12;
	/** A gap longer than this many tick periods (or {@link #GAP_NANOS}) starts over. */
	static final double GAP_TICKS = 4;
	static final long GAP_NANOS = 500_000_000L;
	/** Ticks the stable tempo averages over (time constant): four beats. */
	static final double STABLE_TICKS = 96;
	/** {@link #stableBpm} moves when its average is farther off than this fraction ... */
	static final double DEAD_BAND = 0.006;
	/** ... and jumps to the tracked tempo when that held a beat this far off. */
	static final double JUMP = 0.04;

	private final long[] nanos = new long[WINDOW];
	private final long[] ticks = new long[WINDOW];
	private final double[] scratch = new double[WINDOW];
	private int size = 0, head = 0;

	/** Ticks counted since the estimator was made, lost ticks included. */
	private long tick = -1;
	/** Ticks the last gap counted as lost; taken back if that tick was only late. */
	private long suspect = 0;
	private long lastNanos = 0;
	/** Nanoseconds per tick; 0 = none yet. */
	private double period = 0;
	/** The fitted line: arrival time {@code fitOrigin + fitA} of tick {@code fitTickOrigin}. */
	private long fitOrigin = 0;
	private long fitTickOrigin = 0;
	private double fitA = 0;
	private double average = DEFAULT_BPM;
	private int jumpTicks = 0;

	public double trackBpm = DEFAULT_BPM;
	public double stableBpm = DEFAULT_BPM;
	/** A tempo was measured since the start (else the defaults above). */
	public boolean seen = false;
	/** Enough ticks since the last start-over for a tempo. */
	public boolean locked = false;

	/** One clock tick that arrived at {@code t} (System.nanoTime). Returns the tick number. */
	public long onTick(final long t) {
		if (tick < 0) {
			tick = 0;
		} else {
			// A gap of whole ticks: lost ticks, or one tick arrived late. Count
			// them as lost, and take it back if the next tick comes right
			// after (a late tick and an on-time one, as over network MIDI).
			// Before a tempo is known only a long silence starts over, so a
			// slow clock (MIN_BPM) can lock.
			final long gap = t - lastNanos;
			if (gap > GAP_NANOS || (period > 0 && gap > period * GAP_TICKS)) {
				clear();
				tick++;
				suspect = 0;
			} else if (period > 0 && gap > period * 1.5) {
				final double n = gap / period;
				final long whole = Math.round(n);
				final long step = Math.abs(n - whole) < 0.25 ? whole : 1;
				tick += step;
				suspect = step - 1;
			} else if (suspect > 0 && gap < period * 0.5) {
				// the last tick was late, not ticks lost: it keeps its number
				tick -= suspect;
				if (size > 0) ticks[(head - 1 + WINDOW) % WINDOW] -= suspect;
				tick++;
				suspect = 0;
			} else {
				tick++;
				suspect = 0;
			}
		}
		lastNanos = t;
		nanos[head] = t;
		ticks[head] = tick;
		head = (head + 1) % WINDOW;
		if (size < WINDOW) size++;
		if (size >= MIN_TICKS) {
			fit();
		}
		return tick;
	}

	/** The fitted (de-jittered) arrival time of the given tick; only while {@link #locked}. */
	public long fittedNanos(final long atTick) {
		return fitOrigin + Math.round(fitA + period * (atTick - fitTickOrigin));
	}

	/** Forgets the ticks (keeps the tempo). */
	public void clear() {
		size = 0;
		head = 0;
		period = 0;
		locked = false;
		jumpTicks = 0;
	}

	private int at(final int k) {
		return (head - size + k + WINDOW) % WINDOW;
	}

	private void fit() {
		// period: median slope between tick k and tick k + half the window
		final int half = size / 2;
		int n = 0;
		for (int k = 0; k + half < size; k++) {
			final int i = at(k), j = at(k + half);
			final long dt = ticks[j] - ticks[i];
			if (dt > 0) scratch[n++] = (double) (nanos[j] - nanos[i]) / dt;
		}
		if (n == 0) return;
		final double p = median(n);
		if (!(p > 0)) return;
		period = p;
		// position: median offset of the ticks from a line of that slope
		fitOrigin = nanos[at(0)];
		fitTickOrigin = ticks[at(0)];
		for (int k = 0; k < size; k++) {
			final int i = at(k);
			scratch[k] = (nanos[i] - fitOrigin) - p * (ticks[i] - fitTickOrigin);
		}
		fitA = median(size);

		final double bpm = Math.max(MIN_BPM, Math.min(MAX_BPM, 60e9 / (24 * p)));
		trackBpm = bpm;
		locked = true;
		if (!seen) {
			seen = true;
			stableBpm = average = bpm;
			return;
		}
		if (Math.abs(bpm - average) / average > JUMP) {
			if (++jumpTicks >= 24) { // held a beat: a new tempo
				stableBpm = average = bpm;
				jumpTicks = 0;
			}
			return;
		}
		jumpTicks = 0;
		average += (bpm - average) / STABLE_TICKS;
		if (Math.abs(average - stableBpm) / stableBpm > DEAD_BAND) {
			stableBpm = average;
		}
	}

	private double median(final int n) {
		Arrays.sort(scratch, 0, n);
		return (n & 1) == 1 ? scratch[n / 2] : 0.5 * (scratch[n / 2 - 1] + scratch[n / 2]);
	}
}
