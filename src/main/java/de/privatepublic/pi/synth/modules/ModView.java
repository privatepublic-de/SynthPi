package de.privatepublic.pi.synth.modules;

import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.fx.MultiModeFilter;
import de.privatepublic.pi.synth.modules.mod.LFO;

/**
 * Where modulation puts the controls right now, for the live marks of the web
 * UI (modview.js): read from the engine by P's display timer ({@link P#VIEW_HZ}
 * times a second), never by the audio thread. The values are read while the engine
 * runs on (a mark may mix two neighbouring chunks: fine for a display).
 *
 * The laws are the engine's, worked out again here from the sources and the
 * matrix depths: a change of how a target sums its column (oscillators,
 * AnalogSynthVoice, MultiModeFilter, LFO, the delays) belongs here too.
 *
 * One voice is shown: the newest held one, else the newest still sounding.
 * An LFO faster than {@link #FAST_HZ} would only alias at thirty values a second:
 * the mark takes its middle, the range shows how far it goes.
 */
public final class ModView {

	private ModView() {}

	/** /command/modview=off|on: for A/B measurements on the Pi. Not stored. */
	public static volatile boolean ENABLED = true;
	/** The engine that plays (not the warm-up's). */
	static volatile AnalogSynth engine;

	private static final float FAST_HZ = 10f; // three looks a cycle
	private static final float NEUTRAL = 0.004f; // as modsources.js
	/** a move smaller than this isn't sent: below a pixel on the Pi */
	private static final float STEPS = 250f;

	// sources, in the matrix's row order (matrix.js)
	private static final int LFO1 = 0, LFO2 = 1, ENV1 = 2, ENV2 = 3, WHEEL = 4, PRESS = 5, VEL = 6, KEY = 7, TURING = 8, SOURCES = 9;
	// targets: the matrix's column numbers (0 Pitch All has no control; 19, 20 are read at note-on / off only)
	private static final int PITCH2 = 1, PW1 = 2, WAVE1 = 4, CUT1 = 6, NOISE = 8, RING = 9, DELAY = 10,
			DEPTH1 = 11, RATE1 = 12, MIX = 13, VOL = 14, DEPTH2 = 15, RATE2 = 16, RES1 = 17, COLUMNS = 19;

	/** [source][column]: the depth's parameter, -1 = no such routing */
	private static final int[][] DEPTH = {
		{ -1, P.MOD_PITCH2_AMOUNT, P.MOD_PW1_AMOUNT, P.MOD_PW2_AMOUNT, P.MOD_WAVE1_AMOUNT, P.MOD_WAVE2_AMOUNT,
			P.MOD_FILTER1_AMOUNT, P.MOD_FILTER2_AMOUNT, P.MOD_LFO_NOISE_AMOUNT, P.MOD_LFO_RING_AMOUNT, P.MOD_DELAY_TIME_AMOUNT,
			-1, P.MOD_LFO_LFORATE_AMOUNT, P.MOD_LFO_OSC2VOL_AMOUNT, P.MOD_VOL_AMOUNT, P.MOD_LFO_LFO2AMT_AMOUNT, P.MOD_LFO_LFO2RATE_AMOUNT,
			P.MOD_LFO_RES1_AMOUNT, P.MOD_LFO_RES2_AMOUNT },
		{ -1, P.MOD_LFO2_PITCH2_AMOUNT, P.MOD_LFO2_PW1_AMOUNT, P.MOD_LFO2_PW2_AMOUNT, P.MOD_LFO2_WAVE1_AMOUNT, P.MOD_LFO2_WAVE2_AMOUNT,
			P.MOD_LFO2_FILTER1_AMOUNT, P.MOD_LFO2_FILTER2_AMOUNT, P.MOD_LFO2_NOISE_AMOUNT, P.MOD_LFO2_RING_AMOUNT, P.MOD_LFO2_DELAY_AMOUNT,
			P.MOD_LFO2_LFOAMT_AMOUNT, P.MOD_LFO2_LFORATE_AMOUNT, P.MOD_LFO2_OSC2VOL_AMOUNT, P.MOD_LFO2_VOL_AMOUNT, -1, P.MOD_LFO2_LFO2RATE_AMOUNT,
			P.MOD_LFO2_RES1_AMOUNT, P.MOD_LFO2_RES2_AMOUNT },
		{ -1, P.MOD_ENV1_PITCH2_AMOUNT, P.MOD_ENV1_PW1_AMOUNT, P.MOD_ENV1_PW2_AMOUNT, P.MOD_ENV1_WAVE_AMOUNT, P.MOD_ENV1_WAVE2_AMOUNT,
			P.MOD_ENV1_FILTER1_AMOUNT, P.MOD_ENV1_FILTER2_AMOUNT, P.MOD_ENV1_NOISE_AMOUNT, P.MOD_ENV1_AM_AMOUNT, -1,
			P.MOD_ENV1_LFOAMT_AMOUNT, P.MOD_ENV1_LFORATE_AMOUNT, P.MOD_ENV1_OSC2VOL_AMOUNT, -1, P.MOD_ENV1_LFO2AMT_AMOUNT, P.MOD_ENV1_LFO2RATE_AMOUNT,
			P.MOD_ENV1_RES1_AMOUNT, P.MOD_ENV1_RES2_AMOUNT },
		{ -1, P.MOD_ENV2_PITCH2_AMOUNT, P.MOD_ENV2_PW1_AMOUNT, P.MOD_ENV2_PW2_AMOUNT, P.MOD_ENV2_WAVE1_AMOUNT, P.MOD_ENV2_WAVE2_AMOUNT,
			P.MOD_ENV2_FILTER_AMOUNT, P.MOD_ENV2_FILTER2_AMOUNT, P.MOD_ENV2_NOISE_AMOUNT, P.MOD_ENV2_RING_AMOUNT, -1,
			P.MOD_ENV2_LFOAMT_AMOUNT, P.MOD_ENV2_LFORATE_AMOUNT, P.MOD_ENV2_OSC2_VOL_AMOUNT, -1, P.MOD_ENV2_LFO2AMT_AMOUNT, P.MOD_ENV2_LFO2RATE_AMOUNT,
			P.MOD_ENV2_RES1_AMOUNT, P.MOD_ENV2_RES2_AMOUNT },
		{ -1, P.MOD_WHEEL_PITCH2_AMOUNT, P.MOD_WHEEL_PW1_AMOUNT, P.MOD_WHEEL_PW2_AMOUNT, P.MOD_WHEEL_WAVE1_AMOUNT, P.MOD_WHEEL_WAVE2_AMOUNT,
			P.MOD_WHEEL_FILTER1_AMOUNT, P.MOD_WHEEL_FILTER2_AMOUNT, P.MOD_WHEEL_NOISE_AMOUNT, P.MOD_WHEEL_RING_AMOUNT, P.MOD_WHEEL_DELAY_AMOUNT,
			P.MOD_WHEEL_LFOAMT_AMOUNT, P.MOD_WHEEL_LFORATE_AMOUNT, P.MOD_WHEEL_OSC2VOL_AMOUNT, P.MOD_WHEEL_VOL_AMOUNT, P.MOD_WHEEL_LFO2AMT_AMOUNT, P.MOD_WHEEL_LFO2RATE_AMOUNT,
			P.MOD_WHEEL_RES1_AMOUNT, P.MOD_WHEEL_RES2_AMOUNT },
		{ -1, P.MOD_PRESS_PITCH2_AMOUNT, P.MOD_PRESS_PW1_AMOUNT, P.MOD_PRESS_PW2_AMOUNT, P.MOD_PRESS_WAVE1_AMOUNT, P.MOD_PRESS_WAVE2_AMOUNT,
			P.MOD_PRESS_FILTER_AMOUNT, P.MOD_PRESS_FILTER2_AMOUNT, P.MOD_PRESS_NOISE_AMOUNT, P.MOD_PRESS_RING_AMOUNT, P.MOD_PRESS_DELAY_AMOUNT,
			P.MOD_PRESS_LFOAMT_AMOUNT, P.MOD_PRESS_LFO_AMOUNT, P.MOD_PRESS_OSC2VOL_AMOUNT, -1, P.MOD_PRESS_LFO2AMT_AMOUNT, P.MOD_PRESS_LFO2RATE_AMOUNT,
			P.MOD_PRESS_RES1_AMOUNT, P.MOD_PRESS_RES2_AMOUNT },
		{ -1, -1, P.MOD_VEL_PW1_AMOUNT, P.MOD_VEL_PW2_AMOUNT, P.MOD_VEL_WAVE1_AMOUNT, P.MOD_VEL_WAVE2_AMOUNT,
			P.MOD_VEL_FILTER1_AMOUNT, P.MOD_VEL_FILTER2_AMOUNT, P.MOD_VEL_NOISE_AMOUNT, P.MOD_VEL_RING_AMOUNT, -1,
			P.MOD_VEL_LFOAMT_AMOUNT, -1, P.MOD_VEL_OSC2VOL_AMOUNT, -1, P.MOD_VEL_LFO2AMT_AMOUNT, -1,
			P.MOD_VEL_RES1_AMOUNT, P.MOD_VEL_RES2_AMOUNT },
		{ -1, P.MOD_KEY_PITCH2_AMOUNT, P.MOD_KEY_PW1_AMOUNT, P.MOD_KEY_PW2_AMOUNT, P.MOD_KEY_WAVE1_AMOUNT, P.MOD_KEY_WAVE2_AMOUNT,
			P.MOD_KEY_FILTER1_AMOUNT, P.MOD_KEY_FILTER2_AMOUNT, P.MOD_KEY_NOISE_AMOUNT, P.MOD_KEY_RING_AMOUNT, -1,
			P.MOD_KEY_LFOAMT_AMOUNT, P.MOD_KEY_LFORATE_AMOUNT, P.MOD_KEY_OSC2VOL_AMOUNT, -1, P.MOD_KEY_LFO2AMT_AMOUNT, P.MOD_KEY_LFO2RATE_AMOUNT,
			P.MOD_KEY_RES1_AMOUNT, P.MOD_KEY_RES2_AMOUNT },
		{ -1, P.MOD_TURING_PITCH2_AMOUNT, P.MOD_TURING_PW1_AMOUNT, P.MOD_TURING_PW2_AMOUNT, P.MOD_TURING_WAVE1_AMOUNT, P.MOD_TURING_WAVE2_AMOUNT,
			P.MOD_TURING_FILTER1_AMOUNT, P.MOD_TURING_FILTER2_AMOUNT, P.MOD_TURING_NOISE_AMOUNT, P.MOD_TURING_RING_AMOUNT, P.MOD_TURING_DELAY_AMOUNT,
			P.MOD_TURING_LFOAMT_AMOUNT, P.MOD_TURING_LFORATE_AMOUNT, P.MOD_TURING_OSC2VOL_AMOUNT, P.MOD_TURING_VOL_AMOUNT, P.MOD_TURING_LFO2AMT_AMOUNT, P.MOD_TURING_LFO2RATE_AMOUNT,
			P.MOD_TURING_RES1_AMOUNT, P.MOD_TURING_RES2_AMOUNT },
	};

	/** the additive controls of each oscillator, in AdditiveOscillator's order */
	private static final int[][] ADD = {
		{ P.OSC1_WAVE, P.OSC1_PULSE_WIDTH, P.ADD1_FORMANT, P.ADD1_FOCUS, P.ADD1_STRETCH, P.ADD1_COMB },
		{ P.OSC2_WAVE, P.OSC2_PULSE_WIDTH, P.ADD2_FORMANT, P.ADD2_FOCUS, P.ADD2_STRETCH, P.ADD2_COMB },
	};

	private static boolean routed(final int source, final int column) {
		final int ix = DEPTH[source][column];
		return ix >= 0 && Math.abs(P.VAL[ix] - 0.5f) > NEUTRAL;
	}

	private static boolean routed(final int column) {
		for (int s = 0; s < SOURCES; s++) if (routed(s, column)) return true;
		return false;
	}

	/** a depth as the engine reads it: Env 1 / 2 on the PW columns and Env 1 on
	 * the ring take the plain centred curve, everything else the quartic one */
	private static float depth(final int source, final int column) {
		final int ix = DEPTH[source][column];
		if (ix < 0) return 0f;
		final boolean plain = (column == PW1 || column == PW1 + 1) && (source == ENV1 || source == ENV2)
				|| column == RING && source == ENV1;
		return plain ? P.VALC[ix] : P.VALXC[ix];
	}

	/** One state of the sources (the LFOs and the Turing machine with their
	 * amount), or the low and high end of each for the ranges. */
	private static final class Sources {
		final float[] lo = new float[SOURCES], hi = new float[SOURCES];
		float amount1, amount2;

		void set(final int s, final float v) {
			lo[s] = hi[s] = v;
		}

		void set(final int s, final float l, final float h) {
			lo[s] = l;
			hi[s] = h;
		}

		/** lowest / highest sum of sources from..to in a column, in out */
		void sum(final int column, final int from, final int to, final float[] out) {
			float l = 0, h = 0;
			for (int s = from; s <= to; s++) {
				final float d = depth(s, column), a = lo[s] * d, b = hi[s] * d;
				l += Math.min(a, b);
				h += Math.max(a, b);
			}
			out[0] = l;
			out[1] = h;
		}
	}

	private static float clamp01(final float v) {
		return v > 0 ? (v < 1 ? v : 1) : 0; // NaN: 0
	}

	private static float root4(final float v) {
		return (float) Math.sqrt(Math.sqrt(Math.max(v, 0)));
	}

	private static AnalogSynthVoice shownVoice() {
		final AnalogSynth e = engine;
		return e == null ? null : e.newestVoice();
	}

	/** the sources as they are now; fast LFOs in their middle */
	private static void readLive(final Sources s, final AnalogSynthVoice v) {
		final float l1 = v.lfo(1).viewHz() > FAST_HZ ? v.lfo(1).viewMiddle() : v.lfo(1).bufferedValueAt(0);
		final float l2 = v.lfo(2).viewHz() > FAST_HZ ? v.lfo(2).viewMiddle() : v.lfo(2).bufferedValueAt(0);
		s.set(ENV1, v.env1Value());
		s.set(ENV2, v.env2Value());
		s.set(WHEEL, P.VAL[P.MOD_WHEEL]);
		s.set(PRESS, P.CHANNEL_PRESSURE);
		s.set(VEL, v.noteVelocity());
		s.set(KEY, v.keyNorm());
		s.set(TURING, v.turingValue());
		// the LFOs' amounts (AnalogSynthVoice.process), each also by the other LFO
		final float[] sum = new float[2];
		s.sum(DEPTH1, ENV1, TURING, sum);
		final float a1 = P.VAL[P.MOD_AMOUNT_BASE] + sum[0];
		s.sum(DEPTH2, ENV1, TURING, sum);
		final float a2 = P.VAL[P.LFO2_AMOUNT_BASE] + sum[0];
		s.amount1 = clamp01(a1 + l2 * clamp01(a2) * depth(LFO2, DEPTH1));
		s.amount2 = clamp01(a2 + l1 * clamp01(a1) * depth(LFO1, DEPTH2));
		s.set(LFO1, l1 * s.amount1);
		s.set(LFO2, l2 * s.amount2);
	}

	/** how far each source can go with the patch as it is */
	private static void readReach(final Sources s) {
		for (int i = ENV1; i <= VEL; i++) s.set(i, 0, 1);
		s.set(KEY, -1, 1);
		s.set(TURING, -1, 1);
		final float[] sum = new float[2];
		s.sum(DEPTH1, ENV1, TURING, sum);
		s.amount1 = clamp01(P.VAL[P.MOD_AMOUNT_BASE] + sum[1] + Math.abs(depth(LFO2, DEPTH1)));
		s.sum(DEPTH2, ENV1, TURING, sum);
		s.amount2 = clamp01(P.VAL[P.LFO2_AMOUNT_BASE] + sum[1] + Math.abs(depth(LFO1, DEPTH2)));
		s.set(LFO1, LFO.viewLow(P.VAL[P.MOD_LFO_TYPE]) * s.amount1, s.amount1);
		s.set(LFO2, LFO.viewLow(P.VAL[P.LFO2_TYPE]) * s.amount2, s.amount2);
	}

	/** writes "path:pos" or "path:low:high" entries, positions as the faders' 0..1 */
	private static final class Out {
		final StringBuilder b = new StringBuilder(160);
		final boolean range;
		private final int head;

		Out(final String path, final boolean range) {
			b.append(path).append('=');
			head = b.length();
			this.range = range;
		}

		private static float round(final float v) {
			return Math.round(clamp01(v) * STEPS) / STEPS;
		}

		void put(final int param, final float lo, final float hi) {
			final float l = round(lo), h = round(hi);
			if (range && l == h) return;
			if (b.length() > head) b.append(';');
			b.append(P.OSC_PATH[param]).append(':').append(l);
			if (range) b.append(':').append(h);
		}

		@Override
		public String toString() {
			return b.toString() + "\n";
		}
	}

	/** fader + column, the law of most targets */
	private static void plain(final Out out, final Sources s, final int column, final int param) {
		if (!routed(column)) return;
		final float[] sum = new float[2];
		s.sum(column, LFO1, TURING, sum);
		out.put(param, P.VAL[param] + sum[0], P.VAL[param] + sum[1]);
	}

	/** ExciterOscillator.trigger: Excite is read at note-on, so it has a range
	 * but no live mark. The global LFOs, the Turing machine, Wheel, Velocity
	 * and Key move it (not the envelopes or pressure), on the centred scale
	 * (VALC): half their sum in fader travel. */
	private static void excite(final Out out, final Sources s, final int column, final int param) {
		float lo = 0, hi = 0;
		boolean any = false;
		for (final int src : EXCITE_SOURCES) {
			if (!routed(src, column)) continue;
			any = true;
			final float d = depth(src, column), a = s.lo[src] * d, b = s.hi[src] * d;
			lo += Math.min(a, b);
			hi += Math.max(a, b);
		}
		if (any) out.put(param, P.VAL[param] + .5f * lo, P.VAL[param] + .5f * hi);
	}

	/** the sources Excite reads (layout.js SHAPE_SOURCES) */
	private static final int[] EXCITE_SOURCES = { LFO1, LFO2, WHEEL, VEL, KEY, TURING };

	private static void oscillator(final Out out, final Sources s, final int n, final P.OscillatorMode mode) {
		final int pw = PW1 + n, wave = WAVE1 + n;
		switch (mode) {
		case BLEP: {
			if (!routed(pw)) return;
			final int param = n == 0 ? P.OSC1_PULSE_WIDTH : P.OSC2_PULSE_WIDTH;
			final float[] sum = new float[2];
			s.sum(pw, LFO1, TURING, sum);
			out.put(param, Math.max(.05f, Math.min(.95f, P.VAL[param] + sum[0])), Math.max(.05f, Math.min(.95f, P.VAL[param] + sum[1])));
			return;
		}
		case WAVETABLE:
			plain(out, s, wave, n == 0 ? P.OSC1_WAVE : P.OSC2_WAVE);
			return;
		case EXITER:
			plain(out, s, pw, n == 0 ? P.EXC1_POSITION : P.EXC2_POSITION);
			if (out.range) excite(out, s, wave, n == 0 ? P.OSC1_WAVE : P.EXC2_EXCITE);
			return;
		case FM:
			plain(out, s, wave, n == 0 ? P.FM1_AMOUNT : P.FM2_AMOUNT);
			plain(out, s, pw, n == 0 ? P.FM1_FEEDBACK : P.FM2_FEEDBACK);
			return;
		case WEST: // WestOscillator: Wave n moves Timbre, PW n Index (as FM's Amount, Feedback)
			plain(out, s, wave, n == 0 ? P.WEST1_TIMBRE : P.WEST2_TIMBRE);
			plain(out, s, pw, n == 0 ? P.WEST1_INDEX : P.WEST2_INDEX);
			return;
		case GRANULAR: // GranularOscillator: Wave n moves Position, PW n Width (the playhead's run is not shown)
			plain(out, s, wave, n == 0 ? P.GRAN1_POSITION : P.GRAN2_POSITION);
			plain(out, s, pw, n == 0 ? P.GRAN1_WIDTH : P.GRAN2_WIDTH);
			return;
		case ADDITIVE: {
			final int last = ADD[n].length - 1;
			final int waveDest = Math.round(P.VAL[n == 0 ? P.ADD1_WAVE_DEST : P.ADD2_WAVE_DEST] * last);
			final int pwDest = Math.round(P.VAL[n == 0 ? P.ADD1_PW_DEST : P.ADD2_PW_DEST] * last);
			if (waveDest != pwDest) {
				plain(out, s, wave, ADD[n][waveDest]);
				plain(out, s, pw, ADD[n][pwDest]);
			}
			else if (routed(wave) || routed(pw)) { // both columns move the same control
				final float[] a = new float[2], b = new float[2];
				s.sum(wave, LFO1, TURING, a);
				s.sum(pw, LFO1, TURING, b);
				final float base = P.VAL[ADD[n][waveDest]];
				out.put(ADD[n][waveDest], base + a[0] + b[0], base + a[1] + b[1]);
			}
			return;
		}
		default:
		}
	}

	/** MultiModeFilter.updateFreqResponse; the cutoff fader is the fourth root
	 * of the share of the top frequency */
	private static void filter(final Out out, final Sources s, final int n, final float envLo, final float envHi, final float track) {
		if (!P.IS[n == 0 ? P.FILTER1_ON : P.FILTER2_ON]) return;
		final int freq = n == 0 ? P.FILTER1_FREQ : P.FILTER2_FREQ;
		final float envDepth = P.VALXC[n == 0 ? P.FILTER1_ENV_DEPTH : P.FILTER2_ENV_DEPTH];
		final boolean tracks = P.IS[n == 0 ? P.FILTER1_TRACK_KEYBOARD : P.FILTER2_TRACK_KEYBOARD];
		if (routed(CUT1 + n) || Math.abs(envDepth) > 1e-6f || tracks) {
			final float[] add = new float[2], lfos = new float[2], tm = new float[2];
			s.sum(CUT1 + n, ENV1, KEY, add);
			s.sum(CUT1 + n, LFO1, LFO2, lfos);
			s.sum(CUT1 + n, TURING, TURING, tm);
			final float lo = (P.VALX[freq] + add[0] + Math.min(envLo * envDepth, envHi * envDepth)) * track;
			final float hi = (P.VALX[freq] + add[1] + Math.max(envLo * envDepth, envHi * envDepth)) * track;
			final float fLo = 1 - lfos[1] - tm[1], fHi = 1 - lfos[0] - tm[0];
			final float min = Math.min(Math.min(lo * fLo, lo * fHi), Math.min(hi * fLo, hi * fHi));
			final float max = Math.max(Math.max(lo * fLo, lo * fHi), Math.max(hi * fLo, hi * fHi));
			final float bottom = MultiModeFilter.MIN_STABLE_FREQUENCY / MultiModeFilter.MAX_STABLE_FREQUENCY;
			out.put(freq, root4(Math.max(min, bottom)), root4(Math.max(max, bottom)));
		}
		plain(out, s, RES1 + n, n == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE);
	}

	/** LFO.nextBufferSlice: the matrix adds Hz to the Rate fader's (synced: not at all) */
	private static void rate(final Out out, final Sources s, final int column, final int param, final int sync) {
		if (!routed(column) || P.IS[sync]) return;
		final float[] sum = new float[2];
		s.sum(column, LFO1, TURING, sum);
		final float hz = LFO.rateHz(P.VAL[param]);
		out.put(param, LFO.ratePosition(hz + sum[0] * LFO.FREQ_RANGE), LFO.ratePosition(hz + sum[1] * LFO.FREQ_RANGE));
	}

	/** everything that moves with the voice */
	private static void voiceTargets(final Out out, final Sources s, final float envLo1, final float envHi1, final float envLo2, final float envHi2,
			final float track1, final float track2) {
		final float[] sum = new float[2];
		oscillator(out, s, 0, P.VAL_OSC1_MODE);
		oscillator(out, s, 1, P.VAL_OSC2_MODE);
		if (routed(PITCH2)) {
			// octaves; the LFOs and the Turing machine only push upwards: (value + 1) / 2
			s.sum(PITCH2, ENV1, KEY, sum);
			float lo = sum[0], hi = sum[1];
			for (final int src : new int[] { LFO1, LFO2, TURING }) {
				final float amount = src == LFO1 ? s.amount1 : src == LFO2 ? s.amount2 : 1f;
				final float a = .5f * (s.lo[src] + amount) * depth(src, PITCH2), b = .5f * (s.hi[src] + amount) * depth(src, PITCH2);
				lo += Math.min(a, b);
				hi += Math.max(a, b);
			}
			final float perOctave = 12f / 48f; // the Semi fader: ±24 semitones
			final float base = P.VAL[P.OSC2_TUNING];
			out.put(P.OSC2_TUNING, base + lo * P.PITCH2_OCTAVES * perOctave, base + hi * P.PITCH2_OCTAVES * perOctave);
		}
		filter(out, s, 0, envLo1, envHi1, track1);
		filter(out, s, 1, envLo2, envHi2, track2);
		if (routed(NOISE)) {
			s.sum(NOISE, LFO1, TURING, sum);
			out.put(P.OSC_NOISE_LEVEL, root4(P.VALX[P.OSC_NOISE_LEVEL] + sum[0]), root4(P.VALX[P.OSC_NOISE_LEVEL] + sum[1]));
		}
		plain(out, s, RING, P.OSC2_AM);
		plain(out, s, MIX, P.OSC_1_2_MIX);
		if (routed(VOL)) {
			// a factor on the voice's level; the Volume fader is its fourth root
			s.sum(VOL, LFO1, TURING, sum);
			out.put(P.VOLUME, P.VAL[P.VOLUME] * root4(1 + sum[0]), P.VAL[P.VOLUME] * root4(1 + sum[1]));
		}
		rate(out, s, RATE1, P.MOD_RATE, P.LFO1_SYNC);
		rate(out, s, RATE2, P.LFO2_RATE, P.LFO2_SYNC);
	}

	/** Delay time, from the synth-wide LFOs: free only (synced, the fader picks
	 * note values and has no place for a time between them) */
	private static void delay(final Out out, final Sources s) {
		if (!routed(DELAY) || P.IS[P.DELAY_SYNC]) return;
		final float[] sum = new float[2];
		s.sum(DELAY, LFO1, TURING, sum);
		final float base = .001f + .999f * P.VALX[P.DELAY_RATE]; // DelayBase.baseRate
		out.put(P.DELAY_RATE, root4((base * (1 + .5f * sum[0]) - .001f) / .999f), root4((base * (1 + .5f * sum[1]) - .001f) / .999f));
	}

	private static float track1 = 1f, track2 = 1f;

	/** "/mod/view=path:position;…": the modulated controls, nothing while no note
	 * sounds; sounding = the output isn't silent (delay tails) */
	public static String view(final boolean sounding) {
		try {
			return viewNow(sounding);
		} catch (RuntimeException e) {
			return failed("/mod/view=\n", e);
		}
	}

	/** the marks go, the timer lives on: it draws the level meter too */
	private static String failed(final String empty, final RuntimeException e) {
		ENABLED = false;
		org.slf4j.LoggerFactory.getLogger(ModView.class).error("Live modulation marks switched off", e);
		return empty;
	}

	private static synchronized String viewNow(final boolean sounding) {
		final Out out = new Out("/mod/view", false);
		if (!ENABLED || engine == null) return out.toString(); // (before the engine: the LFOs' tables need the sample rate)
		final Sources s = new Sources();
		final AnalogSynthVoice v = shownVoice();
		if (v != null) {
			readLive(s, v);
			final float e1 = v.filter(1).viewEnv(), e2 = v.filter(2).viewEnv();
			track1 = v.filter(1).viewTrack();
			track2 = v.filter(2).viewTrack();
			voiceTargets(out, s, e1, e1, e2, e2, track1, track2);
			if (routed(DEPTH1)) out.put(P.MOD_AMOUNT_BASE, s.amount1, s.amount1);
			if (routed(DEPTH2)) out.put(P.LFO2_AMOUNT_BASE, s.amount2, s.amount2);
		}
		if (sounding) {
			s.set(WHEEL, P.VAL[P.MOD_WHEEL]);
			s.set(PRESS, P.CHANNEL_PRESSURE);
			s.set(LFO1, (LFO.GLOBAL.viewHz() > FAST_HZ ? LFO.GLOBAL.viewMiddle() : LFO.GLOBAL.bufferedValueAt(0)) * P.MOD_AMOUNT_COMBINED);
			s.set(LFO2, (LFO.GLOBAL2.viewHz() > FAST_HZ ? LFO.GLOBAL2.viewMiddle() : LFO.GLOBAL2.bufferedValueAt(0)) * P.MOD2_AMOUNT_COMBINED);
			s.set(TURING, P.TURING_GLOBAL);
			delay(out, s);
		}
		return out.toString();
	}

	/** "/mod/range=path:low:high;…": how far the routings can move each control.
	 * Changes with the settings only (and the cutoff's with the key, where the
	 * filter follows it). */
	public static String range() {
		try {
			return rangeNow();
		} catch (RuntimeException e) {
			return failed("/mod/range=\n", e);
		}
	}

	private static synchronized String rangeNow() {
		final Out out = new Out("/mod/range", true);
		if (!ENABLED || engine == null) return out.toString(); // (before the engine: the LFOs' tables need the sample rate)
		final Sources s = new Sources();
		readReach(s);
		voiceTargets(out, s, 0, 1, 0, 1, track1, track2);
		final float[] sum = new float[2];
		if (routed(DEPTH1)) {
			s.sum(DEPTH1, LFO2, TURING, sum);
			out.put(P.MOD_AMOUNT_BASE, P.VAL[P.MOD_AMOUNT_BASE] + sum[0], P.VAL[P.MOD_AMOUNT_BASE] + sum[1]);
		}
		if (routed(DEPTH2)) {
			s.sum(DEPTH2, LFO1, TURING, sum);
			out.put(P.LFO2_AMOUNT_BASE, P.VAL[P.LFO2_AMOUNT_BASE] + sum[0], P.VAL[P.LFO2_AMOUNT_BASE] + sum[1]);
		}
		ampEnv(out, s);
		delay(out, s);
		return out.toString();
	}

	/** AnalogSynthVoice.scaleAmpEnv / EnvADSR.time: the Amp Env's Attack and
	 * Time (Decay, Release) columns, read at note-on / off, scale the time by
	 * 2^(±6 octaves); time = fader⁴, so the fader by 2^(1.5 · sum). With Loop
	 * and Sync, Decay is a note value and isn't scaled. */
	private static void ampEnv(final Out out, final Sources s) {
		final float[] sum = new float[2];
		if (matrixRange(P.MOD_LFO_ATTACK_AMOUNT, s, sum)) envTime(out, P.AMP_ENV_A, sum);
		if (matrixRange(P.MOD_LFO_TIME_AMOUNT, s, sum)) {
			if (!(P.IS[P.AMP_ENV_LOOP] && P.IS[P.AMP_ENV_SYNC])) envTime(out, P.AMP_ENV_D, sum);
			envTime(out, P.AMP_ENV_R, sum);
		}
	}

	/** lowest / highest P.matrixSum of the nine depths from first (all on the quartic curve) */
	private static boolean matrixRange(final int first, final Sources s, final float[] out) {
		float l = 0, h = 0;
		boolean routed = false;
		for (int src = 0; src < SOURCES; src++) {
			final int ix = first + src;
			if (Math.abs(P.VAL[ix] - 0.5f) <= NEUTRAL) continue;
			routed = true;
			final float a = s.lo[src] * P.VALXC[ix], b = s.hi[src] * P.VALXC[ix];
			l += Math.min(a, b);
			h += Math.max(a, b);
		}
		out[0] = Math.max(-1f, Math.min(1f, l));
		out[1] = Math.max(-1f, Math.min(1f, h));
		return routed;
	}

	private static void envTime(final Out out, final int param, final float[] sum) {
		final float v = P.VAL[param];
		out.put(param, v * (float) Math.pow(2, 1.5 * sum[0]), v * (float) Math.pow(2, 1.5 * sum[1]));
	}

	/** each envelope by its Attack parameter, as AnalogSynthVoice.envPosition counts them */
	private static final int[] ENVS = { P.AMP_ENV_A, P.FILTER1_ENV_A, P.FILTER2_ENV_A, P.MOD_ENV1_A, P.MOD_ENV2_A };

	/** "/env/view=attack path:position;…": where the newest note's envelopes
	 * are ({@link de.privatepublic.pi.synth.modules.mod.EnvADSR#viewPosition}), those at rest left out */
	public static String envelopes() {
		final StringBuilder b = new StringBuilder("/env/view=");
		try {
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			for (int i = 0; v != null && i < ENVS.length; i++) {
				if (i == 1 && !P.IS[P.FILTER1_ON] || i == 2 && !P.IS[P.FILTER2_ON]) continue;
				final float at = v.envPosition(i);
				if (at < 0) continue;
				if (b.charAt(b.length() - 1) != '=') b.append(';');
				b.append(P.OSC_PATH[ENVS[i]]).append(':').append(Math.round(at * 100) / 100f);
			}
		} catch (RuntimeException e) {
			return failed("/env/view=\n", e);
		}
		return b.append('\n').toString();
	}

	/** "/gran/view=osc1;osc2": the newest note's grains on each Granular
	 * oscillator ({@link GranularOscillator#view}), nothing for another engine
	 * or in silence (the sample's picture, grainview.js) */
	public static String grains() {
		try {
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			final StringBuilder b = new StringBuilder("/gran/view=");
			for (int n = 1; n <= 2; n++) {
				if (n == 2) b.append(';');
				final GranularOscillator g = v != null && v.isActive() ? v.granular(n) : null;
				if (g != null) g.view(b);
			}
			return b.append('\n').toString();
		} catch (RuntimeException e) {
			return failed("/gran/view=;\n", e);
		}
	}

	/** Steps of {@link #heads}: about a pixel of the widest picture on the Pi. */
	private static final int HEAD_STEPS = 256;

	/** "/gran/head=s1;s2": where the newest note's grains start on each
	 * Granular oscillator, in {@link #HEAD_STEPS} steps of the sample (so it
	 * changes only when the line would move), nothing for another engine or
	 * in silence. The Pi page draws this and Spray around it instead of the
	 * grains (grainview.js), so it repaints only when the playhead moves. */
	public static String heads() {
		try {
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			final StringBuilder b = new StringBuilder("/gran/head=");
			for (int n = 1; n <= 2; n++) {
				if (n == 2) b.append(';');
				final GranularOscillator g = v != null && v.isActive() ? v.granular(n) : null;
				final float s = g != null ? g.viewStart() : -1;
				if (s >= 0) b.append(Math.round(s * HEAD_STEPS) % HEAD_STEPS);
			}
			return b.append('\n').toString();
		} catch (RuntimeException e) {
			return failed("/gran/head=;\n", e);
		}
	}

	/** "/lfo/view=v1;v2": the newest note's LFO 1 and 2 as their waves are
	 * now (-1..1, before Depth), "low:high" for one faster than {@link #FAST_HZ}
	 * (it would only alias), nothing in silence (the LFO module's header, lfoview.js).
	 * Turned over: pitch and cutoff take 1 - lfo, so a positive depth moves them
	 * the way the shapes are named (Down falls) and drawn. */
	public static String lfos() {
		try {
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			if (v == null) return "/lfo/view=\n";
			return "/lfo/view=" + lfoNow(v.lfo(1), P.MOD_LFO_TYPE) + ";" + lfoNow(v.lfo(2), P.LFO2_TYPE) + "\n";
		} catch (RuntimeException e) {
			return failed("/lfo/view=\n", e);
		}
	}

	private static String lfoNow(final LFO lfo, final int type) {
		if (lfo.viewHz() > FAST_HZ) return "-1:" + -LFO.viewLow(P.VAL[type]);
		final float v = -lfo.bufferedValueAt(0);
		return String.valueOf(Math.round((v > 1 ? 1 : v < -1 ? -1 : v) * 50) / 50f);
	}

	/** tools: the depth table, to check it against matrix.js */
	public static void main(final String[] args) {
		P.setToDefaults();
		for (final int[] row : DEPTH) {
			final StringBuilder b = new StringBuilder();
			for (int c = 0; c < COLUMNS; c++) b.append(c > 0 ? " " : "").append(row[c] < 0 ? "-" : P.OSC_PATH[row[c]]);
			System.out.println(b);
		}
	}
}
