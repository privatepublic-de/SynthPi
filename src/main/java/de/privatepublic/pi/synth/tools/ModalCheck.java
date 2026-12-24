package de.privatepublic.pi.synth.tools;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.nio.FloatBuffer;
import java.util.List;
import java.util.Locale;

import javax.sound.midi.ShortMessage;

import de.privatepublic.pi.synth.OscLevels;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.util.Seeds;

/**
 * Checks the Modal engine through the real synth, offline: levels by
 * exciter, key and Geometry against Init VA (the output gain is fitted from
 * these), OSC 1 as exciter across Damping and detuned, pitch, extreme and
 * NaN settings, repeatable renders, and the render cost.
 *
 *   java -cp target/SynthPi-1.0.0-SNAPSHOT-boxed.jar de.privatepublic.pi.synth.tools.ModalCheck [--wav DIR]
 */
public class ModalCheck {

	private static final int BUF = 64;
	private static int problems = 0;

	public static void main(final String[] args) throws IOException {
		Locale.setDefault(Locale.ROOT);
		P.setToDefaults();
		final float sr = P.SAMPLE_RATE_HZ;
		final int from = (int) (.05 * sr), to = (int) (.55 * sr);

		final double vaDb = rmsDb(render(P.defaultValues().clone(), new int[] { 48 }, 1.5), from, to);
		System.out.printf("== Levels: RMS over 50–550 ms and peak, against Init VA at C3 (%.1f dB RMS)%n", vaDb);
		for (P.OscillatorMode m : new P.OscillatorMode[] { P.OscillatorMode.EXITER, P.OscillatorMode.FM, P.OscillatorMode.WEST }) {
			final float[] v = P.defaultValues().clone();
			v[P.OSC_MODE] = v[P.OSC2_MODE] = P.modeValue(m);
			final float[] y = render(v, new int[] { 48 }, 1.0);
			System.out.printf("  %-8s defaults, C3: %+6.1f / peak %5.1f dBFS%n", m.label(), rmsDb(y, from, to) - vaDb, peakDb(y));
		}
		final float[] geos = { .1f, .27f, .6f, .75f, .95f };
		final int[] notes = { 36, 48, 60, 72, 84 };
		for (int e = 0; e < 5; e++) {
			System.out.println(ModalOscillator.EXCITER_NAMES[e] + "   (rows: Geometry; columns: C1 C2 C3 C4 C5 → RMS dB rel. / peak dBFS)");
			for (float g : geos) {
				System.out.printf("  %-11s", ModalOscillator.geometryName(g));
				for (int note : notes) {
					final float[] v = modal(e, false);
					v[P.MODAL2_GEOMETRY] = g;
					final float[] y = render(v, new int[] { note }, 1.0);
					System.out.printf("  %+6.1f/%5.1f", rmsDb(y, from, to) - vaDb, peakDb(y));
					check(null, y);
				}
				System.out.println();
			}
		}

		System.out.println();
		System.out.println("== OSC 1 (VA saw) as OSC 2's exciter, OSC 2 alone, C3: RMS dB rel. Init VA over 1.5–2 s; in tune / +5 ¢ / vibrato");
		for (float damp : new float[] { 0f, .3f, .6f, .8f, 1f }) {
			System.out.printf("  Damping %.1f (%s): ", 1 - damp, FancyMs(ModalOscillator.ringSeconds(1 - damp)));
			for (int k = 0; k < 3; k++) {
				final float[] v = modal(ModalOscillator.EXT, true);
				v[P.MODAL2_DAMPING] = 1 - damp; // the fader: up = more damping
				v[P.MODAL2_GEOMETRY] = .27f;
				// +5 ¢: OSC 1's Fine (VALXC × 100 ¢)
				if (k == 1) v[P.OSC1_TUNING_FINE] = .5f + .5f * (float) Math.pow(.05, .25);
				final float[] y = k == 2 ? renderVibrato(v) : render(v, new int[] { 48 }, 2.0);
				System.out.printf("  %+6.1f", rmsDb(y, (int) (1.5 * sr), (int) (2 * sr)) - vaDb);
				check(null, y);
			}
			System.out.println();
		}

		System.out.println();
		System.out.println("== OSC 1 drive: ring-out after note-off (time to fall 40 dB), C3, Amp Env release long; Choke Free / 10 ¢ / ½ / 1");
		for (float damp : new float[] { .2f, .4f, .6f, .8f, 1f }) {
			System.out.printf("  Damping %.1f (%s):", 1 - damp, FancyMs(ModalOscillator.ringSeconds(1 - damp)));
			for (float width : new float[] { 0f, .001f, .5f, 1f }) {
				final float[] v = modal(ModalOscillator.EXT, true);
				v[P.MODAL2_DAMPING] = 1 - damp;
				v[P.MODAL2_GEOMETRY] = .27f;
				v[P.MODAL2_META] = width;
				v[P.AMP_ENV_R] = 1;
				final float[] y = renderReleased(v, 48, 1.5, 6);
				final float t = fall(y, (int) (1.5 * sr), 40);
				System.out.printf("  %7s", Float.isInfinite(t) ? "> 4.4 s" : FancyMs(t));
			}
			System.out.println();
		}

		// what Free is for: the signal stops, the key stays down
		System.out.println();
		System.out.println("== OSC 1 drive, key held: after a short pluck of OSC 1 (time from the note-on until 40 dB under the loudest 20 ms), C3; Choke Free / 10 ¢ / 200 ¢");
		for (float damp : new float[] { 0f, .3f, .6f, .9f }) {
			System.out.printf("  Damping %.1f (%s):", damp, FancyMs(ModalOscillator.ringSeconds(damp)));
			for (float width : new float[] { 0f, .001f, 1f }) {
				final float[] v = modal(ModalOscillator.EXT, true);
				v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.EXITER); // a pluck, damped at once
				v[P.EXC1_DAMPING] = 1;
				v[P.EXC1_DECAY] = 0;
				v[P.MODAL2_DAMPING] = damp;
				v[P.MODAL2_GEOMETRY] = .27f;
				v[P.MODAL2_META] = width;
				final float[] y = render(v, new int[] { 48 }, 8);
				check("held ring", y);
				final float t = lastAbove(y, 40);
				System.out.printf("  %7s", t > 7.9f ? "> 7.9 s" : FancyMs(t));
			}
			System.out.println();
		}

		System.out.println();
		System.out.println("== Pitch: the strongest partial near the note (Mallet, Geometry Harmonic, Position .3)");
		for (int note : new int[] { 36, 48, 60, 72, 84, 96 }) {
			final float[] v = modal(ModalOscillator.MALLET, false);
			v[P.MODAL2_GEOMETRY] = .27f;
			final float[] y = render(v, new int[] { note }, 1.0);
			final double f0 = 440 * Math.pow(2, (note - 69) / 12.0);
			double best = 0, bestCents = 0;
			for (double c = -60; c <= 60; c += 1) {
				final double a = goertzel(y, (int) (.1 * sr), (int) (.9 * sr), f0 * Math.pow(2, c / 1200) / sr);
				if (a > best) { best = a; bestCents = c; }
			}
			final boolean ok = Math.abs(bestCents) <= 5;
			if (!ok) problems++;
			System.out.printf("  note %d: %+.0f ¢ %s%n", note, bestCents, ok ? "" : "PROBLEM");
		}

		System.out.println();
		System.out.println("== Extremes and NaN");
		final int[] params = { P.MODAL2_GEOMETRY, P.MODAL2_BRIGHTNESS, P.MODAL2_DAMPING, P.MODAL2_POSITION, P.MODAL2_TIMBRE,
				P.MODAL2_CONTOUR, P.MODAL2_META };
		for (int e = 0; e < 5; e++) {
			for (int p : params) {
				for (float x : new float[] { 0, 1, Float.NaN }) {
					final float[] v = modal(e, false);
					v[p] = x;
					check(ModalOscillator.EXCITER_NAMES[e] + " param " + p + " = " + x, render(v, new int[] { 24, 60, 103 }, 2.0));
				}
			}
		}
		{
			final float[] v = modal(ModalOscillator.EXT, true);
			v[P.MODAL2_DAMPING] = 0; // the longest ring
			v[P.MODAL2_META] = 0;
			OscLevels.setMix(v, 1, 1);
			check("OSC 1 drive, Damping 0, Choke Free, full level", render(v, new int[] { 24, 60, 103 }, 4.0));
		}
		System.out.println("  " + (problems == 0 ? "all finite and under 8" : "see PROBLEM lines"));

		System.out.println();
		System.out.println("== Repeatable");
		for (int e = 0; e < 5; e++) {
			final float[] a = render(modal(e, false), new int[] { 48, 55, 64 }, 1), b = render(modal(e, false), new int[] { 48, 55, 64 }, 1);
			final boolean same = java.util.Arrays.equals(a, b);
			if (!same) problems++;
			System.out.printf("  %-7s %s%n", ModalOscillator.EXCITER_NAMES[e], same ? "identical" : "DIFFER: PROBLEM");
		}

		System.out.println();
		System.out.println("== Cost: 8 voices (C2, all modes live), VA OSC 1 + Modal OSC 2, buffer 64; ns per buffer, best of 3 × 3 s");
		final double va = cost(P.defaultValues().clone());
		System.out.printf("  Init VA          %8.0f ns%n", va);
		for (int e = 0; e < 5; e++) {
			final float[] v = modal(e, false);
			OscLevels.setMix(v, .5f, .8f); // with OSC 1's VA
			System.out.printf("  Modal %-10s %8.0f ns (×%.2f)%n", ModalOscillator.EXCITER_NAMES[e], cost(v), cost(v) / va);
		}

		final int w = java.util.Arrays.asList(args).indexOf("--wav");
		if (w >= 0) wavs(new File(args[w + 1]));

		System.out.println();
		System.out.println(problems == 0 ? "OK" : problems + " PROBLEMS");
	}

	private static String FancyMs(final float s) {
		return s < 1 ? Math.round(s * 1000) + " ms" : String.format("%.1f s", s);
	}

	/** Defaults with Modal on OSC 2 (its engine alone: OSC 1 can't play it) on exciter e,
	 * heard alone (OSC 1·2 at OSC 2; {@code second}: OSC 1 a VA saw, for OSC 1 as exciter), filters off */
	static float[] modal(final int e, final boolean second) {
		final float[] v = P.defaultValues().clone();
		v[P.OSC_MODE] = P.modeValue(P.OscillatorMode.BLEP);
		v[P.OSC2_MODE] = P.modeValue(P.OscillatorMode.MODAL);
		v[P.MODAL2_EXCITER] = ModalOscillator.exciterValue(e, true);
		OscLevels.setMix(v, 1, .8f);
		v[P.FILTER1_ON] = v[P.FILTER2_ON] = 0;
		// no slot modulation: the defaults' LFO 1 on Pitch and Cutoff
		v[P.SLOT1_DEPTH] = v[P.SLOT2_DEPTH] = .5f;
		return v;
	}

	/** held notes, the release cut */
	static float[] render(final float[] v, final int[] notes, final double seconds) {
		P.setToDefaults();
		Seeds.reset(0x30DA1L);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(BUF), R = FloatBuffer.allocate(BUF);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, BUF); }
		final float sr = P.SAMPLE_RATE_HZ;
		final float[] out = new float[(int) (seconds * sr / BUF) * BUF];
		for (int n : notes) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, n, 96, 0);
		for (int o = 0; o < out.length; o += BUF) {
			L.rewind(); R.rewind();
			P.interpolate();
			s.process(bufs, BUF);
			for (int i = 0; i < BUF; i++) out[o + i] = L.get(i) + R.get(i);
		}
		return out;
	}

	/** a note held {@code hold} s, then released; {@code total} s in all */
	static float[] renderReleased(final float[] v, final int note, final double hold, final double total) {
		P.setToDefaults();
		Seeds.reset(0x30DA1L);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(BUF), R = FloatBuffer.allocate(BUF);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int i = 0; i < 8; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, BUF); }
		final float sr = P.SAMPLE_RATE_HZ;
		final float[] out = new float[(int) (total * sr / BUF) * BUF];
		s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, note, 96, 0);
		boolean off = false;
		for (int o = 0; o < out.length; o += BUF) {
			if (!off && o >= hold * sr) { s.onMidiNoteMessage(null, ShortMessage.NOTE_OFF, note, 0, 0); off = true; }
			L.rewind(); R.rewind();
			P.interpolate();
			s.process(bufs, BUF);
			for (int i = 0; i < BUF; i++) out[o + i] = L.get(i) + R.get(i);
		}
		return out;
	}

	/** seconds from {@code from} until the 20 ms RMS has fallen {@code db} below the 20 ms before {@code from} */
	static float fall(final float[] y, final int from, final double db) {
		final int w = (int) (.02 * P.SAMPLE_RATE_HZ);
		final double ref = rmsDb(y, from - w, from);
		for (int i = from; i + w < y.length; i += w / 2) {
			if (rmsDb(y, i, i + w) < ref - db) return (i - from) / P.SAMPLE_RATE_HZ;
		}
		return Float.POSITIVE_INFINITY;
	}

	/** seconds until the 20 ms RMS stays {@code db} below its loudest */
	static float lastAbove(final float[] y, final double db) {
		final int w = (int) (.02 * P.SAMPLE_RATE_HZ);
		double max = -200;
		for (int i = 0; i + w <= y.length; i += w) max = Math.max(max, rmsDb(y, i, i + w));
		int last = 0;
		for (int i = 0; i + w <= y.length; i += w) if (rmsDb(y, i, i + w) > max - db) last = i + w;
		return last / P.SAMPLE_RATE_HZ;
	}

	/** C3 held 2 s with LFO 1 on Pitch 1 (OSC 1 alone), 5 Hz, ±20 ¢ */
	static float[] renderVibrato(final float[] v) {
		final float[] w = v.clone();
		w[P.SLOT_FIRST] = de.privatepublic.pi.synth.modules.mod.ModMatrix.value(de.privatepublic.pi.synth.modules.mod.ModMatrix.S_LFO1);
		w[P.SLOT_FIRST + 1] = de.privatepublic.pi.synth.modules.mod.ModMatrix.value(de.privatepublic.pi.synth.modules.mod.ModMatrix.T_PITCH1);
		w[P.SLOT_FIRST + 2] = .5f + .5f * (float) Math.pow(20.0 / 1200 / P.PITCH_OCTAVES / 12 * 12, .25); // ±20 ¢
		return render(w, new int[] { 48 }, 2.0);
	}

	private static void check(final String what, final float[] y) {
		double peak = 0;
		boolean finite = true;
		for (float x : y) { if (!Float.isFinite(x)) finite = false; else peak = Math.max(peak, Math.abs(x)); }
		final boolean ok = finite && peak < 8;
		if (!ok) problems++;
		if (what != null && !ok) System.out.printf("  %-50s peak %.2f %s%n", what, peak, finite ? "PROBLEM" : "NOT FINITE: PROBLEM");
	}

	static double rmsDb(final float[] y, final int from, final int to) {
		double s = 0;
		for (int i = from; i < Math.min(to, y.length); i++) s += y[i] * y[i];
		return 10 * Math.log10(s / Math.max(1, Math.min(to, y.length) - from) + 1e-20);
	}

	static double peakDb(final float[] y) {
		double m = 0;
		for (float x : y) m = Math.max(m, Math.abs(x));
		return 20 * Math.log10(m + 1e-20);
	}

	static double goertzel(final float[] b, final int from, final int to, final double f) {
		final double w = 2 * Math.PI * f, c = 2 * Math.cos(w);
		double s1 = 0, s2 = 0;
		for (int i = from; i < to; i++) { final double s0 = b[i] + c * s1 - s2; s2 = s1; s1 = s0; }
		final double re = s1 - s2 * Math.cos(w), im = s2 * Math.sin(w);
		return Math.sqrt(re * re + im * im);
	}

	static double cost(final float[] v) {
		P.setToDefaults();
		Seeds.reset(1);
		final AnalogSynth s = new AnalogSynth(false);
		P.setAllAtBufferStart(v);
		final FloatBuffer L = FloatBuffer.allocate(BUF), R = FloatBuffer.allocate(BUF);
		final List<FloatBuffer> bufs = List.of(L, R);
		for (int n = 36; n < 44; n++) s.onMidiNoteMessage(null, ShortMessage.NOTE_ON, n, 96, 0);
		final int buffers = (int) (3 * P.SAMPLE_RATE_HZ / BUF);
		for (int i = 0; i < buffers; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, BUF); }
		long best = Long.MAX_VALUE;
		for (int rep = 0; rep < 3; rep++) {
			final long t0 = System.nanoTime();
			for (int i = 0; i < buffers; i++) { L.rewind(); R.rewind(); P.interpolate(); s.process(bufs, BUF); }
			best = Math.min(best, System.nanoTime() - t0);
		}
		return best / (double) buffers;
	}

	private static void wavs(final File dir) throws IOException {
		dir.mkdirs();
		for (int e = 0; e < 5; e++) {
			final float[] v = modal(e, false);
			final float[] y = new float[(int) (P.SAMPLE_RATE_HZ * 8)];
			int o = 0;
			for (int note : new int[] { 48, 55, 60, 67 }) {
				final float[] z = render(v, new int[] { note }, 2.0);
				System.arraycopy(z, 0, y, o, z.length);
				o += z.length;
			}
			write(new File(dir, "modal-" + ModalOscillator.EXCITER_NAMES[e].toLowerCase() + ".wav"), y);
		}
	}

	private static void write(final File f, final float[] buf) throws IOException {
		try (DataOutputStream o = new DataOutputStream(new BufferedOutputStream(new FileOutputStream(f)))) {
			final int n = buf.length, sr = (int) P.SAMPLE_RATE_HZ;
			o.writeBytes("RIFF"); o.writeInt(Integer.reverseBytes(36 + n * 2)); o.writeBytes("WAVEfmt ");
			o.writeInt(Integer.reverseBytes(16)); o.writeShort(Short.reverseBytes((short) 1)); o.writeShort(Short.reverseBytes((short) 1));
			o.writeInt(Integer.reverseBytes(sr)); o.writeInt(Integer.reverseBytes(sr * 2));
			o.writeShort(Short.reverseBytes((short) 2)); o.writeShort(Short.reverseBytes((short) 16));
			o.writeBytes("data"); o.writeInt(Integer.reverseBytes(n * 2));
			for (float x : buf) o.writeShort(Short.reverseBytes((short) Math.round(Math.max(-1, Math.min(1, x)) * 32767)));
		}
	}
}
