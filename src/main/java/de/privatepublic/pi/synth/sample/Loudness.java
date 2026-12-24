package de.privatepublic.pi.synth.sample;

/**
 * How loud a sample is, and where: the gain that brings it to the other
 * samples' loudness ({@link #boost}), and the level around any place in it,
 * which Granular's Even levels its grains by. Worked out from the file as
 * decoded, so the synth (at any rate), the patch migration and the
 * randomiser get the same numbers.
 * <p>
 * Never changed once built; the audio thread reads it.
 */
public final class Loudness {

	/** The RMS level (dB, the sample's peak at 0) a sample's loudest stretch is
	 * raised to. The bundled Voice is there by itself, the sample the engine's
	 * level was set with; louder ones stay as they are. */
	static final double TARGET_DB = -6.2;
	/** The most a sample is raised (dB): one that is all click keeps some of its headroom. */
	static final double BOOST_MAX_DB = 12;
	/** The stretch that counts, in seconds. Plain RMS, not weighted: grains
	 * play a sample at other pitches than its own. */
	private static final double STRETCH = .4;
	/** Seconds per block of the level map, about. */
	private static final double BLOCK = .01;
	/** The most Even raises a grain: +24 dB. */
	public static final double EVEN_MAX = 16;

	/** What the sample is scaled by, its peak at 1: 1 … 4. */
	public final float boost;
	/** Mean square of the loudest stretch, the peak at 1. */
	private final double loudest;
	/** [i]: the mean square of blocks 0 … i − 1, summed (the peak at 1); one guard at the end. */
	private final double[] sum;
	private final int blocks;
	private final double seconds;

	private Loudness(final double[] sum, final int blocks, final double seconds, final double loudest) {
		this.seconds = seconds;
		this.sum = sum;
		this.blocks = blocks;
		this.loudest = loudest;
		final double db = loudest > 1e-9 ? TARGET_DB - 10 * Math.log10(loudest) : 0; // silence stays silent
		boost = (float) Math.pow(10, Math.max(0, Math.min(BOOST_MAX_DB, db)) / 20);
	}

	public static Loudness of(final WavReader.Decoded d) {
		final float[] x = d.mono();
		double mean = 0;
		for (final float v : x) mean += v;
		mean /= Math.max(1, x.length);
		double peak = 1e-6;
		for (final float v : x) peak = Math.max(peak, Math.abs(v - mean));
		// blocks of equal length, so a place in the sample is a place in the map
		final int n = Math.max(1, (int) Math.round(x.length / (BLOCK * d.sampleRate())));
		final double[] sum = new double[n + 2];
		for (int b = 0; b < n; b++) {
			final int from = (int) ((long) x.length * b / n), to = (int) ((long) x.length * (b + 1) / n);
			double s = 0;
			for (int i = from; i < to; i++) s += (x[i] - mean) * (x[i] - mean);
			sum[b + 1] = sum[b] + (to > from ? s / (to - from) / (peak * peak) : 0);
		}
		sum[n + 1] = sum[n];
		final int w = Math.min(n, (int) Math.round(STRETCH / BLOCK));
		double loudest = 0;
		for (int b = 0; b + w <= n; b++) loudest = Math.max(loudest, (sum[b + w] - sum[b]) / w);
		return new Loudness(sum, n, Math.max(1, x.length) / (double) d.sampleRate(), loudest);
	}

	/** The summed power up to {@code at} (1: the sample's end), round and round. */
	private double upTo(final double at) {
		final double turns = Math.floor(at);
		final double b = (at - turns) * blocks;
		final int i = (int) b;
		return turns * sum[blocks] + sum[i] + (sum[i + 1] - sum[i]) * (b - i);
	}

	/**
	 * The mean square from {@code from} to {@code to} (shares of the sample,
	 * any two in order), its peak at 1; the sample as a loop.
	 */
	double power(final double from, final double to) {
		final double span = Math.max(to - from, 1e-9);
		return (upTo(from + span) - upTo(from)) / (span * blocks);
	}

	/** steps in which {@link #levelOver} follows a playhead whose grains Even levels */
	private static final int EVEN_STEPS = 16;

	/** {@link SampleLibrary#levelOf}. */
	double levelOver(final double position, final double run, final double width, final boolean once, final float even) {
		if (even > 0) {
			// grain after grain, each at its own gain
			double sum = 0;
			for (int i = 0; i < EVEN_STEPS; i++) {
				final double at = position + run / seconds * (i + .5) / EVEN_STEPS;
				if (once && !(at >= 0 && at < 1)) continue;
				final double to = Math.min(once ? 1 : Double.MAX_VALUE, at + width / seconds);
				final double g = evenGain(at, to, even);
				sum += power(at, to) * g * g;
			}
			return 10 * Math.log10(sum / EVEN_STEPS * boost * boost + 1e-9);
		}
		final double to = position + run / seconds;
		final double from = Math.min(position, to), end = Math.max(Math.max(position, to) + width / seconds, from + 1e-6);
		// a loop passed more than once is as loud as one round
		final double p = once
				? power(Math.max(0, Math.min(1, from)), Math.max(0, Math.min(1, end))) * (Math.min(1, end) - Math.max(0, from)) / (end - from)
				: power(from, Math.min(end, from + 1));
		return 10 * Math.log10(Math.max(0, p) * boost * boost + 1e-9);
	}

	/**
	 * Even's gain for a grain that reads from {@code from} to {@code to}
	 * (shares of the sample): at {@code even} 1 as loud as the sample's
	 * loudest stretch, at most {@link #EVEN_MAX}; at 0 exactly 1. Audio
	 * thread, once a grain, without a branch.
	 */
	public float evenGain(final double from, final double to, final float even) {
		final double p = Math.max(power(from, to), 1e-12);
		return (float) Math.pow(Math.min(EVEN_MAX, Math.sqrt(loudest / p)), even);
	}
}
