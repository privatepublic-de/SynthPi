package de.privatepublic.pi.synth.modules.fx;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;

import de.privatepublic.pi.synth.P;

public class DistortionExp implements IProcessor {

	private static final float MAX_GAIN = 5;

	private float gain, gainDry, gainWet;

	// Pre-allocated 2× oversampling buffers — no heap allocation in process()
	private final float[] osL;
	private final float[] osR;
	// Anti-imaging filters (upsampling path, one per channel)
	private final HalfBandFilter aifL, aifR;
	// Anti-aliasing filters (decimation path, one per channel)
	private final HalfBandFilter aafL, aafR;

	private boolean wasActive = false;
	// last input sample of the previous buffer (upsampler interpolation)
	private float prevL, prevR;

	public DistortionExp() {
		osL  = new float[P.SAMPLE_BUFFER_SIZE * 2];
		osR  = new float[P.SAMPLE_BUFFER_SIZE * 2];
		aifL = new HalfBandFilter(P.SAMPLE_RATE_HZ);
		aifR = new HalfBandFilter(P.SAMPLE_RATE_HZ);
		aafL = new HalfBandFilter(P.SAMPLE_RATE_HZ);
		aafR = new HalfBandFilter(P.SAMPLE_RATE_HZ);
	}

	@Override
	public final void process(final int bufferLen, final float[][] buffers) {
		// with its matrix row (Overdrive), the knob's curves as P.setDirectly
		final float od = ModMatrix.global01(P.VAL[P.OVERDRIVE], ModMatrix.G_OVERDRIVE);
		final float oc = (od - .5f) * 2f;
		final float x2 = Math.abs(oc) - 1;
		final float cv = Math.signum(oc) * (-(x2 * x2 * x2 * x2) + 1);
		gain    = 1f + MAX_GAIN * od;
		gainDry = (float) Math.sqrt(0.5 * (1 - cv));
		gainWet = (float) Math.sqrt(0.5 * (1 + cv));

		if (!(od > 0f)) {
			wasActive = false;
			return;
		}

		if (!wasActive) {
			// Flush stale filter state to avoid a click when overdrive turns on
			aifL.reset(); aifR.reset();
			aafL.reset(); aafR.reset();
			prevL = buffers[0][0]; prevR = buffers[1][0];
			wasActive = true;
		}

		final float[] bufL = buffers[0];
		final float[] bufR = buffers[1];
		final int osLen = bufferLen * 2;

		// --- Upsample: linear interpolation + anti-imaging LP ---
		// Interpolates from the previous sample (carried across buffers), one
		// sample late. Looking ahead to x[i+1] had no next sample at the buffer
		// end: the repeated last sample put sidebands every 375 Hz (48 kHz /
		// 128) on the signal, −35 dB at 7 kHz, even at minimal drive.
		float pL = prevL, pR = prevR;
		for (int i = 0; i < bufferLen; i++) {
			final float xL  = bufL[i];
			final float xR  = bufR[i];
			osL[2 * i]     = aifL.process(0.5f * (pL + xL));
			osL[2 * i + 1] = aifL.process(xL);
			osR[2 * i]     = aifR.process(0.5f * (pR + xR));
			osR[2 * i + 1] = aifR.process(xR);
			pL = xL;
			pR = xR;
		}
		prevL = pL;
		prevR = pR;

		// --- Distort at 2× sample rate ---
		for (int i = 0; i < osLen; i++) {
			float xd = osL[i] * gain;
			osL[i] = osL[i] * gainDry + (xd / (1f + Math.abs(xd))) * gainWet;
			xd     = osR[i] * gain;
			osR[i] = osR[i] * gainDry + (xd / (1f + Math.abs(xd))) * gainWet;
		}

		// --- Downsample: AA filter all samples, keep even-indexed outputs ---
		// The filter must see every sample in order to maintain state continuity.
		for (int i = 0; i < bufferLen; i++) {
			bufL[i] = aafL.process(osL[2 * i]);
			aafL.process(osL[2 * i + 1]);   // advance state, output discarded
			bufR[i] = aafR.process(osR[2 * i]);
			aafR.process(osR[2 * i + 1]);   // advance state, output discarded
		}
	}
}
