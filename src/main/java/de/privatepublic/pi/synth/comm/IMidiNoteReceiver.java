package de.privatepublic.pi.synth.comm;

import javax.sound.midi.ShortMessage;

public interface IMidiNoteReceiver {
	public void onMidiNoteMessage(ShortMessage msg, int command, int data1, int data2, long timeStamp);
	public void onPedalUp();
	public void onPedalDown();
	/** Polyphonic aftertouch: how hard {@code note}'s key is pressed now, 0..1. */
	public default void onKeyPressure(int note, float pressure) { }
	/**
	 * All Notes Off (CC 123, also 124–127) or, with {@code soundOff}, All Sound
	 * Off (CC 120 / the UI's Panic button). The sustain pedal is already reset
	 * when this is called.
	 */
	public default void onAllNotesOff(boolean soundOff) { }
}