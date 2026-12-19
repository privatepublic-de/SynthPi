// The routing sheet: the matrix, one end at a time, where the control is.
// Every way into routing outside the MTX page opens it, and every depth in
// it is a fader on the same parameter as its MTX fader.
//
// Target view: every source's depth for one matrix column, a row each
// ("No route" where the matrix has none). Opened by a tap (click, Enter) on
// the label of a control the matrix modulates (layout.js `mod` → data-mtx;
// the Out Volume). Additive: a spectrum
// control's label or the OSC header's Mod button opens the view of one of
// the oscillator's two matrix columns, with a switch between the two and
// the pick of what the shown one modulates (Bright … Comb).
//
// Source view: one source's depth for every target it can reach, in the
// matrix's column order (columns the engines ignore left out).
// Opened by a tap on an LFO or Env tab's badge, a second tap on the shown
// tab, or the Turing title.
//
// An LFO at Depth 0 (MOD page) does nothing: its rows are dimmed and a note
// says so. The sheet sits beside the module it was opened from, inside the
// pane (desktop) or page (Pi); static, no transitions (Pi repaints cost
// audio).

import { socket } from "./socket.js";
import { PATHS } from "./matrix.js";
import { MATRIX, ADD_DESTS, ADD_MTX_COLUMNS, ENGINE_PATHS, engineOf, cellRead } from "./layout.js";
import { watchSource, showInMatrix, routedTo } from "./modsources.js";
import { DEST_PATHS } from "./addmods.js";

const sheet = { el: null, head: null, pre: null, body: null, note: null, views: new Map(), view: null, anchor: null };
const muted = [false, false]; // LFO 1, LFO 2 at Depth 0
let makeFader = null;

// the matrix's column order (groups left to right)
const ORDER = MATRIX.groups.flatMap(([, targets]) => targets.map(([c]) => c));
/** whether matrix column c is a pick of an additive oscillator */
const isAdditive = (c) => c in ADD_MTX_COLUMNS && engineOf(ADD_MTX_COLUMNS[c][1]) === "add";

/** a matrix column as the MTX page names it now; Pitch and Amp
 * Env columns with their group ("Pitch All", "Amp Env Time") */
const PREFIXED = new Set(["Pitch", "Amp Env"]);
function colName(c) {
	const name = document.querySelector(`.page[data-page="mtx"] .tf[data-mtx-col="${c}"] label`)?.textContent ?? "";
	const group = MATRIX.groups.find(([, targets]) => targets.some(([col]) => col === c))?.[0];
	return PREFIXED.has(group) ? `${group} ${name}` : name;
}

function build() {
	const el = document.createElement("div");
	el.className = "modsheet";
	el.setAttribute("role", "dialog");
	el.innerHTML =
		'<div class="modsheet-head"><span class="modsheet-t"></span>' +
		'<button type="button" class="modsheet-go">Open Matrix</button>' +
		'<button type="button" class="modsheet-x" aria-label="Close">×</button></div>' +
		'<div class="modsheet-pre"></div><div class="modsheet-body"></div><div class="modsheet-note"></div>';
	el.querySelector(".modsheet-x").addEventListener("click", close);
	el.querySelector(".modsheet-go").addEventListener("click", () => {
		// the matrix with this source, or the first source routed here, picked
		const v = sheet.view;
		const r = v.kind === "source" ? v.r : routedTo(v.c)[0] ?? 0;
		const anchor = sheet.anchor;
		close();
		showInMatrix(r, anchor, v.kind === "source" ? undefined : v.c);
	});
	document.body.appendChild(el);
	Object.assign(sheet, {
		el,
		head: el.querySelector(".modsheet-t"),
		pre: el.querySelector(".modsheet-pre"),
		body: el.querySelector(".modsheet-body"),
		note: el.querySelector(".modsheet-note"),
	});
}

/** one row: a name and a depth fader on path (or "No route") */
function row(name, path, attrs) {
	const el = document.createElement("div");
	el.className = "modsheet-row";
	Object.assign(el.dataset, attrs);
	el.innerHTML = `<span class="modsheet-src"></span>`;
	el.firstChild.textContent = name;
	if (path) {
		const f = document.createElement("div");
		f.className = "tf horiz";
		f.dataset.osc = path;
		f.dataset.bipolar = "";
		el.appendChild(f);
		makeFader(f);
		f.setAttribute("aria-label", `${name} depth`);
	} else {
		el.classList.add("none");
		el.insertAdjacentHTML("beforeend", '<span class="modsheet-none">No route</span>');
	}
	return el;
}

/** a view's rows, built on its first opening and kept (faders subscribe for good) */
function rows(key, make) {
	if (!sheet.views.has(key)) sheet.views.set(key, make());
	return sheet.views.get(key);
}

const targetRows = (c) =>
	rows(`t${c}`, () => {
		const box = document.createElement("div");
		box.className = "modsheet-rows";
		MATRIX.sources.forEach((name, r) => box.appendChild(row(name, PATHS[r][c], { r: String(r) })));
		return box;
	});

/** a source's rows: every column it reaches, in matrix order; names and
 * dead columns follow the engines at each opening */
const sourceRows = (r) =>
	rows(`s${r}`, () => {
		const box = document.createElement("div");
		box.className = "modsheet-rows";
		ORDER.forEach((c) => PATHS[r][c] && box.appendChild(row("", PATHS[r][c], { c: String(c) })));
		return box;
	});

function fillNote() {
	const v = sheet.view;
	let silent;
	if (v.kind === "source") silent = v.r < 2 && muted[v.r] ? [v.r] : [];
	// only an LFO with a depth here: Depth 0 is LFO 2's default
	else silent = [0, 1].filter((r) => muted[r] && routedTo(v.c).includes(r));
	const names = silent.map((r) => MATRIX.sources[r]);
	sheet.note.textContent = !names.length ? ""
		: v.kind === "source" ? `${names[0]} Depth is 0 (MOD page): these depths do nothing.`
		: `${names.join(" and ")} at Depth 0 (MOD page): ${names.length > 1 ? "their depths here do" : "its depth here does"} nothing.`;
	sheet.el.classList.toggle("mute-0", muted[0]);
	sheet.el.classList.toggle("mute-1", muted[1]);
	sheet.el.classList.toggle("mute-all", v.kind === "source" && silent.length > 0);
}

/** additive: the oscillator's two columns (matrix order) and the shown one's pick */
function fillAdditive(c) {
	const osc = ADD_MTX_COLUMNS[c][1];
	const cols = ORDER.filter((k) => ADD_MTX_COLUMNS[k]?.[1] === osc);
	const dest = (k) => Math.round((socket.value(ADD_MTX_COLUMNS[k][0]) ?? ADD_MTX_COLUMNS[k][2] / (ADD_DESTS.length - 1)) * (ADD_DESTS.length - 1));
	const tabs = cols
		.map((k) => `<button type="button" data-c="${k}" class="${k === c ? "on" : ""}">${ADD_DESTS[dest(k)]} ${osc}</button>`)
		.join("");
	const picks = ADD_DESTS.map((name, i) => `<button type="button" data-i="${i}" class="${dest(c) === i ? "on" : ""}">${name}</button>`).join("");
	sheet.pre.innerHTML =
		`<div class="modsheet-seg cols2" aria-label="OSC ${osc} matrix columns">${tabs}</div>` +
		`<div class="modsheet-pick-l">This column modulates</div><div class="modsheet-seg picks">${picks}</div>`;
	sheet.pre.querySelectorAll("[data-c]").forEach((b) => b.addEventListener("click", () => openTarget(Number(b.dataset.c), sheet.anchor)));
	sheet.pre.querySelectorAll("[data-i]").forEach((b) =>
		b.addEventListener("click", () => socket.send(ADD_MTX_COLUMNS[c][0], Number(b.dataset.i) / (ADD_DESTS.length - 1))),
	);
}

/** beside the module it was opened from, on the side with more room, inside
 * the pane (desktop) or page (Pi); wide views (sources, additive) take two
 * columns of rows */
function place(anchor, wide) {
	const box = (anchor.closest(".pane") ?? document.getElementById("main")).getBoundingClientRect();
	let a = (anchor.closest(".mod, #outstrip") ?? anchor).getBoundingClientRect();
	// a module as wide as the page (the filter): beside the control itself
	if (a.width > box.width * 0.8) a = (anchor.closest(".tf") ?? anchor).getBoundingClientRect();
	const roomL = a.left - box.left - 8;
	const roomR = box.right - a.right - 8;
	// a wide view takes at least two columns' width, over the module's
	// edge if it must (the Pi's Env and Turing): a scrolling sheet is worse
	const w = Math.min(box.width - 8, wide ? Math.max(Math.min(Math.max(roomL, roomR), 720), 560) : Math.min(Math.max(box.width / 2 - 6, 340), 480));
	const left = roomL > roomR ? Math.max(box.left + 4, a.left - 4 - w) : Math.min(box.right - 4 - w, a.right + 4);
	const s = sheet.el.style;
	s.left = `${left}px`;
	s.width = `${w}px`;
	s.top = `${box.top + 4}px`;
	s.maxHeight = `${box.height - 8}px`;
}

/** rows in two columns where they fit (wide views), filled top to bottom */
function columns(box, wide) {
	box.classList.toggle("cols", wide);
	const cols = wide && sheet.el.offsetWidth >= 560 ? 2 : 1;
	const n = box.querySelectorAll(".modsheet-row:not([hidden])").length;
	box.style.gridTemplateColumns = wide ? `repeat(${cols}, minmax(0, 1fr))` : "";
	box.style.gridTemplateRows = wide ? `repeat(${Math.ceil(n / cols)}, auto)` : "";
}

function show(view, anchor, title, content, wide) {
	if (!sheet.el) build();
	sheet.view = view;
	sheet.anchor = anchor;
	sheet.head.textContent = title;
	sheet.el.setAttribute("aria-label", view.kind === "source" ? `${title} routings` : title);
	sheet.el.classList.toggle("by-src", view.kind === "source");
	sheet.el.classList.toggle("wide", !!wide);
	sheet.body.replaceChildren(content);
	// the colour of the module it was opened on; the page's for one that can be
	// off (a filter: grey while it is)
	const tint = anchor.closest("[data-off]")?.closest(".page") ?? anchor;
	sheet.el.style.setProperty("--color", getComputedStyle(tint).getPropertyValue("--color"));
	fillNote();
	sheet.el.classList.add("shown");
	place(anchor, wide);
	columns(content, wide);
}

/** target view of matrix column c */
function openTarget(c, anchor) {
	if (!sheet.el) build();
	const additive = isAdditive(c);
	if (additive) fillAdditive(c);
	else sheet.pre.replaceChildren();
	// the sources its engine doesn't read here (Excite: the LFOs and the Turing machine only)
	const box = targetRows(c);
	box.querySelectorAll(".modsheet-row").forEach((el) => (el.hidden = !cellRead(c, el.dataset.r)));
	// additive: wide, its picks above the rows
	show({ kind: "target", c }, anchor, additive ? `OSC ${ADD_MTX_COLUMNS[c][1]} Modulation` : `${colName(c)} Modulation`, box, additive);
}

/** source view of matrix row r */
export function openSource(r, anchor) {
	if (!sheet.el) build();
	sheet.pre.replaceChildren();
	const box = sourceRows(r);
	box.querySelectorAll(".modsheet-row").forEach((el) => {
		const c = Number(el.dataset.c);
		el.hidden = !cellRead(c, r); // also a column its engine doesn't read at all
		el.firstChild.textContent = colName(c);
	});
	show({ kind: "source", r }, anchor, MATRIX.sources[r], box, true);
}

function close() {
	sheet.el?.classList.remove("shown");
	sheet.view = null;
	sheet.anchor = null;
}

const isOpen = (kind, key, anchor) => sheet.view?.kind === kind && (sheet.view.c ?? sheet.view.r) === key && sheet.anchor === anchor;

/** a label (or a pad's axis name) that opens a view: open() on a tap,
 * Enter or Space; a second one closes it */
function wire(label, open, same) {
	if (!label) return;
	label.classList.add("modlink");
	label.tabIndex = 0;
	label.setAttribute("role", "button");
	label.title = "Its modulation: a depth per source";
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

/** additive: the column of oscillator osc that modulates spectrum control
 * i, else its first one */
function addColumn(osc, i) {
	const cols = ORDER.filter((k) => ADD_MTX_COLUMNS[k]?.[1] === osc);
	const dest = (k) => Math.round((socket.value(ADD_MTX_COLUMNS[k][0]) ?? ADD_MTX_COLUMNS[k][2] / (ADD_DESTS.length - 1)) * (ADD_DESTS.length - 1));
	return cols.find((k) => dest(k) === i) ?? cols[0];
}

/** fader(el): makes el a touch fader (fader.js TouchFader) */
export function initModSheet(fader) {
	makeFader = fader;
	// target view: matrix targets…
	document.querySelectorAll(".tf[data-mtx]").forEach((tf) => {
		const l = tf.querySelector("label");
		const c = Number(tf.dataset.mtx);
		wire(l, () => openTarget(c, l), () => isOpen("target", c, l));
	});
	// …the additive spectrum (faders, the pad's Formant / Focus) and its Mod button
	for (const osc of [1, 2]) {
		const paths = DEST_PATHS(osc);
		document.querySelectorAll('.mod[data-engine="add"] .tf[data-osc]').forEach((tf) => {
			const i = paths.indexOf(tf.dataset.osc);
			if (i < 0) return;
			const l = tf.querySelector("label");
			wire(l, () => openTarget(addColumn(osc, i), l), () => sheet.view?.kind === "target" && sheet.anchor === l);
		});
		const pad = document.querySelector(`.mod[data-engine="add"] .xypad[data-spectrum="${osc}"]`);
		pad?.querySelectorAll(".xy-values > span").forEach((l, k) => {
			const i = k === 0 ? 2 : 3; // x Formant, y Focus
			wire(l, () => openTarget(addColumn(osc, i), l), () => sheet.view?.kind === "target" && sheet.anchor === l);
		});
	}
	document.querySelectorAll("[data-mod-osc]").forEach((b) => {
		const osc = Number(b.dataset.modOsc);
		b.addEventListener("pointerdown", (e) => e.stopPropagation());
		b.addEventListener("click", () =>
			sheet.view?.kind === "target" && sheet.anchor === b ? close() : openTarget(addColumn(osc, -1), b),
		);
	});
	// source view: a tap on an LFO / Env tab's count badge (the tab shows
	// too), a second tap on the shown tab (capture: its state before the
	// tab's own handler shows it), the Turing title
	const sourceIndex = (el) => MATRIX.sources.indexOf(el.dataset.modSrc);
	document.querySelectorAll(".seg.itabs").forEach((seg) =>
		seg.addEventListener(
			"click",
			(e) => {
				const b = e.target.closest("button[data-mod-src]");
				if (!b) return;
				if (b.classList.contains("on") || e.target.closest(".mc")) {
					isOpen("source", sourceIndex(b), b) ? close() : openSource(sourceIndex(b), b);
				}
				else close();
			},
			true,
		),
	);
	document.querySelectorAll(".seg.itabs button[data-mod-src]").forEach((b) => {
		b.title = `Tap the count, or the shown tab again: ${b.dataset.modSrc}'s routings`;
		b.addEventListener("pointerdown", (e) => e.stopPropagation());
	});
	document.querySelectorAll(".t.modsrc").forEach((b) => {
		b.title = `${b.dataset.modSrc}'s routings`;
		b.addEventListener("pointerdown", (e) => e.stopPropagation());
		b.addEventListener("click", () => (isOpen("source", sourceIndex(b), b) ? close() : openSource(sourceIndex(b), b)));
	});
	[0, 1].forEach((r) =>
		// also on every depth change of that LFO's routings
		watchSource(r, ({ muted: m }) => {
			muted[r] = m;
			if (sheet.view) fillNote();
		}),
	);
	// an additive pick changed: the shown column's name and pick
	for (const [path] of Object.values(ADD_MTX_COLUMNS)) {
		socket.onParam(path, () => {
			const v = sheet.view;
			if (v?.kind === "target" && isAdditive(v.c)) fillAdditive(v.c);
		});
	}
	for (const path of Object.values(ENGINE_PATHS)) socket.onParam(path, close); // names and columns change with it
	document.addEventListener("pointerdown", (e) => sheet.view && !sheet.el.contains(e.target) && close());
	document.addEventListener("keydown", (e) => e.key === "Escape" && close());
	window.addEventListener("resize", close);
}
