// The Turing machine's line over its faders: one bar per
// step, up from the middle for a positive value, down for a negative one,
// the step last played lit. The synth sends "/turing/view=step;v1,v2,..."
// when the step or the line changes, at most 30 times a second (P.java,
// the level meter's timer), and the bars step without a transition: the
// Pi's kiosk repaints them no more often than the meter (and not at all
// while another page is shown).

import { socket } from "./socket.js";

// a full step's share of the display's height, up or down (%): the LFO's
// swing beside it is as high (fader.css .lfo-live > div)
const REACH = 28;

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
				bar.style.top = `${50 - Math.max(v, 0) * REACH}%`;
				bar.style.height = `${Math.max(Math.abs(v) * REACH, 2.5)}%`;
				bar.classList.toggle("cur", i === step);
			});
		}
	});
}
