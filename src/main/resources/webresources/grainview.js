// Granular's picture, live: over the sample's outline in each Granular
// oscillator's display, a thin white line where grains start now (Position,
// its matrix column and the playhead) and a small bar for every grain that
// sounds, at its place in the sample, as bright as its window is open. The
// synth sends "/gran/view=osc1;osc2" for the newest note, each
// "start|pos:phase,…" (shares of the sample, phase 0..1 through the
// window), at most 30 times a second (ModView.grains, P's view timer), and
// nothing in silence or for another engine.
//
// The Pi page draws less: the line where grains start and Spray's reach
// around it as a band ("/gran/head=s1;s2", in 256 steps of the sample, sent
// only when the line moves a step and at most 10 times a second: P.GRAN_HEAD_HZ),
// so it repaints only while the playhead moves, and not at all when frozen. The grains' bars change on every tick:
// 37 points of a core in the kiosk (Pi 4B, measured 2026-12-17).
//
// Elements of their own over the canvas, moved by transform and opacity,
// no transition: the canvas isn't drawn again (on the Pi a canvas 30 times
// a second costs a third of a core), and a page not shown is left alone.

import { socket } from "./socket.js";
import { LIVE_SECONDS, liveFollows, onSample, sampleOf } from "./samples.js";

const MARKS = 8; // GranularOscillator.GRAINS
const HEAD_STEPS = 256; // ModView.HEAD_STEPS
const DESK = document.body.classList.contains("desk");

// With OSC 1 as OSC 2's source the picture is its recording's last 2.5 s
// (LiveGrains), the shares count from its left end.

export function initGrainView() {
	if (DESK) initGrains();
	else initHeads();
	initWidthStops();
}

/** Past this Width a grain is cut by the next grain in its slot (8 at once):
 * the travel above it is hatched, "/osc/n/gran/widthstop=v" (v ≥ 1: none),
 * sent with Density (GranularOscillator.widthStop). Static, set on the fader. */
function initWidthStops() {
	// Movement with OSC 1 as the source: past ×1 there is nothing yet to read
	const movement = [...document.querySelectorAll('.tf[data-osc="/osc/2/gran/movement"]')];
	for (const el of movement) {
		el.querySelector(".tf-cap")?.insertAdjacentHTML("beforebegin", '<i class="tf-stop"></i>');
		el.style.setProperty("--stop", 0.75);
	}
	onSample((n, s) => n === 2 && movement.forEach((el) => el.classList.toggle("stops", s.live)));
	for (const n of [1, 2]) {
		const faders = [...document.querySelectorAll(`.tf[data-osc="/osc/${n}/gran/width"]`)];
		faders.forEach((el) => el.querySelector(".tf-cap")?.insertAdjacentHTML("beforebegin", '<i class="tf-stop"></i>'));
		socket.onCommand(`/osc/${n}/gran/widthstop`, (_path, value) => {
			const stop = Math.max(0, Number(value));
			for (const el of faders) {
				el.classList.toggle("stops", stop < 1);
				el.style.setProperty("--stop", Math.min(stop, 1));
			}
		});
	}
}

/** the Pi page: the start line and Spray around it */
function initHeads() {
	const spray = { 1: 0, 2: 0 };
	let follows = true; // OSC 2's grains follow OSC 1: Spray only reaches back
	const views = [...document.querySelectorAll('.mod[data-engine="gran"] > .scope')].map((scope) => {
		const el = document.createElement("div");
		el.className = "gran-live heads";
		el.innerHTML = "<s></s><s></s><b></b>";
		scope.appendChild(el);
		const [band, wrap] = el.querySelectorAll("s");
		const v = { el, band, wrap, start: el.querySelector("b"), n: Number(scope.querySelector("canvas").dataset.scope),
			page: el.closest(".page"), width: 0, head: "", drawn: "" };
		new ResizeObserver(() => {
			v.width = scope.clientWidth;
			place(v);
		}).observe(scope);
		return v;
	});
	if (!views.length) return;
	// GranularOscillator: Spray reaches ±1 s · v² either side
	const reach = (n) => {
		if (sampleOf(n).live) return (spray[n] * spray[n]) / LIVE_SECONDS;
		const smp = sampleOf(n).sample;
		return smp && smp.seconds > 0 ? Math.min(0.5, (spray[n] * spray[n]) / smp.seconds) : 0;
	};
	function place(v) {
		const live = sampleOf(v.n).live;
		const key = `${v.head}|${reach(v.n)}|${v.width}|${live}|${follows}`;
		if (key === v.drawn) return;
		if (v.head && ((v.page && !v.page.classList.contains("shown")) || !v.width)) return;
		v.drawn = key;
		v.el.classList.toggle("on", v.head !== "");
		if (!v.head) return;
		const W = v.width, c = Number(v.head) / HEAD_STEPS, r = reach(v.n);
		v.start.style.transform = `translateX(${c * W}px)`;
		// the band, and what of it wraps round the sample's other end
		const from = live ? Math.max(0, c - r) : c - r, to = live ? Math.min(1, c + (follows ? 0 : r)) : c + r;
		const a = Math.max(from, 0), b = Math.min(to, 1);
		v.band.style.transform = `translateX(${a * W}px) scaleX(${Math.max(b - a, 0) * W})`;
		const over = from < 0 ? [1 + from, 1] : to > 1 ? [0, to - 1] : [0, 0];
		v.wrap.style.transform = `translateX(${over[0] * W}px) scaleX(${(over[1] - over[0]) * W})`;
	}
	socket.onCommand("/gran/head", (_path, value) => {
		const parts = value.trim().split(";");
		for (const v of views) {
			v.head = parts[v.n - 1] ?? "";
			place(v);
		}
	});
	for (const n of [1, 2]) {
		socket.onParam(`/osc/${n}/gran/spray`, (x) => {
			spray[n] = x;
			views.forEach((v) => v.n === n && place(v));
		});
	}
	socket.onParam("/osc/2/gran/movement", (x) => {
		follows = liveFollows(x);
		views.forEach((v) => v.n === 2 && place(v));
	});
	onSample((n) => views.forEach((v) => v.n === n && place(v)));
}

/** the desktop: the start line and every grain */
function initGrains() {
	const views = [...document.querySelectorAll('.mod[data-engine="gran"] > .scope')].map((scope) => {
		const el = document.createElement("div");
		el.className = "gran-live";
		el.innerHTML = "<b></b>" + "<i></i>".repeat(MARKS);
		scope.appendChild(el);
		const v = {
			el,
			n: Number(scope.querySelector("canvas").dataset.scope),
			start: el.querySelector("b"),
			grains: [...el.querySelectorAll("i")],
			page: el.closest(".page"),
			width: 0,
			last: "",
		};
		// the display's size (the marks are hidden, so sizeless, in silence)
		new ResizeObserver(() => {
			v.width = scope.clientWidth;
			v.last = ""; // place again at the new size
		}).observe(scope);
		return v;
	});
	if (!views.length) return;
	socket.onCommand("/gran/view", (_path, value) => {
		const parts = value.trim().split(";");
		for (const v of views) {
			const s = parts[v.n - 1] ?? "";
			if (s === v.last) continue;
			if (s && ((v.page && !v.page.classList.contains("shown")) || !v.width)) continue;
			v.last = s;
			v.el.classList.toggle("on", s !== "");
			if (!s) continue;
			const [start, list] = s.split("|");
			v.start.style.transform = `translateX(${Number(start) * v.width}px)`;
			const gs = list ? list.split(",") : [];
			for (let k = 0; k < MARKS; k++) {
				const mark = v.grains[k];
				if (k >= gs.length) {
					if (mark.style.opacity !== "0") mark.style.opacity = "0";
					continue;
				}
				const [pos, ph] = gs[k].split(":").map(Number);
				mark.style.transform = `translateX(${pos * v.width}px)`;
				mark.style.opacity = String(Math.round(Math.sin(Math.PI * ph) * 20) / 20);
			}
		}
	});
}
