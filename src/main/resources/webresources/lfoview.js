// Each LFO over its Rate and Depth: one cycle of its shape, standing
// still, and a dot on it where the LFO is now, up for up as a positive depth
// moves pitch and cutoff (the shapes' names and glyphs). The synth sends
// "/lfo/view=value,phase;value,phase" for the newest note at most 30 times a
// second (ModView.lfos, P's meter timer), "fast" for an LFO too fast to
// follow (the whole line turns bold), and nothing in silence (the line alone).
// No transition; a page not shown is left alone.

import { socket } from "./socket.js";

// one cycle each, 0..100 wide, up = 0, as the engine runs them (LFO.java,
// turned over): sine and triangle start at the bottom, the square goes from
// the middle down. S&H has no cycle: random steps, while it runs the value
// it holds now (flat).
const SHAPES = [
	"M0 100 C18.2 100 31.8 0 50 0 S81.8 100 100 100",
	"M0 100 L50 0 L100 100",
	"M0 0 L100 100",
	"M0 100 L100 0",
	"M0 50 H50 V100 H100",
	"M0 60 H20 V15 H40 V85 H60 V35 H80 V70 H100",
];
const SH = 5;

export function initLfoView() {
	const boxes = [...document.querySelectorAll(".lfo-live")].map((el) => ({
		el,
		n: Number(el.dataset.lfo),
		line: el.querySelector("path"),
		dot: el.querySelector("i"),
		page: el.closest(".page"),
		shape: 0,
		drawn: "",
		last: "",
	}));
	if (!boxes.length) return;
	const draw = (b, y) => {
		const d = b.shape === SH && y !== undefined ? `M0 ${y} H100` : SHAPES[b.shape];
		if (d === b.drawn) return;
		b.drawn = d;
		b.line.setAttribute("d", d);
	};
	for (const b of boxes) {
		draw(b);
		socket.onParam(`/mod/${b.n}/type`, (v) => {
			b.shape = Math.max(0, Math.min(SH, Math.floor(v * SH + 1e-3)));
			draw(b);
			b.last = null; // S&H: its value again with the next message
		});
	}
	socket.onCommand("/lfo/view", (_path, value) => {
		const vals = value.trim().split(";");
		for (const b of boxes) {
			const v = vals[b.n - 1] ?? "";
			if (v === b.last) continue;
			if (v && b.page && !b.page.classList.contains("shown")) continue;
			b.last = v;
			const live = v.includes(",");
			b.el.classList.toggle("on", live);
			b.el.classList.toggle("fast", v === "fast");
			if (!live) {
				draw(b);
				continue;
			}
			const [now, phase] = v.split(",").map(Number);
			const y = Math.round(50 - now * 50);
			draw(b, y);
			b.dot.style.left = `${phase * 100}%`;
			b.dot.style.top = `${y}%`;
		}
	});
}
