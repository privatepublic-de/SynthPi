// The modulation slots on screen: a slot's row (the MTX page's list, the
// routing sheet's rows), the picker for a source or a target, and a slot's
// options (Via, Invert, Clear Slot).
//
// A row is one surface with three places to touch: the Source → Target line
// (each name opens its picker; plain text, no boxes), the Depth as one
// horizontal fader under it, and the button at its end, as tall as the row,
// which opens the options. That button names the via when there is one and
// shows … when there is none: few routings use a via, so a row without one
// draws nothing for it. Empty slots are quiet frames, any of them
// a tap away from a routing; the next free one says "+ Route". A row whose slot plays nothing now keeps its values and stays
// editable, its colour gone; the end that silences it says why in a word
// ("Odd/Even 2 Additive", "LFO 1 Depth 0"), its options in a sentence.
//
// Rows are built once per place and kept (their faders subscribe for good);
// what changes is redrawn from the slots (slots.js onSlots), touching only
// what changed: the Pi repaints nothing else. No transitions.

import { OSC_ENGINES } from "./layout.js";
import {
	SLOTS, SOURCES, slots, slotPath, sourceName, targetName, targetGroups, engineKeyOf, isGlobalTarget,
	isGlobalSource, idleWhy, idleNote, isMuted, isUsed, freeSlot, setSlot, clearSlot, onSlots, depthLabel, newDepth,
} from "./slots.js";

let makeFader = null;

/** text and a class only when they changed */
function text(el, t) {
	if (el.textContent !== t) el.textContent = t;
}

// ---- the picker ---------------------------------------------------------------

const picker = { el: null, body: null, title: null, resolve: null, others: false, slot: 0, drawn: "" };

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
	picker.slot = 0;
	const r = picker.resolve;
	picker.resolve = null;
	r?.(value);
}

function chip(label, value, { on, off, why, engine, dim, tap } = {}) {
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
	b.addEventListener("click", () => (tap ?? done)(value));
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

/** the sources as chips, for a routing's source or a slot's via; globalOnly: the others disabled */
const sourceChips = (current, globalOnly, tap) =>
	SOURCES.map((s) =>
		chip(s.name, s.code, {
			on: s.code === current,
			off: globalOnly && !s.global,
			why: "Synth-wide targets (FX, Out Volume, Turing) take global sources only: LFO 1, LFO 2, Wheel, Pressure, Turing",
			tap,
		}),
	);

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
			chip(targetName(c), c, {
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
 * Opens the picker: kind "source" | "target". Resolves with the picked code,
 * or null when closed without a pick.
 */
export function pick(kind, current, { source = 0, target = 0 } = {}) {
	if (!picker.el) buildPicker();
	picker.resolve?.(null);
	picker.slot = 0;
	picker.title.textContent = kind === "target" ? "Target" : "Source";
	picker.more.hidden = true;
	if (kind === "target") fillTargets(current, source);
	else picker.body.replaceChildren(group("Sources", sourceChips(current, target && isGlobalTarget(target)), "wide"));
	picker.el.classList.add("shown");
	return new Promise((resolve) => (picker.resolve = resolve));
}

// ---- a slot's options ---------------------------------------------------------

/** why slot s plays nothing now, as a sentence, or "" */
function silentWhy(s) {
	const why = idleWhy(s.source, s.target, s.via);
	return why ? `Plays nothing now: ${why}` : isMuted(s.source) ? `Plays nothing now: ${sourceName(s.source)} Depth is 0 (MOD page)` : "";
}

/** Slot n's options in the picker's box: the via, its Invert, Clear Slot. It
 * stays open while they are set, so a via and its Invert are one visit. */
function openOptions(n) {
	if (!picker.el) buildPicker();
	picker.resolve?.(null);
	picker.resolve = null;
	picker.slot = n;
	picker.drawn = "";
	picker.more.hidden = true;
	drawOptions();
	picker.el.classList.add("shown");
}

function drawOptions() {
	const n = picker.slot;
	if (!n) return;
	const s = slots[n - 1];
	if (!isUsed(s)) return done(null); // cleared, here or elsewhere
	const why = silentWhy(s);
	const key = `${n} ${s.source} ${s.target} ${s.via} ${s.invert} ${why}`;
	if (key === picker.drawn) return; // a depth step
	picker.drawn = key;
	picker.title.textContent = `${sourceName(s.source)} → ${targetName(s.target)}`;
	const setVia = (via) => setSlot(n, { via, invert: via ? s.invert : false });
	const vias = [chip("None", 0, { on: !s.via, tap: setVia }), ...sourceChips(s.via, isGlobalTarget(s.target), setVia)];
	const setInvert = (invert) => setSlot(n, { invert });
	const inv = group("Invert", [
		chip("Off", false, { on: !!s.via && !s.invert, off: !s.via, why: "Pick a via first", tap: setInvert }),
		chip("On", true, { on: !!s.via && s.invert, off: !s.via, why: "Pick a via first", tap: setInvert }),
	]);
	const hint = document.createElement("span");
	hint.className = "slotpick-hint";
	const via = sourceName(s.via);
	hint.textContent = !s.via ? "A via scales the depth: the wheel fading in vibrato, for example"
		: s.invert ? `Full depth with ${via} at its lowest, none at its top`
		: `Full depth with ${via} at its top, none at its lowest`;
	inv.lastChild.appendChild(hint);
	const clear = document.createElement("button");
	clear.type = "button";
	clear.className = "slotpick-clear";
	clear.textContent = "Clear Slot";
	clear.addEventListener("click", () => {
		done(null);
		clearSlot(n);
	});
	const parts = [group("Via", vias, "wide"), inv, clear];
	if (why) parts.unshift(Object.assign(document.createElement("div"), { className: "slotpick-why", textContent: why }));
	picker.body.replaceChildren(...parts);
}
onSlots(drawOptions);

// ---- a new routing --------------------------------------------------------------

/** a new routing in slot n: source, then target (either may be given) */
export async function route(n, { source = 0, target = 0 } = {}) {
	const src = source || (await pick("source", 0, { target }));
	if (!src) return;
	const tgt = target || (await pick("target", 0, { source: src }));
	if (!tgt) return;
	setSlot(n, { source: src, target: tgt, depth: newDepth(tgt), via: 0, invert: false });
}

// ---- a slot's row -------------------------------------------------------------

/** One row for slot n (built once, redrawn by update()). */
export function slotRow(n) {
	const el = document.createElement("div");
	el.className = "mslot";
	el.dataset.n = String(n);
	el.innerHTML =
		'<button type="button" class="slot-name slot-src"><span></span><small></small></button>' +
		'<button type="button" class="slot-name slot-tgt"><span></span><small></small></button>' +
		'<div class="tf horiz slot-depth" data-bipolar></div>' +
		'<button type="button" class="slot-more"><small></small><span></span></button>' +
		'<button type="button" class="slot-add">+ Route</button>';
	const fader = el.querySelector(".slot-depth");
	fader.dataset.osc = slotPath(n, "depth");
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
	q(".slot-more").addEventListener("click", () => openOptions(n));
	q(".slot-add").addEventListener("click", () => route(n));
	// buttons are no fader drags, and no outside tap of a sheet
	el.querySelectorAll("button").forEach((b) => b.addEventListener("pointerdown", (e) => e.stopPropagation()));
	const row = { el, n, tf, key: "" };
	row.update = () => update(row);
	update(row);
	return row;
}

function update(row) {
	const s = slots[row.n - 1];
	const why = silentWhy(s);
	const note = idleNote(s.source, s.target, s.via);
	const key = `${s.source} ${s.target} ${s.via} ${s.invert} ${why} ${note.source} ${note.target}`;
	if (key === row.key) return;
	const targetChanged = row.key.split(" ")[1] !== String(s.target);
	row.key = key;
	const el = row.el;
	el.classList.toggle("empty", !isUsed(s));
	el.classList.toggle("silent", !!why);
	el.title = why;
	const source = sourceName(s.source);
	const target = targetName(s.target);
	const src = el.querySelector(".slot-src");
	text(src.firstChild, source);
	text(src.lastChild, note.source);
	const tgt = el.querySelector(".slot-tgt");
	text(tgt.firstChild, target);
	text(tgt.lastChild, note.target);
	const eng = engineKeyOf(s.target);
	if (eng) tgt.dataset.engine = eng;
	else delete tgt.dataset.engine;
	const more = el.querySelector(".slot-more");
	text(more.firstChild, !s.via ? "" : s.invert ? "via inv." : "via");
	text(more.lastChild, s.via ? sourceName(s.via) : "…");
	more.classList.toggle("none", !s.via);
	more.setAttribute("aria-label", `${source} → ${target}${s.via ? ` via ${sourceName(s.via)}${s.invert ? ", inverted" : ""}` : ""}: via, invert, clear`);
	more.title = "Via, Invert, Clear Slot";
	// the drag bubble's name
	row.tf.labelEl.textContent = `${source} → ${target}`;
	// the depth reads in st on a pitch target, % elsewhere: redraw its cap
	if (targetChanged) row.tf.redraw?.();
	row.tf.el.setAttribute("aria-label", `${source} → ${target}, Depth`);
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

/**
 * The MTX page: the 12 slots as a list, two columns of six on both screens.
 * fader(el) makes el a TouchFader.
 */
export function initSlotList(fader) {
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
	const draw = () => {
		const next = freeSlot();
		rows.forEach((r) => {
			r.update();
			r.el.classList.toggle("next", r.n === next); // the empty slot that says + Route
		});
	};
	onSlots(draw);
	draw();
}

/** makeFader for rows built elsewhere (the routing sheet) */
export function setFaderMaker(fader) {
	makeFader = fader;
}
