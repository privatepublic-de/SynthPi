// The routing sheet: the slots (slots.js) of one end of a routing, where
// the control is. Every way into routing outside the MTX page opens it, and
// its rows are slot rows as on the MTX page (slotlist.js), on the same
// parameters.
//
// Target view: the slots aimed at one control, opened by a tap (click,
// Enter) on the label of a control a slot can modulate (layout.js `mod` →
// data-mtx: its target codes; a pad's axis name; the Out Volume: Level).
// A control with two codes (a Semi fader: Pitch and its own oscillator's)
// gets a section each. Under each, + Source: the sources as chips; a pick
// takes the first free slot with a small depth. No free slot: it says so
// and offers Open Matrix.
//
// Source view: the slots one source feeds, opened by a tap on an LFO or
// Env tab's badge, a second tap on the shown tab, or the Turing title; +
// Target opens the target picker.
//
// An LFO at Depth 0 (MOD page) that nothing modulates does nothing: its
// rows are dimmed and a note says so. The sheet sits beside the module it
// was opened from, inside the pane (desktop) or page (Pi); static, no
// transitions (Pi repaints cost audio).

import { socket } from "./socket.js";
import { ENGINE_PATHS } from "./layout.js";
import { GLOBAL_ONLY, SOURCES, SLOTS, T, slots, isUsed, freeSlot, addRouting, sourceName, sourceCode, targetName, isGlobalTarget, newDepth, onSlots } from "./slots.js";
import { slotRow, pick } from "./slotlist.js";
import { isMuted, showInMatrix, codesOf } from "./modsources.js";

const sheet = { el: null, head: null, body: null, note: null, rows: null, view: null, anchor: null, built: "" };

function build() {
	const el = document.createElement("div");
	el.className = "modsheet";
	el.setAttribute("role", "dialog");
	el.innerHTML =
		'<div class="modsheet-head"><span class="modsheet-t"></span>' +
		'<button type="button" class="modsheet-go">Open Matrix</button>' +
		'<button type="button" class="modsheet-x" aria-label="Close">×</button></div>' +
		'<div class="modsheet-body"></div><div class="modsheet-note"></div>';
	el.querySelector(".modsheet-x").addEventListener("click", close);
	el.querySelector(".modsheet-go").addEventListener("click", openMatrix);
	document.body.appendChild(el);
	Object.assign(sheet, {
		el,
		head: el.querySelector(".modsheet-t"),
		body: el.querySelector(".modsheet-body"),
		note: el.querySelector(".modsheet-note"),
		// a row per slot, built once (their faders subscribe for good), shown where they belong
		rows: Array.from({ length: SLOTS }, (_x, i) => slotRow(i + 1)),
	});
}

/** the MTX page, pointing at the slots shown here */
function openMatrix() {
	const anchor = sheet.anchor;
	const flash = sheet.rows.filter((r) => r.el.parentNode && !r.el.hidden).map((r) => r.n);
	close();
	showInMatrix(anchor, flash);
}

/** the slots a view shows */
function slotsOf(view, code) {
	return slots.filter((s) => isUsed(s) && (view.kind === "source" ? s.source === view.code : s.target === code));
}

/** "All 12 slots are used" with Open Matrix, or the add button */
function addLine(label, onAdd) {
	const line = document.createElement("div");
	line.className = "modsheet-add";
	if (freeSlot()) {
		const b = document.createElement("button");
		b.type = "button";
		b.className = "modsheet-plus";
		b.textContent = label;
		b.addEventListener("click", onAdd);
		line.appendChild(b);
	} else {
		line.innerHTML = '<span class="modsheet-full">All 12 slots are used</span><button type="button" class="modsheet-plus">Open Matrix</button>';
		line.querySelector("button").addEventListener("click", openMatrix);
	}
	return line;
}

/** + Source under a target's section: the sources as chips (the FX: global
 * ones only); folded: a + Source button that unfolds them (two sections) */
function sourceChips(code, folded) {
	if (!freeSlot()) return addLine("", null);
	if (folded) {
		const line = addLine("+ Source", () => line.replaceWith(sourceChips(code, false)));
		return line;
	}
	const box = document.createElement("div");
	box.className = "modsheet-chips";
	box.innerHTML = '<span class="modsheet-chips-l">+ Source</span>';
	const global = isGlobalTarget(code);
	for (const src of SOURCES) {
		const b = document.createElement("button");
		b.type = "button";
		b.textContent = src.name;
		if (global && !src.global) {
			b.disabled = true;
			b.title = GLOBAL_ONLY;
		}
		b.addEventListener("click", () => addRouting(src.code, code, newDepth(code)));
		box.appendChild(b);
	}
	return box;
}

/** what the shown view lists: its key, the slots in use with their ends, whether one is free */
const structure = () =>
	`${sheet.view?.key}|${slots.filter(isUsed).map((s) => `${s.n}:${s.source}:${s.target}`).join(",")}|${!!freeSlot()}`;

/** fills the sheet's body from the slots now (on opening and when its routings change) */
function fill() {
	const v = sheet.view;
	const parts = [];
	const add = (slotsHere) => {
		const box = document.createElement("div");
		box.className = "modsheet-rows";
		for (const s of slotsHere) box.appendChild(sheet.rows[s.n - 1].el);
		parts.push(box);
		return box;
	};
	if (v.kind === "source") {
		add(slotsOf(v));
		parts.push(addLine("+ Target", async () => {
			const t = await pick("target", 0, { source: v.code });
			if (t) addRouting(v.code, t, newDepth(t));
		}));
	} else {
		for (const code of v.codes) {
			// a section per target; the Out Volume's Level always (phase 3 adds Out Volume)
			if (v.codes.length > 1 || code === T.LEVEL) {
				const h = document.createElement("div");
				h.className = "modsheet-sec";
				h.textContent = targetName(code);
				parts.push(h);
			}
			const here = slotsOf(v, code);
			const box = add(here);
			if (!here.length) box.innerHTML = '<span class="modsheet-none">No routing yet</span>';
			parts.push(sourceChips(code, v.codes.length > 1));
		}
	}
	sheet.body.replaceChildren(...parts);
	sheet.built = structure();
	for (const r of sheet.rows) r.update();
	sheet.el.classList.toggle("by-src", v.kind === "source");
	fillNote();
}

function fillNote() {
	const v = sheet.view;
	const shown = sheet.rows.filter((r) => r.el.isConnected && r.el.closest(".modsheet"));
	const silent = [1, 2].filter((c) => isMuted(c) && shown.some((r) => slots[r.n - 1].source === c));
	const names = silent.map(sourceName);
	sheet.note.textContent = !names.length ? ""
		: v.kind === "source" ? `${names[0]} Depth is 0 (MOD page): these routings do nothing.`
		: `${names.join(" and ")} at Depth 0 (MOD page): ${names.length > 1 ? "their routings here do" : "its routing here does"} nothing.`;
}

/** beside the module it was opened from, on the side with more room, inside
 * the pane (desktop) or page (Pi) */
function place(anchor) {
	const box = (anchor.closest(".pane") ?? document.getElementById("main")).getBoundingClientRect();
	let a = (anchor.closest(".mod, #outstrip") ?? anchor).getBoundingClientRect();
	// a module as wide as the page (the filter): beside the control itself
	if (a.width > box.width * 0.8) a = (anchor.closest(".tf, .xypad") ?? anchor).getBoundingClientRect();
	const roomL = a.left - box.left - 8;
	const roomR = box.right - a.right - 8;
	const w = Math.min(box.width - 8, Math.min(Math.max(box.width / 2 - 6, 380), 460));
	const left = roomL > roomR ? Math.max(box.left + 4, a.left - 4 - w) : Math.min(box.right - 4 - w, a.right + 4);
	const s = sheet.el.style;
	s.left = `${left}px`;
	s.width = `${w}px`;
	s.top = `${box.top + 4}px`;
	s.maxHeight = `${box.height - 8}px`;
}

function show(view, anchor, title) {
	if (!sheet.el) build();
	sheet.view = view;
	sheet.anchor = anchor;
	sheet.head.textContent = title;
	sheet.el.setAttribute("aria-label", view.kind === "source" ? `${title} routings` : title);
	// the colour of the module it was opened on; the page's for one that can be
	// off (a filter: grey while it is)
	const tint = anchor.closest("[data-off]")?.closest(".page") ?? anchor;
	sheet.el.style.setProperty("--color", getComputedStyle(tint).getPropertyValue("--color"));
	fill();
	sheet.el.classList.add("shown");
	place(anchor);
	// too long for the header (the Pi's font): the target's name alone
	if (sheet.head.scrollWidth > sheet.head.clientWidth) sheet.head.textContent = title.replace(/ Modulation$/, "");
}

/** the target view of a control's codes; one code: titled by its target's name ("Chorus Amount", "Shape 2"); more: by name, the control's label */
const openTarget = (codes, anchor, name) =>
	show({ kind: "target", codes, key: codes.join(" ") }, anchor, `${codes.length === 1 ? targetName(codes[0]) : name} Modulation`);

/** the source view of source code */
export const openSource = (code, anchor) => show({ kind: "source", code, key: String(code) }, anchor, sourceName(code));

function close() {
	sheet.el?.classList.remove("shown");
	sheet.view = null;
	sheet.anchor = null;
}

const isOpen = (key, anchor) => sheet.view?.key === key && sheet.anchor === anchor;

/** a label (or a pad's axis name) that opens a view: open() on a tap,
 * Enter or Space; a second one closes it */
function wire(label, open, same) {
	if (!label) return;
	label.classList.add("modlink");
	label.tabIndex = 0;
	label.setAttribute("role", "button");
	if (!label.title) label.title = "Show or add modulation";
	// not a fader drag: the fader takes pointerdown on its whole element
	label.addEventListener("pointerdown", (e) => {
		e.stopPropagation();
		e.preventDefault();
	});
	const toggle = () => (same() ? close() : open());
	label.addEventListener("click", toggle);
	label.addEventListener("keydown", (e) => {
		if (e.key !== "Enter" && e.key !== " ") return;
		e.preventDefault();
		e.stopPropagation(); // not the fader's own keys
		toggle();
	});
}

/** the name a control's routing sheet takes: its label, the Out Volume's, a pad axis's */
const nameOf = (label) => (label.querySelector("b") ?? label).textContent.trim();

export function initModSheet() {
	// target view: every control with target codes (faders: their label; a pad's axis name)
	document.querySelectorAll("[data-mtx]").forEach((el) => {
		const label = el.classList.contains("tf") ? el.querySelector(":scope > label") : el;
		const codes = codesOf(el);
		const key = codes.join(" ");
		wire(label, () => openTarget(codes, label, nameOf(label)), () => isOpen(key, label));
	});
	// source view: a tap on an LFO / Env tab's count badge (the tab shows
	// too), a second tap on the shown tab, the Turing title. Capture: the
	// tab's state before its own handler shows it, which a finger does as it
	// lands, so it is noted then
	const codeOf = (el) => sourceCode(el.dataset.modSrc);
	document.querySelectorAll(".seg.itabs").forEach((seg) => {
		let down = null; // the tab last pressed, and whether it was the shown one
		seg.addEventListener("pointerdown", (e) => {
			const b = e.target.closest("button[data-mod-src]");
			down = b && { b, on: b.classList.contains("on") };
		}, true);
		seg.addEventListener(
			"click",
			(e) => {
				const b = e.target.closest("button[data-mod-src]");
				if (!b) return;
				const on = e.detail && down?.b === b ? down.on : b.classList.contains("on");
				if (on || e.target.closest(".mc")) {
					isOpen(String(codeOf(b)), b) ? close() : openSource(codeOf(b), b);
				}
				else close();
			},
			true,
		);
	});
	document.querySelectorAll(".seg.itabs button[data-mod-src]").forEach((b) => {
		b.title = `Tap the count, or the shown tab again: ${b.dataset.modSrc}'s routings`;
		b.addEventListener("pointerdown", (e) => e.stopPropagation());
	});
	document.querySelectorAll(".t.modsrc").forEach((b) => {
		b.title = `${b.dataset.modSrc}'s routings`;
		b.addEventListener("pointerdown", (e) => e.stopPropagation());
		b.addEventListener("click", () => (isOpen(String(codeOf(b)), b) ? close() : openSource(codeOf(b), b)));
	});
	// the slots changed (a pick, a ✕, a load): what the shown view lists; a
	// depth step (a drag in the sheet) changes none of that, and a rebuild
	// would move the row under the finger
	onSlots(() => {
		if (!sheet.view) return;
		if (structure() !== sheet.built) fill();
		else {
			for (const r of sheet.rows) r.update();
			fillNote();
		}
	});
	for (const path of ["/mod/1/amount", "/mod/2/amount"]) socket.onParam(path, () => sheet.view && fillNote());
	for (const path of Object.values(ENGINE_PATHS)) socket.onParam(path, () => sheet.view && fill()); // idle rows
	// outside taps close it; the picker (over it) is no outside tap
	document.addEventListener("pointerdown", (e) => sheet.view && !sheet.el.contains(e.target) && !e.target.closest(".slotpick") && close());
	document.addEventListener("keydown", (e) => e.key === "Escape" && close());
	window.addEventListener("resize", close);
}
