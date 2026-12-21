package de.privatepublic.pi.synth.modules.osc;

import java.util.Arrays;

/**
 * Off: an oscillator that plays nothing and costs nothing, for sounds that
 * need one engine (Modal on OSC 2, a Granular or West voice alone). As OSC
 * 1 it leaves silence and no cycle marks for OSC 2 (ring, sync and Modal's
 * OSC 1 exciter then get nothing).
 */
public class OffOscillator extends OscillatorBase {

	public OffOscillator(final boolean primaryOrSecondary) {
		super(primaryOrSecondary);
	}

	/** OSC 1: silence, no cycle starts for OSC 2. */
	public void processBuffer1st(final int nframes, final boolean[] syncOnFrameBuffer, final float[] am_buffer, final float[] outBuf) {
		Arrays.fill(am_buffer, 0, nframes, 0f);
		Arrays.fill(syncOnFrameBuffer, 0, nframes, false);
		Arrays.fill(outBuf, 0, nframes, 0f);
	}

	/** OSC 2: silence. */
	public void processBuffer2nd(final int nframes, final float[] outBuf) {
		Arrays.fill(outBuf, 0, nframes, 0f);
	}
}
