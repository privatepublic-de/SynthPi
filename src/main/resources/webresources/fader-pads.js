// XY pad for the fader UI.
//
// <div class="xypad" data-x="/path" data-y="/path" data-type="/path" data-xlabel data-ylabel>
//   Absolute: the point jumps to the finger (a performance control) — the
//   filter's cutoff (x) and resonance (y). Behind the point: the filter's
//   response curve for that cutoff, resonance and type (data-type), on a
//   frequency axis laid out like the cutoff control, so its peak sits under
//   the point.
// <div class="xypad" data-spectrum="n" ...>: the additive oscillator n's
//   formant: Formant (x) and Focus (y). Behind the point: its partials as
//   24 bands laid out like the Formant control, and the formant window
//   (fader-scope.js draws both into the canvas[data-scope]). At Focus 0 the
//   formant is off: the point is drawn hollow.
// The additive pad's row of short faders below it (.pad-faders) are plain
// TouchFaders (fader.js).
//
// Values come from / go to the synth like the faders' (the additive
// module's own faders stay in the DOM, hidden in this view; the filter's show
// under the pad). Labels arrive via the prefix subscription because
// the faders own the exact-path /label subscriptions.

import { socket } from "./socket.js";
import { onLive } from "./modview.js";

const SVGNS = "http://www.w3.org/2000/svg";
const clamp01 = (v) => Math.min(1, Math.max(0, v));
// an axis name a slot can aim at (layout.js xmod / ymod): its routing sheet's pill (modsources.js)
const mtx = (codes) => (codes ? ` data-mtx="${codes}"` : "");
export const INSET = 13; // px, = half the XY dot (see fader.css)

/** /label/<path> -> callback(text); one shared prefix subscription */
const labelSubs = new Map();
let labelHooked = false;
function onLabel(path, cb) {
	const key = `/label${path}`;
	if (!labelSubs.has(key)) labelSubs.set(key, []);
	labelSubs.get(key).push(cb);
	if (!labelHooked) {
		labelHooked = true;
		socket.onPrefix("/label/", (p, value) => {
			const subs = labelSubs.get(p);
			// "0,34s" -> "0.34s"; unitless "50,0" -> "50" (as the faders show)
			const text = value.replace(",", ".").replace(/^(-?\d+)\.0$/, "$1");
			if (subs) for (const cb2 of subs) cb2(text);
		});
	}
}

/** hide the module's vertical faders for these paths in the pad view */
function hideFaders(el, paths) {
	const mod = el.closest(".mod");
	// (not the pad's own faders below it)
	for (const p of paths) {
		for (const f of mod.querySelectorAll(`.tf[data-osc="${p}"]`)) {
			if (!f.closest(".pad-faders")) f.classList.add("env-fader");
		}
	}
}

// ---- filter response (MultiModeFilter.java) ----------------------------------
// The cutoff control v gives MAX·v⁴ Hz, at least 20 Hz, for every type; the pad's
// x axis is v, so the frequency at x is MAX·x⁴. Both filters are bilinear
// (prewarped to the cutoff), so the analog prototype at the warped frequency
// tan(πf/fs)/tan(πfc/fs) is the exact digital response. Drive and key
// tracking (×1 at A4) are left out.
const FS = 48000;
const F_MAX = FS * 0.45;
const F_MIN = 20;
const MIN_DAMP = 2 * (1 - Math.pow(0.99, 0.25));
const TYPES = 6; // LP24, LP12, BP, HP, Notch, Allpass (P.FilterType)
const DB_TOP = 30; // pad height: +30 dB (top) … −42 dB (bottom)
const DB_BOTTOM = -42;
const CURVE_STEP = 3; // px between curve points

/** gain in dB at frequency f for cutoff fc, resonance 0..1, type index */
function responseDb(f, fc, res, type) {
	const w = Math.tan((Math.PI * Math.min(f, FS * 0.499)) / FS) / Math.tan((Math.PI * fc) / FS);
	let re, im; // H(jw) = num / den
	if (type === 0) {
		// 24 dB ladder: H = G⁴ / (1 + K·G⁴), G = 1/(1+s), K = 4·res
		// → 1 / ((1+s)⁴ + K)
		const K = 4 * res;
		// (1+jw)² = 1−w² + 2jw; squared again
		const a = 1 - w * w, b = 2 * w;
		const dr = a * a - b * b + K, di = 2 * a * b;
		return -10 * Math.log10(dr * dr + di * di);
	}
	// 12 dB SVF: D = s² + k·s + 1, damping k = 2(1 − res^¼), at least MIN_DAMP
	const k = Math.max(2 * (1 - Math.pow(res, 0.25)), MIN_DAMP);
	const dr = 1 - w * w, di = k * w;
	switch (type) {
		case 1: re = 1; im = 0; break; //            low: 1
		case 2: re = 0; im = w; break; //            band: s
		case 3: re = -w * w; im = 0; break; //       high: s²
		case 4: re = 1 - w * w; im = 0; break; //    notch: s² + 1
		default: re = 1 - w * w; im = w; //          "allpass": low + band + high = s² + s + 1
	}
	return 10 * Math.log10((re * re + im * im) / (dr * dr + di * di) + 1e-12);
}

class XYPad {
	constructor(el) {
		this.el = el;
		this.px = el.dataset.x;
		this.py = el.dataset.y;
		this.pt = el.dataset.type;
		this.spectrum = el.dataset.spectrum;
		this.v = [0, 0];
		this.type = 0;
		this.size = [0, 0];
		this.dragging = false;
		const back = this.spectrum
			? `<canvas class="xy-spectrum" data-scope="${this.spectrum}" data-pad></canvas>`
			: `<svg class="xy-curve" aria-hidden="true">
					<g class="xy-grid"></g>
					<path class="xy-area"/><path class="xy-line"/><path class="xy-live-line"/>
				</svg>`;
		el.innerHTML = `
			<div class="xy-field">
				${back}
				<div class="xy-h"></div><div class="xy-v"></div><div class="xy-dot"></div>
			</div>
			<div class="xy-values"><span${mtx(el.dataset.xmtx)}><b>${el.dataset.xlabel}</b> <span class="xy-xv"></span></span><span${mtx(el.dataset.ymtx)}><b>${el.dataset.ylabel}</b> <span class="xy-yv"></span></span></div>`;
		this.field = el.querySelector(".xy-field");
		this.svg = el.querySelector(".xy-curve");
		this.gridEl = el.querySelector(".xy-grid");
		this.area = el.querySelector(".xy-area");
		this.line = el.querySelector(".xy-line");
		this.liveLine = el.querySelector(".xy-live-line");
		// the desktop also draws the curve where modulation has it now (the
		// Pi only the dot: a whole curve thirty times a second is too much there)
		this.live = [undefined, undefined];
		if (!this.spectrum && document.body.classList.contains("desk")) {
			onLive(this.px, el, (v) => this.setLive(0, v));
			onLive(this.py, el, (v) => this.setLive(1, v));
		}
		socket.onParam(this.px, (v) => {
			if (!this.dragging) this.set(v, this.v[1]);
		});
		socket.onParam(this.py, (v) => {
			if (!this.dragging) this.set(this.v[0], v);
		});
		if (this.pt)
			socket.onParam(this.pt, (v) => {
				this.type = Math.round(v * (TYPES - 1));
				this.draw();
			});
		onLabel(this.px, (t) => (el.querySelector(".xy-xv").textContent = t));
		onLabel(this.py, (t) => (el.querySelector(".xy-yv").textContent = t));
		hideFaders(el, [this.px, this.py]);
		// hidden until its view is shown: draw once it has a size
		new ResizeObserver(() => {
			this.size = [this.field.clientWidth, this.field.clientHeight];
			this.drawGrid();
			this.draw();
		}).observe(this.field);

		const at = (e) => {
			// the point travels inside an inset of half its size
			const r = this.field.getBoundingClientRect();
			// INSET is in layout px; the rect in screen px (a zoomed desktop pane)
			const ins = INSET * (r.width / this.field.clientWidth || 1);
			const x = clamp01((e.clientX - r.left - ins) / (r.width - 2 * ins));
			const y = clamp01(1 - (e.clientY - r.top - ins) / (r.height - 2 * ins));
			if (Math.abs(x - this.v[0]) > 0.0005) socket.send(this.px, x);
			if (Math.abs(y - this.v[1]) > 0.0005) socket.send(this.py, y);
			this.set(x, y);
		};
		this.field.addEventListener("pointerdown", (e) => {
			this.dragging = true;
			this.field.setPointerCapture(e.pointerId);
			this.el.classList.add("active");
			at(e);
			e.preventDefault();
		});
		this.field.addEventListener("pointermove", (e) => this.dragging && at(e));
		const end = () => {
			this.dragging = false;
			this.el.classList.remove("active");
		};
		this.field.addEventListener("pointerup", end);
		this.field.addEventListener("pointercancel", end);
	}

	set(x, y) {
		this.v = [x, y];
		this.field.style.setProperty("--x", x);
		this.field.style.setProperty("--y", y);
		if (this.spectrum) this.el.classList.toggle("xy-off", y <= 0);
		this.draw();
	}

	/** x pixel of cutoff-control position v (the point's inset) */
	xOf(v) {
		return INSET + v * (this.size[0] - 2 * INSET);
	}

	yOfDb(db) {
		return ((DB_TOP - db) / (DB_TOP - DB_BOTTOM)) * this.size[1];
	}

	/** decades (100 Hz, 1 kHz, 10 kHz) and the 0 dB line */
	drawGrid() {
		const [w, h] = this.size;
		if (!w || !h || this.spectrum) return;
		this.svg.setAttribute("viewBox", `0 0 ${w} ${h}`);
		let g = "";
		for (const [f, text] of [[100, "100"], [1000, "1k"], [10000, "10k"]]) {
			const x = this.xOf(Math.pow(f / F_MAX, 0.25)).toFixed(1);
			g += `<line x1="${x}" x2="${x}" y1="0" y2="${h}"/><text x="${(+x + 4).toFixed(1)}" y="15">${text}</text>`;
		}
		const y0 = this.yOfDb(0).toFixed(1);
		g += `<line class="xy-zero" x1="0" x2="${w}" y1="${y0}" y2="${y0}"/>`;
		this.gridEl.innerHTML = g;
	}

	setLive(axis, v) {
		this.live[axis] = v;
		if (this.livePending) return;
		this.livePending = true;
		requestAnimationFrame(() => {
			this.livePending = false;
			this.drawLive();
		});
	}

	drawLive() {
		const [x, y] = this.live;
		const on = x !== undefined || y !== undefined;
		this.liveLine.setAttribute("d", on && this.size[0] ? this.curve(x ?? this.v[0], y ?? this.v[1]) : "");
	}

	draw() {
		const [w, h] = this.size;
		if (!w || !h || this.spectrum) return;
		const d = this.curve(this.v[0], this.v[1]);
		this.line.setAttribute("d", d);
		this.area.setAttribute("d", `${d}L${w} ${h + 2}L0 ${h + 2}Z`);
		this.drawLive();
	}

	/** the response for cutoff and resonance positions 0..1, as path data */
	curve(cutoff, res) {
		const [w] = this.size;
		const fc = Math.max(F_MIN, F_MAX * Math.pow(cutoff, 4));
		const span = w - 2 * INSET;
		let d = "";
		for (let px = 0; ; px += CURVE_STEP) {
			if (px > w) px = w;
			const v = Math.max(0, (px - INSET) / span);
			const f = Math.max(1, F_MAX * v * v * v * v);
			const db = Math.min(DB_TOP + 2, Math.max(DB_BOTTOM - 2, responseDb(f, fc, res, this.type)));
			d += `${d ? "L" : "M"}${px} ${this.yOfDb(db).toFixed(1)}`;
			if (px === w) break;
		}
		return d;
	}
}

export function initPads() {
	document.querySelectorAll(".xypad").forEach((el) => new XYPad(el));
	// the module's faders the pad's own ones stand in for
	document.querySelectorAll(".padcol .pad-faders .tf").forEach((el) =>
		hideFaders(el, [el.dataset.osc]));
}
