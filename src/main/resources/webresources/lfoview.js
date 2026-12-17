// Each LFO's value now, in the LFO module's header: a bar from the middle,
// right for up, left for down, as a positive depth moves pitch and cutoff
// (the shapes' names and glyphs). The synth sends "/lfo/view=v1;v2" for the
// newest note at most 30 times a second (ModView.lfos, P's meter timer),
// "low:high" for an LFO too fast to show (a faint band over its range), and
// nothing in silence. Transform only and no transition (the Pi repaints it
// like the level meter); a page not shown is left alone.

import { socket } from "./socket.js";

export function initLfoView() {
	const boxes = [...document.querySelectorAll(".lfo-live")].map((el) => ({
		el,
		n: Number(el.dataset.lfo),
		bar: el.querySelector("i"),
		band: el.querySelector("b"),
		page: el.closest(".page"),
		last: "",
	}));
	if (!boxes.length) return;
	socket.onCommand("/lfo/view", (_path, value) => {
		const vals = value.trim().split(";");
		for (const b of boxes) {
			const v = vals[b.n - 1] ?? "";
			if (v === b.last) continue;
			if (v && b.page && !b.page.classList.contains("shown")) continue;
			b.last = v;
			const range = v.includes(":");
			b.el.classList.toggle("on", v !== "");
			b.el.classList.toggle("fast", range);
			if (range) {
				const [lo, hi] = v.split(":").map(Number);
				b.band.style.left = `${(lo + 1) * 50}%`;
				b.band.style.right = `${(1 - hi) * 50}%`;
			} else if (v) {
				b.bar.style.transform = `scaleX(${Math.max(-1, Math.min(1, Number(v)))})`;
			}
		}
	});
}
