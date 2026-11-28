// XY pad and compact knobs for the fader UI.
//
// <div class="xypad" data-x="/path" data-y="/path" data-xlabel data-ylabel>
//   Absolute: the point jumps to the finger (a performance control) — e.g.
//   filter resonance (x) and cutoff (y): the pad is taller than wide, and
//   cutoff needs the finer control. The value row lists y first.
// <div class="knob" data-osc="/path" data-label="Drive">
//   Compact control for parameters that are set rather than played: a 270°
//   arc with the value inside; vertical drag, 160 px for the full range.
//
// Values come from / go to the synth like the faders' (which stay in the DOM,
// hidden in this view). Labels arrive via the prefix subscription because
// the faders own the exact-path /label subscriptions.

import { socket } from "./socket.js";

const SVGNS = "http://www.w3.org/2000/svg";
const clamp01 = (v) => Math.min(1, Math.max(0, v));
const KNOB_RANGE_PX = 160;
const INSET = 13; // px, = half the XY dot (see fader.css)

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

function hideFaders(el, paths) {
	const mod = el.closest(".mod");
	for (const p of paths) mod.querySelector(`.tf[data-osc="${p}"]`)?.classList.add("env-fader");
}

class XYPad {
	constructor(el) {
		this.el = el;
		this.px = el.dataset.x;
		this.py = el.dataset.y;
		this.v = [0, 0];
		this.dragging = false;
		el.innerHTML = `
			<div class="xy-field">
				<div class="xy-grid"></div>
				<div class="xy-h"></div><div class="xy-v"></div><div class="xy-dot"></div>
			</div>
			<div class="xy-values"><span><b>${el.dataset.ylabel}</b> <span class="xy-yv"></span></span><span><b>${el.dataset.xlabel}</b> <span class="xy-xv"></span></span></div>`;
		this.field = el.querySelector(".xy-field");
		socket.onParam(this.px, (v) => {
			if (!this.dragging) this.set(v, this.v[1]);
		});
		socket.onParam(this.py, (v) => {
			if (!this.dragging) this.set(this.v[0], v);
		});
		onLabel(this.px, (t) => (el.querySelector(".xy-xv").textContent = t));
		onLabel(this.py, (t) => (el.querySelector(".xy-yv").textContent = t));
		hideFaders(el, [this.px, this.py]);

		const at = (e) => {
			// the point travels inside an inset of half its size
			const r = this.field.getBoundingClientRect();
			const x = clamp01((e.clientX - r.left - INSET) / (r.width - 2 * INSET));
			const y = clamp01(1 - (e.clientY - r.top - INSET) / (r.height - 2 * INSET));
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
	}
}

class Knob {
	constructor(el) {
		this.el = el;
		this.path = el.dataset.osc;
		this.v = 0;
		this.drag = null;
		el.innerHTML = `
			<svg viewBox="0 0 60 60">
				<path class="knob-track" d="${arc(1)}"/>
				<path class="knob-fill" d=""/>
			</svg>
			<span class="knob-value"></span>
			<label>${el.dataset.label}</label>`;
		this.fill = el.querySelector(".knob-fill");
		this.valueEl = el.querySelector(".knob-value");
		socket.onParam(this.path, (v) => {
			if (!this.drag) this.set(v);
		});
		onLabel(this.path, (t) => (this.valueEl.textContent = t));
		hideFaders(el, [this.path]);

		el.addEventListener("pointerdown", (e) => {
			this.drag = { y: e.clientY, start: this.v };
			el.setPointerCapture(e.pointerId);
			el.classList.add("active");
			e.preventDefault();
		});
		el.addEventListener("pointermove", (e) => {
			if (!this.drag) return;
			const v = clamp01(this.drag.start + (this.drag.y - e.clientY) / KNOB_RANGE_PX);
			if (Math.abs(v - this.v) > 0.0005) {
				socket.send(this.path, v);
				this.set(v);
			}
		});
		const end = () => {
			this.drag = null;
			el.classList.remove("active");
		};
		el.addEventListener("pointerup", end);
		el.addEventListener("pointercancel", end);
	}

	set(v) {
		this.v = v;
		this.fill.setAttribute("d", v > 0.001 ? arc(v) : "");
	}
}

/** SVG arc path for a 270° knob, from 7:30 o'clock clockwise, fraction f */
function arc(f) {
	const cx = 30, cy = 30, r = 24;
	const a0 = (135 * Math.PI) / 180;
	const a1 = a0 + (270 * Math.PI * f) / 180;
	const x0 = cx + r * Math.cos(a0), y0 = cy + r * Math.sin(a0);
	const x1 = cx + r * Math.cos(a1), y1 = cy + r * Math.sin(a1);
	const large = 270 * f > 180 ? 1 : 0;
	return `M ${x0.toFixed(2)} ${y0.toFixed(2)} A ${r} ${r} 0 ${large} 1 ${x1.toFixed(2)} ${y1.toFixed(2)}`;
}

export function initPads() {
	document.querySelectorAll(".xypad").forEach((el) => new XYPad(el));
	document.querySelectorAll(".knob").forEach((el) => new Knob(el));
}
