// Each LFO over its Rate and Depth: one cycle of its shape, standing
// still, and a dot on it for every sounding note, where that voice's LFO is
// now (each voice has its own), the newest note's bright, the others' tinted;
// up for up as a positive depth moves pitch and cutoff (the shapes' names and
// glyphs). The synth sends "/lfo/view=value,phase|value,phase...;..." (LFO 1's
// notes; LFO 2's), the newest first, at most 30 times a second (ModView.lfos,
// P's meter timer), "fast" where the newest note's is too fast to follow (the
// whole line turns bold), and nothing in silence (the line alone).
// No transition; a page not shown is left alone.

import { noteDots } from "./modview.js";
import { socket } from "./socket.js";

// one cycle each, 0..100 wide, up = 0, as the engine runs them (LFO.java,
// turned over): sine and triangle start at the bottom, the square goes from
// the middle down. S&H has no cycle: random steps, while it runs the value
// the newest note holds now (flat; the others' dots stand at theirs).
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
		dots: noteDots(el.querySelector("svg")),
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
			b.el.classList.toggle("fast", v === "fast");
			const notes = v.includes(",") ? v.split("|").map((at) => at.split(",").map(Number)) : [];
			const heights = notes.map(([now]) => Math.round(50 - now * 50));
			draw(b, heights[0]);
			b.dots(notes.map(([, phase], i) => [`${phase * 100}%`, `${heights[i]}%`]));
		}
	});
}
