// Settings' Backup tab: your patches and samples saved to a file on this
// computer (/backup/save, a zip) and loaded from one (/backup/load; a plain
// user-patches.json too). Loading only adds, so it needs no question first.
// The Pi's own screen has no files: it names the address to open elsewhere.

import { isKiosk } from "./kiosk.js";

const patches = (n) => (n === 1 ? "1 patch" : `${n} patches`);
const samples = (n) => (n === 1 ? "1 sample" : `${n} samples`);

export class Backup {
	constructor(modalEl) {
		this.modalEl = modalEl;
		this.info = null;
		this.message = "";
		this.busy = false;
		// outside the form, whose changes are settings
		this.input = document.createElement("input");
		this.input.type = "file";
		this.input.accept = ".zip,.json,application/zip,application/json";
		this.input.addEventListener("change", () => this.input.files[0] && this._load(this.input.files[0]));
	}

	/** Asked for each time the dialog opens; the last result goes. */
	async refresh() {
		if (!this.busy) this.message = "";
		try {
			this.info = await (await fetch("/backup/info", { cache: "no-store" })).json();
		} catch {
			this.info = null;
		}
		this.fill();
	}

	/** Draws the tab (again: every /settings answer makes the form anew). */
	fill() {
		const tab = this.modalEl.querySelector('.set-tab[data-tab="backup"]');
		if (!tab) return;
		const i = this.info;
		const have = i ? `${patches(i.patches)} and ${samples(i.samples)} of your own` : "";
		if (isKiosk) {
			tab.innerHTML = `<div class="setting-row"><span class="set-name">Save or Load Your Patches<small></small></span></div>`;
			tab.querySelector("small").textContent = `${have ? `You have ${have}. ` : ""}`
				+ `To save them to a file or load one, open ${i?.address ? `http://${i.address}` : "this synth's page"} in a computer's browser and go to Settings, Backup.`;
			return;
		}
		tab.innerHTML = `
			<div class="setting-row">
				<span class="set-name">Save to a File<small class="backup-have"></small></span>
				<span class="system-buttons"><button type="button" class="backup-save">Save</button></span>
			</div>
			<div class="setting-row">
				<span class="set-name">Load from a File<small>Adds to what you have, replaces nothing</small></span>
				<span class="system-buttons"><button type="button" class="backup-load">Load…</button></span>
			</div>
			<p class="backup-message" role="status"></p>`;
		const nothing = i && !i.patches && !i.samples;
		tab.querySelector(".backup-have").textContent = nothing ? "You have no patches or samples of your own yet" : have;
		tab.querySelector(".backup-message").textContent = this.message;
		const save = tab.querySelector(".backup-save"), load = tab.querySelector(".backup-load");
		save.disabled = this.busy || !!nothing;
		load.disabled = this.busy;
		save.addEventListener("click", () => {
			const a = document.createElement("a");
			a.href = "/backup/save";
			a.download = "";
			a.click();
		});
		load.addEventListener("click", () => {
			this.input.value = "";
			this.input.click();
		});
	}

	async _load(file) {
		this.busy = true;
		this.message = `Loading “${file.name}” …`;
		this.fill();
		let text;
		try {
			const r = await (await fetch("/backup/load", { method: "POST", body: file })).json();
			text = r.ok ? resultText(r) : `Nothing was loaded: ${r.reason}.`;
		} catch {
			text = "The synth didn't answer. Look at your patches to see whether the file was loaded.";
		}
		this.busy = false;
		await this.refresh();
		this.message = text;
		this.fill();
	}
}

function resultText(r) {
	const out = [];
	const added = [r.added && patches(r.added), r.samples && samples(r.samples)].filter(Boolean);
	out.push(added.length ? `Added ${added.join(" and ")}.` : "Nothing new in this file.");
	if (r.skipped) out.push(`${patches(r.skipped)} ${r.skipped === 1 ? "was" : "were"} here already.`);
	if (r.moved) out.push(`${patches(r.moved)} went to another slot, since ${r.moved === 1 ? "its own was" : "their own were"} taken.`);
	if (r.renamed.length) out.push(`You have other samples of the same name, so these are now called ${r.renamed.map((n) => `“${n}”`).join(", ")}.`);
	if (r.unreadable) out.push(`${patches(r.unreadable)} couldn't be read.`);
	if (r.badSamples.length) out.push(`Not playable, so left out: ${r.badSamples.map((n) => `“${n}”`).join(", ")}.`);
	return out.join(" ");
}
