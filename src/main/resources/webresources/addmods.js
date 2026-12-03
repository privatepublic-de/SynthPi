// Additive mode: what the matrix modulates in each oscillator's spectrum.
//
// Each oscillator has two matrix columns in the "Spectrum" group (the Wave n
// and PW n columns of the other engines). A "Mod" button in the OSC header
// opens a panel to pick each column's target (Bright … Comb) and shows which
// sources the column carries. The spectrum faders that are targets get a
// marker next to their label: a ring when assigned, a filled dot when a
// matrix source actually drives the column.

import { socket } from "./socket.js";
import { PATHS } from "./matrix.js";
import { MATRIX, ADD_DESTS, ADD_MTX_COLUMNS } from "./layout.js";
import { open, closeAll } from "./modal.js";

const DEST_PATHS = (n) => [`/osc/${n}/wave`, `/osc/${n}/pw`, `/osc/${n}/add/formant`, `/osc/${n}/add/focus`, `/osc/${n}/add/stretch`, `/osc/${n}/add/comb`];
const NEUTRAL = 0.004; // matrix depths are bipolar around 0.5

/** per matrix column, in the matrix's own column order: its target index
 * and the sources with a depth */
const matrixOrder = MATRIX.groups.flatMap(([, targets]) => targets.map(([c]) => c));
const columns = Object.entries(ADD_MTX_COLUMNS)
	.map(([col, [path, osc, def]]) => ({ col: Number(col), path, osc, dest: def, depth: new Map() }))
	.sort((a, b) => matrixOrder.indexOf(a.col) - matrixOrder.indexOf(b.col));

let panel = null;
let panelOsc = 0;

const routed = (c) => MATRIX.sources.filter((_s, r) => (c.depth.get(r) ?? 0) > NEUTRAL);

/** markers on every spectrum fader / knob of both oscillators */
function mark() {
	for (const osc of [1, 2]) {
		const paths = DEST_PATHS(osc);
		const mine = columns.filter((c) => c.osc === osc);
		paths.forEach((p, i) => {
			const cols = mine.filter((c) => c.dest === i);
			const active = cols.some((c) => routed(c).length > 0);
			document.querySelectorAll(`.page[data-page="add"] [data-osc="${p}"]`).forEach((el) => {
				el.classList.toggle("modtarget", cols.length > 0);
				el.classList.toggle("modactive", active);
				el.title = cols.length ? (active ? `Modulated by ${cols.map((c) => routed(c).join(", ")).join(", ")}` : "Matrix target, nothing routed yet") : "";
			});
		});
	}
	if (panel?.classList.contains("shown")) fill();
}

function fill() {
	const body = panel.querySelector(".addmods-body");
	body.innerHTML = "";
	columns
		.filter((c) => c.osc === panelOsc)
		.forEach((c) => {
			const row = document.createElement("div");
			row.className = "addmods-row";
			const from = routed(c);
			row.innerHTML =
				// named as the matrix names this column: its target and oscillator
				`<div class="addmods-name">Matrix column “${ADD_DESTS[c.dest]} ${c.osc}”</div>` +
				`<div class="addmods-from">${from.length ? `Driven by ${from.join(", ")}` : "No source routed yet. Set a depth in the matrix, Spectrum group."}</div>`;
			const seg = document.createElement("div");
			seg.className = "addmods-seg";
			ADD_DESTS.forEach((name, i) => {
				const b = document.createElement("button");
				b.type = "button";
				b.textContent = name;
				b.classList.toggle("on", c.dest === i);
				b.addEventListener("click", () => {
					c.dest = i;
					socket.send(c.path, i / (ADD_DESTS.length - 1));
					mark();
				});
				seg.appendChild(b);
			});
			row.appendChild(seg);
			body.appendChild(row);
		});
}

function ensurePanel() {
	if (panel) return panel;
	panel = document.createElement("div");
	panel.className = "modal addmods";
	panel.innerHTML =
		'<div class="modal-header"><span class="addmods-title"></span><button class="modal-close" type="button">×</button></div>' +
		'<div class="addmods-body"></div>';
	panel.querySelector(".modal-close").addEventListener("click", closeAll);
	document.body.appendChild(panel);
	return panel;
}

function openFor(osc) {
	panelOsc = osc;
	ensurePanel().querySelector(".addmods-title").textContent = `OSC ${osc} modulation`;
	fill();
	open(panel);
}

export function initAddMods() {
	document.querySelectorAll("[data-mod-osc]").forEach((b) => {
		b.addEventListener("click", (e) => {
			e.stopPropagation();
			openFor(Number(b.dataset.modOsc));
		});
	});
	for (const c of columns) {
		socket.onParam(c.path, (v) => {
			c.dest = Math.round(v * (ADD_DESTS.length - 1));
			mark();
		});
		PATHS.forEach((row, r) => {
			const p = row[c.col];
			if (!p) return;
			socket.onParam(p, (v) => {
				c.depth.set(r, Math.abs(v - 0.5));
				mark();
			});
		});
	}
	mark();
}
