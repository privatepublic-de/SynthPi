package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;

import java.util.Arrays;

import de.privatepublic.pi.synth.P;

/**
 * The plate reverb of Mutable Instruments Elements and Clouds
 * (Émilie Gillet, MIT licence, see THIRD-PARTY.md; elements/dsp/fx/reverb.h
 * and fx_engine.h),
 * ported to Java with float delay memory.
 *
 * <p>Griesinger / Dattorro topology: four allpass diffusers on the mono input,
 * then a figure-eight loop of two halves, each a modulated or plain long-delay
 * read, a one-pole low-pass, two allpasses and a long delay. A slow LFO smears
 * the first diffuser, a second one wobbles the long delay of the loop, so the
 * tail doesn't ring like fixed combs do. Each side's wet signal is taken where
 * its half writes its long delay (one tap per side, as in the original).
 *
 * <p>The original runs at 32 kHz; every length and offset is scaled to the
 * sample rate, times {@code room} (1 = Elements' lengths, 0.758 = Clouds').
 * One ring buffer holds all ten lines, as {@code FxEngine} does: the write
 * pointer moves down one slot per sample and each line is a fixed window
 * above it, so a read {@code k} slots into a line is {@code k} samples old.
 *
 * <p>The Plate of the reverb Type ({@code P.REVERB_TYPE}), fronted like
 * {@link Freeverb} (same Amount, Size, Damp, Width, Pre-delay parameters):
 * Size sets the same RT60 as {@link Freeverb#decaySeconds(float)} down to
 * {@link #MIN_RT60}, Damp the loop low-pass, and the wet level matches.
 */
public final class PlateReverb implements IProcessor, Clearable {

	/** Line lengths at 32 kHz (Elements): ap1-4, dap1a, dap1b, del1, dap2a, dap2b, del2. */
	private static final int[] LEN32 = { 150, 214, 319, 527, 2182, 2690, 4501, 2525, 2197, 6312 };
	private static final int AP1 = 0, AP2 = 1, AP3 = 2, AP4 = 3, DAP1A = 4, DAP1B = 5, DEL1 = 6, DAP2A = 7, DAP2B = 8, DEL2 = 9;
	/** Clouds' lengths relative to Elements'. */
	public static final float ROOM_CLOUDS = 4782f / 6312f;

	private static final float DIFFUSION = 0.625f; // Elements; Clouds sets 0.7
	private static final float INPUT_GAIN = 0.2f;   // both modules, on L + R
	/** Matches the wet level of Freeverb (tools.ReverbAB --calibrate). */
	private static final float OUT_GAIN = 1.6f; // +4.1 dB
	private static final float DC_OFFSET = 1.0E-25f; // keeps the low-pass states out of the subnormals

	private final float[] buf;
	private final int size;
	private final int[] base = new int[10], len = new int[10];
	private int wp;

	private final float ap1Off, ap1Write, ap1Amp, del2Off, del2Amp;
	/** Full loop time (both halves) in seconds, for the RT60 → loop gain. */
	private final float loopSeconds;

	// the two LFOs: stmlib's approximate cosine (IIR), stepped every 32 samples
	private final float[] lfoCoef = new float[2], lfoY0 = new float[2], lfoY1 = new float[2];
	private float lfo1, lfo2;

	private float lp1, lp2;
	private float krt, klp;
	private float dry = 1, wet1, wet2;

	private final float[] preDelayLine;
	private int preDelay, preDelayIdx;

	private final float[] wetL, wetR, monoIn;

	public PlateReverb(float sampleRate, int maxBufferSize, float room) {
		final float k = sampleRate / 32000f * room;
		int total = 0;
		float loop = 0;
		for (int i = 0; i < 10; i++) {
			len[i] = Math.round(LEN32[i] * k);
			base[i] = total;
			total += len[i] + 1; // +1: an interpolated read may look one slot past the tail
		}
		for (int i : new int[] { DAP1A, DAP1B, DEL1, DAP2A, DAP2B, DEL2 }) loop += len[i];
		loopSeconds = loop / sampleRate;
		size = total;
		buf = new float[size];
		ap1Off = 10 * k;
		ap1Write = Math.min(len[AP1] - 1, Math.round(100 * k));
		ap1Amp = 80 * k;
		del2Amp = 100 * k;
		del2Off = len[DEL2] - 1 - del2Amp; // 6211 of 6312 in the original
		lfoInit(0, 0.5f / sampleRate * 32);
		lfoInit(1, 0.3f / sampleRate * 32);
		preDelayLine = new float[(int) (0.25f * sampleRate) + 1];
		lines = new float[][] { buf, preDelayLine };
		wetL = new float[maxBufferSize];
		wetR = new float[maxBufferSize];
		monoIn = new float[maxBufferSize];
		setTime(0.5f);
		setLp(0.7f);
	}

	private void lfoInit(int i, float frequency) {
		// stmlib CosineOscillator::InitApproximate
		float sign = 16f;
		frequency -= 0.25f;
		if (frequency < 0) {
			frequency = -frequency;
		} else if (frequency > 0.5f) {
			frequency -= 0.5f;
		} else {
			sign = -16f;
		}
		lfoCoef[i] = sign * frequency * (1f - 2f * frequency);
		lfoY1[i] = lfoCoef[i] * 0.25f;
		lfoY0[i] = 0.5f;
	}

	private float lfoNext(int i) {
		final float t = lfoY0[i];
		lfoY0[i] = lfoCoef[i] * lfoY0[i] - lfoY1[i];
		lfoY1[i] = t;
		return t + 0.5f; // 0 … 1
	}

	/** Loop gain per half (0 … <1): the original's reverb_time. */
	public void setTime(float t) { krt = Math.max(0f, Math.min(0.995f, t)); }

	/** Loop low-pass coefficient at 32 kHz (the original's lp), converted to this rate. */
	public void setLp(float lp32) {
		final float pole32 = 1f - Math.max(0.01f, Math.min(1f, lp32));
		klp = 1f - (float) Math.pow(pole32, 32000.0 / P.SAMPLE_RATE_HZ);
	}

	public void setDry(float d) { dry = d; }

	public void setWet(float wet, float width) {
		wet1 = wet * (width / 2 + 0.5f) * OUT_GAIN;
		wet2 = wet * ((1 - width) / 2) * OUT_GAIN;
	}

	/** Reads Amount, Size, Damp, Width and Pre-delay from {@link P}, as {@link Freeverb#updateSettings()}. */
	public void updateSettings() {
		final float v = P.VAL[P.REVERB_ONE_KNOB];
		final float wet = v * v;
		setDry(1f - wet * 0.5f);
		setWet(wet, P.VAL[P.REVERB_WIDTH]);
		setTime(timeForSeconds(Freeverb.decaySeconds(P.VAL[P.REVERB_SIZE])));
		setLp(0.97f - 0.67f * P.VAL[P.REVERB_DAMP]);
		preDelay = Math.min(preDelayLine.length - 1,
			Math.round(Freeverb.preDelayMs(P.VAL[P.REVERB_PREDELAY]) / P.MILLIS_PER_SAMPLE_FRAME));
	}

	/** The plate's loop is long: its tail never dies faster than this (measured with tools.ReverbAB). */
	public static final float MIN_RT60 = 1.4f;

	/** Size fader → the tail's RT60 in seconds: Freeverb's law, but never below {@link #MIN_RT60}. */
	public static float decaySeconds(final float size) {
		return Math.max(MIN_RT60, Freeverb.decaySeconds(size));
	}

	/** Loop gain per half for an RT60 (the low-pass ignored): two reads of krt per full loop. */
	public float timeForSeconds(float rt60) {
		return (float) Math.pow(10, -3.0 * loopSeconds / (2.0 * Math.max(0.05f, rt60)));
	}

	private int at(int line, int offset) {
		final int i = wp + base[line] + offset;
		return i >= size ? i - size : i;
	}

	private float tail(int line) {
		return buf[at(line, len[line] - 1)];
	}

	private float interp(int line, float offset) {
		final int oi = (int) offset;
		final float f = offset - oi;
		final float a = buf[at(line, oi)];
		final float b = buf[at(line, oi + 1)];
		return a + (b - a) * f;
	}

	@Override
	public void process(final int n, final float[][] buffers) {
		// Amount with its matrix row, every buffer (updateSettings' law)
		final float a = ModMatrix.global01(P.VAL[P.REVERB_ONE_KNOB], ModMatrix.G_REVERB_AMOUNT);
		final float w = a * a;
		setDry(1f - w * 0.5f);
		setWet(w, P.VAL[P.REVERB_WIDTH]);
		final float[] L = buffers[0], R = buffers[1];
		final float kap = DIFFUSION, klp = this.klp, krt = this.krt;
		final float[] buf = this.buf;

		if (preDelay == 0) {
			for (int i = 0; i < n; i++) monoIn[i] = (L[i] + R[i]) * INPUT_GAIN;
		} else {
			final int plen = preDelayLine.length;
			for (int i = 0; i < n; i++) {
				preDelayLine[preDelayIdx] = (L[i] + R[i]) * INPUT_GAIN;
				// both wraps without an if: the warm-up never runs a pre-delay
				// to its line's end, and the first wrap in play threw the
				// plate's compiled code away (Pi 4B, 2026-12-21)
				int r = preDelayIdx - preDelay;
				r += plen & (r >> 31);
				monoIn[i] = preDelayLine[r];
				final int nx = preDelayIdx + 1;
				preDelayIdx = nx - (plen & ((plen - 1 - nx) >> 31));
			}
		}

		float lp1 = this.lp1, lp2 = this.lp2;
		for (int i = 0; i < n; i++) {
			if (--wp < 0) wp += size;
			if ((wp & 31) == 0) {
				lfo1 = lfoNext(0);
				lfo2 = lfoNext(1);
			}

			// smear AP1 inside its own line
			buf[at(AP1, (int) ap1Write)] = interp(AP1, ap1Off + ap1Amp * lfo1);

			// diffuse through 4 allpasses
			float acc = monoIn[i];
			float r;
			r = tail(AP1); acc += r * kap; buf[at(AP1, 0)] = acc; acc = acc * -kap + r;
			r = tail(AP2); acc += r * kap; buf[at(AP2, 0)] = acc; acc = acc * -kap + r;
			r = tail(AP3); acc += r * kap; buf[at(AP3, 0)] = acc; acc = acc * -kap + r;
			r = tail(AP4); acc += r * kap; buf[at(AP4, 0)] = acc; acc = acc * -kap + r;
			final float apout = acc;

			// left half of the loop
			acc = apout + interp(DEL2, del2Off + del2Amp * lfo2) * krt;
			lp1 += klp * (acc - lp1) + DC_OFFSET;
			acc = lp1;
			r = tail(DAP1A); acc -= r * kap; buf[at(DAP1A, 0)] = acc; acc = acc * kap + r;
			r = tail(DAP1B); acc += r * kap; buf[at(DAP1B, 0)] = acc; acc = acc * -kap + r;
			buf[at(DEL1, 0)] = acc;
			wetL[i] = acc * 2f;

			// right half
			acc = apout + tail(DEL1) * krt;
			lp2 += klp * (acc - lp2) + DC_OFFSET;
			acc = lp2;
			r = tail(DAP2A); acc += r * kap; buf[at(DAP2A, 0)] = acc; acc = acc * -kap + r;
			r = tail(DAP2B); acc -= r * kap; buf[at(DAP2B, 0)] = acc; acc = acc * kap + r;
			buf[at(DEL2, 0)] = acc;
			wetR[i] = acc * 2f;
		}
		this.lp1 = lp1;
		this.lp2 = lp2;

		final float d = dry, w1 = wet1, w2 = wet2;
		for (int i = 0; i < n; i++) {
			final float wl = wetL[i], wr = wetR[i];
			L[i] = wl * w1 + wr * w2 + L[i] * d;
			R[i] = wr * w1 + wl * w2 + R[i] * d;
		}
	}

	/** Empties the tail. Audio thread only. */
	public void clear() {
		Arrays.fill(buf, 0);
		Arrays.fill(preDelayLine, 0);
		afterClear();
	}

	private final float[][] lines;

	@Override
	public float[][] lines() {
		return lines;
	}

	@Override
	public void afterClear() {
		lp1 = lp2 = 0;
	}
}
