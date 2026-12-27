package de.privatepublic.pi.synth.modules;

import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.OscLevels;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.fx.MultiModeFilter;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * Where modulation puts the controls right now, for the live marks of the web
 * UI (modview.js): read from the engine by P's display timer ({@link P#VIEW_HZ}
 * times a second), never by the audio thread. The values are read while the engine
 * runs on (a mark may mix two neighbouring chunks: fine for a display).
 *
 * The laws are the engine's, worked out again here from the sources and the
 * modulation slots (ModMatrix): a change of how a target reads its row
 * (oscillators, AnalogSynthVoice, MultiModeFilter, LFO, the delays) belongs
 * here too. A slot's reach is its source's reach times its depth times its
 * via's reach (0..1, inverted or not); live, the newest voice's value times
 * its via's value. Slots on another engine's controls count for nothing.
 *
 * One voice is shown: the last note played until it is silent, then the newest
 * one still held (AnalogSynth.shownVoice).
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

	// sources: the slots' codes; values as the shapes are named (the LFOs turned over)
	private static final int NONE = ModMatrix.S_NONE, LFO1 = ModMatrix.S_LFO1, LFO2 = ModMatrix.S_LFO2,
			ENV1 = ModMatrix.S_ENV1, ENV2 = ModMatrix.S_ENV2, WHEEL = ModMatrix.S_WHEEL, PRESS = ModMatrix.S_PRESS,
			VEL = ModMatrix.S_VEL, KEY = ModMatrix.S_KEY, TURING = ModMatrix.S_TURING, AMP = ModMatrix.S_AMP_ENV,
			RANDOM = ModMatrix.S_RANDOM, GATE = ModMatrix.S_GATE, FENV1 = ModMatrix.S_FILTER_ENV1,
			FENV2 = ModMatrix.S_FILTER_ENV2, DRIFT = ModMatrix.S_DRIFT, SOURCES = ModMatrix.SOURCES;
	/** the voice's sources but the LFOs (an LFO Depth's first stage, the cutoff's additive part) */
	private static final int[] NOT_LFOS = { ENV1, ENV2, WHEEL, PRESS, VEL, KEY, TURING, AMP, RANDOM, GATE, FENV1, FENV2, DRIFT };
	private static final int[] ALL = { LFO1, LFO2, ENV1, ENV2, WHEEL, PRESS, VEL, KEY, TURING, AMP, RANDOM, GATE, FENV1, FENV2, DRIFT };
	/** the cutoff's additive part (Hz) and its factor */
	private static final int[] CUT_ADD = { ENV1, ENV2, WHEEL, PRESS, VEL, KEY, AMP, RANDOM, GATE, FENV1, FENV2, DRIFT };
	private static final int[] CUT_MUL = { LFO1, LFO2, TURING };
	/** what Excite reads at note-on (ExciterOscillator.trigger) */
	private static final int[] EXCITE_SOURCES = { LFO1, LFO2, WHEEL, VEL, KEY, TURING, RANDOM, DRIFT };
	/** the global sources (the FX) */
	private static final int[] GLOBALS = { LFO1, LFO2, WHEEL, PRESS, TURING };

	/** rows: a voice's table rows (ModMatrix), and the global table's after them */
	private static final int GROW0 = ModMatrix.ROWS, DELAY = GROW0 + ModMatrix.G_DELAY_TIME, ROWS = GROW0 + ModMatrix.G_ROWS;
	/** the global targets' controls, by global row (G_DELAY_FEEDBACK …); 0: none (Delay Time has its own law) */
	private static final int[] GLOBAL_PARAM = new int[ModMatrix.G_ROWS];
	static {
		GLOBAL_PARAM[ModMatrix.G_DELAY_FEEDBACK] = P.DELAY_FEEDBACK;
		GLOBAL_PARAM[ModMatrix.G_DELAY_MIX] = P.DELAY_WET;
		GLOBAL_PARAM[ModMatrix.G_CHORUS_MIX] = P.CHORUS_DEPTH;
		GLOBAL_PARAM[ModMatrix.G_CHORUS_RATE] = P.CHORUS_RATE;
		GLOBAL_PARAM[ModMatrix.G_CHORUS_DEPTH] = P.CHORUS_MOD_DEPTH;
		GLOBAL_PARAM[ModMatrix.G_CHORUS_FEEDBACK] = P.CHORUS_FEEDBACK;
		GLOBAL_PARAM[ModMatrix.G_REVERB_AMOUNT] = P.REVERB_ONE_KNOB;
		GLOBAL_PARAM[ModMatrix.G_OVERDRIVE] = P.OVERDRIVE;
		GLOBAL_PARAM[ModMatrix.G_OUT_VOLUME] = P.VOLUME;
		GLOBAL_PARAM[ModMatrix.G_TURING_RATE] = P.TURING_RATE;
		GLOBAL_PARAM[ModMatrix.G_TURING_CHANCE] = P.TURING_CHANCE;
		GLOBAL_PARAM[ModMatrix.G_TURING_JITTER] = P.TURING_JITTER;
		GLOBAL_PARAM[ModMatrix.G_REVERB_FREEZE] = P.REVERB_FREEZE;
	}

	/** the additive controls of each oscillator, in AdditiveOscillator's order */
	private static final int[][] ADD = {
		{ P.OSC1_WAVE, P.OSC1_PULSE_WIDTH, P.ADD1_FORMANT, P.ADD1_FOCUS, P.ADD1_STRETCH, P.ADD1_COMB },
		{ P.OSC2_WAVE, P.OSC2_PULSE_WIDTH, P.ADD2_FORMANT, P.ADD2_FOCUS, P.ADD2_STRETCH, P.ADD2_COMB },
	};

	private static float clamp01(final float v) {
		return v > 0 ? (v < 1 ? v : 1) : 0; // NaN: 0
	}

	private static float root4(final float v) {
		return (float) Math.sqrt(Math.sqrt(Math.max(v, 0)));
	}

	private static AnalogSynthVoice shownVoice() {
		final AnalogSynth e = engine;
		return e == null ? null : e.shownVoice();
	}

	/** One state of the sources and of the slots' depths: each source's low and
	 * high value (a value now, or its reach), each slot's depth times its via
	 * (now, or over its reach) summed per source and row. */
	private static final class Sources {
		final float[] lo = new float[SOURCES], hi = new float[SOURCES];
		/** the via's value now per source code (live); null: its reach 0..1 */
		float[] via;
		final float[][] dLo = new float[SOURCES][ROWS], dHi = new float[SOURCES][ROWS];
		final boolean[] routed = new boolean[ROWS];
		float amount1, amount2;
		/** room for this source table's vias (the live ones) */
		final float[] viaRoom = new float[SOURCES];

		/** As new: the three tables are kept and cleared, not made anew per
		 * look (two per look, 30 a second, were ~1.5 MB/s of garbage while
		 * playing: a young collection every ~10 s, and resyncs with them). */
		Sources clear() {
			java.util.Arrays.fill(lo, 0f);
			java.util.Arrays.fill(hi, 0f);
			for (int i = 0; i < SOURCES; i++) {
				java.util.Arrays.fill(dLo[i], 0f);
				java.util.Arrays.fill(dHi[i], 0f);
			}
			java.util.Arrays.fill(routed, false);
			java.util.Arrays.fill(viaRoom, 0f);
			via = null;
			amount1 = amount2 = 0;
			return this;
		}

		void set(final int s, final float v) {
			lo[s] = hi[s] = v;
		}

		void set(final int s, final float l, final float h) {
			lo[s] = l;
			hi[s] = h;
		}

		/** the slots' depths: the stored slots, per row, the idle ones left out */
		void slots() {
			for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
				final int src = ModMatrix.code(P.VAL[ModMatrix.param(sl, ModMatrix.F_SOURCE)]);
				final int tgt = ModMatrix.code(P.VAL[ModMatrix.param(sl, ModMatrix.F_TARGET)]);
				final int viaSrc = ModMatrix.code(P.VAL[ModMatrix.param(sl, ModMatrix.F_VIA)]);
				final boolean inv = P.VAL[ModMatrix.param(sl, ModMatrix.F_INVERT)] >= .5f;
				final float dv = P.VAL[ModMatrix.param(sl, ModMatrix.F_DEPTH)];
				if (src <= NONE || src >= SOURCES || viaSrc >= SOURCES || Math.abs(dv - .5f) <= NEUTRAL) continue;
				final float d = P.VALXC[ModMatrix.param(sl, ModMatrix.F_DEPTH)];
				float vLo = 1, vHi = 1;
				if (viaSrc != NONE) {
					if (via != null) {
						vLo = vHi = inv ? 1 - via[viaSrc] : via[viaSrc];
					}
					else {
						vLo = 0;
					}
				}
				final float a = d * vLo, b = d * vHi;
				final int g = ModMatrix.globalRow(tgt);
				if (g != ModMatrix.G_SPARE) {
					if (ModMatrix.GLOBAL_SOURCE[src] && (viaSrc == NONE || ModMatrix.GLOBAL_SOURCE[viaSrc])) add(src, GROW0 + g, a, b);
					continue;
				}
				final int r = ModMatrix.voiceRow(tgt), r2 = ModMatrix.voiceRow2(tgt);
				if (r != ModMatrix.R_SPARE) add(src, r, a, b);
				if (r2 != ModMatrix.R_SPARE) add(src, r2, a, b);
			}
		}

		private void add(final int src, final int row, final float a, final float b) {
			dLo[src][row] += Math.min(a, b);
			dHi[src][row] += Math.max(a, b);
			routed[row] = true;
		}

		/** lowest / highest sum of these sources on a row, in out */
		void sum(final int row, final int[] sources, final float[] out) {
			float l = 0, h = 0;
			for (final int s : sources) {
				final float d0 = dLo[s][row], d1 = dHi[s][row];
				if (d0 == 0 && d1 == 0) continue;
				final float p0 = lo[s] * d0, p1 = lo[s] * d1, p2 = hi[s] * d0, p3 = hi[s] * d1;
				l += Math.min(Math.min(p0, p1), Math.min(p2, p3));
				h += Math.max(Math.max(p0, p1), Math.max(p2, p3));
			}
			out[0] = l;
			out[1] = h;
		}

		/** the depth of one source on a row, at its far end (live: its value) */
		float depth(final int s, final int row) {
			return Math.abs(dHi[s][row]) > Math.abs(dLo[s][row]) ? dHi[s][row] : dLo[s][row];
		}
	}

	/** a row of an oscillator's engine targets (ModMatrix), as table row numbers */
	private static int oscRow(final int n, final int o) {
		return ModMatrix.R_OSC + ModMatrix.OSC_ROWS * n + o;
	}

	/** the sources as they are now; fast LFOs in their middle */
	private static void readLive(final Sources s, final AnalogSynthVoice v) {
		final float l1 = v.lfo(1).viewHz() > FAST_HZ ? v.lfo(1).viewMiddle() : v.lfo(1).bufferedValueAt(0);
		final float l2 = v.lfo(2).viewHz() > FAST_HZ ? v.lfo(2).viewMiddle() : v.lfo(2).bufferedValueAt(0);
		s.set(ENV1, v.env1Value());
		s.set(ENV2, v.env2Value());
		s.set(WHEEL, P.VAL[P.MOD_WHEEL]);
		s.set(PRESS, v.pressureValue());
		s.set(VEL, v.noteVelocity());
		s.set(KEY, v.keyNorm());
		s.set(TURING, v.turingValue());
		s.set(AMP, v.ampEnvValue());
		s.set(RANDOM, v.randomValue());
		s.set(GATE, v.gateValue());
		s.set(FENV1, v.filter(1).viewEnv());
		s.set(FENV2, v.filter(2).viewEnv());
		s.set(DRIFT, v.driftValue());
		// the vias now: (x + 1) / 2 for the bipolar ones, the LFOs as named, without their Depth
		final float[] via = s.viaRoom;
		via[NONE] = 1;
		for (final int src : ALL) via[src] = ModMatrix.BIPOLAR[src] ? (s.lo[src] + 1) * .5f : s.lo[src];
		via[LFO1] = (1 - l1) * .5f;
		via[LFO2] = (1 - l2) * .5f;
		s.via = via;
		s.slots();
		// the LFOs' amounts (AnalogSynthVoice.process): the other sources first,
		// then both LFOs on each Depth from those
		final float[] sum = new float[2];
		s.sum(ModMatrix.R_LFO1_DEPTH, NOT_LFOS, sum);
		final float a1 = P.VAL[P.MOD_AMOUNT_BASE] + sum[0];
		s.sum(ModMatrix.R_LFO2_DEPTH, NOT_LFOS, sum);
		final float a2 = P.VAL[P.LFO2_AMOUNT_BASE] + sum[0];
		// named: −raw
		s.amount1 = clamp01(a1 - l2 * clamp01(a2) * s.depth(LFO2, ModMatrix.R_LFO1_DEPTH) - l1 * clamp01(a1) * s.depth(LFO1, ModMatrix.R_LFO1_DEPTH));
		s.amount2 = clamp01(a2 - l1 * clamp01(a1) * s.depth(LFO1, ModMatrix.R_LFO2_DEPTH) - l2 * clamp01(a2) * s.depth(LFO2, ModMatrix.R_LFO2_DEPTH));
		s.set(LFO1, -l1 * s.amount1);
		s.set(LFO2, -l2 * s.amount2);
	}

	/** how far each source can go with the patch as it is */
	private static void readReach(final Sources s) {
		for (final int src : ALL) s.set(src, 0, 1);
		s.set(KEY, -1, 1);
		s.set(TURING, -1, 1);
		s.set(RANDOM, -1, 1);
		s.set(DRIFT, -1, 1);
		s.via = null;
		s.slots();
		final float[] sum = new float[2];
		s.sum(ModMatrix.R_LFO1_DEPTH, NOT_LFOS, sum);
		s.amount1 = clamp01(P.VAL[P.MOD_AMOUNT_BASE] + sum[1] + Math.abs(s.depth(LFO2, ModMatrix.R_LFO1_DEPTH)) + Math.abs(s.depth(LFO1, ModMatrix.R_LFO1_DEPTH)));
		s.sum(ModMatrix.R_LFO2_DEPTH, NOT_LFOS, sum);
		s.amount2 = clamp01(P.VAL[P.LFO2_AMOUNT_BASE] + sum[1] + Math.abs(s.depth(LFO1, ModMatrix.R_LFO2_DEPTH)) + Math.abs(s.depth(LFO2, ModMatrix.R_LFO2_DEPTH)));
		// named: −raw, raw from its shape's lowest to 1
		s.set(LFO1, -s.amount1, -LFO.viewLow(P.VAL[P.MOD_LFO_TYPE]) * s.amount1);
		s.set(LFO2, -s.amount2, -LFO.viewLow(P.VAL[P.LFO2_TYPE]) * s.amount2);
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

	/** fader + row, the law of most targets */
	private static void plain(final Out out, final Sources s, final int row, final int param) {
		if (!s.routed[row]) return;
		final float[] sum = new float[2];
		s.sum(row, ALL, sum);
		out.put(param, P.VAL[param] + sum[0], P.VAL[param] + sum[1]);
	}

	/** ExciterOscillator.trigger: Excite is read at note-on, so it has a range
	 * but no live mark. The global LFOs (at their Depth knobs), the Turing
	 * machine, Wheel, Velocity, Key and Random move it, on the centred scale
	 * (VALC): half their sum in fader travel. */
	private static void excite(final Out out, final Sources s, final int row, final int param) {
		if (!s.routed[row]) return;
		final float[] lo = s.lo.clone(), hi = s.hi.clone();
		s.set(LFO1, -P.VAL[P.MOD_AMOUNT_BASE], -LFO.viewLow(P.VAL[P.MOD_LFO_TYPE]) * P.VAL[P.MOD_AMOUNT_BASE]);
		s.set(LFO2, -P.VAL[P.LFO2_AMOUNT_BASE], -LFO.viewLow(P.VAL[P.LFO2_TYPE]) * P.VAL[P.LFO2_AMOUNT_BASE]);
		final float[] sum = new float[2];
		s.sum(row, EXCITE_SOURCES, sum);
		System.arraycopy(lo, 0, s.lo, 0, lo.length);
		System.arraycopy(hi, 0, s.hi, 0, hi.length);
		if (sum[0] != 0 || sum[1] != 0) out.put(param, P.VAL[param] + .5f * sum[0], P.VAL[param] + .5f * sum[1]);
	}

	private static void oscillator(final Out out, final Sources s, final int n, final P.OscillatorMode mode) {
		switch (mode) {
		case BLEP: {
			plain(out, s, oscRow(n, ModMatrix.O_VA_SUB), n == 0 ? P.OSC_SUB_VOLUME : P.OSC2_SUB_VOLUME);
			final int row = oscRow(n, ModMatrix.O_VA_SHAPE);
			if (!s.routed[row]) return;
			final int param = n == 0 ? P.OSC1_PULSE_WIDTH : P.OSC2_PULSE_WIDTH;
			final float[] sum = new float[2];
			s.sum(row, ALL, sum);
			out.put(param, Math.max(.05f, Math.min(.95f, P.VAL[param] + sum[0])), Math.max(.05f, Math.min(.95f, P.VAL[param] + sum[1])));
			return;
		}
		case WAVETABLE:
			plain(out, s, oscRow(n, ModMatrix.O_TABLE_WAVE), n == 0 ? P.OSC1_WAVE : P.OSC2_WAVE);
			return;
		case EXITER:
			plain(out, s, oscRow(n, ModMatrix.O_EXC_POSITION), n == 0 ? P.EXC1_POSITION : P.EXC2_POSITION);
			plain(out, s, oscRow(n, ModMatrix.O_EXC_DAMPING), n == 0 ? P.EXC1_DAMPING : P.EXC2_DAMPING);
			plain(out, s, oscRow(n, ModMatrix.O_EXC_DECAY), n == 0 ? P.EXC1_DECAY : P.EXC2_DECAY);
			if (out.range) excite(out, s, oscRow(n, ModMatrix.O_EXC_EXCITE), n == 0 ? P.OSC1_WAVE : P.EXC2_EXCITE);
			return;
		case FM:
			plain(out, s, oscRow(n, ModMatrix.O_FM_AMOUNT), n == 0 ? P.FM1_AMOUNT : P.FM2_AMOUNT);
			plain(out, s, oscRow(n, ModMatrix.O_FM_FEEDBACK), n == 0 ? P.FM1_FEEDBACK : P.FM2_FEEDBACK);
			quartic(out, s, oscRow(n, ModMatrix.O_FM_FINE), n == 0 ? P.FM1_FINE : P.FM2_FINE);
			if (n == 1) plain(out, s, oscRow(n, ModMatrix.O_FM_OSC1), P.FM2_OSC1);
			return;
		case WEST:
			plain(out, s, oscRow(n, ModMatrix.O_WEST_TIMBRE), n == 0 ? P.WEST1_TIMBRE : P.WEST2_TIMBRE);
			plain(out, s, oscRow(n, ModMatrix.O_WEST_INDEX), n == 0 ? P.WEST1_INDEX : P.WEST2_INDEX);
			plain(out, s, oscRow(n, ModMatrix.O_WEST_SYMMETRY), n == 0 ? P.WEST1_SYM : P.WEST2_SYM);
			plain(out, s, oscRow(n, ModMatrix.O_WEST_AM), n == 0 ? P.WEST1_AM : P.WEST2_AM);
			return;
		case MODAL:
			plain(out, s, oscRow(n, ModMatrix.O_MODAL + ModMatrix.K_MODAL_GEOMETRY), P.MODAL1_GEOMETRY + n);
			plain(out, s, oscRow(n, ModMatrix.O_MODAL + ModMatrix.K_MODAL_BRIGHTNESS), P.MODAL1_BRIGHTNESS + n);
			plain(out, s, oscRow(n, ModMatrix.O_MODAL + ModMatrix.K_MODAL_DAMPING), P.MODAL1_DAMPING + n);
			plain(out, s, oscRow(n, ModMatrix.O_MODAL + ModMatrix.K_MODAL_POSITION), P.MODAL1_POSITION + n);
			plain(out, s, oscRow(n, ModMatrix.O_MODAL + ModMatrix.K_MODAL_TIMBRE), P.MODAL1_TIMBRE + n);
			return;
		case GRANULAR: // the playhead's run is not shown
			plain(out, s, oscRow(n, ModMatrix.O_GRAN_POSITION), n == 0 ? P.GRAN1_POSITION : P.GRAN2_POSITION);
			plain(out, s, oscRow(n, ModMatrix.O_GRAN_WIDTH), n == 0 ? P.GRAN1_WIDTH : P.GRAN2_WIDTH);
			plain(out, s, oscRow(n, ModMatrix.O_GRAN_DENSITY), n == 0 ? P.GRAN1_DENSITY : P.GRAN2_DENSITY);
			plain(out, s, oscRow(n, ModMatrix.O_GRAN_MOVEMENT), n == 0 ? P.GRAN1_MOVEMENT : P.GRAN2_MOVEMENT);
			plain(out, s, oscRow(n, ModMatrix.O_GRAN_SPRAY), n == 0 ? P.GRAN1_SPRAY : P.GRAN2_SPRAY);
			if (n == 1 && P.IS[P.GRAN2_SOURCE]) {
				plain(out, s, oscRow(n, ModMatrix.O_GRAN_FEEDBACK), P.GRAN2_FEEDBACK);
				plain(out, s, oscRow(n, ModMatrix.O_GRAN_REVERSE), P.GRAN2_REVERSE);
			}
			return;
		case ADDITIVE:
			for (int c = 0; c < ADD[n].length; c++) plain(out, s, oscRow(n, ModMatrix.O_ADD + c), ADD[n][c]);
			plain(out, s, oscRow(n, ModMatrix.O_ADD_SHIMMER), n == 0 ? P.ADD1_SHIMMER : P.ADD2_SHIMMER);
			return;
		default:
		}
	}

	/** MultiModeFilter.updateFreqResponse; the cutoff fader is the fourth root
	 * of the share of the top frequency */
	private static void filter(final Out out, final Sources s, final int n, final float envLo, final float envHi, final float track) {
		if (!P.IS[n == 0 ? P.FILTER1_ON : P.FILTER2_ON]) return;
		final int freq = n == 0 ? P.FILTER1_FREQ : P.FILTER2_FREQ;
		final int row = n == 0 ? ModMatrix.R_CUTOFF1 : ModMatrix.R_CUTOFF2;
		final float envDepth = P.VALXC[n == 0 ? P.FILTER1_ENV_DEPTH : P.FILTER2_ENV_DEPTH];
		final boolean tracks = P.IS[n == 0 ? P.FILTER1_TRACK_KEYBOARD : P.FILTER2_TRACK_KEYBOARD];
		if (s.routed[row] || Math.abs(envDepth) > 1e-6f || tracks) {
			final float[] add = new float[2], mul = new float[2];
			s.sum(row, CUT_ADD, add);
			s.sum(row, CUT_MUL, mul);
			final float lo = (P.VALX[freq] + add[0] + Math.min(envLo * envDepth, envHi * envDepth)) * track;
			final float hi = (P.VALX[freq] + add[1] + Math.max(envLo * envDepth, envHi * envDepth)) * track;
			final float fLo = 1 + mul[0], fHi = 1 + mul[1];
			final float min = Math.min(Math.min(lo * fLo, lo * fHi), Math.min(hi * fLo, hi * fHi));
			final float max = Math.max(Math.max(lo * fLo, lo * fHi), Math.max(hi * fLo, hi * fHi));
			final float bottom = MultiModeFilter.MIN_STABLE_FREQUENCY / MultiModeFilter.MAX_STABLE_FREQUENCY;
			out.put(freq, root4(Math.max(min, bottom)), root4(Math.max(max, bottom)));
		}
		plain(out, s, n == 0 ? ModMatrix.R_RESO1 : ModMatrix.R_RESO2, n == 0 ? P.FILTER1_RESONANCE : P.FILTER2_RESONANCE);
	}

	/** LFO.nextBufferSlice: the matrix adds Hz to the Rate fader's (synced: not at all) */
	private static void rate(final Out out, final Sources s, final int row, final int param, final int sync) {
		if (!s.routed[row] || P.IS[sync]) return;
		final float[] sum = new float[2];
		s.sum(row, ALL, sum);
		final float hz = LFO.rateHz(P.VAL[param]);
		out.put(param, LFO.ratePosition(hz + sum[0] * LFO.FREQ_RANGE), LFO.ratePosition(hz + sum[1] * LFO.FREQ_RANGE));
	}

	/** Pitch, Pitch 1 / 2 (exponential, P.PITCH_OCTAVES): marks on the oscillator's Semi fader */
	private static void pitch(final Out out, final Sources s, final int row, final int param) {
		if (!s.routed[row]) return;
		final float[] sum = new float[2];
		s.sum(row, ALL, sum);
		final float perOctave = 12f / 48f; // the Semi fader: ±24 semitones
		final float base = P.VAL[param];
		out.put(param, base + sum[0] * P.PITCH_OCTAVES * perOctave, base + sum[1] * P.PITCH_OCTAVES * perOctave);
	}

	/** Level 1 and 2 with their rows, then the crossfade (OscLevels): each level
	 * moves one way with either level and with the shift, so the corners hold the range */
	private static void oscLevels(final Out out, final Sources s) {
		if (!s.routed[ModMatrix.R_MIX] && !s.routed[ModMatrix.R_OSC1_LEVEL] && !s.routed[ModMatrix.R_OSC2_LEVEL]) return;
		final float[] l1 = new float[2], l2 = new float[2], mix = new float[2];
		s.sum(ModMatrix.R_OSC1_LEVEL, ALL, l1);
		s.sum(ModMatrix.R_OSC2_LEVEL, ALL, l2);
		s.sum(ModMatrix.R_MIX, ALL, mix);
		double lo1 = 9, hi1 = 0, lo2 = 9, hi2 = 0;
		for (int i = 0; i < 8; i++) {
			final double p1 = clamp01(P.VAL[P.OSC1_LEVEL] + l1[i & 1]), p2 = clamp01(P.VAL[P.OSC2_LEVEL] + l2[i >> 1 & 1]);
			final double[] g = OscLevels.shifted(OscLevels.TOP * p1 * p1 * p1 * p1, OscLevels.TOP * p2 * p2 * p2 * p2, mix[i >> 2]);
			lo1 = Math.min(lo1, g[0]);
			hi1 = Math.max(hi1, g[0]);
			lo2 = Math.min(lo2, g[1]);
			hi2 = Math.max(hi2, g[1]);
		}
		if (P.VAL_OSC1_MODE.sounds()) out.put(P.OSC1_LEVEL, OscLevels.fader(lo1), OscLevels.fader(hi1));
		if (P.VAL_OSC2_MODE.sounds()) out.put(P.OSC2_LEVEL, OscLevels.fader(lo2), OscLevels.fader(hi2));
	}

	/** everything that moves with the voice */
	private static void voiceTargets(final Out out, final Sources s, final float envLo1, final float envHi1, final float envLo2, final float envHi2,
			final float track1, final float track2) {
		final float[] sum = new float[2];
		oscillator(out, s, 0, P.VAL_OSC1_MODE);
		oscillator(out, s, 1, P.VAL_OSC2_MODE);
		pitch(out, s, ModMatrix.R_PITCH1, P.OSC1_TUNING);
		pitch(out, s, ModMatrix.R_PITCH2, P.OSC2_TUNING);
		filter(out, s, 0, envLo1, envHi1, track1);
		filter(out, s, 1, envLo2, envHi2, track2);
		if (s.routed[ModMatrix.R_NOISE]) {
			s.sum(ModMatrix.R_NOISE, ALL, sum);
			out.put(P.OSC_NOISE_LEVEL, root4(P.VALX[P.OSC_NOISE_LEVEL] + sum[0]), root4(P.VALX[P.OSC_NOISE_LEVEL] + sum[1]));
		}
		plain(out, s, ModMatrix.R_RING, P.OSC2_AM);
		oscLevels(out, s);
		quartic(out, s, ModMatrix.R_ENV_AMOUNT1, P.FILTER1_ENV_DEPTH);
		quartic(out, s, ModMatrix.R_ENV_AMOUNT2, P.FILTER2_ENV_DEPTH);
		plain(out, s, ModMatrix.R_DRIVE1, P.FILTER1_OVERLOAD);
		plain(out, s, ModMatrix.R_DRIVE2, P.FILTER2_OVERLOAD);
		plain(out, s, ModMatrix.R_FILTER_MIX, P.FILTER_PARALLEL_MIX);
		plain(out, s, ModMatrix.R_SPREAD, P.SPREAD);
		plain(out, s, ModMatrix.R_COLOR, P.LPG_COLOR);
		plain(out, s, ModMatrix.R_RESPONSE, P.LPG_RESPONSE);
		if (s.routed[ModMatrix.R_LEVEL]) {
			// a factor on the voice's level; the Volume fader is its fourth root
			s.sum(ModMatrix.R_LEVEL, ALL, sum);
			out.put(P.VOLUME, P.VAL[P.VOLUME] * root4(1 + sum[0]), P.VAL[P.VOLUME] * root4(1 + sum[1]));
		}
		rate(out, s, ModMatrix.R_LFO1_RATE, P.MOD_RATE, P.LFO1_SYNC);
		rate(out, s, ModMatrix.R_LFO2_RATE, P.LFO2_RATE, P.LFO2_SYNC);
	}

	/** Delay time, from the synth-wide sources (the LFOs at their Depth knobs):
	 * free only (synced, the fader picks note values and has no place for a
	 * time between them) */
	private static void delay(final Out out, final Sources s) {
		if (!s.routed[DELAY] || P.IS[P.DELAY_SYNC]) return;
		final float[] sum = new float[2];
		s.sum(DELAY, GLOBALS, sum);
		final float base = .001f + .999f * P.VALX[P.DELAY_RATE]; // DelayBase.baseRate
		out.put(P.DELAY_RATE, root4((base * (1 + .5f * sum[0]) - .001f) / .999f), root4((base * (1 + .5f * sum[1]) - .001f) / .999f));
	}

	/** the FX, Out Volume and Turing targets: the knob plus the global sources, 0..1 */
	private static void globals(final Out out, final Sources s) {
		final float[] sum = new float[2];
		for (int g = 0; g < ModMatrix.G_ROWS; g++) {
			final int param = GLOBAL_PARAM[g], row = GROW0 + g;
			if (param == 0 || !s.routed[row]) continue;
			s.sum(row, GLOBALS, sum);
			out.put(param, P.VAL[param] + sum[0], P.VAL[param] + sum[1]);
		}
	}

	/** a centred quartic control (Env Amount, FM Fine): its fader where VALXC + sum puts it */
	private static void quartic(final Out out, final Sources s, final int row, final int param) {
		if (!s.routed[row]) return;
		final float[] sum = new float[2];
		s.sum(row, ALL, sum);
		out.put(param, unquartic(P.VALXC[param] + sum[0]), unquartic(P.VALXC[param] + sum[1]));
	}

	private static float unquartic(final float x) {
		final float c = Math.max(-1f, Math.min(1f, x));
		return .5f + .5f * Math.signum(c) * (float) Math.sqrt(Math.sqrt(Math.abs(c)));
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

	/** the source tables viewNow and rangeNow fill (both synchronized: one look at a time) */
	private static final Sources VOICE_SOURCES = new Sources(), GLOBAL_SOURCES = new Sources(), RANGE_SOURCES = new Sources();

	private static synchronized String viewNow(final boolean sounding) {
		final Out out = new Out("/mod/view", false);
		if (!ENABLED || engine == null) return out.toString(); // (before the engine: the LFOs' tables need the sample rate)
		final AnalogSynthVoice v = shownVoice();
		if (v != null) {
			final Sources s = VOICE_SOURCES.clear();
			readLive(s, v);
			final float e1 = v.filter(1).viewEnv(), e2 = v.filter(2).viewEnv();
			track1 = v.filter(1).viewTrack();
			track2 = v.filter(2).viewTrack();
			voiceTargets(out, s, e1, e1, e2, e2, track1, track2);
			if (s.routed[ModMatrix.R_LFO1_DEPTH]) out.put(P.MOD_AMOUNT_BASE, s.amount1, s.amount1);
			if (s.routed[ModMatrix.R_LFO2_DEPTH]) out.put(P.LFO2_AMOUNT_BASE, s.amount2, s.amount2);
		}
		if (sounding) {
			// the global sources: the global LFOs at their Depth knobs (as named)
			final Sources s = GLOBAL_SOURCES.clear();
			final float g1 = LFO.GLOBAL.viewHz() > FAST_HZ ? LFO.GLOBAL.viewMiddle() : LFO.GLOBAL.bufferedValueAt(0);
			final float g2 = LFO.GLOBAL2.viewHz() > FAST_HZ ? LFO.GLOBAL2.viewMiddle() : LFO.GLOBAL2.bufferedValueAt(0);
			s.set(WHEEL, P.VAL[P.MOD_WHEEL]);
			s.set(PRESS, P.PRESSURE_GLOBAL);
			s.set(LFO1, -g1 * P.VAL[P.MOD_AMOUNT_BASE]);
			s.set(LFO2, -g2 * P.VAL[P.LFO2_AMOUNT_BASE]);
			s.set(TURING, P.TURING_GLOBAL);
			final float[] via = s.viaRoom;
			via[NONE] = 1;
			via[LFO1] = (1 - g1) * .5f;
			via[LFO2] = (1 - g2) * .5f;
			via[WHEEL] = P.VAL[P.MOD_WHEEL];
			via[PRESS] = P.PRESSURE_GLOBAL;
			via[TURING] = (P.TURING_GLOBAL + 1) * .5f;
			s.via = via;
			s.slots();
			delay(out, s);
			globals(out, s);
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
		final Sources s = RANGE_SOURCES.clear();
		readReach(s);
		voiceTargets(out, s, 0, 1, 0, 1, track1, track2);
		final float[] sum = new float[2];
		if (s.routed[ModMatrix.R_LFO1_DEPTH]) {
			s.sum(ModMatrix.R_LFO1_DEPTH, ALL, sum);
			out.put(P.MOD_AMOUNT_BASE, P.VAL[P.MOD_AMOUNT_BASE] + sum[0], P.VAL[P.MOD_AMOUNT_BASE] + sum[1]);
		}
		if (s.routed[ModMatrix.R_LFO2_DEPTH]) {
			s.sum(ModMatrix.R_LFO2_DEPTH, ALL, sum);
			out.put(P.LFO2_AMOUNT_BASE, P.VAL[P.LFO2_AMOUNT_BASE] + sum[0], P.VAL[P.LFO2_AMOUNT_BASE] + sum[1]);
		}
		ampEnv(out, s);
		// the delay: the global LFOs at their Depth knobs
		s.set(LFO1, -P.VAL[P.MOD_AMOUNT_BASE], -LFO.viewLow(P.VAL[P.MOD_LFO_TYPE]) * P.VAL[P.MOD_AMOUNT_BASE]);
		s.set(LFO2, -P.VAL[P.LFO2_AMOUNT_BASE], -LFO.viewLow(P.VAL[P.LFO2_TYPE]) * P.VAL[P.LFO2_AMOUNT_BASE]);
		delay(out, s);
		globals(out, s);
		return out.toString();
	}

	/** AnalogSynthVoice.scaleAmpEnv / EnvADSR.time: the Amp Env's Attack and
	 * Time (Decay, Release) targets, read at note-on / off, scale the time by
	 * 2^(±6 octaves); time = fader⁴, so the fader by 2^(1.5 · sum). With Loop
	 * and Sync, Attack and Decay are note values and aren't scaled. */
	private static void ampEnv(final Out out, final Sources s) {
		final float[] sum = new float[2];
		if (s.routed[ModMatrix.R_AMP_ATTACK]) {
			s.sum(ModMatrix.R_AMP_ATTACK, ALL, sum);
			clamp1(sum);
			if (!(P.IS[P.AMP_ENV_LOOP] && P.IS[P.AMP_ENV_SYNC])) envTime(out, P.AMP_ENV_A, sum);
		}
		if (s.routed[ModMatrix.R_AMP_TIME]) {
			s.sum(ModMatrix.R_AMP_TIME, ALL, sum);
			clamp1(sum);
			if (!(P.IS[P.AMP_ENV_LOOP] && P.IS[P.AMP_ENV_SYNC])) envTime(out, P.AMP_ENV_D, sum);
			envTime(out, P.AMP_ENV_R, sum);
		}
		// Env 1 and 2 Time, the same law on their Decay and Release
		if (s.routed[ModMatrix.R_ENV1_TIME]) {
			s.sum(ModMatrix.R_ENV1_TIME, ALL, sum);
			clamp1(sum);
			if (!(P.IS[P.MOD_ENV1_LOOP] && P.IS[P.MOD_ENV1_SYNC])) envTime(out, P.MOD_ENV1_D, sum);
			envTime(out, P.MOD_ENV1_R, sum);
		}
		if (s.routed[ModMatrix.R_ENV2_TIME]) {
			s.sum(ModMatrix.R_ENV2_TIME, ALL, sum);
			clamp1(sum);
			if (!(P.IS[P.MOD_ENV2_LOOP] && P.IS[P.MOD_ENV2_SYNC])) envTime(out, P.MOD_ENV2_D, sum);
			envTime(out, P.MOD_ENV2_R, sum);
		}
	}

	private static void clamp1(final float[] sum) {
		sum[0] = Math.max(-1f, Math.min(1f, sum[0]));
		sum[1] = Math.max(-1f, Math.min(1f, sum[1]));
	}

	private static void envTime(final Out out, final int param, final float[] sum) {
		final float v = P.VAL[param];
		out.put(param, v * (float) Math.pow(2, 1.5 * sum[0]), v * (float) Math.pow(2, 1.5 * sum[1]));
	}

	/** each envelope by its Attack parameter, as AnalogSynthVoice.envPosition counts them */
	private static final int[] ENVS = { P.AMP_ENV_A, P.FILTER1_ENV_A, P.FILTER2_ENV_A, P.MOD_ENV1_A, P.MOD_ENV2_A };

	/** "/env/view=attack path:position:position…;…": where the envelopes of
	 * every sounding voice are ({@link de.privatepublic.pi.synth.modules.mod.EnvADSR#viewPosition}):
	 * the newest note's first (-1 at rest), then the others' that run, equal
	 * ones once; an envelope at rest in every voice is left out */
	public static String envelopes() {
		final StringBuilder b = new StringBuilder("/env/view=");
		try {
			final AnalogSynth e = engine;
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			for (int i = 0; e != null && v != null && i < ENVS.length; i++) {
				if (i == 1 && !P.IS[P.FILTER1_ON] || i == 2 && !P.IS[P.FILTER2_ON]) continue;
				final java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
				all.add(envNow(v, i));
				for (int n = 0; n < P.POLYPHONY_MAX; n++) {
					final AnalogSynthVoice o = e.soundingVoice(n);
					if (o != null && o != v && o.envPosition(i) >= 0) all.add(envNow(o, i));
				}
				if (all.size() == 1 && all.contains("-1")) continue;
				if (b.charAt(b.length() - 1) != '=') b.append(';');
				b.append(P.OSC_PATH[ENVS[i]]).append(':').append(String.join(":", all));
			}
		} catch (RuntimeException e) {
			return failed("/env/view=\n", e);
		}
		return b.append('\n').toString();
	}

	private static String envNow(final AnalogSynthVoice v, final int env) {
		final float at = v.envPosition(env);
		return at < 0 ? "-1" : String.valueOf(Math.round(at * 100) / 100f);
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

	/** "/lfo/view=v,p|v,p...;v,p|...": LFO 1's and LFO 2's of every sounding
	 * voice, the newest note's first, then the others' (each voice runs its
	 * own): the wave now (-1..1, before Depth) and how much of the cycle is
	 * over (0..1). Voices in step (Unison, Sync) are one entry. "fast" where
	 * the newest note's is faster than {@link #FAST_HZ} (it would only alias),
	 * nothing in silence (the LFO module's display, lfoview.js).
	 * Turned over: pitch and cutoff take 1 - lfo, so a positive depth moves them
	 * the way the shapes are named (Down falls) and drawn. */
	public static String lfos() {
		try {
			final AnalogSynth e = engine;
			final AnalogSynthVoice v = ENABLED ? shownVoice() : null;
			if (e == null || v == null) return "/lfo/view=\n";
			return "/lfo/view=" + lfoNow(e, v, 1) + ";" + lfoNow(e, v, 2) + "\n";
		} catch (RuntimeException e) {
			return failed("/lfo/view=\n", e);
		}
	}

	private static String lfoNow(final AnalogSynth e, final AnalogSynthVoice newest, final int n) {
		if (newest.lfo(n).viewHz() > FAST_HZ) return "fast";
		final java.util.LinkedHashSet<String> all = new java.util.LinkedHashSet<>();
		all.add(lfoNow(newest.lfo(n)));
		for (int i = 0; i < P.POLYPHONY_MAX; i++) {
			final AnalogSynthVoice v = e.soundingVoice(i);
			if (v != null && v != newest && v.lfo(n).viewHz() <= FAST_HZ) all.add(lfoNow(v.lfo(n)));
		}
		return String.join("|", all);
	}

	private static String lfoNow(final LFO lfo) {
		final float v = -lfo.bufferedValueAt(0);
		return Math.round((v > 1 ? 1 : v < -1 ? -1 : v) * 50) / 50f + "," + Math.round(lfo.viewPhase() * 100) / 100f;
	}

}
