// Value texts of the bipolar faders the engine reads on a curve: the slots'
// depths (slots.js: quartic, in per cent of full depth, the pitch targets in
// semitones) and Env Amount and Stretch.

import { slots, depthText as slotDepthText, depthLabel as slotDepthLabel } from "./slots.js";

const DEPTH = /^\/mtx\/(\d+)\/depth$/;
const targetOf = (path) => slots[Number(DEPTH.exec(path)[1]) - 1]?.target ?? 0;

/** is path a slot's depth */
export const isDepth = (path) => DEPTH.test(path ?? "");

/** a slot's depth as a fader's cap shows it, by its target: +50 (per cent of
 * full depth, bare: caps are narrow), +12 st, +30 ¢ */
export const depthText = (path, v, minus = "-") => slotDepthText(targetOf(path), v, minus);

/** …as words: titles, the drag bubble, aria ("+50 %", "+12 st") */
export const depthLabel = (path, v, minus = "−") => slotDepthLabel(targetOf(path), v, minus);

/** a signed number: one decimal below 10, no sign on 0 */
function signed(x, minus) {
	const a = Math.abs(x);
	const t = a < 9.95 ? a.toFixed(1) : String(Math.round(a));
	if (t === "0.0") return "0";
	return `${x > 0 ? "+" : minus}${t}`;
}

/**
 * Bipolar faders outside the slots that the engine reads on a curve: their
 * cap shows what is applied, in per cent of the most it can be.
 * Env Amount: quartic, as a depth (VALXC, added to the cutoff's share of
 * the top frequency). Stretch: cubed (AdditiveOscillator.stretchOf).
 */
const CURVED = {
	"/filter/1/env/amount": (c) => Math.sign(c) * c * c * c * c,
	"/filter/2/env/amount": (c) => Math.sign(c) * c * c * c * c,
	"/osc/1/add/stretch": (c) => c * c * c,
	"/osc/2/add/stretch": (c) => c * c * c,
};

/** the cap text of a curved bipolar fader, null for a linear one */
export function curvedText(path, v) {
	const f = CURVED[path];
	return f ? signed(f((v - 0.5) * 2) * 100, "-") : null;
}
