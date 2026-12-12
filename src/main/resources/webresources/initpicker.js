// The Init picker (patches/BANKING.md, step 3): an engine and a style. Plain
// loads the engine's Init (stored F1 slots 112–116); a style lays the style
// template's style part (slots 120–127: envelopes, filters, LFOs, FX, …) over it, on the
// server (PresetHandler.initPatch). A pick loads at once and the picker
// stays open, so starting points can be tried one after another.

import { socket } from "./socket.js";
import * as modal from "./modal.js";
import { OSC_ENGINES, modeKeyOf } from "./layout.js";

const STYLE_SLOT = 120;
const STYLE_COUNT = 8;
const PLAIN = -1;

export class InitPicker {
	/** isEdited(): whether the current sound has unsaved edits */
	constructor(isEdited) {
		this.win = document.getElementById("initwindow");
		this.isEdited = isEdited;
		this.engine = 0;
		this.style = null; // the style slot picked while open, PLAIN, or null
		this.styles = []; // [{ slot, name }] of the style templates there are
		if (!this.win) return;
		this.engineRow = this.win.querySelector(".init-engines");
		this.styleRow = this.win.querySelector(".init-styles");
		OSC_ENGINES.forEach((e, i) => {
			const b = document.createElement("button");
			b.type = "button";
			b.className = "init-engine";
			b.dataset.engine = e.key;
			b.setAttribute("role", "radio");
			b.textContent = e.name;
			b.addEventListener("click", () => this._pickEngine(i));
			this.engineRow.appendChild(b);
		});
		this._renderStyles();
	}

	/** Patch list items: the style templates are the F1 patches in 120–127. */
	setPatches(items) {
		const seen = new Set();
		this.styles = items
			.filter((p) => p.source === "factory" && p.midibank === 0 && p.slot >= STYLE_SLOT && p.slot < STYLE_SLOT + STYLE_COUNT)
			.filter((p) => !seen.has(p.slot) && seen.add(p.slot))
			.sort((a, b) => a.slot - b.slot)
			.map((p) => ({ slot: p.slot, name: p.name }));
		if (this.win) this._renderStyles();
	}

	open() {
		if (!this.win) return;
		const mode = socket.value("/osc/mode");
		const key = mode == null ? OSC_ENGINES[0].key : modeKeyOf(parseFloat(mode));
		this.engine = Math.max(0, OSC_ENGINES.findIndex((e) => e.key === key));
		this.style = null;
		this._mark();
		modal.closeAll();
		modal.open(this.win);
	}

	async _pickEngine(i) {
		const was = this.engine;
		this.engine = i;
		this._mark();
		// with a pick shown, another engine loads that pick on it
		if (this.style !== null && !(await this._load(this.style))) {
			this.engine = was;
			this._mark();
		}
	}

	async _pickStyle(slot) {
		if (await this._load(slot)) {
			this.style = slot;
			this._mark();
		}
	}

	async _load(slot) {
		// the first pick over an edited sound asks; the picks after it replace
		// only what the picker loaded
		if (this.isEdited() && !(await modal.ask("Replace the edited sound with an Init?", "Replace"))) {
			return false;
		}
		socket.send("/command/initpatch", `${this.engine} ${slot}`);
		return true;
	}

	_renderStyles() {
		this.styleRow.textContent = "";
		const add = (slot, name, title) => {
			const b = document.createElement("button");
			b.type = "button";
			b.className = "init-style";
			b.dataset.slot = slot;
			b.setAttribute("role", "radio");
			b.textContent = name;
			b.title = title;
			b.addEventListener("click", () => this._pickStyle(slot));
			this.styleRow.appendChild(b);
		};
		add(PLAIN, "Plain", "The engine's Init alone");
		for (const s of this.styles) add(s.slot, s.name, `The ${s.name} template's envelopes, filters, modulation and effects on this engine`);
		this._mark();
	}

	_mark() {
		this.engineRow?.querySelectorAll(".init-engine").forEach((b, i) => {
			b.classList.toggle("on", i === this.engine);
			b.setAttribute("aria-checked", i === this.engine);
		});
		this.styleRow?.querySelectorAll(".init-style").forEach((b) => {
			const on = this.style !== null && Number(b.dataset.slot) === this.style;
			b.classList.toggle("on", on);
			b.setAttribute("aria-checked", on);
		});
	}
}
