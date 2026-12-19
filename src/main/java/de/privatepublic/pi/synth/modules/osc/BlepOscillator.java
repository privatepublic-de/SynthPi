package de.privatepublic.pi.synth.modules.osc;

import java.util.SplittableRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.comm.IPitchBendReceiver;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.util.FastCalc;

/**
 * PolyBLEP analog-style oscillator with sine / triangle / saw / pulse waveforms,
 * pulse-width modulation, a sub-oscillator per oscillator, and analog-style drift.
 * The fourth {@link de.privatepublic.pi.synth.P.OscillatorMode} value, alongside
 * the existing wavetable / additive / exciter modes.
 *
 * <p>Differs from the other three oscillators in that it reads modulation from
 * the per-voice {@link LFO} and the per-voice {@code env2} (both injected via
 * constructor), in addition to the master modEnvelope passed per call. This
 * enables BLEP-mode patches to use the env2 second envelope and channel
 * pressure for per-voice modulation, neither of which is wired into the legacy
 * three oscillators.
 */
public class BlepOscillator extends OscillatorBase implements IPitchBendReceiver {

	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(BlepOscillator.class);

	// Per-voice modulation sources injected by AnalogSynthVoice
	private final EnvADSR env2;
	private final LFO lfo;
	private final LFO lfo2;

	// Phase accumulators (0..1)
	private float phase = 0f;
	/** the sub's divider: this oscillator's cycles counted 0..N−1, the sub's
	 * phase is (subCount + phase) / N, so it stays locked to the oscillator */
	private int subCount = 0;
	/** the sub's gain, set by the voice each buffer: the oscillator's level
	 * before the OSC 1·2 mix (Gain), so the sub doesn't follow the mix */
	public float subGain = 0f;

	// OSC 2's sub under hard sync. Its own cycles are cut short there, the
	// pitch one hears is OSC 1's: the sub divides that. OSC 1 only marks the
	// sample its cycle starts on, whatever its engine, so the sub runs at the
	// measured rate and is steered to the marks (never set: no clicks).
	/** position in OSC 1 cycles, 0..N */
	private float syncPos = 0f;
	/** OSC 1 cycles per sample, steered; 0: not running yet */
	private float syncStep = 0f;
	/** smoothed samples per OSC 1 cycle */
	private float syncPeriod = 0f;
	/** samples since the last mark; negative: no mark seen yet */
	private int syncSince = -1;
	/** the last mark's cycle, 0..N−1 */
	private int syncCycle = 0;
	/** added to OSC 2's own count, 0..N: the sub goes on from where it was when
	 * sync is switched off under a held note */
	private float subShift = 0f;
	/** an interval between two marks has been measured */
	private boolean syncMeasured = false;
	/** Marks are whole samples: an interval or a position off by no more than
	 * this many samples is their rounding, and averaged away slowly (as
	 * noise between the harmonics otherwise) … */
	private static final float SYNC_ROUNDING = 1.5f;
	private static final float SYNC_TRACK_SLOW = 0.06f;
	/** … anything more is OSC 1's pitch moving, followed within a few cycles */
	private static final float SYNC_TRACK_FAST = 0.4f;

	// Drift state — slow random walk added to phase increment, stepped once per
	// processBuffer call (one control chunk). One-pole lowpassed noise with
	// its corner at DRIFT_CORNER_HZ and DRIFT_RMS deviation, derived from the
	// control rate (the old fixed 0.95 per chunk made a ~24 Hz pitch jitter
	// once chunks shrank to 16 samples, not a drift).
	private static final double DRIFT_CORNER_HZ = 0.5;
	/** RMS of the frequency ratio deviation, ~0.8 cents */
	private static final double DRIFT_RMS = 0.00046;
	private static final float DRIFT_POLE = (float) Math.exp(-2 * Math.PI * DRIFT_CORNER_HZ / P.CONTROL_RATE_HZ);
	/** uniform -0.5..0.5 has RMS 1/sqrt(12) */
	private static final float DRIFT_STEP = (float) (DRIFT_RMS * Math.sqrt(1 - (double) DRIFT_POLE * DRIFT_POLE) * Math.sqrt(12));
	private final SplittableRandom driftRng = de.privatepublic.pi.synth.util.Seeds.splittable();
	// starts anywhere in its range and keeps wandering across notes, as a real oscillator's would
	private float driftValue = (float) ((driftRng.nextDouble() - 0.5) * 2 * DRIFT_RMS);


	// Cached parameter indices, primary-vs-secondary specific
	private final int paramOscWave;
	private final int paramOscPW;
	private final int paramModPW;
	private final int paramModEnv1PW;
	private final int paramModEnv2PW;
	private final int paramModEnv1Pitch;
	private final int paramModEnv2Pitch;
	private final int paramModPressPitch;
	private final int paramModPitch;
	private final int paramSubVolume;
	private final int paramSubDivide;
	private final int paramSubWave;

	public BlepOscillator(final boolean primaryOrSecondary, final EnvADSR env2, final LFO lfo, final LFO lfo2) {
		super(primaryOrSecondary);
		this.env2 = env2;
		this.lfo = lfo;
		this.lfo2 = lfo2;
		if (primaryOrSecondary) {
			paramOscWave = P.OSC1_WAVE;
			paramOscPW = P.OSC1_PULSE_WIDTH;
			paramModPW = P.MOD_PW1_AMOUNT;
			paramModEnv1PW = P.MOD_ENV1_PW1_AMOUNT;
			paramModEnv2PW = P.MOD_ENV2_PW1_AMOUNT;
			paramModEnv1Pitch = P.MOD_ENV1_PITCH_AMOUNT;
			paramModEnv2Pitch = P.MOD_ENV2_PITCH_AMOUNT;
			paramModPressPitch = P.MOD_PRESS_PITCH_AMOUNT;
			paramModPitch = P.MOD_PITCH_AMOUNT;
			paramSubVolume = P.OSC_SUB_VOLUME;
			paramSubDivide = P.OSC_SUB_DIVIDE;
			paramSubWave = P.OSC_SUB_WAVE;
		} else {
			paramOscWave = P.OSC2_WAVE;
			paramOscPW = P.OSC2_PULSE_WIDTH;
			paramModPW = P.MOD_PW2_AMOUNT;
			paramModEnv1PW = P.MOD_ENV1_PW2_AMOUNT;
			paramModEnv2PW = P.MOD_ENV2_PW2_AMOUNT;
			paramModEnv1Pitch = P.MOD_ENV1_PITCH2_AMOUNT;
			paramModEnv2Pitch = P.MOD_ENV2_PITCH2_AMOUNT;
			paramModPressPitch = P.MOD_PRESS_PITCH2_AMOUNT;
			paramModPitch = P.MOD_PITCH2_AMOUNT;
			paramSubVolume = P.OSC2_SUB_VOLUME;
			paramSubDivide = P.OSC2_SUB_DIVIDE;
			paramSubWave = P.OSC2_SUB_WAVE;
		}
		MidiHandler.registerReceiver(this);
	}

	@Override
	public void trigger(final float frequency, final float velocity) {
		super.trigger(frequency, velocity);
		phase = 0f;
		clearSyncLag();
		subCount = 0;
		syncPos = 0f;
		syncStep = 0f;
		subShift = 0f;
	}

	/** OSC 2's sub starts to follow OSC 1's cycles, from where its own
	 * count left it; until two marks are in, at the played key's pitch. */
	private void startSubSync(final float pos) {
		syncPos = pos;
		syncPeriod = P.SAMPLE_RATE_HZ / Math.max(1f, frequency * P.PITCH_BEND_FACTOR);
		syncStep = 1f / syncPeriod;
		syncSince = -1;
		syncMeasured = false;
	}

	/** Sync is off again: on with OSC 2's own count, {@code own}, shifted so
	 * the sub doesn't jump. */
	private void endSubSync(final float own, final int n) {
		subShift = ((syncPos - own) % n + n) % n;
		syncStep = 0f;
	}

	/** The share to follow, from slow to fast over one sample. No branches: a
	 * rare one would deoptimise the oscillator the first time it's taken. */
	private static float syncTrack(final float samples) {
		return SYNC_TRACK_SLOW + (SYNC_TRACK_FAST - SYNC_TRACK_SLOW)
				* Math.min(1f, Math.max(0f, Math.abs(samples) - SYNC_ROUNDING));
	}

	/** A smaller divisor since the last buffer: position and cycle back into
	 * 0..N (without a branch, as in {@link #syncTrack}). */
	private void fitSubSync(final int n) {
		syncPos %= n;
		syncCycle %= n;
	}

	/** One sample of OSC 2's sub under hard sync: {@code mark} is OSC 1's
	 * cycle start, {@code n} the divisor. */
	private float nextSyncedSub(final boolean mark, final int n, final float wave) {
		if (mark) {
			if (syncSince < 0) {
				// the first mark only says where the cycles start
				syncCycle = Math.round(syncPos) % n;
			}
			else {
				if (++syncCycle >= n) syncCycle = 0;
				final float d = syncSince - syncPeriod;
				syncPeriod += (!syncMeasured ? 1f : syncTrack(d)) * d;
				syncMeasured = true;
			}
			float err = syncPos - syncCycle;
			err -= n * Math.round(err / n); // the short way round
			// err is within ±N/2 ≤ 2.5 cycles, but a step back would stop the sub
			syncStep = safeDt(Math.max(0.1f, 1f - syncTrack(err * syncPeriod) * err) / syncPeriod);
			syncSince = 0;
		}
		final float invN = 1f / n;
		final float s = generateSubSample(syncPos * invN, syncStep * invN, wave);
		syncPos += syncStep;
		if (syncPos >= n) syncPos -= n;
		if (syncSince >= 0) syncSince++;
		return s;
	}

	@Override
	protected void setTargetFrequency(final float frequency) {
		// OSC2 keytracking switch: when disabled, OSC2 sits at fixed C4 frequency
		// regardless of the played key — a fixed ring mod carrier.
		if (isSecond && !P.IS[P.OSC2_KEYTRACKING]) {
			super.setTargetFrequency(P.MIDI_NOTE_FREQUENCY_HZ[60]);
		} else {
			super.setTargetFrequency(frequency);
		}
	}

	@Override
	public void onPitchBend() {
		setTargetFrequency(frequency);
	}

	// --- Waveform helpers ---

	/**
	 * Phase increment kept to 0..Nyquist: pitch modulation can push the
	 * frequency past Nyquist or below zero (key tracking at full depth on
	 * note 127, a negative sum of pitch mods), and the phase
	 * wraps only once per sample, so it ran away (output in the thousands,
	 * then infinity and NaN in the filters). Negative or NaN: the oscillator
	 * stands still, as the Table one does.
	 */
	private static float safeDt(final float dt) {
		return dt > 0f ? (dt < 0.5f ? dt : 0.5f) : 0f;
	}

	/**
	 * PolyBLEP residual at phase {@code t} given per-sample phase increment
	 * {@code dt}, for a step of +2 at phase 0: subtract it from a naive
	 * waveform that jumps down by 2 there (add it where it jumps up).
	 *
	 * <p>Four-point: the integrated cubic B-spline, two samples either side of
	 * the edge (the two-point linear one before it aliased at −47 dB on A2 to
	 * −29 dB on A7). Only the samples next to an edge do more work. Above
	 * dt = 0.25 (12 kHz) the four-sample windows would overlap round the cycle:
	 * the two-point residual takes over there.
	 */
	private static float polyBlep(float t, final float dt) {
		if (dt < 0.25f) {
			final float dt2 = dt + dt;
			if (t < dt2) {
				return -2f * blepTail(t / dt);
			}
			if (t > 1f - dt2) {
				return 2f * blepTail((1f - t) / dt);
			}
			return 0f;
		}
		if (t < dt) {
			t /= dt;
			return t + t - t*t - 1f;
		}
		if (t > 1f - dt) {
			t = (t - 1f) / dt;
			return t*t + t + t + 1f;
		}
		return 0f;
	}

	/**
	 * Band-limited unit step (integrated cubic B-spline) at {@code y} samples
	 * before the edge, 0..2: 1/2 at the edge, 0 from two samples away. The
	 * residual after the edge is its mirror image, negated.
	 */
	private static float blepTail(final float y) {
		if (y < 1f) {
			final float y2 = y * y;
			return 0.5f - y * (2f / 3f) + y2 * y * (1f / 3f) - y2 * y2 * 0.125f;
		}
		final float u = 2f - y;
		final float u2 = u * u;
		return u2 * u2 * (1f / 24f);
	}

	/** Naive saw with PolyBLEP correction at the wrap discontinuity. Output -1..1. */
	private static float bandlimitedSaw(final float p, final float dt) {
		return (2f*p - 1f) - polyBlep(p, dt);
	}

	/** Pulse with arbitrary width {@code pw}, two PolyBLEP corrections (one per edge). */
	private static float bandlimitedPulse(final float p, final float dt, final float pw) {
		float val = p < pw ? 1f : -1f;
		val += polyBlep(p, dt);
		// Discontinuity at p=pw: shift phase so it wraps at the same place.
		float t = p - pw;
		if (t < 0f) t += 1f;
		val -= polyBlep(t, dt);
		return val;
	}

	/**
	 * PolyBLAMP residual {@code d} samples from a corner where the slope rises
	 * by one per sample: the integral of the {@link #polyBlep} residual, the
	 * same cubic B-spline. Even in {@code d}; add {@code slopeChange * dt *}
	 * this. Above dt = 0.25 the two-point (linear) one, like polyBlep.
	 */
	private static float polyBlamp(final float d, final float dt) {
		if (dt < 0.25f) {
			if (d >= 2f) return 0f;
			if (d >= 1f) {
				final float u = 2f - d;
				final float u2 = u * u;
				return u2 * u2 * u * (1f / 120f);
			}
			final float d2 = d * d;
			return 7f / 30f - 0.5f * d + d2 * (1f / 3f) - d2 * d2 * (1f / 12f) + d2 * d2 * d * (1f / 40f);
		}
		if (d >= 1f) return 0f;
		final float u = 1f - d;
		return u * u * u * (1f / 6f);
	}

	/** phase distance of {@code a} and {@code b} round the cycle, 0..0.5 */
	private static float cycleDistance(final float a, final float b) {
		float d = a - b;
		if (d < 0f) d = -d;
		return d > 0.5f ? 1f - d : d;
	}

	/**
	 * Skewed triangle: the low corner at phase 0, the peak at {@code pw}
	 * (0.5: the plain triangle; near 0 or 1 a falling or rising ramp). Its
	 * two corners are PolyBLAMP'd; stateless, so it follows sync exactly.
	 */
	private static float bandlimitedTriangle(final float p, final float dt, final float pw) {
		final float val = p < pw ? -1f + 2f * p / pw : 1f - 2f * (p - pw) / (1f - pw);
		// dt 0 (stopped: ring amount 0, pitch modulated to zero) gave 0 · ∞ = NaN below
		if (dt >= 0.5f || dt <= 0f) return val;
		// slope change at the corners, per sample: up by 2/(pw(1-pw)) at 0, down by as much at pw
		final float bend = 2f * dt / (pw * (1f - pw));
		final float invDt = 1f / dt;
		return val + bend * (polyBlamp(cycleDistance(p, 0f) * invDt, dt) - polyBlamp(cycleDistance(p, pw) * invDt, dt));
	}

	/** shortest half of a bent sine, in samples (4 until 2026-12-18: Shape
	 * lost a third of its travel by C7; 2 aliases a little more up there) */
	private static final float SINE_BEND_MIN_SAMPLES = 2f;
	private static final float TWO_PI = (float) (2 * Math.PI);

	/**
	 * Phase-distorted sine (CZ style): the cycle runs from trough to peak in
	 * {@code pw} of the period and back in the rest, the bends sitting at the
	 * peaks, where the slope is zero. 0.5: the plain sine, as before.
	 */
	private static float distortedSine(final float p, final float dt, float pw) {
		// neither half shorter than SINE_BEND_MIN_SAMPLES: a steeper half-cosine aliases like a raw edge
		final float minHalf = SINE_BEND_MIN_SAMPLES * dt;
		float u = p + 0.25f;
		if (u >= 1f) u -= 1f;
		// the plain sine (also where the limit leaves no room to bend): no divisions
		if (minHalf >= 0.5f || pw == 0.5f) return cos2Pi(u - 0.5f);
		if (pw < minHalf) pw = minHalf;
		else if (pw > 1f - minHalf) pw = 1f - minHalf;
		// x = q - 0.5 of the warped phase q: -cos(2πq) = cos(2πx)
		final float x = u < pw ? 0.5f * u / pw - 0.5f : 0.5f * (u - pw) / (1f - pw);
		return cos2Pi(x);
	}

	/**
	 * cos(2πx) for x in -0.5..0.5, Taylor to x⁸ on a quarter cycle (error
	 * below 3e-6; ~-106 dB with the float phase): Math.sin / Math.cos cost the Pi 3B ~5 points
	 * of load with six voices on both oscillators.
	 */
	private static float cos2Pi(final float x) {
		float a = x < 0f ? -x : x;
		float sign = 1f;
		if (a > 0.25f) {
			a = 0.5f - a;
			sign = -1f;
		}
		final float y = TWO_PI * a;
		final float z = y * y;
		return sign * (1f + z * (-0.5f + z * (1f / 24f + z * (-1f / 720f + z * (1f / 40320f)))));
	}

	/**
	 * Double saw: the saw plus a copy of itself {@code pw - 0.5} of a cycle
	 * later (0.5: the plain saw; at the ends an octave saw), levelled to the
	 * plain saw's RMS: the copy's correlation with it is 1 - 6d(1-d).
	 */
	private static float doubleSaw(final float p, final float dt, final float pw) {
		final float d = pw - 0.5f;
		if (d == 0f) return bandlimitedSaw(p, dt);
		float p2 = p + d;
		if (p2 >= 1f) p2 -= 1f;
		else if (p2 < 0f) p2 += 1f;
		final float ad = d < 0f ? -d : d;
		final float corr = 1f - 6f * ad * (1f - ad);
		final float gain = 0.5f / (float) Math.sqrt(0.5f * (1f + corr));
		return (bandlimitedSaw(p, dt) + bandlimitedSaw(p2, dt)) * gain;
	}

	/**
	 * Generate one sample for the current waveform selection.
	 * waveSel: 0..1 — 0..0.25 sine, 0.25..0.5 triangle, 0.5..0.75 saw, else pulse.
	 * {@code pw} shapes every wave, 0.5 being the plain one: pulse width,
	 * triangle skew, sine phase distortion, double-saw offset.
	 */
	private static float generateSample(final float waveSel, final float p, final float dt, final float pw) {
		if (waveSel < 0.25f) {
			return distortedSine(p, dt, pw);
		} else if (waveSel < 0.5f) {
			return bandlimitedTriangle(p, dt, pw);
		} else if (waveSel < 0.75f) {
			return doubleSaw(p, dt, pw);
		} else {
			return bandlimitedPulse(p, dt, pw);
		}
	}

	/**
	 * Sub oscillator: triangle, saw or square ({@code w}: {@link P#OSC_SUB_WAVE},
	 * {@link P#OSC2_SUB_WAVE}) at 1/N of the oscillator's frequency
	 * ({@link #subDivisor}), {@code p} its phase, {@code dt} its own phase increment. Saw and square are PolyBLEP'd like
	 * the main ones (a naive square added 10-14 dB of aliasing in the audible
	 * band); the triangle's corners alias little at sub pitches.
	 */
	private static float generateSubSample(final float p, final float dt, final float w) {
		if (w < .25f) {
			// Triangle: rising 0..0.5, falling 0.5..1
			return p < 0.5f ? (4f*p - 1f) : (3f - 4f*p);
		} else if (w < .75f) {
			return bandlimitedSaw(p, dt);
		} else {
			return bandlimitedPulse(p, dt, 0.5f);
		}
	}

	// --- Band-limited hard sync (OSC 2) ---

	/** 1 if {@code a > b}, else 0, without a branch */
	private static float above(final float a, final float b) {
		return Float.floatToRawIntBits(b - a) >>> 31;
	}

	/** the wave without its own PolyBLEP / PolyBLAMP: the steps and corners as drawn */
	private static float naiveSample(final float waveSel, final float p, final float dt, final float pw) {
		// the sine has none; its bends depend on dt
		return waveSel < 0.25f ? distortedSine(p, dt, pw) : generateSample(waveSel, p, 0f, pw);
	}

	/** phase step for a slope, one-sided (sine and triangle are continuous) */
	private static final float SLOPE_H = 1f / 1024f;

	/**
	 * A reset of OSC 2's phase {@code p} (at sample n) to 0, {@code e} of a
	 * sample after sample n: the residuals for samples n−1..n+2 in
	 * {@link #syncC0}..{@link #syncC3}. The step and slope change of the
	 * naive wave, band-limited, minus what {@link #generateSample} does by
	 * itself near its own edges and corners, which the reset moves: before
	 * the reset it smooths an edge still to come that now never comes, after
	 * it one at phase 0 (where the reset is) and any just before it.
	 */
	private void syncReset(final float waveSel, final float p, final float dt, final float pw, final float e) {
		syncC0 = 0f;
		syncC1 = 0f;
		syncC2 = 0f;
		syncC3 = 0f;
		final float dts = Math.max(dt, 1e-6f);
		// OSC 2's phase at the reset, past its own wrap if that comes first
		float pe = p + e * dt;
		pe -= (int) pe;
		final float jump = naiveSample(waveSel, 0f, dt, pw) - naiveSample(waveSel, pe, dt, pw);
		if (waveSel < 0.5f) {
			// sine, triangle: the slope changes too
			float pb = pe - SLOPE_H;
			pb += 1f - (int) (pb + 1f);
			final float slopeAfter = naiveSample(waveSel, SLOPE_H, dt, pw) - naiveSample(waveSel, 0f, dt, pw);
			final float slopeBefore = naiveSample(waveSel, pe, dt, pw) - naiveSample(waveSel, pb, dt, pw);
			addSyncReset(jump, (slopeAfter - slopeBefore) * (dt / SLOPE_H), e);
			if (waveSel >= 0.25f && dt > 0f && dt < 0.5f) {
				// the triangle's corners (bandlimitedTriangle)
				final float bend = 2f * dt / (pw * (1f - pw));
				ownCorner(0f, bend, p, dts, e);
				ownCorner(pw, -bend, p, dts, e);
			}
		}
		else {
			addSyncReset(jump, 0f, e);
			if (waveSel < 0.75f) {
				// (double) saw: its edges (doubleSaw)
				final float d = pw - 0.5f;
				if (d == 0f) {
					ownEdge(0f, -2f, p, dts, e);
				}
				else {
					final float ad = d < 0f ? -d : d;
					final float corr = 1f - 6f * ad * (1f - ad);
					final float g = -1f / (float) Math.sqrt(0.5f * (1f + corr));
					ownEdge(0f, g, p, dts, e);
					ownEdge(d > 0f ? 1f - d : -d, g, p, dts, e);
				}
			}
			else {
				// pulse (bandlimitedPulse)
				ownEdge(0f, 2f, p, dts, e);
				ownEdge(pw, -2f, p, dts, e);
			}
		}
	}

	/**
	 * Puts right what the PolyBLEP of one of the wave's own edges, at phase
	 * {@code phi}, step {@code jump}, does near a reset. Times in samples
	 * after sample n; edges more than two samples off add nothing.
	 */
	private void ownEdge(final float phi, final float jump, final float p, final float dt, final float e) {
		// on the running phase: the edge's next time
		float df = phi - p;
		df += 1f - (int) (df + 1f);
		final float t = df / dt;
		final float never = above(t, e); // after the reset: it never comes
		syncC0 -= never * jump * stepTail(t + 1f);
		syncC1 -= never * jump * stepTail(t);
		// before the reset it did come: its tail goes on after it
		syncC2 -= (1f - never) * jump * stepTail(1f - t);
		syncC3 -= (1f - never) * jump * stepTail(2f - t);
		// on the phase from 0 at the reset: phase 0 is the reset itself
		final float later = above(phi, 0f);
		final float tr = e + phi / dt;
		syncC0 += later * jump * stepTail(tr + 1f);
		syncC1 += later * jump * stepTail(tr);
		// and its time before the reset never was
		final float tp = e - later * (1f - phi) / dt;
		syncC2 += jump * stepTail(1f - tp);
		syncC3 += jump * stepTail(2f - tp);
	}

	/** {@link #ownEdge} for a corner of the triangle: the slope changes by
	 * {@code bend} per sample at {@code phi}. */
	private void ownCorner(final float phi, final float bend, final float p, final float dt, final float e) {
		float df = phi - p;
		df += 1f - (int) (df + 1f);
		final float t = df / dt;
		final float never = above(t, e);
		syncC0 -= never * bend * rampTail(t + 1f);
		syncC1 -= never * bend * rampTail(t);
		syncC2 += (1f - never) * bend * rampTail(1f - t);
		syncC3 += (1f - never) * bend * rampTail(2f - t);
		final float later = above(phi, 0f);
		final float tr = e + phi / dt;
		syncC0 += later * bend * rampTail(tr + 1f);
		syncC1 += later * bend * rampTail(tr);
		final float tp = e - later * (1f - phi) / dt;
		syncC2 -= bend * rampTail(1f - tp);
		syncC3 -= bend * rampTail(2f - tp);
	}

	/** the sub's divisor from {@link P#OSC_SUB_DIVIDE} / {@link P#OSC2_SUB_DIVIDE}: 2, 3, 4 or 5
	 * (−1 oct, ÷3, −2 oct, ÷5) */
	private int subDivisor() {
		// clamped: a raw value past 0..1 would divide by zero below
		return 2 + Math.max(0, Math.min(3, Math.round(P.VAL[paramSubDivide] * 3f)));
	}

	// --- IOscillator: per-sample variants (used by USE_BUFFER_PATH=false fallback) ---

	@Override
	public float processSample1st(final int sampleNo, final float volume,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		// Glide
		if (effectiveFrequency != targetFrequency) {
			if (effectiveFrequency < targetFrequency) effectiveFrequency += glideStepSize;
			else effectiveFrequency -= glideStepSize;
			if (Math.abs(effectiveFrequency - targetFrequency) < glideStepSize) {
				effectiveFrequency = targetFrequency;
			}
		}
		// Compute frequency with all modulation sources
		final float lfoVal = lfo.bufferedValueAt(sampleNo);
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float pitchModLfo = 1 - lfoVal*modAmount*P.VALXC[paramModPitch];
		final float pitchModEnv = modEnvelope.outValue * P.VALXC[paramModEnv1Pitch]
				+ env2.outValue * P.VALXC[paramModEnv2Pitch]
				+ P.CHANNEL_PRESSURE * P.VALXC[paramModPressPitch];
		final float freq = effectiveFrequency * (pitchModLfo + pitchModEnv) * P.PITCH_BEND_FACTOR;
		final float dt = safeDt(freq / P.SAMPLE_RATE_HZ);
		// Compute pulse width with all modulation
		final float pwBase = P.VAL[paramOscPW];
		final float pwMod = lfoVal*modAmount*P.VALXC[paramModPW]
				+ modEnvelope.outValue * P.VALC[paramModEnv1PW]
				+ env2.outValue * P.VALC[paramModEnv2PW];
		final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
		// Wave selection from knob
		final float waveSel = P.VAL[paramOscWave];
		final float val = generateSample(waveSel, phase, dt, pw);
		// Sub-osc
		float subS = 0f;
		final int subN = subDivisor();
		subCount %= subN;
		if (P.IS[paramSubVolume]) {
			final float invN = 1f / subN;
			subS = generateSubSample((subCount + phase) * invN, dt * invN, P.VAL[paramSubWave]) * P.VAL[paramSubVolume];
		}
		am_buffer[sampleNo] = val + subS;
		// Advance phase
		phase += dt;
		if (phase >= 1f) {
			phase -= 1f;
			syncOnFrameBuffer[sampleNo] = true;
			syncFrac[sampleNo] = phase / dt;
			// the sub's divider counts OSC 1's cycles
			if (++subCount >= subN) subCount = 0;
		} else {
			syncOnFrameBuffer[sampleNo] = false;
		}
		return val * volume + subS * subGain;
	}

	@Override
	public float processSample2nd(final int sampleNo, final float volume,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer, final EnvADSR modEnvelope) {
		// ring mod depth: OSC 2 crossfades into OSC 1 × OSC 2 (see processBuffer2nd)
		final float ring = FastCalc.ensureRange(P.VAL[P.OSC2_AM] + modEnvelope.outValue*P.VALC[P.MOD_ENV1_AM_AMOUNT], 0, 1);
		if (effectiveFrequency != targetFrequency) {
			if (effectiveFrequency < targetFrequency) effectiveFrequency += glideStepSize;
			else effectiveFrequency -= glideStepSize;
			if (Math.abs(effectiveFrequency - targetFrequency) < glideStepSize) {
				effectiveFrequency = targetFrequency;
			}
		}
		final float lfoVal = lfo.bufferedValueAt(sampleNo);
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float pitchModLfo = 1 - lfoVal*modAmount*P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv = modEnvelope.outValue * P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		// Pitch 2: octaves (P.PITCH2_OCTAVES)
		final float pitch2 = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal+1)*modAmount*0.5f*P.VALXC[paramModPitch])
				+ modEnvelope.outValue * P.VALXC[paramModEnv1Pitch]
				+ env2.outValue * P.VALXC[paramModEnv2Pitch]
				+ P.CHANNEL_PRESSURE * P.VALXC[paramModPressPitch]));
		final float freq = effectiveFrequency * (pitchModLfo + pitchModEnv) * P.PITCH_BEND_FACTOR * pitch2;
		final float dt = safeDt(freq / P.SAMPLE_RATE_HZ);
		final float pwBase = P.VAL[paramOscPW];
		final float pwMod = lfoVal*modAmount*P.VALXC[paramModPW]
				+ modEnvelope.outValue * P.VALC[paramModEnv1PW]
				+ env2.outValue * P.VALC[paramModEnv2PW];
		final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
		final float waveSel = P.VAL[paramOscWave];
		float val = generateSample(waveSel, phase, dt, pw);
		final int subN = subDivisor();
		subCount %= subN;
		float subS = 0f;
		if (P.IS[paramSubVolume]) {
			if (P.IS[P.OSC2_SYNC]) {
				if (syncStep == 0f) startSubSync((subCount + phase + subShift) % subN);
				fitSubSync(subN);
				subS = nextSyncedSub(syncOnFrameBuffer[sampleNo], subN, P.VAL[paramSubWave]);
			}
			else {
				if (syncStep != 0f) endSubSync(subCount + phase, subN);
				subS = generateSubSample((subCount + phase + subShift) % subN / subN, dt / subN, P.VAL[paramSubWave]);
			}
		}
		final boolean sync = P.IS[P.OSC2_SYNC];
		followSyncLag(sync);
		if (sync) {
			// as in processBuffer2nd
			val += syncPendA;
			syncPendA = syncPendB;
			syncPendB = 0f;
			if (syncOnFrameBuffer[sampleNo]) {
				final float e = syncEdgeAfter(sampleNo);
				syncReset(waveSel, phase, dt, pw, e);
				syncHeld += syncC0;
				val += syncC1;
				syncPendA += syncC2;
				syncPendB += syncC3;
				phase = (1f - e) * dt - dt;
			}
			final float late = syncHeld;
			syncHeld = val;
			val = late;
		}
		syncLastRaw = val;
		phase += dt;
		if (phase >= 1f) {
			phase -= 1f;
			if (++subCount >= subN) subCount = 0;
		}
		return val * (1 + ring*(am_buffer[sampleNo] - 1)) * volume
				+ subS * P.VAL[paramSubVolume] * subGain;
	}

	// --- IOscillator: buffer-rate variants (used by USE_BUFFER_PATH=true, the default) ---

	public void processBuffer1st(final int nframes, final float vol,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer,
			final float[] modEnvBuf, final float[] outBuf) {
		// Hoist all P.* reads at chunk boundary.
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv1Depth = P.VALXC[paramModEnv1Pitch];
		final float pitchModEnv2Depth = P.VALXC[paramModEnv2Pitch];
		final float pitchModPressDepth = P.VALXC[paramModPressPitch];
		final float pitchModKeyDepth = P.VALXC[isBase ? P.MOD_KEY_PITCH1_AMOUNT : P.MOD_KEY_PITCH2_AMOUNT];
		final float channelPressure = P.CHANNEL_PRESSURE;
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float pwLfo2 = mod2Amount * P.VALXC[isBase ? P.MOD_LFO2_PW1_AMOUNT : P.MOD_LFO2_PW2_AMOUNT] * lfo2Val + tmv * P.VALXC[isBase ? P.MOD_TURING_PW1_AMOUNT : P.MOD_TURING_PW2_AMOUNT];
		final float pwBase = P.VAL[paramOscPW];
		final float pwLfoDepth = P.VALXC[paramModPW];
		final float pwModEnv1Depth = P.VALC[paramModEnv1PW];
		final float pwModEnv2Depth = P.VALC[paramModEnv2PW];
		final float pwModPressDepth = P.VALXC[isBase ? P.MOD_PRESS_PW1_AMOUNT : P.MOD_PRESS_PW2_AMOUNT];
		final float pwModKeyDepth   = P.VALXC[isBase ? P.MOD_KEY_PW1_AMOUNT   : P.MOD_KEY_PW2_AMOUNT];
		final float pwModVelDepth   = P.VALXC[isBase ? P.MOD_VEL_PW1_AMOUNT   : P.MOD_VEL_PW2_AMOUNT];
		final float pwModWheelDepth = P.VALXC[isBase ? P.MOD_WHEEL_PW1_AMOUNT  : P.MOD_WHEEL_PW2_AMOUNT];
		final float pitchWheelDepth = P.VALXC[isBase ? P.MOD_WHEEL_PITCH1_AMOUNT : P.MOD_WHEEL_PITCH2_AMOUNT];
		final float waveSel = P.VAL[paramOscWave];
		final float env2Val = env2.outValue;
		final float kn = keyNorm;
		final float nv = noteVelocity;
		final float wh = P.VAL[P.MOD_WHEEL];
		final boolean subOn = P.IS[paramSubVolume];
		final float subVol = subOn ? P.VAL[paramSubVolume] : 0f;
		final float subWave = P.VAL[paramSubWave];
		final int subN = subDivisor();
		final float invN = 1f / subN;
		final float sg = subGain;
		// Drift: one step of the slow random walk per chunk, applied as a ratio to phase increment.
		driftValue = driftValue * DRIFT_POLE + (driftRng.nextFloat() - 0.5f) * DRIFT_STEP;
		final float driftRatio = 1f + driftValue;

		float effFreq = effectiveFrequency;
		float p = phase;
		// a smaller divisor since the last buffer: back into 0..N−1
		int sc = subCount % subN;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		final float invSampleRate = 1f / P.SAMPLE_RATE_HZ;

		for (int sampleNo=0; sampleNo<nframes; sampleNo++) {
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			final float modEnvVal = modEnvBuf[sampleNo];
			final float pitchModLfo = 1 - lfoVal*modAmount*pitchDepth - pitchLfo2;
			final float pitchModEnv = modEnvVal*pitchModEnv1Depth + env2Val*pitchModEnv2Depth
					+ channelPressure*pitchModPressDepth + kn*pitchModKeyDepth + wh*pitchWheelDepth;
			final float freq = effFreq * (pitchModLfo + pitchModEnv) * pitchBend;
			final float dt = safeDt(freq * invSampleRate * driftRatio);
			final float pwMod = lfoVal*modAmount*pwLfoDepth + modEnvVal*pwModEnv1Depth + env2Val*pwModEnv2Depth
					+ channelPressure*pwModPressDepth + kn*pwModKeyDepth + nv*pwModVelDepth + wh*pwModWheelDepth
					+ pwLfo2;
			final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
			final float val = generateSample(waveSel, p, dt, pw);
			float subS = 0f;
			if (subOn) {
				subS = generateSubSample((sc + p) * invN, dt * invN, subWave) * subVol;
			}
			// the sub is part of the ring carrier, but it joins the voice after
			// the OSC 1·2 mix, so it stays at full mix to OSC 2
			am_buffer[sampleNo] = val + subS;
			outBuf[sampleNo] = val * vol + subS * sg;
			p += dt;
			if (p >= 1f) {
				p -= 1f;
				syncOnFrameBuffer[sampleNo] = true;
				syncFrac[sampleNo] = p / dt;
				// the sub's divider counts OSC 1's cycles
				if (++sc >= subN) sc = 0;
			} else {
				syncOnFrameBuffer[sampleNo] = false;
			}
		}
		effectiveFrequency = effFreq;
		phase = p;
		subCount = sc;
	}

	public void processBuffer2nd(final int nframes, final float vol,
			final boolean[] syncOnFrameBuffer, final float[] am_buffer,
			final float[] modEnvBuf, final float[] outBuf) {
		// Hoist
		final float pitchBend = P.PITCH_BEND_FACTOR;
		final float pitchDepth = P.VALXC[P.MOD_PITCH_AMOUNT];
		final float pitchModEnv1Depth = P.VALXC[P.MOD_ENV1_PITCH_AMOUNT];
		final float pitch2Depth = P.VALXC[paramModPitch];
		final float pitch2ModEnv1Depth = P.VALXC[paramModEnv1Pitch];
		final float pitch2ModEnv2Depth = P.VALXC[paramModEnv2Pitch];
		final float pitch2ModPressDepth = P.VALXC[paramModPressPitch];
		final float pitch2ModKeyDepth = P.VALXC[P.MOD_KEY_PITCH2_AMOUNT];
		final float pitch2WheelDepth  = P.VALXC[P.MOD_WHEEL_PITCH2_AMOUNT];
		final float channelPressure = P.CHANNEL_PRESSURE;
		final float wh = P.VAL[P.MOD_WHEEL];
		final float modAmount = P.MOD_AMOUNT_COMBINED;
		final float ampModAmount = P.VALC[P.MOD_ENV1_AM_AMOUNT];
		final float lfoRingAmt = P.VALXC[P.MOD_LFO_RING_AMOUNT];
		// LFO 2: its amount times each depth, hoisted
		final float mod2Amount = P.MOD2_AMOUNT_COMBINED;
		// LFO 2 runs at control rate: one value per block, folded into the hoisted terms
		final float lfo2Val = lfo2.bufferedValueAt(0);
		final float tmv = P.TURING_VOICE; // Turing machine: control rate as LFO 2
		final float lfo2RingDepth = P.VALXC[P.MOD_LFO2_RING_AMOUNT];
		final float ringLfo2 = mod2Amount * lfo2RingDepth * lfo2Val + tmv * P.VALXC[P.MOD_TURING_RING_AMOUNT];
		final float pitchLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PITCH_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PITCH_AMOUNT];
		final float pitch2Lfo2Half = mod2Amount * 0.5f * P.VALXC[P.MOD_LFO2_PITCH2_AMOUNT] * (lfo2Val + 1) + 0.5f * P.VALXC[P.MOD_TURING_PITCH2_AMOUNT] * (tmv + 1);
		final float pwLfo2 = mod2Amount * P.VALXC[P.MOD_LFO2_PW2_AMOUNT] * lfo2Val + tmv * P.VALXC[P.MOD_TURING_PW2_AMOUNT];
		final float env2RingAmt = P.VALXC[P.MOD_ENV2_RING_AMOUNT];
		final float pressRingAmt = P.VALXC[P.MOD_PRESS_RING_AMOUNT];
		final float keyRingAmt = P.VALXC[P.MOD_KEY_RING_AMOUNT];
		final float velRingAmt = P.VALXC[P.MOD_VEL_RING_AMOUNT];
		final float wheelRingAmt = P.VALXC[P.MOD_WHEEL_RING_AMOUNT];
		final float pwModWheelDepth = P.VALXC[P.MOD_WHEEL_PW2_AMOUNT];
		final float osc2AmBase = P.VAL[P.OSC2_AM];
		final boolean osc2SyncIs = P.IS[P.OSC2_SYNC];
		final float pwBase = P.VAL[paramOscPW];
		final float pwLfoDepth = P.VALXC[paramModPW];
		final float pwModEnv1Depth = P.VALC[paramModEnv1PW];
		final float pwModEnv2Depth = P.VALC[paramModEnv2PW];
		final float pwModPressDepth = P.VALXC[P.MOD_PRESS_PW2_AMOUNT];
		final float pwModKeyDepth   = P.VALXC[P.MOD_KEY_PW2_AMOUNT];
		final float pwModVelDepth   = P.VALXC[P.MOD_VEL_PW2_AMOUNT];
		final float waveSel = P.VAL[paramOscWave];
		final float env2Val = env2.outValue;
		final float kn = keyNorm;
		final float nv = noteVelocity;

		final float subVol = P.VAL[paramSubVolume];
		final boolean subOn = P.IS[paramSubVolume];
		final float subWave = P.VAL[paramSubWave];
		final int subN = subDivisor();
		final float invN = 1f / subN;
		final float sg = subGain;
		final boolean subSynced = subOn && osc2SyncIs;
		final boolean subFree = subOn && !osc2SyncIs;

		float effFreq = effectiveFrequency;
		float p = phase;
		int sc = subCount % subN;
		if (subSynced) {
			if (syncStep == 0f) startSubSync((sc + p + subShift) % subN);
			fitSubSync(subN);
		}
		else if (syncStep != 0f) {
			endSubSync(sc + p, subN);
		}
		final float shift = subShift % subN;
		final float targetFreq = targetFrequency;
		final float glide = glideStepSize;
		final float invSampleRate = 1f / P.SAMPLE_RATE_HZ;
		followSyncLag(osc2SyncIs);
		float held = syncHeld, pendA = syncPendA, pendB = syncPendB, raw = syncLastRaw;

		for (int sampleNo=0; sampleNo<nframes; sampleNo++) {
			final float modEnvVal = modEnvBuf[sampleNo];
			final float lfoVal = lfo.bufferedValueAt(sampleNo);
			// ring mod depth: 0 plain OSC 2, 1 OSC 1 × OSC 2, AM between
			final float ring = FastCalc.ensureRange(osc2AmBase
					+ lfoVal*modAmount*lfoRingAmt
					+ modEnvVal*ampModAmount
					+ env2Val*env2RingAmt
					+ channelPressure*pressRingAmt
					+ kn*keyRingAmt
					+ nv*velRingAmt
					+ wh*wheelRingAmt
					+ ringLfo2, 0, 1);
			if (effFreq != targetFreq) {
				if (effFreq < targetFreq) effFreq += glide;
				else effFreq -= glide;
				if (Math.abs(effFreq - targetFreq) < glide) effFreq = targetFreq;
			}
			final float pitchModLfo = 1 - lfoVal*modAmount*pitchDepth - pitchLfo2;
			final float pitchModEnv = modEnvVal*pitchModEnv1Depth;
			// Pitch 2: octaves (P.PITCH2_OCTAVES)
			final float pitch2 = FastCalc.exp2Pitch(P.PITCH2_OCTAVES * (((lfoVal+1)*modAmount*0.5f*pitch2Depth) + pitch2Lfo2Half
					+ modEnvVal*pitch2ModEnv1Depth + env2Val*pitch2ModEnv2Depth
					+ channelPressure*pitch2ModPressDepth + kn*pitch2ModKeyDepth + wh*pitch2WheelDepth));
			final float freq = effFreq * (pitchModLfo + pitchModEnv) * pitchBend * pitch2;
			final float dt = safeDt(freq * invSampleRate);
			final float pwMod = lfoVal*modAmount*pwLfoDepth + modEnvVal*pwModEnv1Depth + env2Val*pwModEnv2Depth
					+ channelPressure*pwModPressDepth + kn*pwModKeyDepth + nv*pwModVelDepth + wh*pwModWheelDepth
					+ pwLfo2;
			final float pw = FastCalc.ensureRange(pwBase + pwMod, 0.05f, 0.95f);
			float val = generateSample(waveSel, p, dt, pw);
			float subS = 0f;
			if (subFree) {
				float pos = sc + p + shift;
				if (pos >= subN) pos -= subN;
				subS = generateSubSample(pos * invN, dt * invN, subWave) * subVol;
			}
			else if (subSynced) {
				subS = nextSyncedSub(syncOnFrameBuffer[sampleNo], subN, subWave) * subVol;
			}
			if (osc2SyncIs) {
				// one sample late: the reset's step is smoothed on both sides
				val += pendA;
				pendA = pendB;
				pendB = 0f;
				if (syncOnFrameBuffer[sampleNo]) {
					final float e = syncEdgeAfter(sampleNo);
					syncReset(waveSel, p, dt, pw, e);
					held += syncC0;
					val += syncC1;
					pendA += syncC2;
					pendB += syncC3;
					// from 0 at the reset, 1 − e of a sample before the next one
					p = (1f - e) * dt - dt;
				}
				final float late = held;
				held = val;
				val = late;
			}
			raw = val;
			// the sub joins after the ring and the OSC 1·2 mix: a steady low end
			outBuf[sampleNo] = val * (1 + ring*(am_buffer[sampleNo] - 1)) * vol + subS * sg;
			p += dt;
			if (p >= 1f) {
				p -= 1f;
				// the sub's divider counts OSC 2's cycles
				if (++sc >= subN) sc = 0;
			}
		}
		effectiveFrequency = effFreq;
		phase = p;
		subCount = sc;
		syncHeld = held;
		syncPendA = pendA;
		syncPendB = pendB;
		syncLastRaw = raw;
	}
}
