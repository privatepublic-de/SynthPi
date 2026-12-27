package de.privatepublic.pi.synth.modules.fx;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import de.privatepublic.pi.synth.P;
import de.privatepublic.pi.synth.modules.mod.ModMatrix;

/**
 * The reverb Type Frost: Permafrost, a cloud of spectral snippets (Peter
 * Witzel's Axoloti object ambient/permafrost, BSD, ported; the port plays the
 * original's numbers, 52–88 dB null). Not a room: PaulStretch on the live
 * signal, about half a second behind it and without its attacks.
 *
 * <p>The input is analysed all the time into a memory of {@value #HIST}
 * spectra (34 s), one per hop of {@value #H} samples (171 ms). 17 half-octave
 * bands each play a snippet of their own out of it, nearly standing still, at
 * their own moment, length and place, and crossfade to another; a new, louder
 * sound makes a band drop its snippet for the present one. All of it is
 * resynthesised with random phases in {@value #N}-sample windows.
 *
 * <p>Controls: Size is the Memory (how far back the snippets come from, and
 * with it how long they are), Damping the tone, Width the spread, Shimmer
 * transposes some of the snippets ({@code REVERB_SHIMMER}), Freeze
 * ({@code REVERB_FREEZE}, a matrix target) stops the listening.
 *
 * <p><b>Threads:</b> one hop costs ~3.4 ms on the Pi 4B, more than two whole
 * 64-frame buffers, so the live engine and its warm-up have it worked out on
 * the thread "Frost" ({@link #WORK}; normal priority, 171 ms of time, 2 % of a
 * core): {@link #process} only records, plays back and, once a hop, hands over
 * a job. A hop that comes too late mutes the wet signal until the next one.
 * Offline tools work a hop out at once, so their renders are repeatable.
 */
public final class FrostReverb implements IProcessor, Clearable {

	private static final Logger log = LoggerFactory.getLogger(FrostReverb.class);
	private static final int N = 16384, H = N / 2, BINS = 5632, NB = 17, HIST = 200;
	/** Shimmer's intervals, equal tempered: none, an octave down, then an
	 * octave, a fifth, a minor seventh and a ninth above it (12, 19, 22, 26 st) */
	private static final int UNISON = 0, OCT_DOWN = 1, OCT_UP = 2;
	private static final float[] RATIO = { 1f, .5f, 2f, 2.9966142f, 3.5635949f, 4.4898482f };
	/** the same in bands of half an octave */
	private static final float[] BANDS_UP = { 0, -2f, 2f, 3.1666667f, 3.6666667f, 4.3333333f };
	/** fixed where the original has controls: how easily a band takes a new
	 * sound, how much the noise between partials is pushed down */
	private static final float FOLLOW = .6f, FOCUS = .5f;
	/** The synth's mix goes beyond 1 before the master volume; the wet signal saturates smoothly at 1 / GAIN. */
	private static final float GAIN = .25f;
	/** a band's energy below this is silence (−60 dB) */
	private static final float FLOOR = GAIN * GAIN;
	/** Freeze takes hold after this many hops with sound (1 s): a patch stored
	 * with Freeze on would else hold its empty memory, silent for good */
	private static final int HOLD_AFTER = 6;
	/** Freeze is on from here (its switch, or slots alone) */
	public static final float FREEZE_AT = .25f;

	private static final float[] SINE = new float[4097], WIN = new float[H];
	private static final int[] REV = new int[N];
	/** twiddles of every FFT stage behind each other: a stage of half length h at h … 2h−1 */
	private static final float[] TC = new float[N], TS = new float[N];
	static {
		for (int i = 0; i <= 4096; i++) SINE[i] = (float) Math.sin(i * 2 * Math.PI / 4096);
		for (int i = 0; i < H; i++) WIN[i] = (float) Math.sin((i + .5) * Math.PI / N);
		for (int i = 0; i < N; i++) REV[i] = Integer.reverse(i) >>> 18;
		for (int h = 1; h < N; h <<= 1) for (int k = 0; k < h; k++) {
			TC[h + k] = (float) Math.cos(Math.PI * k / h);
			TS[h + k] = (float) Math.sin(Math.PI * k / h);
		}
	}

	// ---- the audio thread's ----
	/** the last 2N input frames, and two hops of output: one playing, one being worked out */
	private final float[] ring = new float[4 * N];
	private final float[][] out = new float[2][2 * H];
	private final float[] wetL, wetR;
	private int pos, play;
	/** frames recorded since the last {@link #afterClear}, N at most */
	private int recorded;
	private float muteGain = 0;
	private boolean mute = true;
	/** counts up when everything is forgotten: a hop begun before is never heard */
	private int epoch;

	// ---- handed over with ready (volatile): written before it, read after it ----
	private int jobEnd, jobRecorded, jobEpoch, doneEpoch;
	private boolean jobFreeze;
	private volatile boolean ready = true;

	// ---- the worker's ----
	private final float hopSeconds;
	private final float[] re = new float[N], im = new float[N], mag = new float[BINS], tail = new float[2 * H];
	private final float[][] hist = new float[HIST][BINS], eb = new float[HIST][NB], shifted = new float[2][BINS];
	private final int[] edge = new int[NB + 1];

	private static final class Grain {
		int base; // the frame the snippet starts at
		int iv; // RATIO's index
		float off; // how far it has crept on, in frames
		float gl, gr;
		void set(final Grain g) { base = g.base; iv = g.iv; off = g.off; gl = g.gl; gr = g.gr; }
	}
	private static final class Band {
		final Grain cur = new Grain(), nxt = new Grain();
		float xf, xinc; // the crossfade cur → nxt; xinc 0: holding cur
		float hold; // hops until the next snippet
		int side;
	}
	private static final class Src {
		float[] a, b; float fr;
		void set(final Src s) { a = s.a; b = s.b; fr = s.fr; }
	}
	private final Band[] band = new Band[NB];
	private final Src s1 = new Src(), s2 = new Src();
	private int head, first, heard, seenEpoch, rng = 0x1234567;
	private float memory, grain, spread, shimmer, tone;

	/** @param background hops on the thread "Frost" (the live engine, its warm-up), else at once (offline tools) */
	public FrostReverb(final float sampleRate, final int maxBufferSize, final boolean background) {
		this.background = background;
		hopSeconds = H / sampleRate;
		wetL = new float[maxBufferSize];
		wetR = new float[maxBufferSize];
		edge[0] = 2; // no DC
		for (int b = 1; b <= NB; b++) edge[b] = Math.min(BINS - 1, (int) (60f * exp2((b - 1) * .5f) * (N / sampleRate)));
		for (int b = 0; b < NB; b++) {
			band[b] = new Band();
			band[b].side = (b & 1) != 0 ? 1 : -1;
		}
		if (background) startWorker();
	}

	// ---- the thread -------------------------------------------------------

	private final boolean background;
	private static final AtomicReference<FrostReverb> WORK = new AtomicReference<>();
	private static Thread worker;

	/** One for the warm-up and then the live engine, asleep unless a Frost
	 * plays. Started before the audio thread (SynthPiAudioClient): a thread
	 * takes on the scheduling of the one that starts it, and a hop at the
	 * audio threads' realtime priority would hold them up. */
	public static synchronized void startWorker() {
		if (worker != null) return;
		worker = new Thread(() -> {
			while (true) {
				final FrostReverb f = WORK.getAndSet(null);
				if (f == null) LockSupport.park();
				else f.hop();
			}
		}, "Frost");
		worker.setDaemon(true);
		worker.start();
	}

	/** the worker's (or, offline, the caller's): the job's frame into the memory, the next hop of output out of it */
	private void hop() {
		try {
			if (jobEpoch != seenEpoch) {
				seenEpoch = jobEpoch;
				first = head;
				heard = 0;
				Arrays.fill(tail, 0);
				for (final Band b : band) {
					b.cur.gl = b.cur.gr = b.nxt.gl = b.nxt.gr = 0;
					b.xf = b.xinc = b.hold = 0;
				}
			}
			final float size = P.VAL[P.REVERB_SIZE];
			memory = size;
			grain = .2f + .5f * size;
			spread = P.VAL[P.REVERB_WIDTH];
			shimmer = P.VALC[P.REVERB_SHIMMER];
			tone = .4f - P.VAL[P.REVERB_DAMP];
			final boolean hold = jobFreeze && heard >= HOLD_AFTER;
			if (!hold) analyse();
			schedule(hold);
			synthesise(out[1 - play]);
			doneEpoch = jobEpoch;
		} catch (final RuntimeException e) {
			log.error("Frost", e);
			doneEpoch = jobEpoch - 1; // not heard
		}
		ready = true;
	}

	/** Size → how far back the snippets come from, in seconds (Memory) */
	public static float memorySeconds(final float size) {
		return .17f * exp2(size * 6.3f);
	}

	private int rnd() { rng ^= rng << 13; rng ^= rng >>> 17; rng ^= rng << 5; return rng; }
	/** 0 … 1 */
	private float frnd() { return (rnd() >>> 8) * (1f / 16777216f); }
	private static float exp2(float x) {
		int i = (int) x; if (x < i) i--;
		final float t = (x - i) * .69314718f;
		return (1f + t * (1f + t * (.5f + t * (.16666667f + t * (.041666667f + t * .0083333333f))))) * Float.intBitsToFloat((i + 127) << 23);
	}
	private static float sq(float x) { return x * x; }
	private static float sqrt(float x) { return (float) Math.sqrt(x); }

	/** in place, unscaled; s −1 forward, +1 inverse */
	private void fft(final float s) {
		final float[] re = this.re, im = this.im;
		for (int i = 0; i < N; i++) {
			final int j = REV[i];
			if (j > i) { float t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t; }
		}
		for (int h = 1; h < N; h <<= 1) for (int i = 0; i < N; i += 2 * h) butterflies(re, im, i, h, s);
	}
	private static void butterflies(final float[] re, final float[] im, final int i, final int h, final float s) {
		for (int k = 0; k < h; k++) {
			final float wr = TC[h + k], wi = s * TS[h + k];
			final float br = re[i + h + k], bi = im[i + h + k], ar = re[i + k], ai = im[i + k];
			final float xr = br * wr - bi * wi, xi = br * wi + bi * wr;
			re[i + h + k] = ar - xr; im[i + h + k] = ai - xi;
			re[i + k] = ar + xr; im[i + k] = ai + xi;
		}
	}

	/** The job's window into the memory: left + j·right through one FFT;
	 * |X[k]|² + |X[N−k]|² = 2 (|L|² + |R|²), so a wide sound never cancels as
	 * its mono sum would. */
	private void analyse() {
		final int start = jobEnd - N, old = N - jobRecorded; // before that: forgotten
		for (int n = 0; n < N; n++) {
			final int i = ((start + n) & (2 * N - 1)) * 2;
			float w = n < old ? 0 : WIN[n < H ? n : N - 1 - n];
			w *= w * GAIN;
			re[n] = w * ring[i];
			im[n] = w * ring[i + 1];
		}
		fft(-1);
		mag[0] = 0;
		for (int k = 1; k < BINS; k++) mag[k] = sqrt(.25f * (sq(re[k]) + sq(im[k]) + sq(re[N - k]) + sq(im[N - k])));
		// Focus: bins that don't stand out of their ±12 neighbours (noise) are pushed down
		final float[] h = hist[head % HIST];
		final int R = 12;
		float sum = 0;
		for (int k = 0; k < R; k++) sum += mag[k];
		for (int k = 0; k < BINS; k++) {
			if (k + R < BINS) sum += mag[k + R];
			if (k - R - 1 >= 0) sum -= mag[k - R - 1];
			final float av = (sum > 0 ? sum : 0) * (1.6f / (2 * R + 1)) + 1e-6f;
			final float r = sq(mag[k] / av), g = r / (1f + r);
			h[k] = mag[k] * (1f - FOCUS + FOCUS * g * g);
		}
		float all = 0;
		for (int b = 0; b < NB; b++) {
			float e = 0;
			for (int k = edge[b]; k < edge[b + 1]; k++) e += sq(h[k]);
			eb[head % HIST][b] = e;
			all += e;
		}
		if (!(all < 1e20f)) { // NaN, ∞: this frame never happened, or it would come back for half a minute
			Arrays.fill(h, 0);
			Arrays.fill(eb[head % HIST], 0);
			all = 0;
		}
		if (all > FLOOR || heard > 0) heard = Math.min(heard + 1, HOLD_AFTER);
		head++;
	}

	private float energy(final Grain g, final int b) {
		int f = g.base + (int) g.off;
		if (f > head - 1) f = head - 1;
		if (f < first || f < head - HIST) return 0;
		return g.gl == 0 && g.gr == 0 ? 0 : srcEnergy(f, b, g.iv);
	}
	private float srcEnergy(final int f, final int b, final int iv) {
		final float p = b - BANDS_UP[iv];
		if (p < 0 || p > NB - 1) return 0;
		final int i = (int) p; final float fr = p - i;
		final float[] e = eb[f % HIST];
		return fr > 0 ? (1f - fr) * e[i] + fr * e[i + 1] : e[i];
	}
	private static float ramp(float x, float a, float b) { return x <= a ? 0 : x >= b ? 1 : (x - a) / (b - a); }

	private float level;
	/** Shimmer: right of the centre octaves over the first quarter, then fifths,
	 * sevenths and ninths join in, one a quarter; left of it octaves down. Each
	 * also fades in by its level: bands without a sound of their own pick again
	 * until they find a transposed one, so by chance alone it came on abruptly. */
	private int interval(final int b) {
		level = 1;
		final float sh = shimmer;
		if (sh < 0) {
			if (frnd() >= -.75f * sh || b < 1 || b + 2 >= NB) return UNISON;
			level = .2f + .8f * ramp(-sh, 0, .5f);
			return OCT_DOWN;
		}
		final float w0 = ramp(sh, 0, .25f), w1 = ramp(sh, .25f, .5f), w2 = .8f * ramp(sh, .5f, .75f), w3 = .8f * ramp(sh, .75f, 1f);
		if (frnd() >= .5f * w0 + .3f * ramp(sh, .25f, 1f)) return UNISON;
		float x = frnd() * (w0 + w1 + w2 + w3);
		int i = 0; float w = w0;
		if (x >= w0) { x -= w0; i = 1; w = w1; if (x >= w1) { x -= w1; i = 2; w = w2; if (x >= w2) { i = 3; w = w3; } } }
		final int iv = OCT_UP + i;
		if (b < 4 || b - BANDS_UP[iv] < 1f) return UNISON;
		level = .2f + .8f * w;
		return iv;
	}

	/** The next snippet: the present, or the best of three moments, leaning to
	 * the recent past. Taking the loudest skips the gaps between notes, so the
	 * cloud thins out only once the whole Memory is quiet. */
	private void pick(final int b, final boolean newest) {
		final Band B = band[b]; final Grain g = B.nxt;
		final int valid = head - first;
		g.gl = 0; g.gr = 0; g.off = 0; g.iv = 0; g.base = head - 1;
		if (valid < 1) return;
		g.iv = interval(b);
		if (!newest) {
			float reach = memorySeconds(memory) / hopSeconds;
			if (reach > valid - 1) reach = valid - 1;
			float best = -1;
			for (int c = 0; c < 3; c++) {
				final float r = frnd();
				int f = head - 1 - (int) (reach * r * sqrt(r) + .5f);
				if (f < first) f = first;
				final float e = srcEnergy(f, b, g.iv) * (1f - .5f * r);
				if (e > best) { best = e; g.base = f; }
			}
		}
		final float sp = spread;
		B.side = -B.side;
		float p = B.side * sp * (.35f + .6f * frnd());
		if (b < 3) p *= .2f;
		final float v = level * exp2((frnd() - .5f) * sp);
		g.gl = v * sqrt(1f - p); g.gr = v * sqrt(1f + p);
	}

	private void schedule(final boolean held) {
		final float dur = .35f * exp2(grain * 5f) / hopSeconds;
		final float thr = exp2((2f + 22f * (1f - FOLLOW)) * .33219281f); // dB as a power ratio
		for (int b = 0; b < NB; b++) {
			final Band B = band[b];
			B.cur.off += .12f; // inside a snippet time runs at an eighth
			B.nxt.off += .12f;
			if (B.xinc > 0) {
				B.xf += B.xinc;
				if (B.xf >= 1f) { B.cur.set(B.nxt); B.xf = 0; B.xinc = 0; }
			} else B.hold -= 1f;
			boolean jump = false;
			if (!held && head > first) {
				// in the band the snippet was taken from, or a transposed one would jump for ever
				final float now = srcEnergy(head - 1, b, B.cur.iv);
				final float have = energy(B.cur, b) * sq(1f - B.xf) + (B.xinc > 0 ? energy(B.nxt, b) * sq(B.xf) : 0);
				if (now > FLOOR && now > thr * have) jump = true;
			}
			if (jump) {
				if (B.xinc > 0 && B.xf > .5f) B.cur.set(B.nxt);
				pick(b, true);
				B.cur.set(B.nxt); B.xf = 0; B.xinc = 0;
				B.hold = dur * (.5f + .5f * frnd());
			} else if (B.xinc == 0 && B.hold <= 0) {
				final float d = dur * (.6f + .8f * frnd());
				pick(b, false);
				B.xf = 0; B.xinc = d > 2f ? 2f / d : 1f;
				B.hold = d * .5f;
				// a silent band must not sit through a long fade or hold: it would miss the next sound
				if (energy(B.cur, b) < FLOOR) B.xinc = 1f;
				if (energy(B.nxt, b) < FLOOR) B.hold = 0;
			}
		}
	}

	private boolean source(final Grain g, final Src s, final int b, final float[] tmp) {
		int f = g.base + (int) g.off;
		float fr = g.off - (int) g.off;
		if (f >= head - 1) { f = head - 1; fr = 0; }
		if ((g.gl == 0 && g.gr == 0) || f < first || f < head - HIST) return false;
		s.a = hist[f % HIST];
		s.b = fr > 0 ? hist[(f + 1) % HIST] : s.a;
		s.fr = fr;
		if (g.iv != UNISON) {
			transpose(s, RATIO[g.iv], edge[b], edge[b + 1], tmp);
			s.a = s.b = tmp; s.fr = 0;
		}
		return true;
	}

	/** Every spectral peak to ratio × its frequency at its own width: stretching
	 * the spectrum would widen the partials too and blur the higher intervals. */
	private static void transpose(final Src s, final float ratio, final int e0, final int e1, final float[] dst) {
		for (int k = e0; k < e1; k++) dst[k] = 0;
		final float inv = 1f / ratio, fr = s.fr;
		final float[] a = s.a, b = s.b;
		int i0 = (int) ((e0 - 3) * inv) - 1, i1 = (int) ((e1 + 3) * inv) + 2;
		if (i0 < 2) i0 = 2;
		if (i1 > BINS - 3) i1 = BINS - 3;
		for (int i = i0; i <= i1; i++) {
			final float m1 = a[i - 1] + fr * (b[i - 1] - a[i - 1]), m2 = a[i] + fr * (b[i] - a[i]), m3 = a[i + 1] + fr * (b[i + 1] - a[i + 1]);
			if (!(m2 > m1 && m2 >= m3)) continue;
			final float q = m1 - 2f * m2 + m3, d = .5f * (m1 - m3) / q;
			final int j = (int) ((i + d) * ratio - d + .5f) - 2;
			for (int o = 0; o < 5; o++) {
				final float m = a[i - 2 + o] + fr * (b[i - 2 + o] - a[i - 2 + o]);
				if (j + o >= e0 && j + o < e1 && m > dst[j + o]) dst[j + o] = m;
			}
		}
	}

	/** Two real signals out of one inverse FFT: Z = A + jB, A and B Hermitian. */
	private void synthesise(final float[] out) {
		java.util.Arrays.fill(re, 0); java.util.Arrays.fill(im, 0);
		final float tn = tone, sp = spread;
		for (int b = 0; b < NB; b++) {
			final Band B = band[b];
			final boolean has1 = source(B.cur, s1, b, shifted[0]);
			final boolean has2 = B.xinc > 0 && source(B.nxt, s2, b, shifted[1]);
			if (!has1 && !has2) continue;
			if (!has1) s1.set(s2);
			if (!has2) s2.set(s1);
			final float db = Math.min(12f, (b - 7) * tn * (tn < 0 ? 3f : 1.5f));
			final float g = 1.6329932f / N * exp2(db * .16609640f);
			final float x2 = has2 ? B.xf : 0, x1 = has1 ? 1f - B.xf : 0;
			final float l1 = g * x1 * B.cur.gl, r1 = g * x1 * B.cur.gr, l2 = g * x2 * B.nxt.gl, r2 = g * x2 * B.nxt.gr;
			final int width = (int) (sp * (b < 3 ? .15f : 1f) * 2048f);
			for (int k = edge[b]; k < edge[b + 1]; k++) {
				final float m1 = s1.a[k] + s1.fr * (s1.b[k] - s1.a[k]);
				final float m2 = has2 ? s2.a[k] + s2.fr * (s2.b[k] - s2.a[k]) : 0;
				final float ml = m1 * l1 + m2 * l2, mr = m1 * r1 + m2 * r2;
				final int r = rnd(), p1 = r & 4095;
				final int p2 = (p1 + ((((r >>> 12 & 4095) - 2048) * width) >> 11)) & 4095;
				final float ar = ml * SINE[(p1 + 1024) & 4095], ai = ml * SINE[p1], br = mr * SINE[(p2 + 1024) & 4095], bi = mr * SINE[p2];
				re[k] = ar - bi; im[k] = ai + br;
				re[N - k] = ar + bi; im[N - k] = br - ai;
			}
		}
		fft(1);
		final float up = 1f / GAIN;
		for (int n = 0; n < H; n++) {
			final float w = WIN[n], v = WIN[H - 1 - n];
			out[2 * n] = up * clip(tail[2 * n] + w * re[n]);
			out[2 * n + 1] = up * clip(tail[2 * n + 1] + w * im[n]);
			tail[2 * n] = v * re[n + H]; tail[2 * n + 1] = v * im[n + H];
		}
	}
	/** smooth saturation: random phases peak at 4 × RMS */
	private static float clip(float x) { return x / sqrt(1f + x * x); }

	// ---- the audio thread -------------------------------------------------

	@Override
	public void process(final int n, final float[][] buffers) {
		final float[] L = buffers[0], R = buffers[1], ring = this.ring;
		int i = 0;
		while (i < n) {
			final int at = pos & (H - 1), m = Math.min(n - i, H - at);
			final float[] o = out[play];
			final int w = pos * 2, r = at * 2;
			final float target = mute ? 0 : 1;
			for (int j = 0; j < m; j++) {
				ring[w + 2 * j] = L[i + j];
				ring[w + 2 * j + 1] = R[i + j];
				muteGain += (target - muteGain) * .01f;
				wetL[i + j] = muteGain * o[r + 2 * j];
				wetR[i + j] = muteGain * o[r + 2 * j + 1];
			}
			i += m;
			pos = (pos + m) & (2 * N - 1);
			recorded = Math.min(N, recorded + m);
			if ((pos & (H - 1)) == 0) nextHop();
		}
		// Amount with its matrix row, as the other reverbs' law
		final float a = ModMatrix.global01(P.VAL[P.REVERB_ONE_KNOB], ModMatrix.G_REVERB_AMOUNT);
		final float wet = a * a, dry = 1f - wet * .5f;
		for (i = 0; i < n; i++) {
			L[i] = L[i] * dry + wetL[i] * wet;
			R[i] = R[i] * dry + wetR[i] * wet;
		}
	}

	/** The hop worked out meanwhile plays, the next is handed over; not ready
	 * yet (or of before the last clearing): silence for a hop. */
	private void nextHop() {
		if (!ready) {
			mute = true;
			return;
		}
		play = 1 - play;
		mute = doneEpoch != epoch;
		jobEnd = pos;
		jobRecorded = recorded;
		jobEpoch = epoch;
		jobFreeze = ModMatrix.global01(P.VAL[P.REVERB_FREEZE], ModMatrix.G_REVERB_FREEZE) >= FREEZE_AT;
		ready = false;
		if (background) {
			WORK.set(this);
			LockSupport.unpark(worker);
		} else {
			hop();
		}
	}

	private static final float[][] NO_LINES = {};

	/** nothing to empty: 5 MB of memory are forgotten by a counter */
	@Override
	public float[][] lines() {
		return NO_LINES;
	}

	@Override
	public void afterClear() {
		epoch++;
		recorded = 0;
		muteGain = 0;
		mute = true;
	}
}
