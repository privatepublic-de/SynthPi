// Modulation marks, from the slots (slots.js).
//
// Every element naming a source ([data-mod-src]: the LFO and Env tabs, the
// Turing title, the desktop overview's rows) carries a count badge (.mc):
// how many slots it feeds; filled (.mod-live) while one of them moves
// something, outlined (.mod-dim) while all are silent (an LFO at Depth 0
// that nothing modulates, a slot on another engine's control, a depth at
// 0), a faint 0 while it feeds none. The on/off lamp is a different mark.
//
// The other end: every control a slot can modulate (layout.js `mod` →
// data-mtx, its target codes; the Out Volume: Level; Additive's pad axes)
// shows its label as a pill (.modable): grey while no slot aims at it,
// dashed in colour (.modtarget) while only silent ones do, filled
// (.modactive) while it is modulated. Its title lists the sources and their
// depths. A tap on it opens its routing sheet (modsheet.js).

import { socket } from "./socket.js";
import { pointAt } from "./slotlist.js";
import { SOURCES, slots, isUsed, isRouted, idleWhy, sourceName, depthLabel, onSlots, T } from "./slots.js";

/** LFO n: its Depth knob and the slot target of that Depth */
const LFO_DEPTH = { 1: ["/mod/1/amount", T.LFO1_DEPTH], 2: ["/mod/2/amount", T.LFO2_DEPTH] };
const base = { 1: 1, 2: 1 };

/** an LFO at Depth 0 that no slot modulates: its routings do nothing */
export function isMuted(code) {
	const d = LFO_DEPTH[code];
	if (!d || base[code] > 0) return false;
	return !slots.some((s) => s.target === d[1] && isRouted(s) && !idleWhy(s.source, s.target));
}

/** a slot that moves something now */
export const isLive = (s) => isRouted(s) && !idleWhy(s.source, s.target) && !isMuted(s.source);

const watchers = new Map(); // source code → [cb]
/** cb({ routed, muted }) now and on every change of source code */
export function watchSource(code, cb) {
	if (!watchers.has(code)) watchers.set(code, []);
	watchers.get(code).push(cb);
	cb(info(code));
}

const info = (code) => {
	const mine = slots.filter((s) => isUsed(s) && s.source === code);
	return { count: mine.length, routed: mine.length > 0, live: mine.some(isLive), muted: isMuted(code) };
};

function refreshSources() {
	for (const src of SOURCES) {
		const { count, routed, live, muted } = info(src.code);
		const n = String(count);
		document.querySelectorAll(`[data-mod-src="${src.name}"]`).forEach((el) => {
			el.classList.toggle("mod-live", live);
			el.classList.toggle("mod-dim", routed && !live);
			const mc = el.querySelector(".mc");
			if (mc && mc.textContent !== n) mc.textContent = n;
		});
		watchers.get(src.code)?.forEach((cb) => cb({ routed, muted }));
	}
}

// ---- target marks ----------------------------------------------------------------

const targets = []; // { el, codes, key: last drawn state }

/** the target codes of an element's data-mtx ("6", "27 1") */
export const codesOf = (el) => (el.dataset.mtx ?? "").split(/\s+/).filter(Boolean).map(Number);

function collectTargets() {
	document.querySelectorAll("[data-mtx]").forEach((el) => targets.push({ el, codes: codesOf(el), key: "" }));
	for (const t of targets) t.el.classList.add("modable");
}

/** only touches an element whose state changed: the Pi repaints nothing else */
function markTargets() {
	for (const t of targets) {
		const mine = slots.filter((s) => isUsed(s) && t.codes.includes(s.target));
		const live = mine.some(isLive);
		const from = mine.map((s) => `${sourceName(s.source)} ${depthLabel(s.target, s.depth)}${s.via ? ` via ${sourceName(s.via)}` : ""}`);
		const key = `${live}:${from.join(",")}`;
		if (key === t.key) continue;
		t.key = key;
		t.el.classList.toggle("modtarget", mine.length > 0);
		t.el.classList.toggle("modactive", live);
		t.el.title = !from.length ? "" : `Modulated by ${from.join(", ")}` + (live ? "" : ". Silent now");
	}
}

const redraw = socket.batched(() => {
	refreshSources();
	markTargets();
});

let tabsRef = null; // fader.js initTabs: the panes

/** the MTX page: in the pane that shows it, else in another pane than the
 * one tapped in (the Pi: its only one); flash: slot numbers to point at */
export function showInMatrix(from, flash = []) {
	const panes = tabsRef.panes;
	let pane = panes.find((p) => p.page === "mtx");
	if (!pane) {
		const here = panes.find((p) => !p.el || p.el.contains(from));
		pane = panes.find((p) => p !== here) ?? here;
		tabsRef.show(pane, "mtx");
	}
	pointAt(flash);
}

export function initModSources(tabs) {
	tabsRef = tabs;
	collectTargets();
	onSlots(redraw);
	for (const n of [1, 2]) {
		socket.onParam(LFO_DEPTH[n][0], (v) => {
			base[n] = v;
			redraw();
		});
	}
	// the desktop overview rebuilt its source names: their badges
	document.addEventListener("mod-sources-redraw", redraw);
	redraw();
}
