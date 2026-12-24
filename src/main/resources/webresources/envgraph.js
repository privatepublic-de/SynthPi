// ADSR envelope graph with touch-draggable points (fader UI).
//
// <div class="envgraph" data-paths="A,D,S,R"> inside an envelope module.
// Segment widths follow the fader values (0..1), not real time: A, D and R
// each get up to `seg` pixels, the sustain plateau a fixed 0.6 seg — a 16 s
// release drawn to scale would squash everything else.
//
// With Loop on (data-loop) the engine repeats attack and a decay to zero and
// skips sustain (EnvADSR): that section gets a tinted band between two bars,
// and the release falls from half way up its end: a note can be let go at any
// level of the loop.
// Same picture with Sync, where the whole loop lasts the Decay note value.
// With Strike on (data-strike, the Amp Env) and no Loop every note is attack
// and a decay to zero, the key doesn't matter: the curve ends there, no
// sustain, no release.
// With One Shot on (data-oneshot, all but the Amp Env) and no Loop the decay
// goes straight on into the release: the curve without its sustain plateau.
//
// With a Delay (data-delay, all but the Amp Env) the curve starts after a flat
// lead-in as wide as its fader stands; the stages share what is left, so
// without one the picture is the same as an envelope's that has none.
//
// While a note plays, a hollow dot runs along the curve where the newest
// note's envelope is (modview.js), stepping as the live marks do. It moves
// evenly through a stage's width, as the stage does through its time.
//
// A touch grabs the nearest point and drags it relatively (no jump to the
// finger): A and R sideways, D/S sideways = decay, up/down = sustain. Times
// move at half the finger's speed for finer control; sustain 1:1.
// Values come from and go to the synth like the faders' (which stay in the
// DOM, hidden in graph view). A header chip (.envview) toggles graph/faders
// per module; the choice is remembered in this browser.

import { socket } from "./socket.js";
import { noteDots, onEnvelope } from "./modview.js";

const SVGNS = "http://www.w3.org/2000/svg";
const STORE_KEY = "synthpi.envview";
const NAMES = ["A", "D", "S", "R"];
const PAD = 14;
const HOLD = 0.6; // sustain plateau width in segments
const LOOP_GAP = 20; // looping or one shot: px from the decay's end to a release of 0, so both points can be grabbed

const clamp01 = (v) => Math.min(1, Math.max(0, v));

function loadViews() {
	try {
		return JSON.parse(localStorage.getItem(STORE_KEY)) || {};
	} catch (e) {
		return {};
	}
}

function saveView(id, graph) {
	try {
		const v = loadViews();
		v[id] = graph;
		localStorage.setItem(STORE_KEY, JSON.stringify(v));
	} catch (e) {
		/* private mode etc.: just not remembered */
	}
}

/** the lit sustain line starts clear of the decay's handle (px) */
const HELD_GAP = 12;

class EnvGraph {
	constructor(el) {
		this.el = el;
		this.paths = el.dataset.paths.split(",");
		this.values = [0, 0, 0, 0];
		this.delay = 0;
		this.loop = false;
		this.strike = false;
		this.oneShot = false;
		this.drag = null;

		this.svg = document.createElementNS(SVGNS, "svg");
		this.area = document.createElementNS(SVGNS, "path");
		this.area.setAttribute("class", "env-area");
		this.line = document.createElementNS(SVGNS, "path");
		this.line.setAttribute("class", "env-line");
		const shape = (cls) => {
			const p = document.createElementNS(SVGNS, "path");
			p.setAttribute("class", cls);
			return p;
		};
		this.band = shape("env-loop-band");
		this.marks = shape("env-loop-marks");
		this.svg.append(this.band, this.area, this.marks, this.line);
		this.dots = ["A", "D", "R"].map((n) => {
			const c = document.createElementNS(SVGNS, "circle");
			c.setAttribute("class", "env-dot");
			c.setAttribute("r", 9);
			this.svg.appendChild(c);
			return c;
		});
		this.valueRow = document.createElement("div");
		this.valueRow.className = "env-values";
		this.valueEls = NAMES.map((n, i) => {
			const s = document.createElement("span");
			s.innerHTML = `<b>${n}</b> <span></span>`;
			// each stage's value names its parameter: MIDI learn (learn.js)
			// arms the stage hovered here, and flashes it once learned
			s.dataset.osc = this.paths[i];
			this.valueRow.appendChild(s);
			return s.querySelector("span");
		});
		el.append(this.svg, this.valueRow);
		// elements over the graph, not circles in it: the Pi's browser draws a
		// whole SVG again when something in it moves (three times the cost)
		this.placeDots = noteDots(this.valueRow);
		// notes resting at sustain light up its line instead: a level, not a point
		this.held = document.createElement("i");
		this.held.className = "env-held";
		this.held.hidden = true;
		this.valueRow.after(this.held);
		this.at = [];
		onEnvelope(this.paths[0], el, (at) => {
			this.at = at;
			this.placeLive();
		});
		// the module's faders for these parameters hide in graph view
		const mod = el.closest(".mod");
		for (const p of [...this.paths, el.dataset.delay]) mod.querySelector(`.tf[data-osc="${p}"]`)?.classList.add("env-fader");

		// once per update, and only on a page shown: draw() measures the graph,
		// a forced layout each time (the ResizeObserver below draws a graph
		// whose page comes up)
		const page = el.closest(".page");
		const redraw = socket.batched(() => {
			if (!page || page.classList.contains("shown")) this.draw();
		});
		this.paths.forEach((path, i) => {
			socket.onParam(path, (v) => {
				if (this.drag) return; // own echo while dragging
				this.values[i] = v;
				redraw();
			});
		});
		if (el.dataset.delay) {
			socket.onParam(el.dataset.delay, (v) => {
				this.delay = v;
				redraw();
			});
		}
		if (el.dataset.loop) {
			socket.onParam(el.dataset.loop, (v) => {
				this.loop = v > 0;
				redraw();
			});
		}
		if (el.dataset.strike) {
			socket.onParam(el.dataset.strike, (v) => {
				this.strike = v > 0;
				redraw();
			});
		}
		if (el.dataset.oneshot) {
			socket.onParam(el.dataset.oneshot, (v) => {
				this.oneShot = v > 0;
				redraw();
			});
		}
		// value labels, e.g. /label/amp/env/1=0,46s (prefix sub: the faders
		// own the exact-path label subscriptions)
		const labelIndex = new Map(this.paths.map((p, i) => [`/label${p}`, i]));
		socket.onPrefix("/label/", (path, value) => {
			const i = labelIndex.get(path);
			// "0,34s" -> "0.34s"; unitless sustain "100,0" -> "100" (as the faders)
			if (i === undefined) return;
			const t = value.trim().replace(",", ".");
			this.valueEls[i].textContent = /^-?\d+\.\d+$/.test(t) ? String(Math.round(parseFloat(t))) : t;
		});

		this.svg.addEventListener("pointerdown", (e) => this.down(e));
		this.svg.addEventListener("pointermove", (e) => this.move(e));
		this.svg.addEventListener("pointerup", () => this.up());
		this.svg.addEventListener("pointercancel", () => this.up());
		new ResizeObserver(() => this.draw()).observe(this.svg);
	}

	geometry() {
		const W = this.svg.clientWidth, H = this.svg.clientHeight;
		const seg = (W - 2 * PAD) / (3 + HOLD + this.delay);
		const top = PAD, bot = H - PAD, h = bot - top;
		const [a, d, s, r] = this.values;
		const x0 = PAD + this.delay * seg; // where the attack starts
		const xA = x0 + a * seg;
		const xD = xA + d * seg;
		const struck = this.strike && !this.loop; // decays to zero, no sustain (EnvADSR striking)
		const yS = this.loop || struck ? bot : top + (1 - s) * h;
		const oneShot = this.oneShot && !this.loop; // the release starts where the decay ends
		const xE = xD + (this.loop || struck ? LOOP_GAP : oneShot ? 0 : HOLD * seg);
		const xR = xE + (oneShot ? LOOP_GAP : 0) + r * seg;
		return { W, H, seg, h, top, bot, x0, pts: [[xA, top], [xD, yS], [xR, bot]], xE, yS };
	}

	draw() {
		const g = this.geometry();
		if (!g.W || !g.H) return;
		this.drawn = g;
		this.svg.setAttribute("viewBox", `0 0 ${g.W} ${g.H}`);
		const [[xA, yA], [xD, yS], [xR, yR]] = g.pts;
		// decay and release bend like an exponential fall
		const rise = `M ${PAD} ${g.bot} H ${g.x0} L ${xA} ${yA} Q ${xA} ${yS} ${xD} ${yS}`;
		const struck = this.strike && !this.loop;
		const line = this.loop
			? `${rise} M ${xD} ${(g.top + g.bot) / 2} Q ${xD} ${yR} ${xR} ${yR}`
			: struck ? rise
			: `${rise} L ${g.xE} ${yS} Q ${g.xE} ${yR} ${xR} ${yR}`;
		this.band.setAttribute("d", this.loop ? `M ${g.x0} 0 H ${xD} V ${g.H} H ${g.x0} Z` : "");
		this.marks.setAttribute("d", this.loop ? this.repeatMarks(g.x0, xD, g.H) : "");
		this.line.setAttribute("d", line);
		this.area.setAttribute("d", this.loop ? `${line} H ${xD} Z` : `${line} Z`);
		g.pts.forEach(([x, y], i) => {
			this.dots[i].setAttribute("cx", x);
			this.dots[i].setAttribute("cy", y);
		});
		// a strike has no release to grab
		this.dots[2].style.display = struck ? "none" : "";
		// from the decay's handle to where the release starts
		this.held.style.left = `${xD + HELD_GAP}px`;
		this.held.style.top = `${yS}px`;
		this.held.style.width = `${Math.max(0, g.xE - xD - HELD_GAP)}px`;
		this.placeLive();
	}

	/** the dots of the sounding notes' envelopes, on the curve as last drawn (no
	 * measuring: this runs thirty times a second); those at sustain light up
	 * its line, bright while the newest note is one of them */
	placeLive() {
		if (!this.drawn) return;
		const line = !this.loop && !this.strike && !this.oneShot;
		const rests = (at) => line && at >= 2 && at < 4;
		this.placeDots(this.at.map((at) => (at < 0 || rests(at) ? null : this.pointAt(at))));
		const hidden = !this.at.some(rests);
		if (this.held.hidden !== hidden) this.held.hidden = hidden;
		if (!hidden) this.held.classList.toggle("other", !rests(this.at[0]));
	}

	pointAt(at) {
		const g = this.drawn;
		const [[xA], [xD, yS], [xR]] = g.pts;
		const part = at % 1;
		// decay and release are drawn as Q curves: x goes with t², what is left
		// of the fall with (1 − t)²
		const left = (1 - Math.sqrt(part)) ** 2;
		let x, y;
		if (at >= 5) [x, y] = [PAD + part * (g.x0 - PAD), g.bot]; // its Delay
		else if (at < 1) [x, y] = [g.x0 + part * (xA - g.x0), g.bot - part * g.h];
		else if (at < 2) [x, y] = [xA + part * (xD - xA), yS - left * (yS - g.top)];
		else if (at < 4) [x, y] = [xD, yS] /* no sustain line: held on, decayed */;
		else {
			const from = this.loop ? xD : g.xE, level = this.loop ? (g.top + g.bot) / 2 : yS;
			[x, y] = [from + part * (xR - from), g.bot - left * (g.bot - level)];
		}
		return [`${x.toFixed(1)}px`, `${y.toFixed(1)}px`];
	}

	/** repeat bars as in a score, |: and :|, round the loop; without their
	 * dots where it is too short for them */
	repeatMarks(x1, x2, H) {
		const bars = `M ${x1} 0 V ${H} M ${x2} 0 V ${H}`;
		if (x2 - x1 < 56) return bars;
		const dot = (x, y) => ` M ${x} ${y} h 0`; // round caps make it a dot
		const y1 = H / 2 - 5, y2 = H / 2 + 5;
		return bars + dot(x1 + 7, y1) + dot(x1 + 7, y2) + dot(x2 - 7, y1) + dot(x2 - 7, y2);
	}

	down(e) {
		const rect = this.svg.getBoundingClientRect();
		// screen px per layout px: a zoomed desktop pane (desk.css --pz)
		const z = rect.width / this.svg.clientWidth || 1;
		const px = (e.clientX - rect.left) / z, py = (e.clientY - rect.top) / z;
		const g = this.geometry();
		let best = 0, bestD = Infinity;
		g.pts.forEach(([x, y], i) => {
			const dist = Math.hypot(x - px, y - py);
			// on (near) ties the later point wins: with A and D both ~0 they
			// overlap, and dragging D/S out first separates them
			if (dist <= bestD + 12) {
				bestD = dist;
				best = i;
			}
		});
		this.drag = { point: best, x: e.clientX, y: e.clientY, start: this.values.slice(), seg: g.seg * z, h: g.h * z };
		this.dots[best].classList.add("active");
		this.svg.setPointerCapture(e.pointerId);
		e.preventDefault();
	}

	move(e) {
		const d = this.drag;
		if (!d) return;
		// times at half speed: a segment is only ~80 px wide on the Pi, too
		// coarse for 1:1 (the point trails the finger instead)
		const dx = (e.clientX - d.x) / (2 * d.seg);
		const dy = (e.clientY - d.y) / d.h;
		const next = d.start.slice();
		if (d.point === 0) next[0] = clamp01(d.start[0] + dx);
		if (d.point === 1) {
			next[1] = clamp01(d.start[1] + dx);
			if (!this.loop && !this.strike) next[2] = clamp01(d.start[2] - dy); // no sustain in a loop or a strike
		}
		if (d.point === 2) next[3] = clamp01(d.start[3] + dx);
		next.forEach((v, i) => {
			if (Math.abs(v - this.values[i]) > 0.0005) {
				this.values[i] = v;
				socket.send(this.paths[i], v);
			}
		});
		this.draw();
	}

	up() {
		if (!this.drag) return;
		this.dots[this.drag.point].classList.remove("active");
		this.drag = null;
	}
}

export function initEnvGraphs() {
	document.querySelectorAll(".envgraph").forEach((el) => new EnvGraph(el));
	const views = loadViews();
	document.querySelectorAll(".mod[data-envmod]").forEach((mod) => {
		const id = mod.dataset.envmod;
		mod.classList.toggle("graph-view", views[id] !== false); // default: graph
	});
	// a chip switches every module that shares its view (the additive OSC 1
	// and 2) and lights on each of their chips while the graph or pad shows
	const chips = [...document.querySelectorAll(".envview[data-view]")];
	const light = (chip) => chip.classList.toggle("on", views[chip.dataset.view] !== false);
	chips.forEach((chip) => {
		light(chip);
		chip.addEventListener("click", () => {
			const id = chip.dataset.view;
			const graph = views[id] === false;
			views[id] = graph;
			document.querySelectorAll(`.mod[data-envmod="${id}"]`).forEach((m) => m.classList.toggle("graph-view", graph));
			chips.forEach(light);
			saveView(id, graph);
		});
	});
}
