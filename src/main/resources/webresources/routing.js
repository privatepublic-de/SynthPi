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
// ends in the middle. The lines are as wide as the
// envelope graph's; how strongly one is drawn (opacity) follows Filter 1·2
// (its power shares, the "76/24" the fader shows; not on a dry path). A filter box opens that
// filter on the FLT page.
// Serial draws its two filters side by side, Filter 1 handing over to
// Filter 2, so every routing has one row of filters and the drawing stays
// low enough to grow into a wide box.
// The voice's last stage, across both lanes above the stereo bar: the
// amp (the Amp module, AnalogSynthVoice.lpgVactrol): VCA in grey (the amp
// envelope alone), lit as LPG or LP when the lowpass gate is on.
// Redrawn only when one of its parameters changes (no animation: the Pi).

import { socket } from "./socket.js";
import { FILTER_TYPES as TYPES } from "./layout.js";
// The drawing is as wide as its box allows (its height fixed, its width
// from the box's shape, measured when the box changes size, never per
// frame): the lanes spread with it, so the Pi's wide, low box gets a larger
// drawing, not a portrait one with room on both sides.
const H = 220;
const W_MIN = 170;
const W_MAX = 400;
const Y_SRC = 16;
const Y_SUM = 50;
const Y_FLT = 100; // the filters' row, in every routing
const Y_GATE = 160; // the amp / gate stage
const Y_OUT = 200;

const state = { routing: 0, on1: 1, on2: 1, mix: 0.5, spread: 0, type1: 0, type2: 0, gate: 0, unison: false };
const GATE_MODES = ["VCA", "LPG", "LP"];
const GATE_SUBS = ["Amp Env", "Lowpass Gate", "Gate Lowpass"];

/** the lanes and the stereo bar for a drawing W wide */
function geometry(W) {
	const XM = W / 2;
	const half = Math.min(W * 0.24, 90); // a lane's distance from the middle
	const X1 = XM - half, X2 = XM + half;
	return { W, XM, X1, X2, BAR_L: X1 - 14, BAR_R: X2 + 14, FW: Math.min(88, 2 * half - 26) };
}

/** a line from (ax, ay) down to (bx, by), a smooth S where the lanes differ */
function line(ax, ay, bx, by, w = 1, cls = "") {
	if (w < 0.03) return "";
	const my = (ay + by) / 2;
	const d = ax === bx ? `M${ax} ${ay}V${by}` : `M${ax} ${ay}C${ax} ${my} ${bx} ${my} ${bx} ${by}`;
	return `<path class="rt-line ${cls}" d="${d}" opacity="${(0.3 + 0.7 * w).toFixed(2)}"/>`;
}

function pill(x, y, text, w = 56) {
	return `<g class="rt-pill"><rect x="${x - w / 2}" y="${y - 10}" width="${w}" height="20" rx="10"/><text x="${x}" y="${y + 4}">${text}</text></g>`;
}

/** the stereo bar with a dot where each line ends (xs) */
function stereoBar(g, xs) {
	return (
		`<g class="rt-bar"><path d="M${g.BAR_L} ${Y_OUT}H${g.BAR_R}M${g.XM} ${Y_OUT - 4}V${Y_OUT + 4}"/>` +
		`<text x="${g.BAR_L - 10}" y="${Y_OUT + 4}">L</text><text x="${g.BAR_R + 10}" y="${Y_OUT + 4}">R</text></g>` +
		xs.map((x) => `<circle class="rt-sum" cx="${x.toFixed(1)}" cy="${Y_OUT}" r="3.5"/>`).join("")
	);
}

function filterBox(n, x, y, w, on) {
	const type = TYPES[n === 1 ? state.type1 : state.type2] || "";
	return `<g class="rt-filter${on ? "" : " off"}" data-filter="${n}" role="button" tabindex="0"><title>Filter ${n}${on ? "" : " (off)"}: open it on the FLT page</title><rect x="${x - w / 2}" y="${y - 19}" width="${w}" height="38" rx="7"/><text x="${x}" y="${y - 2}">Filter ${n}</text><text class="rt-sub" x="${x}" y="${y + 12}">${on ? type : "Off"}</text></g>`;
}

/** the amp stage across both lanes: the lines run under it */
function gateBox(g) {
	const m = state.gate, on = m > 0;
	const w = g.BAR_R - g.BAR_L + 24;
	return `<g class="rt-gate${on ? "" : " off"}"><title>${on ? "Lowpass gate" : "VCA"}: the voice's last stage (the Amp module)</title><rect x="${g.XM - w / 2}" y="${Y_GATE - 15}" width="${w}" height="30" rx="7"/><text x="${g.XM}" y="${Y_GATE - 1}">${GATE_MODES[m]}</text><text class="rt-sub" x="${g.XM}" y="${Y_GATE + 11}">${GATE_SUBS[m]}</text></g>`;
}

function draw(W) {
	const g = geometry(W);
	const { XM, X1, X2, FW } = g;
	const { routing, on1, on2 } = state;
	let lines = "";
	let boxes = "";
	const allOff = !on1 && !on2;
	const top = Y_FLT - 19, bottom = Y_FLT + 19;
	if (routing === 0 && !allOff) {
		// Serial: sum → Filter 1 → Filter 2 → mono; the two filters side by
		// side, Filter 1 handing over to Filter 2 across the lanes
		// (summed over Filter 1's lane, so OSC 1 runs straight down)
		lines += line(X1, Y_SRC + 10, X1, top) + line(X2, Y_SRC + 10, X1, Y_SUM);
		const ax = X1 + FW / 2, bx = X2 - FW / 2;
		lines += `<path class="rt-line" d="M${ax} ${Y_FLT}H${bx - 1}" stroke-width="4.5"/>`;
		lines += `<path class="rt-arrow" d="M${bx - 7} ${Y_FLT - 5}L${bx} ${Y_FLT}L${bx - 7} ${Y_FLT + 5}"/>`;
		lines += line(X2, bottom, XM, Y_OUT);
		boxes += `<circle class="rt-sum" cx="${X1}" cy="${Y_SUM}" r="4"/>`;
		boxes += filterBox(1, X1, Y_FLT, FW, on1) + filterBox(2, X2, Y_FLT, FW, on2);
		// one path, but Unison's voices stand apart by Spread: the bar shows how wide
		const reach = state.unison ? state.spread * (XM - g.BAR_L) : 0;
		boxes += stereoBar(g, reach > 0 ? [XM - reach, XM, XM + reach] : [XM]);
	} else {
		// two lanes: Parallel, Per OSC, or every routing with both filters off
		const parallel = routing === 1 && !allOff;
		// a filtered side carries its Filter 1·2 power share (P.mixGain,
		// sine / cosine), a dry one all of it
		const s2 = Math.sin(Math.PI * 0.5 * Math.max(0, Math.min(1, state.mix))) ** 2;
		const w1 = on1 && !allOff ? 1 - s2 : 1;
		const w2 = on2 && !allOff ? s2 : 1;
		// how far each side sits from the middle, 0..1
		const pan = state.spread / (2 - state.spread);
		const out1 = XM - pan * (XM - g.BAR_L);
		const out2 = XM + pan * (g.BAR_R - XM);
		if (parallel) {
			lines += line(X1, Y_SRC + 10, XM, Y_SUM) + line(X2, Y_SRC + 10, XM, Y_SUM);
			boxes += `<circle class="rt-sum" cx="${XM}" cy="${Y_SUM}" r="4"/>`;
		}
		// into each filter: the sum (Parallel, filter on) or its own oscillator
		lines += on1 && parallel ? line(XM, Y_SUM, X1, top) : line(X1, Y_SRC + 10, X1, top);
		lines += on2 && parallel ? line(XM, Y_SUM, X2, top) : line(X2, Y_SRC + 10, X2, top);
		// through a filter that is off
		if (!on1) lines += line(X1, top, X1, bottom);
		if (!on2) lines += line(X2, top, X2, bottom);
		// out: each side to its place in the stereo field
		lines += line(X1, bottom, out1, Y_OUT, w1) + line(X2, bottom, out2, Y_OUT, w2);
		boxes += filterBox(1, X1, Y_FLT, FW, on1) + filterBox(2, X2, Y_FLT, FW, on2);
		boxes += stereoBar(g, [out1, out2]);
	}
	boxes += gateBox(g);
	boxes += pill(X1, Y_SRC, "OSC 1") + pill(X2, Y_SRC, "OSC 2");
	return `<svg viewBox="0 0 ${W.toFixed(1)} ${H}" preserveAspectRatio="xMidYMid meet" aria-hidden="false" role="img" aria-label="Filter routing">${lines}${boxes}</svg>`;
}

/** the drawing's width for a box: its shape at the fixed height */
function widthFor(el) {
	const w = el.clientWidth, h = el.clientHeight;
	if (!w || !h) return 0; // not shown: drawn when it is
	return Math.round(Math.max(W_MIN, Math.min(W_MAX, (H * w) / h)));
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
			for (const el of els) {
				const W = widthFor(el);
				el.dataset.w = W;
				if (W) el.innerHTML = draw(W);
			}
		});
	};
	// a box that changes shape (a page shown, a pane resized, the note
	// strip opened) is drawn again at its new width; nothing else moves it
	const ro = new ResizeObserver(() => {
		if (els.some((el) => String(widthFor(el)) !== el.dataset.w)) redraw();
	});
	for (const el of els) ro.observe(el);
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
	watch("/osc/unison", "unison", (v) => Math.round(v * 7) > 0);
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
