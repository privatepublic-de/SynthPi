package de.privatepublic.pi.synth.tools;

import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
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
		final String[] cases = { "Init VA", "Table", "Additive", "Exciter", "FM", "Granular, Voice", "Granular, long", "Granular, long, 8 grains",
				"Granular, long, 8 grains, spray", "Granular, long, dense short", "Granular, long, Key off",
				"West", "West, saw, deep", "West, OSC 2 on OSC 1", "Init VA, LPG", "West, LPG, Strike" };
		for (String c : cases) {
			if (!c.contains(only)) continue;
			final float[] v = P.defaultValues().clone();
			String s1 = SampleLibrary.BUNDLED[0], s2 = SampleLibrary.BUNDLED[0];
			if (c.equals("FM")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.FM);
			if (c.equals("Table")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.WAVETABLE);
			if (c.equals("Additive")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.ADDITIVE);
			if (c.equals("Exciter")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.EXITER);
			if (c.startsWith("Granular")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.GRANULAR);
			if (c.startsWith("West")) v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.WEST);
			if (c.contains("saw, deep")) {
				v[P.WEST1_MODWAVE] = v[P.WEST2_MODWAVE] = 1;
				v[P.WEST1_INDEX] = v[P.WEST2_INDEX] = .6f;
				v[P.WEST1_TIMBRE] = v[P.WEST2_TIMBRE] = .8f;
				v[P.WEST1_AM] = v[P.WEST2_AM] = .5f;
			}
			if (c.contains("on OSC 1")) v[P.WEST2_MODSRC] = 1;
			if (c.contains("LPG")) v[P.LPG_MODE] = .5f;
			if (c.contains("Strike")) { v[P.AMP_ENV_STRIKE] = 1; v[P.AMP_ENV_D] = .6f; }
			if (c.contains("long")) { s1 = longA; s2 = longB; }
			if (c.contains("8 grains")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = 1; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = .8f; }
			if (c.contains("spray")) { v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .8f; v[P.GRAN1_MOVEMENT] = v[P.GRAN2_MOVEMENT] = .95f; }
			if (c.contains("dense")) { v[P.GRAN1_WIDTH] = v[P.GRAN2_WIDTH] = .25f; v[P.GRAN1_DENSITY] = v[P.GRAN2_DENSITY] = 1; }
			if (c.contains("Key off")) { v[P.GRAN1_KEY] = v[P.GRAN2_KEY] = 0; v[P.GRAN1_SPRAY] = v[P.GRAN2_SPRAY] = .5f; }
			run(c, v, s1, s2, warm, measure, deadlineUs);
		}
		System.exit(0);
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
		// notes again every 5 s: grains start, voices are retriggered
		final int every = (int) (5 * P.SAMPLE_RATE_HZ / BUF);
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
