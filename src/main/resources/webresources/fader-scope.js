// Waveform / harmonics display in the fader UI's OSC 1 and OSC 2 modules.
//
//  - VA (BLEP): drawn here from the Wave selector (sine/tri/saw/pulse in
//    quarters of 0..1) and Width (0.05..0.95: pulse width, sine bend,
//    triangle skew, double saw), as the engine does.
//  - Wavetable: the engine pushes /waveform/oscN = 50 samples -> trace.
//    Selected, the Wave Set picture beside its controls (canvas
//    [data-picture="set"]): the waves of the set as a stack in perspective,
//    nearer waves hiding those behind, the current one lit as a slice.
//  - Additive: the engine pushes the partials' volumes (negative) -> bars.
//    The large spectrum in the additive pad view (canvas[data-pad], inside
//    the XY pad of fader-pads.js) draws them as 24 bands, one per partial,
//    laid out like the Formant control, in dB, with the formant window
//    over them; partials the sounding note puts past Nyquist hollow.
//  - Exciter (plucked string): calculated here like the engine does it
//    (ExciterOscillator), in two panels side by side. Pluck: one cycle of
//    the burst Excite puts into the string on each note, notched by
//    Position. Fade: that burst played round the string for 2 s of a 220 Hz
//    note (OSC 2 at its interval), Damping's lowpass and Decay's loss on
//    every trip, drawn as its level in dB over time. Selected, the Fade is
//    a picture of its own (canvas[data-picture="ring"]). The noise part is random on
//    every note: the drawing shows a typical one.
//  - Granular: the oscillator's sample (samples.js), its outline from start
//    to end, and Position as a line where grains start; Position, Width
//    and Spray as a band (the grains' first reach).
//  - FM: calculated here (fm-wave.js) from the pair's Ratio, Amount,
//    Feedback and waves: the carrier until the pair repeats, without the
//    Decay and Key scaling that change it while a note plays. While OSC 1
//    feeds OSC 2's (the OSC 1 fader or a slot on it), OSC 2's display is
//    half the four operators' algorithm (drawAlgorithm), half one repeat of
//    the wave; it changes with settings only, never with the sound.
//  - West: calculated here too (west-wave.js) from Ratio, Index, Mod Wave,
//    Timbre, Symmetry and AM, without the Contour.
//  - Modal: the body's partials (modal-modes.js) from Geometry, Brightness
//    and Position, as lines over a log frequency axis (the fundamental at
//    the left edge, 64 × it at the right), each as high as it sounds.
//
//  - Live (the desktop only, from modview.js): each display also draws, in a
//    thin white line, the shape modulation gives it now: VA's Width, the
//    Table's Wave (from the Wave Set), the Exciter's Position (the Pluck),
//    FM's Amount and Feedback, West's Timbre and Index, the Additive pad's
//    formant window. The
//    partials' levels come from the engine and stay as set. The Pi draws
//    only the Wave Set picture's live wave: a canvas 30 times a second is
//    too much there.
//
//  - VA, Table and FM draw two cycles (FM: two of its repeats), so a saw's
//    reset and a pulse's edges sit inside the display, not on its borders.
//
// Renders are rAF-debounced (dragging a fader floods updates). The synth
// pushes the shape after a wave parameter or the engine changed; never ask
// for it by sending the wave value back: it would edit a patch loaded since.

import { isDaylight, onDaylight } from "./daylight.js";
import { socket } from "./socket.js";
import { ENGINES_SHOWN, EXC_PATHS, ENGINE_PATHS, engineOf, modeKeyOf } from "./layout.js";
import { fmCycle } from "./fm-wave.js";
import { westCycle } from "./west-wave.js";
import { modalModes, SPAN as MODAL_SPAN } from "./modal-modes.js";
import { INSET } from "./fader-pads.js";
import { onLive, onRange } from "./modview.js";
import { LIVE_SECONDS, liveFollows, onSample, sampleOf } from "./samples.js";

const state = {
	1: { wave: 0, set: 0, pw: 0.5, csv: null, formant: 0.5, focus: 0, nyq: null, lv: {} },
	2: { wave: 0, set: 0, pw: 0.5, csv: null, formant: 0.5, focus: 0, nyq: null, lv: {} },
};
const DESK = document.body.classList.contains("desk");
let LIVE; // the colour of every live mark (CSS --live)
const readLive = () => (LIVE = getComputedStyle(document.documentElement).getPropertyValue("--live").trim() || "#fff");
/** what the live line follows: key in state[n].lv -> path */
const livePaths = (n) => ({
	wave: `/osc/${n}/wave`, pw: `/osc/${n}/pw`, position: EXC_PATHS[n].position,
	amount: `/osc/${n}/fm/amount`, feedback: `/osc/${n}/fm/feedback`,
	...(n === 2 ? { osc1: "/osc/2/fm/osc1" } : {}),
	timbre: `/osc/${n}/west/timbre`, index: `/osc/${n}/west/index`,
	formant: `/osc/${n}/add/formant`, focus: `/osc/${n}/add/focus`,
});

// Additive formant (AdditiveOscillator): Formant 0..1 is the partial number
// 1..24 (FORMANT_TOP), linear, like the bars; the window's width in partials
// from WIDE (Focus 0+) to NARROW (Focus 1, one partial alone); depth
// Focus × 0.98; Focus 0 = off.
const FORMANT_TOP = 24, FORMANT_WIDE = 6, FORMANT_NARROW = 0.45, FOCUS_DEPTH = 0.98;
const PAD_DB = 40; // pad height: 0 dB (strongest partial) … −40 dB (the volumes come in 1 % steps)
const PAD_TOP = 22; // px above 0 dB: the partial numbers
const OCTAVES = new Set([1, 2, 4, 8, 16]); // partials an octave apart: their numbers stand out
// numbered partials: with room for them, the octaves too; else every 4th
const NUMBERED_WIDE = new Set([1, 2, 4, 8, 12, 16, 20, 24]);
const NUMBERED_NARROW = new Set([1, 4, 8, 12, 16, 20, 24]);

/** the pad's large spectrum: one band per partial, 1…24 left to right (x as
 * the Formant control, so the window's peak sits under the point), bar
 * height in dB, the formant window as a line. Every band shows its slot,
 * so a silent partial reads as an empty bar, not as missing space. A
 * partial the sounding note puts past the Nyquist fade (s.nyq, tenths from
 * the engine) is drawn hollow at the height it would have; one in the fade
 * fainter, with the outline. */
function drawSpectrumPad(ctx, W, H, color, mags, s, grid, ink) {
	const span = W - 2 * INSET;
	const step = span / (FORMANT_TOP - 1);
	const xOf = (i) => INSET + i * step; // centre of partial i + 1
	const yOf = (db) => PAD_TOP + (Math.max(-PAD_DB, Math.min(0, db)) / -PAD_DB) * (H - PAD_TOP);
	const bw = Math.max(2, Math.round(step * 0.72));
	ctx.font = "12px sans-serif";
	ctx.textAlign = "center";
	const max = mags ? Math.max(...mags) || 1 : 1;
	const numbered = step >= 16 ? NUMBERED_WIDE : NUMBERED_NARROW;
	for (let i = 0; i < FORMANT_TOP; i++) {
		const k = i + 1, x0 = Math.round(xOf(i) - bw / 2);
		// the slot
		ctx.fillStyle = grid;
		ctx.globalAlpha = 0.35;
		ctx.fillRect(x0, PAD_TOP, bw, H - PAD_TOP);
		// the partial
		const v = mags && i < mags.length ? mags[i] : 0;
		if (v > 0) {
			const r = v / max, y = Math.round(yOf(20 * Math.log10(r)));
			const g = s.nyq && i < s.nyq.length ? s.nyq[i] / 10 : 1;
			if (g > 0) {
				ctx.fillStyle = color;
				ctx.globalAlpha = (0.45 + 0.55 * r) * g;
				ctx.fillRect(x0, y, bw, H - y);
			}
			if (g < 1) {
				// grey, a step above the slot: there, but not sounding
				ctx.strokeStyle = grid;
				ctx.globalAlpha = 1;
				ctx.lineWidth = 1;
				ctx.strokeRect(x0 + 0.5, y + 0.5, bw - 1, H - y);
			}
		}
		ctx.globalAlpha = 1;
		if (numbered.has(k)) {
			ctx.fillStyle = OCTAVES.has(k) ? LIVE : ink;
			ctx.fillText(String(k), xOf(i), 14);
		}
	}
	// formant window: flat at 0 dB while Focus is 0 (off); as set dashed,
	// where modulation has it now solid
	const window = (formant, focus) => {
		const c = formant * (FORMANT_TOP - 1);
		const w = FORMANT_WIDE + (FORMANT_NARROW - FORMANT_WIDE) * focus;
		const d = focus * FOCUS_DEPTH;
		ctx.beginPath();
		for (let px = 0; px <= W; px += 2) {
			const x = ((px - INSET) / step - c) / w;
			const g = 1 - d + d * Math.exp(-x * x);
			const y = yOf(20 * Math.log10(g));
			px === 0 ? ctx.moveTo(px, y) : ctx.lineTo(px, y);
		}
		ctx.stroke();
	};
	ctx.strokeStyle = LIVE;
	ctx.globalAlpha = 0.7;
	ctx.lineWidth = 1.5;
	ctx.setLineDash([4, 4]);
	window(s.formant, s.focus);
	ctx.setLineDash([]);
	ctx.globalAlpha = 1;
	const lv = s.lv;
	if (lv.formant !== undefined || lv.focus !== undefined) window(lv.formant ?? s.formant, lv.focus ?? s.focus);
}
/** each oscillator's Semi and Fine */
const tuning = { 1: { semi: 0.5, fine: 0.5 }, 2: { semi: 0.5, fine: 0.5 } };
/** Exciter: each string's settings (paths: layout.js EXC_PATHS) */
const exc = {
	1: { excite: 0.33, damping: 0.5, decay: 1, position: 0 },
	2: { excite: 0.33, damping: 0.5, decay: 1, position: 0 },
};

const EXC_LEN = 120; // samples of the drawn pluck (one cycle)
const RING_RATE = 48000; // the ring is played through at the engine's rate…
const RING_SECONDS = 2; // …for this long: the Fade panel's time axis
const RING_BASE_HZ = 220; // string 1's note (A3); string 2 at its interval
const MAX_DAMPING = 0.97; // ExciterOscillator.MAX_DAMPING
const SPLIT_GAP = 4; // px between the Pluck and Fade panels (fader.css)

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
	// (NOTCH_FULL: the notch comes in over the fader's first 4 %)
	const k = Math.round(position * 0.5 * len), notch = Math.min(position / 0.04, 1);
	if (k > 0) {
		const src = Float32Array.from(buf);
		for (let i = 0; i < len; i++) buf[i] = src[i] - notch * src[(i - k + len) % len];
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

/** An oscillator's pitch against the played key (P.detuneCents): ±24 semitones + ±100 cents */
function tuneRatio(num) {
	const c = (tuning[num].semi - 0.5) * 2;
	const f = (tuning[num].fine - 0.5) * 2;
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

/** The Fade: a note's level over RING_SECONDS in dB, RING_DB at the bottom, in
 * the box x, y, w, h. Damping takes the highs, so the level drops at the start,
 * Decay sets the slope; string 2 at its own pitch, so a higher string loses
 * its highs sooner. */
const RING_DB = 48;
function drawRing(num, ctx, x, y, w, h, color) {
	const pad = 4, bottom = y + h - pad;
	const cols = Math.max(8, Math.round(w - 4));
	const freq = RING_BASE_HZ * tuneRatio(num);
	const { lo, hi } = exciterRing(exc[num], freq, cols);
	// the loudest sample per pixel column, as a filled level
	const xOf = (c) => x + 2 + (c / (cols - 1)) * (w - 4);
	const yOf = (c) => {
		const peak = Math.max(hi[c], -lo[c], 1e-9);
		const db = Math.max(-RING_DB, Math.min(0, 20 * Math.log10(peak)));
		return y + pad + (db / -RING_DB) * (bottom - y - pad);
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
}

/** names in the displays' top strip */
const LABEL_H = 12; // px: the strip
function names(ctx, ink, ...items) {
	ctx.font = "11px sans-serif";
	ctx.fillStyle = ink;
	ctx.textBaseline = "top";
	for (const [text, x, align] of items) {
		ctx.textAlign = align ?? "left";
		ctx.fillText(text, x, 2);
	}
	ctx.textBaseline = "alphabetic";
	ctx.textAlign = "left";
}

/** The Exciter's display over its faders: Pluck (one cycle of the burst a note
 * puts into the string: Excite, Position) and the Fade beside it; on the
 * selected oscillator the Pluck alone, the Ring has a picture of its own
 * there. The wells behind them are drawn in CSS (fader.css). */
function renderExciter(num, ctx, W, H, color, ink, alone) {
	const s = exc[num];
	const leftW = alone ? W : Math.floor((W - SPLIT_GAP) / 2);
	const burst = exciterBurst(s.excite, s.position);
	const at = state[num].lv.position;
	const live = at === undefined ? null : exciterBurst(s.excite, at);
	if (alone) {
		// the name beside the curve: the strip is low
		const x = 38;
		ctx.save();
		ctx.translate(x, 0);
		trace(ctx, W - x, H, color, EXC_LEN, (i) => burst[i % EXC_LEN]);
		if (live) trace(ctx, W - x, H, LIVE, EXC_LEN, (i) => live[i % EXC_LEN], 5, 1.5);
		ctx.restore();
		names(ctx, ink, ["Pluck", 5]);
		return;
	}
	ctx.save();
	ctx.translate(0, LABEL_H);
	trace(ctx, leftW, H - LABEL_H, color, EXC_LEN, (i) => burst[i % EXC_LEN], 3);
	if (live) trace(ctx, leftW, H - LABEL_H, LIVE, EXC_LEN, (i) => live[i % EXC_LEN], 3, 1.5);
	ctx.restore();
	const ringX = leftW + SPLIT_GAP;
	drawRing(num, ctx, ringX, LABEL_H - 2, W - ringX, H - LABEL_H + 2, color);
	names(ctx, ink, ["Pluck", 5], ["Fade", ringX + 5], [`${RING_SECONDS} s`, W - 5, "right"]);
}

// ---- Table: the Wave Set picture --------------------------------------------
// The waves of the set (16 at most) as a stack in perspective, the first in front at the
// bottom like the Wave fader's, the last at the back, smaller and up to the right. Each
// wave hides what lies behind it (drawn back to front, filled below with the well's
// colour) and fades with depth. The one Wave stands at (a blend of its two neighbours,
// as WaveTables.waveValues) is lit at its place as a slice through the stack. The waves
// come from the synth once (/wavesets.json: [set][frame][point], 100 = full scale).
let waveSets = null, waveSetsAsked = false;
function loadWaveSets() {
	if (waveSetsAsked) return;
	waveSetsAsked = true;
	fetch("/wavesets.json")
		.then((r) => (r.ok ? r.json() : Promise.reject(new Error(String(r.status)))))
		.then((sets) => {
			waveSets = sets;
			scheduleRender();
		})
		.catch(() => setTimeout(() => {
			waveSetsAsked = false; // the synth is starting or away
			scheduleRender();
		}, 3000));
}
const STACK_SHRINK = 0.45; // how much smaller the back wave is than the front one
/** where a wave of the stack sits, t from 0 (front) to 1 (back): left end, width,
 * zero line and amplitude at full scale, in px */
function stackPlace(W, H, t) {
	const pad = 5;
	const lean = W * 0.3; // how far the back wave stands to the right
	const front = W - 2 * pad - lean;
	const k = 1 - STACK_SHRINK * t;
	const ampF = Math.min(H * 0.2, front * 0.22);
	const amp = ampF * k;
	const y0F = H - pad - ampF, y0B = pad + ampF * (1 - STACK_SHRINK) + H * 0.04;
	// the depth eases off toward the back, as a floor seen at an angle
	const d = t * (1.35 - 0.35 * t);
	return { x0: pad + lean * d + (front * (1 - k)) * 0.15, w: front * k, y0: y0F + (y0B - y0F) * d, amp };
}
function stackPath(c, W, H, t, yAt, n) {
	const { x0, w, y0, amp } = stackPlace(W, H, t);
	c.beginPath();
	for (let i = 0; i <= n; i++) c.lineTo(x0 + (i / n) * w, y0 - (yAt(i % n) / 100) * amp);
	return { x0, w, y0, amp };
}
/** close a wave's path down to the bottom of its band: the face that hides what lies behind */
function stackFace(c, g) {
	c.lineTo(g.x0 + g.w, g.y0 + g.amp);
	c.lineTo(g.x0, g.y0 + g.amp);
	c.closePath();
}
/** the unlit waves, drawn once per set and size: a Wave drag repaints one line */
const backdrops = new WeakMap();
function drawWaveSet(canvas, ctx, W, H, color, s) {
	if (!waveSets) return loadWaveSets();
	const set = Math.max(0, Math.min(waveSets.length - 1, Math.floor(s.set * waveSets.length)));
	const frames = waveSets[set], last = frames.length - 1;
	const key = `${set} ${canvas.width} ${canvas.height} ${color}`;
	let back = backdrops.get(canvas);
	if (back?.key !== key) {
		const c = document.createElement("canvas");
		c.width = canvas.width;
		c.height = canvas.height;
		const g = c.getContext("2d");
		g.scale(canvas.width / W, canvas.height / H);
		g.lineJoin = "round";
		const well = getComputedStyle(canvas.parentElement).backgroundColor || "#1a1816";
		// the floor's two edges, under the stack
		const f = stackPlace(W, H, 0), b = stackPlace(W, H, 1);
		g.strokeStyle = color;
		g.globalAlpha = 0.16;
		g.lineWidth = 1;
		g.beginPath();
		g.moveTo(f.x0, f.y0 + f.amp);
		g.lineTo(b.x0, b.y0 + b.amp);
		g.moveTo(f.x0 + f.w, f.y0 + f.amp);
		g.lineTo(b.x0 + b.w, b.y0 + b.amp);
		g.stroke();
		// 16 waves at most, the first and last always: 64 would fill the picture solid;
		// back to front, each hiding the lower part of those behind it
		const n = Math.min(16, frames.length);
		for (let j = n - 1; j >= 0; j--) {
			const k = Math.round((j / (n - 1)) * last), fr = frames[k], t = k / last;
			const geo = stackPath(g, W, H, t, (i) => fr[i], fr.length);
			g.save();
			stackFace(g, geo);
			g.globalAlpha = 1;
			g.fillStyle = well;
			g.fill();
			g.globalAlpha = 0.05 + 0.05 * (1 - t); // the faces catch a little of the light
			g.fillStyle = color;
			g.fill();
			g.restore();
			stackPath(g, W, H, t, (i) => fr[i], fr.length);
			g.globalAlpha = (isDaylight() ? 0.45 : 0.2) + 0.4 * (1 - t); // thin faint lines are lost on white
			g.lineWidth = 0.8 + 0.6 * (1 - t);
			g.stroke();
		}
		backdrops.set(canvas, (back = { key, c }));
	}
	ctx.drawImage(back.c, 0, 0, W, H);
	ctx.lineJoin = "round";
	const waveAt = (wave, lit) => {
		const pos = Math.max(0, Math.min(1, wave)) * last;
		const k = Math.min(Math.floor(pos), last - 1), mix = pos - k;
		const a = frames[k], b = frames[k + 1];
		const yAt = (i) => a[i] * (1 - mix) + b[i] * mix;
		const geo = stackPath(ctx, W, H, pos / last, yAt, a.length);
		if (lit) {
			// the slice: a glass pane in the engine's colour under the lit wave
			stackFace(ctx, geo);
			ctx.globalAlpha = 0.16;
			ctx.fill();
			ctx.globalAlpha = 1;
			stackPath(ctx, W, H, pos / last, yAt, a.length);
		}
		ctx.stroke();
	};
	ctx.strokeStyle = ctx.fillStyle = color;
	ctx.lineWidth = 1.8;
	waveAt(s.wave, true);
	if (s.lv.wave === undefined) return;
	// where modulation has it now, white as every live mark
	ctx.strokeStyle = LIVE;
	ctx.lineWidth = 1.75;
	waveAt(s.lv.wave, false);
}

// FM: each pair's faders (FmOscillator defaults until the synth sends them)
const fm = {
	1: { ratio: 2 / 19, amount: 0.35, feedback: 0, modwave: 0, carwave: 0 },
	2: { ratio: 2 / 19, amount: 0.35, feedback: 0, modwave: 0, carwave: 0, osc1: 0.5 },
};
// West: each oscillator's faders (WestOscillator defaults until the synth sends them)
const west = {
	1: { ratio: 10 / 27, index: 0.2, modwave: 0, timbre: 0.3, symmetry: 0.5, am: 0, modsrc: 0 },
	2: { ratio: 10 / 27, index: 0.2, modwave: 0, timbre: 0.3, symmetry: 0.5, am: 0, modsrc: 0 },
};
// Modal: each oscillator's body (ModalOscillator defaults until the synth sends them)
const modal = {
	1: { geometry: 0.6, brightness: 0.6, position: 0.3 },
	2: { geometry: 0.6, brightness: 0.6, position: 0.3 },
};

/** OSC 1 into OSC 2's FM: what the algorithm draws beside the faders in `fm`:
 * OSC 1's level, and how far slots move a control (key -> [low, high]) */
const algo = { level: 1, range: {} };
const ALGO_RANGES = {
	osc1: "/osc/2/fm/osc1", amount2: "/osc/2/fm/amount", amount1: "/osc/1/fm/amount", level: "/osc/1/level",
};
/** OSC 1 feeds OSC 2's FM now, or a slot lets it */
const isFed = () => engineOf(2) === "fm" && engineOf(1) !== "off" && (fm[2].osc1 !== 0.5 || !!algo.range.osc1);

/** every display of oscillator `num` (one per engine, only one of them shown) */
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

/** cycles a VA, Table or FM display draws */
const CYCLES = 2;

/** `len` points of one cycle (yAt(0..len-1)), drawn CYCLES times and closed */
function traceCycles(ctx, W, H, color, len, yAt, pad, width) {
	trace(ctx, W, H, color, len * CYCLES, (i) => yAt(i % len), pad, width);
}

function trace(ctx, W, H, color, n, yAt, pad = 5, width = 2) {
	const half = H / 2 - pad;
	ctx.strokeStyle = color;
	ctx.lineWidth = width;
	ctx.lineJoin = "round";
	ctx.beginPath();
	for (let i = 0; i <= n; i++) {
		const x = 2 + (i / n) * (W - 4);
		const y = H / 2 - yAt(i) * half;
		i === 0 ? ctx.moveTo(x, y) : ctx.lineTo(x, y);
	}
	ctx.stroke();
}

const OP = 13; // px: an operator's box
const ALGO_MIN = 84; // px: narrower the boxes would touch
/** The four operators in w × H px: OSC 1's pair above, OSC 2's below, each box
 * with its oscillator's number, a modulator outlined, a carrier filled (OSC 1
 * playing another engine: one box with its glyph). OSC 1 goes down into M2,
 * or over into C2; both while slots carry the fader across its centre, the
 * way it isn't set to fainter. A line is as strong as what it carries, and
 * missing where nothing passes: M -> C by Amount, C1 on to the output by
 * Level 1. */
function drawAlgorithm(ctx, w, H, canvas) {
	const css = getComputedStyle(canvas);
	const ink = css.getPropertyValue("--on-fill").trim();
	const color1 = css.getPropertyValue("--engine1").trim(), color2 = css.color;
	const top = Math.round(H * 0.27), low = Math.round(H * 0.73), half = OP / 2;
	const end = w - 3;
	const x = { m1: 0.105 * w, c1: 0.325 * w, m2: 0.575 * w, c2: 0.8 * w }; // the boxes' centres
	ctx.lineWidth = 1.5;
	ctx.lineJoin = "round";
	/** through the points, an arrowhead at the last */
	const line = (color, weight, ...points) => {
		if (weight <= 0) return;
		ctx.strokeStyle = ctx.fillStyle = color;
		ctx.globalAlpha = 0.35 + 0.65 * Math.min(1, weight);
		const [px, py] = points[points.length - 2], [ex, ey] = points[points.length - 1];
		const dx = Math.sign(ex - px), dy = Math.sign(ey - py);
		ctx.beginPath();
		points.slice(0, -1).forEach(([a, b], i) => (i ? ctx.lineTo(a, b) : ctx.moveTo(a, b)));
		ctx.lineTo(ex - 3 * dx, ey - 3 * dy);
		ctx.stroke();
		ctx.beginPath();
		ctx.moveTo(ex, ey);
		ctx.lineTo(ex - 4 * dx - 3 * dy, ey - 4 * dy - 3 * dx);
		ctx.lineTo(ex - 4 * dx + 3 * dy, ey - 4 * dy + 3 * dx);
		ctx.fill();
		ctx.globalAlpha = 1;
	};
	/** a rounded box's path (arcTo: every browser has it) */
	const round = (l, t, bw, bh, r = 2.5) => {
		ctx.moveTo(l + r, t);
		ctx.arcTo(l + bw, t, l + bw, t + bh, r);
		ctx.arcTo(l + bw, t + bh, l, t + bh, r);
		ctx.arcTo(l, t + bh, l, t, r);
		ctx.arcTo(l, t, l + bw, t, r);
		ctx.closePath();
	};
	const box = (color, cx, cy, n, filled) => {
		ctx.strokeStyle = ctx.fillStyle = color;
		ctx.beginPath();
		round(cx - half + 0.75, cy - half + 0.75, OP - 1.5, OP - 1.5);
		ctx.stroke();
		if (filled) {
			ctx.fill();
			ctx.fillStyle = ink;
		}
		ctx.font = `bold 10px ${css.fontFamily}`;
		ctx.textAlign = "center";
		ctx.textBaseline = "middle";
		ctx.fillText(n, cx, cy + 0.75);
		ctx.textAlign = "left";
		ctx.textBaseline = "alphabetic";
	};
	/** a control's value, or the most slots make of it */
	const most = (v, range) => Math.max(v, range?.[1] ?? 0);
	// each way's depth: as set, else half of what slots reach
	const set = 2 * fm[2].osc1 - 1, [lo, hi] = algo.range.osc1 ?? [fm[2].osc1, fm[2].osc1];
	const depth = (as, reach) => (as > 0 ? 0.45 + 0.55 * as : reach > 0.01 ? 0.01 + 0.1 * reach : 0);
	const toMod = depth(-set, 1 - 2 * lo), toCar = depth(set, 2 * hi - 1);

	const from = x.c1 + half + 1;
	line(color1, most(algo.level, algo.range.level), [from, top], [end, top]);
	line(color1, toMod, [x.c1, top + half], [x.c1, low], [x.m2 - half, low]);
	line(color1, toCar, [from, top], [x.c2, top], [x.c2, low - half]);
	line(color2, most(fm[2].amount, algo.range.amount2), [x.m2 + half, low], [x.c2 - half, low]);
	line(color2, 1, [x.c2 + half, low], [end, low]);
	if (engineOf(1) === "fm") {
		line(color1, most(fm[1].amount, algo.range.amount1), [x.m1 + half, top], [x.c1 - half, top]);
		box(color1, x.m1, top, "1", false);
		box(color1, x.c1, top, "1", true);
	} else {
		const left = x.m1 - half, wide = x.c1 + half - left;
		ctx.fillStyle = color1;
		ctx.beginPath();
		round(left, top - half, wide, OP);
		ctx.fill();
		const glyph = ENGINES_SHOWN.find((e) => e.key === engineOf(1)).glyph, k = 0.62;
		ctx.save();
		ctx.translate(left + wide / 2 - 16 * k, top - 9 * k);
		ctx.scale(k, k);
		ctx.strokeStyle = ink;
		ctx.lineWidth = 1.5 / k;
		ctx.lineCap = "round";
		ctx.stroke(new Path2D(glyph));
		ctx.restore();
	}
	box(color2, x.m2, low, "2", false);
	box(color2, x.c2, low, "2", true);
}

/** the size each display was last drawn at, none while its picture is out of date */
const drawnSize = new WeakMap();
const sizeOf = (c) => `${c.clientWidth} ${c.clientHeight}`;

function render(num) {
	for (const canvas of canvasesFor(num)) draw(canvas, num);
}

function draw(canvas, num) {
	const isPad = canvas.dataset.pad !== undefined;
	const m = engineOf(num);
	if (!canvas.clientWidth) { // hidden (another engine's, another page): drawn when shown
		drawnSize.delete(canvas);
		return;
	}
	drawnSize.set(canvas, sizeOf(canvas));
	const { ctx, W, H, color } = setup(canvas);
	const s = state[num];
	if (isPad) {
		const css = getComputedStyle(canvas);
		const mags = s.csv ? s.csv.split(",").map((x) => -Number(x)) : null;
		drawSpectrumPad(ctx, W, H, color, mags, s, css.getPropertyValue("--line") || "#615953", css.getPropertyValue("--ink-off") || "#9a928a");
		return;
	}
	const ink = () => getComputedStyle(canvas).getPropertyValue("--ink-off") || "#9a928a";
	if (canvas.dataset.picture === "set") return drawWaveSet(canvas, ctx, W, H, color, s);
	if (canvas.dataset.picture === "ring") {
		drawRing(num, ctx, 0, 0, W, H, color);
		return names(ctx, ink(), [`${RING_SECONDS} s`, W - 5, "right"]);
	}
	if (m === "blep") {
		// pulse edges need enough points to look vertical
		traceCycles(ctx, W, H, color, 200, (i) => vaSample(s.wave, s.pw, i / 200));
		if (s.lv.pw !== undefined) traceCycles(ctx, W, H, LIVE, 200, (i) => vaSample(s.wave, s.lv.pw, i / 200), 5, 1.5);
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
			traceCycles(ctx, W, H, color, v.length, (i) => (v[i] - mid) / range);
			if (DESK && m === "wt" && s.lv.wave !== undefined) liveTable(ctx, W, H, s);
		}
	}
	else if (m === "exc") renderExciter(num, ctx, W, H, color, ink(), !!canvas.closest(".oscblock.core"));
	else if (m === "fm") {
		// OSC 1 In: OSC 1's own cycle where it plays FM too, else a sine
		const e1 = engineOf(1);
		const other = e1 === "off" ? null : e1 === "fm" ? fm[1] : {};
		const y = fmCycle(fm[num], other);
		// half the display is the algorithm, the wave one repeat then
		const fed = num === 2 && isFed(), x = fed ? Math.max(Math.round(W / 2), ALGO_MIN) : 0;
		// y[last] closes the repeat (= y[0]): one repeat is y.length - 1 points
		const wave = (y, colour, pad, width) => {
			const at = (i) => Math.max(-1, Math.min(1, y[i % (y.length - 1)]));
			trace(ctx, W - x, H, colour, (y.length - 1) * (fed ? 1 : CYCLES), at, pad, width);
		};
		if (fed) drawAlgorithm(ctx, x, H, canvas);
		ctx.save();
		ctx.translate(x, 0);
		wave(y, color);
		const lv = s.lv;
		if (lv.amount !== undefined || lv.feedback !== undefined || lv.osc1 !== undefined) {
			const z = fmCycle({ ...fm[num], amount: lv.amount ?? fm[num].amount, feedback: lv.feedback ?? fm[num].feedback, osc1: lv.osc1 ?? fm[num].osc1 }, other);
			wave(z, LIVE, 5, 1.5);
		}
		ctx.restore();
	}
	else if (m === "west") {
		const y = westCycle(west[num]);
		const clamp = (v) => Math.max(-1, Math.min(1, v));
		traceCycles(ctx, W, H, color, y.length - 1, (i) => clamp(y[i]));
		const lv = s.lv;
		if (lv.timbre !== undefined || lv.index !== undefined) {
			const z = westCycle({ ...west[num], timbre: lv.timbre ?? west[num].timbre, index: lv.index ?? west[num].index });
			traceCycles(ctx, W, H, LIVE, z.length - 1, (i) => clamp(z[i]), 5, 1.5);
		}
	}
	else if (m === "gran") drawGrains(ctx, W, H, color, num);
	else if (m === "modal") drawModes(ctx, W, H, color, num);
	// Wavetable / Additive before the engine's first push: stays empty
}

/** Modal: each partial a line at its frequency (log, 1 … MODAL_SPAN × the
 * fundamental), as high as it sounds, the faint ones dimmer */
function drawModes(ctx, W, H, color, num) {
	const span = Math.log2(MODAL_SPAN), x0 = 3, w = W - 6;
	ctx.strokeStyle = color;
	ctx.lineWidth = 1.5;
	for (const { ratio, level } of modalModes(modal[num])) {
		const x = x0 + (Math.log2(ratio) / span) * w;
		const h = Math.max(1, level * (H - 6));
		ctx.globalAlpha = 0.35 + 0.65 * level;
		ctx.beginPath();
		ctx.moveTo(x, H - 3);
		ctx.lineTo(x, H - 3 - h);
		ctx.stroke();
	}
	ctx.globalAlpha = 1;
}

/** Granular: Position, Width, Spray of each oscillator (0..1 values), OSC 2's
 * Movement and Reverse for the recording's picture */
const gran = { 1: { position: 0, width: 0.5, spray: 0 }, 2: { position: 0, width: 0.5, spray: 0, movement: 0.75, reverse: 0 } };

/** OSC 1 as the source: its recording as a line of 2.5 s with a tick every
 * half second (LiveGrains). While the note is followed now is at the right
 * and the grains start Position behind it; slower, the note starts at the
 * left. There the band is where they start (± Spray) and read (Width), its
 * arrow which way they play, both with Reverse in between. */
function drawRecording(ctx, W, H, color) {
	const g = gran[2], follow = liveFollows(g.movement);
	const at = (g.position * g.position) * W, width = ((0.005 * Math.pow(100, g.width)) / LIVE_SECONDS) * W, spray = ((g.spray * g.spray) / LIVE_SECONDS) * W;
	const x0 = follow ? W - at : at;
	const from = Math.max(0, x0 - spray - (g.reverse > 0 ? width : 0));
	const to = Math.min(W, x0 + (follow ? 0 : spray) + (g.reverse < 1 ? width : 0));
	ctx.fillStyle = color;
	ctx.globalAlpha = 0.16;
	ctx.fillRect(from, 1, Math.max(to - from, 1.5), H - 2);
	ctx.globalAlpha = 0.75;
	const y = H - 5;
	ctx.fillRect(0, y, W, 1);
	for (let k = 0; k <= 5; k++) ctx.fillRect(Math.min(W - 1, (k / 5) * W), y - 3, 1, 7);
	ctx.globalAlpha = 1;
	ctx.fillRect(Math.max(0, Math.min(Math.round(x0), W - 2)), 0, 2, H);
	// the arrow keeps clear of the ends and of the source's name (opposite the start: samples.js)
	const ax = follow ? Math.max(W * 0.45, Math.min(W - 16, x0)) : Math.max(16, Math.min(W * 0.6, x0)), ay = H / 2 - 2, L = 11;
	ctx.strokeStyle = color;
	ctx.lineWidth = 2;
	ctx.beginPath();
	ctx.moveTo(ax - L, ay);
	ctx.lineTo(ax + L, ay);
	for (const d of [g.reverse < 1 ? 1 : 0, g.reverse > 0 ? -1 : 0]) {
		if (!d) continue;
		ctx.moveTo(ax + d * (L - 5), ay - 5);
		ctx.lineTo(ax + d * L, ay);
		ctx.lineTo(ax + d * (L - 5), ay + 5);
	}
	ctx.stroke();
}

/** the sample's outline, start to end; where grains start (Position) and
 * how far the first grain reaches from there (Width, ± Spray), a band */
function drawGrains(ctx, W, H, color, num) {
	if (sampleOf(num).live) return drawRecording(ctx, W, H, color);
	const smp = sampleOf(num).sample;
	if (!smp || !smp.outline.length) return;
	const o = smp.outline, bins = o.length / 2, mid = H / 2, amp = H / 2 - 2;
	const g = gran[num], sec = Math.max(smp.seconds, 1e-3);
	// GranularOscillator laws: Width 5 ms · 100^v, Spray ±1 s · v²
	const widthS = 0.005 * Math.pow(100, g.width), sprayS = g.spray * g.spray;
	const x0 = g.position * W;
	const from = x0 - (sprayS / sec) * W, to = x0 + ((widthS + sprayS) / sec) * W;
	ctx.fillStyle = color;
	ctx.globalAlpha = 0.16;
	ctx.fillRect(from, 1, Math.max(to - from, 1.5), H - 2);
	if (to > W) ctx.fillRect(0, 1, to - W, H - 2); // the sample is read as a loop
	ctx.globalAlpha = 0.75;
	for (let x = 0; x < W; x++) {
		const a = Math.floor((x / W) * bins), b = Math.max(a + 1, Math.floor(((x + 1) / W) * bins));
		let lo = 0, hi = 0;
		for (let i = a; i < b && i < bins; i++) {
			lo = Math.min(lo, o[2 * i]);
			hi = Math.max(hi, o[2 * i + 1]);
		}
		ctx.fillRect(x, mid - hi * amp, 1, Math.max((hi - lo) * amp, 1));
	}
	ctx.globalAlpha = 1;
	ctx.fillRect(Math.min(Math.round(x0), W - 2), 0, 2, H);
}

/** the Table's wave where modulation has it, from the Wave Set (a blend of
 * two neighbours, as WaveTables.waveValues), scaled like the engine's trace */
function liveTable(ctx, W, H, s) {
	if (!waveSets) return loadWaveSets();
	const frames = waveSets[Math.max(0, Math.min(waveSets.length - 1, Math.floor(s.set * waveSets.length)))];
	const last = frames.length - 1;
	const pos = Math.max(0, Math.min(1, s.lv.wave)) * last;
	const k = Math.min(Math.floor(pos), last - 1), mix = pos - k;
	const a = frames[k], b = frames[k + 1], n = a.length;
	const y = Array.from({ length: n }, (_, i) => a[i] * (1 - mix) + b[i] * mix);
	const min = Math.min(...y), max = Math.max(...y);
	const mid = (min + max) / 2, range = Math.max((max - min) / 2, 1e-6);
	traceCycles(ctx, W, H, LIVE, n, (i) => (y[i] - mid) / range, 5, 1.5);
}

const liveTodo = new Set();
/** a live value moved: that oscillator's displays, once per frame */
function scheduleLive(num) {
	const asked = liveTodo.size > 0;
	liveTodo.add(num);
	if (asked) return;
	requestAnimationFrame(() => {
		for (const n of liveTodo) render(n);
		liveTodo.clear();
	});
}

const renderTodo = new Set();
/** oscillator num's displays, both oscillators' without one, once per frame */
function scheduleRender(num) {
	const asked = renderTodo.size > 0;
	for (const n of num ? [num] : [1, 2]) renderTodo.add(n);
	if (asked) return;
	requestAnimationFrame(() => {
		const todo = [...renderTodo];
		renderTodo.clear();
		todo.forEach(render);
	});
}

export function initFaderScopes() {
	readLive();
	onDaylight(() => {
		readLive();
		scheduleRender();
	});
	// the Wave Set picture's live line: its canvas alone is drawn again
	for (const num of [1, 2]) {
		document.querySelectorAll(`canvas[data-scope="${num}"][data-picture="set"]`).forEach((canvas) => {
			onLive(`/osc/${num}/wave`, canvas, (v) => {
				state[num].lv.wave = v;
				if (engineOf(num) === "wt") draw(canvas, num);
			});
		});
		// the desktop: every display of the oscillator
		const first = DESK && document.querySelector(`canvas[data-scope="${num}"]`);
		if (!first) continue;
		for (const [key, path] of Object.entries(livePaths(num))) {
			onLive(path, first, (v) => {
				state[num].lv[key] = v;
				scheduleLive(num);
			});
		}
	}
	for (const num of [1, 2]) {
		socket.onParam(`/osc/${num}/wave`, (v) => {
			state[num].wave = v;
			scheduleRender(num);
		});
		socket.onParam(`/osc/${num}/waveset`, (v) => {
			state[num].set = v;
			if (engineOf(num) === "wt") scheduleRender(num);
		});
		socket.onParam(`/osc/${num}/pw`, (v) => {
			state[num].pw = v;
			scheduleRender(num);
		});
		socket.onCommand(`/waveform/osc${num}`, (_p, csv) => {
			state[num].csv = csv;
			scheduleRender(num);
		});
		// the pad's formant window
		for (const key of ["formant", "focus"]) {
			socket.onParam(`/osc/${num}/add/${key}`, (v) => {
				state[num][key] = v;
				if (engineOf(num) === "add") scheduleRender(num);
			});
		}
	}
	// which partials the sounding note's Nyquist fade cuts, per oscillator
	socket.onCommand("/add/nyquist", (_p, value) => {
		const parts = String(value).trim().split(";");
		for (const num of [1, 2]) state[num].nyq = (parts[num - 1] || "").split(",").map(Number);
		if ([1, 2].some((n) => engineOf(n) === "add")) scheduleRender();
	});
	for (const num of [1, 2]) {
		for (const key of ["excite", "damping", "decay", "position"]) {
			socket.onParam(EXC_PATHS[num][key], (v) => {
				exc[num][key] = v;
				if (engineOf(num) === "exc") scheduleRender(num);
			});
		}
	}
	for (const num of [1, 2]) {
		for (const key of Object.keys(fm[num])) {
			socket.onParam(`/osc/${num}/fm/${key}`, (v) => {
				fm[num][key] = v;
				if (engineOf(num) === "fm") scheduleRender(num);
				if (num === 1 && isFed()) scheduleRender(2);
			});
		}
	}
	// what else the algorithm shows
	socket.onParam(ALGO_RANGES.level, (v) => {
		algo.level = v;
		if (isFed()) scheduleRender(2);
	});
	const display2 = document.querySelector('canvas[data-scope="2"]');
	for (const [key, path] of Object.entries(ALGO_RANGES)) {
		onRange(path, display2, (range) => {
			algo.range[key] = range;
			if (engineOf(2) === "fm") scheduleRender(2);
		});
	}
	for (const num of [1, 2]) {
		for (const key of Object.keys(west[num])) {
			if (key === "modsrc" && num === 1) continue;
			socket.onParam(`/osc/${num}/west/${key}`, (v) => {
				west[num][key] = v;
				if (engineOf(num) === "west") scheduleRender(num);
			});
		}
	}
	for (const num of [1, 2]) {
		for (const key of Object.keys(modal[num])) {
			socket.onParam(`/osc/${num}/modal/${key}`, (v) => {
				modal[num][key] = v;
				if (engineOf(num) === "modal") scheduleRender(num);
			});
		}
	}
	for (const num of [1, 2]) {
		for (const key of Object.keys(gran[num])) {
			socket.onParam(`/osc/${num}/gran/${key}`, (v) => {
				gran[num][key] = v;
				if (engineOf(num) === "gran") scheduleRender(num);
			});
		}
	}
	onSample((num) => {
		if (engineOf(num) === "gran") scheduleRender(num);
	});
	for (const num of [1, 2]) {
		socket.onParam(`/osc/${num}/tuning`, (v) => {
			tuning[num].semi = v;
			if (engineOf(num) === "exc") scheduleRender(num);
		});
		socket.onParam(`/osc/${num}/tuning/fine`, (v) => {
			tuning[num].fine = v;
			if (engineOf(num) === "exc") scheduleRender(num);
		});
	}
	for (const num of [1, 2]) {
		let last = engineOf(num);
		socket.onParam(ENGINE_PATHS[num], (v) => {
			const key = modeKeyOf(v);
			if (key === last) return;
			last = key;
			state[num].csv = null; // the previous engine's shape; the new one's follows in the same frame
			scheduleRender(num);
			if (num === 1 && engineOf(2) === "fm") scheduleRender(2); // OSC 1 may feed it
		});
	}
	// sizes are known only once a page is laid out: redraw a display when
	// its page is first shown (hidden pages have no size)
	// (at once, in the frame it shows in, and only if it isn't up to date).
	// A hidden one is out of date: the Pi's WebKit loses the picture of a
	// large canvas (the additive pad) while it is hidden
	const resize = new ResizeObserver((entries) => {
		for (const { target: c } of entries) {
			if (!c.clientWidth) drawnSize.delete(c);
			else if (drawnSize.get(c) !== sizeOf(c)) draw(c, Number(c.dataset.scope));
		}
	});
	for (const num of [1, 2]) canvasesFor(num).forEach((c) => resize.observe(c));
	scheduleRender();
}
