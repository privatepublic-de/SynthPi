// Modulation sources: which matrix sources move something, and what.
//
// Every element naming a source ([data-mod-src]: the MTX source names and
// tabs, the LFO and Env tabs, the Turing title) carries a count badge (.mc):
// how many targets it drives; filled (.mod-live) while that moves
// something, outlined (.mod-dim) while it is routed but silent (an LFO at
// Depth 0 that nothing modulates), a faint 0 while it routes nowhere. The
// on/off lamp is a different mark.
//
// A second tap on the shown LFO or Env tab or a tap on the Turing title
// opens the source's routing sheet (modsheet.js).
//
// The other end: every control a matrix column modulates (layout.js `mod`,
// data-mtx; a pad's x / y axis, data-xmod / data-ymod; the Out Volume) shows its label as a
// pill (.modable): grey while nothing routes there, dashed in colour
// (.modtarget) while only silent sources do, filled (.modactive) while it
// is modulated. Its title lists the sources and their depths. Additive's
// spectrum faders: addmods.js.

import { socket } from "./socket.js";
import { PATHS } from "./matrix.js";
import { MATRIX } from "./layout.js";

const NEUTRAL = 0.004; // matrix depths are bipolar around 0.5
// LFO n: its Depth (MOD page) and the matrix column modulating that Depth
const LFO_DEPTH = { 0: ["/mod/1/amount", 11], 1: ["/mod/2/amount", 15] };

const sources = MATRIX.sources.map((name, r) => ({ name, r, depths: new Map(), base: 1, depthMods: new Map(), watchers: [] }));

const routedPaths = (s) => [...s.depths].filter(([, v]) => Math.abs(v - 0.5) > NEUTRAL);
const isMuted = (s) => s.r in LFO_DEPTH && s.base <= 0 && ![...s.depthMods.values()].some((d) => Math.abs(d - 0.5) > 1e-4);

/** cb({ routed, muted }) now and on every change of source r */
export function watchSource(r, cb) {
	sources[r].watchers.push(cb);
	cb(info(sources[r]));
}

const info = (s) => ({ routed: routedPaths(s).length > 0, muted: isMuted(s) });

/** sources whose depths changed: their badges and the target marks are
 * redrawn once per update (a patch load sets ~200 depths) */
const dirty = new Set();
const redraw = socket.batched(() => {
	const list = [...dirty];
	dirty.clear();
	list.forEach(refresh);
	markTargets();
});

function update(s) {
	dirty.add(s);
	redraw();
}

function refresh(s) {
	const { routed, muted } = info(s);
	const n = String(routedPaths(s).length);
	document.querySelectorAll(`[data-mod-src="${s.name}"]`).forEach((el) => {
		el.classList.toggle("mod-live", routed && !muted);
		el.classList.toggle("mod-dim", routed && muted);
		const mc = el.querySelector(".mc");
		if (mc && mc.textContent !== n) mc.textContent = n;
	});
	s.watchers.forEach((cb) => cb({ routed, muted }));
}

// ---- target marks ------------------------------------------------------------

const targets = []; // { el, c: matrix column, key: last drawn state }

function collectTargets() {
	document.querySelectorAll(".tf[data-mtx]").forEach((el) => targets.push({ el, c: Number(el.dataset.mtx), key: "" }));
	// a pad's x axis: its name in the value line under the pad ("Cutoff 1500 Hz")
	document.querySelectorAll(".xypad[data-xmod]").forEach((pad) => {
		const el = pad.querySelector(".xy-values > span");
		if (el) targets.push({ el, c: Number(pad.dataset.xmod), key: "" });
	});
	// …and its y axis, the second name ("Reso 0.40")
	document.querySelectorAll(".xypad[data-ymod]").forEach((pad) => {
		const el = pad.querySelectorAll(".xy-values > span")[1];
		if (el) targets.push({ el, c: Number(pad.dataset.ymod), key: "" });
	});
	// every target carries a faint wave, routed or not: its label opens its routings
	for (const t of targets) t.el.classList.add("modable");
}

/** the sources routed to matrix column c, with their depths; live = one of
 * them moves something (not an LFO at Depth 0) */
function column(c) {
	const from = [];
	let live = false;
	for (const s of sources) {
		const path = PATHS[s.r][c];
		const v = path ? s.depths.get(path) ?? 0.5 : 0.5;
		if (Math.abs(v - 0.5) <= NEUTRAL) continue;
		const p = Math.round((v - 0.5) * 200);
		from.push(`${s.name} ${p > 0 ? "+" : "−"}${Math.abs(p)}`);
		if (!isMuted(s)) live = true;
	}
	return { from, live };
}

/** the sources (matrix rows) with a depth for matrix column c */
export function routedTo(c) {
	return sources.filter((s) => {
		const path = PATHS[s.r][c];
		return path && Math.abs((s.depths.get(path) ?? 0.5) - 0.5) > NEUTRAL;
	}).map((s) => s.r);
}

/** only touches an element whose state changed: the Pi repaints nothing else */
function markTargets() {
	const cols = new Map();
	for (const t of targets) {
		if (!cols.has(t.c)) cols.set(t.c, column(t.c));
		const { from, live } = cols.get(t.c);
		const key = `${live}:${from.join(",")}`;
		if (key === t.key) continue;
		t.key = key;
		t.el.classList.toggle("modtarget", from.length > 0);
		t.el.classList.toggle("modactive", live);
		t.el.title = !from.length ? "" : `Modulated by ${from.join(", ")}` + (live ? "" : ". Silent: the LFO's Depth is 0");
	}
}

let tabsRef = null; // fader.js initTabs: the panes

/** the MTX page with source r selected: in the pane that shows it, else in
 * another pane than the one tapped in (the Pi: its only one) */
export function showInMatrix(r, from, c) {
	const panes = tabsRef.panes;
	let pane = panes.find((p) => p.page === "mtx");
	if (!pane) {
		const here = panes.find((p) => !p.el || p.el.contains(from));
		pane = panes.find((p) => p !== here) ?? here;
		tabsRef.show(pane, "mtx");
	}
	const page = document.querySelector('.page[data-page="mtx"]');
	page?.querySelector(`.sources button[data-sub="${r}"]`)?.click();
	// the Pi shows one half of the targets: the one with this column
	if (c !== undefined) page?.dispatchEvent(new CustomEvent("mtx-column", { detail: String(c) }));
}

export function initModSources(tabs) {
	tabsRef = tabs;
	collectTargets();
	sources.forEach((s) => {
		PATHS[s.r].forEach((path) => {
			if (!path) return;
			socket.onParam(path, (v) => {
				s.depths.set(path, v);
				update(s);
			});
		});
		const lfo = LFO_DEPTH[s.r];
		if (!lfo) return;
		socket.onParam(lfo[0], (v) => {
			s.base = v;
			update(s);
		});
		PATHS.forEach((row) => {
			if (!row[lfo[1]]) return;
			socket.onParam(row[lfo[1]], (v) => {
				s.depthMods.set(row[lfo[1]], v);
				update(s);
			});
		});
	});
	sources.forEach(update);
}
