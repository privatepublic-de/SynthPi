// Waveform / harmonics display in the fader UI's OSC 1 and OSC 2 modules.
//
//  - VA (BLEP): drawn here from the Wave selector (sine/tri/saw/pulse in
//    quarters of 0..1) and Width (0.05..0.95: pulse width, sine bend,
//    triangle skew, double saw), as the engine does.
//  - Wavetable: the engine pushes /waveform/oscN = 50 samples -> trace.
//  - Additive: the engine pushes the partials' volumes (negative) -> bars.
//    The large spectrum in the additive pad view (canvas[data-pad], inside
//    the XY pad of fader-pads.js) draws them on a log axis laid out like
//    the Formant control, in dB, as one outline through the partials'
//    tops, with the formant window over them.
//  - Exciter (plucked string): calculated here like the engine does it
//    (ExciterOscillator), in two panels side by side. Pluck: one cycle of
//    the burst Excite puts into the string on each note, notched by
//    Position. Ring: that burst played round the string for 2 s of a 220 Hz
//    note (String 2 at its interval), Damping's lowpass and Decay's loss on
//    every trip, drawn as its level in dB over time. The noise part is random on
//    every note: the drawing shows a typical one.
//  - FM: calculated here (fm-wave.js) from the pair's Ratio, Amount,
//    Feedback and waves: the carrier until the pair repeats, without the
//    Decay and Key scaling that change it while a note plays.
//
// Renders are rAF-debounced (dragging a fader floods updates). The engine
// only pushes data when a wave parameter changes, so after switching to
// Wavetable/Additive the current wave value is re-sent once to get a picture.

import { socket } from "./socket.js";
import { EXC_PATHS } from "./layout.js";
import { fmCycle } from "./fm-wave.js";
import { INSET } from "./fader-pads.js";

const state = {
	1: { wave: 0, pw: 0.5, csv: null, formant: 0.5, focus: 0 },
	2: { wave: 0, pw: 0.5, csv: null, formant: 0.5, focus: 0 },
};

// Additive formant (AdditiveOscillator): Formant 0..1 spans partials 1..32
// (log2 0..5); window width in octaves of partial number from WIDE (Focus 0+)
// to NARROW (Focus 1); depth Focus × 0.98; Focus 0 = off.
const FORMANT_SPAN = 5, FORMANT_WIDE = 1.5, FORMANT_NARROW = 0.3, FOCUS_DEPTH = 0.98;
const PAD_DB = 40; // pad height: 0 dB (strongest partial) … −40 dB (the volumes come in 1 % steps)
const PAD_TOP = 22; // px above 0 dB: the partial numbers

/** Smooth curve through points (x increasing) as cubic Béziers: monotone
 * (Fritsch–Carlson) tangents, so it never swings above or below its
 * points (no peaks that aren't there). move: start with moveTo, else lineTo. */
function monotoneCurve(path, p, move) {
	const n = p.length;
	move ? path.moveTo(p[0][0], p[0][1]) : path.lineTo(p[0][0], p[0][1]);
	if (n < 2) return;
	const d = [], m = new Array(n);
	for (let k = 0; k < n - 1; k++) d.push((p[k + 1][1] - p[k][1]) / Math.max(p[k + 1][0] - p[k][0], 1e-6));
	m[0] = d[0];
	m[n - 1] = d[n - 2];
	for (let k = 1; k < n - 1; k++) m[k] = d[k - 1] * d[k] <= 0 ? 0 : (d[k - 1] + d[k]) / 2;
	for (let k = 0; k < n - 1; k++) {
		if (d[k] === 0) {
			m[k] = m[k + 1] = 0;
			continue;
		}
		const a = m[k] / d[k], b = m[k + 1] / d[k], q = a * a + b * b;
		if (q > 9) {
			const t = 3 / Math.sqrt(q);
			m[k] = t * a * d[k];
			m[k + 1] = t * b * d[k];
		}
	}
	for (let k = 0; k < n - 1; k++) {
		const h = (p[k + 1][0] - p[k][0]) / 3;
		path.bezierCurveTo(p[k][0] + h, p[k][1] + m[k] * h, p[k + 1][0] - h, p[k + 1][1] - m[k + 1] * h, p[k + 1][0], p[k + 1][1]);
	}
}

/** the pad's large spectrum: partials on a log axis (x as the Formant
 * control, so the window's peak sits under the point), bar height in dB,
 * the formant window as a line */
function drawSpectrumPad(ctx, W, H, color, mags, s, grid, ink) {
	const span = W - 2 * INSET;
	const xOf = (lg) => INSET + (lg / FORMANT_SPAN) * span;
	const yOf = (db) => PAD_TOP + (Math.max(-PAD_DB, Math.min(0, db)) / -PAD_DB) * (H - PAD_TOP);
	// partial numbers 1, 2, 4 … 32
	ctx.font = "12px sans-serif";
	ctx.lineWidth = 1;
	for (let o = 0; o <= FORMANT_SPAN; o++) {
		const x = Math.round(xOf(o)) + 0.5;
		ctx.strokeStyle = grid;
		ctx.beginPath();
		ctx.moveTo(x, PAD_TOP - 4);
		ctx.lineTo(x, H);
		ctx.stroke();
		ctx.fillStyle = ink;
		ctx.textAlign = o === FORMANT_SPAN ? "right" : o === 0 ? "left" : "center";
		ctx.fillText(String(2 ** o), o === 0 ? x + 3 : o === FORMANT_SPAN ? x - 3 : x, 14);
	}
	// partials: one smooth outline through their tops (a filled area), and a
	// faint stem at each, so odd/even and comb gaps still read as single
	// partials. Past the last partial the outline eases down to the floor at
	// the right edge (drawn, not measured: nothing sounds there).
	if (mags) {
		const max = Math.max(...mags) || 1;
		const pts = mags.map((v, i) => [xOf(Math.log2(i + 1)), yOf(v > 0 ? 20 * Math.log10(v / max) : -PAD_DB)]);
		ctx.fillStyle = color;
		ctx.globalAlpha = 0.3;
		for (const [x, y] of pts) ctx.fillRect(Math.round(x) - 0.5, y, 1, H - y);
		const [xl] = pts[pts.length - 1];
		const knots = [[0, pts[0][1]], ...pts];
		if (xl < W - 4) knots.push([W, H]);
		const curve = new Path2D();
		monotoneCurve(curve, knots, true);
		const area = new Path2D();
		area.moveTo(0, H);
		monotoneCurve(area, knots, false);
		area.lineTo(knots[knots.length - 1][0], H);
		area.closePath();
		ctx.globalAlpha = 0.28;
		ctx.fill(area);
		ctx.globalAlpha = 1;
		ctx.strokeStyle = color;
		ctx.lineWidth = 2;
		ctx.lineJoin = "round";
		ctx.stroke(curve);
	}
	// formant window: flat at 0 dB while Focus is 0 (off)
	const c = s.formant * FORMANT_SPAN;
	const w = FORMANT_WIDE + (FORMANT_NARROW - FORMANT_WIDE) * s.focus;
	const d = s.focus * FOCUS_DEPTH;
	ctx.strokeStyle = "#fff";
	ctx.globalAlpha = 0.7;
	ctx.lineWidth = 1.5;
	ctx.setLineDash([4, 4]);
	ctx.beginPath();
	for (let px = 0; px <= W; px += 2) {
		const x = (((px - INSET) / span) * FORMANT_SPAN - c) / w;
		const g = 1 - d + d * Math.exp(-x * x);
		const y = yOf(20 * Math.log10(g));
		px === 0 ? ctx.moveTo(px, y) : ctx.lineTo(px, y);
	}
	ctx.stroke();
	ctx.setLineDash([]);
	ctx.globalAlpha = 1;
}
const tuning = { semi: 0.5, fine: 0.5 };
/** Exciter: each string's settings (paths: layout.js EXC_PATHS) */
const exc = {
	1: { excite: 0.33, damping: 0.5, decay: 1, position: 0 },
	2: { excite: 0.33, damping: 0.5, decay: 1, position: 0 },
};

const EXC_LEN = 120; // samples of the drawn pluck (one cycle)
const RING_RATE = 48000; // the ring is played through at the engine's rate…
const RING_SECONDS = 2; // …for this long: the Ring panel's time axis
const RING_BASE_HZ = 220; // string 1's note (A3); string 2 at its interval
const MAX_DAMPING = 0.97; // ExciterOscillator.MAX_DAMPING
const SPLIT_GAP = 4; // px between the Pluck and Ring panels (fader.css)

/** Burst the engine writes into the string on a note (ExciterOscillator
 * .trigger): sine + 2nd harmonic <- saw -> lowpassed noise, linear fade,
 * Position's notch, no DC, at most ±1. `len` samples = one trip. */
function exciterBurst(excite, position, len = EXC_LEN) {
	const w = Math.max(-1, Math.min(1, (excite - 0.5) * 2));
	const sineVol = Math.max(-w, 0), sawVol = 1 - Math.abs(w), noiseVol = Math.max(w, 0);
	let seed = 12345; // fixed noise, so the picture doesn't flicker on redraws
	const rnd = () => ((seed = (seed * 16807) % 2147483647) / 2147483647) * 2 - 1;
	const buf = new Float32Array(len);
	let prevNoise = 0, max = 0;
	for (let i = 0; i < len; i++) {
		const q = i / len;
		let v = (2 * q - 1) * sawVol * 0.67;
		const noise = (rnd() + rnd() + rnd()) * 0.6 * noiseVol;
		v += (noise + prevNoise) * 0.5;
		prevNoise = noise;
		v += Math.sin(2 * Math.PI * 2 * q) * sineVol * 0.34 + Math.sin(2 * Math.PI * q) * sineVol * 0.67;
		v *= 1 - q;
		buf[i] = v;
	}
	// pluck position (ExciterOscillator.positionFraction): minus itself, shifted round the string
	const k = Math.round(position * 0.5 * len);
	if (k > 0) {
		const src = Float32Array.from(buf);
		for (let i = 0; i < len; i++) buf[i] = src[i] - src[(i - k + len) % len];
	}
	// the engine takes the DC out of the burst
	const mean = buf.reduce((a, b) => a + b, 0) / len;
	for (let i = 0; i < len; i++) {
		buf[i] -= mean;
		max = Math.max(max, Math.abs(buf[i]));
	}
	if (max > 0) for (let i = 0; i < len; i++) buf[i] /= max;
	return buf;
}

/** OSC 2 pitch relative to OSC 1 (P.detuneCents): ±24 semitones + ±100 cents */
function osc2Ratio() {
	const c = (tuning.semi - 0.5) * 2;
	const f = (tuning.fine - 0.5) * 2;
	const cents = Math.round(c * 24) * 100 + Math.sign(f) * f ** 4 * 100;
	return 2 ** (cents / 1200);
}

/** ExciterOscillator.decaySeconds: 0.05 s … ~30 s, fully up = no extra loss */
function decaySeconds(decay) {
	return decay >= 1 ? Infinity : 0.05 * 600 ** decay;
}

/** The note as the string plays it (ExciterOscillator.render, without the
 * allpass tuning): the burst goes round a loop one period long, through the
 * Damping lowpass and Decay's loss on every trip. Returns the lowest and
 * highest sample in each of `cols` slices of RING_SECONDS. */
function exciterRing(s, freq, cols) {
	const damping = Math.min(s.damping, MAX_DAMPING), lpIn = 1 - damping;
	const len = Math.max(2, Math.round(RING_RATE / freq));
	const dly = exciterBurst(s.excite, s.position, len);
	const secs = decaySeconds(s.decay);
	const loss = secs === Infinity ? 1 : 0.001 ** (1 / (secs * RING_RATE));
	const total = RING_RATE * RING_SECONDS;
	const lo = new Float32Array(cols), hi = new Float32Array(cols);
	// a DC blocker (~8 Hz) on what leaves the string: the loop keeps a trace
	// of DC that nobody hears, but it would draw a level that never falls
	let lp = dly[len - 1], g = 1, i = 0, x1 = 0, hp = 0;
	for (let c = 0; c < cols; c++) {
		const end = Math.round(((c + 1) / cols) * total);
		let mn = 0, mx = 0;
		for (; i < end; i++) {
			const j = i % len;
			const x = dly[j] * g; // what leaves the string now
			hp = x - x1 + 0.999 * hp;
			x1 = x;
			const y = hp;
			if (y < mn) mn = y;
			else if (y > mx) mx = y;
			lp = lpIn * dly[j] + damping * lp;
			dly[j] = lp;
			g *= loss;
		}
		lo[c] = mn;
		hi[c] = mx;
		if (Math.max(mx, -mn) < 1e-5 && g < 1e-3) break; // silent from here: the rest stays 0
	}
	return { lo, hi };
}

/** Exciter: two panels side by side, Pluck (one cycle of the burst a note
 * puts into the string: Excite, Position) and Ring (the note's level over
 * RING_SECONDS in dB, RING_DB at the bottom: Damping takes the highs, so the
 * level drops at the start, Decay sets the slope; string 2 at its own pitch,
 * so a higher string loses its highs sooner). Names in a strip on top. The
 * wells behind them are drawn in CSS (fader.css, exc mode). */
const RING_DB = 48;
const LABEL_H = 13; // px: the names' strip
function renderExciter(num, ctx, W, H, color, ink) {
	const s = exc[num];
	const leftW = Math.floor((W - SPLIT_GAP) / 2);
	const ringX = leftW + SPLIT_GAP, ringW = W - ringX;
	const top = LABEL_H, h = H - LABEL_H;
	// Pluck
	const burst = exciterBurst(s.excite, s.position);
	ctx.save();
	ctx.translate(0, top);
	trace(ctx, leftW, h, color, EXC_LEN, (i) => burst[i % EXC_LEN]);
	ctx.restore();
	// Ring: the loudest sample per pixel column in dB, as a filled level
	const pad = 4, bottom = H - pad;
	const cols = Math.max(8, Math.round(ringW - 4));
	const freq = RING_BASE_HZ * (num === 1 ? 1 : osc2Ratio());
	const { lo, hi } = exciterRing(s, freq, cols);
	const xOf = (c) => ringX + 2 + (c / (cols - 1)) * (ringW - 4);
	const yOf = (c) => {
		const peak = Math.max(hi[c], -lo[c], 1e-9);
		const db = Math.max(-RING_DB, Math.min(0, 20 * Math.log10(peak)));
		return top + pad + (db / -RING_DB) * (bottom - top - pad);
	};
	ctx.beginPath();
	ctx.moveTo(xOf(0), bottom);
	for (let c = 0; c < cols; c++) ctx.lineTo(xOf(c), yOf(c));
	ctx.lineTo(xOf(cols - 1), bottom);
	ctx.closePath();
	ctx.fillStyle = color;
	ctx.globalAlpha = 0.4; // the Pi's flat panel loses fainter fills
	ctx.fill();
	ctx.globalAlpha = 1;
	ctx.beginPath();
	for (let c = 0; c < cols; c++) ctx.lineTo(xOf(c), yOf(c));
	ctx.strokeStyle = color;
	ctx.lineWidth = 2;
	ctx.lineJoin = "round";
	ctx.stroke();
	// names on top; the Ring's time span at its right
	ctx.font = "11px sans-serif";
	ctx.fillStyle = ink;
	ctx.textBaseline = "top";
	ctx.textAlign = "left";
	ctx.fillText("Pluck", 5, 2);
	ctx.fillText("Ring", ringX + 5, 2);
	ctx.textAlign = "right";
	ctx.fillText(`${RING_SECONDS} s`, W - 5, 2);
	ctx.textBaseline = "alphabetic";
	ctx.textAlign = "left";
}
// FM: each pair's faders (FmOscillator defaults until the synth sends them)
const fm = {
	1: { ratio: 2 / 19, amount: 0.35, feedback: 0, modwave: 0, carwave: 0 },
	2: { ratio: 2 / 19, amount: 0.35, feedback: 0, modwave: 0, carwave: 0 },
};
let pending = false;

function mode() {
	return document.body.dataset.oscMode || "blep";
}

/** every display of oscillator `num` (OSC page, and the ADD page in additive mode) */
function canvasesFor(num) {
	return document.querySelectorAll(`canvas[data-scope="${num}"]`);
}

function setup(canvas) {
	const W = canvas.clientWidth || 120;
	const H = canvas.clientHeight || 40;
	const dpr = window.devicePixelRatio || 1;
	const pw = Math.round(W * dpr), ph = Math.round(H * dpr);
	if (canvas.width !== pw || canvas.height !== ph) {
		canvas.width = pw;
		canvas.height = ph;
	}
	const ctx = canvas.getContext("2d");
	ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
	ctx.clearRect(0, 0, W, H);
	return { ctx, W, H, color: getComputedStyle(canvas).color };
}

/** VA shapes, one cycle, y in -1..1; Width shapes each (BlepOscillator.generateSample) */
function vaSample(wave, pw, p) {
	pw = Math.min(0.95, Math.max(0.05, pw));
	if (wave < 0.25) {
		// phase-distorted sine: trough to peak in pw of the cycle
		const u = (p + 0.25) % 1;
		const q = u < pw ? 0.5 * u / pw : 0.5 + 0.5 * (u - pw) / (1 - pw);
		return -Math.cos(q * 2 * Math.PI);
	}
	if (wave < 0.5) return p < pw ? -1 + 2 * p / pw : 1 - 2 * (p - pw) / (1 - pw); // skewed triangle
	if (wave < 0.75) {
		// double saw: plus a copy pw - 0.5 later, levelled to the plain saw's RMS
		const d = Math.abs(pw - 0.5);
		const gain = 0.5 / Math.sqrt(0.5 * (2 - 6 * d * (1 - d)));
		return (2 - 2 * p - 2 * ((p + d) % 1)) * gain;
	}
	return p < pw ? 1 : -1;
}

function trace(ctx, W, H, color, n, yAt) {
	const pad = 5, half = H / 2 - pad;
	ctx.strokeStyle = color;
	ctx.lineWidth = 2;
	ctx.lineJoin = "round";
	ctx.beginPath();
	for (let i = 0; i <= n; i++) {
		const x = 2 + (i / n) * (W - 4);
		const y = H / 2 - yAt(i) * half;
		i === 0 ? ctx.moveTo(x, y) : ctx.lineTo(x, y);
	}
	ctx.stroke();
}

function render(num) {
	for (const canvas of canvasesFor(num)) draw(canvas, num);
}

function draw(canvas, num) {
	const isPad = canvas.dataset.pad !== undefined;
	const m = mode();
	if (isPad && (m !== "add" || !canvas.clientWidth)) return; // additive only; hidden pads have no size
	const { ctx, W, H, color } = setup(canvas);
	const s = state[num];
	if (isPad) {
		const css = getComputedStyle(canvas);
		const mags = s.csv ? s.csv.split(",").map((x) => -Number(x)) : null;
		drawSpectrumPad(ctx, W, H, color, mags, s, css.getPropertyValue("--line") || "#615953", css.getPropertyValue("--ink-off") || "#9a928a");
		return;
	}
	if (m === "blep") {
		// pulse edges need enough points to look vertical
		trace(ctx, W, H, color, 200, (i) => vaSample(s.wave, s.pw, i / 200));
	} else if ((m === "wt" || m === "add") && s.csv) {
		const v = s.csv.split(",").map(Number);
		if (!v.length) return;
		if (v.every((x) => x < 0)) {
			// harmonics: bars, scaled to the strongest one
			const mags = v.map((x) => -x);
			const max = Math.max(...mags) || 1;
			const bw = (W - 4) / mags.length;
			ctx.fillStyle = color;
			for (let i = 0; i < mags.length; i++) {
				const h = (mags[i] / max) * (H - 6);
				ctx.globalAlpha = 0.35 + 0.65 * (mags[i] / max);
				ctx.fillRect(2 + i * bw, H - 3 - h, Math.max(bw - 1, 1), h);
			}
			ctx.globalAlpha = 1;
		} else {
			let min = Infinity, max = -Infinity;
			for (const x of v) {
				if (x < min) min = x;
				if (x > max) max = x;
			}
			const mid = (min + max) / 2, range = Math.max((max - min) / 2, 1);
			trace(ctx, W, H, color, v.length - 1, (i) => (v[i] - mid) / range);
		}
	}
	else if (m === "exc") renderExciter(num, ctx, W, H, color, getComputedStyle(canvas).getPropertyValue("--ink-off") || "#9a928a");
	else if (m === "fm") {
		const y = fmCycle(fm[num]);
		trace(ctx, W, H, color, y.length - 1, (i) => Math.max(-1, Math.min(1, y[i])));
	}
	// Wavetable / Additive before the engine's first push: stays empty
}

function scheduleRender() {
	if (pending) return;
	pending = true;
	requestAnimationFrame(() => {
		pending = false;
		render(1);
		render(2);
	});
}

export function initFaderScopes() {
	for (const num of [1, 2]) {
		socket.onParam(`/osc/${num}/wave`, (v) => {
			state[num].wave = v;
			scheduleRender();
		});
		socket.onParam(`/osc/${num}/pw`, (v) => {
			state[num].pw = v;
			scheduleRender();
		});
		socket.onCommand(`/waveform/osc${num}`, (_p, csv) => {
			state[num].csv = csv;
			scheduleRender();
		});
		// the pad's formant window
		for (const key of ["formant", "focus"]) {
			socket.onParam(`/osc/${num}/add/${key}`, (v) => {
				state[num][key] = v;
				if (mode() === "add") scheduleRender();
			});
		}
	}
	for (const num of [1, 2]) {
		for (const key of ["excite", "damping", "decay", "position"]) {
			socket.onParam(EXC_PATHS[num][key], (v) => {
				exc[num][key] = v;
				if (mode() === "exc") scheduleRender();
			});
		}
	}
	for (const num of [1, 2]) {
		for (const key of Object.keys(fm[num])) {
			socket.onParam(`/osc/${num}/fm/${key}`, (v) => {
				fm[num][key] = v;
				if (mode() === "fm") scheduleRender();
			});
		}
	}
	socket.onParam("/osc/2/tuning", (v) => {
		tuning.semi = v;
		if (mode() === "exc") scheduleRender();
	});
	socket.onParam("/osc/2/tuning/fine", (v) => {
		tuning.fine = v;
		if (mode() === "exc") scheduleRender();
	});
	let lastMode = mode();
	new MutationObserver(() => {
		const m = mode();
		if (m === lastMode) return;
		lastMode = m;
		state[1].csv = state[2].csv = null; // shapes of the previous engine
		if (m === "wt" || m === "add") {
			// the engine only pushes on wave changes: ask for the current shape
			for (const num of [1, 2]) socket.send(`/osc/${num}/wave`, state[num].wave);
		}
		scheduleRender();
	}).observe(document.body, { attributes: true, attributeFilter: ["data-osc-mode"] });
	// sizes are known only once a page is laid out: redraw a display when
	// its page is first shown (hidden pages have no size)
	const resize = new ResizeObserver(scheduleRender);
	for (const num of [1, 2]) canvasesFor(num).forEach((c) => resize.observe(c));
	scheduleRender();
}
