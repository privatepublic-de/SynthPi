// The Turing machine's line in its module header: one bar per
// step, up from the middle for a positive value, down for a negative one,
// the step last played lit. The synth sends "/turing/view=step;v1,v2,..."
// when the step or the line changes, at most ten times a second (P.java,
// the level meter's timer), and the bars step without a transition: the
// Pi's kiosk repaints them no more often than the meter (and not at all
// while another page is shown).

import { socket } from "./socket.js";

export function initTuringSteps() {
	const boxes = [...document.querySelectorAll(".tm-steps")];
	if (!boxes.length) return;
	let count = -1;
	let bars = [];
	socket.onCommand("/turing/view", (_path, value) => {
		const [stepText, list] = value.trim().split(";");
		const vals = (list || "").split(",").map(Number);
		if (vals.length !== count) {
			count = vals.length;
			bars = boxes.map((box) => {
				box.innerHTML = "<i></i>".repeat(count);
				return [...box.children];
			});
		}
		const step = Number(stepText);
		for (const row of bars) {
			row.forEach((bar, i) => {
				const v = Math.max(-1, Math.min(1, vals[i] || 0));
				// from the middle line: top half for up, bottom half for down
				bar.style.top = `${50 - Math.max(v, 0) * 50}%`;
				bar.style.height = `${Math.max(Math.abs(v) * 50, 4)}%`;
				bar.classList.toggle("cur", i === step);
			});
		}
	});
}
