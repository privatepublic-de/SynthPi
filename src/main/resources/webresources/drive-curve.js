// The Drive as a transfer curve (layout.js `drivecurve`, FX page): the level
// going in from left to right, what comes out from bottom to top. The dashed
// diagonal is the signal unchanged (Drive 0).
// It is DistortionExp's own formula, keep the two in step: the dry signal
// crossfaded into a soft clipper (x·g / (1 + |x·g|), g 1 to 6) on the
// knob's S-shaped curve. The stage has no memory, so one curve is all of it
// (but for its oversampling filters, near the top of the spectrum).
// In: ±1, about as far as patches' peaks reach there (factory bank: half of
// them stay under 0.94). Out: ±1.3, the most the curve gives for that.
// Redrawn only when the Drive changes (no animation: the Pi); its box
// stretches it. The desktop alone also draws it where modulation has the
// Drive, as the other displays' live shapes.

import { socket } from "./socket.js";
import { onLive } from "./modview.js";

const PATH = "/fx/overdrive";
export const OUT_MAX = 1.3;
const STEPS = 48; // per half
const DESK = globalThis.document?.body.classList.contains("desk");

/** DistortionExp: its output for the input x at Drive od (0..1) */
export function drive(od, x) {
	if (!(od > 0)) return x;
	const oc = (od - 0.5) * 2;
	const x2 = Math.abs(oc) - 1;
	const cv = Math.sign(oc) * (1 - x2 * x2 * x2 * x2);
	const xd = x * (1 + 5 * od);
	return x * Math.sqrt(0.5 * (1 - cv)) + (xd / (1 + Math.abs(xd))) * Math.sqrt(0.5 * (1 + cv));
}

function curve(od) {
	let d = "";
	for (let i = -STEPS; i <= STEPS; i++) {
		const u = i / STEPS;
		const x = u * Math.abs(u); // points closer together around 0, where it bends most
		d += `${d ? "L" : "M"}${x.toFixed(4)} ${(-drive(od, x)).toFixed(4)}`;
	}
	return d;
}

export function initDriveCurve() {
	for (const el of document.querySelectorAll(".drive-curve")) {
		el.innerHTML =
			`<svg viewBox="-1 ${-OUT_MAX} 2 ${2 * OUT_MAX}" preserveAspectRatio="none" role="img" aria-label="Drive curve: level in to level out">` +
			`<path class="dc-axis" d="M-1 0H1M0 ${-OUT_MAX}V${OUT_MAX}"/><path class="dc-unity" d="M-1 1L1 -1"/>` +
			'<path class="dc-line"/><path class="dc-live"/></svg>';
		const line = el.querySelector(".dc-line");
		const live = el.querySelector(".dc-live");
		let od = 0;
		let queued = false;
		const draw = () => {
			queued = false;
			line.setAttribute("d", curve(od));
			el.classList.toggle("off", !(od > 0));
		};
		socket.onParam(PATH, (v) => {
			od = v;
			if (queued) return;
			queued = true;
			requestAnimationFrame(draw);
		});
		if (DESK) onLive(PATH, el, (v) => live.setAttribute("d", v === undefined ? "" : curve(Math.max(0, Math.min(1, v)))));
		draw();
	}
}
