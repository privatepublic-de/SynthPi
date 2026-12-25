package de.privatepublic.pi.synth.modules.osc;

import de.privatepublic.pi.synth.P;

/**
 * Granular's other source, OSC 2 only ({@link P#GRAN2_SOURCE}): OSC 1's raw
 * signal, recorded per voice into a circular buffer that the grains read
 * (design and measurements in patches/GRANLIVE.md).
 * <p>
 * Movement is the playhead's speed through the recording, as with a sample:
 * from {@link #FOLLOW} up it follows the input and Position is how far behind
 * it the grains start; slower, it plays the note stretched, at 0 it stands
 * still (frozen), left of it it runs back, and Position is a place from the
 * note's start. A note slowed down in the middle goes on from where it was,
 * Position still measuring back from there. The recording runs while a note
 * follows and in any case through its first {@link #KEEP_S}, then it stands
 * still, so nothing the grains read is overwritten.
 * <p>
 * Reverse is the share of grains that read backwards. Feedback puts the grains'
 * sum back into the recording, one control chunk late, through a DC blocker,
 * a lowpass and a soft limit, so each pass is transposed again.
 * <p>
 * A grain's start moves by under one of OSC 1's cycles (from its sync marks),
 * so that grains add up in step at the transposed pitch. What came back
 * through the feedback has that cycle only at whole octaves up: with Feedback a
 * grain therefore starts some whole cycles earlier or later, where the
 * recording goes on best from what the grains have just played ({@link #fit}).
 * <p>
 * Audio thread: one per voice, allocated with it and never cleared (reads are
 * kept to what the note has recorded), no locks. What happens only now and
 * then in a note (the writer stopping, the first, shorter grains, a grain
 * that has to wait) is done without an if, or C2 would throw the code away
 * the first time play gets there.
 */
final class LiveGrains {

	/** what a note keeps when it doesn't follow, and Position's reach */
	static final float KEEP_S = 2.5f;
	/** the playhead follows the input from this speed up */
	static final float FOLLOW = .95f;
	static final float FEEDBACK_MAX = 1.2f;

	/** frames behind the input, or from the note's start: 0 to 2.5 s, squared */
	static float positionFrames(final float v) {
		return v * v * KEEP_S * P.SAMPLE_RATE_HZ;
	}

	private static final int N = 1 << 17, GUARD = 512, LEVELS = 3;
	/** a grain's fastest step (+24 st): the third octave level reads it at 1 */
	private static final float RATE_MAX = 4f;
	/** frames of level 0 that a level's newest frames lag behind the writer, with the cubic's */
	private static final int[] MARGIN = { 3, 24, 64 };
	private static final int MARK_SHIFT = 6, MARKS = N >> MARK_SHIFT;
	/** the recording's fade where it stops and goes on: 5 ms */
	private static final float REC_STEP = 1f / 240f;
	private static final int FB = 64, FB_LATE = P.CONTROL_BUFFER_SIZE;
	/** the shortest grain worth starting, frames */
	private static final float LEN_MIN = 240f;
	/** Live grains lie in step and OSC 1 isn't a sample at its loudest: with
	 * this they are about as loud as OSC 1 at the same level. */
	private static final float LIVE_GAIN = .64f;

	/** the half-band filter between two octave levels: its centre is ½, the odd taps 1, 3 … 15, the even ones 0 */
	private static final float[] HALF = new float[8];
	static {
		double s = 0;
		for (int i = 0; i < 8; i++) {
			final int m = 2 * i + 1;
			final double w = .42 + .5 * Math.cos(Math.PI * m / 15.5) + .08 * Math.cos(2 * Math.PI * m / 15.5);
			HALF[i] = (float) (Math.sin(Math.PI * m / 2) / (Math.PI * m) * w);
			s += 2 * HALF[i];
		}
		for (int i = 0; i < 8; i++) HALF[i] *= (float) (.5 / s);
	}

	private static final int GRAINS = GranularOscillator.GRAINS, WIN = GranularOscillator.WIN_SIZE;

	// the recording: octave levels, and per 64 frames how long ago OSC 1's cycle began and how long it is
	private final float[][] tape = new float[LEVELS][];
	private final float[] markAge = new float[MARKS], markPer = new float[MARKS];
	private long wp = N;             // frames written, ever: the frame to write next
	private long done1 = N / 2, done2 = N / 4; // the octave levels' next frames
	private long start = N;          // the note's first frame
	private float rec = 1;           // the recording's gain, 0 = standing still
	private double mark = 0;         // OSC 1's last cycle start
	private float per = 0;           // its cycle in frames, 0 not known yet
	private int marks = 0;

	private double head = 0;         // the playhead, a frame of the recording
	private boolean followed = false; // the note followed the input: Position measures back
	private float vph = 0;           // the cycle at the grains' pitch
	private float wait = 0, gainPrev = 0, gainKnown = 0;
	private int next = 0, rnd;

	// the feedback: the grains' sum, FB_LATE frames late
	private final float[] fb = new float[FB];
	private int fbAt = 0;
	private float dcX = 0, dcY = 0, lp = 0;
	/** The loop's soft limit bends from about here: at 1 a pass lost 2 to 3 dB
	 * to it, and the passes after it more. */
	private static final float KNEE = 2f;

	// what the grains have played, for the start that fits it
	private static final int PAST = 2048, FIT_POINTS = 32, FIT_STEP = 31, FIT_CYCLES = 8, FIT_REACH = 4096;
	private final float[] past = new float[PAST];
	private int pastAt = 0;

	// the grains, and one more slot (GRAINS) that takes a start that has to wait and never plays
	private final boolean[] on = new boolean[GRAINS + 1];
	private final double[] pos = new double[GRAINS + 1];
	private final float[] step = new float[GRAINS + 1], ph = new float[GRAINS + 1], phInc = new float[GRAINS + 1], left = new float[GRAINS + 1];
	private final int[] level = new int[GRAINS + 1];
	private final float[] acc = new float[P.CONTROL_BUFFER_SIZE];

	/** For the picture, written once per chunk and read by the view timer
	 * ({@link GranularOscillator#view}): where grains start, a share of the
	 * line of 2.5 s (−1: nothing starts), and where each grain reads. */
	volatile float viewStart = -1;
	private final float[] viewAt = new float[GRAINS];
	/** the line's right end, a step inside the picture (ModView.HEAD_STEPS) */
	private static final float VIEW_END = .997f;

	/** the largest value written, for the checks (tools.GrainCheck) */
	float peak = 0;

	LiveGrains(final int seed) {
		rnd = seed | 1;
		for (int k = 0; k < LEVELS; k++) tape[k] = new float[N >> k];
	}

	/** A note starts: a new recording from here (nothing is cleared). Audio thread. */
	void begin(final float firstWait) {
		start = wp;
		head = wp;
		followed = false;
		rec = 1;
		marks = 0;
		per = 0;
		vph = 0;
		wait = firstWait;
		gainKnown = 0;
		dcX = dcY = lp = 0;
		for (int i = 0; i < FB; i++) fb[i] = 0;
		for (int i = 0; i < PAST; i++) past[i] = 0;
		for (int g = 0; g <= GRAINS; g++) on[g] = false;
	}

	/** 1 where x is at least y, else 0, without a branch: what changes once in
	 * a note must not be one C2 can prune */
	private static float above(final float x, final float y) {
		return Math.max(0f, Math.min(1f, (float) Math.floor(x - y) + 1f));
	}

	/** the sounding grains as "place:phase,…", as {@link GranularOscillator#view} */
	void view(final StringBuilder b) {
		boolean first = true;
		for (int g = 0; g < GRAINS; g++) {
			final float at = viewAt[g], p = ph[g] / WIN;
			if (!on[g] || !(at >= 0 && at <= 1 && p >= 0 && p <= 1)) continue; // mid-update
			if (!first) b.append(',');
			first = false;
			b.append(Math.round(at * 1000) / 1000f).append(':').append(Math.round(p * 20) / 20f);
		}
	}

	/** tanh, as far as a feedback loop needs it (Padé, flat from ±3) */
	private static float soft(final float x) {
		final float c = Math.max(-3f, Math.min(3f, x)), q = c * c;
		return c * (27 + q) / (27 + 9 * q);
	}

	/**
	 * One control chunk of the grains' sum, at its level.
	 *
	 * @param in OSC 1's signal, {@code inGain} its gain (without the Exciter's trim)
	 * @param position Position per sample: its fader and slots
	 * @param rateIn OSC 2's pitch over the recording's
	 * @param width the grains' length in frames
	 * @param interval frames between two grains
	 * @param once the playhead stops at the recording's ends instead of wrapping
	 */
	float[] render(final int n, final float[] in, final float inGain, final boolean[] sync, final float[] syncFrac,
			final float[] position, final float rateIn, final float width, final float interval, final int winIx,
			final float move, final float spray, final float feedback, final float reverse, final boolean once) {
		final float sr = P.SAMPLE_RATE_HZ;
		final float rate = Math.max(1e-3f, Math.min(RATE_MAX, rateIn)); // NaN: the max
		final float keep = KEEP_S * sr;
		final boolean follow = move >= FOLLOW;
		final float following = above(move, FOLLOW), onceOn = once ? 1f : 0f;
		final float[] win = GranularOscillator.WINDOWS[winIx];

		// a grain lives until its slot comes round again, as with a sample
		final float lenMax = GRAINS * interval - 1;
		final float lenPlain = Math.min(width, lenMax);
		final float overlap = Math.max(1f, lenPlain / interval);
		final float gain = LIVE_GAIN * GranularOscillator.gain(width, lenMax, overlap, winIx);

		// ---- record
		final long from = wp;
		{
			final float[] t0 = tape[0];
			// the recording's gain goes to 1 while the note follows or is young, else to 0
			final float to = Math.max(following, 1f - above(wp - start, keep));
			// the loop's lowpass: 10.6 kHz, darker the higher it transposes
			final float up = Math.max(1f, rate);
			final float fc = Math.max(1500f, 10600f / (up * up));
			final float g = Math.min(1f, 1f - (float) Math.exp(-2 * Math.PI * fc / sr));
			float r = rec, x1 = dcX, y1 = dcY, l = lp, pk = peak;
			long w = wp;
			for (int i = 0; i < n; i++) {
				final float f = fb[(fbAt + i - FB_LATE) & (FB - 1)];
				y1 = f - x1 + .996f * y1;
				x1 = f;
				l += g * (y1 - l);
				final float x = in[i] * inGain + feedback * KNEE * soft(l * (1 / KNEE));
				r += Math.max(-REC_STEP, Math.min(REC_STEP, to - r));
				final int run = (int) Math.ceil(r); // 1 while it records, 0 when it stands still
				if (sync[i]) {
					// OSC 1's cycle began here; two starts make a period
					final double at = w - syncFrac[i];
					per += run * Math.min(1, marks) * ((float) (at - mark) - per);
					mark += run * (at - mark);
					marks += run;
				}
				t0[(int) (w & (N - 1))] = x * r;
				pk = Math.max(pk, Math.abs(x * r));
				// kept for the 64 frames from here: every one of them writes it, as seen from the first
				final int m = (int) ((w >> MARK_SHIFT) & (MARKS - 1));
				final int into = (int) (w & ((1 << MARK_SHIFT) - 1));
				final float back = (float) (w - mark) - into; // its age at the first of them
				markAge[m] = back;
				markPer[m] = per;
				w += run;
			}
			wp = w;
			rec = r;
			dcX = x1;
			dcY = y1;
			lp = l;
			peak = pk;
			done1 = halve(tape[0], tape[1], done1, w);
			done2 = halve(tape[1], tape[2], done2, done1);
		}
		final float newest = wp - from; // frames written in this chunk

		// ---- the playhead
		final long lo = Math.max(start, wp - (N - GUARD));
		final float have = wp - lo;
		followed |= follow;
		// the recording stands still from here on (or soon will: it is fading out)
		final float full = (1f - following) * above(have, keep);
		final float pos0 = positionFrames(position[0]), behind = Math.min(pos0, have);
		// it turns where the grains reach an end: they start pos0 behind it once
		// the note followed, else pos0 past it. While the note is still being
		// recorded there is no end above, only a place not there yet.
		final double low = lo + (followed ? behind : -pos0), high = low + (followed ? have - behind : have);
		double h = follow ? wp : head + move * n;
		// past an end (1, else 0), and how many times round it is: up only once
		// the recording stands still. With Once it stays just outside, silent.
		final double span = Math.max(1, high - low), round = Math.floor((h - low) / span);
		final float under = (float) Math.min(1, Math.max(0, Math.ceil(low - h)));
		final float over = full * (float) Math.min(1, Math.max(0, Math.ceil(h - high)));
		final double stopped = Math.max(low - 1, h) - full * Math.max(0, h - high - 1);
		final double wrapped = h - (Math.min(0, round) + full * Math.max(0, round)) * span;
		h = onceOn * stopped + (1 - onceOn) * wrapped;
		head = h;
		final int plays = 1 - (int) (onceOn * Math.min(1f, under + over));

		// ---- for the picture: 2.5 s as a line, now at its end while the note
		// follows, else the oldest frame there is at its start. Following, the
		// line stands at Position from the note's first moment, though the
		// recording doesn't reach that far back yet (it slid there: read as reverse).
		final double left0 = following * (wp - (double) keep) + (1 - following) * lo;
		final float share = 1f / Math.max(keep, (1 - following) * have);
		final float side = followed ? -1f : 1f;
		double line = Math.min(wp, h + side * pos0);
		line -= full * Math.floor((line - lo) / Math.max(1f, have)) * have;
		viewStart = plays * (Math.max(0f, Math.min(VIEW_END, (float) (Math.max(left0, line) - left0) * share)) + 1) - 1;

		// ---- a grain to start in this chunk (they are at least 240 frames apart)
		final float cyc = Math.max(1e-3f, Math.min(4800f, per));
		final float vInc = rate / cyc * Math.min(1f, per); // 0 until the period is known
		// the octave level, 0 to 2: one up for each of the two steps that rate is over
		final int k = (int) (Math.max(0f, Math.min(1f, (float) Math.ceil(rate - GranularOscillator.LEVEL_STEP_MAX)))
				+ Math.max(0f, Math.min(1f, (float) Math.ceil(rate - 2 * GranularOscillator.LEVEL_STEP_MAX))));
		int startAt = n, g0 = GRAINS;
		float wt = wait - n;
		if (wt <= 0) {
			startAt = Math.max(0, Math.min(n - 1, (int) wait));
			int seed = rnd;
			seed ^= seed << 13; seed ^= seed >>> 17; seed ^= seed << 5;
			final float r1 = (seed >>> 8) * (1f / (1 << 24));
			seed ^= seed << 13; seed ^= seed >>> 17; seed ^= seed << 5;
			final float r2 = (seed >>> 8) * (1f / (1 << 24));
			rnd = seed;
			final boolean back = r2 < reverse;
			final double now = from + Math.min(newest, startAt + 1) - MARGIN[k];
			final float pf = positionFrames(position[startAt]);
			// where, from the oldest frame there is
			double at;
			if (follow) at = now - pf - r1 * spray - lo;
			else {
				at = h - lo + (followed ? -pf : pf) + (2 * r1 - 1) * spray;
				at -= full * Math.floor(at / Math.max(1f, have)) * have;
			}
			// how far a grain goes past its start, per frame of its length: upwards
			// while the writer runs only what it is faster, downwards all of it
			final float reach = rate - (back ? 0f : 1f) * (1f - full) * Math.min(1f, rate);
			final double room = now - lo - 2;
			final float want = Math.min(width, lenMax);
			final float len = (float) Math.min(want, room / Math.max(1e-6f, reach));
			// what the writer comes round to while the grain falls behind it
			final double floor = Math.max(0, wp - (N - GUARD) - lo + (back ? 1 + rate : Math.max(0f, 1 - rate)) * len);
			final double least = Math.max(floor, back ? rate * len + 2 : 2), most = room + 2 - (back ? 0 : reach * len);
			at = lo + Math.max(least, Math.min(most, at));
			at = Math.min(at, now);
			// in step with OSC 1's cycle at the grains' pitch; backwards half a cycle
			// on, so a sine-like fundamental adds to the forward grains'
			final int m = (int) (((long) at >> MARK_SHIFT) & (MARKS - 1));
			final float pr = Math.max(1e-3f, Math.min(4800f, markPer[m]));
			final double q = (markAge[m] + (at - ((long) at >> MARK_SHIFT << MARK_SHIFT))) / pr;
			final double v = vph + (startAt + 1) * vInc;
			double off = (back ? .5 - v : v) - q;
			off -= Math.floor(off);
			at += (off - 1) * pr;
			at += Math.max(0, Math.ceil((lo + 2 - at) / pr)) * pr; // not before the note
			// without Feedback only where it is; no if, or C2 drops the case it saw less of
			at = fit((int) Math.ceil(Math.min(1f, feedback)) * FIT_CYCLES, at, pr, back ? -rate : rate, k, lo + Math.max(2, least - pr), lo + most, now, startAt);
			// too short yet: this start waits for the next chunk (it goes to the spare slot)
			final float need = Math.min(want, Math.max(LEN_MIN, .25f * want));
			final int ok = (int) Math.max(0f, Math.min(1f, len / need)) * plays;
			g0 = next * ok + GRAINS * (1 - ok);
			next = (next + ok) & (GRAINS - 1);
			wt = wt * ok + interval * ok;
			wt = Math.max(0f, wt);
			// the window as wide as Width asks, unless the recording is too short for the grain
			final float glen = len + (width - len) * (float) Math.floor(len / want);
			nPos = at;
			nStep = back ? -rate : rate;
			nInc = WIN / Math.max(16f, glen);
			nLeft = lenMax;
		}
		wait = wt;
		vph = (float) (vph + n * vInc - Math.floor(vph + n * vInc));

		// ---- play them
		final float[] a = acc;
		for (int i = 0; i < n; i++) a[i] = 0;
		for (int g = 0; g < GRAINS; g++) {
			final int s = g == g0 ? startAt : n;
			if (on[g]) play(g, 0, s, lo, from, newest, win);
			if (g == g0) {
				on[g] = true;
				pos[g] = nPos;
				step[g] = nStep;
				level[g] = k;
				ph[g] = 0;
				phInc[g] = nInc;
				left[g] = nLeft;
				play(g, s, n, lo, from, newest, win);
			}
		}

		// ---- back into the recording (grains in step sum to 1 at most), and out
		final float norm = 1f / (overlap * GranularOscillator.WINDOW_MEAN[winIx]);
		float gr = gain + gainKnown * (gainPrev - gain); // a note's first chunk: at its level at once
		final float gStep = (gain - gr) / n;
		for (int i = 0; i < n; i++) {
			fb[(fbAt + i) & (FB - 1)] = a[i] * norm;
			past[(pastAt + i) & (PAST - 1)] = a[i];
			gr += gStep;
			a[i] *= gr;
		}
		fbAt = (fbAt + n) & (FB - 1);
		pastAt = (pastAt + n) & (PAST - 1);
		gainPrev = gain;
		gainKnown = 1;
		// the sounding grains' places, for the picture
		for (int g = 0; g < GRAINS; g++) viewAt[g] = (float) (pos[g] - left0) * share;
		return a;
	}

	/** The start within {@code cycles} cycles of {@code at} from which the
	 * recording, read backwards in time from it, is most like the grains' last
	 * 20 ms: the best normalised correlation, the nearer one of equals. */
	private double fit(final int cycles, final double at, final double pr, final float rate, final int k, final double from, final double to,
			final double now, final int startAt) {
		final float[] d = tape[k];
		final int mask = d.length - 1;
		final float sc = 1f / (1 << k), back = -rate * sc;
		double best = at;
		float most = -1e9f;
		for (int c = -cycles; c <= cycles; c++) {
			final double a = at + c * pr;
			// relative to a frame well before all it reads, so a cast rounds down
			final long base = (long) (a * sc) - FIT_REACH;
			final float p0 = (float) (a * sc - base) + back * (1 + startAt), step = back * FIT_STEP;
			final float lowest = (float) Math.max(0, from * sc - base), highest = (float) Math.min(2 * FIT_REACH, now * sc - base);
			final int b = (int) (base & mask);
			float xy = 0, yy = 1e-6f;
			for (int i = 0; i < FIT_POINTS; i++) {
				// the past ends a chunk's start before the grain does
				final float q = Math.max(lowest, Math.min(highest, p0 + i * step));
				final int j = (int) q;
				final float y0 = d[(b + j) & mask], y = y0 + (q - j) * (d[(b + j + 1) & mask] - y0);
				xy += y * past[(pastAt - 1 - i * FIT_STEP) & (PAST - 1)];
				yy += y * y;
			}
			// out of reach: never better than any that is in reach
			final float out = (float) Math.min(1, Math.max(0, Math.ceil(Math.max(from - a, a - to))));
			final float score = xy / (float) Math.sqrt(yy) * (1 - .01f * Math.abs(c)) - 1e6f * out * Math.min(1, Math.abs(c));
			final boolean better = score > most;
			best = better ? a : best;
			most = better ? score : most;
		}
		return best;
	}

	// the grain to start, from the block that places it
	private double nPos;
	private float nStep, nInc, nLeft;

	/** Fills an octave level from the one below as far as the filter reaches; returns its next frame. */
	private static long halve(final float[] a, final float[] b, final long next, final long end) {
		final int am = a.length - 1, bm = b.length - 1;
		long c = next;
		for (; 2 * c + 15 < end; c++) {
			final long m = 2 * c;
			float y = .5f * a[(int) (m & am)];
			for (int i = 0; i < 8; i++) {
				final int o = 2 * i + 1;
				y += HALF[i] * (a[(int) ((m - o) & am)] + a[(int) ((m + o) & am)]);
			}
			b[(int) (c & bm)] = y;
		}
		return c;
	}

	/** Grain g from sample s to e of the chunk. It reads nothing before the
	 * note and nothing past the writer: where the recording stops it has faded
	 * to 0, and a grain that gets there stays on that. */
	private void play(final int g, final int s, final int e, final long lo, final long from, final float newest, final float[] win) {
		final int k = level[g];
		final float[] d = tape[k];
		final int mask = d.length - 1;
		final float sc = 1f / (1 << k);
		// from here on relative to a frame of its level near it
		final long base = (long) Math.floor(pos[g] * sc);
		float p = (float) (pos[g] * sc - base);
		final float inc = step[g] * sc;
		final float least = (float) Math.max(-1e6, (lo + 2) * (double) sc - base);
		final float end = (float) Math.min(1e6, (from + newest - MARGIN[k]) * (double) sc - base);
		final int b = (int) (base & mask);
		final float wInc = phInc[g];
		float w = ph[g], l = left[g];
		int i = s;
		for (; i < e && w < WIN && l > 0; i++) {
			final float at = Math.max(least, Math.min(end, p));
			final int j = (int) Math.floor(at);
			final float t = at - j;
			final float xm1 = d[(b + j - 1) & mask], x0 = d[(b + j) & mask], x1 = d[(b + j + 1) & mask], x2 = d[(b + j + 2) & mask];
			final float c1 = .5f * (x1 - xm1), c2 = xm1 - 2.5f * x0 + 2 * x1 - .5f * x2, c3 = .5f * (x2 - xm1) + 1.5f * (x0 - x1);
			final int wi = (int) w;
			acc[i] += (((c3 * t + c2) * t + c1) * t + x0) * (win[wi] + (win[wi + 1] - win[wi]) * (w - wi))
					* Math.min(1f, l * GranularOscillator.INV_STEAL_FADE);
			p += inc;
			w += wInc;
			l -= 1;
		}
		on[g] = w < WIN && l > 0;
		pos[g] = (base + (double) p) * (1 << k);
		ph[g] = w;
		left[g] = l;
	}
}
