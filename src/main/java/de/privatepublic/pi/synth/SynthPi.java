package de.privatepublic.pi.synth;

import java.awt.EventQueue;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.reflect.InvocationTargetException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Timer;
import java.util.TimerTask;
import java.util.Vector;

import org.apache.commons.cli.CommandLine;
import org.apache.commons.cli.CommandLineParser;
import org.apache.commons.cli.DefaultParser;
import org.apache.commons.cli.Option;
import org.apache.commons.cli.Options;
import org.apache.commons.cli.ParseException;
import org.apache.commons.cli.help.HelpFormatter;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.comm.ControlMessageDispatcher;
import de.privatepublic.pi.synth.comm.MidiHandler;
import de.privatepublic.pi.synth.modules.AnalogSynth;
import de.privatepublic.pi.synth.comm.web.JettyWebServerInterface;
import de.privatepublic.pi.synth.util.IOUtils;




public class SynthPi {

	static final Logger logger = LoggerFactory.getLogger(SynthPi.class);

	private static AppWindow window;
	private static boolean HEADLESS = false;
	private static String[] MAIN_ARGS = new String[0];

	public static void main(String[] args) {
		MAIN_ARGS = args;

		PresetHandler.loadSettings();
		parseCommandLine(args); // command line arguments overwrite local user settings
		
		if (!HEADLESS) {
			try {
				EventQueue.invokeAndWait(new Runnable() {
					public void run() {
						try {
							window = new AppWindow();
						} catch (Exception e) {
							logger.error("Error creating window", e);
						}
					}
				});
			} catch (InvocationTargetException | InterruptedException e1) {
				logger.error("Error creating window", e1);
			}
		}
		
		try {
			PresetHandler.loadRecentPatch();
			MidiHandler.init();
			SynthPiAudioClient.start();
			JettyWebServerInterface.init();
			if (window!=null) {
			Timer timer = new Timer("LoadWatch", true);
			timer.schedule(new TimerTask() {
				private float[] recent = new float[5];
				private int pos = 0;
				private int lastMissed = 0;
				private int missDecayTicks = 0;
				@Override
				public void run() {
					recent[pos] = SynthPiAudioClient.LOAD;
					window.setLoad(0.2f*(recent[0]+recent[1]+recent[2]+recent[3]+recent[4]));
					int missed = SynthPiAudioClient.MISSED_DEADLINES;
					if (missed != lastMissed) { missDecayTicks = 10; lastMissed = missed; }
					if (missDecayTicks > 0) missDecayTicks--;
					window.setJitter(missDecayTicks > 0);
					pos = ++pos%5;
				}}, 1000, 50);
			}
			else {
				// Headless (e.g. Raspberry Pi): log audio load and missed buffer
				// deadlines once a minute so buffer-size tuning can be judged
				// from the journal.
				Timer timer = new Timer("LoadLog", true);
				timer.schedule(new TimerTask() {
					private float sum = 0, peak = 0;
					private int samples = 0, lastMissed = 0, lastClipped = 0, tickClipped = 0, lastShed = 0, lastResyncs = 0;
					private long lastGcCount = 0, lastGcMillis = 0;
					@Override
					public void run() {
						// Clipping diagnostics: when output samples went over full scale (soft-clipped) during this
						// 100 ms tick, log each stage's peak and the time since the
						// last patch load; then reset the stage peaks.
						final int clipNow = SynthPiAudioClient.CLIPPED_SAMPLES;
						if (clipNow != tickClipped) {
							final StringBuilder sb = new StringBuilder();
							for (int s = 0; s < AnalogSynth.STAGE_NAMES.length; s++) {
								sb.append(AnalogSynth.STAGE_NAMES[s]).append('=')
									.append(String.format("%.2f", AnalogSynth.STAGE_PEAK[s])).append(' ');
							}
							logger.info("Over full scale {} samples (soft-clipped), {} ms after patch load; stage peaks {}",
									clipNow - tickClipped,
									(System.nanoTime() - P.LAST_PATCH_LOAD_NANOS) / 1000000, sb);
							tickClipped = clipNow;
						}
						java.util.Arrays.fill(AnalogSynth.STAGE_PEAK, 0f);
						final int resyncs = JavaSoundOutput.RESYNCS;
						if (resyncs != lastResyncs) {
							logger.info("Audio fell behind and resynced {} time(s) (total {})", resyncs - lastResyncs, resyncs);
							lastResyncs = resyncs;
						}
						final int shedNow = SynthPiAudioClient.SHED_VOICES;
						if (shedNow != lastShed) {
							logger.info("Overload guard faded out {} voice(s) (total {})", shedNow - lastShed, shedNow);
							lastShed = shedNow;
						}
						final float load = SynthPiAudioClient.LOAD;
						if (load > 1.5f) {
							logger.info("Audio overload {}% ({} ms after patch load)",
									Math.round(100 * load), (System.nanoTime() - P.LAST_PATCH_LOAD_NANOS) / 1000000);
						}
						sum += load;
						peak = Math.max(peak, load);
						if (++samples < 600) {
							return;
						}
						final int missed = SynthPiAudioClient.MISSED_DEADLINES;
						final int clipped = SynthPiAudioClient.CLIPPED_SAMPLES;
						final float outPeak = SynthPiAudioClient.OUT_PEAK;
						SynthPiAudioClient.OUT_PEAK = 0;
						long gcCount = 0, gcMillis = 0;
						for (java.lang.management.GarbageCollectorMXBean gc : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
							gcCount += Math.max(0, gc.getCollectionCount());
							gcMillis += Math.max(0, gc.getCollectionTime());
						}
						logger.info("GC: +{} collections, +{} ms", gcCount - lastGcCount, gcMillis - lastGcMillis);
						lastGcCount = gcCount;
						lastGcMillis = gcMillis;
						logger.info("Audio load avg {}% peak {}%, missed deadlines +{} (total {}), buffer {}, output peak {} dBFS, soft-clipped samples +{}",
								Math.round(100 * sum / samples), Math.round(100 * peak),
								missed - lastMissed, missed, P.SAMPLE_BUFFER_SIZE,
								outPeak > 0 ? String.format("%.1f", 20 * Math.log10(outPeak)) : "-inf",
								clipped - lastClipped);
						lastMissed = missed;
						lastClipped = clipped;
						sum = peak = 0;
						samples = 0;
					}}, 5000, 100);
			}
		} catch (Exception e1) {
			logger.error(e1.getMessage(),e1);
		}
		
		Runtime.getRuntime().addShutdownHook(new Thread() {
		    public void run() {
		    	PresetHandler.saveCurrentPatch();
		    	DisplayDimmer.shutdown();
		    	logger.info("Shutting down ...");
		    	SynthPiAudioClient.shutdownAudio();
		    }
		 });
		
	}

	private static List<String> queuedMessages = new Vector<String>();
	
	public static void uiMessage(final String message) {
		if (HEADLESS) {
			return;
		}
		if (window!=null) {
			while (queuedMessages.size()>0) {
				final String qmsg = queuedMessages.remove(0);
				EventQueue.invokeLater(new Runnable() {
			        public void run() {
		        		window.appendMessage("> "+qmsg+ "\n");
			        }
			    });
			}
			EventQueue.invokeLater(new Runnable() {
		        public void run() {
		        	window.appendMessage("> "+message+ "\n");
		        }
		    });
		}
		else {
			queuedMessages.add(message);
		}
	}
	
	/**
	 * Power off or reboot the machine (only with -allowshutdown). systemd then
	 * stops this process first, so the shutdown hook still saves recent.json.
	 */
	public static void systemShutdown(final boolean reboot) {
		if (!P.ALLOW_SHUTDOWN) {
			logger.warn("System {} requested, but -allowshutdown is not set", reboot ? "reboot" : "poweroff");
			return;
		}
		Thread t = new Thread(() -> {
			try {
				Thread.sleep(300); // let the /shuttingdown message reach clients
				final String action = reboot ? "reboot" : "poweroff";
				logger.info("System {} requested from the UI", action);
				Process p = new ProcessBuilder("sudo", "-n", "/usr/bin/systemctl", action).inheritIO().start();
				if (p.waitFor() != 0) {
					logger.error("'sudo -n systemctl {}' failed (exit {}); see raspi/setup.sh for the sudoers rule", action, p.exitValue());
				}
			} catch (Exception e) {
				logger.error("System shutdown failed", e);
			}
		}, "shutdown-thread");
		t.setDaemon(true);
		t.start();
	}

	/** The exit status that asks systemd for a restart (raspi/files/synthpi.service:
	 * RestartForceExitStatus; any non-zero status restarts with Restart=on-failure). */
	public static final int EXIT_RESTART = 75;

	/**
	 * Restart the synth (a new output device or buffer size). Under systemd
	 * (the Pi) it exits with {@link #EXIT_RESTART} and the service brings it
	 * back: a process started here would be killed with the service's cgroup,
	 * and an exit 0 counts as a stop. Elsewhere it starts itself again.
	 */
	public static void scheduleRestart() {
		Thread t = new Thread(() -> {
			try {
				Thread.sleep(300); // let the /restarting message reach clients
				if (System.getenv("INVOCATION_ID") != null) {
					logger.info("Restarting: exit {} for systemd", EXIT_RESTART);
					System.exit(EXIT_RESTART);
				}
				List<String> command = buildRestartCommand();
				logger.info("Restarting: {}", String.join(" ", command));
				new ProcessBuilder(command).inheritIO().start();
				Thread.sleep(100);
			} catch (Exception e) {
				logger.error("Restart failed", e);
			}
			System.exit(0);
		}, "restart-thread");
		t.setDaemon(true);
		t.start();
	}

	private static List<String> buildRestartCommand() throws URISyntaxException {
		String javaExe = ProcessHandle.current().info().command()
			.orElse(new File(System.getProperty("java.home"), "bin/java").getAbsolutePath());

		List<String> cmd = new ArrayList<>();
		cmd.add(javaExe);
		// preserve JVM flags but strip the JDWP debug agent — when launched from an
		// IDE it has suspend=y which would cause the restarted process to hang waiting
		// for a debugger connection that never comes
		for (String arg : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
			if (!arg.contains("jdwp") && !arg.contains("dt_socket") && !arg.contains("dt_shmem")) {
				cmd.add(arg);
			}
		}
		// detect fat-jar vs classpath launch
		File src = new File(SynthPi.class.getProtectionDomain().getCodeSource().getLocation().toURI());
		if (src.isFile() && src.getName().endsWith(".jar")) {
			cmd.add("-jar");
			cmd.add(src.getAbsolutePath());
		} else {
			cmd.add("-cp");
			cmd.add(ManagementFactory.getRuntimeMXBean().getClassPath());
			cmd.add(SynthPi.class.getName());
		}
		// without -audiobuffersize and -voicethreads: the saved settings (just changed) decide
		for (int i = 0; i < MAIN_ARGS.length; i++) {
			if (MAIN_ARGS[i].equals("-audiobuffersize") || MAIN_ARGS[i].equals("-voicethreads")) { i++; continue; }
			cmd.add(MAIN_ARGS[i]);
		}
		if (!cmd.contains("-disablebrowserstart")) {
			cmd.add("-disablebrowserstart");
		}
		return cmd;
	}

	private static void parseCommandLine(String[] args) {

		// create the command line parser
		CommandLineParser parser = new DefaultParser();

		// create the Options
		final String ARG_HELP = "help";
		final String ARG_MIDI_CHANNEL = "midich";
		final String ARG_PORT_HTTP = "httpport";
		final String ARG_MIDI_FILENAME = "midifile";
		final String ARG_PITCH_BEND_MODE = "pitchbendmode";
		final String ARG_DISABLE_WEB_CACHE = "disablewebcache";
		final String ARG_DISABLE_BROWSER_START = "disablebrowserstart";
		final String ARG_HEADLESS = "headless";
		final String ARG_USE_JACK_AUDIO_SERVER = "usejackaudioserver";
		final String ARG_AUDIO_BUFFER_SIZE = "audiobuffersize";
		final String ARG_OPEN_BROWSER_COMMAND = "openbrowsercmd";
		final String ARG_ADDITIVE_PARTIALS = "additivepartials";
		final String ARG_VOICE_THREADS = "voicethreads";
		final String ARG_LOW_BUDGET_ADDITIVE = "lowbudgetadditive"; // deprecated, ignored
		final String ARG_DIM_DISPLAY = "dimdisplay";
		final String ARG_ALLOW_SHUTDOWN = "allowshutdown";
		final String ARG_BACKLIGHT = "backlight";
		Options options = new Options();
		options.addOption(Option.builder(ARG_HELP).desc("Print this help message and exit").get());
		options.addOption(Option.builder(ARG_MIDI_CHANNEL).argName("channel").hasArg().desc("MIDI channel number (1-16, default 1)").get());
		options.addOption(Option.builder(ARG_PORT_HTTP).argName("port").hasArg().desc("Port number for the included web server (1024-65535, default "+P.PORT_HTTP+")").get());
		options.addOption(Option.builder(ARG_MIDI_FILENAME).argName("file").hasArg().desc("MIDI file to play in loop. Good for testing.").get());
		options.addOption(Option.builder(ARG_PITCH_BEND_MODE).argName("0/1").hasArg().desc("Set specific MIDI pitch bend mode. Try this if strange pitch bending effects occur; e.g. on Mac OS systems use 0.").get());
		options.addOption(Option.builder(ARG_DISABLE_WEB_CACHE).desc("(only for development)").get());
		options.addOption(Option.builder(ARG_DISABLE_BROWSER_START).desc("Don't start web browser on launch").get());
		options.addOption(Option.builder(ARG_HEADLESS).desc("Don't open user interface window").get());
		options.addOption(Option.builder(ARG_USE_JACK_AUDIO_SERVER).desc("Use JACK audio server for playback. Fails if JACK isn't installed and started.").get());
		options.addOption(Option.builder(ARG_ADDITIVE_PARTIALS).argName("count").hasArg().desc("Sine partials per additive oscillator (8-64, multiple of 4, default "+P.ADDITIVE_PARTIALS+"). More is brighter for low notes and costs CPU; patches sound different with another count.").get());
		options.addOption(Option.builder(ARG_LOW_BUDGET_ADDITIVE).desc("Deprecated, ignored (the additive oscillator's default fits the Raspberry Pi; see -"+ARG_ADDITIVE_PARTIALS+").").get());
		options.addOption(Option.builder(ARG_VOICE_THREADS).argName("1|2").hasArg().desc("Threads rendering the voices: 2 renders half of them on a second core (default "+P.VOICE_THREADS+" here: 2 on Linux with 4 cores or more).").get());
		options.addOption(Option.builder(ARG_AUDIO_BUFFER_SIZE).argName("size").hasArg().desc("Playback audio buffer size. Smaller values for less latency, higher values for fewer drop-outs and crackles (default: the Buffer Size in Settings)").get());
		options.addOption(Option.builder(ARG_OPEN_BROWSER_COMMAND).argName("cmd").hasArg().desc("Command line to open web browser.").get());
		options.addOption(Option.builder(ARG_DIM_DISPLAY).argName("seconds").hasArg().desc("Dim the display backlight (Linux sysfs, e.g. Raspberry Pi touchscreen) after this many seconds without MIDI or UI activity.").get());
		options.addOption(Option.builder(ARG_ALLOW_SHUTDOWN).desc("Let the web UI shut down or restart the machine (via 'sudo -n systemctl poweroff|reboot'; for a dedicated device like the Raspberry Pi kiosk).").get());
		options.addOption(Option.builder(ARG_BACKLIGHT).argName("dir").hasArg().desc("sysfs backlight directory for -"+ARG_DIM_DISPLAY+" (default: first entry in /sys/class/backlight).").get());
		try {
			CommandLine commandline = parser.parse(options, args);
			if (commandline.hasOption(ARG_HELP)) {
				try {
					HelpFormatter.builder().get().printHelp("java -jar SynthPi.jar", "", options, "", false);
				} catch (IOException e) {
					logger.error("Error printing help", e);
				}
				System.exit(0);
			}
			
			HEADLESS = commandline.hasOption(ARG_HEADLESS);
			
			if (commandline.hasOption(ARG_USE_JACK_AUDIO_SERVER)) {
				P.AUDIO_SYSTEM_NAME = "JACK";
			}
			
			if (commandline.hasOption(ARG_LOW_BUDGET_ADDITIVE)) {
				logger.warn("-{} is deprecated and ignored: additive uses {} partials, see -{}",
						ARG_LOW_BUDGET_ADDITIVE, P.ADDITIVE_PARTIALS, ARG_ADDITIVE_PARTIALS);
			}
			final Integer voiceThreads = getOptionInt(commandline, ARG_VOICE_THREADS, 1, 2);
			if (voiceThreads != null) P.VOICE_THREADS = voiceThreads;
			logger.info("Voices rendered on {} thread(s)", P.VOICE_THREADS);
			Integer partials = getOptionInt(commandline, ARG_ADDITIVE_PARTIALS, 8, 64);
			if (partials!=null) {
				P.ADDITIVE_PARTIALS = (partials + 3) & ~3;
			}
			logger.info("Additive oscillator: {} partials", P.ADDITIVE_PARTIALS);
			
			Integer bufferSize = getOptionInt(commandline, ARG_AUDIO_BUFFER_SIZE, 16, 4096);
			if (bufferSize!=null) {
				P.SAMPLE_BUFFER_SIZE = bufferSize;
			}
			
			JettyWebServerInterface.DISABLE_CACHING = commandline.hasOption(ARG_DISABLE_WEB_CACHE);
			JettyWebServerInterface.DISABLE_BROWSER_START = commandline.hasOption(ARG_DISABLE_BROWSER_START);
			
			Integer pitchBendMode = getOptionInt(commandline, ARG_PITCH_BEND_MODE, 0, 1);
			if (pitchBendMode!=null) {
				P.FIX_STRANGE_MIDI_PITCH_BEND = pitchBendMode==1;
			}
			
			Integer midiChannel = getOptionInt(commandline, ARG_MIDI_CHANNEL, 1, 16);
			if (midiChannel!=null) {
				P.MIDI_CHANNEL = midiChannel-1;
			}
			Integer httpPort = getOptionInt(commandline, ARG_PORT_HTTP, 1024, 65535);
			if (httpPort!=null) {
				P.PORT_HTTP = httpPort;
			}
			
			P.CUSTOM_BROWSER_COMMAND = commandline.getOptionValue(ARG_OPEN_BROWSER_COMMAND);
			
			P.ALLOW_SHUTDOWN = commandline.hasOption(ARG_ALLOW_SHUTDOWN);

			Integer dimSeconds = getOptionInt(commandline, ARG_DIM_DISPLAY, 1, 86400);
			if (dimSeconds!=null) {
				DisplayDimmer.init(dimSeconds, commandline.getOptionValue(ARG_BACKLIGHT));
				// the kiosk page shows its idle logo while the display is dimmed
				DisplayDimmer.setIdleListener(idle -> ControlMessageDispatcher.INSTANCE.sendToAll("/display/idle=" + (idle ? 1 : 0) + "\n"));
			}
			
			String midifile = commandline.getOptionValue(ARG_MIDI_FILENAME);
			logger.info("Configuration:");
			logger.info("  Audio system: {}", P.AUDIO_SYSTEM_NAME);
			logger.info("  Audio buffer size: {}", P.SAMPLE_BUFFER_SIZE);
			logger.info("  MIDI channel: {}", P.MIDI_CHANNEL+1);
			logger.info("  MIDI pitch bend mode: {}", P.FIX_STRANGE_MIDI_PITCH_BEND?0:1);
			if (midifile!=null) {
				P.MIDI_FILE_NAME = midifile;
				logger.info("  MIDI file to play: {}", P.MIDI_FILE_NAME);
			}
			logger.info("  Web interface: http://{}:{}", IOUtils.localV4InetAddressDisplayString(), P.PORT_HTTP);
			logger.info("  Start web browser: {}", JettyWebServerInterface.DISABLE_BROWSER_START?"no":"yes");
			if (HEADLESS) {
				logger.info("  Starting HEADLESS without ui window!");	
			}
			if (JettyWebServerInterface.DISABLE_CACHING) {
				logger.info("  Web caching disabled for development");
			}
			if (args.length>0) {
				uiMessage("Started with command line parameters: "+StringUtils.join(args, ' '));
			}
			
		} catch (ParseException e) {
			logger.error("Error parsing command line options", e);
			uiMessage("Error reading command line options: "+e.getMessage());
		}
		
	}
	
	
	private static Integer getOptionInt(CommandLine commandline, String optionKey, int min, int max) {
		if (commandline.hasOption(optionKey)) {
			try {
				Integer result = Integer.valueOf(commandline.getOptionValue(optionKey));
				if (result<min || result>max) {
					logger.debug("Argument value -{} out of range ({}-{})", optionKey, min, max);	
				}
				else {
					return result;
				}
			} catch (NumberFormatException e) {
				logger.debug("Wrong argument value: -{} {}", optionKey, commandline.getOptionValue(optionKey));
			}
		}
		return null;
	}
	
}
