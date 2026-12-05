package de.privatepublic.pi.synth.sync;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;

/**
 * Incoming MIDI clock and transport (MIDI threads). Follows one source: the
 * first port that sends ticks or transport, until it has been silent for
 * half a second or is closed. Counts ticks, fits the tempo ({@link
 * ClockEstimator}) and publishes an {@link Anchor} for the audio thread
 * ({@link TempoClock}): the beat position at a moment, with the tempo. One
 * volatile read on the audio side, no locks there.
 *
 * Transport: Start makes the next tick beat 0; Continue carries on from
 * where Stop left (or from a Song Position Pointer received since); a Song
 * Position Pointer while running moves the position at the next tick. Each
 * of these is a new epoch, where the audio side jumps instead of gliding.
 * Stop changes nothing that sounds: synced LFOs and loops run on at the
 * last tempo.
 *
 * Tempo source: the internal tempo ({@code P.TEMPO_BPM}) until a clock
 * arrives; a clock always wins, unless following it is switched off in the
 * settings ({@code P.MIDI_CLOCK_FOLLOW}: then all clock messages are ignored). When it stops or gets lost its last tempo
 * stays until the user sets the internal tempo again ({@link #setTempo}).
 */
public final class ClockInput {

	private static final Logger log = LoggerFactory.getLogger(ClockInput.class);

	private ClockInput() {}

	/** Beat position {@code beats} at {@code nanos} (System.nanoTime), the tempi,
	 * and the transport epoch (changes on Start / Continue / Song Position). */
	public record Anchor(long nanos, double beats, double trackBpm, double stableBpm, long epoch) {}

	private static final AtomicReference<Anchor> ANCHOR = new AtomicReference<>();

	/** Silence after which another port may take over the clock. */
	private static final long RELEASE_NANOS = 500_000_000L;

	private static final ClockEstimator estimator = new ClockEstimator();
	/** The port followed, -1 = none. */
	private static int source = -1;
	/** Last message from {@link #source}, for the take-over rule. */
	private static long lastNanos = 0;
	/** Tick number (the estimator's count) of beat 0. */
	private static long originTick = 0;
	private static long lastTick = -1;
	private static long epoch = 0;
	private static boolean running = false;
	/** Position (ticks since beat 0) of the next tick at Stop, for Continue. */
	private static long stoppedAt = 0;
	/** Song Position Pointer received while stopped, in ticks; -1 = none. */
	private static long songPosition = -1;
	/** At the next tick: that tick is {@link #pendingPosition} (a new epoch). */
	private static boolean pendingOrigin = false;
	private static long pendingPosition = 0;

	/** Internal tempo range, whole BPM. */
	public static final double MIN_TEMPO = 20, MAX_TEMPO = 300;
	/** UI states ({@code /clock/state}): internal tempo, following a clock,
	 * clock gone (its last tempo held). */
	public static final int INTERNAL = 0, FOLLOWING = 1, HELD = 2;
	/** No tick for this long: the clock counts as gone (the UI says so). */
	private static final long LOST_NANOS = 1_000_000_000L;
	/** The internal tempo runs (audio thread reads it): no clock yet, or the
	 * user set it after one was gone. The first tick of a clock clears it. */
	private static volatile boolean internal = true;
	private static long lastTickNanos = 0;
	private static int stateSent = INTERNAL;

	/** Receives the tempo readout ({@link #bpmMessage}) when it changes. */
	private static Consumer<String> bpmListener = msg -> { };
	private static double bpmSent = 0;
	private static long bpmSentNanos = 0;

	/** The latest anchor, or null while no clock was seen. Audio thread: one volatile read. */
	public static Anchor anchor() {
		return ANCHOR.get();
	}

	/** Who hears about tempo changes (the web UI). Starts the watch that
	 * tells it when a clock is gone. */
	public static synchronized void setBpmListener(final Consumer<String> listener) {
		bpmListener = listener;
		Executors.newSingleThreadScheduledExecutor(r -> {
			final Thread t = new Thread(r, "clock-watch");
			t.setDaemon(true);
			return t;
		}).scheduleWithFixedDelay(ClockInput::watch, 250, 250, TimeUnit.MILLISECONDS);
	}

	/** True while the internal tempo runs. Audio thread: one volatile read. */
	public static boolean internal() {
		return internal;
	}

	/** {@link #INTERNAL}, {@link #FOLLOWING} or {@link #HELD}. */
	public static synchronized int state() {
		if (internal) return INTERNAL;
		return System.nanoTime() - lastTickNanos < LOST_NANOS ? FOLLOWING : HELD;
	}

	private static synchronized void watch() {
		try {
			watchOnce();
		} catch (RuntimeException e) { // a failing send must not end the watch
			log.warn("Clock watch: {}", e.toString());
		}
	}

	private static void watchOnce() {
		final int s = state();
		if (s != stateSent) {
			if (s == HELD) {
				log.info("MIDI clock gone, holding {} BPM", rounded(estimator.stableBpm));
			}
			stateSent = s;
			bpmListener.accept(bpmMessage());
		}
	}

	/** Settings: follow an incoming clock or not. Switched off, the internal
	 * tempo runs at once and the clock is forgotten (switched on again, the
	 * next clock starts afresh). */
	public static synchronized void setFollow(final boolean on) {
		if (on == P.MIDI_CLOCK_FOLLOW) return;
		P.MIDI_CLOCK_FOLLOW = on;
		if (!on) {
			internal = true;
			source = -1;
			running = false;
			songPosition = -1;
			estimator.clear();
			log.info("MIDI clock: not followed");
		}
		stateSent = state();
		bpmListener.accept(bpmMessage());
	}

	/** Whole BPM in the internal tempo range. */
	public static double clampTempo(final double bpm) {
		if (!(bpm >= MIN_TEMPO)) return bpm > MIN_TEMPO ? MAX_TEMPO : MIN_TEMPO; // NaN, too low
		return Math.min(MAX_TEMPO, Math.round(bpm));
	}

	/** The user sets the internal tempo, which then runs, unless a clock is
	 * followed right now (that wins; the value is still kept). */
	public static synchronized void setTempo(final double bpm) {
		P.TEMPO_BPM = clampTempo(bpm);
		if (state() != FOLLOWING) {
			internal = true;
		}
		stateSent = state();
		bpmListener.accept(bpmMessage());
	}

	/** A system real-time message (0xF8 clock, 0xFA start, 0xFB continue,
	 * 0xFC stop) from port {@code src}, arrived at {@code nanos}. */
	public static synchronized void onRealtime(final int src, final int status, final long nanos) {
		if (!P.MIDI_CLOCK_FOLLOW || !follow(src, nanos)) return;
		switch (status) {
		case 0xF8 -> tick(nanos);
		case 0xFA -> { // Start
			running = true;
			songPosition = -1;
			pendingOrigin = true;
			pendingPosition = 0;
		}
		case 0xFB -> { // Continue
			running = true;
			pendingOrigin = true;
			pendingPosition = songPosition >= 0 ? songPosition : stoppedAt;
			songPosition = -1;
		}
		case 0xFC -> { // Stop
			if (running) {
				stoppedAt = lastTick + 1 - originTick;
			}
			running = false;
			songPosition = -1;
		}
		default -> { }
		}
	}

	/** Song Position Pointer (0xF2) from port {@code src}: position in 16th notes. */
	public static synchronized void onSongPosition(final int src, final int lsb, final int msb, final long nanos) {
		if (!P.MIDI_CLOCK_FOLLOW || !follow(src, nanos)) return;
		final long ticks = 6L * ((msb << 7) | lsb);
		if (running) {
			pendingOrigin = true;
			pendingPosition = ticks;
		} else {
			songPosition = ticks;
			stoppedAt = ticks;
		}
	}

	/** Port {@code src} was closed: another one may send the clock at once. */
	public static synchronized void releaseSource(final int src) {
		if (source == src) {
			source = -1;
			estimator.clear();
		}
	}

	/** True when messages from {@code src} count: it is the port followed, or
	 * takes over (none followed, or the followed one went silent). */
	private static boolean follow(final int src, final long nanos) {
		if (source != src) {
			if (source != -1 && nanos - lastNanos < RELEASE_NANOS) {
				return false; // another port has the clock
			}
			if (source != -1) {
				log.info("MIDI clock: following another port");
			}
			source = src;
			estimator.clear();
		}
		lastNanos = nanos;
		return true;
	}

	private static void tick(final long nanos) {
		final long t = estimator.onTick(nanos);
		lastTick = t;
		final boolean newOrigin = pendingOrigin;
		if (newOrigin) {
			pendingOrigin = false;
			originTick = t - pendingPosition;
			epoch++;
		}
		final double beats = (t - originTick) / 24.0;
		lastTickNanos = nanos;
		if (estimator.locked || (newOrigin && estimator.seen)) {
			internal = false; // a clock wins
		}
		if (estimator.locked) {
			ANCHOR.set(new Anchor(estimator.fittedNanos(t), beats, estimator.trackBpm, estimator.stableBpm, epoch));
		} else if (newOrigin && estimator.seen) {
			// after a pause the fit needs a dozen ticks again: place the new
			// position now, at the tempo known, so Start doesn't land half a beat late
			ANCHOR.set(new Anchor(nanos, beats, estimator.trackBpm, estimator.stableBpm, epoch));
		} else {
			return;
		}
		final double bpm = rounded(estimator.stableBpm);
		if (bpm != bpmSent && nanos - bpmSentNanos > 250_000_000L) {
			if (bpmSent == 0) {
				log.info("MIDI clock: {} BPM", bpm);
			}
			bpmSent = bpm;
			bpmSentNanos = nanos;
			bpmListener.accept(bpmMessage());
		}
	}

	private static double rounded(final double bpm) {
		return Math.round(bpm * 10) / 10.0;
	}

	/** The tempo readout for the UI: source state, internal tempo and, once
	 * a clock was seen, its (last) tempo. */
	public static synchronized String bpmMessage() {
		return "/clock/state=" + state() + "\n/clock/internal=" + (int)P.TEMPO_BPM + "\n"
				+ (estimator.seen ? "/clock/bpm=" + rounded(estimator.stableBpm) + "\n" : "");
	}
}
