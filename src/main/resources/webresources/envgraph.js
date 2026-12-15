// ADSR envelope graph with touch-draggable points (fader UI).
//
// <div class="envgraph" data-paths="A,D,S,R"> inside an envelope module.
// Segment widths follow the fader values (0..1), not real time: A, D and R
// each get up to `seg` pixels, the sustain plateau a fixed 0.6 seg — a 16 s
// release drawn to scale would squash everything else.
//
// A touch grabs the nearest point and drags it relatively (no jump to the
// finger): A and R sideways, D/S sideways = decay, up/down = sustain. Times
// move at half the finger's speed for finer control; sustain 1:1.
// Values come from and go to the synth like the faders' (which stay in the
// DOM, hidden in graph view). A header chip (.envview) toggles graph/faders
// per module; the choice is remembered in this browser.

import { socket } from "./socket.js";

const SVGNS = "http://www.w3.org/2000/svg";
const STORE_KEY = "synthpi.envview";
const NAMES = ["A", "D", "S", "R"];
const PAD = 14;
const HOLD = 0.6; // sustain plateau width in segments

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

class EnvGraph {
	constructor(el) {
		this.el = el;
		this.paths = el.dataset.paths.split(",");
		this.values = [0, 0, 0, 0];
		this.drag = null;

		this.svg = document.createElementNS(SVGNS, "svg");
		this.area = document.createElementNS(SVGNS, "path");
		this.area.setAttribute("class", "env-area");
		this.line = document.createElementNS(SVGNS, "path");
		this.line.setAttribute("class", "env-line");
		this.svg.append(this.area, this.line);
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
		// the module's faders for these parameters hide in graph view
		const mod = el.closest(".mod");
		for (const p of this.paths) mod.querySelector(`.tf[data-osc="${p}"]`)?.classList.add("env-fader");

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
		const seg = (W - 2 * PAD) / (3 + HOLD);
		const top = PAD, bot = H - PAD, h = bot - top;
		const [a, d, s, r] = this.values;
		const xA = PAD + a * seg;
		const xD = xA + d * seg;
		const yS = top + (1 - s) * h;
		const xE = xD + HOLD * seg;
		const xR = xE + r * seg;
		return { W, H, seg, h, top, bot, pts: [[xA, top], [xD, yS], [xR, bot]], xE, yS };
	}

	draw() {
		const g = this.geometry();
		if (!g.W || !g.H) return;
		this.svg.setAttribute("viewBox", `0 0 ${g.W} ${g.H}`);
		const [[xA, yA], [xD, yS], [xR, yR]] = g.pts;
		// decay and release bend like an exponential fall
		const line = `M ${PAD} ${g.bot} L ${xA} ${yA} Q ${xA} ${yS} ${xD} ${yS} L ${g.xE} ${yS} Q ${g.xE} ${yR} ${xR} ${yR}`;
		this.line.setAttribute("d", line);
		this.area.setAttribute("d", `${line} Z`);
		g.pts.forEach(([x, y], i) => {
			this.dots[i].setAttribute("cx", x);
			this.dots[i].setAttribute("cy", y);
		});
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
			next[2] = clamp01(d.start[2] - dy);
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
