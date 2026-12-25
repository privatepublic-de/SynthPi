package de.privatepublic.pi.synth.tools;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * Render cost of the Granular and West engines against VA and FM: 8 held notes, both
 * oscillators, buffer 64, the defaults apart from the engine (filters on),
 * one thread. Per case: share of real time, the 99.9th percentile and the
 * slowest buffer against the buffer's deadline. Run it on the Pi.
 *
 * <pre>
 * java -Duser.home=HOME -cp SynthPi.jar de.privatepublic.pi.synth.tools.GrainBench [WARM_S] [MEASURE_S] [LONG_A.wav] [LONG_B.wav]
 * </pre>
 * LONG_A / LONG_B: long samples in HOME/synthpi/samples (the cache-bound case).
 */
public final class GrainBench {

	private static final int BUF = 64;
	private static final int[] CHORD = { 36, 43, 48, 55, 60, 64, 67, 72 };

	public static void main(String[] args) {
		final double warm = args.length > 0 ? Double.parseDouble(args[0]) : 15;
		final double measure = args.length > 1 ? Double.parseDouble(args[1]) : 15;
		final String longA = args.length > 2 ? args[2] : SampleLibrary.BUNDLED[1];
		final String longB = args.length > 3 ? args[3] : SampleLibrary.BUNDLED[3];
		final String only = args.length > 4 ? args[4] : "";
		P.POLYPHONY = 8;
		WaveTables.init();
		LFO.init();
		SampleLibrary.setSynchronous(true);
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		final double deadlineUs = BUF * 1e6 / P.SAMPLE_RATE_HZ;
		System.out.printf(Locale.ROOT, "buffer %d (%.0f µs), 8 voices, warm %.0f s, measured %.0f s%n", BUF, deadlineUs, warm, measure);
		System.out.printf(Locale.ROOT, "  %-36s %7s %9s %9s%n", "case", "load", "p99.9", "max");
		final String[] cases = { "Init VA", "Table", "Additive", "Exciter", "FM", "FM, OSC 1 into modulator", "FM, OSC 1 into carrier", "Granular, Voice", "Granular, long", "Granular, long, 8 grains",
				"Granular, long, 8 grains, spray", "Granular, long, dense short", "Granular, long, Key off",
				"Live, FM", "Live, FM, feedback", "Live, FM, feedback, +24 st", "Live, FM, frozen", "Live, FM, reverse, feedback", "Live, FM, worst", "Live, VA, feedback", "FM, Granular Voice",
				"West", "West, saw, deep", "West, OSC 2 on OSC 1", "Init VA, LPG", "West, LPG, Strike",
				"Init VA, routed", "Additive, routed", "Exciter, routed", "FM, routed", "Granular, Voice, routed", "West, routed",
				"Init VA, LPG, routed", "Modal", "Modal, Pluck", "Modal, Rain", "Modal, Blow", "Modal, Bow",
				"Modal, OSC 2 on OSC 1", "Modal, routed", "Modal, restruck", "Modal, Pluck, restruck", "Modal, Blow, restruck" };
		for (String c : cases) {
			if (!c.contains(only)) continue;
			final float[] v = P.defaultValues().clone();
			String s1 = SampleLibrary.BUNDLED[0], s2 = SampleLibrary.BUNDLED[0];
			if (c.startsWith("FM")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.FM);
			if (c.endsWith("into modulator")) v[P.FM2_OSC1] = .15f;
			if (c.endsWith("into carrier")) v[P.FM2_OSC1] = .85f;
			if (c.startsWith("Live") || c.equals("FM, Granular Voice")) {
				// OSC 1 into OSC 2's grains (LiveGrains), against the same pair with a sample
				v[P.OSC_MODE] = P.modeValue(c.contains("VA") ? P.OscillatorMode.BLEP : P.OscillatorMode.FM);
				v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
				v[P.GRAN2_SOURCE] = c.startsWith("Live") ? 1 : 0;
				v[P.GRAN2_POSITION] = .35f;
				if (c.contains("feedback") || c.contains("worst")) v[P.GRAN2_FEEDBACK] = .8f;
				if (c.contains("+24") || c.contains("worst")) v[P.OSC2_TUNING] = 1;
				if (c.contains("frozen")) v[P.GRAN2_MOVEMENT] = .5f;
				if (c.contains("reverse")) v[P.GRAN2_REVERSE] = 1;
				if (c.contains("worst")) { v[P.GRAN2_WIDTH] = 1; v[P.GRAN2_DENSITY] = .8f; v[P.GRAN2_SPRAY] = .8f; v[P.GRAN2_REVERSE] = .5f; }
			}
			if (c.equals("Table")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.WAVETABLE);
			if (c.startsWith("Additive")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.ADDITIVE);
			if (c.startsWith("Exciter")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.EXITER);
			if (c.startsWith("Granular")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
			if (c.startsWith("West")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.WEST);
			if (c.contains("saw, deep")) {
				v[P.WEST1_MODWAVE] = v[P.WEST2_MODWAVE] = 1;
				v[P.WEST1_INDEX] = v[P.WEST2_INDEX] = .6f;
				v[P.WEST1_TIMBRE] = v[P.WEST2_TIMBRE] = .8f;
				v[P.WEST1_AM] = v[P.WEST2_AM] = .5f;
			}
			if (c.contains("on OSC 1")) v[P.WEST2_MODSRC] = 1;
			// played: the chord again every 250 ms, with vibrato (LFO 1 on Pitch, slot 2)
			if (c.contains("restruck")) v[P.SLOT2_DEPTH] = .65f;
			if (c.startsWith("Modal")) {
				// OSC 2's alone: OSC 1 the defaults' VA beside it
				v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.MODAL);
				for (int e = 0; e < 5; e++) {
					if (c.contains(ModalOscillator.EXCITER_NAMES[e])) v[P.MODAL2_EXCITER] = ModalOscillator.exciterValue(e, true);
				}
				if (c.contains("on OSC 1")) {
					v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.BLEP);
					v[P.MODAL2_EXCITER] = ModalOscillator.exciterValue(ModalOscillator.EXT, true);
				}
			}
			if (c.contains("LPG")) v[P.LPG_MODE] = .5f;
			if (c.contains("Strike")) { v[P.AMP_ENV_STRIKE] = 1; v[P.AMP_ENV_D] = .6f; }
			if (c.contains("long")) { s1 = longA; s2 = longB; }
			if (c.contains("8 grains")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = 1; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = .8f; }
			if (c.contains("spray")) { v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .8f; v[P.GRAN1_MOVEMENT] = v[P.GRAN2_MOVEMENT] = .95f; }
			if (c.contains("dense")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = .25f; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = 1; }
			if (c.contains("Key off")) { v[P.GRAN1_KEY] = v[P.GRAN2_KEY] = 0; v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .5f; }
			if (c.endsWith("routed")) route(v);
			run(c, v, s1, s2, warm, measure, deadlineUs);
		}
		System.exit(0);
	}

	/** All 12 slots on phase 3's targets, from LFO 1 (moving every chunk): the
	 * engine's new ones on both oscillators, then the voice's, the last on a
	 * global one. The worst case for the targets read once per chunk. */
	private static void route(final float[] v) {
		final P.OscillatorMode m = P.selectedOscillatorMode(v[P.OSC_MODE]);
		final java.util.List<Integer> t = new java.util.ArrayList<>();
		final int[][] eng = { { ModMatrix.K_VA_SUB }, {}, { ModMatrix.K_ADD_SHIMMER }, { ModMatrix.K_EXC_DAMPING, ModMatrix.K_EXC_DECAY },
			{ ModMatrix.K_FM_FINE, ModMatrix.K_FM_OSC1 }, { ModMatrix.K_GRAN_DENSITY, ModMatrix.K_GRAN_MOVEMENT, ModMatrix.K_GRAN_SPRAY },
			{ ModMatrix.K_WEST_SYMMETRY, ModMatrix.K_WEST_AM },
			{ ModMatrix.K_MODAL_GEOMETRY, ModMatrix.K_MODAL_BRIGHTNESS, ModMatrix.K_MODAL_DAMPING, ModMatrix.K_MODAL_POSITION }, {} };
		for (int osc = 1; osc <= 2; osc++) for (int k : eng[m.ordinal()]) t.add(ModMatrix.oscTarget(osc, m, k));
		for (int c = ModMatrix.T_ENV_AMOUNT1; t.size() < ModMatrix.SLOTS - 1; c++) t.add(c);
		t.add(ModMatrix.T_REVERB_AMOUNT);
		v[P.MOD_AMOUNT_BASE] = .8f;
		v[P.MOD_RATE] = .5f;
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			v[ModMatrix.param(sl, ModMatrix.F_SOURCE)] = ModMatrix.value(ModMatrix.S_LFO1);
			v[ModMatrix.param(sl, ModMatrix.F_TARGET)] = ModMatrix.value(t.get(sl));
			v[ModMatrix.param(sl, ModMatrix.F_DEPTH)] = .8f;
			v[ModMatrix.param(sl, ModMatrix.F_VIA)] = ModMatrix.value(sl % 2 == 0 ? ModMatrix.S_NONE : ModMatrix.S_ENV1);
			v[ModMatrix.param(sl, ModMatrix.F_INVERT)] = 0f;
		}
	}

	private static void run(String name, float[] v, String s1, String s2, double warm, double measure, double deadlineUs) {
		P.setToDefaults();
		Seeds.reset(0xBE7CL);
		SampleLibrary.select(1, s1);
		SampleLibrary.select(2, s2);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(BUF), R = FloatBuffer.allocate(BUF);
		final List<FloatBuffer> bufs = List.of(L, R);
		final int warmBufs = (int) (warm * P.SAMPLE_RATE_HZ / BUF), measBufs = (int) (measure * P.SAMPLE_RATE_HZ / BUF);
		final long[] t = new long[measBufs];
		// notes again every 5 s (restruck: every 250 ms): grains start, voices are retriggered
		final int every = (int) ((name.contains("restruck") ? .25 : 5) * P.SAMPLE_RATE_HZ / BUF);
		for (int b = 0; b < warmBufs + measBufs; b++) {
			if (b % every == 0) for (int n : CHORD) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, n, 100, 0);
			L.rewind(); R.rewind();
			final long t0 = System.nanoTime();
			P.interpolate();
			s.process(bufs, BUF);
			final long dt = System.nanoTime() - t0;
			if (b >= warmBufs) t[b - warmBufs] = dt;
		}
		long sum = 0;
		for (long x : t) sum += x;
		Arrays.sort(t);
		final double meanUs = sum / 1e3 / t.length;
		System.out.printf(Locale.ROOT, "  %-36s %6.1f %% %6.0f µs %6.0f µs%n", name, 100 * meanUs / deadlineUs,
				t[(int) (t.length * .999)] / 1e3, t[t.length - 1] / 1e3);
	}
}
