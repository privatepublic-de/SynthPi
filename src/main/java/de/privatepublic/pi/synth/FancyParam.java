package de.privatepublic.pi.synth;

import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import java.text.DecimalFormat;

import de.privatepublic.pi.synth.modules.AnalogSynthVoice;
import de.privatepublic.pi.synth.modules.fx.MultiModeFilter;
import de.privatepublic.pi.synth.modules.fx.Chorus;
import de.privatepublic.pi.synth.modules.fx.Freeverb;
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
		NAME[P.VOLUME] = "Volume";
		NAME[P.OVERDRIVE] = "Overdrive";
		NAME[P.CHORUS_DEPTH] = "Chorus";
		NAME[P.CHORUS_TYPE] = "Chorus Type";
		NAME[P.CHORUS_FEEDBACK] = "Flanger Feedback";
		NAME[P.CHORUS_RATE] = "Chorus Rate";
		NAME[P.CHORUS_MOD_DEPTH] = "Chorus Depth";
		NAME[P.REVERB_ONE_KNOB] = "Reverb";
		NAME[P.REVERB_SIZE] = "Reverb Size";
		NAME[P.REVERB_DAMP] = "Reverb Damp";
		NAME[P.REVERB_WIDTH] = "Reverb Width";
		NAME[P.REVERB_PREDELAY] = "Reverb Pre-delay";
		NAME[P.REVERB_TYPE] = "Reverb Type";
		NAME[P.DELAY_WET] = "Delay Mix";
		NAME[P.DELAY_FEEDBACK] = "Delay Feedback";
		NAME[P.DELAY_RATE] = "Delay Rate";
		NAME[P.DELAY_RATE_RIGHT] = "Delay Rate R";
		NAME[P.SPREAD] = "Stereo Spread";
		NAME[P.BASS_BOOSTER_LEVEL] = "Bass Boost";
		NAME[P.AMP_ENV_A] = "Amp Env. Attack";
		NAME[P.AMP_ENV_D] = "Amp Env. Decay";
		NAME[P.AMP_ENV_S] = "Amp Env. Sustain";
		NAME[P.AMP_ENV_R] = "Amp Env. Release";
		NAME[P.AMP_ENV_VELOCITY_SENS] = "Amp Env. Velocity";
		NAME[P.AMP_ENV_LOOP] = "Amp Env. Loop Mode";
		
		// oscillators
		NAME[P.OSC_1_2_MIX] = "Osc 1/2 Mix";
		NAME[P.OSC_NOISE_LEVEL] = "Noise Level";
		NAME[P.OSC1_WAVE] = "Osc 1 Waveform";
		NAME[P.OSC1_WAVE_SET] = "Osc 1 Waveset";
		NAME[P.OSC2_WAVE] = "Osc 2 Waveform";
		NAME[P.OSC2_WAVE_SET] = "Osc 2 Waveset";
		NAME[P.OSC1_TUNING] = "Osc 1 Tune";
		NAME[P.OSC1_TUNING_FINE] = "Osc 1 Fine Tune";
		NAME[P.OSC2_TUNING] = "Osc 2 Tune";
		NAME[P.OSC2_TUNING_FINE] = "Osc 2 Fine Tune";
		NAME[P.OSC2_SYNC] = "Sync Osc 2";
		NAME[P.OSC2_AM] = "Osc 2 Ringmod";
		NAME[P.OSC_GLIDE_RATE] = "Glide Rate";
		NAME[P.OSC_SUB_VOLUME] = "Osc 1 Sub";
		NAME[P.OSC_SUB_DIVIDE] = "Osc 1 Sub Divide";
		NAME[P.OSC_SUB_WAVE] = "Osc 1 Sub Wave";
		NAME[P.OSC2_SUB_VOLUME] = "Osc 2 Sub";
		NAME[P.OSC2_SUB_DIVIDE] = "Osc 2 Sub Divide";
		NAME[P.OSC2_SUB_WAVE] = "Osc 2 Sub Wave";
		NAME[P.OSC_MONO] = "MONO";
		NAME[P.UNISON] = "Unison";
		NAME[P.UNISON_DETUNE] = "Unison Detune";
		NAME[P.OSC_MODE] = "Osc 1 Engine";
		NAME[P.OSC2_MODE] = "Osc 2 Engine";
		NAME[P.EXC1_DAMPING] = "Osc 1 Damping";
		NAME[P.ADD1_FORMANT] = "Osc 1 Formant";
		NAME[P.ADD2_FORMANT] = "Osc 2 Formant";
		NAME[P.ADD1_FOCUS] = "Osc 1 Formant Focus";
		NAME[P.ADD2_FOCUS] = "Osc 2 Formant Focus";
		NAME[P.ADD1_STRETCH] = "Osc 1 Stretch";
		NAME[P.ADD2_STRETCH] = "Osc 2 Stretch";
		NAME[P.ADD1_COMB] = "Osc 1 Comb";
		NAME[P.ADD2_COMB] = "Osc 2 Comb";
		NAME[P.ADD1_CONTOUR] = "Osc 1 Spectral Contour";
		NAME[P.ADD2_CONTOUR] = "Osc 2 Spectral Contour";
		NAME[P.ADD1_SHIMMER] = "Osc 1 Partial Shimmer";
		NAME[P.ADD2_SHIMMER] = "Osc 2 Partial Shimmer";
		NAME[P.EXC2_EXCITE] = "Osc 2 Excite";
		NAME[P.EXC2_DAMPING] = "Osc 2 Damping";
		NAME[P.EXC1_DECAY] = "Osc 1 Decay";
		NAME[P.EXC2_DECAY] = "Osc 2 Decay";
		NAME[P.EXC1_POSITION] = "Osc 1 Position";
		NAME[P.EXC2_POSITION] = "Osc 2 Position";
		NAME[P.FM1_RATIO] = "FM 1 Ratio";
		NAME[P.FM2_RATIO] = "FM 2 Ratio";
		NAME[P.FM1_FINE] = "FM 1 Fine";
		NAME[P.FM2_FINE] = "FM 2 Fine";
		NAME[P.FM1_AMOUNT] = "FM 1 Amount";
		NAME[P.FM2_AMOUNT] = "FM 2 Amount";
		NAME[P.FM1_FEEDBACK] = "FM 1 Feedback";
		NAME[P.FM2_FEEDBACK] = "FM 2 Feedback";
		NAME[P.FM1_MODWAVE] = "FM 1 Mod Wave";
		NAME[P.FM2_MODWAVE] = "FM 2 Mod Wave";
		NAME[P.FM1_CARWAVE] = "FM 1 Car Wave";
		NAME[P.FM2_CARWAVE] = "FM 2 Car Wave";
		NAME[P.FM1_CONTOUR] = "Osc 1 FM Contour";
		NAME[P.FM2_CONTOUR] = "Osc 2 FM Contour";
		NAME[P.FM1_KEY] = "Osc 1 FM Key Scaling";
		NAME[P.FM2_KEY] = "Osc 2 FM Key Scaling";
		for (int o = 0; o < 2; o++) {
			final String w = "West " + (o + 1) + " ";
			NAME[P.WEST1_RATIO + o] = w + "Ratio";
			NAME[P.WEST1_INDEX + o] = w + "Index";
			NAME[P.WEST1_MODWAVE + o] = w + "Mod Wave";
			NAME[P.WEST1_TIMBRE + o] = w + "Timbre";
			NAME[P.WEST1_SYM + o] = w + "Symmetry";
			NAME[P.WEST1_AM + o] = w + "AM";
			NAME[P.WEST1_CONTOUR + o] = "Osc " + (o + 1) + " West Contour";
		}
		NAME[P.WEST2_MODSRC] = "Osc 2 West Mod Source";
		for (int o = 0; o < 2; o++) {
			final String m = "Modal " + (o + 1) + " ";
			NAME[P.MODAL1_GEOMETRY + o] = m + "Geometry";
			NAME[P.MODAL1_BRIGHTNESS + o] = m + "Brightness";
			NAME[P.MODAL1_DAMPING + o] = m + "Damping";
			NAME[P.MODAL1_POSITION + o] = m + "Position";
			NAME[P.MODAL1_EXCITER + o] = m + "Exciter";
			NAME[P.MODAL1_TIMBRE + o] = m + "Timbre";
			NAME[P.MODAL1_CONTOUR + o] = "Osc " + (o + 1) + " Modal Contour";
			NAME[P.MODAL1_META + o] = m + "Exciter Control";
		}
		NAME[P.LPG_MODE] = "Amp Mode";
		NAME[P.LPG_RESPONSE] = "Gate Response";
		NAME[P.LPG_COLOR] = "Gate Color";
		NAME[P.AMP_ENV_STRIKE] = "Amp Env Strike";
		for (int o = 0; o < 2; o++) {
			final String g = "Osc " + (o + 1) + " Grain ";
			NAME[P.GRAN1_POSITION + o] = g + "Position";
			NAME[P.GRAN1_WIDTH + o] = g + "Width";
			NAME[P.GRAN1_WINDOW + o] = g + "Window";
			NAME[P.GRAN1_DENSITY + o] = g + "Density";
			NAME[P.GRAN1_MOVEMENT + o] = g + "Movement";
			NAME[P.GRAN1_SPRAY + o] = g + "Spray";
			NAME[P.GRAN1_ROOT + o] = g + "Root";
			NAME[P.GRAN1_KEY + o] = g + "Key Track";
			NAME[P.GRAN1_ONCE + o] = g + "Once";
		}
		
		// modulation
		NAME[P.MOD_RATE] = "LFO Frq";
		NAME[P.MOD_AMOUNT_BASE] = "LFO Depth";
		NAME[P.MOD_LFO_TYPE] = "LFO Type";
		NAME[P.MOD_LFO_RESET] = "Reset LFO on Key";
		NAME[P.LFO2_RATE] = "LFO 2 Frq";
		NAME[P.LFO2_AMOUNT_BASE] = "LFO 2 Depth";
		NAME[P.LFO2_TYPE] = "LFO 2 Type";
		NAME[P.LFO2_RESET] = "Reset LFO 2 on Key";
		NAME[P.LFO1_SYNC] = "LFO 1 Sync";
		NAME[P.LFO2_SYNC] = "LFO 2 Sync";
		NAME[P.TURING_LENGTH] = "Turing Length";
		NAME[P.TURING_CHANCE] = "Turing Chance";
		NAME[P.TURING_JITTER] = "Turing Jitter";
		NAME[P.TURING_RATE] = "Turing Rate";
		NAME[P.TURING_SYNC] = "Turing Sync";
		NAME[P.TURING_KEY] = "Turing Step on Key";
		NAME[P.TURING_LAG] = "Turing Lag";
		NAME[P.MOD_ENV1_SYNC] = "Env 1 Sync";
		NAME[P.MOD_ENV2_SYNC] = "Env 2 Sync";
		NAME[P.FILTER1_ENV_SYNC] = "Filter 1 Env. Sync";
		NAME[P.FILTER2_ENV_SYNC] = "Filter 2 Env. Sync";
		NAME[P.AMP_ENV_SYNC] = "Amp Env. Sync";
		NAME[P.DELAY_SYNC] = "Delay Sync";
		NAME[P.MOD_ENV1_A] = "Mod Env. Attack";
		NAME[P.MOD_ENV1_D] = "Mod Env. Decay";
		NAME[P.MOD_ENV1_S] = "Mod Env. Sustain";
		NAME[P.MOD_ENV1_R] = "Mod Env. Release";
		NAME[P.MOD_ENV1_LOOP] = "Mod Env. Loop Mode";
		
		// filters
		NAME[P.FILTER1_TYPE] = "Filter1 Type"; 
		NAME[P.FILTER1_FREQ] = "Filter1 Cutoff Frq";
		NAME[P.FILTER1_RESONANCE] = "Filter1 Resonance";
		NAME[P.FILTER1_ON] = "Filter1";
		NAME[P.FILTER1_TRACK_KEYBOARD] = "Filter1 Keyboard Tracking";
		NAME[P.FILTER1_ENV_A] = "Filter1 Env. Attack";
		NAME[P.FILTER1_ENV_D] = "Filter1 Env. Decay";
		NAME[P.FILTER1_ENV_S] = "Filter1 Env. Sustain";
		NAME[P.FILTER1_ENV_R] = "Filter1 Env. Release";
		NAME[P.FILTER1_ENV_DEPTH] = "Filter1 Env. Depth";
		NAME[P.FILTER1_ENV_VELOCITY_SENS] = "Filter1 Env. Velocity";
		NAME[P.FILTER1_ENV_LOOP] = "Filter1 Env. Loop Mode";
		
		NAME[P.FILTER2_TYPE] = "Filter2 Type"; 
		NAME[P.FILTER2_FREQ] = "Filter2 Cutoff Frq";
		NAME[P.FILTER2_RESONANCE] = "Filter2 Resonance";
		NAME[P.FILTER2_ON] = "Filter2";
		NAME[P.FILTER2_TRACK_KEYBOARD] = "Filter2 Keyboard Tracking";
		NAME[P.FILTER2_ENV_A] = "Filter2 Env. Attack";
		NAME[P.FILTER2_ENV_D] = "Filter2 Env. Decay";
		NAME[P.FILTER2_ENV_S] = "Filter2 Env. Sustain";
		NAME[P.FILTER2_ENV_R] = "Filter2 Env. Release";
		NAME[P.FILTER2_ENV_DEPTH] = "Filter2 Env. Depth";
		NAME[P.FILTER2_ENV_VELOCITY_SENS] = "Filter2 Env. Velocity";
		NAME[P.FILTER2_ENV_LOOP] = "Filter2 Env. Loop Mode";
		
		NAME[P.FILTER_PARALLEL] = "Filter1/2 Routing";
		NAME[P.FILTER_PARALLEL_MIX] = "Filter1/2 Parallel Mix";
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

	/** The envelope whose Decay fader this is, while its loop is synced (the
	 * fader then picks the loop's note value); else null. */
	private static EnvADSR.EnvelopeParamConfig syncedLoopOf(final int paramindex) {
		for (final EnvADSR.EnvelopeParamConfig c : ENV_CONFS) {
			if (c.indexD == paramindex) return c.loopSynced() ? c : null;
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
		case P.REVERB_TYPE: return new int[] { P.REVERB_SIZE };
		default:
			for (final EnvADSR.EnvelopeParamConfig c : ENV_CONFS) {
				if (c.indexSync == paramindex || c.indexLoop == paramindex) return new int[] { c.indexD };
			}
			return NO_PEERS;
		}
	}
	private static final int[] NO_PEERS = {};

	/** the subs' dividers, as layout.js names them */
	private static final String[] SUB_DIVIDERS = { "\u22121 Oct", "\u00f73", "\u22122 Oct", "\u00f75" };

	/** a phase deviation: one decimal below 10 */
	/** an FM index (peak phase deviation in radians), written bare as FM
	 * synths do; one decimal below 10 (the UI keeps a server label's decimals) */
	private static String index(final float r) {
		return r < 9.95f ? FORMAT_FLOAT.format(r) : FORMAT_INT.format(Math.round(r));
	}

	/** a signed per cent of full depth, as the UI's matrix.js signed():
	 * one decimal below 10, no sign on 0 */
	private static String signedPercent(final float p) {
		final float a = Math.abs(p);
		final String t = a < 9.95f ? FORMAT_FLOAT.format(a) : FORMAT_INT.format(Math.round(a));
		if (a < 0.05f) return "0";
		return (p > 0 ? "+" : "-") + t;
	}

	/** a quartic depth (VALXC) in per cent of full depth */
	private static String quarticPercent(final float value) {
		final float c = (value - .5f) * 2;
		return signedPercent(Math.signum(c) * c * c * c * c * 100);
	}

	/** a time: one decimal below 10 ms, seconds from 1 s */
	private static String ms(final float t) {
		if (t >= 999.5f) return FORMAT_FLOAT2.format(t / 1000) + " s";
		return (t < 9.95f ? FORMAT_FLOAT.format(t) : FORMAT_INT.format(Math.round(t))) + " ms";
	}

	/** a pitch depth (the exponential pitch targets): semitones at source 1, cents below one */
	private static String pitchDepth(final float value) {
		final float pc = (value-.5f)*2;
		final float st = Math.signum(pc)*pc*pc*pc*pc*P.PITCH_OCTAVES*12;
		if (Math.abs(st) < 0.995f) {
			final int ct = Math.round(st * 100);
			return ct == 0 ? "0" : (ct > 0 ? "+" : "-") + Math.abs(ct) + " ¢";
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
			result = Math.round((value-.5f)*2*24)+" st";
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
			if (ms <= 0) result = "Off";
			else if (ms < 999.5f) result = Math.round(ms) + " ms";
			else result = FORMAT_FLOAT2.format(ms / 1000) + " s";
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
			final EnvADSR.EnvelopeParamConfig loopConf = syncedLoopOf(paramindex);
			if (loopConf != null) {
				result = NoteValues.LABEL[NoteValues.loopIndex(value)];
				break;
			}
			long millis = Math.round(EnvADSR.MIN_TIME_MILLIS+(EnvADSR.MAX_TIME_MILLIS-EnvADSR.MIN_TIME_MILLIS)*(value*value*value*value));
			float seconds;
			if (millis<100) {
				result = millis + " ms";
			}
			else if (millis<10000) {
				seconds = (float) Math.round(millis/1000d * 100) / 100;
				result = seconds + " s";
			}
			else {
				seconds = (float) Math.round(millis/1000d * 10) / 10;
				result = seconds + " s";
			}
			break;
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
			else if (t < 1) result = Math.round(t * 1000) + " ms";
			else if (t < 10) result = FORMAT_FLOAT2.format(t) + " s";
			else result = FORMAT_FLOAT.format(t) + " s";
			break;
		}
		case P.EXC1_POSITION:
		case P.EXC2_POSITION:
			// share of the string length from its end; ½ = the middle
			result = value > 0 ? FORMAT_INT.format(ExciterOscillator.positionFraction(value) * 100) + " %" : "Off";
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
		case P.DELAY_SYNC:
		case P.TURING_SYNC:
		case P.TURING_KEY:
			result = value>0?"On":"Off";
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
			result = String.valueOf(Math.round(value*100)); // the target: VAL still ramps (SET_INTERPOLATED)
			break;
		case P.FILTER1_TYPE:
		case P.FILTER2_TYPE:
			result = P.selectedFilterType(value).name();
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
			result = k == 0 ? "Off" : (k > 0 ? "+" : "") + k;
			break;
		}
		case P.GRAN1_POSITION:
		case P.GRAN2_POSITION:
			result = FORMAT_INT.format(Math.round(value * 100)) + " %";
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
			result = (k > 0 ? "+" : "") + k;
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
			result = hz < 995 ? FORMAT_INT.format(Math.round(hz)) + " Hz" : FORMAT_FLOAT.format(hz / 1000) + " kHz";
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
			result = Math.abs(m) < .005f ? "Freeze" : (m > 0 ? "×" : "−×") + FORMAT_FLOAT2.format(Math.abs(m));
			break;
		}
		case P.GRAN1_SPRAY:
		case P.GRAN2_SPRAY: {
			final float t = GranularOscillator.sprayMs(value);
			result = t < .05f ? "Off" : ms(t); // either way of the start (no "±": the Pi's caps are too narrow for it)
			break;
		}
		case P.GRAN1_ROOT:
		case P.GRAN2_ROOT:
			result = GranularOscillator.noteName(GranularOscillator.rootNote(value));
			break;
		case P.GRAN1_KEY:
		case P.GRAN2_KEY:
		case P.GRAN1_ONCE:
		case P.GRAN2_ONCE:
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
			result = (Math.abs(cents) < 9.95f ? FORMAT_FLOAT.format(cents) : FORMAT_INT.format(Math.round(cents)))+" ¢";
			break;
		case P.FILTER1_ENV_DEPTH:
		case P.FILTER2_ENV_DEPTH:
			// quartic (VALXC), in per cent of full depth as the UI shows it
			result = quarticPercent(value);
			break;
		case P.OSC_1_2_MIX:
		case P.FILTER_PARALLEL_MIX:
			// the fader's position, source 1 / source 2 (the gains follow
			// P.mixGain: the far side is -34 dB at 99/1)
			result = FORMAT_INT.format((1-value)*100)+"/"+FORMAT_INT.format(value*100);
			break;
		case P.REVERB_SIZE: {
			// the tail's RT60
			final float t = P.IS[P.REVERB_TYPE] ? PlateReverb.decaySeconds(value) : Freeverb.decaySeconds(value);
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
			result = pc == 0 ? "0" : (pc > 0 ? "+" : "-") + Math.abs(pc) + " %";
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
			millis = Math.round(freq);
			if (millis<10) {
				result = FORMAT_FLOAT2.format(freq) + " ms";
			}
			else if (millis<100) {
				result = millis + " ms";
			}
			else if (millis<10000) {
				seconds = (float) Math.round(millis/1000d * 100) / 100;
				result = seconds + " s";
			}
			else {
				seconds = (float) Math.round(millis/1000d * 10) / 10;
				result = seconds + " s";
			}
			break;
		}
		default:
			result = String.valueOf(Math.round(value*100)); // a level or amount, 0..100
			break;
		}
		return result;
	}
	
	
}
