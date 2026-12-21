package de.privatepublic.pi.synth.comm.web;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;
import org.json.JSONObject;

import de.privatepublic.pi.synth.SynthPiAudioClient;

/**
 * {@code GET /system/load}: the processor's temperature and the audio load for
 * Settings' System tab (settings.js), which asks every other second while it
 * is shown: {@code temp} (°C), {@code load} and {@code peak} (per cent of an
 * audio buffer's time spent rendering, the last second's mean and highest).
 * A value not known (yet) is left out.
 * <p>
 * {@link SynthPiAudioClient#LOAD} is one buffer's value, so a thread samples it,
 * only while someone asks.
 */
public final class SystemHttp {

	private SystemHttp() {}

	static final String PATH = "/system/load";
	/** Linux's processor sensor, in 1/1000 °C; -Dsynthpi.tempfile=<file> stands in for it (to try the UI on the Mac). */
	private static final Path SENSOR = Path.of(System.getProperty("synthpi.tempfile", "/sys/class/thermal/thermal_zone0/temp"));

	private static final int SAMPLE_MS = 20, WINDOW = 1000 / SAMPLE_MS;
	private static final long IDLE_NANOS = 5_000_000_000L;

	private static volatile long lastAsked;
	/** {mean, peak} of the last second, 0..1; null until one is measured. */
	private static volatile float[] measured;
	private static boolean sampling; // guarded by the class

	/** True where the temperature can be read (the Pi); the UI shows the row only there. */
	public static boolean isAvailable() {
		return Files.isReadable(SENSOR);
	}

	static void handle(Response response, Callback callback) {
		keepSampling();
		final JSONObject o = new JSONObject();
		try {
			o.put("temp", Math.round(Integer.parseInt(Files.readString(SENSOR).trim()) / 1000f));
		} catch (IOException | NumberFormatException e) {
			// no reading: left out
		}
		final float[] m = measured;
		if (m != null) {
			o.put("load", Math.round(100 * m[0])).put("peak", Math.round(100 * m[1]));
		}
		final byte[] bytes = o.toString().getBytes(StandardCharsets.UTF_8);
		response.getHeaders().put(HttpHeader.CONTENT_TYPE, "application/json");
		response.getHeaders().put(HttpHeader.CONTENT_LENGTH, bytes.length);
		response.getHeaders().put(HttpHeader.CACHE_CONTROL, "no-store");
		response.write(true, ByteBuffer.wrap(bytes), callback);
	}

	private static synchronized void keepSampling() {
		lastAsked = System.nanoTime();
		if (sampling) return;
		sampling = true;
		measured = null;
		final Thread t = new Thread(SystemHttp::sample, "LoadSampler");
		t.setDaemon(true);
		t.setPriority(Thread.MIN_PRIORITY);
		t.start();
	}

	private static synchronized boolean stopIfIdle() {
		if (System.nanoTime() - lastAsked < IDLE_NANOS) return false;
		sampling = false;
		return true;
	}

	private static void sample() {
		int samples = WINDOW / 4; // a first value soon, then a second's
		do {
			float sum = 0, peak = 0;
			for (int i = 0; i < samples; i++) {
				try {
					Thread.sleep(SAMPLE_MS);
				} catch (InterruptedException e) {
					// nobody interrupts it; take the sample
				}
				final float load = SynthPiAudioClient.LOAD;
				sum += load;
				peak = Math.max(peak, load);
			}
			measured = new float[] { sum / samples, peak };
			samples = WINDOW;
		} while (!stopIfIdle());
	}
}
