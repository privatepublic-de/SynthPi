package de.privatepublic.pi.synth.sync;

import de.privatepublic.pi.synth.P;

/**
 * The beat position the synced LFOs, envelope loops and the delay follow
 * (audio thread). It runs at the measured tempo and is pulled gently
 * towards the incoming clock's position once per audio buffer, so a late
 * tick or an uneven audio callback doesn't jolt it; it jumps only on
 * Start / Continue / Song Position or when it is far off. Without a clock
 * it runs at the internal tempo ({@code P.TEMPO_BPM}, 120 in offline
 * renders); when a clock is gone, at its last tempo until the user sets the
 * internal one again.
 *
 * Allocation-free and lock-free: one volatile read of the
 * {@link ClockInput.Anchor} per buffer.
 */
public final class TempoClock {

	private TempoClock() {}

	/** Pull towards the clock per audio buffer (~1.3 s to settle at 128 frames). */
	private static final double GAIN = 0.002;
	/** Farther off than this (in beats) and it jumps. */
	private static final double JUMP_BEATS = 0.25;
	/** Ticks older than this: no clock, run on without pulling. */
	private static final long STALE_NANOS = 250_000_000L;

	/** Beats since Start (or since the clock appeared). Audio thread only. */
	public static double beatPhase = 0;
	/** Beats per sample at the tracking tempo (phase). */
	public static double beatsPerSample = beatsPerSample(ClockEstimator.DEFAULT_BPM);
	/** Samples per beat at the stable tempo (envelope loops, delay times). */
	public static double samplesPerBeat = samplesPerBeat(ClockEstimator.DEFAULT_BPM);
	/** Transport epoch last seen; a new one means a jump (Start, Continue). */
	private static long epochSeen = 0;
	/** Sum of all jumps of {@link #beatPhase}, in beats: an origin of its own
	 * (a Retrig LFO's note-on) moves along by the jumps since it last looked. */
	public static double jumped = 0;
	private static boolean forced = false;

	/** Start of an audio buffer: follow the clock. */
	public static void beginBuffer() {
		if (forced) return;
		if (ClockInput.internal()) { // no clock, or the user set the tempo since
			setBpm(P.TEMPO_BPM);
			return;
		}
		final ClockInput.Anchor a = ClockInput.anchor();
		if (a == null) return;
		beatsPerSample = beatsPerSample(a.trackBpm());
		samplesPerBeat = samplesPerBeat(a.stableBpm());
		final long now = System.nanoTime();
		final long age = now - a.nanos();
		final boolean newEpoch = a.epoch() != epochSeen;
		if (age > STALE_NANOS && !newEpoch) return; // no clock: run on
		final double expected = a.beats() + age * (a.trackBpm() / 60e9);
		final double err = expected - beatPhase;
		if (newEpoch || Math.abs(err) > JUMP_BEATS) {
			beatPhase = expected;
			jumped += err;
			epochSeen = a.epoch();
		} else {
			beatPhase += err * GAIN;
		}
	}

	/** After a control chunk of {@code n} frames. */
	public static void advance(final int n) {
		beatPhase += n * beatsPerSample;
	}

	/** Back to beat 0 at 120 BPM, following the clock again (offline renders, after the warm-up). */
	public static void reset() {
		beatPhase = 0;
		jumped = 0;
		forced = false;
		setBpm(ClockEstimator.DEFAULT_BPM);
		final ClockInput.Anchor a = ClockInput.anchor();
		epochSeen = a == null ? 0 : a.epoch();
	}

	/** A fixed tempo, ignoring the clock (tools, warm-up); {@link #reset} ends it. */
	public static void forceBpm(final double bpm) {
		forced = true;
		setBpm(bpm);
	}

	private static void setBpm(final double bpm) {
		beatsPerSample = beatsPerSample(bpm);
		samplesPerBeat = samplesPerBeat(bpm);
	}

	private static double beatsPerSample(final double bpm) {
		return bpm / 60.0 / P.SAMPLE_RATE_HZ;
	}

	private static double samplesPerBeat(final double bpm) {
		return P.SAMPLE_RATE_HZ * 60.0 / bpm;
	}
}
