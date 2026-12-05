package de.privatepublic.pi.synth;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dims a Linux sysfs backlight (e.g. the Raspberry Pi 7" touchscreen) after a
 * period without user activity, and restores it on the next activity.
 * Activity = incoming MIDI channel messages or web UI messages.
 *
 * {@link #activity()} is cheap (one volatile write) and safe to call from the
 * MIDI and websocket threads; all file I/O happens on the dimmer's own thread.
 * Never call it from the audio thread.
 */
public final class DisplayDimmer {

	private static final Logger log = LoggerFactory.getLogger(DisplayDimmer.class);
	private static final float DIM_FRACTION = 0.1f;
	/** Turn the backlight on even without a "display ready" from the UI. */
	private static final long READY_FALLBACK_MILLIS = 60_000;

	private static volatile long lastActivity = System.currentTimeMillis();
	private static volatile boolean dimmed = false;
	/** Backlight was off at start (boot): keep it off until the UI is drawn. */
	private static volatile boolean waitingForReady = false;
	private static long startMillis;
	private static boolean enabled = false;
	private static long timeoutMillis;
	private static File brightnessFile;
	private static int brightLevel;
	private static int dimLevel;
	private static int maxLevel;
	/** User setting (settings.json "displaybrightness"), 5..100 %; -1 = unset. */
	private static volatile int brightnessPercent = -1;
	/** Default when unset: 59 % = 150 of 255, the boot level set by the udev rule. */
	public static final int DEFAULT_BRIGHTNESS_PERCENT = 59;
	private static ScheduledExecutorService executor;
	/** Told on the dimmer thread when the display dims (true) or wakes (false). */
	private static volatile Consumer<Boolean> idleListener;

	private DisplayDimmer() {}

	/**
	 * @param timeoutSeconds idle time before dimming; values <= 0 disable dimming
	 * @param backlightDir sysfs backlight directory, or null to use the first
	 *                     entry in /sys/class/backlight
	 */
	public static synchronized void init(int timeoutSeconds, String backlightDir) {
		if (timeoutSeconds <= 0 || enabled) {
			return;
		}
		File dir = backlightDir != null ? new File(backlightDir) : findBacklight();
		if (dir == null) {
			log.warn("Display dimming requested, but no backlight found in /sys/class/backlight");
			return;
		}
		brightnessFile = new File(dir, "brightness");
		try {
			int max = readInt(new File(dir, "max_brightness"));
			int current = readInt(brightnessFile);
			maxLevel = max;
			// never take over the current value: it may be the dimmed level if
			// the synth restarts while the display is dimmed
			brightLevel = levelForPercent(brightnessPercent > 0 ? brightnessPercent : DEFAULT_BRIGHTNESS_PERCENT);
			// raspi/setup.sh's udev rule switches the backlight off at boot so
			// the panel's power-up noise and the browser's empty white window
			// stay invisible; the kiosk page calls displayReady() once drawn.
			waitingForReady = current == 0;
			updateDimLevel();
		} catch (IOException | NumberFormatException e) {
			log.warn("Cannot read backlight at {}: {}", dir, e.getMessage());
			return;
		}
		if (!brightnessFile.canWrite()) {
			log.warn("Backlight {} is not writable — dimming disabled (needs udev rule, see raspi/setup.sh)", brightnessFile);
			return;
		}
		timeoutMillis = timeoutSeconds * 1000L;
		lastActivity = startMillis = System.currentTimeMillis();
		executor = Executors.newSingleThreadScheduledExecutor(r -> {
			Thread t = new Thread(r, "DisplayDimmer");
			t.setDaemon(true);
			return t;
		});
		executor.scheduleWithFixedDelay(DisplayDimmer::tick, 1, 1, TimeUnit.SECONDS);
		enabled = true;
		if (!waitingForReady) {
			executor.execute(() -> write(brightLevel));
		}
		log.info("Display dimming after {}s idle ({} → {} on {}){}", timeoutSeconds, brightLevel, dimLevel, brightnessFile,
				waitingForReady ? ", backlight off until the UI is ready" : "");
	}

	/**
	 * Listener for dim / wake (the kiosk page shows its idle logo while the
	 * display is dimmed). Called on the dimmer thread, never the audio thread.
	 */
	public static void setIdleListener(Consumer<Boolean> listener) {
		idleListener = listener;
	}

	/** True while the display is dimmed after the idle timeout. */
	public static boolean isIdle() {
		return enabled && dimmed && !waitingForReady;
	}

	private static void notifyIdle(boolean idle) {
		Consumer<Boolean> l = idleListener;
		if (l != null) {
			try {
				l.accept(idle);
			} catch (RuntimeException e) {
				log.warn("Idle listener failed: {}", e.getMessage());
			}
		}
	}

	/** True when a backlight is being controlled (Pi touchscreen). */
	public static boolean isAvailable() {
		return enabled;
	}

	/** Current "bright" level in percent (the settings value). */
	public static int getBrightnessPercent() {
		if (brightnessPercent > 0) {
			return brightnessPercent;
		}
		return DEFAULT_BRIGHTNESS_PERCENT;
	}

	/**
	 * Set the "bright" level from the settings (5..100 %). Applied right away
	 * unless the display is currently dimmed or still waiting for the UI; may be
	 * called before init() (settings load first).
	 */
	public static synchronized void setBrightnessPercent(int percent) {
		brightnessPercent = Math.max(5, Math.min(100, percent));
		if (enabled) {
			brightLevel = levelForPercent(brightnessPercent);
			updateDimLevel();
			executor.execute(() -> {
				if (!dimmed && !waitingForReady) {
					write(brightLevel);
				}
			});
			log.info("Display brightness {}% ({})", brightnessPercent, brightLevel);
		}
	}

	private static int levelForPercent(int percent) {
		return Math.max(1, Math.round(maxLevel * percent / 100f));
	}

	/** Dimmed level: 10 % of max, but always clearly below the bright level. */
	private static void updateDimLevel() {
		dimLevel = Math.max(1, Math.min(Math.round(maxLevel * DIM_FRACTION), brightLevel / 2));
	}

	/** The kiosk UI has finished drawing: switch the backlight on (boot only). */
	public static void displayReady() {
		lastActivity = System.currentTimeMillis();
		if (waitingForReady && enabled) {
			executor.execute(() -> turnOn("UI ready"));
		}
	}

	private static void turnOn(String reason) {
		if (waitingForReady) {
			waitingForReady = false;
			dimmed = false;
			lastActivity = System.currentTimeMillis();
			write(brightLevel);
			log.info("Backlight on ({})", reason);
		}
	}

	/** Mark user activity; wakes the display if it is dimmed. */
	public static void activity() {
		lastActivity = System.currentTimeMillis();
		if (dimmed && enabled && !waitingForReady) {
			executor.execute(DisplayDimmer::wake);
		}
	}

	/** Restore full brightness (used on shutdown). */
	public static void shutdown() {
		if (enabled) {
			executor.shutdownNow();
			write(brightLevel);
			dimmed = false;
			waitingForReady = false;
		}
	}

	private static void tick() {
		if (waitingForReady) {
			if (System.currentTimeMillis() - startMillis > READY_FALLBACK_MILLIS) {
				turnOn("no UI ready signal after " + READY_FALLBACK_MILLIS / 1000 + "s");
			}
			return;
		}
		if (!dimmed && System.currentTimeMillis() - lastActivity > timeoutMillis) {
			dimmed = true;
			write(dimLevel);
			notifyIdle(true);
		}
	}

	private static void wake() {
		if (dimmed) {
			dimmed = false;
			write(brightLevel);
			notifyIdle(false);
		}
	}

	private static void write(int level) {
		try {
			Files.writeString(brightnessFile.toPath(), Integer.toString(level));
		} catch (IOException e) {
			log.warn("Cannot set backlight: {}", e.getMessage());
		}
	}

	private static File findBacklight() {
		File[] dirs = new File("/sys/class/backlight").listFiles();
		return (dirs != null && dirs.length > 0) ? dirs[0] : null;
	}

	private static int readInt(File f) throws IOException {
		return Integer.parseInt(Files.readString(f.toPath(), StandardCharsets.US_ASCII).trim());
	}
}
