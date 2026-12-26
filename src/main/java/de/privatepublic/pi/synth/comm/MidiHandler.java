package de.privatepublic.pi.synth.comm;

import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Timer;
import java.util.TimerTask;
import java.util.regex.Pattern;

import javax.sound.midi.InvalidMidiDataException;
import javax.sound.midi.MidiDevice;
import javax.sound.midi.MidiMessage;
import javax.sound.midi.MidiSystem;
import javax.sound.midi.MidiUnavailableException;
import javax.sound.midi.Receiver;
import javax.sound.midi.ShortMessage;
import javax.sound.midi.Transmitter;

import org.apache.commons.io.IOUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.FancyParam;
import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.SynthPiAudioClient;
import de.privatepublic.pi.synth.PresetHandler;
import de.privatepublic.pi.synth.DisplayDimmer;
import de.privatepublic.pi.synth.SynthPi;
import de.privatepublic.pi.synth.sync.ClockInput;

public class MidiHandler {

	private static final Logger log = LoggerFactory.getLogger(MidiHandler.class);
	public static MidiHandler INSTANCE;

	// -------------------------------------------------------------------------
	// Port configuration DTO — shared between MidiHandler and PresetHandler

	public static class PortConfig {
		public final String key;
		public final String name;
		public final String vendor;
		public boolean enabled;
		public int channel; // 0 = all channels, 1–16 = specific channel
		public boolean available; // runtime only, not persisted to disk

		public PortConfig(String key, String name, String vendor, boolean enabled, int channel) {
			this.key = withoutCard(key);
			this.name = withoutCard(name);
			this.vendor = vendor;
			this.enabled = enabled;
			this.channel = channel;
		}

		/** Stable key derived from device name + vendor (no unique OS-level ID in JavaSound). */
		public static String makeKey(MidiDevice.Info info) {
			String v = info.getVendor() != null ? info.getVendor().trim() : "";
			final String name = withoutCard(info.getName());
			return v.isEmpty() ? name : name + " [" + v + "]";
		}

		/**
		 * A port's name or key without the number of its ALSA card: Linux gives a USB
		 * keyboard another one from start to start ("Xkey37 [hw:0,0,0]", "[hw:2,0,0]"),
		 * and it is still the same keyboard. VirMIDI's card is pinned (setup-rtpmidi.sh).
		 */
		static String withoutCard(String name) {
			return name.startsWith("VirMIDI") ? name
					: ALSA_FIRST.matcher(ALSA_CARD.matcher(name).replaceFirst(" [$1]")).replaceFirst("");
		}

		/** The entry of a port seen for the first time: on, all channels, unless it is no controller. */
		static PortConfig firstSeen(MidiDevice.Info info) {
			return new PortConfig(makeKey(info), info.getName(),
					info.getVendor() != null ? info.getVendor().trim() : "", isController(info), 0);
		}

		/**
		 * False for ports that would play what no one played on a keyboard: Java's own
		 * sequencer, the Mac's IAC buses (other programs' MIDI), the VirMIDI ports of the
		 * Pi's network bridge (setup-rtpmidi.sh switches on the one it feeds) and a
		 * controller's second port for a DAW, whose buttons and faders send notes too;
		 * and for ALSA's "[default]", a second name of the first card's port.
		 */
		private static boolean isController(MidiDevice.Info info) {
			final String name = info.getName();
			final String vendor = info.getVendor() != null ? info.getVendor().trim() : "";
			return !name.equals("Real Time Sequencer")
					&& !vendor.equals("Apple Inc.")
					&& !name.startsWith("VirMIDI")
					&& !name.endsWith("[default]")
					&& !DAW_PORT.matcher(name).find();
		}

		/** " [hw:card,device,subdevice]", and what is left of it for a card's first port. */
		private static final Pattern ALSA_CARD = Pattern.compile(" \\[hw:\\d+,(\\d+,\\d+)\\]");
		private static final Pattern ALSA_FIRST = Pattern.compile(" \\[0,0\\]");
		private static final Pattern DAW_PORT = Pattern.compile("\\b(DAW|MCU|HUI)\\b", Pattern.CASE_INSENSITIVE);
	}

	/** Populated by PresetHandler.updateSettings() before MidiHandler.init() runs. */
	public static List<PortConfig> SAVED_PORT_CONFIGS = new ArrayList<>();

	// -------------------------------------------------------------------------

	public static void init() {
		INSTANCE = new MidiHandler();
	}

	public static void registerReceiver(IMidiNoteReceiver receiver) {
		if (!noteReceivers.contains(receiver)) {
			noteReceivers.add(receiver);
		}
	}

	public static void removeReceiver(IMidiNoteReceiver receiver) {
		noteReceivers.remove(receiver);
	}

	public static void registerReceiver(IPitchBendReceiver receiver) {
		if (!pitchbendReceivers.contains(receiver)) {
			pitchbendReceivers.add(receiver);
		}
	}

	public static void removeReceiver(IPitchBendReceiver receiver) {
		pitchbendReceivers.remove(receiver);
	}

	public static void sendPitchBendNotification() {
		for (IPitchBendReceiver rc : pitchbendReceivers) {
			rc.onPitchBend();
		}
	}

	private static List<IMidiNoteReceiver> noteReceivers = new ArrayList<>();
	private static List<IPitchBendReceiver> pitchbendReceivers = new ArrayList<>();
	public static Receiver s_receiver;

	/** The devices of the last scan, by key; null: scan again. */
	private volatile List<String> scannedDevices = null;
	private final Map<String, MidiDevice> openedDevices = new LinkedHashMap<>();
	private final Map<String, Transmitter> openedTransmitters = new LinkedHashMap<>();
	private final Map<String, PortReceiver> openedReceivers = new LinkedHashMap<>();
	private final Map<String, PortConfig> portConfigs = new LinkedHashMap<>();

	private boolean isLearnMode = false;
	private int learnParameterIndex = 0;
	private int param_selected = -1;

	private MidiHandler() {
		log.info("Initializing MIDI handler");
		s_receiver = new MidiInputFilter();

		for (PortConfig cfg : SAVED_PORT_CONFIGS) {
			// older files hold a port once per card number it had: on if it was on under any
			final PortConfig before = portConfigs.get(cfg.key);
			if (before == null || cfg.enabled && !before.enabled) portConfigs.put(cfg.key, cfg);
		}

		Timer timer = new Timer("MIDIWatcher", true);
		timer.schedule(new TimerTask() {
			@Override
			public void run() {
				MidiDevice.Info[] infos = MidiSystem.getMidiDeviceInfo();
				// by key, not by count: one controller may be swapped for another between two looks
				final List<String> found = new ArrayList<>();
				for (MidiDevice.Info info : infos) found.add(PortConfig.makeKey(info));
				if (found.equals(scannedDevices)) return;
				scannedDevices = found;
				log.info("MIDI device change. Scanning devices...");

				Set<String> currentKeys = new HashSet<>();
				for (MidiDevice.Info info : infos) {
					try {
						MidiDevice device = MidiSystem.getMidiDevice(info);
						if (device.getMaxTransmitters() == 0) continue;
						String key = PortConfig.makeKey(info);
						currentKeys.add(key);
						synchronized (MidiHandler.this) {
							if (!openedDevices.containsKey(key)) {
								PortConfig cfg = portConfigs.get(key);
								if (cfg == null) {
									cfg = PortConfig.firstSeen(info);
									portConfigs.put(key, cfg);
								}
								if (cfg.enabled) {
									openDevice(key, device);
								}
							}
						}
					} catch (MidiUnavailableException e) { /* skip */ }
				}

				synchronized (MidiHandler.this) {
					List<String> removed = new ArrayList<>();
					for (String key : openedDevices.keySet()) {
						if (!currentKeys.contains(key)) {
							removed.add(key);
						}
					}
					for (String key : removed) {
						closeDevice(key);
					}
				}
			}
		}, 0, 5000);
	}

	// Must be called with this monitor held.
	private void openDevice(String key, MidiDevice device) {
		try {
			int channel = portConfigs.containsKey(key) ? portConfigs.get(key).channel : 0;
			device.open();
			Transmitter trans = device.getTransmitter();
			final PortReceiver receiver = new PortReceiver(channel);
			trans.setReceiver(receiver);
			openedDevices.put(key, device);
			openedReceivers.put(key, receiver);
			openedTransmitters.put(key, trans);
			log.info("Opened MIDI device: {}", device.getDeviceInfo());
			SynthPi.uiMessage("MIDI device opened: " + device.getDeviceInfo());
		} catch (MidiUnavailableException | RuntimeException e) { // (thrown on, it would end the watcher)
			log.warn("Could not open MIDI device {}: {}", key, e.getMessage());
		}
	}

	// Must be called with this monitor held.
	private void closeDevice(String key) {
		Transmitter trans = openedTransmitters.remove(key);
		if (trans != null) {
			try { trans.close(); } catch (Exception e) { /* ignore */ }
		}
		final PortReceiver receiver = openedReceivers.remove(key);
		if (receiver != null) {
			ClockInput.releaseSource(receiver.id);
		}
		MidiDevice device = openedDevices.remove(key);
		if (device != null) {
			try { device.close(); } catch (Exception e) { /* ignore */ }
			log.info("Closed MIDI device: {}", key);
			SynthPi.uiMessage("MIDI device closed: " + key);
		}
	}

	/**
	 * Returns a merged list of saved port configs (with available flag) plus any
	 * currently detected devices that don't yet have a saved config entry.
	 * Called by PresetHandler.settingsJSONObject() to populate the UI.
	 */
	public List<PortConfig> getPortInfos() {
		// Build live device key set + info map (outside the lock; MidiSystem call can be slow).
		Set<String> liveKeys = new HashSet<>();
		Map<String, MidiDevice.Info> liveInfoByKey = new LinkedHashMap<>();
		MidiDevice.Info[] infos = MidiSystem.getMidiDeviceInfo();
		for (MidiDevice.Info info : infos) {
			try {
				MidiDevice device = MidiSystem.getMidiDevice(info);
				if (device.getMaxTransmitters() != 0) {
					String key = PortConfig.makeKey(info);
					liveKeys.add(key);
					liveInfoByKey.put(key, info);
				}
			} catch (MidiUnavailableException e) { /* skip */ }
		}

		List<PortConfig> result = new ArrayList<>();
		Set<String> savedKeys = new HashSet<>();
		synchronized (this) {
			for (PortConfig cfg : portConfigs.values()) {
				String name = cfg.name;
				String vendor = cfg.vendor;
				// Names are not round-tripped through the UI save, so a saved config may
				// have an empty name. Fill it from the live device when available; fall
				// back to the key (which encodes name+vendor) for disconnected ports.
				if (name == null || name.isEmpty()) {
					MidiDevice.Info liveInfo = liveInfoByKey.get(cfg.key);
					if (liveInfo != null) {
						name = liveInfo.getName();
						vendor = liveInfo.getVendor() != null ? liveInfo.getVendor().trim() : "";
					} else {
						name = cfg.key;
					}
				}
				PortConfig copy = new PortConfig(cfg.key, name, vendor, cfg.enabled, cfg.channel);
				copy.available = liveKeys.contains(cfg.key);
				result.add(copy);
				savedKeys.add(cfg.key);
			}
		}
		// Append newly detected devices not yet in saved configs.
		for (MidiDevice.Info info : infos) {
			String key = PortConfig.makeKey(info);
			if (savedKeys.contains(key) || !liveKeys.contains(key)) continue;
			PortConfig cfg = PortConfig.firstSeen(info);
			cfg.available = true;
			result.add(cfg);
			// a port's output twin has the same name and vendor (same key):
			// list it once, or the twin's unticked row overrides the tick on save
			savedKeys.add(key);
		}
		return result;
	}

	/**
	 * Applies a new port configuration received from the UI.
	 * Opens newly-enabled devices, closes newly-disabled ones. A port the page doesn't
	 * name was attached after its settings were opened, and stays as it is.
	 * Called by PresetHandler.updateSettings() at runtime (after init).
	 */
	public synchronized void applyPortConfig(List<PortConfig> configs) {
		for (PortConfig cfg : configs) {
			portConfigs.put(cfg.key, cfg);
		}

		Map<String, MidiDevice> available = new LinkedHashMap<>();
		MidiDevice.Info[] infos = MidiSystem.getMidiDeviceInfo();
		for (MidiDevice.Info info : infos) {
			try {
				MidiDevice device = MidiSystem.getMidiDevice(info);
				if (device.getMaxTransmitters() != 0) {
					available.put(PortConfig.makeKey(info), device);
				}
			} catch (MidiUnavailableException e) { /* skip */ }
		}

		for (PortConfig cfg : portConfigs.values()) {
			if (cfg.enabled && !openedDevices.containsKey(cfg.key) && available.containsKey(cfg.key)) {
				openDevice(cfg.key, available.get(cfg.key));
			} else if (!cfg.enabled && openedDevices.containsKey(cfg.key)) {
				closeDevice(cfg.key);
			} else if (cfg.enabled && openedReceivers.containsKey(cfg.key)) {
				openedReceivers.get(cfg.key).portChannel = cfg.channel;
			}
		}

		// Force the timer to re-scan on its next tick.
		scannedDevices = null;
	}

	/** The velocity of a note from the screen when it tells none. */
	public static final int SCREEN_VELOCITY = 96;

	public void sendNote(int number, boolean on) {
		sendNote(number, on ? SCREEN_VELOCITY : 0);
	}

	/** A note from the screen: velocity 1–127, 0 a note-off. */
	public void sendNote(int number, int velocity) {
		if (number < 0 || number > 127) return;
		final boolean on = velocity > 0;
		try {
			ShortMessage msg = new ShortMessage(on ? ShortMessage.NOTE_ON : ShortMessage.NOTE_OFF, P.MIDI_CHANNEL, number, on ? Math.min(127, velocity) : 96);
			s_receiver.send(msg, 0);
		} catch (InvalidMidiDataException e) {
			// can't happen with valid note numbers
		}
	}

	public void sendSustainPedal(boolean on) {
		try {
			ShortMessage msg = new ShortMessage(ShortMessage.CONTROL_CHANGE, P.MIDI_CHANNEL, 64, on ? 127 : 0);
			s_receiver.send(msg, 0);
		} catch (InvalidMidiDataException e) {
			// can't happen
		}
	}

	/** Panic (UI button): All Sound Off, then Reset All Controllers. */
	public void sendPanic() {
		try {
			s_receiver.send(new ShortMessage(ShortMessage.CONTROL_CHANGE, P.MIDI_CHANNEL, CC_ALL_SOUND_OFF, 0), 0);
			s_receiver.send(new ShortMessage(ShortMessage.CONTROL_CHANGE, P.MIDI_CHANNEL, CC_RESET_ALL_CONTROLLERS, 0), 0);
		} catch (InvalidMidiDataException e) {
			// can't happen
		}
	}

	/**
	 * CC 120–127. All Notes Off also releases notes held by the sustain pedal
	 * (the spec would keep them sounding): a lost pedal-up over the network
	 * should be cleared by it too, and DAWs send it on stop.
	 */
	private static void onChannelModeMessage(int cc) {
		switch (cc) {
		case CC_ALL_SOUND_OFF:
			allNotesOff(true);
			break;
		case CC_RESET_ALL_CONTROLLERS:
			P.resetPerformanceControllers();
			P.releasePressure();
			ControlMessageDispatcher.INSTANCE.update(P.MOD_WHEEL);
			releasePedal();
			break;
		case CC_LOCAL_CONTROL:
			break; // nothing local to switch
		default: // 123 All Notes Off; 124–127 omni / mono / poly imply it
			allNotesOff(false);
			break;
		}
	}

	private static void releasePedal() {
		if (P.PEDAL) {
			P.PEDAL = false;
			for (IMidiNoteReceiver rc : noteReceivers) {
				rc.onPedalUp();
			}
		}
	}

	private static void allNotesOff(boolean soundOff) {
		releasePedal();
		for (IMidiNoteReceiver rc : noteReceivers) {
			rc.onAllNotesOff(soundOff);
		}
	}

	public void seqLoopStart() { }
	public void seqLoopEnd() { }

	// -------------------------------------------------------------------------
	// Per-port channel filter — sits between a device's Transmitter and MidiInputFilter

	private static int nextPortId = 0;

	private class PortReceiver implements Receiver {
		private volatile int portChannel; // 0 = all, 1–16
		/** This port, as a clock source ({@link ClockInput}). */
		final int id = nextPortId++;

		PortReceiver(int portChannel) {
			this.portChannel = portChannel;
		}

		@Override
		public void send(MidiMessage msg, long timeStamp) {
			final long nanos = System.nanoTime();
			if (msg instanceof ShortMessage) {
				final ShortMessage sm = (ShortMessage) msg;
				final int status = sm.getStatus();
				if (status >= 0xF0) {
					// system messages carry no channel: getChannel() would read
					// the status' low nibble and drop them on filtered ports
					switch (status) {
					case 0xF8, 0xFA, 0xFB, 0xFC -> ClockInput.onRealtime(id, status, nanos);
					case 0xF2 -> ClockInput.onSongPosition(id, sm.getData1(), sm.getData2(), nanos);
					default -> { }
					}
					return;
				}
				if (portChannel != 0 && sm.getChannel() != portChannel - 1) {
					return;
				}
			}
			s_receiver.send(withPressureCurve(withVelocityCurve(msg)), timeStamp);
		}

		@Override
		public void close() { }
	}

	/** A note-on from a MIDI port with Settings' Velocity Curve applied
	 * (notes from the screen have a velocity chosen by eye and stay). */
	private static MidiMessage withVelocityCurve(final MidiMessage msg) {
		final P.VelocityCurve curve = P.VELOCITY_CURVE;
		if (curve == P.VelocityCurve.NORMAL || !(msg instanceof ShortMessage)) return msg;
		final ShortMessage sm = (ShortMessage) msg;
		if (sm.getCommand() != ShortMessage.NOTE_ON || sm.getData2() == 0) return msg;
		try {
			return new ShortMessage(ShortMessage.NOTE_ON, sm.getChannel(), sm.getData1(), curve.apply(sm.getData2()));
		} catch (InvalidMidiDataException e) {
			return msg; // can't happen
		}
	}

	/** Aftertouch from a MIDI port, the channel's or a key's, with Settings' Pressure Curve applied. */
	private static MidiMessage withPressureCurve(final MidiMessage msg) {
		final P.PressureCurve curve = P.PRESSURE_CURVE;
		if (curve == P.PressureCurve.NORMAL || !(msg instanceof ShortMessage)) return msg;
		final ShortMessage sm = (ShortMessage) msg;
		try {
			switch (sm.getCommand()) {
			case ShortMessage.CHANNEL_PRESSURE:
				return new ShortMessage(ShortMessage.CHANNEL_PRESSURE, sm.getChannel(), curve.apply(sm.getData1()), 0);
			case ShortMessage.POLY_PRESSURE:
				return new ShortMessage(ShortMessage.POLY_PRESSURE, sm.getChannel(), sm.getData1(), curve.apply(sm.getData2()));
			default:
				return msg;
			}
		} catch (InvalidMidiDataException e) {
			return msg; // can't happen
		}
	}

	// -------------------------------------------------------------------------
	// Core MIDI message handler (channel filtering is now done upstream in PortReceiver)

	private class MidiInputFilter implements Receiver {
		public void send(final MidiMessage msg, final long timeStamp) {
			if (msg instanceof ShortMessage) {
				final ShortMessage smsg = (ShortMessage) msg;
				int command = smsg.getCommand();
				if (command < 0xF0) {
					// channel voice messages only — clock / active sensing
					// must not keep the display awake
					DisplayDimmer.activity();
				}
				if (SynthPiAudioClient.isWarmingUp()) {
					return; // parameters belong to the JIT warm-up until it's done
				}
				final int data1 = smsg.getData1();
				final int data2 = smsg.getData2();
				if (command == ShortMessage.NOTE_ON || command == ShortMessage.NOTE_OFF) {
					if (command == ShortMessage.NOTE_ON && data2 == 0) {
						command = ShortMessage.NOTE_OFF;
					}
					for (IMidiNoteReceiver rc : noteReceivers) {
						rc.onMidiNoteMessage(smsg, command, data1, data2, timeStamp);
					}
				} else if (command == ShortMessage.CONTROL_CHANGE && data1 >= CC_ALL_SOUND_OFF) {
					// channel mode messages: never learnable, never a parameter
					onChannelModeMessage(data1);
				} else if (command == ShortMessage.CONTROL_CHANGE && (data1 == CC_BANK_SELECT || data1 == CC_BANK_SELECT_LSB)) {
					// Bank Select: never learnable, never a parameter; the
					// bank holds until the next program change (LSB ignored)
					if (data1 == CC_BANK_SELECT) {
						PresetHandler.selectBank(data2);
					}
				} else if (command == ShortMessage.CONTROL_CHANGE) {
					if (isLearnMode) {
						storeLearnedCCNumber(data1);
					}
					if (data1 == CC_PARAM_SELECT) {
						param_selected = CC_PARAM_MAP[Math.min(data2, CC_PARAM_MAP.length - 1)];
						ControlMessageDispatcher.INSTANCE.updateSelectedParam(param_selected);
					} else if (data1 == CC_PARAM_VALUE && param_selected >= 0) {
						P.setFromMIDI(param_selected, data2);
						ControlMessageDispatcher.INSTANCE.update(param_selected);
						ControlMessageDispatcher.INSTANCE.updateSelectedParam(param_selected);
					} else if (data1 == CC_EXPRESSION && INDEX_OF_MIDI_CC[data1] == P.UNUSED) {
						P.EXPRESSION = data2 / 127f;
					} else {
						P.setFromMIDI(INDEX_OF_MIDI_CC[data1], data2);
						if (data1 == CC_OSC2_DETUNE || data1 == CC_OSC2_DETUNE_FINE) {
							sendPitchBendNotification();
						}
						if (data1 == CC_SUSTAIN) {
							boolean old = P.PEDAL;
							P.PEDAL = data2 > 63;
							if (old && !P.PEDAL) {
								for (IMidiNoteReceiver rc : noteReceivers) {
									rc.onPedalUp();
								}
							}
							if (!old && P.PEDAL) {
								for (IMidiNoteReceiver rc : noteReceivers) {
									rc.onPedalDown();
								}
							}
						}
						if (data1 != CC_MOD_WHEEL || P.HTTP_SEND_PERFORMACE_DATA) {
							updateStatus(data1);
						}
					}
				} else if (command == ShortMessage.PITCH_BEND) {
					int val = (data1 + (data2 << 7)) - 8192;
					if (P.FIX_STRANGE_MIDI_PITCH_BEND) {
						val = (data1 + (data2 << 7));
						if (val > 8191) {
							val = val - 16384;
						}
					}
					final float amount = val / 8192f;
					P.VAL[P.PITCH_BEND] = Math.signum(amount) * (amount * amount);
					P.VAL_RAW_MIDI[P.PITCH_BEND] = val + 8192;
					P.PITCH_BEND_FACTOR = (float) (Math.pow(2d, (P.BEND_RANGE_CENTS * P.VAL[P.PITCH_BEND]) / P.OCTAVE_CENTS));
					sendPitchBendNotification();
				} else if (command == ShortMessage.PROGRAM_CHANGE) {
					log.debug("Program change to {}", data1);
					if (PresetHandler.loadPatchFromProgramNumber(data1)) {
						ControlMessageDispatcher.INSTANCE.updateAllParams();
					}
				} else if (command == ShortMessage.CHANNEL_PRESSURE) {
					P.CHANNEL_PRESSURE_TARGET = data1 / 127f;
				} else if (command == ShortMessage.POLY_PRESSURE) {
					for (IMidiNoteReceiver rc : noteReceivers) {
						rc.onKeyPressure(data1, data2 / 127f);
					}
				}
			}
		}

		public void close() { }

		private void updateStatus(int ccNumber) {
			final int index = INDEX_OF_MIDI_CC[ccNumber];
			if (index == P.OSC_1_2_MIX) { // the crossfade: no value of its own, it moved both levels
				ControlMessageDispatcher.INSTANCE.update(P.OSC1_LEVEL);
				ControlMessageDispatcher.INSTANCE.update(P.OSC2_LEVEL);
				return;
			}
			ControlMessageDispatcher.INSTANCE.update(index);
		}
	}


	private static final int CC_MOD_WHEEL = 1;
	private static final int CC_SUSTAIN = 64;
	// channel mode messages
	private static final int CC_BANK_SELECT = 0;
	private static final int CC_BANK_SELECT_LSB = 32;
	private static final int CC_ALL_SOUND_OFF = 120;
	private static final int CC_RESET_ALL_CONTROLLERS = 121;
	private static final int CC_LOCAL_CONTROL = 122;

	private static int CC_OSC2_DETUNE = -1;
	private static int CC_OSC2_DETUNE_FINE = -1;
	public static final int CC_OSC2_DETUNE_VALUE_RANGE = 127;

	/** Expression pedal, unless a parameter was learned on it. */
	private static final int CC_EXPRESSION = 11;

	public static int CC_PARAM_SELECT = 26;
	public static int CC_PARAM_VALUE = 27;
	private static final int[] CC_PARAM_MAP = new int[] {
		P.UNUSED,
		P.OSC_MODE,
		P.OSC1_WAVE,
		P.OSC1_WAVE_SET,
		P.OSC2_WAVE,
		P.OSC2_WAVE_SET,
		P.OSC1_LEVEL,
		P.OSC_NOISE_LEVEL,
		P.OSC2_TUNING,
		P.OSC2_TUNING_FINE,
		P.OSC2_LEVEL,
		P.OSC2_SYNC,
		P.OSC2_AM,
		P.OSC_GLIDE_RATE,
		P.OSC_MONO,

		P.FILTER_PARALLEL,
		P.FILTER_PARALLEL_MIX,

		P.FILTER1_ON,
		P.FILTER1_TRACK_KEYBOARD,
		P.FILTER1_FREQ,
		P.FILTER1_RESONANCE,
		P.FILTER1_TYPE,
		P.FILTER1_ENV_A,
		P.FILTER1_ENV_D,
		P.FILTER1_ENV_S,
		P.FILTER1_ENV_R,
		P.FILTER1_ENV_DEPTH,
		P.FILTER1_ENV_VELOCITY_SENS,
		P.FILTER1_ENV_LOOP,
		P.FILTER1_OVERLOAD,

		P.FILTER2_ON,
		P.FILTER2_TRACK_KEYBOARD,
		P.FILTER2_FREQ,
		P.FILTER2_RESONANCE,
		P.FILTER2_TYPE,
		P.FILTER2_ENV_A,
		P.FILTER2_ENV_D,
		P.FILTER2_ENV_S,
		P.FILTER2_ENV_R,
		P.FILTER2_ENV_DEPTH,
		P.FILTER2_ENV_VELOCITY_SENS,
		P.FILTER2_ENV_LOOP,
		P.FILTER2_OVERLOAD,

		P.MOD_RATE,
		P.MOD_AMOUNT_BASE,
		P.SLOT1_DEPTH,
		P.SLOT2_DEPTH,
		P.SLOT_FIRST + 12,
		P.SLOT_FIRST + 17,
		P.SLOT_FIRST + 22,
		P.SLOT_FIRST + 27,
		P.SLOT_FIRST + 32,
		P.MOD_LFO_TYPE,
		P.MOD_LFO_RESET,
		P.MOD_ENV1_A,
		P.MOD_ENV1_D,
		P.MOD_ENV1_S,
		P.MOD_ENV1_R,
		P.MOD_ENV1_LOOP,
		P.SLOT_FIRST + 37,
		P.SLOT_FIRST + 42,
		P.SLOT_FIRST + 47,
		P.SLOT_FIRST + 52,
		P.SLOT_FIRST + 57,

		P.AMP_ENV_A,
		P.AMP_ENV_D,
		P.AMP_ENV_S,
		P.AMP_ENV_R,
		P.AMP_ENV_VELOCITY_SENS,
		P.AMP_ENV_LOOP,
		P.OVERDRIVE,
		P.CHORUS_DEPTH,
		P.SPREAD,
		P.BASS_BOOSTER_LEVEL,
		P.DELAY_WET,
		P.DELAY_RATE,
		P.DELAY_FEEDBACK,
		P.REVERB_ONE_KNOB,
		P.VOLUME
	};

	private static final int[] INDEX_OF_MIDI_CC = new int[128];
	static {
		loadDefaultMappings(INDEX_OF_MIDI_CC);
	}

	/** settings.json: which defaults its mapping list started from. */
	public static final int DEFAULTS_VERSION = 2;

	/** The defaults before version 2 (2026-12-22), by CC. */
	private static final int[] DEFAULTS_1 = {
		0, 1, 0, 45, 0, 31, 0, 23, 18, 22, 8, 0, 29, 47, 38, 34, 4, 46, 16, 22, 39, 36, 62, 53,
		54, 60, 12, 13, 56, 55, 59, 393, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
		0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 7, 17, 14, 6, 15, 16, 3,
		61, 398, 26, 24, 25, 44, 0, 37, 5, 48, 27, 4, 49, 0, 66, 65, 46, 0, 0, 0, 0, 0, 0, 0,
		63, 64, 51, 52, 10, 11, 8, 13, 12, 50, 28, 9, 40, 41, 35, 43, 42, 33, 0, 0, 0, 82, 83,
		0, 32, 0 };

	/**
	 * A mapping list stored with older defaults: what was learned (differs from
	 * the old default) stays, everything else becomes today's default, unless
	 * its parameter was learned on another CC.
	 */
	public static void migrateMappings() {
		final int[] now = new int[INDEX_OF_MIDI_CC.length];
		loadDefaultMappings(now);
		final boolean[] kept = new boolean[now.length];
		final Set<Integer> learned = new HashSet<>();
		for (int cc = 0; cc < now.length; cc++) {
			kept[cc] = INDEX_OF_MIDI_CC[cc] != DEFAULTS_1[cc] && !isDefault1Moved(cc);
			if (kept[cc] && INDEX_OF_MIDI_CC[cc] != P.UNUSED) learned.add(INDEX_OF_MIDI_CC[cc]);
		}
		for (int cc = 0; cc < now.length; cc++) {
			if (!kept[cc]) INDEX_OF_MIDI_CC[cc] = learned.contains(now[cc]) ? P.UNUSED : now[cc];
		}
		findDetuneControllers();
		log.info("MIDI CC mapping moved to the new defaults, {} learned kept", learned.size());
	}

	/** The old default on a cell of the grid reads as a slot's depth or as nothing (PresetHandler.ccTarget). */
	private static boolean isDefault1Moved(final int cc) {
		return INDEX_OF_MIDI_CC[cc] == PresetHandler.ccTarget(-1, DEFAULTS_1[cc]);
	}

	/** Settings' Controller Assignments: forgets what was learned. */
	public static void resetMappings() {
		loadDefaultMappings(INDEX_OF_MIDI_CC);
		CC_PARAM_SELECT = 26;
		CC_PARAM_VALUE = 27;
		log.info("MIDI CC mapping back to the defaults");
	}

	/** after every change of the mapping: the CCs that retune OSC 2 */
	public static void findDetuneControllers() {
		CC_OSC2_DETUNE = CC_OSC2_DETUNE_FINE = -1;
		for (int cc = 0; cc < INDEX_OF_MIDI_CC.length; cc++) {
			if (INDEX_OF_MIDI_CC[cc] == P.OSC2_TUNING) CC_OSC2_DETUNE = cc;
			else if (INDEX_OF_MIDI_CC[cc] == P.OSC2_TUNING_FINE) CC_OSC2_DETUNE_FINE = cc;
		}
	}

	private static void loadDefaultMappings(final int[] map) {
		Arrays.fill(map, P.UNUSED);
		map[CC_MOD_WHEEL] = P.MOD_WHEEL;
		InputStream in = MidiHandler.class.getResourceAsStream("/midimaps/default.map");
		try {
			List<String> lines = IOUtils.readLines(in, "utf-8");
			for (String line : lines) {
				if (line.isBlank()) continue;
				if (line.startsWith("#")) {
					if (line.startsWith("##") && map == INDEX_OF_MIDI_CC) {
						log.info("Loading MIDI CC map: {}", line);
					}
				} else {
					String[] parts = line.split("=");
					try {
						if (parts.length == 2) {
							String key = parts[0].trim();
							int ccno = Integer.parseInt(parts[1].trim());
							Field f = P.class.getField(key);
							Class<?> t = f.getType();
							if (t == int.class) {
								int pindex = f.getInt(null);
								map[ccno] = pindex;
							} else {
								throw new Exception("Wrong parameter key error");
							}
						} else {
							throw new Exception("Line format error");
						}
					} catch (Exception e) {
						log.debug("Error reading line: \"{}\", {}", line, e.getMessage());
					}
				}
			}
		} catch (UncheckedIOException e) {
			log.error("Error loading midi parameter mapping - using basic default!");
		}
		if (map == INDEX_OF_MIDI_CC) findDetuneControllers();
	}

	public static int[] getMidiMappings() {
		return INDEX_OF_MIDI_CC;
	}

	public void stopLearnMode() {
		if (isLearnMode) {
			isLearnMode = false;
			log.info("MIDI learn mode stopped.");
		}
	}

	public void startLearnMode(String path) {
		int paramIndex = 0;
		for (int i = 0; i < P.PARAM_STORE_SIZE; i++) {
			if (path.equals(P.OSC_PATH[i])) {
				paramIndex = i;
				break;
			}
		}
		if (paramIndex > 0) {
			learnParameterIndex = paramIndex;
			isLearnMode = true;
			log.info("Started MIDI learning for {}", path);
		} else {
			if (path.equals("/option/midicontrol/select")) {
				learnParameterIndex = -1;
				isLearnMode = true;
				log.info("Started MIDI learning for {}", path);
			} else if (path.equals("/option/midicontrol/value")) {
				learnParameterIndex = -2;
				isLearnMode = true;
				log.info("Started MIDI learning for {}", path);
			} else {
				log.warn("No mapping found for path {} to MIDI learn.", path);
			}
		}
	}

	private void storeLearnedCCNumber(int ccNumber) {
		if (isLearnMode) {
			PresetHandler.saveSettingsSoon(); // (written once the last one is learned)
			if (ccNumber == CC_EXPRESSION) P.EXPRESSION = 1; // the pedal does something else from now on
			if (learnParameterIndex == -1 && CC_PARAM_SELECT != ccNumber) {
				CC_PARAM_SELECT = ccNumber;
				INDEX_OF_MIDI_CC[ccNumber] = P.UNUSED;
				SynthPi.uiMessage("Mapped MIDI CC#" + ccNumber + " to value select function.");
			} else if (learnParameterIndex == -2 && CC_PARAM_VALUE != ccNumber) {
				CC_PARAM_VALUE = ccNumber;
				INDEX_OF_MIDI_CC[ccNumber] = P.UNUSED;
				SynthPi.uiMessage("Mapped MIDI CC#" + ccNumber + " to value change function.");
			} else if (INDEX_OF_MIDI_CC[ccNumber] != learnParameterIndex) {
				for (int i = 0; i < INDEX_OF_MIDI_CC.length; i++) {
					if (INDEX_OF_MIDI_CC[i] == learnParameterIndex) {
						INDEX_OF_MIDI_CC[i] = P.UNUSED;
					}
				}
				INDEX_OF_MIDI_CC[ccNumber] = learnParameterIndex;
				findDetuneControllers();
				log.info("Learned MIDI CC #{}", ccNumber);
				SynthPi.uiMessage("Mapped MIDI CC#" + ccNumber + " to " + FancyParam.nameOf(learnParameterIndex));
			}
		} else {
			log.warn("Learn mode not correctly initialised.");
		}
	}
}
