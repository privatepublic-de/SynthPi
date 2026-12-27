package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import java.text.DecimalFormat;

import de.privatepublic.pi.synth.modules.AnalogSynthVoice;
import de.privatepublic.pi.synth.modules.fx.MultiModeFilter;
import de.privatepublic.pi.synth.modules.fx.Chorus;
import de.privatepublic.pi.synth.modules.fx.Freeverb;
import de.privatepublic.pi.synth.modules.fx.FrostReverb;
import de.privatepublic.pi.synth.modules.fx.PlateReverb;
import de.privatepublic.pi.synth.modules.mod.EnvADSR;
import de.privatepublic.pi.synth.modules.mod.LFO;
import de.privatepublic.pi.synth.modules.mod.TuringMachine;
import de.privatepublic.pi.synth.modules.osc.AdditiveOscillator;
import de.privatepublic.pi.synth.modules.osc.Contour;
import de.privatepublic.pi.synth.modules.osc.ExciterOscillator;
import de.privatepublic.pi.synth.modules.osc.FmOscillator;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.modules.osc.FmWaves;
import de.privatepublic.pi.synth.modules.osc.WaveTables;
import de.privatepublic.pi.synth.modules.osc.WestOscillator;
import de.privatepublic.pi.synth.modules.osc.ModalOscillator;
import de.privatepublic.pi.synth.sync.NoteValues;

public class FancyParam {

	private static final String[] NAME = new String[P.PARAM_STORE_SIZE];
	static {
		// amplifier
		NAME[P.VOLUME] = "Out Volume";
		NAME[P.OVERDRIVE] = "FX Drive";
		NAME[P.CHORUS_DEPTH] = "Chorus Amount";
		NAME[P.CHORUS_TYPE] = "Chorus Type";
		NAME[P.CHORUS_FEEDBACK] = "Chorus Feedback";
		NAME[P.CHORUS_RATE] = "Chorus Rate";
		NAME[P.CHORUS_MOD_DEPTH] = "Chorus Depth";
		NAME[P.REVERB_ONE_KNOB] = "Reverb Amount";
		NAME[P.REVERB_SIZE] = "Reverb Size";
		NAME[P.REVERB_DAMP] = "Reverb Damping";
		NAME[P.REVERB_WIDTH] = "Reverb Width";
		NAME[P.REVERB_PREDELAY] = "Reverb Pre-delay";
		NAME[P.REVERB_TYPE] = "Reverb Type";
		NAME[P.REVERB_SHIMMER] = "Reverb Shimmer";
		NAME[P.REVERB_FREEZE] = "Reverb Freeze";
		NAME[P.DELAY_WET] = "Delay Amount";
		NAME[P.DELAY_FEEDBACK] = "Delay Feedback";
		NAME[P.DELAY_RATE] = "Delay Time";
		NAME[P.DELAY_RATE_RIGHT] = "Delay Time R";
		NAME[P.SPREAD] = "Spread";
		NAME[P.BASS_BOOSTER_LEVEL] = "Bass";
		NAME[P.AMP_ENV_A] = "Amp Env Attack";
		NAME[P.AMP_ENV_D] = "Amp Env Decay";
		NAME[P.AMP_ENV_S] = "Amp Env Sustain";
		NAME[P.AMP_ENV_R] = "Amp Env Release";
		NAME[P.AMP_ENV_VELOCITY_SENS] = "Amp Env Velocity";
		NAME[P.AMP_ENV_LOOP] = "Amp Env Loop";
		
		// oscillators
		NAME[P.OSC1_LEVEL] = "Level 1";
		NAME[P.OSC2_LEVEL] = "Level 2";
		NAME[P.OSC1_PULSE_WIDTH] = "OSC 1 Shape";
		NAME[P.OSC2_PULSE_WIDTH] = "OSC 2 Shape";
		NAME[P.MOD_WHEEL] = "Wheel";
		NAME[P.DELAY_TYPE] = "Delay Type";
		NAME[P.OSC2_KEYTRACKING] = "OSC 2 Key Follow";
		NAME[P.OSC_NOISE_LEVEL] = "Noise";
		NAME[P.OSC1_WAVE] = "OSC 1 Wave";
		NAME[P.OSC1_WAVE_SET] = "OSC 1 Wave Set";
		NAME[P.OSC2_WAVE] = "OSC 2 Wave";
		NAME[P.OSC2_WAVE_SET] = "OSC 2 Wave Set";
		NAME[P.OSC1_TUNING] = "OSC 1 Semi";
		NAME[P.OSC1_TUNING_FINE] = "OSC 1 Fine";
		NAME[P.OSC2_TUNING] = "OSC 2 Semi";
		NAME[P.OSC2_TUNING_FINE] = "OSC 2 Fine";
		NAME[P.OSC2_SYNC] = "Sync 2";
		NAME[P.OSC2_AM] = "Ringmod";
		NAME[P.OSC_GLIDE_RATE] = "Glide";
		NAME[P.OSC_SUB_VOLUME] = "OSC 1 Sub Level";
		NAME[P.OSC_SUB_DIVIDE] = "OSC 1 Sub Divide";
		NAME[P.OSC_SUB_WAVE] = "OSC 1 Sub Wave";
		NAME[P.OSC2_SUB_VOLUME] = "OSC 2 Sub Level";
		NAME[P.OSC2_SUB_DIVIDE] = "OSC 2 Sub Divide";
		NAME[P.OSC2_SUB_WAVE] = "OSC 2 Sub Wave";
		NAME[P.OSC_MONO] = "Mono";
		NAME[P.UNISON] = "Unison";
		NAME[P.UNISON_DETUNE] = "Unison Detune";
		NAME[P.OSC_MODE] = "OSC 1 Engine";
		NAME[P.OSC2_MODE] = "OSC 2 Engine";
		NAME[P.EXC1_DAMPING] = "OSC 1 Damping";
		NAME[P.ADD1_FORMANT] = "OSC 1 Formant";
		NAME[P.ADD2_FORMANT] = "OSC 2 Formant";
		NAME[P.ADD1_FOCUS] = "OSC 1 Focus";
		NAME[P.ADD2_FOCUS] = "OSC 2 Focus";
		NAME[P.ADD1_STRETCH] = "OSC 1 Stretch";
		NAME[P.ADD2_STRETCH] = "OSC 2 Stretch";
		NAME[P.ADD1_COMB] = "OSC 1 Comb";
		NAME[P.ADD2_COMB] = "OSC 2 Comb";
		NAME[P.ADD1_CONTOUR] = "OSC 1 Contour";
		NAME[P.ADD2_CONTOUR] = "OSC 2 Contour";
		NAME[P.ADD1_SHIMMER] = "OSC 1 Shimmer";
		NAME[P.ADD2_SHIMMER] = "OSC 2 Shimmer";
		NAME[P.EXC2_EXCITE] = "OSC 2 Excite";
		NAME[P.EXC2_DAMPING] = "OSC 2 Damping";
		NAME[P.EXC1_DECAY] = "OSC 1 Decay";
		NAME[P.EXC2_DECAY] = "OSC 2 Decay";
		NAME[P.EXC1_POSITION] = "OSC 1 Position";
		NAME[P.EXC2_POSITION] = "OSC 2 Position";
		NAME[P.FM1_RATIO] = "OSC 1 FM Ratio";
		NAME[P.FM2_RATIO] = "OSC 2 FM Ratio";
		NAME[P.FM1_FINE] = "OSC 1 FM Fine";
		NAME[P.FM2_FINE] = "OSC 2 FM Fine";
		NAME[P.FM1_AMOUNT] = "OSC 1 FM Amount";
		NAME[P.FM2_AMOUNT] = "OSC 2 FM Amount";
		NAME[P.FM1_FEEDBACK] = "OSC 1 FM Feedback";
		NAME[P.FM2_FEEDBACK] = "OSC 2 FM Feedback";
		NAME[P.FM1_MODWAVE] = "OSC 1 FM Mod Wave";
		NAME[P.FM2_MODWAVE] = "OSC 2 FM Mod Wave";
		NAME[P.FM1_CARWAVE] = "OSC 1 FM Car Wave";
		NAME[P.FM2_CARWAVE] = "OSC 2 FM Car Wave";
		NAME[P.FM1_CONTOUR] = "OSC 1 FM Contour";
		NAME[P.FM2_CONTOUR] = "OSC 2 FM Contour";
		NAME[P.FM1_KEY] = "OSC 1 FM Key Scale";
		NAME[P.FM2_KEY] = "OSC 2 FM Key Scale";
		NAME[P.FM2_OSC1] = "OSC 2 FM OSC 1 In";
		NAME[P.GRAN2_SOURCE] = "OSC 2 Granular from OSC 1";
		NAME[P.GRAN2_FEEDBACK] = "OSC 2 Granular Feedback";
		NAME[P.GRAN2_REVERSE] = "OSC 2 Granular Reverse";
		for (int o = 0; o < 2; o++) {
			final String w = "OSC " + (o + 1) + " West ";
			NAME[P.WEST1_RATIO + o] = w + "Ratio";
			NAME[P.WEST1_INDEX + o] = w + "Index";
			NAME[P.WEST1_MODWAVE + o] = w + "Mod Wave";
			NAME[P.WEST1_TIMBRE + o] = w + "Timbre";
			NAME[P.WEST1_SYM + o] = w + "Symmetry";
			NAME[P.WEST1_AM + o] = w + "AM";
			NAME[P.WEST1_CONTOUR + o] = w + "Contour";
		}
		NAME[P.WEST2_MODSRC] = "OSC 2 West Mod by OSC 1";
		for (int o = 0; o < 2; o++) {
			final String m = "OSC " + (o + 1) + " Modal ";
			NAME[P.MODAL1_GEOMETRY + o] = m + "Geometry";
			NAME[P.MODAL1_BRIGHTNESS + o] = m + "Brightness";
			NAME[P.MODAL1_DAMPING + o] = m + "Damping";
			NAME[P.MODAL1_POSITION + o] = m + "Position";
			NAME[P.MODAL1_EXCITER + o] = m + "Exciter";
			NAME[P.MODAL1_TIMBRE + o] = m + "Timbre";
			NAME[P.MODAL1_CONTOUR + o] = m + "Contour";
			NAME[P.MODAL1_META + o] = m + "Exciter Control";
		}
		NAME[P.LPG_MODE] = "Amp Mode";
		NAME[P.LPG_RESPONSE] = "LPG Response";
		NAME[P.LPG_COLOR] = "LPG Color";
		NAME[P.AMP_ENV_STRIKE] = "Amp Env Strike";
		for (int o = 0; o < 2; o++) {
			final String g = "OSC " + (o + 1) + " Granular ";
			NAME[P.GRAN1_POSITION + o] = g + "Position";
			NAME[P.GRAN1_WIDTH + o] = g + "Width";
			NAME[P.GRAN1_WINDOW + o] = g + "Window";
			NAME[P.GRAN1_DENSITY + o] = g + "Density";
			NAME[P.GRAN1_MOVEMENT + o] = g + "Movement";
			NAME[P.GRAN1_SPRAY + o] = g + "Spray";
			NAME[P.GRAN1_ROOT + o] = g + "Root";
			NAME[P.GRAN1_KEY + o] = g + "Key Follow";
			NAME[P.GRAN1_ONCE + o] = g + "Once";
			NAME[P.GRAN1_EVEN + o] = g + "Even";
		}
		
		// modulation
		NAME[P.MOD_RATE] = "LFO 1 Rate";
		NAME[P.MOD_AMOUNT_BASE] = "LFO 1 Depth";
		NAME[P.MOD_LFO_TYPE] = "LFO 1 Shape";
		NAME[P.MOD_LFO_RESET] = "LFO 1 Retrig";
		NAME[P.LFO2_RATE] = "LFO 2 Rate";
		NAME[P.LFO2_AMOUNT_BASE] = "LFO 2 Depth";
		NAME[P.LFO2_TYPE] = "LFO 2 Shape";
		NAME[P.LFO2_RESET] = "LFO 2 Retrig";
		NAME[P.LFO1_SYNC] = "LFO 1 Sync";
		NAME[P.LFO2_SYNC] = "LFO 2 Sync";
		NAME[P.TURING_LENGTH] = "Turing Length";
		NAME[P.TURING_CHANCE] = "Turing Chance";
		NAME[P.TURING_JITTER] = "Turing Jitter";
		NAME[P.TURING_RATE] = "Turing Rate";
		NAME[P.TURING_SYNC] = "Turing Sync";
		NAME[P.TURING_KEY] = "Turing Per Note";
		NAME[P.TURING_LAG] = "Turing Lag";
		NAME[P.MOD_ENV1_SYNC] = "Env 1 Sync";
		NAME[P.MOD_ENV1_DELAY] = "Env 1 Delay";
		NAME[P.MOD_ENV1_ONESHOT] = "Env 1 One Shot";
		NAME[P.MOD_ENV2_SYNC] = "Env 2 Sync";
		NAME[P.MOD_ENV2_DELAY] = "Env 2 Delay";
		NAME[P.MOD_ENV2_ONESHOT] = "Env 2 One Shot";
		NAME[P.FILTER1_ENV_SYNC] = "Filter 1 Env Sync";
		NAME[P.FILTER1_ENV_DELAY] = "Filter 1 Env Delay";
		NAME[P.FILTER1_ENV_ONESHOT] = "Filter 1 Env One Shot";
		NAME[P.FILTER2_ENV_SYNC] = "Filter 2 Env Sync";
		NAME[P.FILTER2_ENV_DELAY] = "Filter 2 Env Delay";
		NAME[P.FILTER2_ENV_ONESHOT] = "Filter 2 Env One Shot";
		NAME[P.AMP_ENV_SYNC] = "Amp Env Sync";
		NAME[P.DELAY_SYNC] = "Delay Sync";
		NAME[P.MOD_ENV1_A] = "Env 1 Attack";
		NAME[P.MOD_ENV1_D] = "Env 1 Decay";
		NAME[P.MOD_ENV1_S] = "Env 1 Sustain";
		NAME[P.MOD_ENV1_R] = "Env 1 Release";
		NAME[P.MOD_ENV1_LOOP] = "Env 1 Loop";
		NAME[P.MOD_ENV1_VEL_SENS] = "Env 1 Velocity";
		NAME[P.MOD_ENV2_A] = "Env 2 Attack";
		NAME[P.MOD_ENV2_D] = "Env 2 Decay";
		NAME[P.MOD_ENV2_S] = "Env 2 Sustain";
		NAME[P.MOD_ENV2_R] = "Env 2 Release";
		NAME[P.MOD_ENV2_LOOP] = "Env 2 Loop";
		NAME[P.MOD_ENV2_VEL_SENS] = "Env 2 Velocity";
		
		// filters
		NAME[P.FILTER1_TYPE] = "Filter 1 Type";
		NAME[P.FILTER1_FREQ] = "Filter 1 Cutoff";
		NAME[P.FILTER1_RESONANCE] = "Filter 1 Reso";
		NAME[P.FILTER1_ON] = "Filter 1 On";
		NAME[P.FILTER1_TRACK_KEYBOARD] = "Filter 1 Key Follow";
		NAME[P.FILTER1_ENV_A] = "Filter 1 Env Attack";
		NAME[P.FILTER1_ENV_D] = "Filter 1 Env Decay";
		NAME[P.FILTER1_ENV_S] = "Filter 1 Env Sustain";
		NAME[P.FILTER1_ENV_R] = "Filter 1 Env Release";
		NAME[P.FILTER1_ENV_DEPTH] = "Filter 1 Env Amount";
		NAME[P.FILTER1_ENV_VELOCITY_SENS] = "Filter 1 Env Velocity";
		NAME[P.FILTER1_ENV_LOOP] = "Filter 1 Env Loop";
		
		NAME[P.FILTER2_TYPE] = "Filter 2 Type";
		NAME[P.FILTER2_FREQ] = "Filter 2 Cutoff";
		NAME[P.FILTER2_RESONANCE] = "Filter 2 Reso";
		NAME[P.FILTER2_ON] = "Filter 2 On";
		NAME[P.FILTER2_TRACK_KEYBOARD] = "Filter 2 Key Follow";
		NAME[P.FILTER2_ENV_A] = "Filter 2 Env Attack";
		NAME[P.FILTER2_ENV_D] = "Filter 2 Env Decay";
		NAME[P.FILTER2_ENV_S] = "Filter 2 Env Sustain";
		NAME[P.FILTER2_ENV_R] = "Filter 2 Env Release";
		NAME[P.FILTER2_ENV_DEPTH] = "Filter 2 Env Amount";
		NAME[P.FILTER2_ENV_VELOCITY_SENS] = "Filter 2 Env Velocity";
		NAME[P.FILTER2_ENV_LOOP] = "Filter 2 Env Loop";
		
		NAME[P.FILTER_PARALLEL] = "Filter Routing";
		NAME[P.FILTER_PARALLEL_MIX] = "Filter 1·2";
		NAME[P.FILTER1_OVERLOAD] = "Filter 1 Drive";
		NAME[P.FILTER2_OVERLOAD] = "Filter 2 Drive";
	}
	
	static {
		final String[] fields = { "Source", "Target", "Depth", "Via", "Invert" };
		for (int sl = 0; sl < ModMatrix.SLOTS; sl++) {
			for (int f = 0; f < ModMatrix.FIELDS; f++) {
				NAME[ModMatrix.param(sl, f)] = "Slot " + (sl + 1) + " " + fields[f];
			}
		}
	}

	public static String nameOf(int paramindex) {
		if (paramindex<0 || paramindex>NAME.length-1) {
			return "unknown";
		}
		String result = NAME[paramindex];
		if (result==null) {
			return P.OSC_PATH[paramindex];
		}
		return result;
	}
	
	
	public static final DecimalFormat FORMAT_FLOAT = new DecimalFormat("0.0");
	public static final DecimalFormat FORMAT_FLOAT2 = new DecimalFormat("0.00");
	public static final DecimalFormat FORMAT_INT = new DecimalFormat("0");
	
	private static final EnvADSR.EnvelopeParamConfig[] ENV_CONFS = {
		P.ENV_CONF_AMP, P.ENV_CONF_FILTER1, P.ENV_CONF_FILTER2, P.ENV_CONF_MOD_ENV, P.ENV_CONF_MOD_ENV2 };

	/** The note value of an envelope's Attack or Decay fader while its loop is
	 * synced (the loop lasts both together); else null. */
	private static String syncedLoopText(final int paramindex, final float value) {
		for (final EnvADSR.EnvelopeParamConfig c : ENV_CONFS) {
			if (c.indexD == paramindex && c.loopSynced()) return NoteValues.LABEL[NoteValues.loopIndex(value)];
			if (c.indexA == paramindex && c.loopSynced()) {
				final int step = NoteValues.riseIndex(value);
				return step < 0 ? timeText((long) EnvADSR.MIN_TIME_MILLIS) : NoteValues.LABEL[step];
			}
		}
		return null;
	}

	/** Faders whose value text depends on {@code paramindex} (a sync or loop
	 * switch): their labels are sent again when it changes. */
	public static int[] labelPeers(final int paramindex) {
		if (P.isSlotParam(paramindex) && (paramindex - P.SLOT_FIRST) % ModMatrix.FIELDS == ModMatrix.F_TARGET) {
			// a slot's depth reads in semitones on a pitch target, in per cent elsewhere
			return new int[] { paramindex - ModMatrix.F_TARGET + ModMatrix.F_DEPTH };
		}
		switch (paramindex) {
		case P.LFO1_SYNC: return new int[] { P.MOD_RATE };
		case P.MODAL1_EXCITER: return new int[] { P.MODAL1_META };
		case P.MODAL2_EXCITER: return new int[] { P.MODAL2_META };
		case P.LFO2_SYNC: return new int[] { P.LFO2_RATE };
		case P.TURING_SYNC: return new int[] { P.TURING_RATE };
		case P.DELAY_SYNC: return new int[] { P.DELAY_RATE, P.DELAY_RATE_RIGHT };
		case P.CHORUS_TYPE: return new int[] { P.CHORUS_RATE, P.CHORUS_MOD_DEPTH };
		case P.GRAN2_SOURCE: return new int[] { P.GRAN2_POSITION, P.GRAN2_MOVEMENT };
		case P.REVERB_TYPE: return new int[] { P.REVERB_SIZE };
		default:
			for (final EnvADSR.EnvelopeParamConfig c : ENV_CONFS) {
				if (c.indexSync == paramindex || c.indexLoop == paramindex) return new int[] { c.indexA, c.indexD };
			}
			return NO_PEERS;
		}
	}
	private static final int[] NO_PEERS = {};

	/** an envelope's or the delay's time: "85 ms", "460 ms", "1.25 s", "12.5 s" */
	private static String timeText(final long millis) {
		return millis < 10 ? millis + " ms" : ms(millis);
	}

	/** the filter types, as layout.js names them */
	private static final String[] FILTER_TYPES = { "LP24", "LP12", "BP", "HP", "Notch", "Allpass" };

	/** the subs' dividers, as layout.js names them */
	private static final String[] SUB_DIVIDERS = { "\u22121 Oct", "\u00f73", "\u22122 Oct", "\u00f75" };

	/** a phase deviation: one decimal below 10 */
	/** an FM index (peak phase deviation in radians), written bare as FM
	 * synths do; one decimal below 10 (the UI keeps a server label's decimals) */
	private static String index(final float r) {
		return r < 9.95f ? FORMAT_FLOAT.format(r) : FORMAT_INT.format(Math.round(r));
	}

	/** the minus of every signed value, as wide as the plus */
	private static final String MINUS = "\u2212";

	/** a whole number with its sign, none on 0 */
	private static String signed(final int k) {
		return k == 0 ? "0" : (k > 0 ? "+" : MINUS) + Math.abs(k);
	}

	/** a signed per cent of full depth, as the UI's matrix.js signed():
	 * one decimal below 10, no sign on 0 */
	private static String signedPercent(final float p) {
		final float a = Math.abs(p);
		final String t = a < 9.95f ? FORMAT_FLOAT.format(a) : FORMAT_INT.format(Math.round(a));
		if (a < 0.05f) return "0";
		return (p > 0 ? "+" : MINUS) + t;
	}

	/** a quartic depth (VALXC) in per cent of full depth */
	private static String quarticPercent(final float value) {
		final float c = (value - .5f) * 2;
		return signedPercent(Math.signum(c) * c * c * c * c * 100);
	}

	/** a level in dB below its fader's top, its gain the fader's value to the
	 * {@code power}: one decimal below 10, "Off" at 0 */
	private static String belowTop(final float value, final int power) {
		if (value <= 0) return "Off";
		final double db = -20 * power * Math.log10(value);
		return db < .05 ? "0 dB" : MINUS + (db < 9.95 ? FORMAT_FLOAT.format(db) : FORMAT_INT.format(Math.round(db))) + " dB";
	}

	/** a time, everywhere the same: one decimal below 10 ms, seconds from 1 s
	 * (two decimals, one from 10 s) */
	private static String ms(final float t) {
		if (t >= 9995f) return FORMAT_FLOAT.format(t / 1000) + " s";
		if (t >= 999.5f) return FORMAT_FLOAT2.format(t / 1000) + " s";
		return (t < 9.95f ? FORMAT_FLOAT.format(t) : FORMAT_INT.format(Math.round(t))) + " ms";
	}

	/** a pitch depth (the exponential pitch targets): semitones at source 1, cents below one */
	private static String pitchDepth(final float value) {
		final float pc = (value-.5f)*2;
		final float st = Math.signum(pc)*pc*pc*pc*pc*P.PITCH_OCTAVES*12;
		if (Math.abs(st) < 0.995f) {
			final int ct = Math.round(st * 100);
			return ct == 0 ? "0" : (ct > 0 ? "+" : MINUS) + Math.abs(ct) + " ¢";
		}
		return signedPercent(st) + " st";
	}

	/** A modulation slot's field (ModMatrix): source and via names, the target's, the depth as it moves the target. */
	private static String slotValue(final int paramindex, final float value) {
		final int slot = (paramindex - P.SLOT_FIRST) / ModMatrix.FIELDS;
		final int code = ModMatrix.code(value);
		switch ((paramindex - P.SLOT_FIRST) % ModMatrix.FIELDS) {
		case ModMatrix.F_SOURCE:
		case ModMatrix.F_VIA:
			return code < ModMatrix.SOURCES ? ModMatrix.SOURCE_NAMES[code] : "Source " + code;
		case ModMatrix.F_TARGET:
			return ModMatrix.targetName(code);
		case ModMatrix.F_DEPTH:
			return ModMatrix.isPitch(ModMatrix.code(P.TARGET_VAL[ModMatrix.param(slot, ModMatrix.F_TARGET)]))
					? pitchDepth(value) : quarticPercent(value);
		default:
			return value >= .5f ? "On" : "Off";
		}
	}

	public static String valueOf(int paramindex) {
		return valueOf(paramindex, P.TARGET_VAL[paramindex]);
	}

	/** Every text a fader can show, for the fine scale's ticks (fader.js
	 * fineScale): {"from": [value, ...], "text": [...]}, each text from its
	 * value up to the next one's. As the switches (Sync, a Type) are set now. */
	public static String textsJson(final int paramindex) {
		final int n = 2048;
		final org.json.JSONArray from = new org.json.JSONArray();
		final org.json.JSONArray text = new org.json.JSONArray();
		String last = null;
		for (int i = 0; i <= n; i++) {
			final float v = i / (float) n;
			final String t = valueOf(paramindex, v);
			if (t.equals(last)) continue;
			// where between the two samples it changes
			float lo = i == 0 ? v : v - 1f / n, hi = v;
			for (int k = 0; k < 8 && lo < hi; k++) {
				final float mid = (lo + hi) / 2;
				if (valueOf(paramindex, mid).equals(last)) lo = mid; else hi = mid;
			}
			from.put(Math.round(hi * 1e6) / 1e6);
			text.put(last = t);
		}
		return new org.json.JSONObject().put("from", from).put("text", text).toString();
	}

	/** the text for a value the parameter may not have now (synchronized: the
	 * formats aren't thread-safe, and MIDI and web threads both come here) */
	public static synchronized String valueOf(final int paramindex, final float value) {
		if (P.isSlotParam(paramindex)) {
			return slotValue(paramindex, value);
		}
		float calculatedVal;
		String result;
		switch (paramindex) {
		case P.OSC1_TUNING:
		case P.OSC2_TUNING:
			result = signed(Math.round((value-.5f)*2*24))+" st";
			break;
		case P.MOD_RATE:
		case P.LFO2_RATE:
			if (P.IS[paramindex == P.MOD_RATE ? P.LFO1_SYNC : P.LFO2_SYNC]) {
				result = NoteValues.LABEL[NoteValues.lfoIndex(value)];
				break;
			}
			calculatedVal = LFO.LOW_FREQ * (float)Math.pow(LFO.HI_FREQ / LFO.LOW_FREQ, value);
			if (calculatedVal < 10) {
				result = FORMAT_FLOAT2.format(calculatedVal) + " Hz";
			}
			else {
				result = (calculatedVal < 99.95f ? FORMAT_FLOAT : FORMAT_INT).format(calculatedVal) + " Hz";
			}
			break;
		case P.TURING_RATE:
			if (P.IS[P.TURING_SYNC]) {
				result = NoteValues.LABEL[NoteValues.lfoIndex(value)];
				break;
			}
			calculatedVal = TuringMachine.rateHz(value);
			result = (calculatedVal < 10 ? FORMAT_FLOAT2 : FORMAT_FLOAT).format(calculatedVal) + " Hz";
			break;
		case P.TURING_LENGTH:
			result = TuringMachine.lengthOf(value) + " steps";
			break;
		case P.OSC_GLIDE_RATE: {
			// the slide's length whatever the interval (OscillatorBase.trigger: VALX seconds)
			final float t = value * value * value * value * 1000;
			result = t < .05f ? "Off" : ms(t);
			break;
		}
		case P.UNISON: {
			// what plays: no more than Settings' Polyphony
			final int voices = Math.min(P.unisonVoices(value), P.POLYPHONY);
			result = voices > 1 ? String.valueOf(voices) : "Off";
			break;
		}
		case P.UNISON_DETUNE: {
			final float cents = P.unisonCents(value);
			result = "±" + (cents < 9.95f ? FORMAT_FLOAT : FORMAT_INT).format(cents) + " ¢";
			break;
		}
		case P.TURING_LAG: {
			final float ms = TuringMachine.lagMs(value);
			result = ms <= 0 ? "Off" : ms < 9.95f ? Math.round(ms) + " ms" : ms(ms);
			break;
		}
		case P.OSC_SUB_WAVE:
		case P.OSC2_SUB_WAVE:
			// as BlepOscillator.generateSubSample picks it (the fader's cap draws it)
			result = value < .25f ? "Tri" : value < .75f ? "Saw" : "Square";
			break;
		case P.OSC_SUB_DIVIDE:
		case P.OSC2_SUB_DIVIDE:
			result = SUB_DIVIDERS[Math.max(0, Math.min(3, Math.round(value * 3)))];
			break;
		case P.MOD_LFO_TYPE:
		case P.LFO2_TYPE:
			result = LFO.WAVE_NAMES[(int)(value*LFO.WAVE_COUNT_CALC)];
			break;
		case P.FILTER1_FREQ:
		case P.FILTER2_FREQ:
			// as the filter: MAX·v⁴, at least MIN (the same for every filter type)
			calculatedVal = Math.max(MultiModeFilter.MIN_STABLE_FREQUENCY, MultiModeFilter.MAX_STABLE_FREQUENCY*(value*value*value*value));
			// in k from 1000 on, as the pad's axis: "21600 Hz" is wider than a cap
			if (calculatedVal >= 1000) {
				result = (calculatedVal < 10000 ? FORMAT_FLOAT2 : FORMAT_FLOAT).format(calculatedVal / 1000) + "k";
			}
			else if (calculatedVal>=100) {
				result = Math.round(calculatedVal)+" Hz";
			}
			else {
				result = FORMAT_FLOAT.format(calculatedVal)+" Hz";
			}
			break;
		case P.OSC1_WAVE_SET:
		case P.OSC2_WAVE_SET:
			result = WaveTables.WAVE_SET_NAMES[WaveTables.setIndex(value)];
			break;
		case P.AMP_ENV_A:
		case P.AMP_ENV_D:
		case P.AMP_ENV_R:
		case P.FILTER1_ENV_A:
		case P.FILTER1_ENV_D:
		case P.FILTER1_ENV_R:
		case P.FILTER2_ENV_A:
		case P.FILTER2_ENV_D:
		case P.FILTER2_ENV_R:
		case P.MOD_ENV1_A:
		case P.MOD_ENV1_D:
		case P.MOD_ENV1_R:
		case P.MOD_ENV2_A:
		case P.MOD_ENV2_D:
		case P.MOD_ENV2_R:
			final String loopText = syncedLoopText(paramindex, value);
			if (loopText != null) {
				result = loopText;
				break;
			}
			result = timeText(Math.round(EnvADSR.MIN_TIME_MILLIS+(EnvADSR.MAX_TIME_MILLIS-EnvADSR.MIN_TIME_MILLIS)*(value*value*value*value)));
			break;
		case P.FILTER1_ENV_DELAY:
		case P.FILTER2_ENV_DELAY:
		case P.MOD_ENV1_DELAY:
		case P.MOD_ENV2_DELAY: {
			final long wait = Math.round(EnvADSR.MAX_TIME_MILLIS * (value*value*value*value));
			result = wait > 0 ? timeText(wait) : "Off";
			break;
		}
		case P.ADD1_FORMANT:
		case P.ADD2_FORMANT:
			// the partial number the peak sits on, like the pad's bars
			result = FORMAT_FLOAT.format(1 + value * (AdditiveOscillator.FORMANT_TOP - 1));
			break;
		case P.ADD1_FOCUS:
		case P.ADD2_FOCUS:
			result = value > 0 ? String.valueOf(Math.round(value * 100)) : "Off"; // an amount: bare, no %
			break;
		case P.ADD1_CONTOUR:
		case P.ADD2_CONTOUR: {
			// decay: the time for a partial an octave above the fundamental to halve
			final float r = AdditiveOscillator.contourDecayRate(value);
			result = Contour.label(value, r > 0 ? 1 / r : 0);
			break;
		}
		case P.EXC1_DECAY:
		case P.EXC2_DECAY: {
			final float t = ExciterOscillator.decaySeconds(value);
			if (Float.isInfinite(t)) result = "∞";
			else result = ms(t * 1000);
			break;
		}
		case P.EXC1_POSITION:
		case P.EXC2_POSITION:
			// share of the string length from its end; ½ = the middle
			result = value > 0 ? FORMAT_INT.format(ExciterOscillator.positionFraction(value) * 100) : "Off";
			break;
		case P.OSC2_SYNC:
		case P.FILTER1_ENV_VELOCITY_SENS:
		case P.FILTER2_ENV_VELOCITY_SENS:
		case P.FILTER1_ON:
		case P.FILTER2_ON:
		case P.MOD_ENV1_LOOP:
		case P.FILTER1_ENV_LOOP:
		case P.FILTER2_ENV_LOOP:
		case P.AMP_ENV_LOOP:
		case P.AMP_ENV_VELOCITY_SENS:
		case P.OSC_MONO:
		case P.MOD_LFO_RESET:
		case P.LFO1_SYNC:
		case P.LFO2_SYNC:
		case P.MOD_ENV1_SYNC:
		case P.MOD_ENV2_SYNC:
		case P.FILTER1_ENV_SYNC:
		case P.FILTER2_ENV_SYNC:
		case P.AMP_ENV_SYNC:
		case P.FILTER1_ENV_ONESHOT:
		case P.FILTER2_ENV_ONESHOT:
		case P.MOD_ENV1_ONESHOT:
		case P.MOD_ENV2_ONESHOT:
		case P.DELAY_SYNC:
		case P.TURING_SYNC:
		case P.TURING_KEY:
		case P.REVERB_FREEZE:
			result = value>0?"On":"Off";
			break;
		case P.REVERB_TYPE:
			result = P.ReverbType.of(value).toString();
			break;
		case P.CHORUS_TYPE:
			result = P.ChorusType.of(value).toString();
			break;
		case P.FILTER_PARALLEL:
//			result = value>0?"parallel":"serial";
			result = P.VAL_FILTER_ROUTING.descName();
			break;
		case P.OSC_MODE:
			result = P.VAL_OSC1_MODE.toString();
			break;
		case P.OSC2_MODE:
			result = P.VAL_OSC2_MODE.toString();
			break;
		case P.OSC2_AM:
			// the ring's part of OSC 2, linear: 0 dB is the ring alone, −6 dB half and half
			result = belowTop(value, 1);
			break;
		case P.FILTER1_TYPE:
		case P.FILTER2_TYPE:
			result = FILTER_TYPES[P.selectedFilterType(value).ordinal()];
			break;
		case P.FM1_RATIO:
		case P.FM2_RATIO: {
			final float r = FmOscillator.ratio(value);
			result = "×" + (r == Math.round(r) ? FORMAT_INT.format(r) : FORMAT_FLOAT2.format(r).replaceAll("0$", ""));
			break;
		}
		case P.FM1_AMOUNT:
		case P.FM2_AMOUNT:
			// the modulation index (peak phase deviation), before Key and Decay
			result = index(FmOscillator.indexRadians(value));
			break;
		case P.FM1_FEEDBACK:
		case P.FM2_FEEDBACK:
			result = index(FmOscillator.feedbackRadians(value));
			break;
		case P.FM1_MODWAVE:
		case P.FM2_MODWAVE:
		case P.FM1_CARWAVE:
		case P.FM2_CARWAVE:
			result = FmWaves.NAMES[FmWaves.index(value)];
			break;
		case P.FM1_CONTOUR:
		case P.FM2_CONTOUR:
			// decay: the index's half-life
			result = Contour.label(value, FmOscillator.decaySeconds(value));
			break;
		case P.FM1_KEY:
		case P.FM2_KEY: {
			final int k = Math.round((value - .5f) * 200);
			result = k == 0 ? "Off" : signed(k);
			break;
		}
		case P.FM2_OSC1: {
			// which operator takes OSC 1 (Mod, Car) and how deep, in radians as Amount
			final float rad = FmOscillator.osc1Radians(value);
			result = Math.abs(rad) < .05f ? "Off" : (rad < 0 ? "M " : "C ") + index(Math.abs(rad));
			break;
		}
		case P.GRAN1_POSITION:
		case P.GRAN2_POSITION:
		case P.GRAN1_EVEN:
		case P.GRAN2_EVEN:
			if (paramindex == P.GRAN2_POSITION && P.IS[P.GRAN2_SOURCE]) {
				final float t = GranularOscillator.livePositionMs(value); // behind OSC 1, or from the note's start
				result = t < .05f ? "0 ms" : ms(t);
				break;
			}
			result = FORMAT_INT.format(Math.round(value * 100)); // an amount: bare, no %
			break;
		case P.WEST1_RATIO:
		case P.WEST2_RATIO: {
			final float hz = WestOscillator.freeHz(value);
			if (hz > 0) {
				result = (hz < .995f ? FORMAT_FLOAT2.format(hz).replaceAll("0$", "") : FORMAT_INT.format(Math.round(hz))) + " Hz";
			}
			else {
				final float r = WestOscillator.ratio(value);
				result = "×" + (r == Math.round(r) ? FORMAT_INT.format(r) : FORMAT_FLOAT2.format(r).replaceAll("0$", ""));
			}
			break;
		}
		case P.WEST1_INDEX:
		case P.WEST2_INDEX:
			// the peak frequency swing in multiples of the note
			result = index(WestOscillator.indexValue(value));
			break;
		case P.WEST1_MODWAVE:
		case P.WEST2_MODWAVE:
			result = WestOscillator.MOD_WAVE_NAMES[WestOscillator.modWave(value)];
			break;
		case P.WEST1_TIMBRE:
		case P.WEST2_TIMBRE:
			result = FORMAT_INT.format(Math.round(value * 100));
			break;
		case P.WEST1_SYM:
		case P.WEST2_SYM: {
			final int k = Math.round((value - .5f) * 200);
			result = signed(k);
			break;
		}
		case P.WEST1_AM:
		case P.WEST2_AM:
			result = value >= .995f ? "Ring" : FORMAT_INT.format(Math.round(value * 100));
			break;
		case P.WEST1_CONTOUR:
		case P.WEST2_CONTOUR:
			// decay: the fold depth's half-life
			result = Contour.label(value, WestOscillator.decaySeconds(value));
			break;
		case P.WEST2_MODSRC:
			result = value > 0 ? "OSC 1" : "Own";
			break;
		case P.MODAL1_GEOMETRY:
		case P.MODAL2_GEOMETRY:
			result = ModalOscillator.geometryName(value);
			break;
		case P.MODAL1_BRIGHTNESS:
		case P.MODAL2_BRIGHTNESS:
		case P.MODAL1_TIMBRE:
		case P.MODAL2_TIMBRE:
			result = FORMAT_INT.format(Math.round(value * 100));
			break;
		case P.MODAL1_POSITION:
		case P.MODAL2_POSITION:
			result = Math.abs(value - .5f) < .005f ? "½ Odd" : FORMAT_INT.format(Math.round(value * 100));
			break;
		case P.MODAL1_DAMPING:
		case P.MODAL2_DAMPING:
			// how long the fundamental rings (60 dB)
			result = ms(ModalOscillator.ringSeconds(value) * 1000);
			break;
		case P.MODAL1_EXCITER:
			result = ModalOscillator.EXCITER_NAMES[ModalOscillator.exciter(value, false)];
			break;
		case P.MODAL2_EXCITER:
			result = ModalOscillator.EXCITER_NAMES[ModalOscillator.exciter(value, true)];
			break;
		case P.MODAL1_CONTOUR:
		case P.MODAL2_CONTOUR:
			// decay: Brightness's half-life
			result = Contour.label(value, ModalOscillator.decaySeconds(value));
			break;
		case P.MODAL1_META:
		case P.MODAL2_META:
			result = ModalOscillator.metaText(value, ModalOscillator.exciter(P.TARGET_VAL[paramindex == P.MODAL1_META ? P.MODAL1_EXCITER : P.MODAL2_EXCITER], paramindex == P.MODAL2_META));
			break;
		case P.LPG_MODE:
			result = AnalogSynthVoice.LPG_MODE_NAMES[Math.round(Math.max(0, Math.min(1, value)) * 2)];
			break;
		case P.LPG_RESPONSE:
			// the vactrol's fall (time constant, open)
			result = ms(AnalogSynthVoice.lpgFallSeconds(value) * 1000);
			break;
		case P.LPG_COLOR: {
			final float hz = AnalogSynthVoice.lpgTopHz(value);
			result = hz < 995 ? FORMAT_INT.format(Math.round(hz)) + " Hz" : (hz < 9950 ? FORMAT_FLOAT : FORMAT_INT).format(hz / 1000) + " kHz";
			break;
		}
		case P.AMP_ENV_STRIKE:
			result = value > 0 ? "On" : "Off";
			break;
		case P.GRAN1_WIDTH:
		case P.GRAN2_WIDTH:
			result = ms(GranularOscillator.widthMs(value));
			break;
		case P.GRAN1_WINDOW:
		case P.GRAN2_WINDOW:
			result = GranularOscillator.windowName(value);
			break;
		case P.GRAN1_DENSITY:
		case P.GRAN2_DENSITY: {
			final float hz = GranularOscillator.densityHz(value);
			result = (hz < 9.95f ? FORMAT_FLOAT.format(hz) : FORMAT_INT.format(Math.round(hz))) + " Hz";
			break;
		}
		case P.GRAN1_MOVEMENT:
		case P.GRAN2_MOVEMENT: {
			final float m = GranularOscillator.movement(value);
			if (paramindex == P.GRAN2_MOVEMENT && P.IS[P.GRAN2_SOURCE] && GranularOscillator.follows(m)) {
				result = "Live";
				break;
			}
			result = Math.abs(m) < .005f ? "Freeze" : (m > 0 ? "×" : "−×") + FORMAT_FLOAT2.format(Math.abs(m));
			break;
		}
		case P.GRAN1_SPRAY:
		case P.GRAN2_SPRAY: {
			final float t = GranularOscillator.sprayMs(value);
			result = t < .05f ? "Off" : ms(t); // either way of the start (no "±": the Pi's caps are too narrow for it)
			break;
		}
		case P.GRAN2_FEEDBACK:
			result = Math.round(value * 120) + " %";
			break;
		case P.GRAN2_REVERSE:
			result = Math.round(value * 100) + " %";
			break;
		case P.GRAN1_ROOT:
		case P.GRAN2_ROOT:
			result = GranularOscillator.noteName(GranularOscillator.rootNote(value));
			break;
		case P.GRAN1_KEY:
		case P.GRAN2_KEY:
		case P.GRAN1_ONCE:
		case P.GRAN2_ONCE:
		case P.GRAN2_SOURCE:
			result = value > 0 ? "On" : "Off";
			break;
		case P.OSC1_TUNING_FINE:
		case P.OSC2_TUNING_FINE:
		case P.FM1_FINE:
		case P.FM2_FINE:
			// Fine tune reads as cents (±100) — give it a unit so the value
			// isn't ambiguous next to the unitless modulation amounts below.
			// Same curve as P.detuneCents() (the VALXC quartic), so the label
			// shows what the oscillator plays: finer steps near 0, a decimal below 10 ¢.
			final float fc = (value-.5f)*2;
			float cents = Math.signum(fc)*fc*fc*fc*fc*100;
			if (Math.abs(cents) < 0.05f) cents = 0; // not "-0.0 ¢"
			final float ac = Math.abs(cents);
			result = (cents == 0 ? "" : cents > 0 ? "+" : MINUS) + (ac < 9.95f ? FORMAT_FLOAT.format(ac) : FORMAT_INT.format(Math.round(ac)))+" ¢";
			break;
		case P.FILTER1_ENV_DEPTH:
		case P.FILTER2_ENV_DEPTH:
			// quartic (VALXC), in per cent of full depth as the UI shows it
			result = quarticPercent(value);
			break;
		case P.VOLUME:
		case P.OSC1_LEVEL:
		case P.OSC2_LEVEL:
		case P.OSC_SUB_VOLUME:
		case P.OSC2_SUB_VOLUME:
		case P.OSC_NOISE_LEVEL:
		case P.AMP_ENV_S:
			// each a gain of v⁴ (OscLevels, AnalogSynth's master gain, the noise,
			// the Sustain below the envelope's peak)
			result = belowTop(value, 4);
			break;
		case P.CHORUS_DEPTH:
		case P.DELAY_WET:
		case P.REVERB_ONE_KNOB:
			// the effect's part, v² (the dry one falls as it rises)
			result = belowTop(value, 2);
			break;
		case P.FILTER_PARALLEL_MIX:
			// the fader's position, source 1 / source 2 (the gains follow
			// P.mixGain: the far side is -34 dB at 99/1)
			result = FORMAT_INT.format((1-value)*100)+"/"+FORMAT_INT.format(value*100);
			break;
		case P.REVERB_SIZE: {
			// the tail's RT60; Frost: how far back its snippets come from
			final float t = switch (P.VAL_REVERB_TYPE) {
				case PLATE -> PlateReverb.decaySeconds(value);
				case FROST -> FrostReverb.memorySeconds(value);
				default -> Freeverb.decaySeconds(value);
			};
			result = t < 10 ? FORMAT_FLOAT.format(t) + " s" : Math.round(t) + " s";
			break;
		}
		case P.CHORUS_RATE: {
			// the slow LFO of the current mode
			final float hz = Chorus.rateHz(P.VAL_CHORUS_TYPE, value);
			result = hz < 1 ? FORMAT_FLOAT2.format(hz) + " Hz" : FORMAT_FLOAT.format(hz) + " Hz";
			break;
		}
		case P.CHORUS_MOD_DEPTH: {
			// the slow delay swing (±) of the current type; the Flanger's longest delay
			final float ms = Chorus.depthMs(P.VAL_CHORUS_TYPE, value);
			result = (ms < 9.95f ? FORMAT_FLOAT : FORMAT_INT).format(ms) + " ms";
			break;
		}
		case P.CHORUS_FEEDBACK: {
			final int pc = Math.round(Chorus.flangerFeedback(value) * 100);
			result = pc == 0 ? "0" : (pc > 0 ? "+" : MINUS) + Math.abs(pc);
			break;
		}
		case P.REVERB_SHIMMER: {
			final int pc = Math.round((value - .5f) * 200);
			result = pc == 0 ? "Off" : (pc > 0 ? "+" : MINUS) + Math.abs(pc) + " %";
			break;
		}
		case P.REVERB_PREDELAY:
			result = value <= 0 ? "Off" : Math.round(Freeverb.preDelayMs(value)) + " ms";
			break;
		case P.DELAY_RATE:
		case P.DELAY_RATE_RIGHT: {
			if (P.IS[P.DELAY_SYNC]) {
				result = NoteValues.LABEL[NoteValues.delayIndex(value)];
				break;
			}
			float freq = 2000.0f*(.001f+.999f*value*value*value*value);
			final long millis = Math.round(freq);
			result = millis < 10 ? FORMAT_FLOAT2.format(freq) + " ms" : timeText(millis);
			break;
		}
		default:
			result = String.valueOf(Math.round(value*100)); // a level or amount, 0..100
			break;
		}
		return result;
	}
	
	
}
