// Additive mode: what the matrix modulates in each oscillator's spectrum.
//
// Each oscillator has two matrix columns in the "Spectrum" group (the Wave n
// and PW n columns of the other engines), each pointed at one of its
// spectrum controls (Bright … Comb). The routing sheet (modsheet.js: the
// "Mod" button in the OSC header, a tap on a spectrum label) picks the
// targets and sets the depths. The spectrum faders that are targets get the
// wave after their label: dim when assigned, full when a matrix source
// actually drives the column.

import { socket } from "./socket.js";
import { PATHS } from "./matrix.js";
import { MATRIX, ADD_DESTS, ADD_MTX_COLUMNS } from "./layout.js";

export const DEST_PATHS = (n) => [`/osc/${n}/wave`, `/osc/${n}/pw`, `/osc/${n}/add/formant`, `/osc/${n}/add/focus`, `/osc/${n}/add/stretch`, `/osc/${n}/add/comb`];
const NEUTRAL = 0.004; // matrix depths are bipolar around 0.5

/** per matrix column, in the matrix's own column order: its target index
 * and the sources with a depth */
const matrixOrder = MATRIX.groups.flatMap(([, targets]) => targets.map(([c]) => c));
const columns = Object.entries(ADD_MTX_COLUMNS)
	.map(([col, [path, osc, def]]) => ({ col: Number(col), path, osc, dest: def, depth: new Map() }))
	.sort((a, b) => matrixOrder.indexOf(a.col) - matrixOrder.indexOf(b.col));

const routed = (c) => MATRIX.sources.filter((_s, r) => (c.depth.get(r) ?? 0) > NEUTRAL);

/** the spectrum controls of a path (the ADD page is built once) and the
 * title last drawn on them */
const marked = new Map();

/** markers on every spectrum fader / knob of both oscillators; touches
 * only the controls whose state changed */
function mark() {
	for (const osc of [1, 2]) {
		const paths = DEST_PATHS(osc);
		const mine = columns.filter((c) => c.osc === osc);
		paths.forEach((p, i) => {
			const cols = mine.filter((c) => c.dest === i);
			const active = cols.some((c) => routed(c).length > 0);
			const title = cols.length ? (active ? `Modulated by ${cols.map((c) => routed(c).join(", ")).join(", ")}` : "Matrix target, nothing routed yet") : "";
			let m = marked.get(p);
			if (!m) {
				m = { els: [...document.querySelectorAll(`.page[data-page="add"] [data-osc="${p}"]`)], key: null };
				m.els.forEach((el) => el.classList.add("modable")); // any spectrum control can be picked
				marked.set(p, m);
			}
			const key = `${cols.length > 0}:${active}:${title}`;
			if (key === m.key) return;
			m.key = key;
			m.els.forEach((el) => {
				el.classList.toggle("modtarget", cols.length > 0);
				el.classList.toggle("modactive", active);
				el.title = title;
			});
		});
	}
}

export function initAddMods() {
	const remark = socket.batched(mark); // once per update, not per depth
	for (const c of columns) {
		socket.onParam(c.path, (v) => {
			c.dest = Math.round(v * (ADD_DESTS.length - 1));
			remark();
		});
		PATHS.forEach((row, r) => {
			const p = row[c.col];
			if (!p) return;
			socket.onParam(p, (v) => {
				c.depth.set(r, Math.abs(v - 0.5));
				remark();
			});
		});
	}
	mark();
}
