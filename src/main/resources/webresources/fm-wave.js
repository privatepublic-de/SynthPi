// The FM engine's operator waves and one pair's output, for the OSC page's
// display. A copy of the engine's (FmOscillator, FmWaves): keep the ratio
// list, the wave shapes, the index and feedback curves the same.

/** Modulator : carrier ratios of the Ratio fader (FmOscillator.RATIOS) */
const FM_RATIOS = [0.25, 0.5, 1, 1.5, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 16, 20, 24, 28, 32];
const WAVES = 8;
const INDEX_MAX = 12; // radians at Amount 1 (× Amount²)
const FEEDBACK_MAX = 2.6; // radians at Feedback 1 (× Feedback²)
const LOG_FALL = 4, LOG_FLOOR = 2 ** -LOG_FALL;

const step = (v, n) => Math.min(Math.max(Math.round(v * (n - 1)), 0), n - 1);
const fmRatio = (v) => FM_RATIOS[step(v, FM_RATIOS.length)];
const sin2pi = (q) => Math.sin(2 * Math.PI * q);

/** wave w at phase q in [0, 1) (FmWaves.eval, jumps not spread) */
function wave(w, q) {
	switch (w) {
		case 1: return q < 0.5 ? sin2pi(q) : 0; // Half
		case 2: return Math.abs(sin2pi(q)); // Abs
		case 3: return (q < 0.5 ? q : q - 0.5) < 0.25 ? sin2pi(q < 0.5 ? q : q - 0.5) : 0; // Pulse
		case 4: return q < 0.5 ? sin2pi(2 * q) : 0; // Alt
		case 5: return q < 0.5 ? Math.abs(sin2pi(2 * q)) : 0; // Camel
		case 6: return q < 0.5 ? 1 : -1; // Square
		case 7: // Log Saw
			return q < 0.5 ? (2 ** (-LOG_FALL * 2 * q) - LOG_FLOOR) / (1 - LOG_FLOOR)
				: -(2 ** (-LOG_FALL * 2 * (1 - q)) - LOG_FLOOR) / (1 - LOG_FLOOR);
		default: return sin2pi(q);
	}
}

// as a carrier: mean taken off, at a sine's RMS (FmWaves.CARRIER_DC / _GAIN)
const CARRIER = Array.from({ length: WAVES }, (_, w) => {
	const n = 4096;
	let sum = 0, sq = 0;
	for (let i = 0; i < n; i++) {
		const y = wave(w, (i + 0.5) / n);
		sum += y;
		sq += y * y;
	}
	const mean = sum / n;
	return { dc: mean, gain: Math.SQRT1_2 / Math.sqrt(Math.max(sq / n - mean * mean, 1e-12)) };
});

const frac = (x) => x - Math.floor(x);

/** OSC 1 In in cycles of phase (FmOscillator.osc1Radians): below 0 into the modulator, above into the carrier */
const osc1In = (v) => {
	const c = 2 * v - 1;
	return (INDEX_MAX * c * Math.abs(c)) / (2 * Math.PI);
};

/**
 * One pair's output over `cycles` carrier cycles, `n` points, y about -1..1:
 * the modulator's feedback settles over the same stretch first. p: fader
 * values { ratio, amount, feedback, modwave, carwave, osc1 } (0..1). `other`:
 * OSC 1's faders when it plays FM too, for OSC 1 In; any other engine there is
 * taken as a sine, both at the note (its Tune would seldom close the
 * picture); null: OSC 1 is off.
 */
export function fmCycle(p, other = {}, n = 240) {
	const ratio = fmRatio(p.ratio);
	const into = other ? osc1In(p.osc1 ?? 0.5) : 0;
	const first = into && other.ratio !== undefined ? fmCycle({ ...other, osc1: 0.5 }) : null;
	const span = (r) => (r < 1 ? Math.round(1 / r) : 1);
	const cycles = Math.max(span(ratio), first ? span(fmRatio(other.ratio)) : 1); // until the pair repeats
	const osc1 = (pc) => {
		if (!first) return sin2pi(frac(pc));
		return first[Math.round(frac(pc / span(fmRatio(other.ratio))) * (first.length - 1))];
	};
	const toMod = Math.min(into, 0), toCar = Math.max(into, 0);
	const index = (INDEX_MAX * p.amount * p.amount) / (2 * Math.PI);
	const fb = (FEEDBACK_MAX * p.feedback * p.feedback) / (2 * Math.PI) / 2;
	const mw = step(p.modwave, WAVES), cw = step(p.carwave, WAVES);
	const { dc, gain } = CARRIER[cw];
	const out = new Array(n + 1);
	let y1 = 0, y2 = 0;
	for (let pass = 0; pass < 2; pass++) {
		for (let i = 0; i <= n; i++) {
			const pc = (i / n) * cycles;
			const x = into ? osc1(pc) : 0;
			const m = wave(mw, frac(pc * ratio + fb * (y1 + y2) - toMod * x));
			y2 = y1;
			y1 = m;
			const qc = frac(pc + index * m + toCar * x);
			out[i] = cw === 0 ? sin2pi(qc) : (wave(cw, qc) - dc) * gain;
		}
	}
	return out;
}
