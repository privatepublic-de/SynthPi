package de.privatepublic.pi.synth.modules.osc;

import java.net.URL;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.util.IOUtils;

/**
 * Wave sets for the wavetable oscillator, built at startup from single-cycle
 * WAVs in {@code /audio/wt/<set>/} (AKWF, CC0; the vowels come from the
 * former Voices set; Fold is a sine through a wavefolder, made by
 * {@code tools/gen_fold_wavetables.py}).
 *
 * <p>Every frame (one source cycle) is read with an exact DFT, DC removed,
 * levelled (RMS {@link #TARGET_RMS}, peak at most {@link #PEAK_CEILING}, one
 * gain for all bands) and resynthesised once per pitch band. Bands are half an
 * octave wide; a band keeps the harmonics that stay below
 * {@code SR - ALIAS_FLOOR_HZ} at the band's top note, so anything that folds
 * back lands above {@link #ALIAS_FLOOR_HZ}. A band's table length is the next
 * power of two of 32 × its harmonic count (512..4096): non-harmonic residue
 * (interpolation + aliasing below 18 kHz) measured at −67 dB or lower for the
 * brightest frames, with a small cache footprint (the old 16k tables made the
 * oscillator cache-bound on the Pi 3B). Bands with the same harmonic count
 * share one array. Checked with ~/synthpi/bench/WTCheck.java.
 *
 * <p>Each table has {@code 2^n + 1} samples, the last equal to the first, so
 * the oscillator interpolates without wrapping.
 */
public class WaveTables {

	public static final String[] WAVE_SET_NAMES = {"Gap Saw", "Hollow", "Metal", "Octave", "FM", "Vowels", "Keys", "Fold"};
	public static final int WAVE_SET_COUNT = WAVE_SET_NAMES.length;

	/** Fold: 01..24_fold, fold depth rising, the last seven off centre. */
	private static final String[] FOLD_FILES = new String[24];
	static {
		for (int i = 0; i < FOLD_FILES.length; i++) FOLD_FILES[i] = String.format(java.util.Locale.ROOT, "%02d_fold", i + 1);
	}

	private static final String[] SET_DIRS = {"gapsaw", "hollow", "metal", "octave", "fm", "vowels", "keys", "fold"};
	/** Frames per set, in Wave-fader order (dull → bright, u → i for the vowels). */
	private static final String[][] SET_FILES = {
		{"01_gapsaw_0001", "02_gapsaw_0003", "03_gapsaw_0005", "04_gapsaw_0007", "05_gapsaw_0009", "06_gapsaw_0011",
			"07_gapsaw_0013", "08_gapsaw_0015", "09_gapsaw_0017", "10_gapsaw_0019", "11_gapsaw_0021", "12_gapsaw_0023",
			"13_gapsaw_0025", "14_gapsaw_0027", "15_gapsaw_0029", "16_gapsaw_0031"},
		{"01_1202", "02_1226", "03_0656", "04_overtone_0003", "05_0638", "06_1019", "07_0658", "08_0294", "09_0648", "10_0435"},
		{"01_0410", "02_1057", "03_raw_0019", "04_0736", "05_0595", "06_0448", "07_1287", "08_0816", "09_0593", "10_fmsynth_0026"},
		{"01_aguitar_0019", "02_0271", "03_0279", "04_0268", "05_distorted_0008", "06_1123", "07_0412", "08_0863", "09_0351", "10_0316"},
		{"01_fmsynth_0039", "02_fmsynth_0037", "03_fmsynth_0007", "04_fmsynth_0044", "05_fmsynth_0113", "06_fmsynth_0058",
			"07_fmsynth_0032", "08_fmsynth_0064", "09_fmsynth_0035", "10_fmsynth_0003", "11_fmsynth_0002", "12_fmsynth_0026"},
		{"01_u", "02_o", "03_a", "04_e", "05_i"},
		{"01_eorgan_0054", "02_epiano_0026", "03_clavinet_0010", "04_epiano_0035", "05_epiano_0005", "06_clavinet_0028",
			"07_clavinet_0031", "08_clavinet_0004", "09_clavinet_0009", "10_eorgan_0042"},
		FOLD_FILES,
	};

	static final float TARGET_RMS = 0.5f;
	static final float PEAK_CEILING = 1.25f;
	static final float ALIAS_FLOOR_HZ = 18000f;
	private static final float FIRST_BAND_TOP_HZ = (float) (27.5 * Math.sqrt(2));
	private static final int MAX_HARMONICS = 299;
	private static final int MIN_TABLE = 512, MAX_TABLE = 4096;
	/** Upper limit of the morph level compensation gain at the midpoint between two frames. */
	private static final float MAX_MORPH_GAIN = 2f;

	/** [set][frame][band] → table of 2^n+1 samples */
	public static float[][][][] TABLES;
	/** [set][frame pair]: midpoint level compensation, gain = 1 + c·w·(1−w) */
	public static float[][] MORPH_COMP;
	/** [set]: index of the last frame */
	public static int[] FRAME_MAX;
	/** band for an integer frequency 0..Nyquist */
	public static int[] BAND_FOR_HZ;
	public static float NYQUIST;
	public static float INV_SAMPLE_RATE;
	static int[] BAND_HARMONICS;

	public static void init() {
		final long t0 = System.nanoTime();
		final float sr = P.SAMPLE_RATE_HZ;
		NYQUIST = sr / 2;
		INV_SAMPLE_RATE = 1f / sr;
		final float limitHz = Math.max(NYQUIST, sr - ALIAS_FLOOR_HZ);
		int bands = 1;
		while (bandTop(bands - 1) < NYQUIST) bands++;
		BAND_HARMONICS = new int[bands];
		for (int b = 0; b < bands; b++) {
			BAND_HARMONICS[b] = Math.max(1, Math.min(MAX_HARMONICS, (int) (limitHz / bandTop(b))));
		}
		BAND_FOR_HZ = new int[(int) NYQUIST + 2];
		// index = (int)freq covers [f, f+1): pick the band whose top is above f+1,
		// so the folded-back alias floor never dips below ALIAS_FLOOR_HZ
		for (int f = 0, b = 0; f < BAND_FOR_HZ.length; f++) {
			while (b < bands - 1 && f + 1 > bandTop(b)) b++;
			BAND_FOR_HZ[f] = b;
		}
		TABLES = new float[WAVE_SET_COUNT][][][];
		MORPH_COMP = new float[WAVE_SET_COUNT][];
		FRAME_MAX = new int[WAVE_SET_COUNT];
		long floats = 0;
		for (int s = 0; s < WAVE_SET_COUNT; s++) {
			final int frames = SET_FILES[s].length;
			TABLES[s] = new float[frames][][];
			MORPH_COMP[s] = new float[frames - 1];
			FRAME_MAX[s] = frames - 1;
			double[] cosPrev = null, sinPrev = null;
			for (int fr = 0; fr < frames; fr++) {
				final String file = "/audio/wt/" + SET_DIRS[s] + "/" + SET_FILES[s][fr] + ".wav";
				final URL url = WaveTables.class.getResource(file);
				final float[] cycle = url == null ? null : IOUtils.readWavData(url);
				final double[][] spec;
				if (cycle == null || cycle.length < 8) {
					log.error("Missing or empty wave {}", file);
					spec = new double[][] {{0, 1}, {0, 0}}; // sine stand-in
				}
				else {
					spec = spectrum(cycle);
				}
				final double gain = level(spec);
				final int harmonics = spec[0].length - 1;
				for (int k = 1; k <= harmonics; k++) { spec[0][k] *= gain; spec[1][k] *= gain; }
				final float[][] perBand = new float[bands][];
				for (int b = 0; b < bands; b++) {
					final int h = Math.min(BAND_HARMONICS[b], harmonics);
					if (b > 0 && Math.min(BAND_HARMONICS[b - 1], harmonics) == h) {
						perBand[b] = perBand[b - 1];
						continue;
					}
					perBand[b] = synthesize(spec, h);
					floats += perBand[b].length;
				}
				TABLES[s][fr] = perBand;
				if (fr > 0) MORPH_COMP[s][fr - 1] = morphComp(cosPrev, sinPrev, spec[0], spec[1]);
				cosPrev = spec[0];
				sinPrev = spec[1];
			}
		}
		log.info("Built {} wave sets, {} bands, {} KB in {} ms", WAVE_SET_COUNT, bands, floats * 4 / 1024, (System.nanoTime() - t0) / 1000000);
	}

	static float bandTop(int band) {
		return (float) (FIRST_BAND_TOP_HZ * Math.pow(2, band * 0.5));
	}

	/** Band for a frequency in Hz; anything outside 0..Nyquist (or NaN) is clamped. */
	static int bandFor(final float freq) {
		return BAND_FOR_HZ[freq > 0 ? (freq < NYQUIST ? (int) freq : (int) NYQUIST) : 0];
	}

	/**
	 * Exact DFT of one cycle (any length): [0] = cosine, [1] = sine amplitudes,
	 * index = harmonic number, DC (index 0) dropped.
	 */
	static double[][] spectrum(final float[] x) {
		final int n = x.length;
		final int harmonics = Math.min(MAX_HARMONICS, n / 2 - 1);
		final double[] cos = new double[n], sin = new double[n];
		for (int j = 0; j < n; j++) {
			cos[j] = Math.cos(2 * Math.PI * j / n);
			sin[j] = Math.sin(2 * Math.PI * j / n);
		}
		final double[] a = new double[harmonics + 1], b = new double[harmonics + 1];
		for (int k = 1; k <= harmonics; k++) {
			double sa = 0, sb = 0;
			for (int t = 0, j = 0; t < n; t++, j += k) {
				if (j >= n) j %= n;
				sa += x[t] * cos[j];
				sb += x[t] * sin[j];
			}
			a[k] = 2 * sa / n;
			b[k] = 2 * sb / n;
		}
		return new double[][] {a, b};
	}

	/** Gain that brings the full-band cycle to TARGET_RMS without its peak passing PEAK_CEILING. */
	private static double level(final double[][] spec) {
		double e = 0;
		for (int k = 1; k < spec[0].length; k++) e += spec[0][k] * spec[0][k] + spec[1][k] * spec[1][k];
		if (e <= 0) return 1;
		final double rms = Math.sqrt(e / 2);
		final float[] full = synthesize(spec, spec[0].length - 1);
		float peak = 0;
		for (float v : full) peak = Math.max(peak, Math.abs(v));
		return Math.min(TARGET_RMS / rms, peak > 0 ? PEAK_CEILING / peak : Double.MAX_VALUE);
	}

	/** Table of the first {@code harmonics} harmonics, 2^n+1 samples. */
	private static float[] synthesize(final double[][] spec, final int harmonics) {
		int len = MIN_TABLE;
		while (len < 32 * harmonics && len < MAX_TABLE) len <<= 1;
		final double[] re = new double[len], im = new double[len];
		for (int k = 1; k <= harmonics && k < len / 2; k++) {
			// x[t] = a·cos + b·sin  ⇔  X[k] = (a − i·b)/2, X[len−k] = conj
			re[k] = spec[0][k] / 2;
			im[k] = -spec[1][k] / 2;
			re[len - k] = re[k];
			im[len - k] = -im[k];
		}
		fft(re, im, true);
		final float[] table = new float[len + 1];
		for (int t = 0; t < len; t++) table[t] = (float) re[t];
		table[len] = table[0];
		return table;
	}

	/**
	 * Morph compensation between two levelled frames: a linear crossfade of
	 * dissimilar spectra dips at the midpoint (down to −3 dB for unrelated ones).
	 * Returns c so that 1 + c·w·(1−w) restores the linearly interpolated RMS there.
	 */
	private static float morphComp(final double[] a1, final double[] b1, final double[] a2, final double[] b2) {
		final int n = Math.max(a1.length, a2.length);
		double e1 = 0, e2 = 0, em = 0;
		for (int k = 1; k < n; k++) {
			final double x1 = k < a1.length ? a1[k] : 0, y1 = k < b1.length ? b1[k] : 0;
			final double x2 = k < a2.length ? a2[k] : 0, y2 = k < b2.length ? b2[k] : 0;
			e1 += x1 * x1 + y1 * y1;
			e2 += x2 * x2 + y2 * y2;
			final double mx = (x1 + x2) / 2, my = (y1 + y2) / 2;
			em += mx * mx + my * my;
		}
		if (em <= 0) return 0;
		final double target = (Math.sqrt(e1) + Math.sqrt(e2)) / 2;
		final double g = Math.min(MAX_MORPH_GAIN, target / Math.sqrt(em));
		return (float) (4 * (g - 1));
	}

	/**
	 * Wave shape for the UI scope: {@code size} samples of the morphed frame,
	 * mapped to positive integers (the client autoscales; negatives mean bars).
	 */
	public static int[] waveValues(final int size, final float waveset, final float waveform) {
		final int s = setIndex(waveset);
		final float pos = framePos(s, waveform);
		final int wb = Math.min((int) pos, FRAME_MAX[s] - 1);
		final float wf = pos - wb;
		final float[] t1 = TABLES[s][wb][0], t2 = TABLES[s][wb + 1][0];
		final float comp = 1 + MORPH_COMP[s][wb] * wf * (1 - wf);
		final int len = t1.length - 1;
		final int[] result = new int[size];
		for (int i = 0; i < size; i++) {
			final int idx = (int) ((long) i * len / size);
			float v = (t1[idx] * (1 - wf) + t2[idx] * wf) * comp;
			v = Math.max(-1f, Math.min(1.5f, v));
			result[i] = Math.round((v + 1) * 18) + 1;
		}
		return result;
	}

	/** Points per frame in {@link #framesJson()}. */
	private static final int PICTURE_POINTS = 64;
	private static volatile byte[] framesJson;

	/**
	 * Every frame of every set for the UI's Wave Set picture, as JSON
	 * [set][frame][point], 100 = full scale. The sets never change, so it is
	 * built once, on the first request. Null until they are loaded.
	 */
	public static byte[] framesJson() {
		final float[][][][] tables = TABLES;
		if (framesJson == null && tables != null && tables[WAVE_SET_COUNT - 1] != null
				&& tables[WAVE_SET_COUNT - 1][FRAME_MAX[WAVE_SET_COUNT - 1]] != null) {
			final StringBuilder sb = new StringBuilder(1 << 15).append('[');
			for (int s = 0; s < WAVE_SET_COUNT; s++) {
				sb.append(s > 0 ? ",[" : "[");
				for (int fr = 0; fr < tables[s].length; fr++) {
					final float[] t = tables[s][fr][0];
					sb.append(fr > 0 ? ",[" : "[");
					for (int i = 0; i < PICTURE_POINTS; i++) {
						if (i > 0) sb.append(',');
						sb.append(Math.round(t[i * (t.length - 1) / PICTURE_POINTS] * 100));
					}
					sb.append(']');
				}
				sb.append(']');
			}
			framesJson = sb.append(']').toString().getBytes(java.nio.charset.StandardCharsets.US_ASCII);
		}
		return framesJson;
	}

	public static int setIndex(final float val) {
		final int s = (int) (val * WAVE_SET_COUNT);
		return s < 0 ? 0 : (s >= WAVE_SET_COUNT ? WAVE_SET_COUNT - 1 : s);
	}

	/**
	 * Wave 0..1 → frame position clamped to [0, frames−1]. Callers take
	 * {@code min((int)pos, last−1)} as the lower frame, so the top end
	 * crossfades fully into the last frame and two frames are always read.
	 */
	static float framePos(final int set, final float waveform) {
		final int max = FRAME_MAX[set];
		final float pos = waveform > 0 ? waveform * max : 0;
		return pos < max ? pos : max;
	}

	private static void fft(final double[] re, final double[] im, final boolean inverse) {
		final int n = re.length;
		for (int i = 1, j = 0; i < n; i++) {
			int bit = n >> 1;
			for (; (j & bit) != 0; bit >>= 1) j ^= bit;
			j ^= bit;
			if (i < j) {
				double t = re[i]; re[i] = re[j]; re[j] = t;
				t = im[i]; im[i] = im[j]; im[j] = t;
			}
		}
		for (int len = 2; len <= n; len <<= 1) {
			final double ang = 2 * Math.PI / len * (inverse ? 1 : -1);
			final double wRe = Math.cos(ang), wIm = Math.sin(ang);
			for (int i = 0; i < n; i += len) {
				double curRe = 1, curIm = 0;
				for (int j = 0; j < len / 2; j++) {
					final double uRe = re[i + j], uIm = im[i + j];
					final double vRe = re[i + j + len / 2] * curRe - im[i + j + len / 2] * curIm;
					final double vIm = re[i + j + len / 2] * curIm + im[i + j + len / 2] * curRe;
					re[i + j] = uRe + vRe; im[i + j] = uIm + vIm;
					re[i + j + len / 2] = uRe - vRe; im[i + j + len / 2] = uIm - vIm;
					final double nextRe = curRe * wRe - curIm * wIm;
					curIm = curRe * wIm + curIm * wRe;
					curRe = nextRe;
				}
			}
		}
	}

	private static final Logger log = LoggerFactory.getLogger(WaveTables.class);
}
