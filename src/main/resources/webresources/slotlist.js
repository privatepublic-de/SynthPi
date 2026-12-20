// The modulation slots on screen: a slot's row (the MTX page's list, the
// routing sheet's rows), the picker for a source, a target or a via, and the
// desktop's overview of the routings in use.
//
// A row, two lines: its number, Source and Target chips and ✕; the Depth as
// a horizontal fader, the Via chip and ↕ (Invert, greyed without a via). An
// empty slot is "+ Route" across its row. A row whose slot plays nothing
// now (another engine's control, slots.js idleWhy) keeps its values, names
// its target with the engine and is drawn dimmed, still editable; its number
// is ringed, and a tap on it shows why over the Depth line for a while.
//
// Rows are built once per place and kept (their faders subscribe for good);
// what changes is redrawn from the slots (slots.js onSlots), touching only
// what changed: the Pi repaints nothing else. No transitions.

import { socket } from "./socket.js";
import { OSC_ENGINES } from "./layout.js";
import {
	SLOTS, SOURCES, slots, slotPath, sourceName, targetName, targetGroups, engineKeyOf, isGlobalTarget,
	isGlobalSource, idleWhy, isMuted, isUsed, freeSlot, setSlot, clearSlot, onSlots, depthLabel, newDepth,
} from "./slots.js";

let makeFader = null;

/** text and a class only when they changed */
function text(el, t) {
	if (el.textContent !== t) el.textContent = t;
}

// ---- the picker ---------------------------------------------------------------

const picker = { el: null, body: null, title: null, resolve: null, others: false };

function buildPicker() {
	const el = document.createElement("div");
	el.className = "slotpick";
	el.setAttribute("role", "dialog");
	el.innerHTML =
		'<div class="slotpick-box"><div class="slotpick-head"><span class="slotpick-t"></span>' +
		'<button type="button" class="slotpick-more" hidden></button>' +
		'<button type="button" class="slotpick-x" aria-label="Close">×</button></div><div class="slotpick-body"></div></div>';
	el.addEventListener("pointerdown", (e) => e.stopPropagation()); // not the routing sheet's outside tap
	el.addEventListener("click", (e) => {
		if (e.target === el) done(null);
	});
	el.querySelector(".slotpick-x").addEventListener("click", () => done(null));
	document.body.appendChild(el);
	Object.assign(picker, { el, body: el.querySelector(".slotpick-body"), title: el.querySelector(".slotpick-t"), more: el.querySelector(".slotpick-more") });
	picker.more.addEventListener("click", () => picker.showOthers?.(!picker.others));
}

function done(value) {
	picker.el.classList.remove("shown");
	const r = picker.resolve;
	picker.resolve = null;
	r?.(value);
}

function chip(label, value, { on, off, why, engine, dim } = {}) {
	const b = document.createElement("button");
	b.type = "button";
	b.className = "slotpick-c";
	b.textContent = label;
	if (on) b.classList.add("on");
	if (dim) b.classList.add("dim");
	if (engine) b.dataset.engine = engine;
	if (off) {
		b.disabled = true;
		b.title = why;
	}
	b.addEventListener("click", () => done(value));
	return b;
}

function group(title, chips, cls = "") {
	const g = document.createElement("div");
	g.className = `slotpick-g ${cls}`;
	g.innerHTML = '<span class="slotpick-gt"></span><div class="slotpick-cs"></div>';
	g.firstChild.textContent = title;
	g.lastChild.append(...chips);
	return g;
}

/** the sources as chips; via: with None first; globalOnly: the others disabled */
function fillSources(current, { via, globalOnly }) {
	const chips = SOURCES.map((s) =>
		chip(s.name, s.code, {
			on: s.code === current,
			off: globalOnly && !s.global,
			why: "Synth-wide targets (FX, Out Volume, Turing) take global sources only: LFO 1, LFO 2, Wheel, Pressure, Turing",
		}),
	);
	if (via) chips.unshift(chip("None", 0, { on: current === 0 }));
	picker.body.replaceChildren(group(via ? "Scaled by" : "Sources", chips, "wide"));
}

/** the targets by group; source: the routing's source (a per-voice one can't
 * reach the FX); the other engines' targets behind a switch, dimmed */
function fillTargets(current, source) {
	const voiceOnly = source && !isGlobalSource(source);
	const groups = targetGroups();
	const out = [];
	let otherBox = null;
	const others = new Map(); // engine key → its controls on both oscillators (one row each)
	const nowRows = new Map(); // engine key → the row of the engine an oscillator plays (one row for both when they share it)
	for (const g of groups) {
		const key = g.engine;
		const other = key && !g.now;
		const chips = g.codes.map((c) =>
			chip(key ? targetName(c) : targetName(c), c, {
				on: c === current,
				engine: key || undefined,
				dim: other,
				off: voiceOnly && isGlobalTarget(c),
				why: `${sourceName(source)} is per voice: synth-wide targets take global sources only`,
			}),
		);
		if (other) {
			if (!others.has(key)) others.set(key, []);
			others.get(key).push(...chips);
		}
		else if (key && nowRows.has(key)) {
			// both oscillators play this engine: one row, named for both
			const row = nowRows.get(key);
			row.querySelector(".slotpick-cs").append(...chips);
			row.querySelector(".slotpick-gt").textContent = `OSC 1·2 ${OSC_ENGINES.find((e) => e.key === key).name}`;
		}
		else {
			const row = group(key ? `${g.title} ${OSC_ENGINES.find((e) => e.key === key).name}` : g.title, chips);
			if (key) nowRows.set(key, row);
			out.push(row);
		}
	}
	for (const [key, chips] of others) {
		otherBox ??= Object.assign(document.createElement("div"), { className: "slotpick-others" });
		otherBox.appendChild(group(OSC_ENGINES.find((e) => e.key === key).name, chips, "other"));
	}
	const more = picker.more;
	more.hidden = !otherBox;
	picker.showOthers = null;
	if (otherBox) {
		picker.showOthers = (on) => {
			picker.others = on;
			otherBox.hidden = !on;
			more.textContent = on ? "Hide Other Engines" : "Other Engines…";
			more.setAttribute("aria-expanded", String(on));
			more.title = "The controls of the engines the oscillators don't play now";
		};
		// a current target on another engine than its oscillator plays: shown at once
		const idleNow = groups.some((g) => g.engine && !g.now && g.codes.includes(current));
		picker.showOthers(picker.others || idleNow);
		out.push(otherBox);
	}
	picker.body.replaceChildren(...out);
}

/**
 * Opens the picker: kind "source" | "via" | "target". Resolves with the
 * picked code, or null when closed without a pick.
 */
export function pick(kind, current, { source = 0, target = 0 } = {}) {
	if (!picker.el) buildPicker();
	picker.resolve?.(null);
	picker.title.textContent = kind === "target" ? "Target" : kind === "via" ? "Via" : "Source";
	picker.more.hidden = true;
	if (kind === "target") fillTargets(current, source);
	else fillSources(current, { via: kind === "via", globalOnly: target && isGlobalTarget(target) });
	picker.el.classList.add("shown");
	return new Promise((resolve) => (picker.resolve = resolve));
}

/** a new routing in slot n: source, then target (either may be given) */
export async function route(n, { source = 0, target = 0 } = {}) {
	const src = source || (await pick("source", 0, { target }));
	if (!src) return;
	const tgt = target || (await pick("target", 0, { source: src }));
	if (!tgt) return;
	setSlot(n, { source: src, target: tgt, depth: newDepth(tgt), via: 0, invert: false });
}

// ---- a slot's row -------------------------------------------------------------

// the one row showing its reason, and when it goes again (no animation)
let shownWhy = null;
let whyTimer = 0;
function hideWhy() {
	clearTimeout(whyTimer);
	if (shownWhy) shownWhy.el.querySelector(".slot-why").hidden = true;
	shownWhy = null;
}
function toggleWhy(row) {
	const was = shownWhy === row;
	hideWhy();
	if (was) return;
	const box = row.el.querySelector(".slot-why");
	const l2 = row.el.querySelector(".slot-l2");
	box.textContent = row.why;
	box.style.top = `${l2.offsetTop}px`;
	box.style.minHeight = `${l2.offsetHeight}px`;
	box.hidden = false;
	shownWhy = row;
	whyTimer = setTimeout(hideWhy, 5000);
}

/** One row for slot n (built once, redrawn by update()). */
export function slotRow(n) {
	const el = document.createElement("div");
	el.className = "mslot";
	el.dataset.n = String(n);
	el.innerHTML =
		`<div class="slot-l1"><button type="button" class="slot-n" tabindex="-1">${n}</button>` +
		'<button type="button" class="slot-chip slot-src"></button><span class="slot-to">→</span>' +
		'<button type="button" class="slot-chip slot-tgt"></button>' +
		`<button type="button" class="slot-x" aria-label="Clear slot ${n}" title="Clear this slot">×</button></div>` +
		'<div class="slot-l2"><div class="tf horiz slot-depth" data-bipolar></div>' +
		'<button type="button" class="slot-chip slot-via"></button>' +
		'<button type="button" class="slot-inv" title="Invert the via: full depth with it at 0, none at its top">↕</button></div>' +
		`<button type="button" class="slot-add">+ Route</button>` +
		'<div class="slot-why" role="status" hidden></div>';
	const fader = el.querySelector(".slot-depth");
	fader.dataset.osc = slotPath(n, "depth");
	fader.dataset.label = `Slot ${n} Depth`;
	const tf = makeFader(fader);
	const s = slots[n - 1];
	const q = (c) => el.querySelector(c);
	q(".slot-src").addEventListener("click", async () => {
		const v = await pick("source", s.source, { target: s.target });
		if (v) setSlot(n, { source: v });
	});
	q(".slot-tgt").addEventListener("click", async () => {
		const v = await pick("target", s.target, { source: s.source });
		if (v) setSlot(n, { target: v });
	});
	q(".slot-via").addEventListener("click", async () => {
		const v = await pick("via", s.via, { target: s.target });
		if (v !== null) setSlot(n, { via: v, invert: v ? s.invert : false });
	});
	q(".slot-inv").addEventListener("click", () => s.via && setSlot(n, { invert: !s.invert }));
	q(".slot-x").addEventListener("click", () => clearSlot(n));
	q(".slot-add").addEventListener("click", () => route(n));
	// a dimmed row's number (ringed) shows why it plays nothing, over its
	// Depth line: touch has no hover text
	q(".slot-n").addEventListener("click", () => {
		if (row.why) toggleWhy(row);
	});
	q(".slot-why").addEventListener("click", () => hideWhy());
	// chips and buttons are no fader drags, and no outside tap of a sheet
	el.querySelectorAll("button").forEach((b) => b.addEventListener("pointerdown", (e) => e.stopPropagation()));
	const row = { el, n, tf, key: "", why: "" };
	row.update = () => update(row);
	update(row);
	return row;
}

function update(row) {
	const s = slots[row.n - 1];
	const why = idleWhy(s.source, s.target);
	const muted = isMuted(s.source);
	const key = `${s.source} ${s.target} ${s.via} ${s.invert} ${why} ${muted}`;
	if (key === row.key) return;
	const targetChanged = row.key.split(" ")[1] !== String(s.target);
	row.key = key;
	const el = row.el;
	const used = isUsed(s);
	el.classList.toggle("empty", !used);
	el.classList.toggle("idle", !!why);
	el.classList.toggle("muted", muted);
	row.why = why ? `Plays nothing now: ${why}` : muted ? `Plays nothing now: ${sourceName(s.source)} Depth is 0 (MOD page)` : "";
	el.title = row.why;
	const num = el.querySelector(".slot-n");
	num.tabIndex = row.why ? 0 : -1;
	if (row.why) num.setAttribute("aria-label", `Slot ${row.n}: why it plays nothing`);
	else num.removeAttribute("aria-label");
	if (shownWhy === row) {
		if (row.why) text(el.querySelector(".slot-why"), row.why);
		else hideWhy();
	}
	text(el.querySelector(".slot-src"), sourceName(s.source));
	const tgt = el.querySelector(".slot-tgt");
	text(tgt, targetName(s.target, !!why && !!engineKeyOf(s.target)));
	const eng = engineKeyOf(s.target);
	if (eng) tgt.dataset.engine = eng;
	else delete tgt.dataset.engine;
	const via = el.querySelector(".slot-via");
	text(via, s.via ? `via ${sourceName(s.via)}` : "via —");
	via.classList.toggle("none", !s.via);
	const inv = el.querySelector(".slot-inv");
	inv.classList.toggle("on", s.invert && !!s.via);
	inv.disabled = !s.via;
	inv.setAttribute("aria-pressed", String(s.invert && !!s.via));
	// the depth reads in st on a pitch target, % elsewhere: redraw its cap
	if (targetChanged) row.tf.redraw?.();
	row.tf.el.setAttribute("aria-label", `Slot ${row.n} Depth, ${depthLabel(s.target, s.depth)}`);
}

// ---- the MTX page ---------------------------------------------------------------

let pointTimer = 0;
/** outlines the rows of slots ns on the MTX page for a moment (no animation: the Pi), scrolled to */
export function pointAt(ns) {
	const page = document.querySelector('.page[data-page="mtx"]');
	page.querySelectorAll(".mslot.pointed").forEach((r) => r.classList.remove("pointed"));
	clearTimeout(pointTimer);
	ns.forEach((n, i) => {
		const r = page.querySelector(`.slotlist > .mslot[data-n="${n}"]`);
		r?.classList.add("pointed");
		if (i === 0) r?.scrollIntoView({ block: "nearest" });
	});
	pointTimer = setTimeout(() => page.querySelectorAll(".mslot.pointed").forEach((r) => r.classList.remove("pointed")), 1500);
}

/** the desktop's overview: rows the sources, columns the targets in use */
function overview(page) {
	const map = document.createElement("div");
	map.className = "slot-over";
	page.appendChild(map);
	const full = document.createElement("div");
	full.className = "slot-over-full";
	full.textContent = "All 12 slots are used: clear one (×) to route more";
	page.appendChild(full);
	let built = ""; // the routings drawn: rebuilt only when they change, depths painted in place
	let cells = []; // [{ cell, bar, src, target }]
	const addTarget = (src) => {
		const n = freeSlot();
		if (n) route(n, { source: src.code });
	};
	const build = (used, targets) => {
		map.replaceChildren();
		cells = [];
		// no routings: the sources in one column, the hint beside them
		map.style.gridTemplateColumns = targets.length ? `max-content repeat(${targets.length}, minmax(28px, 64px))` : "max-content minmax(0, 260px)";
		map.appendChild(Object.assign(document.createElement("span"), { className: "slot-over-corner" }));
		targets.forEach((t) => {
			const h = document.createElement("span");
			h.className = "slot-over-col";
			h.textContent = targetName(t);
			const eng = engineKeyOf(t);
			if (eng) h.dataset.engine = eng;
			map.appendChild(h);
		});
		if (!targets.length) {
			const e = document.createElement("span");
			e.className = "slot-over-empty";
			e.textContent = "No routings yet. Tap + Route in a slot, or a source's name here to give it a target.";
			map.appendChild(e);
		}
		for (const src of SOURCES) {
			const name = document.createElement("button");
			name.type = "button";
			name.className = "slot-over-src";
			name.dataset.modSrc = src.name; // its count badge (modsources.js)
			name.innerHTML = `<span></span><span class="mc">0</span>`;
			name.firstChild.textContent = src.name;
			name.title = `${src.name}: + Target`;
			name.addEventListener("click", () => addTarget(src));
			map.appendChild(name);
			targets.forEach((t) => {
				const cell = document.createElement("button");
				cell.type = "button";
				cell.className = "slot-over-cell";
				const here = used.filter((s) => s.source === src.code && s.target === t).map((s) => s.n);
				if (here.length) {
					const bar = document.createElement("i");
					cell.appendChild(bar);
					cells.push({ cell, bar, ns: here });
					cell.addEventListener("click", () => pointAt(here));
				} else {
					cell.classList.add("free");
					cell.title = `${src.name}: + Target`;
					cell.addEventListener("click", () => addTarget(src));
				}
				map.appendChild(cell);
			});
		}
		document.dispatchEvent(new CustomEvent("mod-sources-redraw")); // the new names' badges
	};
	const paint = () => {
		for (const { cell, bar, ns } of cells) {
			const here = ns.map((n) => slots[n - 1]);
			const d = here.reduce((a, s) => a + (s.depth - 0.5), 0);
			bar.style.top = d > 0 ? `${50 - Math.min(0.5, d) * 100}%` : "50%";
			bar.style.height = `${Math.min(0.5, Math.abs(d)) * 100}%`;
			cell.classList.toggle("idle", here.every((s) => !!idleWhy(s.source, s.target)));
			cell.title = here
				.map((s) => `Slot ${s.n}: ${sourceName(s.source)} → ${targetName(s.target)} ${depthLabel(s.target, s.depth)}${s.via ? ` via ${sourceName(s.via)}` : ""}`)
				.join("\n");
		}
	};
	const draw = () => {
		const used = slots.filter(isUsed);
		const targets = [...new Set(used.map((s) => s.target))].sort((a, b) => order(a) - order(b));
		const key = JSON.stringify(used.map((s) => [s.n, s.source, s.target]));
		if (key !== built) {
			built = key;
			build(used, targets);
		}
		paint();
		full.hidden = !!freeSlot();
	};
	onSlots(draw);
	socket.onParam("/osc/mode", draw);
	socket.onParam("/osc/2/mode", draw);
	draw();
}

/** targets in the picker's order, for the overview's columns */
function order(code) {
	const all = targetGroups().flatMap((g) => g.codes);
	const i = all.indexOf(code);
	return i < 0 ? 9999 : i;
}

/**
 * The MTX page: the 12 slots as a list (the Pi: two columns of six rows),
 * the desktop's overview beside it. fader(el) makes el a TouchFader.
 */
export function initSlotList(isDesk, fader) {
	makeFader = fader;
	const page = document.querySelector('.page[data-page="mtx"]');
	const list = document.createElement("div");
	list.className = "slotlist";
	page.appendChild(list);
	const rows = [];
	for (let n = 1; n <= SLOTS; n++) {
		const r = slotRow(n);
		rows.push(r);
		list.appendChild(r.el);
	}
	onSlots(() => rows.forEach((r) => r.update()));
	if (isDesk) overview(page);
}

/** makeFader for rows built elsewhere (the routing sheet) */
export function setFaderMaker(fader) {
	makeFader = fader;
}
