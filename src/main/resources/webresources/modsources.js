// Modulation sources: which matrix sources move something, and what.
//
// Every element naming a source ([data-mod-src]: the MTX source tabs, the
// LFO tabs, the Env 1 / 2 titles) carries a wave mark (.wv) after the name:
// full (.mod-live) while the source routes somewhere, dim (.mod-dim) while
// it is routed but does nothing (an LFO at Depth 0 that nothing modulates),
// none while it routes nowhere. The on/off lamp is a different mark.
//
// A tap on the shown LFO tab or on an Env title opens a list of the
// source's targets with a button to show it in the matrix.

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

function update(s) {
	const { routed, muted } = info(s);
	document.querySelectorAll(`[data-mod-src="${s.name}"]`).forEach((el) => {
		el.classList.toggle("mod-live", routed && !muted);
		el.classList.toggle("mod-dim", routed && muted);
	});
	s.watchers.forEach((cb) => cb({ routed, muted }));
	if (pop.source === s) fillPop();
}

// ---- the targets list --------------------------------------------------------

const pop = { el: null, source: null, anchor: null, tabs: null };

/** what the matrix calls a column right now (mode-dependent names, wireMatrixTargets) */
function targetName(path, fallback) {
	return document.querySelector(`.page[data-page="mtx"] .tf[data-osc="${path}"] label`)?.textContent || fallback;
}

function fillPop() {
	const s = pop.source;
	const { routed, muted } = info(s);
	let rows = "";
	for (const [group, targets] of MATRIX.groups) {
		const items = targets
			.map(([c, label]) => {
				const path = PATHS[s.r][c];
				const v = path ? s.depths.get(path) ?? 0.5 : 0.5;
				if (Math.abs(v - 0.5) <= NEUTRAL) return "";
				const p = Math.round((v - 0.5) * 200);
				return `<span class="modpop-t">${targetName(path, label)} <b>${p > 0 ? "+" : "−"}${Math.abs(p)}</b></span>`;
			})
			.filter(Boolean);
		if (items.length) rows += `<div class="modpop-row"><span class="modpop-g">${group}</span><span>${items.join("")}</span></div>`;
	}
	const note = !routed ? `${s.name} isn't routed. Set a depth in the matrix.` : muted ? `${s.name} Depth is 0: these routings do nothing.` : "";
	pop.el.innerHTML =
		`<div class="modpop-head">${s.name} Targets</div>` +
		rows +
		(note ? `<div class="modpop-note">${note}</div>` : "") +
		'<button type="button" class="modpop-go">Show in Matrix</button>';
	pop.el.querySelector(".modpop-go").addEventListener("click", () => {
		const r = s.r;
		const from = pop.anchor;
		closePop();
		showInMatrix(r, from);
	});
}

function openPop(s, anchor) {
	if (!pop.el) {
		pop.el = document.createElement("div");
		pop.el.className = "modpop";
		pop.el.addEventListener("click", (e) => (e.modpop = true));
		document.body.appendChild(pop.el);
	}
	pop.source = s;
	pop.anchor = anchor;
	// the page colour of where it was opened
	pop.el.style.setProperty("--color", getComputedStyle(anchor).getPropertyValue("--color"));
	fillPop();
	pop.el.classList.add("shown");
	const a = anchor.getBoundingClientRect();
	const w = pop.el.offsetWidth;
	pop.el.style.left = `${Math.max(4, Math.min(a.left, window.innerWidth - w - 4))}px`;
	pop.el.style.top = `${a.bottom + 4}px`;
}

function closePop() {
	pop.el?.classList.remove("shown");
	pop.source = null;
	pop.anchor = null;
}

function togglePop(s, anchor) {
	if (pop.source === s && pop.anchor === anchor) closePop();
	else openPop(s, anchor);
}

/** the MTX page with source r selected: in the pane that shows it, else in
 * another pane than the one tapped in (the Pi: its only one) */
function showInMatrix(r, from) {
	const panes = pop.tabs.panes;
	let pane = panes.find((p) => p.page === "mtx");
	if (!pane) {
		const here = panes.find((p) => !p.el || p.el.contains(from));
		pane = panes.find((p) => p !== here) ?? here;
		pop.tabs.show(pane, "mtx");
	}
	document.querySelector(`.page[data-page="mtx"] .sources button[data-sub="${r}"]`)?.click();
}

const sourceOf = (el) => sources.find((s) => s.name === el.dataset.modSrc);

export function initModSources(tabs) {
	pop.tabs = tabs;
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
	// LFO tabs: a second tap on the shown one. Capture on the segment: its
	// state before the tab's own handler shows it
	document.querySelectorAll(".seg.itabs").forEach((seg) =>
		seg.addEventListener(
			"click",
			(e) => {
				const b = e.target.closest("button[data-mod-src]");
				if (!b) return;
				e.modpop = true;
				if (b.classList.contains("on")) togglePop(sourceOf(b), b);
				else closePop();
			},
			true,
		),
	);
	document.querySelectorAll(".t.modsrc").forEach((b) => {
		b.title = `What ${b.dataset.modSrc} modulates`;
		b.addEventListener("click", (e) => {
			e.modpop = true;
			togglePop(sourceOf(b), b);
		});
	});
	document.querySelectorAll(".seg.itabs button[data-mod-src]").forEach((b) => (b.title = `Tap again: what ${b.dataset.modSrc} modulates`));
	document.addEventListener("click", (e) => !e.modpop && closePop());
	document.addEventListener("keydown", (e) => e.key === "Escape" && closePop());
	window.addEventListener("resize", closePop);
	sources.forEach(update);
}
