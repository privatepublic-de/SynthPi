// The West engine's output over one repeat, for the OSC page's display. A
// copy of the engine's laws (WestOscillator): keep the ratio steps, the
// index, fold and symmetry ranges, the AM law and the modulator waves the
// same. Without the Contour (it changes the fold while a note plays) and
// the DC blocker (the mean is taken off instead). A free (LFO) rate and
// OSC 1 as the modulator can't be drawn over one cycle: the picture then
// holds the modulator at its peak (free) or takes a sine at the note (OSC 1).

/** the Ratio fader's free rates (Hz), then FmOscillator.RATIOS */
const FREE_RATES = 8;
const RATIOS = [0.25, 0.5, 1, 1.5, 2, 3, 4, 5, 6, 7, 8, 9, 10, 12, 14, 16, 20, 24, 28, 32];
const RATIO_STEPS = FREE_RATES + RATIOS.length;
const INDEX_MAX = 8; // × the note at Index 1 (× Index²)
const FOLD_MAX = 10; // fold gain at Timbre 1
const SYM_MAX = 1;

const step = (v, n) => Math.min(Math.max(Math.round(v * (n - 1)), 0), n - 1);
const sin2pi = (q) => Math.sin(2 * Math.PI * q);
const wrap = (q) => q - Math.round(q); // to ±0.5, as the engine's phases

/** the modulator at phase q (±0.5): sine, sine-phased triangle, saw */
function modWave(w, q) {
	if (w === 1) {
		const c = Math.max(-0.25, Math.min(0.25, q));
		return 4 * (2 * c - q);
	}
	if (w === 2) return 2 * q;
	return sin2pi(q);
}

/** how many of the note's cycles until a ratio's modulator repeats with it (up to 4) */
function repeatOf(r) {
	for (let k = 1; k <= 4; k++) if (Math.abs(k * r - Math.round(k * r)) < 1e-3) return k;
	return 1;
}

/**
 * The output over the note's cycles until it repeats, n points, y in -1..1.
 * p: fader values { ratio, index, modwave, timbre, symmetry, am, modsrc } (0..1).
 */
export function westCycle(p, n = 240) {
	const s = step(p.ratio, RATIO_STEPS);
	const free = s < FREE_RATES && !p.modsrc;
	const ratio = p.modsrc ? 1 : free ? 0 : RATIOS[s - FREE_RATES];
	const cycles = free ? 2 : repeatOf(ratio);
	const index = INDEX_MAX * p.index * p.index;
	const g = 1 + (FOLD_MAX - 1) * p.timbre;
	const sym = SYM_MAX * (p.symmetry - 0.5) * 2;
	const w = p.modsrc ? 0 : step(p.modwave, 3);
	const out = new Array(n + 1);
	const dq = cycles / n;
	let pc = 0, sum = 0;
	for (let i = 0; i <= n; i++) {
		const m = free ? 1 : modWave(w, wrap(i * dq * ratio));
		const x = sin2pi(pc) * (1 + p.am * (m - 1));
		out[i] = Math.sin((Math.PI / 2) * (g * x + sym));
		if (i < n) sum += out[i];
		pc = wrap(pc + dq * (1 + index * m));
	}
	const mean = sum / n;
	for (let i = 0; i <= n; i++) out[i] -= mean;
	return out;
}
