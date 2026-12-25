package de.privatepublic.pi.synth.modules.mod;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.sync.NoteValues;
import de.privatepublic.pi.synth.sync.TempoClock;
import de.privatepublic.pi.synth.util.IOUtils;

public class EnvADSR {

	public static enum State { REST, ATTACK, DECAY, DECAY_LOOP, HOLD, RELEASE, QUEUE }
	public State state = State.REST;
	public float outValue = 0;

	public EnvADSR(EnvelopeParamConfig conf) {
		this.conf = conf;
	}

	private final EnvelopeParamConfig conf;
	private float value = 0;
	private float velocityFactor = 1;
	private Runnable trigger;
//	private float attackThreshold;
	private float sustainValue;
	private float decayCoeff;
	private float releaseCoeff;
	private float timeAttack;
	private float timeDecay;
	private float slope;
	private float curve;
	/** Loop synced to the MIDI clock (taken at each loop start): it restarts
	 * after {@link #loopLength} samples instead of when the decay has faded.
	 * {@link #followBeat} keeps that length on the beat. */
	private boolean loopSynced = false;
	private int loopLength = 0;
	private int loopCount = 0;
	/** The loops' grid, in beats of the {@link TempoClock}: it starts with the
	 * note's attack, as a Retrig LFO's cycles do with the note; this loop's
	 * length and where it ends. */
	private double loopOrigin = 0, loopBeats = 1, loopEnd = 1;
	/** {@link TempoClock#jumped} when the grid was last placed */
	private double jumpedSeen = 0;
	/** note-ons so far (any thread), and those {@link #followBeat} has placed the grid for */
	private volatile int notes = 0;
	private int notesSeen = 0;
	/** Factors on the attack and on the decay / release times (the Amp Env's
	 * Attack and Time matrix columns), taken at note-on (attack, decay) and
	 * note-off (release); the voice sets them just before. 1 = the faders. */
	public float attackScale = 1f;
	public float timeScale = 1f;
	/** the level the release (or fade out) started at, for the display */
	private float releaseFrom = 0;
	/** Strike (the Amp Env's switch), set by the voice before note-on: the
	 * note plays attack and decay to zero whatever the key does, Sustain and
	 * note-off ignored. Not with Loop (it would loop for ever). */
	public boolean strike = false;
	/** {@link #strike} as the note started */
	private boolean striking = false;
	/** One Shot (the filter envelopes' and Env 1 / 2's switch) as the note
	 * started: Delay, attack, decay to the Sustain level and on into the
	 * release, once, whatever the key does. Not with Loop. */
	private boolean oneShot = false;
	/** where a decay that has reached its Sustain goes: HOLD, REST for a
	 * strike, RELEASE for a one-shot; chosen at note-on, so the per-sample code
	 * has no branch for it (a branch the warm-up's held notes never take
	 * deoptimises it) */
	private State afterDecay = State.HOLD;
	/** Samples a one-shot's decay still has. Its level alone can't end it: at
	 * full Sustain it doesn't fall (the decay is then a hold as long), and just
	 * below that a long one's step is lost in a float's rounding. Out of reach
	 * for any other note. */
	private int decayLeft = Integer.MAX_VALUE;
	/** Delay: samples the attack still waits at its start level, and how many
	 * it waited in all (for the display). Set by a note-on, never by a loop's
	 * restart; a note let go meanwhile is released from the start level, so
	 * its envelope never starts. */
	private int waitLeft = 0;
	private int waitLength = 0;
	
	@SuppressWarnings("incomplete-switch")
	public float nextValue() {
		switch (state) {
		case ATTACK: 
			// 0 while the Delay runs, then 1: no if, a delay is rare in play
			// (the compiled code would be thrown away at the first one)
			final int go = (waitLeft - 1) >>> 31;
			waitLeft -= 1 - go;
			value += slope * go;
			slope += curve * go;
			loopCount += go;
			if (value>velocityFactor) {
				value = velocityFactor;
				// (a run to the end that Loop catches in its attack stays one: it
				// ignores its note-off, and would loop on without its key)
				if (conf.loopMode() & !runsOut()) {
					state = State.DECAY_LOOP;
					if (loopSynced) {
						// fade to zero in what is left of the loop
						final int left = Math.max(MIN_FALL, loopLength - loopCount);
						decayCoeff = (float) (Math.exp(Math.log(ZERO_THRESHOLD / Math.max(value, ZERO_THRESHOLD)) / left) - 1);
					}
				}
				else {
					state = State.DECAY;
				}
			}
			break;
		case DECAY:
			value += decayCoeff * value;
			// 1 once a one-shot's decay time is over, else 0: no if of its own
			final int over = --decayLeft >>> 31;
			if (value - over * 4f < sustainValue) {
				// a decay ended by its time goes on from where it is, without a step
				value = sustainValue + over * (value - sustainValue);
				// HOLD; a strike has decayed to its end: the note is over (REST);
				// a one-shot goes on into its release
				state = afterDecay;
			}
			break;
		case DECAY_LOOP:
			if (loopSynced) {
				if (++loopCount >= loopLength) {
					// on from the beat it ended on (or from now, had it stood still)
					start(velocityFactor, 0, Math.max(loopEnd, TempoClock.beatPhase));
				} else if (value > ZERO_THRESHOLD) {
					value += decayCoeff * value;
				}
				break;
			}
			value += decayCoeff * value;
			if (value<ZERO_THRESHOLD) {
				start(velocityFactor, 0, TempoClock.beatPhase);
			}
			break;
		case RELEASE:
			value += releaseCoeff * value;
			if (value<ZERO_THRESHOLD) {
				value = ZERO_THRESHOLD;
				state = State.REST;
			}
			break;
		case QUEUE:
			value += releaseCoeff * value;
			if (value<ZERO_THRESHOLD) {
				value = ZERO_THRESHOLD;
				state = State.REST;
				trigger.run();
				return 0;
			}
			break;
		}
		outValue = (value<ZERO_THRESHOLD)?0:value;
		return outValue;
	}
	
	
	/** A note starts the envelope, after its Delay. */
	public void noteOn(final float velocity) {
		start(velocity, (int) (MAX_TIME_MILLIS * conf.delay() / P.MILLIS_PER_SAMPLE_FRAME), loopOrigin);
		notes++;
	}

	/**
	 * Before each control chunk: keeps a synced loop on the beat. The samples
	 * left in it follow from the beat position, as a synced LFO's phase, so
	 * the two stay together whatever the clock does (a new tempo, a correction,
	 * a jump on Start, which takes the note's grid along). Worked out for every
	 * envelope, without a branch (a note-on is rare here).
	 */
	public void followBeat() {
		final double now = TempoClock.beatPhase, perSample = TempoClock.beatsPerSample;
		final int n = notes;
		final int fresh = (notesSeen - n) >>> 31; // 1: a note started since
		notesSeen = n;
		final double shift = TempoClock.jumped - jumpedSeen;
		jumpedSeen = TempoClock.jumped;
		loopOrigin += shift;
		loopEnd += shift;
		// where the note's attack begins (after its Delay) or began
		final double begin = now + (waitLeft - loopCount) * perSample;
		loopOrigin += fresh * (begin - loopOrigin);
		loopEnd += fresh * (begin + loopBeats - loopEnd);
		loopLength = Math.max(1, loopCount - waitLeft + (int) ((loopEnd - now) / perSample + .5));
	}

	/** The attack, {@code wait} samples from now (0: a loop's next round, which
	 * begins at beat {@code from}). */
	private void start(final float velocity, final int wait, final double from) {
		waitLeft = waitLength = wait;
		if (conf.velSens()) {
			velocityFactor = velocity;
		}
		else {
			velocityFactor = 1f;
		}
		float attackOvershoot = velocityFactor+velocityFactor*.05f;
		timeAttack = time(conf.attack(), attackScale);
		timeDecay = time(conf.decay(), timeScale);
		loopCount = 0;
		loopSynced = conf.loopSynced();
		if (loopSynced) {
			// one loop = the note values of Attack and Decay together, on the
			// note's grid (after another value was picked, the first one is shorter)
			final int step = NoteValues.riseIndex(P.VAL[conf.indexA]);
			final double riseBeats = step < 0 ? 0 : NoteValues.BEATS[step];
			loopBeats = riseBeats + NoteValues.BEATS[NoteValues.loopIndex(P.VAL[conf.indexD])];
			loopEnd = loopOrigin + (Math.floor((from - loopOrigin) / loopBeats + GRID_TOLERANCE) + 1) * loopBeats;
			loopLength = Math.max(MIN_LOOP, (int) ((loopEnd - from) / TempoClock.beatsPerSample + .5));
			// the peak where the Attack's note value ends, or in a shortened loop at its end
			final double rise = Math.min(riseBeats / TempoClock.beatsPerSample, loopLength - MIN_FALL);
			timeAttack = Math.max(MIN_TIME_MILLIS, (float) (rise / (2 * RISE_SHARE) * P.MILLIS_PER_SAMPLE_FRAME));
		}
		float dur = (timeAttack*2)/P.MILLIS_PER_SAMPLE_FRAME;
		float rdur = 1.0f / dur;
		float rdur2 = rdur * rdur;

		slope = 4.0f * attackOvershoot * (rdur - rdur2);
		curve = -8.0f * attackOvershoot * rdur2;
		value = ZERO_THRESHOLD;
//		attackCoeff = initStep(ZERO_THRESHOLD, velocityFactor, timeAttack);
		striking = strike && !conf.loopMode();
		oneShot = conf.oneShot() && !conf.loopMode();
		afterDecay = striking ? State.REST : oneShot ? State.RELEASE : State.HOLD;
		sustainValue = conf.loopMode() ? 0 : striking ? ZERO_THRESHOLD : conf.sustain()*velocityFactor;
		decayLeft = Integer.MAX_VALUE;
		if (oneShot) {
			// no note-off will set its release: taken here, as the other times
			sustainValue = Math.max(sustainValue, ZERO_THRESHOLD);
			decayLeft = (int) (timeDecay / P.MILLIS_PER_SAMPLE_FRAME);
			releaseFrom = sustainValue;
			releaseCoeff = releaseStep(sustainValue, time(conf.release(), timeScale));
		}
		decayCoeff = initStep(velocityFactor, sustainValue, timeDecay);
		state = State.ATTACK;
	}
	
	public void queueNoteOn(float velocity, Runnable trigger) {
		this.trigger = trigger;
		if (outValue>ZERO_THRESHOLD) {
			releaseFrom = value;
			releaseCoeff = releaseStep(value, QUEUE_MILLIS);
			state = State.QUEUE;	
		}
		else {
			this.trigger.run();
		}
	}
	
	/** The level the note playing is held at, 0..1: its Sustain, or its peak
	 * where it only passes through its levels (a strike, a loop, a Sustain
	 * near nothing: a pluck). Kept through the release. */
	public float heldLevel() {
		final float held = sustainValue / Math.max(velocityFactor, ZERO_THRESHOLD);
		final float pluck = Math.max(0f, 1f - held * (1f / PLUCK_SUSTAIN));
		return velocityFactor * Math.min(1f, held + (1f - held) * pluck * pluck);
	}

	/** a Sustain (its gain) below this turns a held note into a pluck (heldLevel); the fader at .5 */
	private static final float PLUCK_SUSTAIN = .06f;

	/** whether the note playing is a strike (it ignores note-off) */
	public boolean isStriking() {
		return striking;
	}

	/** the note plays to its end whatever its key does (a strike, a one-shot) */
	private boolean runsOut() {
		return striking | oneShot;
	}

	public void noteOff() {
		if (runsOut()) return;
		if (state==State.ATTACK || state==State.DECAY || state==State.DECAY_LOOP || state==State.HOLD) {
			releaseFrom = value;
			// at the start level no sample of the note has been rendered yet: the
			// step of a full release, since the audio thread may be raising the
			// level right now (it held there for good, audibly)
			releaseCoeff = releaseStep(value > ZERO_THRESHOLD ? value : 1f, time(conf.release(), timeScale));
			state = State.RELEASE;
		}
	}
	
	/** Fades out within {@link #KILL_MILLIS} from any sounding state (overload guard). */
	public void kill() {
		if (state != State.REST) {
			releaseFrom = value;
			releaseCoeff = releaseStep(value, KILL_MILLIS);
			state = State.RELEASE;
		}
	}

	/** a loop shorter than this would only flicker at thirty looks a second */
	private static final float VIEW_LOOP_MILLIS = 111;

	/**
	 * For the display only (ModView): where in its course the envelope is, the
	 * stage plus how much of its time has passed: 0..1 attack, 1..2 decay, 3
	 * sustain (or decayed to nothing), 4..5 release, 5..6 the Delay before the
	 * attack; -1 at rest or in a loop
	 * too fast to show. Worked out from the level, so nothing counts along in
	 * {@link #nextValue}.
	 */
	public float viewPosition() {
		final State st = state;
		final float v = Math.max(value, ZERO_THRESHOLD), peak = velocityFactor;
		final int left = waitLeft;
		if (st == State.ATTACK && left > 0) return 5 + part(1 - left / (float) waitLength);
		if ((st == State.ATTACK || st == State.DECAY_LOOP) && conf.loopMode() && !runsOut()) {
			final float period = loopSynced ? loopLength * P.MILLIS_PER_SAMPLE_FRAME : timeAttack + timeDecay;
			if (period < VIEW_LOOP_MILLIS) return -1;
		}
		switch (st) {
		case ATTACK: // the rise is 4u(1−u) of a peak 5 % too high, cut where it reaches the level
			return part(riseTime(v / (peak * 1.05f)) / riseTime(1 / 1.05f));
		case DECAY:
		case DECAY_LOOP: {
			// by its time: at full Sustain its level doesn't fall
			if (oneShot) return 1 + part(1 - decayLeft * P.MILLIS_PER_SAMPLE_FRAME / timeDecay);
			final float to = Math.max(sustainValue, ZERO_THRESHOLD);
			final float gone = (float) (Math.log(peak / v) / Math.log(peak / to));
			return gone < 1 ? 1 + part(gone) : 3; // full sustain (0/0): no decay to show
		}
		case HOLD:
			return 3;
		case RELEASE:
			return 4 + part((float) (Math.log(releaseFrom / v) / Math.log(releaseFrom / ZERO_THRESHOLD)));
		default:
			return -1;
		}
	}

	/** the attack reaches its level in this share of twice its time (it aims 5 % too high) */
	private static final float RISE_SHARE = riseTime(1 / 1.05f);
	/** a synced loop's least length and fall, in samples */
	private static final int MIN_LOOP = 32, MIN_FALL = 16;
	/** a loop that starts this share of one before the grid's line starts on it */
	private static final double GRID_TOLERANCE = 1e-3;

	/** how long an unsynced attack at this fader position rises until its peak */
	public static float riseMillis(final float fader) {
		return time(fader * fader * fader * fader, 1f) * 2 * RISE_SHARE;
	}

	private static float riseTime(final float share) {
		return (1 - (float) Math.sqrt(Math.max(0, 1 - share))) * .5f;
	}

	/** within a stage: never quite its end, which is the next one's start */
	private static float part(final float v) {
		return v > 0 ? Math.min(v, .99f) : 0; // NaN: 0
	}

	private static float initStep(float levelCurrent, float levelEnd, float releaseTime) {
	    return (float) ((Math.log(Math.max(levelEnd, ZERO_THRESHOLD)) - Math.log(Math.max(levelCurrent, ZERO_THRESHOLD))) / (releaseTime/1000 * P.SAMPLE_RATE_HZ));
	}
	
	/** A fall to nothing from {@code level}, always a step a float can take:
	 * from the end level itself, or a hair above it, the step was 0 or
	 * rounded away, and the voice was never free again, not even by a kill. */
	private static float releaseStep(final float level, final float millis) {
		return Math.min(initStep(level, ZERO_THRESHOLD, millis), -MIN_STEP);
	}

	/** a stage's time in ms: its fader times the matrix factor, within the faders' range */
	private static float time(final float fader, final float scale) {
		return Math.min(Math.max(MAX_TIME_MILLIS * fader * scale, MIN_TIME_MILLIS), MAX_TIME_MILLIS);
	}
	
	public static void main(String[] args) {
		P.setToDefaults();
		P.setFromMIDI(P.FILTER1_ENV_A, 64);
		P.setFromMIDI(P.FILTER1_ENV_D, 64);
		P.setFromMIDI(P.FILTER1_ENV_S, 64);
		P.setFromMIDI(P.FILTER1_ENV_R, 64);
		P.setFromMIDI(P.FILTER1_ENV_VELOCITY_SENS, 1);
		EnvADSR env = new EnvADSR(P.ENV_CONF_FILTER1);
		float[] out = new float[(int) (P.SAMPLE_RATE_HZ*12)];
		int noteoffi = (int) (out.length*.75);
		for (int i=0;i<out.length;++i) {
			if (i==0) {
				env.noteOn(1);
			}
			if (i==noteoffi) {
				env.noteOff();
			}
			out[i] = env.nextValue();
		}
		IOUtils.writeToFileBinary("./env.raw", out);
	}
	
	public static final float MIN_TIME_MILLIS = 2;
	public static final float MAX_TIME_MILLIS = 16000;
	private static final float QUEUE_MILLIS = 10;
	/** Short enough to free the CPU quickly, long enough not to click. */
	private static final float KILL_MILLIS = 15;
	
	private static final float ZERO_THRESHOLD = (float) 1.0E-4;
	/** more than a float's rounding (2^-23 of its value at most), far below any real release's step */
	private static final float MIN_STEP = 1.5e-7f;
	
	@SuppressWarnings("unused")
	private static final Logger log = LoggerFactory.getLogger(EnvADSR.class);
	
	public static  final class EnvelopeParamConfig {
		public final int indexA;
		public final int indexD;
		public final int indexS;
		public final int indexR;
		public final int indexVelSensitive;
		public final int indexLoop;
		public final int indexSync;
		/** -1: this envelope has no Delay (the Amp Env) */
		public final int indexDelay;
		/** -1: this envelope has no One Shot (the Amp Env, which has its Strike) */
		public final int indexOneShot;
		
		public EnvelopeParamConfig(int paramIndexA, int paramIndexD, int paramIndexS, int paramIndexR, int paramIndexVelSensitive, int paramIndexLoop, int paramIndexSync, int paramIndexDelay, int paramIndexOneShot) {
			indexA = paramIndexA;
			indexD = paramIndexD;
			indexS = paramIndexS;
			indexR = paramIndexR;
			indexVelSensitive = paramIndexVelSensitive;
			indexLoop = paramIndexLoop;
			indexSync = paramIndexSync;
			indexDelay = paramIndexDelay;
			indexOneShot = paramIndexOneShot;
		}
		
		/** the wait before the attack, of {@link EnvADSR#MAX_TIME_MILLIS}; 0 = none */
		public float delay() {
			return indexDelay < 0 ? 0 : P.VALX[indexDelay];
		}
		public float attack() {
			return P.VALX[indexA];
		}
		public float decay() {
			return P.VALX[indexD];
		}
		public float sustain() {
			return P.VALX[indexS];
		}
		public float release() {
			return P.VALX[indexR];
		}
		public boolean velSens() {
			return P.IS[indexVelSensitive];
		}
		public boolean loopMode() {
			return P.IS[indexLoop];
		}
		/** one run to the end of the release, whatever the key does */
		public boolean oneShot() {
			return indexOneShot >= 0 && P.IS[indexOneShot];
		}
		/** Loop on and synced: one loop lasts the note values of the
		 * Attack and the Decay fader together, its rise the Attack's. */
		public boolean loopSynced() {
			return P.IS[indexLoop] && P.IS[indexSync];
		}
	}
	
}
