package de.privatepublic.pi.synth.modules;

import java.nio.FloatBuffer;
import java.util.List;

public interface ISynth {

	public void process(final List<FloatBuffer> buffer, int nframes);

	/** Overload guard: fade out one sounding voice. Called from the audio thread.
	 * @return false if no voice was left to shed */
	public boolean shedVoice();

}
