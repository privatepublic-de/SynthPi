// Granular's picture, live: over the sample's outline in each Granular
// oscillator's display, a thin white line where grains start now (Position,
// its matrix column and the playhead) and a small bar for every grain that
// sounds, at its place in the sample, as bright as its window is open. The
// synth sends "/gran/view=osc1;osc2" for the newest note, each
// "start|pos:phase,…" (shares of the sample, phase 0..1 through the
// window), at most 30 times a second (ModView.grains, P's view timer), and
// nothing in silence or for another engine.
//
// Elements of their own over the canvas, moved by transform and opacity,
// no transition: the canvas isn't drawn again (on the Pi a canvas 30 times
// a second costs a third of a core), and a page not shown is left alone.

import { socket } from "./socket.js";

const MARKS = 8; // GranularOscillator.GRAINS

export function initGrainView() {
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
