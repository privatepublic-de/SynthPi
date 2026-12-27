package de.privatepublic.pi.synth;

import java.util.Random;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.mod.TuringMachine;
import de.privatepublic.pi.synth.modules.osc.Contour;
import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.FmWaves;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.sample.SampleLibrary;

/**
 * Random patches. An archetype sets the envelopes, the filter's sweep, the
 * motion and the effects; the oscillators are rolled freely. Times, levels,
 * cutoffs and rates are rolled in musical units (ms, dB, Hz) and converted
 * with the parameters' laws (patches/param-reference.md), as the factory
 * bank's recipes were: envelope times are 16000·v⁴ ms and sustain is v⁴, so
 * rolling the raw values made most plucks and many basses short blips.
 * What the bank taught is in here too: the wheel always does something,
 * velocity on what is played, slow drifting motion, space on pads and
 * plucks. Strangeness stays on purpose: sync, ring, drive, screaming
 * resonance and odd filters keep their share, and the WILD archetype rolls
 * the old way, raw and unguarded. tools.RandomReport measures the outcome.
 */
public class Randomizer {

	private static final Logger log = LoggerFactory.getLogger(Randomizer.class);

	// ±24 removed — two-octave jumps produce thin blends when one osc is barely audible
	private static final int[] RANDOM_TUNE_SEMIS = new int[]{-12, -7, -5, 5, 7, 12};
	// WILD: any interval, the ugly ones included
	private static final int[] WILD_TUNE_SEMIS = new int[]{-24, -13, -11, -6, -1, 1, 3, 6, 11, 13, 19, 24};
	private static Random RANDOM = new Random();
	/** The rolls for the routings the old grid never had (newRoutes): a
	 * stream of its own, so a seeded run keeps the patches it rolled before
	 * and only adds to them. */
	private static Random EXTRA = new Random();
	/** The rolls for the envelopes' Delay and One Shot and for Env 1
	 * (envelopeTurns), a stream of their own for the same reason. */
	private static Random TURNS = new Random();
	/** The rolls for Granular's Even, a stream of their own like TURNS. */
	private static Random LEVELLING = new Random();
	/** The rolls for OSC 1 into OSC 2's FM (fourOperators), a stream of their own like TURNS. */
	private static Random OPERATORS = new Random();
	/** Frost instead of the rolled reverb: a stream of its own again */
	private static Random FROST = new Random();
	private static volatile String lastArchetype = "";

	/** Offline tools (tools.RandomReport): repeatable rolls from now on. */
	public static void seed(long seed) {
		RANDOM = new Random(seed);
		EXTRA = new Random(seed * 31 + 0x4D47L);
		TURNS = new Random(seed * 31 + 0x4E56L);
		LEVELLING = new Random(seed * 31 + 0x4556L);
		OPERATORS = new Random(seed * 31 + 0x4F50L);
		FROST = new Random(seed * 31 + 0x4652L);
	}

	/** The level trim of a roll on other values, for tools.RandomLevels: the cut in dB. */
	public static double trimLevel(final float[] v, final String[] samples) {
		return OutputLevel.trim(v, samples);
	}

	/** The archetype of the last roll, for tools.RandomReport. */
	public static String lastArchetype() {
		return lastArchetype;
	}

	private enum Archetype { PAD, PLUCK, LEAD, BASS, KEYS, DRONE, WILD }

	/** Percent per archetype, in the enum's order. */
	private static final int[] ARCHETYPE_WEIGHTS = { 18, 13, 16, 15, 13, 11, 14 };

	private static final int LP24 = 0, LP12 = 1, BP = 2, HP = 3, NOTCH = 4, ALLPASS = 5;

	/** both oscillators' Gain before each had a level: the draws below are made for it (OscLevels) */
	private static final float OLD_GAIN = .8f;
	/** Share of the rolls that give OSC 2 an engine of its own. */
	private static final float MIXED_SHARE = 1 / 3f;
	/** Share of the single-engine rolls whose OSC 2 is Off */
	private static final float OFF_SHARE = .1f;

	/** A random patch in random engines, the same for both oscillators or two. */
	public static void randomize() {
		P.OscillatorMode osc1 = pickEngine();
		P.OscillatorMode osc2 = osc1;
		if (enable(MIXED_SHARE)) {
			while (osc2 == osc1) osc2 = pickEngine();
		}
		else if (enable(OFF_SHARE)) {
			osc2 = P.OscillatorMode.OFF; // one engine alone
		}
		randomize(osc1, osc2);
	}

	/** Below this (dB, SampleLibrary.levelOf) a Granular starts in a quiet part of its sample. */
	private static final double QUIET_PLACE = -22;

	/** Granular's Even for what oscillator {@code i} + 1 was rolled: mostly on
	 * where it reads a quiet part of its sample, a struck one's tail, now and
	 * then elsewhere; rarely over a sample played once from a loud place,
	 * which is meant to die away. */
	private static float even(final String sample, final int i) {
		final double level = SampleLibrary.levelOf(sample, P.VAL[P.GRAN1_POSITION + i],
				1.5 * GranularOscillator.movement(P.VAL[P.GRAN1_MOVEMENT + i]),
				GranularOscillator.widthMs(P.VAL[P.GRAN1_WIDTH + i]) / 1000, P.IS[P.GRAN1_ONCE + i], 0);
		final boolean quiet = level < QUIET_PLACE;
		final float roll = LEVELLING.nextFloat(), amount = LEVELLING.nextFloat(); // two a time, whatever the place
		if (roll >= (quiet ? .85f : P.IS[P.GRAN1_ONCE + i] ? .1f : .25f)) return 0;
		return quiet ? .65f + .35f * amount : .3f + .6f * amount;
	}

	/** An engine, weighted toward VA and Table; Granular, West and Modal about one roll in sixteen each. */
	private static P.OscillatorMode pickEngine() {
		final float roll = fullRange();
		if (roll < 0.29f) return P.OscillatorMode.BLEP;
		if (roll < 0.51f) return P.OscillatorMode.WAVETABLE;
		if (roll < 0.63f) return P.OscillatorMode.ADDITIVE;
		if (roll < 0.73f) return P.OscillatorMode.EXITER;
		if (roll < 0.82f) return P.OscillatorMode.FM;
		if (roll < 0.88f) return P.OscillatorMode.GRANULAR;
		if (roll < 0.94f) return P.OscillatorMode.WEST;
		return P.OscillatorMode.MODAL;
	}

	/** A random patch with these engines. */
	public static void randomize(P.OscillatorMode osc1, P.OscillatorMode osc2) {
		P.setToDefaults();

		// ── Archetype — drives envelope, filter sweep, motion and space ────────
		final Archetype archetype = pickArchetype();
		lastArchetype = archetype.name();
		final boolean wild = archetype == Archetype.WILD;
		final boolean played = archetype != Archetype.PAD && archetype != Archetype.DRONE;

		P.setModes(osc1, osc2);
		// Exciter strings decay by themselves: one is enough to want a fast attack
		final boolean exc1 = osc1 == P.OscillatorMode.EXITER, exc2 = osc2 == P.OscillatorMode.EXITER;
		final boolean exciter = exc1 || exc2;
		// VA reads no Wave column: its timbre control is Shape, the PW column
		final boolean va1 = osc1 == P.OscillatorMode.BLEP, va2 = osc2 == P.OscillatorMode.BLEP;

		// ── Oscillators ────────────────────────────────────────────────────────
		P.setDirectly(P.OSC1_WAVE, fullRange());
		P.setDirectly(P.OSC1_WAVE_SET, fullRange());
		if (exciter) {
			// Excite / Damping per string; string 2 now and then its own.
			// Pads and drones ring on (Frozen Lake, Bowed Glass): bright strings, no extra loss
			final boolean ringOn = archetype == Archetype.PAD || archetype == Archetype.DRONE;
			final float maxDamp = ringOn ? .35f : wild ? .97f : .6f;
			P.setDirectly(P.EXC1_DAMPING, range(0, maxDamp));
			final boolean own = !exc1 || enable(.5f);
			P.setDirectly(P.EXC2_EXCITE, own ? fullRange() : P.VAL[P.OSC1_WAVE]);
			P.setDirectly(P.EXC2_DAMPING, own ? range(0, maxDamp) : P.VAL[P.EXC1_DAMPING]);
			// Decay: often left open (Damping alone), else 0.6 s … 15 s (WILD from 0.05 s);
			// Position: often off, else anywhere up to the middle
			final float minDecay = wild ? 0 : .6f;
			P.setDirectly(P.EXC1_DECAY, ringOn || enable(.5f) ? 1 : range(minDecay, .9f));
			P.setDirectly(P.EXC1_POSITION, enable(.5f) ? 0 : range(.04f, 1));
			P.setDirectly(P.EXC2_DECAY, own && !ringOn ? (enable(.5f) ? 1 : range(minDecay, .9f)) : P.VAL[P.EXC1_DECAY]);
			P.setDirectly(P.EXC2_POSITION, own ? (enable(.5f) ? 0 : range(.04f, 1)) : P.VAL[P.EXC1_POSITION]);
		}
		if (!exc2) {
			P.setDirectly(P.OSC2_WAVE, fullRange());
			P.setDirectly(P.OSC2_WAVE_SET, fullRange());
		}

		// OSC mix — vary rather than always 50/50
		float mix = wild ? fullRange() : range(0.2f, 0.8f);
		// an Off oscillator: the mix all on the one that plays
		if (osc1 == P.OscillatorMode.OFF) mix = 1;
		if (osc2 == P.OscillatorMode.OFF) mix = 0;
		final float[] levels = new float[P.PARAM_STORE_SIZE];
		OscLevels.setMix(levels, mix, OLD_GAIN);
		P.setDirectly(P.OSC1_LEVEL, levels[P.OSC1_LEVEL]);
		P.setDirectly(P.OSC2_LEVEL, levels[P.OSC2_LEVEL]);

		// OSC2 fine detune — slight random offset from zero for fatness
		P.setDirectly(P.OSC2_TUNING_FINE, range(0.44f, 0.56f));

		// OSC2 coarse: sync, harmonic interval, or near-unison
		final boolean oscsync = enable(wild ? .4f : .22f);
		if (oscsync) {
			P.setDirectly(P.OSC2_SYNC, 1);
			P.setDirectly(P.OSC2_TUNING, range(.6f, 1));
		} else {
			final boolean interval = enable(wild ? .6f : .25f);
			if (interval) {
				final int[] semis = wild ? WILD_TUNE_SEMIS : RANDOM_TUNE_SEMIS;
				P.setDirectly(P.OSC2_TUNING, 0.5f + semis[RANDOM.nextInt(semis.length)] / 48f);
			}
			// not on two exciters outside WILD: ring multiplies two decaying strings into near silence
			if (enable(wild ? .4f : exc1 && exc2 ? 0 : .2f)) {
				P.setDirectly(P.OSC2_AM, range(.4f, 1));
				if (!interval) {
					// no interval: a ratio between ×½ and ×4, rarely a whole one (the clang)
					P.setDirectly(P.OSC2_TUNING, 0.5f + (RANDOM.nextInt(37) - 12) / 48f);
					P.setDirectly(P.OSC2_TUNING_FINE, range(.1f, .9f));
				}
			}
		}

		// Pulse width / Shape — classic analog range around square, WILD anywhere
		P.setDirectly(P.OSC1_PULSE_WIDTH, wild ? range(.05f, .95f) : range(0.35f, 0.65f));
		P.setDirectly(P.OSC2_PULSE_WIDTH, wild ? range(.05f, .95f) : range(0.35f, 0.65f));

		// Additive spectrum: Odd/Even sits on the PW fader, so roll it wider;
		// formant, stretch and comb now and then, decay mostly for struck sounds
		// Contour (Additive, FM): mostly static; a decay for struck sounds, a
		// swell now and then, more often for pads and drones
		final boolean swells = archetype == Archetype.PAD || archetype == Archetype.DRONE;
		if (osc1 == P.OscillatorMode.ADDITIVE || osc2 == P.OscillatorMode.ADDITIVE) {
			final boolean struck = archetype == Archetype.PLUCK || archetype == Archetype.KEYS;
			final int[][] add = {
				{P.OSC1_PULSE_WIDTH, P.ADD1_FORMANT, P.ADD1_FOCUS, P.ADD1_STRETCH, P.ADD1_COMB, P.ADD1_WAVE_DEST, P.ADD1_PW_DEST},
				{P.OSC2_PULSE_WIDTH, P.ADD2_FORMANT, P.ADD2_FOCUS, P.ADD2_STRETCH, P.ADD2_COMB, P.ADD2_WAVE_DEST, P.ADD2_PW_DEST},
			};
			for (int i = 0; i < 2; i++) {
				if ((i == 0 ? osc1 : osc2) != P.OscillatorMode.ADDITIVE) continue;
				final int[] o = add[i];
				P.setDirectly(o[0], enable(.5f) ? fullRange() : .5f);
				P.setDirectly(o[1], fullRange());
				if (enable(.4f)) P.setDirectly(o[2], range(.3f, .9f));
				if (enable(wild ? .6f : .3f)) P.setDirectly(o[3], enable() ? range(.5f, wild ? 1 : .8f) : range(wild ? 0 : .3f, .5f));
				if (enable(.2f)) P.setDirectly(o[4], range(.1f, .6f));
				// matrix columns: mostly Bright / Odd/Even, sometimes Formant or Comb
				if (enable(.3f)) P.setDirectly(o[5], (RANDOM.nextBoolean() ? 2 : 5) / 5f);
				if (enable(.3f)) P.setDirectly(o[6], (RANDOM.nextBoolean() ? 2 : 3) / 5f);
				// decay: partial 2 halving in ~80 ms … 1.2 s and beyond
				final int contour = i == 0 ? P.ADD1_CONTOUR : P.ADD2_CONTOUR;
				if (struck ? enable(.8f) : enable(.12f)) P.setDirectly(contour, Contour.fromDecay(range(wild ? .1f : .3f, .85f)));
				else if (enable(swells ? .35f : .08f)) P.setDirectly(contour, range(.6f, wild ? 1 : .9f));
				if (enable(.25f)) P.setDirectly(i == 0 ? P.ADD1_SHIMMER : P.ADD2_SHIMMER, range(.2f, .7f));
			}
		}

		// FM: musical ratios (OSC 2 now and then a tine or a bell partial), an
		// index that sings rather than screams, feedback for buzz, mostly sines;
		// Contour as above
		if (osc1 == P.OscillatorMode.FM || osc2 == P.OscillatorMode.FM) {
			final boolean struck = archetype == Archetype.PLUCK || archetype == Archetype.KEYS || archetype == Archetype.BASS;
			final float[] ratios1 = { .5f, 1, 1, 1, 2, 2, 3, 4 };
			final float[] ratios2 = { 1, 1, 2, 3, 4, 5, 7, 14 };
			final int[][] fm = {
				{P.FM1_RATIO, P.FM1_AMOUNT, P.FM1_FEEDBACK, P.FM1_MODWAVE, P.FM1_CARWAVE, P.FM1_FINE},
				{P.FM2_RATIO, P.FM2_AMOUNT, P.FM2_FEEDBACK, P.FM2_MODWAVE, P.FM2_CARWAVE, P.FM2_FINE},
			};
			for (int i = 0; i < 2; i++) {
				if ((i == 0 ? osc1 : osc2) != P.OscillatorMode.FM) continue;
				final int[] o = fm[i];
				final float[] ratios = i == 0 ? ratios1 : ratios2;
				P.setDirectly(o[0], wild ? fullRange() : FmOscillator.ratioValue(ratios[RANDOM.nextInt(ratios.length)]));
				P.setDirectly(o[1], wild ? fullRange() : range(.25f, .7f));
				P.setDirectly(o[2], enable(wild ? .6f : .35f) ? range(.1f, wild ? 1 : .6f) : 0);
				if (enable(wild ? .5f : .25f)) P.setDirectly(o[3], FmWaves.value(RANDOM.nextInt(FmWaves.COUNT)));
				if (enable(wild ? .5f : .2f)) P.setDirectly(o[4], FmWaves.value(RANDOM.nextInt(FmWaves.COUNT)));
				// a detuned modulator: bells and beating
				if (enable(wild ? .4f : .12f)) P.setDirectly(o[5], range(.3f, .7f));
				// the index decays for struck sounds, as a DX7 patch's would
				final int contour = i == 0 ? P.FM1_CONTOUR : P.FM2_CONTOUR;
				if (struck ? enable(.8f) : enable(.15f)) P.setDirectly(contour, Contour.fromDecay(range(wild ? .05f : .2f, .7f)));
				else if (enable(swells ? .35f : .08f)) P.setDirectly(contour, range(.6f, wild ? 1 : .85f));
				if (enable(.3f)) P.setDirectly(i == 0 ? P.FM1_KEY : P.FM2_KEY, range(.5f, .75f));
			}
		}

		// West: a modulator at a musical ratio (now and then a free, slow one),
		// a little FM, a fold that sings, mostly a sine modulator, Symmetry
		// mostly centred, AM now and then; the fold decays for struck sounds
		// and swells for pads; OSC 2 now and then modulated by OSC 1
		if (osc1 == P.OscillatorMode.WEST || osc2 == P.OscillatorMode.WEST) {
			final boolean struck = archetype == Archetype.PLUCK || archetype == Archetype.KEYS || archetype == Archetype.BASS;
			final float[] ratios = { .5f, 1, 1, 1, 2, 2, 3, 4 };
			for (int i = 0; i < 2; i++) {
				if ((i == 0 ? osc1 : osc2) != P.OscillatorMode.WEST) continue;
				P.setDirectly(P.WEST1_RATIO + i, wild ? fullRange()
						: enable(.1f) ? WestOscillator.freeValue(RANDOM.nextInt(WestOscillator.FREE_RATES.length))
						: WestOscillator.ratioValue(ratios[RANDOM.nextInt(ratios.length)]));
				P.setDirectly(P.WEST1_INDEX + i, wild ? fullRange() : range(0, .45f));
				P.setDirectly(P.WEST1_TIMBRE + i, wild ? fullRange() : range(.15f, .75f));
				if (enable(wild ? .5f : .3f)) P.setDirectly(P.WEST1_MODWAVE + i, RANDOM.nextInt(3) / 2f);
				P.setDirectly(P.WEST1_SYM + i, enable(wild ? .5f : .3f) ? range(wild ? 0 : .3f, wild ? 1 : .7f) : .5f);
				P.setDirectly(P.WEST1_AM + i, enable(wild ? .4f : .2f) ? range(.3f, 1) : 0);
				if (struck ? enable(.7f) : enable(.15f)) P.setDirectly(P.WEST1_CONTOUR + i, Contour.fromDecay(range(wild ? .05f : .2f, .7f)));
				else if (enable(swells ? .35f : .08f)) P.setDirectly(P.WEST1_CONTOUR + i, range(.6f, wild ? 1 : .85f));
			}
			if (osc2 == P.OscillatorMode.WEST && osc1 != P.OscillatorMode.WEST && enable(wild ? .4f : .25f) && osc1.sounds()) P.setDirectly(P.WEST2_MODSRC, 1);
		}

		// Modal: struck or plucked for the short archetypes, rained on, blown
		// or bowed for pads and drones; any body, ringing a while, struck off
		// its centre (now and then in it: a tube); OSC 2 now and then driven
		// by OSC 1; each oscillator that plays Modal its own body
		if (osc1 == P.OscillatorMode.MODAL || osc2 == P.OscillatorMode.MODAL) {
			final boolean struck = archetype == Archetype.PLUCK || archetype == Archetype.KEYS || archetype == Archetype.BASS;
			final int[] strikes = { ModalOscillator.MALLET, ModalOscillator.MALLET, ModalOscillator.PLUCK };
			final int[] long_ = { ModalOscillator.RAIN, ModalOscillator.BLOW, ModalOscillator.BOW, ModalOscillator.BOW };
			for (int i = 0; i < 2; i++) {
				if ((i == 0 ? osc1 : osc2) != P.OscillatorMode.MODAL) continue;
				final int e = wild ? RANDOM.nextInt(5) : struck ? strikes[RANDOM.nextInt(strikes.length)] : long_[RANDOM.nextInt(long_.length)];
				P.setDirectly(P.MODAL1_EXCITER + i, ModalOscillator.exciterValue(e, i == 1));
				P.setDirectly(P.MODAL1_GEOMETRY + i, wild ? fullRange() : enable(.3f) ? range(.25f, .3f) : range(.05f, .9f));
				P.setDirectly(P.MODAL1_DAMPING + i, wild ? fullRange() : range(.1f, struck ? .55f : .4f)); // up = more damping
				P.setDirectly(P.MODAL1_BRIGHTNESS + i, wild ? fullRange() : range(.3f, .85f));
				P.setDirectly(P.MODAL1_POSITION + i, enable(.15f) ? .5f : range(.08f, .45f));
				P.setDirectly(P.MODAL1_TIMBRE + i, wild ? fullRange() : range(.35f, .85f));
				P.setDirectly(P.MODAL1_META + i, range(.2f, .8f));
				if (struck ? enable(.4f) : enable(.1f)) P.setDirectly(P.MODAL1_CONTOUR + i, Contour.fromDecay(range(.2f, .7f)));
				else if (enable(swells ? .3f : .05f)) P.setDirectly(P.MODAL1_CONTOUR + i, range(.6f, .85f));
			}
			if (osc2 == P.OscillatorMode.MODAL && enable(wild ? .4f : .2f) && osc1.sounds()) {
				P.setDirectly(P.MODAL2_EXCITER, ModalOscillator.exciterValue(ModalOscillator.EXT, true));
			}
		}

		// Granular: any sample there is (the folder's too), its own root key;
		// pads and drones drift slowly through it with Spray and long grains,
		// played sounds read near real speed with shorter, denser grains;
		// mostly Hann, now and then a harder window or a backwards playhead
		final String[] samples = { "", "" };
		if (osc1 == P.OscillatorMode.GRANULAR || osc2 == P.OscillatorMode.GRANULAR) {
			final java.util.List<SampleLibrary.Entry> list = SampleLibrary.list();
			final boolean slow = archetype == Archetype.PAD || archetype == Archetype.DRONE;
			for (int i = 0; i < 2; i++) {
				if ((i == 0 ? osc1 : osc2) != P.OscillatorMode.GRANULAR) continue;
				final int o = i; // GRAN1_* + o
				final String name = list.get(RANDOM.nextInt(list.size())).name();
				samples[i] = name;
				final int root = SampleLibrary.rootOf(name);
				P.setDirectly(P.GRAN1_ROOT + o, GranularOscillator.rootValue(root >= 0 ? root : GranularOscillator.ROOT_DEFAULT));
				P.setDirectly(P.GRAN1_POSITION + o, fullRange());
				P.setDirectly(P.GRAN1_WIDTH + o, wild ? fullRange() : slow ? range(.55f, .85f) : range(.35f, .65f));
				P.setDirectly(P.GRAN1_DENSITY + o, wild ? fullRange() : slow ? range(.45f, .75f) : range(.6f, .85f));
				P.setDirectly(P.GRAN1_WINDOW + o, enable(wild ? .5f : .25f) ? fullRange() : 0);
				final float move = slow ? range(.52f, .68f) : range(.68f, .8f);
				P.setDirectly(P.GRAN1_MOVEMENT + o, enable(wild ? .35f : .1f) ? 1 - move : move);
				P.setDirectly(P.GRAN1_SPRAY + o, enable(slow ? .7f : wild ? .5f : .2f) ? range(.1f, slow ? .6f : .35f) : 0);
				P.setDirectly(P.GRAN1_KEY + o, wild && enable(.15f) ? 0 : 1);
				// a pluck or a strike read forwards: now and then once, a note that ends
				final boolean struck = archetype == Archetype.PLUCK || archetype == Archetype.KEYS;
				P.setDirectly(P.GRAN1_ONCE + o, struck && P.VAL[P.GRAN1_MOVEMENT + o] > .5f && enable(.5f) ? 1 : 0);
				P.setDirectly(P.GRAN1_EVEN + o, even(name, o));
			}
		}
		PresetHandler.applySamples(samples);

		// two engines: the mix rolled above is meant for how loud they are, not
		// for their faders; WILD keeps them as they fall
		if (osc1 != osc2 && osc1.sounds() && osc2.sounds() && !wild) {
			final float[] v = P.VAL.clone();
			OscLoudness.balance(v, osc1, osc2, samples);
			P.setDirectly(P.OSC1_LEVEL, v[P.OSC1_LEVEL]);
			P.setDirectly(P.OSC2_LEVEL, v[P.OSC2_LEVEL]);
			P.setDirectly(P.GRAN1_POSITION, v[P.GRAN1_POSITION]);
			P.setDirectly(P.GRAN2_POSITION, v[P.GRAN2_POSITION]);
		}

		// Sub oscillator — occasional bass weight, more often on basses. One:
		// OSC 1's, OSC 2's where only that is VA (two would pile up the low end)
		final boolean sub2 = osc1 != P.OscillatorMode.BLEP && osc2 == P.OscillatorMode.BLEP;
		if (enable(archetype == Archetype.BASS ? .5f : .2f)) {
			// after the OSC 1·2 mix (format 15): the old 0.1–0.4 under a typical mix
			P.setDirectly(sub2 ? P.OSC2_SUB_VOLUME : P.OSC_SUB_VOLUME, OscLevels.subFrom26(range(0.07f, 0.28f), OLD_GAIN));
			// mostly an octave or two down, now and then a subharmonic (÷3, ÷5)
			final float d = RANDOM.nextFloat();
			P.setDirectly(sub2 ? P.OSC2_SUB_DIVIDE : P.OSC_SUB_DIVIDE, d < .55f ? 0f : d < .85f ? 2f / 3f : d < .93f ? 1f / 3f : 1f);
			// triangle, square, now and then a saw's buzz
			final float w = RANDOM.nextFloat();
			P.setDirectly(sub2 ? P.OSC2_SUB_WAVE : P.OSC_SUB_WAVE, w < .45f ? 0f : w < .8f ? 1f : .5f);
		}

		// Noise: mostly a breath of air, now and then a lot of it
		if (enable(.3f)) {
			P.setDirectly(P.OSC_NOISE_LEVEL, enable(wild ? .6f : .35f) ? range(.4f, .667f) : range(.2f, .4f));
		}

		// ── Envelopes ──────────────────────────────────────────────────────────
		ampEnvelope(archetype, exciter);

		// the lowpass gate: now and then on plucks, keys and wild ones, a
		// vactrol ping (Strike) half of those times
		if ((archetype == Archetype.PLUCK || archetype == Archetype.KEYS || wild) && enable(wild ? .3f : .25f)) {
			P.setDirectly(P.LPG_MODE, enable(.8f) ? .5f : 1f);
			P.setDirectly(P.LPG_RESPONSE, range(.15f, wild ? 1 : .7f));
			P.setDirectly(P.LPG_COLOR, range(.4f, 1));
			if (enable(.5f)) {
				// a strike ignores Sustain: its decay has to ring
				P.setDirectly(P.AMP_ENV_STRIKE, 1);
				P.setDirectly(P.AMP_ENV_D, Math.max(P.VAL[P.AMP_ENV_D], ms(range(500, 2500))));
			}
		}

		if (played && !wild) {
			P.setDirectly(P.AMP_ENV_VELOCITY_SENS, enable(.7f) ? 1 : 0);
		} else if (enable(.2f)) {
			P.setDirectly(P.AMP_ENV_VELOCITY_SENS, 1);
		}

		// ── Filters ────────────────────────────────────────────────────────────
		final boolean filter1on = enable(.7f);
		final boolean filter2on = enable(.22f);
		int type1 = -1;
		if (filter1on) {
			P.setDirectly(P.FILTER1_ON, 1);
			type1 = wild ? (int) (fullRange() * 5.999f) : pickFilterType();
			final float cutoff = filter(P.FILTER1_FREQ, P.FILTER1_RESONANCE, P.FILTER1_TYPE, type1, wild, archetype);
			filterEnvelope(archetype, type1, cutoff);
			if (wild) letThrough(P.FILTER1_FREQ, P.FILTER1_ENV_DEPTH, type1);
			if (played && enable(.5f)) P.setDirectly(P.FILTER1_ENV_VELOCITY_SENS, 1);
			if (enable(.1f)) P.setDirectly(P.FILTER1_OVERLOAD, range(.3f, .7f));
		} else {
			P.setDirectly(P.FILTER1_ON, 0);
		}
		if (filter2on) {
			P.setDirectly(P.FILTER2_ON, 1);
			final int type2 = wild ? (int) (fullRange() * 5.999f) : pickFilterType();
			filter(P.FILTER2_FREQ, P.FILTER2_RESONANCE, P.FILTER2_TYPE, type2, wild, archetype);
			if (wild) letThrough(P.FILTER2_FREQ, P.FILTER2_ENV_DEPTH, type2);
		} else {
			P.setDirectly(P.FILTER2_ON, 0);
		}
		if (filter1on && filter2on) {
			P.setDirectly(P.FILTER_PARALLEL, range(.334f, 1));
		} else {
			if (filter1on || filter2on) {
				P.setDirectly(P.FILTER_PARALLEL, 0);
			}
		}

		// ── Mono and glide: leads and basses now and then (never the exciter:
		// legato re-plucks its strings, which clicks) ─────────────────────────
		if (!exciter && (archetype == Archetype.LEAD ? enable(.4f) : archetype == Archetype.BASS ? enable(.3f) : wild && enable(.15f))) {
			P.setDirectly(P.OSC_MONO, 1);
			if (enable(.6f)) P.setDirectly(P.OSC_GLIDE_RATE, range(.42f, .55f)); // x(.03 … .09), the recipes' glides
		}

		// ── LFO ────────────────────────────────────────────────────────────────
		// Depth defaults to 1 (P); the generator brings each LFO in from 0
		P.setDirectly(P.MOD_AMOUNT_BASE, 0);
		P.setDirectly(P.LFO2_AMOUNT_BASE, 0);
		// LFO 1 target amounts to neutral (the defaults are neutral too; kept
		// so the generator never depends on them)
		P.setDirectly(P.MOD_FILTER1_AMOUNT, .5f);
		P.setDirectly(P.MOD_FILTER2_AMOUNT, .5f);
		P.setDirectly(P.MOD_PITCH_AMOUNT, .5f);
		P.setDirectly(P.MOD_PITCH2_AMOUNT, .5f);
		P.setDirectly(P.MOD_WAVE1_AMOUNT, .5f);
		P.setDirectly(P.MOD_WAVE2_AMOUNT, .5f);

		boolean lfo1on = false;
		if (enable(.5f)) {
			lfo1on = true;
			P.setDirectly(P.MOD_AMOUNT_BASE, range(0.15f, 0.45f));
			// Slow and drifting rather than fast and looping (the bank's lesson);
			// vibrato speed for leads; WILD now and then at audio rate
			final float hz;
			if (enable(wild ? .3f : .08f)) hz = logRange(25, 300); // buzz and growl: FM at audio rate
			else if (archetype == Archetype.PAD || archetype == Archetype.DRONE) hz = range(.08f, 1.5f);
			else if (archetype == Archetype.LEAD) hz = range(3.5f, 6.5f);
			else hz = enable(.75f) ? range(.15f, 3) : range(3, 9);
			P.setDirectly(P.MOD_RATE, lfoHz(hz));
			P.setDirectly(P.MOD_LFO_TYPE, lfoShape(wild));
			// Pick one primary target; pitch vibrato stays subtle
			int targetRoll = RANDOM.nextInt(3);
			if (targetRoll == 0 && filter1on) {
				P.setDirectly(P.MOD_FILTER1_AMOUNT, range(0.6f, 0.85f));
			} else if (targetRoll == 1) {
				// the Exciter reads Excite (Wave) at note-on only: move its Position (PW)
				if (va1 || exc1) P.setDirectly(P.MOD_PW1_AMOUNT, range(0.65f, 0.85f));
				else P.setDirectly(P.MOD_WAVE1_AMOUNT, range(0.6f, 0.8f));
			} else {
				P.setDirectly(P.MOD_PITCH_AMOUNT, wild ? range(.6f, .9f) : range(0.55f, 0.68f));
			}
		}

		// ── LFO 2: now and then a slow second movement ─────────────────────────
		if (enable(.35f)) {
			P.setDirectly(P.LFO2_AMOUNT_BASE, range(0.2f, 0.45f));
			P.setDirectly(P.LFO2_RATE, lfoHz(range(.05f, .8f)));
			P.setDirectly(P.LFO2_TYPE, RANDOM.nextInt(4) / 5f); // sine, tri, down, up
			int targetRoll = RANDOM.nextInt(4);
			if (targetRoll == 0) {
				P.setDirectly(P.MOD_LFO2_OSC2VOL_AMOUNT, range(0.6f, 0.75f));
			} else if (targetRoll == 1 && filter1on) {
				P.setDirectly(P.MOD_LFO2_FILTER1_AMOUNT, range(0.6f, 0.8f));
			} else if (lfo1on) {
				// LFO 1 breathing or drifting with LFO 2: motion that doesn't loop
				if (enable() || P.VAL[P.MOD_RATE] > lfoHz(20)) {
					P.setDirectly(P.MOD_LFO2_LFOAMT_AMOUNT, range(0.65f, 0.9f));
				} else {
					P.setDirectly(P.MOD_LFO2_LFORATE_AMOUNT, plusHz(range(.3f, 2.5f)));
				}
			} else if (va2 || exc2) {
				P.setDirectly(P.MOD_LFO2_PW2_AMOUNT, range(0.65f, 0.85f));
			} else {
				P.setDirectly(P.MOD_LFO2_WAVE2_AMOUNT, range(0.6f, 0.8f));
			}
		}

		// ── Turing machine: rarely, a stepped line on the filter or the wave ──
		if (enable(wild ? .2f : .1f)) {
			for (int i = 0; i < P.TURING_STEP_COUNT; i++) {
				P.setDirectly(P.TURING_STEP_FIRST + i, RANDOM.nextFloat());
			}
			final int[] lengths = { 4, 5, 8, 8, 16 };
			P.setDirectly(P.TURING_LENGTH, (lengths[RANDOM.nextInt(lengths.length)] - 2) / 14f);
			P.setDirectly(P.TURING_RATE, turingHz(logRange(1, 8)));
			P.setDirectly(P.TURING_CHANCE, enable() ? range(.05f, .3f) : 0);
			P.setDirectly(P.TURING_JITTER, range(.3f, 1));
			// depths are quartic and the Turing machine has no amount:
			// .75-.88 is about ±6-40 % of the cutoff, .7-.85 a clear step in the shape
			if (filter1on && enable(.6f)) {
				P.setDirectly(P.MOD_TURING_FILTER1_AMOUNT, range(0.75f, 0.88f));
			} else if (va1 || exc1) {
				P.setDirectly(P.MOD_TURING_PW1_AMOUNT, range(0.7f, 0.85f));
			} else {
				P.setDirectly(P.MOD_TURING_WAVE1_AMOUNT, range(0.7f, 0.85f));
			}
		}

		// ── Mod wheel: always takes the patch somewhere ────────────────────────
		wheel(archetype, type1, lfo1on, exc1, exc2, va1);

		// ── FX: space for pads, drones and plucks, a little for leads ──────────
		effects(archetype);

		// an Off oscillator: what was picked for it goes to the one that plays
		if (osc1.sounds() != osc2.sounds()) oneOscillator(osc1, osc2);

		// the picks above were made on the old grid's cells: as slots, as a
		// patch of format 22 would load (same sound, same draws)
		GridSlots.cellsToSlots(true);
		// then a few of what the slots reach beyond the grid
		newRoutes(archetype, osc1, osc2);
		// and the envelopes' Delay and One Shot
		filterEnvelopeTurns(archetype);
		env1Turns(archetype, osc1, osc2);
		// and OSC 1 into OSC 2's FM: four operators
		fourOperators(archetype, osc1, osc2);
		frost(archetype);

		// all of it together, WILD too: turned down where it would lean on the
		// limiter (a ringing filter alone adds 30 dB); no draws, never up
		final float[] rolled = P.TARGET_VAL.clone();
		final double cut = OutputLevel.trim(rolled, samples);
		if (cut > 0) P.setDirectly(P.VOLUME, rolled[P.VOLUME]);
		log.debug("Random level: Volume {} dB", -Math.round(cut * 10) / 10.0);

		P.LAST_LOADED_PATCH_NAME = createFancyPatchName(archetype);
		P.LAST_LOADED_PATCH_TAGS = PatchTags.NONE;
		P.LAST_LOADED_PATCH_ID = null;
		P.markPatchClean();
		log.info("Randomized patch [{}]: {}", archetype, P.LAST_LOADED_PATCH_NAME);
		SynthPi.uiMessage("Randomized patch (" + P.LAST_LOADED_PATCH_NAME + ")");
	}

	/** One oscillator is Off. The picks are made as for two (so a seeded run
	 * keeps its other patches); here whatever needs the silent one moves to the
	 * other's timbre: its own Shape columns, OSC 1·2 (which would only fade the
	 * sound out, or do nothing), Ringmod, Pitch 2. Sync and Ringmod go, and
	 * OSC 2 alone plays in tune, no interval to an OSC 1 that isn't there. */
	private static void oneOscillator(P.OscillatorMode osc1, P.OscillatorMode osc2) {
		final boolean first = osc1.sounds();
		final P.OscillatorMode m = first ? osc1 : osc2;
		final boolean pw = m == P.OscillatorMode.BLEP || m == P.OscillatorMode.EXITER;
		final int timbre = first ? (pw ? GridSlots.COL_PW1 : GridSlots.COL_WAVE1) : (pw ? GridSlots.COL_PW2 : GridSlots.COL_WAVE2);
		// the silent one's Shape columns first: they were meant as a timbre.
		// Pitch 2 works without OSC 1, but was picked to sweep the sync
		final int[] dead = { first ? GridSlots.COL_PW2 : GridSlots.COL_PW1, first ? GridSlots.COL_WAVE2 : GridSlots.COL_WAVE1,
			GridSlots.COL_MIX, GridSlots.COL_RING, GridSlots.COL_PITCH2 };
		for (int row = 0; row < GridSlots.ROWS; row++) {
			final int to = GridSlots.GRID[timbre][row];
			for (final int col : dead) {
				final int from = GridSlots.GRID[col][row];
				if (from < 0 || neutral(from)) continue;
				if (to >= 0 && neutral(to)) {
					float depth = P.VAL[from];
					if (row == GridSlots.ROW_WHEEL) {
						// one way only: towards the control's farther end
						final float size = Math.abs(depth - .5f);
						depth = timbreValue(first ? 0 : 1, m) < .5f ? .5f + size : .5f - size;
					}
					P.setDirectly(to, depth);
				}
				P.setDirectly(from, .5f);
			}
		}
		P.setDirectly(P.OSC2_SYNC, 0);
		P.setDirectly(P.OSC2_AM, 0);
		if (!first) {
			if (Math.round((P.VAL[P.OSC2_TUNING] - .5f) * 48) % 12 != 0) P.setDirectly(P.OSC2_TUNING, .5f);
			P.setDirectly(P.OSC2_TUNING_FINE, .5f);
		}
	}

	/** Where the control stands that an engine's timbre column moves
	 * ({@link GridSlots#target}); {@code i}: 0 OSC 1, 1 OSC 2. */
	private static float timbreValue(int i, P.OscillatorMode m) {
		switch (m) {
			case BLEP: return P.VAL[i == 0 ? P.OSC1_PULSE_WIDTH : P.OSC2_PULSE_WIDTH];
			case EXITER: return P.VAL[i == 0 ? P.EXC1_POSITION : P.EXC2_POSITION];
			case ADDITIVE:
				switch (GridSlots.additivePick(P.VAL, i == 0 ? GridSlots.COL_WAVE1 : GridSlots.COL_WAVE2)) {
					case 2: return P.VAL[i == 0 ? P.ADD1_FORMANT : P.ADD2_FORMANT];
					case 5: return P.VAL[i == 0 ? P.ADD1_COMB : P.ADD2_COMB];
					default: return P.VAL[i == 0 ? P.OSC1_WAVE : P.OSC2_WAVE];
				}
			case FM: return P.VAL[i == 0 ? P.FM1_AMOUNT : P.FM2_AMOUNT];
			case GRANULAR: return P.VAL[P.GRAN1_POSITION + i];
			case WEST: return P.VAL[P.WEST1_TIMBRE + i];
			case MODAL: return P.VAL[P.MODAL1_BRIGHTNESS + i];
			default: return P.VAL[i == 0 ? P.OSC1_WAVE : P.OSC2_WAVE];
		}
	}

	private static Archetype pickArchetype() {
		int roll = RANDOM.nextInt(100);
		for (int i = 0; i < ARCHETYPE_WEIGHTS.length; i++) {
			roll -= ARCHETYPE_WEIGHTS[i];
			if (roll < 0) return Archetype.values()[i];
		}
		return Archetype.PAD;
	}

	// ── Amp envelope ───────────────────────────────────────────────────────────

	private static void ampEnvelope(Archetype archetype, boolean exciter) {
		if (archetype == Archetype.WILD) {
			// the old way: raw values, short clicks and silent sustains included
			P.setDirectly(P.AMP_ENV_A, range(0, exciter ? .3f : .8f));
			P.setDirectly(P.AMP_ENV_D, fullRange());
			P.setDirectly(P.AMP_ENV_S, exciter ? 1 : fullRange());
			P.setDirectly(P.AMP_ENV_R, range(.1f, .9f));
			if (enable(.2f)) P.setDirectly(P.AMP_ENV_LOOP, 1);
			return;
		}
		if (exciter) {
			// the string decays by itself: a fast attack (a slow one fades in a
			// string that is already dying), full sustain, the release lets it ring
			final boolean ringOn = archetype == Archetype.PAD || archetype == Archetype.DRONE;
			P.setDirectly(P.AMP_ENV_A, ms(ringOn ? range(5, 300) : range(2, 15)));
			P.setDirectly(P.AMP_ENV_D, ms(range(200, 2000)));
			P.setDirectly(P.AMP_ENV_S, 1);
			P.setDirectly(P.AMP_ENV_R, ms(ringOn ? range(1500, 6000) : range(250, 1500)));
			return;
		}
		switch (archetype) {
			case PAD:
				P.setDirectly(P.AMP_ENV_A, range(0.4f, 0.75f)); // 410 ms … 5 s
				P.setDirectly(P.AMP_ENV_D, range(0.3f, 0.6f));
				P.setDirectly(P.AMP_ENV_S, range(0.75f, 1.0f)); // −10 … 0 dB
				P.setDirectly(P.AMP_ENV_R, range(0.4f, 0.8f));
				break;
			case DRONE:
				P.setDirectly(P.AMP_ENV_A, ms(range(800, 6000)));
				P.setDirectly(P.AMP_ENV_D, ms(range(2000, 8000)));
				P.setDirectly(P.AMP_ENV_S, db(range(-6, 0)));
				P.setDirectly(P.AMP_ENV_R, ms(range(2500, 12000)));
				break;
			case PLUCK:
				if (enable(.12f)) {
					// now and then the old click: a short blip is a sound too
					P.setDirectly(P.AMP_ENV_A, 0);
					P.setDirectly(P.AMP_ENV_D, ms(range(30, 200)));
					P.setDirectly(P.AMP_ENV_S, 0);
					P.setDirectly(P.AMP_ENV_R, ms(range(30, 150)));
					break;
				}
				// decay runs to −80 dB over D (−20 dB after a quarter of it),
				// so a pluck that rings for a second needs a D of several
				P.setDirectly(P.AMP_ENV_A, ms(range(2, 8)));
				P.setDirectly(P.AMP_ENV_D, ms(logRange(1200, 6000)));
				P.setDirectly(P.AMP_ENV_S, enable(.2f) ? db(range(-30, -20)) : 0);
				P.setDirectly(P.AMP_ENV_R, ms(range(250, 1500)));
				break;
			case KEYS:
				// a strike that decays into a low sustain, like a piano held down
				P.setDirectly(P.AMP_ENV_A, ms(range(2, 15)));
				P.setDirectly(P.AMP_ENV_D, ms(range(900, 5000)));
				P.setDirectly(P.AMP_ENV_S, db(range(-28, -10)));
				P.setDirectly(P.AMP_ENV_R, ms(range(250, 900)));
				break;
			case LEAD:
				P.setDirectly(P.AMP_ENV_A, range(0f, 0.2f)); // 2 … 26 ms
				P.setDirectly(P.AMP_ENV_D, range(0.2f, 0.5f));
				P.setDirectly(P.AMP_ENV_S, db(range(-10, 0)));
				P.setDirectly(P.AMP_ENV_R, ms(range(60, 600)));
				break;
			case BASS:
				P.setDirectly(P.AMP_ENV_A, ms(range(2, 15)));
				P.setDirectly(P.AMP_ENV_D, ms(range(120, 900)));
				P.setDirectly(P.AMP_ENV_S, db(range(-14, -2)));
				P.setDirectly(P.AMP_ENV_R, ms(range(40, 350)));
				break;
			default:
				break;
		}
	}

	// ── Filters ────────────────────────────────────────────────────────────────

	/** Mostly low-passes; the odd types keep their share. */
	private static int pickFilterType() {
		final int r = RANDOM.nextInt(100);
		if (r < 40) return LP24;
		if (r < 65) return LP12;
		if (r < 78) return BP;
		if (r < 86) return HP;
		if (r < 93) return NOTCH;
		return ALLPASS;
	}

	/** Rolls a filter, returns its cutoff in Hz. */
	private static float filter(int freq, int res, int typeIndex, int type, boolean wild, Archetype a) {
		P.setDirectly(typeIndex, type / 5f);
		if (wild) {
			final float v = range(.2f, .8f); // 35 Hz … 8.8 kHz, as it always was
			P.setDirectly(freq, v);
			P.setDirectly(res, enable(.3f) ? range(.75f, .97f) : range(0, .7f));
			return 21600 * v * v * v * v;
		}
		// cutoffs where the type still lets something through; a held low-pass
		// stays above the low notes' fundamentals (key tracking halves it at C4)
		final float f;
		switch (type) {
			case HP:    f = logRange(60, 900); break;
			case BP:    f = logRange(300, 3500); break;
			case NOTCH:
			case ALLPASS: f = logRange(200, 5000); break;
			default:
				final boolean held = a == Archetype.PAD || a == Archetype.DRONE || a == Archetype.LEAD;
				f = logRange(held ? 450 : 250, 7000);
				break;
		}
		P.setDirectly(freq, hz(f));
		// resonance: mostly moderate, sometimes ringing, rarely screaming
		final int r = RANDOM.nextInt(100);
		P.setDirectly(res, r < 72 ? range(0, .6f) : r < 94 ? range(.6f, .85f) : range(.85f, .97f));
		return f;
	}

	/** WILD rolls cutoff and sweep raw, so a filter could stay shut for the
	 * whole note (a low-pass at 57 Hz swept 3.6 kHz down): a cutoff that never
	 * lets a note through is mirrored to the other side of the last one that
	 * does, a sweep that would shut the filter ends short of it. No rolls of
	 * its own; notch and all-pass always let something through. */
	private static void letThrough(int freqIndex, int depthIndex, int type) {
		final float v = P.VAL[freqIndex], d = (P.VAL[depthIndex] - .5f) * 2;
		float cutoff = 21600 * v * v * v * v, sweep = Math.signum(d) * 21600 * d * d * d * d;
		final float rolledCutoff = cutoff, rolledSweep = sweep;
		switch (type) {
			case LP24:
			case LP12:
				if (cutoff + Math.max(0, sweep) < 400) cutoff = mirror(cutoff, 400);
				sweep = Math.max(sweep, -.7f * cutoff);
				break;
			case BP:
				if (cutoff + Math.max(0, sweep) < 200) cutoff = mirror(cutoff, 200);
				if (cutoff > 3500) cutoff = mirror(cutoff, 3500);
				sweep = Math.max(-.7f * cutoff, Math.min(5000, sweep));
				break;
			case HP:
				if (cutoff > 1200) cutoff = mirror(cutoff, 1200);
				sweep = Math.min(1500, sweep);
				break;
			default:
				break;
		}
		if (cutoff != rolledCutoff) P.setDirectly(freqIndex, hz(cutoff));
		if (sweep != rolledSweep) P.setDirectly(depthIndex, fenv(sweep));
	}

	/** {@code f} on the other side of {@code edge}, half as far (in octaves). */
	private static float mirror(float f, float edge) {
		return edge * (float) Math.sqrt(edge / Math.max(20, f));
	}

	private static void filterEnvelope(Archetype archetype, int type, float cutoff) {
		if (archetype == Archetype.WILD) {
			P.setDirectly(P.FILTER1_ENV_DEPTH, fullRange());
			P.setDirectly(P.FILTER1_ENV_A, range(0, .7f));
			P.setDirectly(P.FILTER1_ENV_D, fullRange());
			P.setDirectly(P.FILTER1_ENV_S, fullRange());
			P.setDirectly(P.FILTER1_ENV_R, fullRange());
			if (enable(.25f)) P.setDirectly(P.FILTER1_ENV_LOOP, 1);
			return;
		}
		// the sweep is what makes it musical: Hz added at the envelope's peak;
		// now and then it closes instead (and the high-pass then opens)
		final boolean slow = archetype == Archetype.PAD || archetype == Archetype.DRONE;
		float sweep = slow ? logRange(200, 3000) : logRange(600, 9000);
		// (a closing low-pass sweep stays smaller than the cutoff, or it shuts)
		if (enable(type == HP ? .5f : .1f)) sweep = type == HP ? -sweep * .3f : -Math.min(sweep * .3f, cutoff * .6f);
		P.setDirectly(P.FILTER1_ENV_DEPTH, fenv(sweep));
		switch (archetype) {
			case PAD:
			case DRONE:
				P.setDirectly(P.FILTER1_ENV_A, ms(range(300, 6000)));
				P.setDirectly(P.FILTER1_ENV_D, ms(range(1000, 8000)));
				P.setDirectly(P.FILTER1_ENV_S, share(range(.15f, .6f)));
				P.setDirectly(P.FILTER1_ENV_R, ms(range(800, 6000)));
				if (enable(.12f)) P.setDirectly(P.FILTER1_ENV_LOOP, 1);
				break;
			case PLUCK:
			case KEYS:
				P.setDirectly(P.FILTER1_ENV_A, 0f);
				P.setDirectly(P.FILTER1_ENV_D, ms(logRange(300, 3000)));
				P.setDirectly(P.FILTER1_ENV_S, enable(.3f) ? share(range(.05f, .3f)) : 0f);
				P.setDirectly(P.FILTER1_ENV_R, ms(range(150, 1000)));
				break;
			case LEAD:
				P.setDirectly(P.FILTER1_ENV_A, range(0f, 0.15f));
				P.setDirectly(P.FILTER1_ENV_D, ms(range(80, 1200)));
				P.setDirectly(P.FILTER1_ENV_S, share(range(.15f, .6f)));
				P.setDirectly(P.FILTER1_ENV_R, ms(range(80, 600)));
				if (enable(.08f)) P.setDirectly(P.FILTER1_ENV_LOOP, 1);
				break;
			case BASS:
				P.setDirectly(P.FILTER1_ENV_A, range(0f, 0.05f));
				P.setDirectly(P.FILTER1_ENV_D, ms(range(60, 700)));
				P.setDirectly(P.FILTER1_ENV_S, share(range(.05f, .4f)));
				P.setDirectly(P.FILTER1_ENV_R, ms(range(40, 350)));
				break;
			default:
				break;
		}
	}

	// ── Mod wheel ──────────────────────────────────────────────────────────────

	/** One or two wheel routes that take the patch further: brighter, more
	 * motion, faster motion, more grit or the second oscillator in. */
	private static void wheel(Archetype archetype, int type1, boolean lfo1on, boolean exc1, boolean exc2, boolean va1) {
		final int routes = enable(.4f) ? 2 : 1;
		for (int i = 0, tries = 0; i < routes && tries < 12; tries++) {
			final boolean done;
			switch (RANDOM.nextInt(8)) {
				case 0: // open the filter
					done = (type1 == LP24 || type1 == LP12 || type1 == BP) && neutral(P.MOD_WHEEL_FILTER1_AMOUNT)
						&& set(P.MOD_WHEEL_FILTER1_AMOUNT, fenv(logRange(1500, 8000)));
					break;
				case 1: // more of LFO 1, or a classic vibrato if it is off
					if (!neutral(P.MOD_WHEEL_LFOAMT_AMOUNT)) { done = false; break; }
					if (!lfo1on) {
						P.setDirectly(P.MOD_RATE, lfoHz(range(4.5f, 6.5f)));
						P.setDirectly(P.MOD_LFO_TYPE, .1f);
						P.setDirectly(P.MOD_PITCH_AMOUNT, vib(range(.2f, .6f)));
					}
					done = set(P.MOD_WHEEL_LFOAMT_AMOUNT, range(.85f, 1));
					break;
				case 2: // faster LFO 1
					done = lfo1on && neutral(P.MOD_WHEEL_LFORATE_AMOUNT) && set(P.MOD_WHEEL_LFORATE_AMOUNT, plusHz(range(2, 12)));
					break;
				case 3: // the timbre: VA Shape, Table position, Additive brightness, the Exciter's Position
					if (va1) {
						done = neutral(P.MOD_WHEEL_PW1_AMOUNT) && set(P.MOD_WHEEL_PW1_AMOUNT, xc(signed(.3f, .6f)));
					} else if (exc1) { // Position, towards the farther end of the string
						done = neutral(P.MOD_WHEEL_PW1_AMOUNT)
							&& set(P.MOD_WHEEL_PW1_AMOUNT, xc(P.VAL[P.EXC1_POSITION] < .5f ? range(.3f, .6f) : -range(.3f, .6f)));
					} else {
						done = neutral(P.MOD_WHEEL_WAVE1_AMOUNT) && set(P.MOD_WHEEL_WAVE1_AMOUNT, xc(signed(.3f, .6f)));
					}
					break;
				case 4: // the second oscillator: in, or up (sync sweeps, 1–3 octaves)
					if (P.VAL[P.OSC2_SYNC] > 0 && !exc2) {
						done = neutral(P.MOD_WHEEL_PITCH2_AMOUNT) && set(P.MOD_WHEEL_PITCH2_AMOUNT, xc(range(1f, 3f) / P.PITCH2_OCTAVES));
					} else {
						done = neutral(P.MOD_WHEEL_OSC2VOL_AMOUNT) && set(P.MOD_WHEEL_OSC2VOL_AMOUNT, xc(signed(.4f, .8f)));
					}
					break;
				case 5: // ring: only where ring is on already, the wheel deepens or thins it
					done = P.VAL[P.OSC2_AM] > 0 && !(exc1 && exc2) && neutral(P.MOD_WHEEL_RING_AMOUNT)
						&& set(P.MOD_WHEEL_RING_AMOUNT, xc(signed(.2f, .6f)));
					break;
				case 6: // grit and air
					done = archetype != Archetype.PAD && neutral(P.MOD_WHEEL_NOISE_AMOUNT) && set(P.MOD_WHEEL_NOISE_AMOUNT, xc(range(.04f, .15f)));
					break;
				default: // LFO 2 faster
					if (P.VAL[P.LFO2_AMOUNT_BASE] > 0) {
						done = neutral(P.MOD_WHEEL_LFO2RATE_AMOUNT) && set(P.MOD_WHEEL_LFO2RATE_AMOUNT, plusHz(range(1, 6)));
					} else {
						done = false;
					}
					break;
			}
			if (done) i++;
		}
		if (neutral(P.MOD_WHEEL_LFOAMT_AMOUNT) && routesNone()) {
			// nothing else fitted: the wheel brings in LFO 1, a vibrato if it was off
			if (!lfo1on) {
				P.setDirectly(P.MOD_RATE, lfoHz(range(4.5f, 6.5f)));
				P.setDirectly(P.MOD_LFO_TYPE, .1f);
				P.setDirectly(P.MOD_PITCH_AMOUNT, vib(range(.2f, .6f)));
			}
			P.setDirectly(P.MOD_WHEEL_LFOAMT_AMOUNT, range(.85f, 1));
		}
	}

	private static boolean routesNone() {
		for (int ix : new int[] { P.MOD_WHEEL_FILTER1_AMOUNT, P.MOD_WHEEL_LFORATE_AMOUNT, P.MOD_WHEEL_WAVE1_AMOUNT,
				P.MOD_WHEEL_PW1_AMOUNT, P.MOD_WHEEL_PITCH2_AMOUNT, P.MOD_WHEEL_OSC2VOL_AMOUNT, P.MOD_WHEEL_RING_AMOUNT,
				P.MOD_WHEEL_NOISE_AMOUNT, P.MOD_WHEEL_LFO2RATE_AMOUNT }) {
			if (!neutral(ix)) return false;
		}
		return true;
	}

	private static boolean neutral(int index) {
		return P.VAL[index] == .5f;
	}

	private static boolean set(int index, float value) {
		P.setDirectly(index, value);
		return true;
	}

	// ── Effects ────────────────────────────────────────────────────────────────

	// ── Routings beyond the old grid: Drift, Random, Gate, Velocity on the ────
	// newer targets, each engine's own controls, the FX from global sources.
	// Never a slot that would be idle or silent (another engine's control, an
	// LFO at Depth 0, a filter or an effect that is off), depths small and
	// mostly one-sided where a target can swamp the sound.

	/** at most this many new routings per patch */
	private static int routesLeft;

	private static void newRoutes(Archetype a, P.OscillatorMode osc1, P.OscillatorMode osc2) {
		final boolean wild = a == Archetype.WILD;
		final boolean played = a != Archetype.PAD && a != Archetype.DRONE;
		final boolean struck = a == Archetype.PLUCK || a == Archetype.KEYS;
		final boolean f1 = P.IS[P.FILTER1_ON], f2 = P.IS[P.FILTER2_ON];
		final boolean lfo2 = P.VAL[P.LFO2_AMOUNT_BASE] > 0;
		routesLeft = xEnable(wild ? .5f : .25f) ? 3 : 2;
		// analog life: each voice drifting a few cents, both oscillators or OSC 2 against OSC 1
		if (xEnable(played && a != Archetype.LEAD && a != Archetype.KEYS ? .15f : .35f)) {
			final float cents = xRange(2, wild ? 40 : 10);
			final boolean both = xEnable(.5f) || !osc1.sounds() || !osc2.sounds();
			route(ModMatrix.S_DRIFT, both ? ModMatrix.T_PITCH : ModMatrix.T_PITCH2, xSigned(cents / 4800f));
		}
		// each engine's own controls (once per engine)
		engineRoutes(1, osc1, a, lfo2);
		if (osc2 != osc1) engineRoutes(2, osc2, a, lfo2);
		// the voice
		if (played && f1 && P.VAL[P.FILTER1_ENV_DEPTH] > .55f && xEnable(.25f)) {
			route(ModMatrix.S_VEL, ModMatrix.T_ENV_AMOUNT1, xRange(.1f, .3f));
		}
		if (P.VAL[P.LPG_MODE] > 0 && f1 && xEnable(.3f)) {
			route(ModMatrix.S_GATE, ModMatrix.T_CUTOFF1, xRange(.02f, .08f));
		}
		if (struck && xEnable(.3f)) {
			// higher notes shorter, as a struck string's
			route(ModMatrix.S_KEY, ModMatrix.T_AMP_TIME, -xRange(.05f, .15f));
		}
		if ((a == Archetype.BASS || a == Archetype.LEAD || wild) && f1 && xEnable(.15f)) {
			route(ModMatrix.S_VEL, ModMatrix.T_DRIVE1, xRange(.1f, .3f));
		}
		if (played && f1 && xEnable(.15f)) {
			// ±100–430 Hz: the cutoff's additive part is in Hz, much on a dark patch
			route(ModMatrix.S_RANDOM, ModMatrix.T_CUTOFF1, xSigned(xRange(.005f, .02f)));
		}
		if (f1 && f2 && P.VAL[P.FILTER_PARALLEL] > 0 && lfo2 && xEnable(.25f)) {
			route(ModMatrix.S_LFO2, ModMatrix.T_FILTER_MIX, xSigned(xRange(.2f, .4f)));
		}
		if (wild && xEnable(.15f)) {
			route(ModMatrix.S_RANDOM, ModMatrix.T_SPREAD, xRange(.3f, .7f));
		}
		// the FX, from global sources
		if (P.VAL[P.DELAY_WET] > 0 && xEnable(.15f)) route(ModMatrix.S_WHEEL, ModMatrix.T_DELAY_MIX, xRange(.2f, .4f));
		if (P.VAL[P.REVERB_ONE_KNOB] > 0 && xEnable(.15f)) route(ModMatrix.S_WHEEL, ModMatrix.T_REVERB_AMOUNT, xRange(.2f, .4f));
		if (P.VAL[P.CHORUS_DEPTH] > 0 && lfo2 && xEnable(.15f)) route(ModMatrix.S_LFO2, ModMatrix.T_CHORUS_RATE, xSigned(xRange(.1f, .2f)));
		if (P.VAL[P.OVERDRIVE] > 0 && xEnable(.15f)) route(ModMatrix.S_PRESS, ModMatrix.T_OVERDRIVE, xRange(.2f, .4f));
	}

	/** One oscillator's engine controls: what moves it musically, now and then. */
	private static void engineRoutes(int osc, P.OscillatorMode m, Archetype a, boolean lfo2) {
		final int i = osc - 1;
		final boolean struck = a == Archetype.PLUCK || a == Archetype.KEYS || a == Archetype.BASS;
		switch (m) {
		case BLEP:
			if (P.VAL[i == 0 ? P.OSC_SUB_VOLUME : P.OSC2_SUB_VOLUME] > 0 && xEnable(.3f)) {
				// less sub up high
				route(ModMatrix.S_KEY, ModMatrix.oscTarget(osc, m, ModMatrix.K_VA_SUB), -xRange(.1f, .3f));
			} else if (xEnable(.2f)) {
				route(ModMatrix.S_DRIFT, ModMatrix.oscTarget(osc, m, ModMatrix.K_VA_SHAPE), xSigned(xRange(.05f, .15f)));
			}
			break;
		case WAVETABLE:
			if (xEnable(.2f)) route(ModMatrix.S_DRIFT, ModMatrix.oscTarget(osc, m, ModMatrix.K_TABLE_WAVE), xSigned(xRange(.05f, .2f)));
			break;
		case ADDITIVE:
			if (xEnable(.25f)) route(ModMatrix.S_WHEEL, ModMatrix.oscTarget(osc, m, ModMatrix.K_ADD_SHIMMER), xRange(.2f, .5f));
			break;
		case EXITER:
			// harder notes brighter: less loss
			if (xEnable(.3f)) route(ModMatrix.S_VEL, ModMatrix.oscTarget(osc, m, ModMatrix.K_EXC_DAMPING), -xRange(.1f, .3f));
			else if (xEnable(.25f)) route(ModMatrix.S_RANDOM, ModMatrix.oscTarget(osc, m, ModMatrix.K_EXC_EXCITE), xSigned(xRange(.05f, .2f)));
			break;
		case FM:
			// a detune that wanders: ±3–12 cents of the modulator
			if (xEnable(.3f)) route(ModMatrix.S_DRIFT, ModMatrix.oscTarget(osc, m, ModMatrix.K_FM_FINE), xSigned(xRange(.03f, .12f)));
			else if (struck && xEnable(.25f)) route(ModMatrix.S_VEL, ModMatrix.oscTarget(osc, m, ModMatrix.K_FM_AMOUNT), xRange(.1f, .3f));
			break;
		case GRANULAR:
			// every note somewhere else in the sample
			if (xEnable(.3f)) route(ModMatrix.S_RANDOM, ModMatrix.oscTarget(osc, m, ModMatrix.K_GRAN_POSITION), xSigned(xRange(.05f, .3f)));
			else if (xEnable(.2f)) route(lfo2 ? ModMatrix.S_LFO2 : ModMatrix.S_DRIFT, ModMatrix.oscTarget(osc, m, ModMatrix.K_GRAN_DENSITY),
					xSigned(xRange(.1f, .25f)));
			break;
		case WEST:
			if (xEnable(.3f)) route(lfo2 ? ModMatrix.S_LFO2 : ModMatrix.S_DRIFT, ModMatrix.oscTarget(osc, m, ModMatrix.K_WEST_SYMMETRY),
					xSigned(xRange(.1f, .3f)));
			else if (P.VAL[P.WEST1_AM + i] > 0 && xEnable(.2f)) route(ModMatrix.S_VEL, ModMatrix.oscTarget(osc, m, ModMatrix.K_WEST_AM), xRange(.2f, .5f));
			break;
		case MODAL:
			// harder notes brighter; a strike that lands somewhere else each note
			if (xEnable(.3f)) route(ModMatrix.S_VEL, ModMatrix.oscTarget(osc, m, ModMatrix.K_MODAL_BRIGHTNESS), xRange(.1f, .3f));
			else if (xEnable(.25f)) route(ModMatrix.S_RANDOM, ModMatrix.oscTarget(osc, m, ModMatrix.K_MODAL_POSITION), xSigned(xRange(.05f, .15f)));
			break;
		default:
			break;
		}
	}

	/** source → target at the effect {@code e} (VALXC, −1..1), in the first
	 * free slot; nothing when none is free or the patch has its share */
	private static void route(int source, int target, float e) {
		if (routesLeft <= 0) return;
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			if (ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_TARGET)]) != ModMatrix.T_NONE
					&& ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_SOURCE)]) != ModMatrix.S_NONE) continue;
			P.setDirectly(ModMatrix.param(s, ModMatrix.F_SOURCE), ModMatrix.value(source));
			P.setDirectly(ModMatrix.param(s, ModMatrix.F_TARGET), ModMatrix.value(target));
			P.setDirectly(ModMatrix.param(s, ModMatrix.F_DEPTH), xc(e));
			P.setDirectly(ModMatrix.param(s, ModMatrix.F_VIA), 0);
			P.setDirectly(ModMatrix.param(s, ModMatrix.F_INVERT), 0);
			routesLeft--;
			log.debug("Random routing: {} -> {} at {}", ModMatrix.SOURCE_NAMES[source], ModMatrix.targetName(target), e);
			return;
		}
	}

	// ── Four operators ─────────────────────────────────────────────────────────

	/** whether a slot moves this target */
	private static boolean routedTo(int target) {
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			if (ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_TARGET)]) == target
					&& ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_SOURCE)]) != ModMatrix.S_NONE
					&& !neutral(ModMatrix.param(s, ModMatrix.F_DEPTH))) return true;
		}
		return false;
	}

	/** Frost in place of the rolled reverb now and then, where the sound leaves
	 * room for a cloud half a second behind it: a middling Memory and tone,
	 * every other time with Shimmer. */
	private static void frost(final Archetype a) {
		if (P.VAL[P.REVERB_ONE_KNOB] <= 0) return;
		final float chance = switch (a) {
			case PAD, DRONE -> .25f;
			case PLUCK, KEYS -> .12f;
			case WILD -> .2f;
			default -> 0; // it blurs what a bass or a lead plays
		};
		if (FROST.nextFloat() >= chance) return;
		P.setDirectly(P.REVERB_TYPE, P.ReverbType.FROST.value());
		P.setDirectly(P.REVERB_SIZE, .3f + .5f * FROST.nextFloat()); // 0.6 to 5.6 s back
		P.setDirectly(P.REVERB_DAMP, .3f + .4f * FROST.nextFloat());
		if (FROST.nextFloat() < .5f) {
			// mostly octaves up, now and then the higher intervals, seldom down
			final float r = FROST.nextFloat();
			P.setDirectly(P.REVERB_SHIMMER, r < .2f ? .15f + .25f * FROST.nextFloat() : r < .8f ? .55f + .12f * FROST.nextFloat() : .7f + .3f * FROST.nextFloat());
		}
	}

	/** FM on OSC 2: now and then with OSC 1's signal in its modulator or its
	 * carrier, mostly where OSC 1 is FM too; struck sounds let it fall with
	 * the note; OSC 1 now and then only modulates (never where a slot turns
	 * OSC 1·2), its share of the level OSC 2's. */
	private static void fourOperators(Archetype a, P.OscillatorMode osc1, P.OscillatorMode osc2) {
		if (osc2 != P.OscillatorMode.FM || !osc1.sounds()) return;
		final boolean wild = a == Archetype.WILD;
		final boolean struck = a == Archetype.PLUCK || a == Archetype.KEYS || a == Archetype.BASS;
		if (OPERATORS.nextFloat() >= (wild ? .6f : osc1 == P.OscillatorMode.FM ? .45f : .25f)) return;
		final float side = OPERATORS.nextBoolean() ? 1 : -1;
		// share of the fader's half: 1–5 rad, WILD up to all 12
		final float deep = wild ? .3f + .7f * OPERATORS.nextFloat() : .3f + .35f * OPERATORS.nextFloat();
		float still = deep;
		if (struck && OPERATORS.nextFloat() < .7f) {
			// most of it from the Amp Env, if a slot is free
			routesLeft = 1;
			route(ModMatrix.S_AMP_ENV, ModMatrix.oscTarget(2, osc2, ModMatrix.K_FM_OSC1), side * .35f * deep);
			if (routesLeft == 0) still = .3f * deep;
			routesLeft = 0;
		}
		P.setDirectly(P.FM2_OSC1, .5f + .5f * side * still);
		// (not where the wheel or an LFO turns OSC 1·2: with one side Off that mostly does nothing)
		if (OPERATORS.nextFloat() < .4f && !routedTo(ModMatrix.T_MIX)) {
			final double both = Math.pow(P.VAL[P.OSC1_LEVEL], 8) + Math.pow(P.VAL[P.OSC2_LEVEL], 8); // power
			P.setDirectly(P.OSC1_LEVEL, 0);
			P.setDirectly(P.OSC2_LEVEL, (float) Math.min(1, Math.pow(both, 1 / 8.)));
		}
	}

	// ── The envelopes' Delay and One Shot ──────────────────────────────────────

	/** Filter 1's envelope (Filter 2's Env Amount is never rolled): now and
	 * then late, or one run however long the key is held. */
	private static void filterEnvelopeTurns(Archetype a) {
		if (!P.IS[P.FILTER1_ON]) return;
		final boolean wild = a == Archetype.WILD;
		final boolean slow = a == Archetype.PAD || a == Archetype.DRONE;
		final boolean late = tEnable(slow ? .25f : wild ? .2f : a == Archetype.LEAD ? .12f : .08f) && opensWithoutItsEnvelope();
		// a late sweep under played notes is mostly a one-shot: a short one would never hear it
		final boolean once = tEnable(late && !slow ? .6f : slow || wild ? .25f : .15f) && !P.IS[P.FILTER1_ENV_LOOP];
		if (late) P.setDirectly(P.FILTER1_ENV_DELAY, ms(lateness(a)));
		if (!once) return;
		P.setDirectly(P.FILTER1_ENV_ONESHOT, 1);
		if (P.VAL[P.FILTER1_ENV_S] > 0 && !slow && !wild) {
			// its release is heard under the held key now: long enough to be a fall, not a cut
			P.setDirectly(P.FILTER1_ENV_R, Math.max(P.VAL[P.FILTER1_ENV_R], ms(tLog(250, 1500))));
		}
	}

	/** Whether Filter 1 lets the note through while its envelope waits (WILD
	 * rolls low cutoffs that only the sweep opens, {@link #letThrough}). */
	private static boolean opensWithoutItsEnvelope() {
		final float v = P.VAL[P.FILTER1_FREQ], cutoff = 21600 * v * v * v * v;
		final int type = Math.round(P.VAL[P.FILTER1_TYPE] * 5);
		return cutoff >= (type == LP24 || type == LP12 ? 400 : type == BP ? 200 : 0);
	}

	/** A Delay in ms: long before a pad's sweep, else within a short note or two */
	private static float lateness(Archetype a) {
		switch (a) {
			case PAD:
			case DRONE: return tLog(300, 2500);
			case LEAD: return tLog(120, 600);
			case WILD: return tLog(60, 2500);
			default: return tLog(70, 350);
		}
	}

	/** Env 1 (used for this alone): a sweep of the synced oscillator, a vibrato
	 * that comes in late, a blip of the pitch, or one engine's timbre moving
	 * once or late. Nothing where no slot is free. */
	private static void env1Turns(Archetype a, P.OscillatorMode osc1, P.OscillatorMode osc2) {
		final boolean wild = a == Archetype.WILD;
		final boolean slow = a == Archetype.PAD || a == Archetype.DRONE;
		if (!tEnable(wild || slow || a == Archetype.LEAD ? .3f : .2f)) return;
		if (P.VAL[P.OSC2_SYNC] > 0 && osc1.sounds() && osc2.sounds() && tEnable(.6f)) {
			// 1–2.5 octaves up and back
			if (env1To(ModMatrix.T_PITCH2, tRange(1, 2.5f) / P.PITCH_OCTAVES)) {
				env1(0, slow ? tLog(300, 3000) : tLog(2, 60), tLog(300, 2000), tRange(.1f, .4f), tLog(300, slow ? 4000 : 1200), true);
			}
			return;
		}
		if ((slow || a == Archetype.LEAD || a == Archetype.KEYS) && vibrato() && tEnable(.7f)) {
			// LFO 1's Depth as rolled, from the envelope instead of its fader; it stays while the key is held
			if (env1To(ModMatrix.T_LFO1_DEPTH, P.VAL[P.MOD_AMOUNT_BASE])) {
				P.setDirectly(P.MOD_AMOUNT_BASE, 0);
				env1(tLog(200, slow ? 2000 : 800), tLog(200, 1500), 1000, 1, 600, false);
			}
			return;
		}
		if ((a == Archetype.BASS || a == Archetype.PLUCK || wild) && tEnable(.35f)) {
			// a knock at the start of the note, from above, now and then from below
			final float octaves = tRange(3, wild ? 30 : 14) / 12f;
			if (env1To(ModMatrix.T_PITCH, (tEnable(.2f) ? -octaves : octaves) / P.PITCH_OCTAVES)) {
				env1(0, 0, tLog(40, wild ? 600 : 180), 0, 0, true);
			}
			return;
		}
		final int osc = !osc1.sounds() ? 2 : !osc2.sounds() || tEnable(.5f) ? 1 : 2;
		final P.OscillatorMode m = osc == 1 ? osc1 : osc2;
		final boolean pw = m == P.OscillatorMode.BLEP || m == P.OscillatorMode.EXITER;
		// the control timbreValue reads
		final int target = GridSlots.target(osc == 1 ? (pw ? GridSlots.COL_PW1 : GridSlots.COL_WAVE1)
				: (pw ? GridSlots.COL_PW2 : GridSlots.COL_WAVE2), GridSlots.ROW_ENV1, osc1, osc2, P.VAL);
		// towards the control's farther end
		final float depth = tRange(.15f, wild ? .7f : .45f);
		if (target < 0 || !env1To(target, timbreValue(osc - 1, m) < .5f ? depth : -depth)) return;
		final boolean once = tEnable(.65f);
		final float wait = !once || tEnable(.5f) ? lateness(a) : 0;
		if (slow) env1(wait, tLog(400, 4000), tLog(500, 3000), tRange(.3f, .7f), tLog(1000, 6000), once);
		else env1(wait, tLog(2, 400), tLog(200, 1500), tRange(.15f, .6f), tLog(200, 1500), once);
	}

	/** LFO 1 as a vibrato: on, slower than a buzz, on the pitch, its Depth moved by nothing but the wheel */
	private static boolean vibrato() {
		if (!(P.VAL[P.MOD_AMOUNT_BASE] > 0) || P.VAL[P.MOD_RATE] > lfoHz(20)) return false;
		boolean pitch = false;
		for (int s = 0; s < ModMatrix.SLOTS; s++) {
			final int source = ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_SOURCE)]);
			final int target = ModMatrix.code(P.VAL[ModMatrix.param(s, ModMatrix.F_TARGET)]);
			if (source == ModMatrix.S_LFO1 && target == ModMatrix.T_PITCH) pitch = true;
			if (target == ModMatrix.T_LFO1_DEPTH && source != ModMatrix.S_NONE && source != ModMatrix.S_WHEEL) return false;
		}
		return pitch;
	}

	/** Env 1 → target at the effect {@code e}, beside the share of {@link #newRoutes}; false: no slot free */
	private static boolean env1To(int target, float e) {
		routesLeft = 1;
		route(ModMatrix.S_ENV1, target, e);
		return routesLeft == 0;
	}

	/** Env 1's settings: times in ms (0: none, or the shortest), Sustain as a share of the peak */
	private static void env1(float delay, float attack, float decay, float sustain, float release, boolean once) {
		P.setDirectly(P.MOD_ENV1_DELAY, delay > 0 ? ms(delay) : 0);
		P.setDirectly(P.MOD_ENV1_A, ms(attack));
		P.setDirectly(P.MOD_ENV1_D, ms(decay));
		P.setDirectly(P.MOD_ENV1_S, share(sustain));
		P.setDirectly(P.MOD_ENV1_R, ms(release));
		P.setDirectly(P.MOD_ENV1_ONESHOT, once ? 1 : 0);
	}

	private static boolean tEnable(float probability) {
		return TURNS.nextFloat() < probability;
	}

	private static float tRange(float min, float max) {
		return (max - min) * TURNS.nextFloat() + min;
	}

	private static float tLog(float min, float max) {
		return (float) (min * Math.pow(max / min, TURNS.nextFloat()));
	}

	private static boolean xEnable(float probability) {
		return EXTRA.nextFloat() < probability;
	}

	private static float xRange(float min, float max) {
		return (max - min) * EXTRA.nextFloat() + min;
	}

	private static float xSigned(float e) {
		return EXTRA.nextBoolean() ? e : -e;
	}

	private static void effects(Archetype a) {
		final boolean spacious = a == Archetype.PAD || a == Archetype.DRONE;
		final boolean struck = a == Archetype.PLUCK || a == Archetype.KEYS;
		final boolean wild = a == Archetype.WILD;
		if (enable(spacious ? .5f : .3f)) {
			P.setDirectly(P.CHORUS_DEPTH, PresetHandler.wetFrom9(spacious ? range(.2f, .8f) : fullRange())); // ranges picked on the old law
			if (enable(spacious ? .5f : .3f)) P.setDirectly(P.CHORUS_TYPE, P.ChorusType.ENSEMBLE.value());
			else if (enable(wild ? .4f : .15f)) {
				P.setDirectly(P.CHORUS_TYPE, P.ChorusType.FLANGER.value());
				P.setDirectly(P.CHORUS_FEEDBACK, range(.1f, .9f));
			}
			if (enable(.4f)) {
				P.setDirectly(P.CHORUS_RATE, range(.3f, .75f));
				P.setDirectly(P.CHORUS_MOD_DEPTH, range(.3f, .8f));
			}
		}
		final float reverbChance = spacious ? .8f : struck ? .55f : wild ? .4f : .25f;
		if (enable(reverbChance)) {
			final float amount = spacious ? range(.3f, .9f) : struck ? range(.15f, .6f) : wild ? range(.1f, 1) : range(.08f, .3f);
			P.setDirectly(P.REVERB_ONE_KNOB, PresetHandler.reverbAmountFrom8(amount)); // ranges picked on the old law
			// the room grows with the amount, as with the old one knob, give or take
			P.setDirectly(P.REVERB_SIZE, Math.max(0, Math.min(1, amount + range(-.2f, .2f))));
			P.setDirectly(P.REVERB_DAMP, Math.max(0, Math.min(1, 1 - .9f * amount + range(-.15f, .15f))));
			if (enable(spacious ? .4f : .15f)) P.setDirectly(P.REVERB_PREDELAY, range(.2f, .6f));
			// the Plate never gets shorter than ~1.4 s: more often on long, spacious sounds
			if (enable(spacious ? .5f : .3f)) P.setDirectly(P.REVERB_TYPE, 1f);
		}
		final float driveChance = wild ? .35f : (a == Archetype.BASS || a == Archetype.LEAD) ? .25f : .12f;
		if (enable(driveChance)) {
			P.setDirectly(P.OVERDRIVE, wild ? range(.2f, .9f) : range(.15f, .6f));
		}
		final float delayChance = spacious || a == Archetype.PLUCK ? .45f : wild ? .35f : .2f;
		if (enable(delayChance)) {
			// effects never swamp a playable lead or bass
			final boolean light = a == Archetype.LEAD || a == Archetype.BASS;
			P.setDirectly(P.DELAY_WET, PresetHandler.wetFrom9(light ? range(.1f, .25f) : range(.2f, .5f))); // ranges picked on the old law
			P.setDirectly(P.DELAY_FEEDBACK, light ? range(.15f, .35f) : wild ? range(.3f, .85f) : range(.25f, .6f));
			final float t = logRange(150, 900);
			P.setDirectly(P.DELAY_RATE, delayMs(t));
			if (enable()) {
				P.setDirectly(P.DELAY_TYPE, 1);
				P.setDirectly(P.DELAY_RATE_RIGHT, delayMs(enable() ? t * 1.5f : t * .75f));
			}
		}
	}

	// ── Units (patches/param-reference.md) ─────────────────────────────────────

	/** Envelope time: t = 16000·v⁴ ms. */
	private static float ms(float t) {
		return clamp((float) Math.pow(Math.max(2, t) / 16000.0, .25));
	}

	/** Envelope sustain level: S = v⁴. */
	private static float db(float level) {
		return clamp((float) Math.pow(Math.pow(10, level / 20.0), .25));
	}

	/** Filter env sustain as a share of the sweep: S = v⁴. */
	private static float share(float s) {
		return clamp((float) Math.pow(s, .25));
	}

	/** Filter cutoff: 21600·v⁴ Hz. */
	private static float hz(float f) {
		return clamp((float) Math.pow(Math.max(20, f) / 21600.0, .25));
	}

	/** Filter env amount / wheel → filter: ±Hz at full (VALXC · 21600). */
	private static float fenv(float f) {
		return xc(f / 21600f);
	}

	/** LFO rate: .03·(500/.03)^v Hz. */
	private static float lfoHz(float f) {
		return clamp((float) (Math.log(f / .03) / Math.log(500 / .03)));
	}

	/** LFO rate modulation: linear, +500 Hz at full depth. */
	/** Turing machine Rate fader for {@code f} steps per second. */
	private static float turingHz(float f) {
		return clamp((float) (Math.log(f / TuringMachine.LOW_RATE) / Math.log(TuringMachine.HI_RATE / TuringMachine.LOW_RATE)));
	}

	private static float plusHz(float f) {
		return xc(f / 500f);
	}

	/** Pitch depth for ± semitones. */
	private static float vib(float semitones) {
		return xc((float) (Math.pow(2, semitones / 12.0) - 1));
	}

	/** Delay time: 2000·(.001 + .999·v⁴) ms. */
	private static float delayMs(float t) {
		return clamp((float) Math.pow(Math.max(0, (t / 2000.0 - .001) / .999), .25));
	}

	/** A signed quartic matrix depth (VALXC). */
	private static float xc(float d) {
		return clamp(.5f + Math.copySign((float) Math.pow(Math.abs(d), .25), d) / 2);
	}

	/** LFO shape: mostly sine and triangle, sometimes ramps, square or S&H. */
	private static float lfoShape(boolean wild) {
		final int r = RANDOM.nextInt(100);
		if (r < (wild ? 30 : 60)) return enable() ? .1f : .3f;
		if (r < (wild ? 55 : 78)) return enable() ? .5f : .7f;
		if (r < (wild ? 70 : 86)) return .9f;
		return 1f; // S&H
	}

	private static float clamp(float v) {
		return Math.max(0, Math.min(1, v));
	}

	// ── Dice ───────────────────────────────────────────────────────────────────

	private static boolean enable(float probability) {
		return RANDOM.nextFloat() < probability;
	}

	private static boolean enable() {
		return RANDOM.nextBoolean();
	}

	private static float range(float min, float max) {
		return (max - min) * RANDOM.nextFloat() + min;
	}

	/** Even on a log scale, for Hz and ms. */
	private static float logRange(float min, float max) {
		return (float) (min * Math.pow(max / min, RANDOM.nextFloat()));
	}

	/** A magnitude in [min, max] with a random sign. */
	private static float signed(float min, float max) {
		return enable() ? range(min, max) : -range(min, max);
	}

	private static float fullRange() {
		return RANDOM.nextFloat();
	}

	private static String createFancyPatchName(Archetype archetype) {
		int adj1 = RANDOM.nextInt(adjectives.length);
		int adj2 = RANDOM.nextInt(adjectives.length);
		while (adj2 == adj1) {
			adj2 = RANDOM.nextInt(adjectives.length);
		}
		String[] nouns = archetypeNouns[archetype.ordinal()];
		// sentence case, like the factory patches' names: "Nasty odd blade"
		final String first = adjectives[adj1];
		return Character.toUpperCase(first.charAt(0)) + first.substring(1)
				+ " " + adjectives[adj2] + " " + nouns[RANDOM.nextInt(nouns.length)];
	}

	private static final String[] adjectives = new String[]{
		"new", "random", "ugly", "nasty", "crazy", "weird", "scary", "funny",
		"bizarre", "strange", "odd", "peculiar", "freaky"
	};

	private static final String[][] archetypeNouns = {
		{"pad", "cloud", "wash", "shimmer"},       // PAD
		{"pluck", "click", "pop", "ping"},         // PLUCK
		{"lead", "buzz", "blade", "tone"},         // LEAD
		{"bass", "thud", "growl", "sub"},          // BASS
		{"keys", "tines", "chime", "stab"},        // KEYS
		{"drone", "haze", "horizon", "void"},      // DRONE
		{"thing", "glitch", "mess", "creature"},   // WILD
	};
}
