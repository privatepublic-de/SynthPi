package de.privatepublic.pi.synth;

import java.nio.FloatBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.locks.LockSupport;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.Mixer;
import javax.sound.sampled.SourceDataLine;

import org.jaudiolibs.audioservers.AudioClient;
import org.jaudiolibs.audioservers.AudioConfiguration;
import org.jaudiolibs.audioservers.AudioServer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The JavaSound output loop (output only, 16 bit little-endian). It replaces
 * JAudioLibs' JSAudioServer, whose "Estimated" pacing keeps an absolute
 * schedule (start + n · buffer time): after one stall longer than the
 * line's lead (a slow patch load, a GC pause) it stays behind that schedule
 * for good, never waits again and is paced by blocking writes instead. The
 * line then sits full (16 buffers, ~43 ms at 128 frames, 48 kHz) and the
 * callbacks come in bursts of a few buffers every ~11 ms, until a restart.
 *
 * This loop paces the same way (render, write, wait until the next buffer is
 * due) but when it falls more than {@link #MAX_LAG_BUFFERS} behind, the audio
 * that late is lost already (the line ran dry), so it moves its schedule to
 * now instead of racing to catch up into a full line.
 */
public class JavaSoundOutput implements AudioServer {

	private static final Logger log = LoggerFactory.getLogger(JavaSoundOutput.class);

	/** Line size in engine buffers (as JAudioLibs: 16, at most 16384 frames). */
	private static final int LINE_BUFFERS = 16;
	/** How far behind the schedule may fall and still be caught up. */
	private static final int MAX_LAG_BUFFERS = 4;
	/**
	 * Buffers kept queued in the line beyond the one being played (+5.3 ms
	 * latency at 128 frames). Without them one buffer rendered late (3.6 ms
	 * of 2.7 at a patch switch, Pi 3B) emptied the sound card. Then the JDK's
	 * write waits a fixed quarter of the line's length (10 ms) whenever the
	 * card can't take the whole buffer, the card ran empty again in each
	 * wait, and the output stuttered for ~250 ms (17 resyncs). Written at the
	 * start and again after every resync, by setting the schedule this far
	 * back: the loop renders them at once to catch up. Kept by steering the
	 * schedule towards it from the line's fill: paced by System.nanoTime
	 * alone, the Pi's card ran ~7 ppm faster and the cushion was gone after
	 * ~20 minutes (and a slower card would fill the line until write waits).
	 */
	private static final int CUSHION_BUFFERS = 2;
	/** The fill error is corrected by 1/2^this per buffer (~0.7 s at 128
	 * frames): the fill read after a write jitters by ±60 frames. */
	private static final int STEER_SHIFT = 8;

	/** Times the schedule was moved because the loop fell too far behind. */
	public static volatile int RESYNCS = 0;

	private final AudioConfiguration config;
	private final AudioClient client;
	private final String deviceName;
	private volatile boolean active = false;
	private volatile boolean stop = false;

	public JavaSoundOutput(AudioConfiguration config, AudioClient client, String deviceName) {
		this.config = config;
		this.client = client;
		this.deviceName = deviceName;
	}

	@Override
	public void run() throws Exception {
		final int frames = config.getMaxBufferSize();
		final int channels = config.getOutputChannelCount();
		final AudioFormat format = new AudioFormat(config.getSampleRate(), 16, channels, true, false);
		final SourceDataLine line = openLine(format, Math.min(frames * LINE_BUFFERS, 16384));
		final byte[] bytes = new byte[frames * format.getFrameSize()];
		final List<FloatBuffer> outputs = new ArrayList<>(channels);
		for (int c = 0; c < channels; c++) {
			outputs.add(FloatBuffer.allocate(frames));
		}
		final List<FloatBuffer> inputs = Collections.emptyList();
		final long bufferNs = (long) (frames * 1e9 / config.getSampleRate());
		final long maxLagNs = bufferNs * MAX_LAG_BUFFERS;
		final long earlyNs = bufferNs / 16;
		final long cushionNs = bufferNs * CUSHION_BUFFERS;
		final int frameSize = format.getFrameSize();
		final int lineFrames = line.getBufferSize() / frameSize;
		// queued right after a write: the cushion plus the buffer just written
		final int targetFrames = frames * (CUSHION_BUFFERS + 1);
		final double frameNs = 1e9 / config.getSampleRate();

		client.configure(config);
		active = true;
		try {
			line.start();
			long due = System.nanoTime() - cushionNs; // when the buffer being rendered is due
			while (!stop) {
				for (int c = 0; c < channels; c++) {
					outputs.get(c).clear(); // the engine writes with relative puts
				}
				if (!client.process(System.nanoTime(), inputs, outputs, frames)) {
					break;
				}
				interleave(outputs, channels, frames, bytes);
				line.write(bytes, 0, bytes.length);
				final int queued = lineFrames - line.available() / frameSize;
				// more queued than the cushion: render later; less: sooner
				due += bufferNs + ((long) ((queued - targetFrames) * frameNs) >> STEER_SHIFT);
				long ahead = due - System.nanoTime();
				// Too late to catch up: what was due is lost, start over from
				// now, the cushion behind. Without an if (behind = -1 or 0): the
				// first resync after a start took a branch C2 had never seen
				// taken and threw this loop's compiled code away just when the
				// audio was struggling.
				final long behind = (ahead + maxLagNs) >> 63;
				due -= (ahead + cushionNs) & behind;
				ahead &= ~behind; // nothing to wait for
				RESYNCS -= (int) behind;
				while (ahead > earlyNs) {
					if (ahead > 1000000) {
						LockSupport.parkNanos(500000);
					}
					else {
						Thread.yield();
					}
					ahead = due - System.nanoTime();
				}
			}
		}
		finally {
			active = false;
			line.stop();
			line.flush();
			line.close();
			client.shutdown();
		}
	}

	private SourceDataLine openLine(AudioFormat format, int lineFrames) throws Exception {
		final DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
		SourceDataLine line = null;
		if (deviceName != null && !deviceName.isEmpty()) {
			for (Mixer.Info mi : AudioSystem.getMixerInfo()) {
				final Mixer mixer = AudioSystem.getMixer(mi);
				if (deviceName.equals(mi.getName()) && mixer.isLineSupported(info)) {
					line = (SourceDataLine) mixer.getLine(info);
					log.info("Using audio device: {}", mi.getName());
					break;
				}
			}
			if (line == null) {
				log.warn("Audio device '{}' not found, using default", deviceName);
			}
		}
		if (line == null) {
			line = (SourceDataLine) AudioSystem.getLine(info);
		}
		line.open(format, lineFrames * format.getFrameSize());
		log.info("JavaSound line open: {}, {} frames ({} requested)", format,
				line.getBufferSize() / format.getFrameSize(), lineFrames);
		return line;
	}

	/** Float channels to interleaved 16 bit little-endian, clamped. */
	private static void interleave(List<FloatBuffer> outputs, int channels, int frames, byte[] bytes) {
		for (int c = 0; c < channels; c++) {
			final FloatBuffer out = outputs.get(c);
			int b = c * 2;
			final int step = channels * 2;
			for (int i = 0; i < frames; i++) {
				float v = out.get(i);
				if (v > 1f) v = 1f;
				else if (v < -1f) v = -1f;
				final int s = (int) (v * 32767f);
				bytes[b] = (byte) s;
				bytes[b + 1] = (byte) (s >> 8);
				b += step;
			}
		}
	}

	@Override
	public AudioConfiguration getAudioContext() {
		return config;
	}

	@Override
	public boolean isActive() {
		return active;
	}

	@Override
	public void shutdown() {
		stop = true;
	}
}
