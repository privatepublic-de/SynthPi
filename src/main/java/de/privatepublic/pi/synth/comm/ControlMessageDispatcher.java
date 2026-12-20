package de.privatepublic.pi.synth.comm;

import java.util.HashMap;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.sound.midi.ShortMessage;

import org.eclipse.jetty.websocket.api.Callback;
import org.eclipse.jetty.websocket.api.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.sample.Sample;
import de.privatepublic.pi.synth.sample.SampleLibrary;
import de.privatepublic.pi.synth.modules.osc.GranularOscillator;
import de.privatepublic.pi.synth.FancyParam;
import de.privatepublic.pi.synth.DisplayDimmer;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.sync.ClockInput;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.Randomizer;
import de.privatepublic.pi.synth.SynthPi;
import de.privatepublic.pi.synth.comm.web.SynthSocket;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;
import de.privatepublic.pi.synth.modules.ModView;
import de.privatepublic.pi.synth.modules.osc.AdditiveOscillator;
import de.privatepublic.pi.synth.modules.osc.WaveTables;

public class ControlMessageDispatcher implements IMidiNoteReceiver, IPitchBendReceiver {
	
	private static final Logger log = LoggerFactory.getLogger(ControlMessageDispatcher.class);
	public static ControlMessageDispatcher INSTANCE = new ControlMessageDispatcher();

	private static final HashMap<String, Integer> PATH_INDEX = buildPathIndex();
	private static HashMap<String, Integer> buildPathIndex() {
		HashMap<String, Integer> map = new HashMap<String, Integer>(P.PARAM_STORE_SIZE * 2);
		for (int i = 0; i < P.PARAM_STORE_SIZE; i++) {
			if (P.OSC_PATH[i] != null) {
				map.put(P.OSC_PATH[i], i);
			}
		}
		return map;
	}
	
	private static enum CommandMessage {
		UPDATE_REQUEST("/command/updaterequest"),
		RANDOMIZE_PATCH("/command/randomize"),
		INIT_PATCH("/command/initpatch"),
		LIST_PATCHES("/command/listpatches"),
		LOAD_PATCH("/command/loadpatch"),
		RESTORE_EDITED("/command/restoreedited"),
		SAVE_INFO("/command/getsaveinfo"),
		SAVE_PATCH("/command/savepatch"),
		OSC1_TOGGLE_WAVESET("/command/osc/1/togglewaveset"),
		OSC2_TOGGLE_WAVESET("/command/osc/2/togglewaveset"),
		SEQ_STOP("/command/sequence/stop"),
		SEQ_START("/command/sequence/start"),
		MIDI_LEARN_START("/command/learn/start"),
		MIDI_LEARN_STOP("/command/learn/stop"),
		LOAD_SETTINGS("/command/settings/load"),
		SAVE_SETTINGS("/command/settings/save"),
		SYSTEM_POWEROFF("/command/system/poweroff"),
		SYSTEM_REBOOT("/command/system/reboot"),
		PANIC("/command/panic"),
		TEMPO("/command/tempo"),
		SLOT("/command/slot"),
		MOD_VIEW("/command/modview"),
		// before SAMPLE: find() matches prefixes
		SAMPLE_PICK("/command/samplepick"),
		SAMPLE("/command/sample"),
		PARAMETER_MESSAGE("\\uNkNoWn");
		
		private String path;
		private CommandMessage(String path) {
			this.path = path;
		}
		
		public static CommandMessage find(String path) {
			if (!path.endsWith("=0")) {
				for (CommandMessage cm:CommandMessage.values()) {
					if (path.startsWith(cm.path)) {
						return cm;
					}
				}
			}
			return PARAMETER_MESSAGE;
		}
		
	};
	
	private ControlMessageDispatcher() {
		MidiHandler.registerReceiver((IPitchBendReceiver)this);
		MidiHandler.registerReceiver((IMidiNoteReceiver)this);
		ClockInput.setBpmListener(this::sendToAll); // tempo source and readout
		SampleLibrary.setListener(new SampleLibrary.Listener() {
			@Override
			public void sampleChanged(int osc, Sample sample) {
				// the picture fetches the new outline (/sample-outline.json)
				sendToAll("/osc/" + osc + "/gran/loaded=" + sample.name + "\n");
				// a sample picked in the UI brings its root key along, once it's loaded
				if (sample.name.equals(rootFromPick[osc - 1])) {
					rootFromPick[osc - 1] = null;
					takeRoot(osc, sample);
				}
			}
			@Override
			public void notice(String text) {
				SynthPi.uiMessage(text + ".");
				sendToAll("/patch/notice=" + text);
			}
		});
		log.info("Initialized control message dispatcher");
	}

	/** A sample picked in the UI, until it is loaded: its root key sets Root. */
	private final String[] rootFromPick = new String[2];

	/** Root to the sample's own root key, if its file names one. */
	private void takeRoot(int osc, Sample sample) {
		if (sample.rootNote < 0) return;
		final int ix = osc == 1 ? P.GRAN1_ROOT : P.GRAN2_ROOT;
		P.set(ix, GranularOscillator.rootValue(sample.rootNote));
		update(ix);
	}

	/**
	 * "/command/sample=&lt;osc&gt; &lt;file name&gt;": oscillator 1 or 2 plays that
	 * sample; with {@code takeRoot} ("/command/samplepick", a pick in the
	 * UI) Root follows the file's root key where it has one.
	 */
	private void pickSample(String arg, boolean withRoot) {
		final int sp = arg.indexOf(' ');
		if (sp < 1) return;
		final int osc;
		try {
			osc = Integer.parseInt(arg.substring(0, sp));
		} catch (NumberFormatException e) {
			return;
		}
		final String name = arg.substring(sp + 1).trim();
		if ((osc != 1 && osc != 2) || !(SampleLibrary.isBundled(name) || SampleLibrary.isValidName(name))) {
			log.warn("Bad sample pick: {}", arg);
			return;
		}
		rootFromPick[osc - 1] = withRoot ? name : null;
		SampleLibrary.select(osc, name);
		final Sample now = SampleLibrary.current(osc);
		if (withRoot && now != null && now.name.equals(name) && name.equals(rootFromPick[osc - 1])) {
			// loaded already (no change to wait for)
			rootFromPick[osc - 1] = null;
			takeRoot(osc, now);
		}
		sendToAll(sampleMessage(osc));
		sendModifiedIfFlipped();
	}

	/** "/osc/n/gran/sample=&lt;file name&gt;": the sample oscillator n asked for. */
	private static String sampleMessage(int osc) {
		return "/osc/" + osc + "/gran/sample=" + SampleLibrary.selected(osc) + "\n";
	}

	/** /patch/modified, if it flipped. */
	private void sendModifiedIfFlipped() {
		final boolean modified = P.isPatchModified();
		if (modified != modifiedSent) {
			modifiedSent = modified;
			sendToAll("/patch/modified=" + (modified ? 1 : 0) + "\n");
		}
	}
	
	/**
	 * Handles given osc message setting parameters and updating labels.
	 * @param msg
	 * @param session
	 */
	public void handleOscMessage(String msg, Session session) {
		if (msg!=null && msg.length()>0) {
			String[] parts = msg.split("=");
			if (msg.startsWith("/play/note/")) {
				// "/play/note/<n>=<v>": 0 off; 1 on at the default velocity;
				// above 1 the MIDI velocity itself (the touch pads and keys
				// send where the finger landed), between 0 and 1 its share of 127
				String[] noteparts = msg.split("\\/|=");
				int notenumber = Integer.valueOf(noteparts[3]);
				float v;
				try {
					v = noteparts.length > 4 ? Float.parseFloat(noteparts[4]) : 0f;
				} catch (NumberFormatException e) {
					v = 0f;
				}
				if (!(v > 0f)) MidiHandler.INSTANCE.sendNote(notenumber, false);
				else if (v == 1f) MidiHandler.INSTANCE.sendNote(notenumber, true);
				else MidiHandler.INSTANCE.sendNote(notenumber, Math.max(1, Math.round(v > 1f ? v : v * 127f)));
				return;
			} else if (msg.startsWith("/play/sustain")) {
				MidiHandler.INSTANCE.sendSustainPedal(msg.charAt(msg.length()-1)=='1');
				return;
			} else if (msg.startsWith("/play/mod/pitchbend=")) {
				// PITCH_BEND has no OSC_PATH (its value derives from the
				// PITCH_BEND_FACTOR computation), so the standard parameter
				// dispatch can't handle it. Treat the UI's 0..1 rotary value
				// as a bipolar bend ((v - 0.5) * 2 → -1..+1) and run the same
				// math the MIDI pitch-bend handler uses.
				final float raw = Float.valueOf(msg.substring("/play/mod/pitchbend=".length()));
				final float v01 = raw >= 0f ? Math.min(raw, 1f) : (raw < 0f ? 0f : .5f); // NaN: centre
				final float bipolar = (v01 - 0.5f) * 2f;
				P.VAL[P.PITCH_BEND] = (float)(Math.signum(bipolar) * (bipolar * bipolar));
				P.VAL_RAW_MIDI[P.PITCH_BEND] = Math.round(v01 * 16383f);
				P.PITCH_BEND_FACTOR = (float) Math.pow(2d, (P.BEND_RANGE_CENTS * P.VAL[P.PITCH_BEND]) / P.OCTAVE_CENTS);
				MidiHandler.sendPitchBendNotification();
				return;
			}
			
			CommandMessage command = CommandMessage.find(msg);
			switch (command) {
			case UPDATE_REQUEST:
				updateAllParams();
				break;
			case RANDOMIZE_PATCH: {
				// "/command/randomize=engine": keep the loaded sound's two engines
				PresetHandler.keepEditedSound();
				if (msg.endsWith("=engine")) Randomizer.randomize(P.VAL_OSC1_MODE, P.VAL_OSC2_MODE);
				else Randomizer.randomize();
				updateAllParams();
			}
				break;
			case INIT_PATCH: {
				// "/command/initpatch=<engine> <style slot>" from the Init picker
				// (-1: Plain); without both numbers the current engine, Plain
				final int eq = msg.indexOf('=');
				final String[] arg = eq < 0 ? new String[0] : msg.substring(eq + 1).trim().split("\\s+");
				PresetHandler.keepEditedSound();
				try {
					if (arg.length == 2) {
						PresetHandler.initPatch(Integer.parseInt(arg[0]), Integer.parseInt(arg[1]));
					} else {
						PresetHandler.initPatch();
					}
				} catch (NumberFormatException e) {
					PresetHandler.initPatch();
				}
				updateAllParams();
			}
				break;
			case LIST_PATCHES:
				session.sendText("/patchlist="+PresetHandler.listPatchFiles(false), Callback.NOOP);
				break;
			case LOAD_PATCH:
				Matcher matcher = Pattern.compile("\\/([^\\/]+?)=").matcher(msg);
				if (matcher.find()) {
					if (PresetHandler.loadPatchWithId(matcher.group(1))) {
						updateAllParams();
					}
				}
				break;
			case RESTORE_EDITED:
				if (PresetHandler.restoreEditedSound()) {
					updateAllParams();
				}
				break;
			case SAVE_INFO:
				session.sendText("/saveinfo="+PresetHandler.patchSaveInfo().toString(), Callback.NOOP);
				break;
			case SAVE_PATCH:
				String val = msg.substring(msg.indexOf('=')+1);
				if (PresetHandler.saveCurrentOrDeletePatch(val)) {
					// on delete send saveinfo again to update ui list
					session.sendText("/saveinfo="+PresetHandler.patchSaveInfo().toString(), Callback.NOOP);
				}
				break;
			case OSC1_TOGGLE_WAVESET:
			case OSC2_TOGGLE_WAVESET:
				int pindex = (command==CommandMessage.OSC1_TOGGLE_WAVESET)?P.OSC1_WAVE_SET:P.OSC2_WAVE_SET;
				int idx1 = (int)(P.VAL[pindex]*WaveTables.WAVE_SET_COUNT);
				P.set(pindex, ((idx1+1)%WaveTables.WAVE_SET_COUNT)/(float)WaveTables.WAVE_SET_COUNT);
				update(session, pindex);
				break;
			case SEQ_START:
				Matcher matcherseq = Pattern.compile("\\/([^\\/]+?)=").matcher(msg);
				if (matcherseq.find()) {
					String number = matcherseq.group(1);
					if (number.equals("1")) {
						MidiPlayback.INSTANCE.playMIDI(MidiPlayback.class.getResourceAsStream("/midiseq/simple-sequence1.mid"));
					}
					else if (number.equals("2")) {
						MidiPlayback.INSTANCE.playMIDI(MidiPlayback.class.getResourceAsStream("/midiseq/pad-sequence1.mid"));
					}
					SynthPi.uiMessage("Playing MIDI sequence #"+number);
				}
				break;
			case SEQ_STOP:
				MidiPlayback.INSTANCE.stopMIDI();
				SynthPi.uiMessage("Stopped MIDI sequence");
				break;
			case MIDI_LEARN_START:
				MidiHandler.INSTANCE.startLearnMode(parts[1]);
				break;
			case MIDI_LEARN_STOP:
				MidiHandler.INSTANCE.stopLearnMode();
				break;
			case LOAD_SETTINGS:
				session.sendText("/settings="+PresetHandler.settingsJSON(), Callback.NOOP);
				break;
			case SAVE_SETTINGS:
				String settingsJSON = msg.substring(msg.indexOf('=')+1);
				String prevDevice = P.AUDIO_DEVICE_NAME;
				final int prevBuffer = P.SAMPLE_BUFFER_SIZE;
				PresetHandler.updateAndSaveSettings(settingsJSON);
				// a new device or buffer size: the audio line opens with them at start
				if (!Objects.equals(prevDevice, P.AUDIO_DEVICE_NAME) || prevBuffer != P.SAMPLE_BUFFER_SIZE) {
					sendToAll("/restarting=1\n");
					SynthPi.scheduleRestart();
				} else {
					updateAllParams();
				}
				break;
			case PANIC:
				MidiHandler.INSTANCE.sendPanic();
				break;
			case SAMPLE_PICK: // picked in the UI: Root follows the file's root key
				pickSample(msg.substring(msg.indexOf('=') + 1), true);
				break;
			case SAMPLE: // as a patch has it (bank editor): Root stays
				pickSample(msg.substring(msg.indexOf('=') + 1), false);
				break;
			case MOD_VIEW: // live modulation marks off / on, for measurements (not stored; "=0" never gets here)
				ModView.ENABLED = !msg.trim().endsWith("=off");
				break;
			case SLOT: // "/command/slot=<n> <source> <target> <depth> <via> <invert>": a whole slot at once (ModMatrix)
				if (parts.length == 2) {
					try {
						final String[] f = parts[1].trim().split("\\s+");
						final int n = Integer.parseInt(f[0]);
						if (n >= 1 && n <= ModMatrix.SLOTS && f.length == 6) {
							final int sl = n - 1;
							// the codes first: the slot fades out before it takes them, so no half-built slot plays
							P.set(ModMatrix.param(sl, ModMatrix.F_SOURCE), ModMatrix.value(Integer.parseInt(f[1])));
							P.set(ModMatrix.param(sl, ModMatrix.F_TARGET), ModMatrix.value(Integer.parseInt(f[2])));
							P.set(ModMatrix.param(sl, ModMatrix.F_VIA), ModMatrix.value(Integer.parseInt(f[4])));
							P.set(ModMatrix.param(sl, ModMatrix.F_INVERT), Integer.parseInt(f[5]) != 0 ? 1f : 0f);
							P.set(ModMatrix.param(sl, ModMatrix.F_DEPTH), Float.parseFloat(f[3]));
							update(ModMatrix.param(sl, ModMatrix.F_DEPTH));
						}
						else {
							log.warn("Bad slot command: {}", msg);
						}
					} catch (NumberFormatException e) {
						log.warn("Bad slot command: {}", msg);
					}
				}
				break;
			case TEMPO: // internal tempo (whole BPM); a running MIDI clock still wins
				if (parts.length == 2) {
					try {
						ClockInput.setTempo(Double.parseDouble(parts[1]));
						PresetHandler.saveSettingsSoon();
					} catch (NumberFormatException e) {
						log.warn("Bad tempo: {}", msg);
					}
				}
				break;
			case SYSTEM_POWEROFF:
			case SYSTEM_REBOOT:
				if (P.ALLOW_SHUTDOWN) {
					sendToAll(command == CommandMessage.SYSTEM_REBOOT ? "/shuttingdown=reboot\n" : "/shuttingdown=poweroff\n");
					SynthPi.systemShutdown(command == CommandMessage.SYSTEM_REBOOT);
				} else {
					log.warn("Ignoring {}: -allowshutdown not set", msg);
				}
				break;
			case PARAMETER_MESSAGE: // it's possibly a parameter message
				if (parts.length==2) {
					Integer pi = PATH_INDEX.get(parts[0]);
					if (pi != null) {
						int i = pi;
						final float pval = Float.valueOf(parts[1]);
						if (i == P.ADD1_WAVE_DEST || i == P.ADD1_PW_DEST || i == P.ADD2_WAVE_DEST || i == P.ADD2_PW_DEST) {
							MatrixCompat.beforePick(i, pval); // the old UI's picks move their column's slots
						}
						P.set(i, pval);
						if (i==P.OSC2_TUNING || i==P.OSC2_TUNING_FINE || i==P.OSC1_TUNING || i==P.OSC1_TUNING_FINE) {
							MidiHandler.sendPitchBendNotification();
						}
						update(session, i);
					}
					else {
						// the old matrix UI's cells, on the slots (MatrixCompat)
						final int cell = MatrixCompat.cellOf(parts[0]);
						if (cell >= 0) {
							final float cval;
							try {
								cval = Float.parseFloat(parts[1]);
							} catch (NumberFormatException e) {
								break;
							}
							if (!MatrixCompat.write(cell, cval)) {
								// refused: the cell goes back to what it showed
								if (session != null && session.isOpen()) {
									session.sendText(parts[0] + "=" + P.TARGET_VAL[cell] + "\n", Callback.NOOP);
								}
								sendToAll("/patch/notice=All " + ModMatrix.SLOTS + " slots are used\n");
							}
							update(session, cell);
						}
					}
				}
				break;
			default:
				break;
			}
		}
	}
	
	/** the slots' values last sent ({@link #slotChanges}) */
	private final float[] slotSent = new float[ModMatrix.SLOTS * ModMatrix.FIELDS];

	/** Value and label of every slot field that changed since it was last
	 * sent, apart from {@code except} (sent anyway): the old UI's cells move
	 * slots behind its back. */
	private String slotChanges(final int except) {
		final StringBuilder b = new StringBuilder();
		synchronized (slotSent) {
			for (int i = 0; i < slotSent.length; i++) {
				final int ix = P.SLOT_FIRST + i;
				if (P.TARGET_VAL[ix] != slotSent[i]) {
					slotSent[i] = P.TARGET_VAL[ix];
					if (ix != except) b.append(createValueAndLabelMessage(ix));
				}
			}
		}
		return b.toString();
	}

	/** Last /patch/modified sent: the flag goes out only when it flips. */
	private volatile boolean modifiedSent = false;

	public void updateSelectedParam(int paramSelected) {
		sendToAll("/paramselected="+P.OSC_PATH[paramSelected]);
	}
	
	/**
	 * Send complete update of all parameters to all receivers.
	 */
	public void updateAllParams() {
		// complete update to all receivers
		updateAllParams(null);
	}
	
	/**
	 * Send complete update of all parameters to a specific websocket session.
	 * @param session
	 */
	public void updateAllParams(Session session) {
		// complete update to specific web socket session
		StringBuilder completeMsg = new StringBuilder();
		for (int i=0;i<P.PARAM_STORE_SIZE;++i) {
			completeMsg.append(createValueAndLabelMessage(i));
		}
		synchronized (slotSent) {
			for (int i = 0; i < slotSent.length; i++) slotSent[i] = P.TARGET_VAL[P.SLOT_FIRST + i];
		}
		completeMsg.append(MatrixCompat.refresh(true)); // the old matrix UI's cells
		// meta data
		completeMsg.append("/config/performancedata="+P.HTTP_SEND_PERFORMACE_DATA+"\n");
		final boolean modified = P.isPatchModified();
		modifiedSent = modified;
		completeMsg.append("/patch/modified="+(modified?1:0)+"\n");
		completeMsg.append("/display/idle="+(DisplayDimmer.isIdle()?1:0)+"\n");
		completeMsg.append(ClockInput.bpmMessage());
		completeMsg.append(P.turingView());
		completeMsg.append(ModView.range());
		completeMsg.append(AdditiveOscillator.nyquistView());
		completeMsg.append("/config/programfrom0="+(P.PROGRAM_FROM_0?1:0)+"\n");
		completeMsg.append("/patch/kept="+PresetHandler.keptName()+"\n");
		completeMsg.append(sampleMessage(1)).append(sampleMessage(2));
		completeMsg.append("/patch/slot="+PresetHandler.loadedPlace()+"\n");
		completeMsg.append("/patch/name="+P.LAST_LOADED_PATCH_NAME);
		String completeMessage = completeMsg.toString();
		synchronized (SynthSocket.ACTIVE_SESSIONS) {
			for (Session aSession:SynthSocket.ACTIVE_SESSIONS) {
				if (!aSession.isOpen()) continue;
				if (session!=null && aSession==session) {
					aSession.sendText(completeMessage, Callback.NOOP);
				}
				else {
					aSession.sendText(completeMessage, Callback.NOOP);
				}
			}
		}
	}
	
	/**
	 * Send update for a specific parameter to all receivers.
	 * @param paramIndex
	 */
	public void update(int paramIndex) {
		// all osc-aware thingys are updated with value and label
		update(null, paramIndex);
	}
	
	/**
	 * Send update for a specific parameter to all receivers. 
	 * Given web socket session receives only labels and not the actual parameter value.
	 * @param session
	 * @param paramIndex
	 */
	public void update(Session session, int paramIndex) {
		// all osc-aware thingys are updated with value and label, matching websocket session only gets label update
		String labelMsg = createLabelMessage(paramIndex);
		String labelAndValueMsg = createValueAndLabelMessage(paramIndex);
		// slots changed through the old UI's cells, and the cells' views of the slots
		final String matrix = slotChanges(paramIndex) + MatrixCompat.refresh(false);
		labelMsg += matrix;
		labelAndValueMsg += matrix;
		final boolean modified = P.isPatchModified();
		if (modified != modifiedSent) {
			modifiedSent = modified;
			final String flag = "/patch/modified="+(modified?1:0)+"\n";
			labelMsg += flag;
			labelAndValueMsg += flag;
		}
		synchronized (SynthSocket.ACTIVE_SESSIONS) {
			for (Session aSession:SynthSocket.ACTIVE_SESSIONS) {
				if (!aSession.isOpen()) continue;
				if (aSession==session) {
					aSession.sendText(labelMsg, Callback.NOOP);
				}
				else {
					aSession.sendText(labelAndValueMsg, Callback.NOOP);
				}
			}
		}
	}
	
	public void sendToAll(String msg) {
		synchronized (SynthSocket.ACTIVE_SESSIONS) {
			for (Session aSession:SynthSocket.ACTIVE_SESSIONS) {
				if (!aSession.isOpen()) continue;
				aSession.sendText(msg, Callback.NOOP);
			}
		}
	}
	
	private String createValueAndLabelMessage(int paramIndex) {
		String path = P.OSC_PATH[paramIndex];
		if (path!=null) {
			StringBuilder msgValueAndLabel = new StringBuilder(path);
			msgValueAndLabel.append('=');
			msgValueAndLabel.append((float)P.TARGET_VAL[paramIndex]);
			msgValueAndLabel.append('\n');
			msgValueAndLabel.append(createLabelMessage(paramIndex));
			return msgValueAndLabel.toString();
		}
		else {
			return "";
		}
	}
	
	/** The oscillator (1, 2) whose wave or spectrum display a parameter
	 * redraws in that oscillator's engine, 0 for none. */
	private static int waveformOscFor(int paramIndex) {
		final int osc = AdditiveOscillator.displayOscFor(paramIndex);
		if (osc == 0) {
			return 0;
		}
		final P.OscillatorMode mode = osc==1 ? P.VAL_OSC1_MODE : P.VAL_OSC2_MODE;
		final boolean wave = paramIndex==P.OSC1_WAVE || paramIndex==P.OSC2_WAVE || paramIndex==P.OSC1_WAVE_SET || paramIndex==P.OSC2_WAVE_SET;
		return mode==P.OscillatorMode.ADDITIVE || (mode==P.OscillatorMode.WAVETABLE && wave) ? osc : 0;
	}

	private String createLabelMessage(int paramIndex) {
		String path = P.OSC_PATH[paramIndex];
		if (path!=null) {
			StringBuilder msgLabel = new StringBuilder("/label");
			msgLabel.append(path);
			msgLabel.append('=');
			msgLabel.append(FancyParam.valueOf(paramIndex));
			msgLabel.append('\n');
			for (final int peer : FancyParam.labelPeers(paramIndex)) {
				// a sync / loop switch changes how these faders read (note values)
				msgLabel.append("/label").append(P.OSC_PATH[peer]).append('=').append(FancyParam.valueOf(peer)).append('\n');
			}
			if (paramIndex==P.GRAN1_DENSITY || paramIndex==P.GRAN2_DENSITY) {
				// where Width stops: the fader marks the rest of its travel (grainview.js)
				msgLabel.append("/osc/").append(paramIndex - P.GRAN1_DENSITY + 1).append("/gran/widthstop=")
						.append(GranularOscillator.widthStop(P.TARGET_VAL[paramIndex])).append('\n');
			}
			// special case for enums
			if (paramIndex==P.FILTER1_TYPE || paramIndex==P.FILTER2_TYPE || paramIndex==P.FILTER_PARALLEL || paramIndex==P.MOD_LFO_TYPE || paramIndex==P.OSC_MODE || paramIndex==P.OSC2_MODE) {
				msgLabel.append("/option");
				msgLabel.append(path);
				msgLabel.append('/');
				if (paramIndex==P.FILTER_PARALLEL) {
					msgLabel.append(P.VAL_FILTER_ROUTING);
				}
				else {
					msgLabel.append(FancyParam.valueOf(paramIndex));
				}
				msgLabel.append("=1\n");
				// the display of the oscillator that changed its engine
				if (paramIndex==P.OSC_MODE) {
					msgLabel.append(createLabelMessage(P.OSC1_WAVE));
				}
				else if (paramIndex==P.OSC2_MODE) {
					msgLabel.append(createLabelMessage(P.OSC2_WAVE));
				}
			}
			else if (waveformOscFor(paramIndex) > 0) {
				// Only the Table and Additive engines have a wave or spectrum
				// to send for the display over an oscillator's faders. VA's is
				// drawn in the browser from its fixed shapes, the Exciter's and
				// FM's (fm-wave.js) from their faders. The client clears the
				// display when its oscillator changes to one of those, so stale
				// pushes don't linger.
				final int oscNumber = waveformOscFor(paramIndex);
				final int[] values;
				if ((oscNumber==1 ? P.VAL_OSC1_MODE : P.VAL_OSC2_MODE)==P.OscillatorMode.WAVETABLE) {
					values = (oscNumber==1)?WaveTables.waveValues(50, P.VAL[P.OSC1_WAVE_SET], P.VAL[P.OSC1_WAVE]):WaveTables.waveValues(50, P.VAL[P.OSC2_WAVE_SET],  P.VAL[P.OSC2_WAVE]);
				}
				else {
					values = AdditiveOscillator.renderVolumes(oscNumber);
				}
				StringBuilder valuesOut = new StringBuilder();
				for (int i=0;i<values.length;i++) {
					if (i>0) { valuesOut.append(','); }
					valuesOut.append(values[i]);
				}
				msgLabel.append("/waveform/osc");
				msgLabel.append(oscNumber);
				msgLabel.append('=');
				msgLabel.append(valuesOut);
				msgLabel.append('\n');
			}
			return msgLabel.toString();
		}
		else {
			return "";
		}
	}

	@Override
	public void onMidiNoteMessage(ShortMessage msg, int command, int data1,
			int data2, long timeStamp) {
		if (P.HTTP_SEND_PERFORMACE_DATA) {
			StringBuffer wsmsg = new StringBuffer("/play/note/");
			wsmsg.append(data1);
			wsmsg.append('=');
			if (command==ShortMessage.NOTE_ON) {
				wsmsg.append('1');
			}
			else if (command==ShortMessage.NOTE_OFF) {
				wsmsg.append('0');
			}
			wsmsg.append('\n');
			sendToAll(wsmsg.toString());
		}
	}

	@Override
	public void onPedalUp() {
		if (P.HTTP_SEND_PERFORMACE_DATA)
			sendToAll("/play/sustain=0\n");
	}
	
	@Override
	public void onPedalDown() {
		if (P.HTTP_SEND_PERFORMACE_DATA)
			sendToAll("/play/sustain=1\n");
	}

	@Override
	public void onAllNotesOff(boolean soundOff) {
		// clears the key highlights of the on-screen keyboards
		if (P.HTTP_SEND_PERFORMACE_DATA)
			sendToAll("/play/allnotesoff=1\n");
	}

	@Override
	public void onPitchBend() {
		if (P.HTTP_SEND_PERFORMACE_DATA)
			sendToAll("/play/mod/pitchbend="+(P.VAL_RAW_MIDI[P.PITCH_BEND] / 16383d)+"\n");
	}
	
}
