// The filter routing as a signal-flow drawing (layout.js `routing`, AMP
// page): the two oscillators at the top, the filters, the voice's stereo
// output at the bottom. It follows what AnalogSynthVoice's RouteFilters do:
//  - Serial: both oscillators summed through Filter 1, then Filter 2; mono
//  - Parallel: the sum into both filters, Filter 1 left, Filter 2 right
//  - Per OSC: OSC 1 into Filter 1 (left), OSC 2 into Filter 2 (right)
//  - a filter that is off: grey, the signal passes it by. In Parallel
//    only its own oscillator passes (the engine's off cases); with both
//    off every routing is the dry stereo pair
// The output is a stereo bar, L to R: each side's line ends where it sits
// in the stereo field, so the fan is as wide as the sound. Spread 0 puts
// both in the middle, full Spread at L and R (the engine feeds a side's
// other channel by 1 − Spread: its balance is Spread / (2 − Spread)); Serial
// ends in the middle. Line weights follow Filter 1·2 (its power shares, the
// "76/24" the fader shows; not on a dry path). A filter box opens that
// filter on the FLT page.
// The voice's last stage, across both lanes above the stereo bar: the
// amp (the Amp module, AnalogSynthVoice.lpgVactrol): VCA in grey (the amp
// envelope alone), lit as LPG or LP when the lowpass gate is on.
// Redrawn only when one of its parameters changes (no animation: the Pi).

import { socket } from "./socket.js";
import { FILTER_TYPES as TYPES } from "./layout.js";
const W = 160;
const H = 280;
const X1 = 42; // left lane: OSC 1, Filter 1, L
const X2 = 118; // right lane
const XM = W / 2;
const Y_SRC = 18;
const Y_SUM = 58;
const Y_GATE = 224; // the amp / gate stage
const Y_OUT = 264;
const BAR_L = 30; // the stereo bar's ends
const BAR_R = W - 30;

const state = { routing: 0, on1: 1, on2: 1, mix: 0.5, spread: 0, type1: 0, type2: 0, gate: 0 };
const GATE_MODES = ["VCA", "LPG", "LP"];
const GATE_SUBS = ["Amp Env", "Lowpass Gate", "Gate Lowpass"];

/** a line from (ax, ay) down to (bx, by), a smooth S where the lanes differ */
function line(ax, ay, bx, by, w = 1, cls = "") {
	if (w < 0.03) return "";
	const my = (ay + by) / 2;
	const d = ax === bx ? `M${ax} ${ay}V${by}` : `M${ax} ${ay}C${ax} ${my} ${bx} ${my} ${bx} ${by}`;
	return `<path class="rt-line ${cls}" d="${d}" stroke-width="${(1 + 3.5 * w).toFixed(2)}" opacity="${(0.3 + 0.7 * w).toFixed(2)}"/>`;
}

function pill(x, y, text, w = 56) {
	return `<g class="rt-pill"><rect x="${x - w / 2}" y="${y - 10}" width="${w}" height="20" rx="10"/><text x="${x}" y="${y + 4}">${text}</text></g>`;
}

/** the stereo bar with a dot where each line ends (xs) */
function stereoBar(xs) {
	return (
		`<g class="rt-bar"><path d="M${BAR_L} ${Y_OUT}H${BAR_R}M${XM} ${Y_OUT - 4}V${Y_OUT + 4}"/>` +
		`<text x="${BAR_L - 10}" y="${Y_OUT + 4}">L</text><text x="${BAR_R + 10}" y="${Y_OUT + 4}">R</text></g>` +
		xs.map((x) => `<circle class="rt-sum" cx="${x.toFixed(1)}" cy="${Y_OUT}" r="3.5"/>`).join("")
	);
}

function filterBox(n, x, y, w, on) {
	const type = TYPES[n === 1 ? state.type1 : state.type2] || "";
	return `<g class="rt-filter${on ? "" : " off"}" data-filter="${n}" role="button" tabindex="0"><title>Filter ${n}${on ? "" : " (off)"}: open it on the FLT page</title><rect x="${x - w / 2}" y="${y - 19}" width="${w}" height="38" rx="7"/><text x="${x}" y="${y - 2}">Filter ${n}</text><text class="rt-sub" x="${x}" y="${y + 12}">${on ? type : "Off"}</text></g>`;
}

/** the amp stage across both lanes: the lines run under it */
function gateBox() {
	const g = state.gate, on = g > 0;
	const w = W - 28;
	return `<g class="rt-gate${on ? "" : " off"}"><title>${on ? "Lowpass gate" : "VCA"}: the voice's last stage (the Amp module)</title><rect x="${(W - w) / 2}" y="${Y_GATE - 15}" width="${w}" height="30" rx="7"/><text x="${XM}" y="${Y_GATE - 1}">${GATE_MODES[g]}</text><text class="rt-sub" x="${XM}" y="${Y_GATE + 11}">${GATE_SUBS[g]}</text></g>`;
}

function draw() {
	const { routing, on1, on2 } = state;
	let lines = "";
	let boxes = "";
	const allOff = !on1 && !on2;
	if (routing === 0 && !allOff) {
		// Serial: sum → Filter 1 → Filter 2 → mono
		const y1 = 104;
		const y2 = 168;
		lines += line(X1, Y_SRC + 10, XM, Y_SUM) + line(X2, Y_SRC + 10, XM, Y_SUM);
		lines += line(XM, Y_SUM, XM, Y_OUT);
		boxes += `<circle class="rt-sum" cx="${XM}" cy="${Y_SUM}" r="4"/>`;
		boxes += filterBox(1, XM, y1, 84, on1) + filterBox(2, XM, y2, 84, on2);
		boxes += stereoBar([XM]);
	} else {
		// two lanes: Parallel, Per OSC, or every routing with both filters off
		const yf = 140;
		const parallel = routing === 1 && !allOff;
		// a filtered side carries its Filter 1·2 power share (P.mixGain,
		// sine / cosine), a dry one all of it
		const s2 = Math.sin(Math.PI * 0.5 * Math.max(0, Math.min(1, state.mix))) ** 2;
		const w1 = on1 && !allOff ? 1 - s2 : 1;
		const w2 = on2 && !allOff ? s2 : 1;
		// how far each side sits from the middle, 0..1
		const pan = state.spread / (2 - state.spread);
		const out1 = XM - pan * (XM - BAR_L);
		const out2 = XM + pan * (BAR_R - XM);
		if (parallel) {
			lines += line(X1, Y_SRC + 10, XM, Y_SUM) + line(X2, Y_SRC + 10, XM, Y_SUM);
			boxes += `<circle class="rt-sum" cx="${XM}" cy="${Y_SUM}" r="4"/>`;
		}
		// into each filter: the sum (Parallel, filter on) or its own oscillator
		lines += on1 && parallel ? line(XM, Y_SUM, X1, yf - 19) : line(X1, Y_SRC + 10, X1, yf - 19);
		lines += on2 && parallel ? line(XM, Y_SUM, X2, yf - 19) : line(X2, Y_SRC + 10, X2, yf - 19);
		// through a filter that is off
		if (!on1) lines += line(X1, yf - 19, X1, yf + 19);
		if (!on2) lines += line(X2, yf - 19, X2, yf + 19);
		// out: each side to its place in the stereo field
		lines += line(X1, yf + 19, out1, Y_OUT, w1) + line(X2, yf + 19, out2, Y_OUT, w2);
		boxes += filterBox(1, X1, yf, 64, on1) + filterBox(2, X2, yf, 64, on2);
		boxes += stereoBar([out1, out2]);
	}
	boxes += gateBox();
	boxes += pill(X1, Y_SRC, "OSC 1") + pill(X2, Y_SRC, "OSC 2");
	return `<svg viewBox="0 0 ${W} ${H}" preserveAspectRatio="xMidYMid meet" aria-hidden="false" role="img" aria-label="Filter routing">${lines}${boxes}</svg>`;
}

/** open filter n on the FLT page: in the drawing's own pane (desktop:
 * where FLT isn't shown already) or the Pi's page */
function openFilter(el, n) {
	const page = document.querySelector('.page[data-page="flt"]');
	if (!page) return;
	if (!page.classList.contains("shown") || !document.body.classList.contains("desk")) {
		const nav = el.closest(".pane")?.querySelector("nav") || document.getElementById("tabs");
		nav?.querySelector('button[data-page="flt"]')?.click();
	}
	page.querySelector(`.seg.itabs button[data-sub="${n}"]`)?.click();
}

export function initRouting() {
	const els = [...document.querySelectorAll(".routing-flow")];
	if (!els.length) return;
	let queued = false;
	const redraw = () => {
		if (queued) return;
		queued = true;
		requestAnimationFrame(() => {
			queued = false;
			const svg = draw();
			for (const el of els) el.innerHTML = svg;
		});
	};
	const watch = (path, key, map = (v) => v) =>
		socket.onParam(path, (v) => {
			const next = map(v);
			if (state[key] === next) return;
			state[key] = next;
			redraw();
		});
	watch("/filter/parallel", "routing", (v) => Math.round(v * 2));
	watch("/filter/1/enable", "on1", (v) => v > 0);
	watch("/filter/2/enable", "on2", (v) => v > 0);
	watch("/filter/parallelmix", "mix");
	watch("/fx/spread", "spread");
	watch("/filter/1/type", "type1", (v) => Math.round(v * (TYPES.length - 1)));
	watch("/filter/2/type", "type2", (v) => Math.round(v * (TYPES.length - 1)));
	watch("/amp/lpg/mode", "gate", (v) => Math.round(Math.max(0, Math.min(1, v)) * 2));
	for (const el of els) {
		const go = (ev) => {
			const box = ev.target.closest?.("[data-filter]");
			if (box) openFilter(el, box.dataset.filter);
		};
		el.addEventListener("click", go);
		el.addEventListener("keydown", (ev) => {
			if (ev.key === "Enter" || ev.key === " ") {
				ev.preventDefault();
				go(ev);
			}
		});
	}
	redraw();
}
