// Patch load / save / init / randomize.
//
// Wires the four buttons in the status bar to commands, then handles the
// /patchlist and /saveinfo JSON responses by populating the matching modal
// dialog. Modals are simple display:none/block + dimmer overlay; no fade
// animations — keeps the JS small and the visual transition adequate.

import { socket } from "./socket.js";
import * as modal from "./modal.js";
import { isKiosk } from "./kiosk.js";

class Patches {
	constructor() {
		this.loadWindow = document.getElementById("patchlistwindow");
		this.saveWindow = document.getElementById("savepatchwindow");
		this.patchNameDisplay = document.getElementById("patch-name");
		// Confirm-once-per-session guard for randomize, mirroring the old UI:
		// the first click prompts; subsequent clicks fire without confirmation.
		this.warnRandomize = true;
		// Last server payloads (raw JSON strings). Dialogs open instantly from
		// these and only re-render when the server's answer differs, so a tap
		// shows the dialog in the next frame instead of after a server round
		// trip plus a full rebuild (~0.3-0.5 s on the Pi 3B).
		this.listJSON = null;
		this.saveJSON = null;
		// Previous / next stepping (fader.html): patches in list order (user,
		// then factory) and the one loaded from here. The server only reports
		// the loaded patch's name, so `currentId` is kept while the names the
		// server reports are the ones we asked for; any other name (MIDI program
		// change, init, randomize, another browser) drops it and the position
		// is found by name instead.
		this.order = [];
		this.currentId = null;
		this.pendingNames = []; // names of loads sent, not yet reported back

		this._wireToolbar();
		this._wireServerListeners();
		// prefetch so even the first open is instant
		setTimeout(() => socket.send("/command/listpatches", 1), 2000);
	}

	/** Open the patch list now (cached or "Loading…"), refresh in background. */
	openPatchList() {
		if (this.listJSON === null) {
			this.loadWindow.querySelector(".listcontent").innerHTML = '<div class="loading">Loading patches …</div>';
		}
		modal.open(this.loadWindow);
		this._scrollToCurrent();
		socket.send("/command/listpatches", 1);
	}

	/** Open the save dialog now (cached or "Loading…"), refresh in background. */
	openSave() {
		this._nameTouched = false;
		if (this.saveJSON === null) {
			this.saveWindow.querySelector(".existing-patches").innerHTML = '<div class="loading">Loading …</div>';
		} else {
			this._renderSaveInfo(JSON.parse(this.saveJSON));
		}
		modal.open(this.saveWindow);
		socket.send("/command/getsaveinfo", 1);
	}

	_wireToolbar() {
		const onClick = (id, fn) => {
			const el = document.getElementById(id);
			if (el) el.addEventListener("click", fn);
		};
		onClick("btn-load", () => this.openPatchList());
		onClick("patch-btn", () => this.openPatchList()); // fader.html
		onClick("btn-save", () => this.openSave());
		// fader.html: Init sits in the patch list's fixed header
		onClick("patch-init", () => {
			socket.send("/command/initpatch", 1);
			this.closeAll();
		});
		onClick("patch-prev", () => this.step(-1));
		onClick("patch-next", () => this.step(1));
		onClick("btn-init", async () => {
			if (await modal.ask("Start a new patch from scratch?", "Initialize")) {
				socket.send("/command/initpatch", 1);
			}
		});
		onClick("btn-random", async () => {
			if (this.warnRandomize) {
				if (!(await modal.ask("Randomize all parameters of the current patch?", "Randomize"))) return;
				this.warnRandomize = false;
			}
			socket.send("/command/randomize", 1);
		});
	}

	_wireServerListeners() {
		// Prefix strings here must NOT include the trailing "=" — socket.js
		// splits on "=" first, so subscribers see the path without it.
		socket.onCommand("/patchlist", (path, value) => {
			if (value === this.listJSON) return; // unchanged: keep the DOM
			try {
				const data = JSON.parse(value);
				this.order = [...(data.user || []), ...(data.factory || [])];
				this._renderPatchList(data);
				this.listJSON = value;
			} catch (e) {
				console.error("malformed /patchlist payload", e);
			}
		});
		socket.onCommand("/saveinfo", (path, value) => {
			if (value === this.saveJSON) return;
			try {
				this._renderSaveInfo(JSON.parse(value));
				this.saveJSON = value;
			} catch (e) {
				console.error("malformed /saveinfo payload", e);
			}
		});
		// /patch/name carries a string, not a number — handle as command.
		socket.onCommand("/patch/name", (path, value) => {
			if (this.patchNameDisplay) this.patchNameDisplay.textContent = value;
			// quick taps: the reply to an earlier step can arrive after the next
			// step was sent, so drop pending names up to the one reported
			const k = this.pendingNames.indexOf(value);
			if (k >= 0) this.pendingNames.splice(0, k + 1);
			else {
				this.pendingNames = [];
				this.currentId = null;
			}
			this._markCurrent();
		});
		// Server emits /pagepatch=… after a load/init/randomize completes; close
		// any open modal so the new sound is immediately audible without an
		// extra dismiss.
		socket.onCommand("/pagepatch", () => this.closeAll());
	}

	closeAll() {
		modal.closeAll();
	}

	/** Load a patch by id and remember it as the current one. */
	loadPatch(item) {
		this.currentId = item.id;
		this.pendingNames.push(item.name);
		socket.send(`/command/loadpatch/${item.id}`, 1);
		this._markCurrent();
	}

	/** Index of the loaded patch in `order`, or -1 (init, random, unknown). */
	_currentIndex() {
		if (this.currentId !== null) {
			const i = this.order.findIndex((p) => p.id === this.currentId);
			if (i >= 0) return i;
		}
		const name = this.patchNameDisplay ? this.patchNameDisplay.textContent : "";
		return this.order.findIndex((p) => p.name === name);
	}

	/** Previous (-1) / next (+1) patch in list order, wrapping around. From
	 * an unlisted sound, next starts at the first patch, previous at the last. */
	step(dir) {
		const n = this.order.length;
		if (n === 0) {
			socket.send("/command/listpatches", 1); // not loaded yet: try again
			return;
		}
		const i = this._currentIndex();
		const next = i < 0 ? (dir > 0 ? 0 : n - 1) : (i + dir + n) % n;
		this.loadPatch(this.order[next]);
	}

	/** Highlight the loaded patch in the patch list. */
	_markCurrent() {
		const i = this._currentIndex();
		const id = i >= 0 ? this.order[i].id : null;
		this.loadWindow.querySelectorAll(".patch-entry[data-id]").forEach((el) => {
			el.classList.toggle("current", el.dataset.id === id);
		});
	}

	_renderPatchList(data) {
		const list = this.loadWindow.querySelector(".listcontent");
		list.textContent = "";
		this._appendHeadline(list, "Your Patches");
		this._appendPatchEntries(list, data.user, /*loadAndClose=*/true);
		this._appendHeadline(list, "Factory Presets");
		// (Init is a button in the dialog header, #patch-init)
		this._appendPatchEntries(list, data.factory, /*loadAndClose=*/true);
		this._markCurrent();
		this._scrollToCurrent(); // list arrived or changed while open
	}

	/** Centre the loaded patch in the open patch list (the list scrolls,
	 * the dialog header stays put; fader.css). */
	_scrollToCurrent() {
		if (!this.loadWindow.classList.contains("shown")) return;
		const list = this.loadWindow.querySelector(".listcontent");
		const el = list.querySelector(".patch-entry.current");
		if (!el) return;
		if (list.scrollHeight > list.clientHeight) {
			const lr = list.getBoundingClientRect(), er = el.getBoundingClientRect();
			list.scrollTop += er.top - lr.top - (list.clientHeight - er.height) / 2;
		} else {
			el.scrollIntoView({ block: "center" });
		}
	}

	_renderSaveInfo(info) {
		const catSel = document.getElementById("savecategory");
		catSel.textContent = "";
		for (const cat of info.categories || []) {
			const opt = document.createElement("option");
			opt.value = cat;
			opt.textContent = cat;
			if (cat === info.selectedcategory) opt.selected = true;
			catSel.appendChild(opt);
		}
		// Pre-fill name input from current patch name display.
		const nameInput = document.getElementById("savename");
		// A late /saveinfo reply must not overwrite a name being typed.
		if (!this._nameTouched) {
			nameInput.value = this.patchNameDisplay ? this.patchNameDisplay.textContent : "";
		}
		nameInput.oninput = () => (this._nameTouched = true);

		// Populate "overwrite existing" list. Each entry has an overwrite link
		// (click to save into that slot) + a separate delete button.
		const existing = this.saveWindow.querySelector(".existing-patches");
		existing.textContent = "";
		for (const v of info.existingPatches || []) {
			const wrap = document.createElement("div");
			wrap.className = "patch-row";
			wrap.style.setProperty("--cat", categoryColor(v.category));
			const overwrite = document.createElement("a");
			overwrite.href = "#";
			overwrite.className = "patch-entry overwrite";
			overwrite.innerHTML = `<span class="category">${escapeHtml(v.category)}</span>${escapeHtml(v.name)}`;
			overwrite.addEventListener("click", (ev) => {
				ev.preventDefault();
				this._submitSave(v.id, v.name);
			});
			const del = document.createElement("a");
			del.href = "#";
			del.className = "patch-delete";
			del.textContent = "✕";
			del.title = `Delete patch ${v.name}`;
			del.addEventListener("click", async (ev) => {
				ev.preventDefault();
				ev.stopPropagation();
				if (await modal.ask(`Delete patch "${v.name}"?`, "Delete")) {
					socket.send("/command/savepatch", JSON.stringify({action: "delete", overwrite: v.id}));
					this.closeAll();
				}
			});
			wrap.appendChild(overwrite);
			wrap.appendChild(del);
			existing.appendChild(wrap);
		}

		// "Save as New" button. Re-bind on every render since the closure
		// captures fresh state (and to avoid handler accumulation).
		const saveBtn = document.getElementById("savebutton");
		saveBtn.onclick = (ev) => {
			ev.preventDefault();
			this._submitSave(undefined, undefined);
		};

		// Kiosk: no automatic focus, or the on-screen keyboard would cover the
		// "overwrite existing" list; tapping the name field opens it.
		if (!isKiosk && !this._nameTouched) {
			nameInput.focus();
			nameInput.select();
		}
	}

	_appendHeadline(parent, text) {
		const h = document.createElement("div");
		h.className = "headline";
		h.textContent = text;
		parent.appendChild(h);
	}

	_appendPatchEntries(parent, patches, loadAndClose) {
		if (!patches || patches.length === 0) {
			const empty = document.createElement("div");
			empty.className = "empty";
			empty.innerHTML = "<em>(empty)</em>";
			parent.appendChild(empty);
			return;
		}
		// Sorted by category (PresetHandler): each category gets a header in
		// its colour, the rows a stripe of it, so the header names it once.
		let lastCat = null;
		for (const item of patches) {
			const color = categoryColor(item.category);
			if (item.category !== lastCat) {
				const head = document.createElement("div");
				head.className = "cat-head";
				head.style.setProperty("--cat", color);
				head.textContent = item.category;
				parent.appendChild(head);
			}
			const wrap = document.createElement("div");
			wrap.className = "patch-row";
			wrap.style.setProperty("--cat", color);
			const link = document.createElement("a");
			link.href = "#";
			link.className = "patch-entry";
			link.dataset.id = item.id;
			link.textContent = item.name;
			link.addEventListener("click", (ev) => {
				ev.preventDefault();
				this.loadPatch(item);
				if (loadAndClose) this.closeAll();
			});
			wrap.appendChild(link);
			parent.appendChild(wrap);
			lastCat = item.category;
		}
	}

	async _submitSave(overwriteId, overwriteName) {
		const name = document.getElementById("savename").value.trim();
		if (!name) return;
		const category = document.getElementById("savecategory").value;
		const message = overwriteId
			? `Overwrite "${overwriteName}" with\n"${name}" (${category})?`
			: `Save new patch\n"${name}" (${category})?`;
		if (!(await modal.ask(message, overwriteId ? "Overwrite" : "Save"))) return;
		socket.send("/command/savepatch", JSON.stringify({
			action: "save",
			name: name,
			category: category,
			overwrite: overwriteId,
		}));
		this.closeAll();
	}
}

// Factory categories get fixed colours; user-made ones a hue from their name,
// so a category always has the same colour. Muted against the dark rows;
// none is the teal of the loaded patch's fill (--tint-4).
const CATEGORY_COLORS = {
	PAD: "#6a9fd4",
	KEYS: "#e9c46a",
	PLUCKED: "#f4a261",
	POLY: "#b491ff",
	LEAD: "#e76f51",
	BASS: "#8fbf5a",
	VOX: "#e68fb4",
	EFFECTS: "#c7a98a",
};
function categoryColor(cat) {
	const key = String(cat || "").toUpperCase();
	if (CATEGORY_COLORS[key]) return CATEGORY_COLORS[key];
	let h = 0;
	for (const ch of key) h = (h * 31 + ch.charCodeAt(0)) >>> 0;
	return `hsl(${h % 360} 55% 66%)`;
}

// Tiny HTML-escape; patch names are user-supplied so we can't trust them in
// innerHTML. Avoids pulling in a templating dependency for a single escape.
function escapeHtml(s) {
	return String(s)
		.replace(/&/g, "&amp;")
		.replace(/</g, "&lt;")
		.replace(/>/g, "&gt;")
		.replace(/"/g, "&quot;");
}

export function initPatches() {
	return new Patches();
}
