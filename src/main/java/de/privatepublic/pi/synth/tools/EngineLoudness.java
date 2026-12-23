package de.privatepublic.pi.synth.tools;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.GridSlots;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.PatchParts;
import de.privatepublic.pi.synth.Randomizer;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * How loud each engine is as the random patches set it: N rolls of its
 * oscillator part alone (Level .8, no filter, sub, noise, routings or
 * effects, a plain held envelope) at C2, C4 and C6, the loudest 400 ms of
 * 3 s, K-weighted (ITU-R BS.1770). The randomiser's loudness laws
 * (OscLoudness) come from here: run it after a new engine, a changed output
 * level or other ranges in the randomiser.
 *
 * <pre>
 * java -cp SynthPi.jar de.privatepublic.pi.synth.tools.EngineLoudness [N] [SEED] [--engine NAME] [--driven] [--dump]
 * </pre>
 *
 * {@code --driven}: OSC 2 as Modal with OSC 1's signal as exciter.
 * {@code --dump}: a line per roll with its oscillator parameters.
 */
public final class EngineLoudness {

	private static final int[] KEYS = { 36, 60, 84 };
	private static final double HOLD_S = 3, WIN_S = .4;

	public static void main(final String[] args) {
		int n = 100;
		long seed = 1;
		String only = null;
		boolean dump = false, driven = false;
		int plain = 0;
		for (int i = 0; i < args.length; i++) {
			if (args[i].equals("--engine")) only = args[++i];
			else if (args[i].equals("--dump")) dump = true;
			else if (args[i].equals("--driven")) driven = true;
			else if (plain++ == 0) n = Integer.parseInt(args[i]);
			else seed = Long.parseLong(args[i]);
		}
		P.POLYPHONY = 6;
		WaveTables.init();
		SampleLibrary.setSynchronous(true);
		SampleLibrary.init(P.SAMPLE_RATE_HZ);
		LFO.init();
		for (final P.OscillatorMode m : P.OscillatorMode.values()) {
			if (!m.sounds() || (only != null && !only.equalsIgnoreCase(m.label()))) continue;
			if (driven && m != P.OscillatorMode.MODAL) continue;
			Randomizer.seed(seed);
			final List<Double> all = new ArrayList<>();
			for (int i = 0; i < n; i++) {
				final float[] v;
				if (driven) {
					do Randomizer.randomize(P.OscillatorMode.BLEP, m);
					while (P.TARGET_VAL[P.MODAL2_EXCITER] < 1);
				}
				else Randomizer.randomize(m, P.OscillatorMode.OFF);
				v = alone(P.TARGET_VAL.clone(), driven);
				final double[] db = new double[KEYS.length];
				double sum = 0;
				for (int k = 0; k < KEYS.length; k++) {
					db[k] = Math.max(-90, render(v, KEYS[k]));
					sum += db[k];
				}
				all.add(sum / KEYS.length);
				if (dump) {
					final StringBuilder b = new StringBuilder("ROLL\t" + m.label() + "\t" + Randomizer.lastArchetype()
							+ "\t" + SampleLibrary.selected(driven ? 2 : 1));
					for (final double d : db) b.append(String.format(Locale.ROOT, "\t%.2f", d));
					for (int ix = 0; ix < v.length; ix++) {
						if (PatchParts.isOscPart(ix)) b.append(String.format(Locale.ROOT, "\t%s=%.4f", P.OSC_PATH[ix], v[ix]));
					}
					System.out.println(b);
				}
			}
			Collections.sort(all);
			System.out.printf(Locale.ROOT, "LOUD %-9s%s n %d  median %6.1f  quartiles %6.1f %6.1f  p10 %6.1f  p90 %6.1f%n", m.label(), driven ? " driven" : "",
				n, all.get(n / 2), all.get(n / 4), all.get(n * 3 / 4), all.get(n / 10), all.get(n * 9 / 10));
		}
		System.exit(0);
	}

	/** The roll's oscillator part over a plain voice. */
	private static float[] alone(final float[] roll, final boolean second) {
		final float[] v = P.defaultValues().clone();
		for (int i = 0; i < v.length; i++) if (PatchParts.isOscPart(i)) v[i] = roll[i];
		GridSlots.clearSlots(v);
		v[P.OSC1_LEVEL] = second ? 0 : .8f;
		v[P.OSC2_LEVEL] = second ? .8f : 0;
		v[P.OSC_SUB_VOLUME] = v[P.OSC2_SUB_VOLUME] = v[P.OSC_NOISE_LEVEL] = v[P.OSC2_AM] = v[P.OSC2_SYNC] = 0;
		v[P.OSC2_TUNING] = v[P.OSC2_TUNING_FINE] = .5f;
		v[P.FILTER1_ON] = v[P.FILTER2_ON] = 0;
		v[P.CHORUS_DEPTH] = v[P.DELAY_WET] = v[P.REVERB_ONE_KNOB] = v[P.OVERDRIVE] = 0;
		v[P.AMP_ENV_A] = .1f;
		v[P.AMP_ENV_S] = 1;
		v[P.AMP_ENV_VELOCITY_SENS] = 0;
		v[P.VOLUME] = .6f; // far from the limiter
		return v;
	}

	private static double render(final float[] v, final int key) {
		P.setToDefaults();
		Seeds.reset(0x5EEDL);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final int n = P.SAMPLE_BUFFER_SIZE;
		final double rate = P.SAMPLE_RATE_HZ;
		final FloatBuffer l = FloatBuffer.allocate(n), r = FloatBuffer.allocate(n);
		final List<FloatBuffer> out = List.of(l, r);
		for (int i = 0; i < 8; i++) { l.rewind(); r.rewind(); P.interpolate(); s.process(out, n); }
		s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, key, 100, 0);
		final KWeight kl = new KWeight(rate), kr = new KWeight(rate);
		final int bufs = (int) (HOLD_S * rate / n), win = (int) (WIN_S * rate / n);
		final double[] power = new double[bufs];
		double run = 0, best = 0;
		for (int b = 0; b < bufs; b++) {
			l.rewind(); r.rewind();
			P.interpolate();
			s.process(out, n);
			for (int i = 0; i < n; i++) {
				final double x = kl.next(l.get(i)), y = kr.next(r.get(i));
				power[b] += (x * x + y * y) / 2;
			}
			run += power[b];
			if (b >= win) run -= power[b - win];
			best = Math.max(best, run);
		}
		ParamFuzz.forgetReceivers();
		return 10 * Math.log10(best / (win * n) + 1e-12);
	}

	/** BS.1770's two filters: a shelf over ~1.7 kHz, a high-pass at 38 Hz. */
	static final class KWeight {
		private final double[] b1 = new double[3], a1 = new double[3], b2 = { 1, -2, 1 }, a2 = new double[3];
		private double p1, p2, q1, q2;

		KWeight(final double rate) {
			double k = Math.tan(Math.PI * 1681.974450955533 / rate);
			double q = .7071752369554196;
			final double vh = Math.pow(10, 3.999843853973347 / 20), vb = Math.pow(vh, .4996667741545416);
			double a0 = 1 + k / q + k * k;
			b1[0] = (vh + vb * k / q + k * k) / a0;
			b1[1] = 2 * (k * k - vh) / a0;
			b1[2] = (vh - vb * k / q + k * k) / a0;
			a1[1] = 2 * (k * k - 1) / a0;
			a1[2] = (1 - k / q + k * k) / a0;
			k = Math.tan(Math.PI * 38.13547087602444 / rate);
			q = .5003270373238773;
			a0 = 1 + k / q + k * k;
			a2[1] = 2 * (k * k - 1) / a0;
			a2[2] = (1 - k / q + k * k) / a0;
		}

		double next(final double x) {
			final double y = b1[0] * x + p1;
			p1 = b1[1] * x - a1[1] * y + p2;
			p2 = b1[2] * x - a1[2] * y;
			final double z = b2[0] * y + q1;
			q1 = b2[1] * y - a2[1] * z + q2;
			q2 = b2[2] * y - a2[2] * z;
			return z;
		}
	}
}
