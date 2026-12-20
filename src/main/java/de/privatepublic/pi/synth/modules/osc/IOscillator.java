package de.privatepublic.pi.synth.modules.osc;

public interface IOscillator {

	public static final boolean PRIMARY_OSC = true;
	public static final boolean SECONDARY_OSC = false;
	
	public void trigger(float frequency, float velocity);
	
}
