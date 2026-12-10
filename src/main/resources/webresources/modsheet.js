// The routing sheet: every matrix source's depth for one target, set where
// the target's control is.
//
// A tap (click, Enter) on the label of a control the matrix modulates opens
// it (layout.js `mod` → data-mtx; a pad's x axis name, data-xmod; the Out
// Volume): one row per source, a bipolar fader for its depth (the same
// parameter as its MTX fader), or "No route" where the matrix has none. An
// LFO at Depth 0 is drawn dimmed, as on the MTX page. The sheet covers the
// half of the pane (desktop) or page (Pi) the control isn't in; static, no
// transitions (Pi repaints cost audio). Additive's spectrum faders keep
// their Mod panel (addmods.js).

import { PATHS } from "./matrix.js";
import { MATRIX } from "./layout.js";
import { watchSource, showInMatrix, routedTo } from "./modsources.js";

const sheet = { el: null, group: null, title: null, note: null, rows: new Map(), col: null, anchor: null };
const muted = [false, false]; // LFO 1, LFO 2 at Depth 0
let makeFader = null;

/** [group, column name] as the MTX page names them in this mode; the group
 * only where the name needs it (Pitch: "All", "OSC 2") */
function names(c) {
	const g = MATRIX.groups.find(([, targets]) => targets.some(([col]) => col === c));
	const name = document.querySelector(`.page[data-page="mtx"] .tf[data-mtx-col="${c}"] label`)?.textContent ?? "";
	return [g?.[0] === "Pitch" ? "Pitch" : "", name];
}

function build() {
	const el = document.createElement("div");
	el.className = "modsheet";
	el.setAttribute("role", "dialog");
	el.innerHTML =
		'<div class="modsheet-head"><span class="modsheet-name"><span class="modsheet-g"></span> <span class="modsheet-t"></span></span>' +
		'<button type="button" class="modsheet-go">Open Matrix</button>' +
		'<button type="button" class="modsheet-x" aria-label="Close">×</button></div>' +
		'<div class="modsheet-body"></div><div class="modsheet-note"></div>';
	el.querySelector(".modsheet-x").addEventListener("click", close);
	el.querySelector(".modsheet-go").addEventListener("click", () => {
		// the matrix with the first source routed here picked (LFO 1 if none)
		const [anchor, r] = [sheet.anchor, routedTo(sheet.col)[0] ?? 0];
		close();
		showInMatrix(r, anchor);
	});
	document.body.appendChild(el);
	sheet.el = el;
	sheet.group = el.querySelector(".modsheet-g");
	sheet.title = el.querySelector(".modsheet-t");
	sheet.body = el.querySelector(".modsheet-body");
	sheet.note = el.querySelector(".modsheet-note");
}

/** the rows of column c, built on its first opening and kept (faders subscribe for good) */
function rows(c) {
	if (sheet.rows.has(c)) return sheet.rows.get(c);
	const box = document.createElement("div");
	box.className = "modsheet-rows";
	MATRIX.sources.forEach((name, r) => {
		const path = PATHS[r][c];
		const row = document.createElement("div");
		row.className = "modsheet-row";
		row.dataset.r = String(r);
		row.innerHTML = `<span class="modsheet-src">${name}</span>`;
		if (path) {
			const f = document.createElement("div");
			f.className = "tf horiz";
			f.dataset.osc = path;
			f.dataset.bipolar = "";
			row.appendChild(f);
			makeFader(f);
			f.setAttribute("aria-label", `${name} depth`);
		} else {
			row.classList.add("none");
			row.insertAdjacentHTML("beforeend", '<span class="modsheet-none">No route</span>');
		}
		box.appendChild(row);
	});
	sheet.rows.set(c, box);
	return box;
}

function fillNote() {
	// only an LFO with a depth here: Depth 0 is LFO 2's default
	const routed = routedTo(sheet.col);
	const silent = [0, 1].filter((r) => muted[r] && routed.includes(r)).map((r) => MATRIX.sources[r]);
	sheet.note.textContent = silent.length ? `${silent.join(" and ")} at Depth 0 (MOD page): ${silent.length > 1 ? "their depths here do" : "its depth here does"} nothing.` : "";
	sheet.el.classList.toggle("mute-0", muted[0]);
	sheet.el.classList.toggle("mute-1", muted[1]);
}

/** beside the control's module, on the side with more room, inside the
 * pane (desktop) or page (Pi): on the Pi about the other half */
function place(anchor) {
	const box = (anchor.closest(".pane") ?? document.getElementById("main")).getBoundingClientRect();
	const a = (anchor.closest(".mod, #outstrip") ?? anchor).getBoundingClientRect();
	const w = Math.min(box.width - 8, Math.max(box.width / 2 - 6, 340), 480);
	const left = a.left - box.left > box.right - a.right
		? Math.max(box.left + 4, a.left - 4 - w)
		: Math.min(box.right - 4 - w, a.right + 4);
	const s = sheet.el.style;
	s.left = `${left}px`;
	s.width = `${w}px`;
	s.top = `${box.top + 4}px`;
	s.maxHeight = `${box.height - 8}px`;
}

function open(c, anchor) {
	if (!sheet.el) build();
	sheet.col = c;
	sheet.anchor = anchor;
	const [group, name] = names(c);
	sheet.group.textContent = group;
	sheet.title.textContent = name;
	sheet.el.setAttribute("aria-label", `${group} ${name} modulation`.trim());
	sheet.body.replaceChildren(rows(c));
	// the colour of the page it was opened on
	sheet.el.style.setProperty("--color", getComputedStyle(anchor).getPropertyValue("--color"));
	fillNote();
	sheet.el.classList.add("shown");
	place(anchor);
}

function close() {
	sheet.el?.classList.remove("shown");
	sheet.col = null;
	sheet.anchor = null;
}

/** a control's label (or a pad's axis name) that opens the sheet for column c */
function wire(label, c) {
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
	const toggle = () => (sheet.col === c && sheet.anchor === label ? close() : open(c, label));
	label.addEventListener("click", toggle);
	label.addEventListener("keydown", (e) => {
		if (e.key !== "Enter" && e.key !== " ") return;
		e.preventDefault();
		e.stopPropagation(); // not the fader's own keys
		toggle();
	});
}

/** fader(el): makes el a touch fader (fader.js TouchFader) */
export function initModSheet(fader) {
	makeFader = fader;
	document.querySelectorAll(".tf[data-mtx]").forEach((tf) => wire(tf.querySelector("label"), Number(tf.dataset.mtx)));
	document.querySelectorAll(".xypad[data-xmod]").forEach((pad) => wire(pad.querySelector(".xy-values > span"), Number(pad.dataset.xmod)));
	[0, 1].forEach((r) =>
		// also on every depth change of that LFO's routings
		watchSource(r, ({ muted: m }) => {
			muted[r] = m;
			if (sheet.col !== null) fillNote();
		}),
	);
	document.addEventListener("pointerdown", (e) => sheet.col !== null && !sheet.el.contains(e.target) && close());
	document.addEventListener("keydown", (e) => e.key === "Escape" && close());
	window.addEventListener("resize", close);
}
