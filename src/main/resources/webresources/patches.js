// Patch load / save / init / randomize.
//
// Patches carry tags (PatchTags.java): Type (1-2, the first is the primary
// type: colour and grouping), Character and Behaviour (any number), plus
// automatic ones (engine, Mono, Glide) the server derives from the values.
// The list filters by source and tags; the save dialog sets the hand-set ones.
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
		// Tag filter of the patch list (patches/PLAN.md §2a): source plus one
		// set per facet. OR inside a facet, AND across facets. Previous/next
		// steps through what the filter shows.
		this.items = []; // every listed patch, display order, with its row
		this.vocab = null;
		this.filter = loadFilter();
		// save dialog: the tags picked, kept while the dialog is open
		this.saveTags = [];
		this._tagsTouched = false;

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
		this._tagsTouched = false;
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
		// fader.html: Init and Randomize sit in the patch list's fixed header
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
				this._renderPatchList(JSON.parse(value));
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

	/** Index of the loaded patch in `list`, or -1 (init, random, unknown). */
	_currentIndex(list = this.order) {
		if (this.currentId !== null) {
			const i = list.findIndex((p) => p.id === this.currentId);
			if (i >= 0) return i;
		}
		const name = this.patchNameDisplay ? this.patchNameDisplay.textContent : "";
		return list.findIndex((p) => p.name === name);
	}

	/** Previous (-1) / next (+1) patch in the filtered list order, wrapping
	 * around. From an unlisted sound, next starts at the first patch, previous
	 * at the last. A filter that shows nothing steps through all patches. */
	step(dir) {
		const list = this.order.length > 0 ? this.order : this.items;
		const n = list.length;
		if (n === 0) {
			socket.send("/command/listpatches", 1); // not loaded yet: try again
			return;
		}
		const i = this._currentIndex(list);
		const next = i < 0 ? (dir > 0 ? 0 : n - 1) : (i + dir + n) % n;
		this.loadPatch(list[next]);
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
		this.vocab = data.tagvocabulary || this.vocab;
		const types = (this.vocab && this.vocab.type) || [];
		const list = this.loadWindow.querySelector(".listcontent");
		list.textContent = "";
		this.items = [];
		this.heads = [];
		const section = (source, title, patches) => {
			const headline = this._appendHeadline(list, title);
			headline.dataset.source = source;
			this.heads.push({ el: headline, source, group: null });
			// the server sorts by primary type, then name: a header per type
			let lastGroup = null;
			for (const p of patches || []) {
				const item = {
					...p,
					source,
					tags: p.tags || [],
					auto: p.auto || [],
				};
				item.type = types.includes(item.tags[0]) ? item.tags[0] : "";
				const group = `${source}:${item.type}`;
				if (group !== lastGroup) {
					const head = document.createElement("div");
					head.className = "cat-head";
					head.style.setProperty("--cat", typeColor(item.type));
					head.textContent = item.type || "Untagged";
					list.appendChild(head);
					this.heads.push({ el: head, source, group });
					lastGroup = group;
				}
				item.el = this._patchRow(item);
				item.group = group;
				list.appendChild(item.el);
				this.items.push(item);
			}
			const empty = document.createElement("div");
			empty.className = "empty";
			empty.innerHTML = "<em>(none)</em>";
			list.appendChild(empty);
			this.heads.push({ el: empty, source, group: "empty" });
		};
		section("user", "Your Patches", data.user);
		section("factory", "Factory Presets", data.factory);
		// (Init is a button in the dialog header, #patch-init)
		this._renderFilter();
		this._applyFilter();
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

	_patchRow(item) {
		const wrap = document.createElement("div");
		wrap.className = "patch-row";
		wrap.style.setProperty("--cat", typeColor(item.type));
		const link = document.createElement("a");
		link.href = "#";
		link.className = "patch-entry";
		link.dataset.id = item.id;
		const name = document.createElement("span");
		name.className = "pname";
		name.textContent = item.name;
		const meta = document.createElement("span");
		meta.className = "meta";
		meta.textContent = item.auto.map((t) => SHORT[t] || t).join(" ");
		link.append(name, meta);
		link.addEventListener("click", (ev) => {
			ev.preventDefault();
			this.loadPatch(item);
			this.closeAll();
		});
		wrap.appendChild(link);
		return wrap;
	}

	// ---- tag filter -------------------------------------------------------

	/** Tags of an item in one facet (the automatic ones count as a facet). */
	_facetTags(item, facet) {
		return facet === "auto" ? item.auto : item.tags;
	}

	/** Does the item pass the source and every facet except `except`? */
	_matches(item, except) {
		const f = this.filter;
		if (f.source !== "all" && item.source !== f.source) return false;
		for (const facet of FACETS) {
			if (facet === except) continue;
			const sel = f[facet];
			if (sel.length === 0) continue;
			const tags = this._facetTags(item, facet);
			if (!sel.some((t) => tags.includes(t))) return false;
		}
		return true;
	}

	/** Builds the source buttons and the chip rows (once per list). */
	_renderFilter() {
		const box = this.loadWindow.querySelector(".patch-filter");
		if (!box || !this.vocab) return;
		box.textContent = "";
		this.chips = [];
		const row = (facet, label) => {
			const r = document.createElement("div");
			r.className = `tag-row tag-row-${facet}`;
			if (label) {
				const l = document.createElement("span");
				l.className = "tag-label";
				l.textContent = label;
				r.appendChild(l);
			}
			for (const tag of this.vocab[facet] || []) {
				const b = document.createElement("button");
				b.type = "button";
				b.className = "tag";
				if (facet === "type") b.style.setProperty("--cat", typeColor(tag));
				b.innerHTML = `${escapeHtml(tag)}<span class="n"></span>`;
				b.addEventListener("click", () => this._toggleFilter(facet, tag));
				r.appendChild(b);
				this.chips.push({ el: b, facet, tag });
			}
			box.appendChild(r);
			return r;
		};
		const typeRow = row("type", "");
		const more = document.createElement("button");
		more.type = "button";
		more.className = "tag tag-tool tag-more";
		more.textContent = "More";
		more.addEventListener("click", () => {
			this.filter.more = !this.filter.more;
			this._applyFilter();
		});
		const clear = document.createElement("button");
		clear.type = "button";
		clear.className = "tag tag-tool tag-clear";
		clear.title = "Clear the tag filter";
		clear.textContent = "Clear";
		clear.addEventListener("click", () => {
			for (const facet of FACETS) this.filter[facet] = [];
			this._applyFilter();
		});
		typeRow.append(more);
		// Clear sits in the header after the source buttons: a fixed spot, so
		// it never wraps the chip rows (the list would jump)
		const source = this.loadWindow.querySelector(".patch-source");
		this.loadWindow.querySelector(".tag-clear")?.remove();
		source.after(clear);
		this.moreRows = [row("character", "Sound"), row("behaviour", "Plays"), row("auto", "Engine")];
		this.moreBtn = more;
		this.clearBtn = clear;
		// source: the segmented buttons in the dialog header
		this.loadWindow.querySelectorAll(".patch-source button").forEach((b) => {
			b.onclick = () => {
				this.filter.source = b.dataset.source;
				this._applyFilter();
			};
		});
	}

	_toggleFilter(facet, tag) {
		const sel = this.filter[facet];
		const i = sel.indexOf(tag);
		if (i >= 0) sel.splice(i, 1);
		else sel.push(tag);
		this._applyFilter();
	}

	/** Shows the matching rows, updates chip counts and the step order. */
	_applyFilter() {
		const f = this.filter;
		saveFilter(f);
		const visibleGroups = new Set();
		this.order = [];
		for (const item of this.items) {
			const show = this._matches(item, null);
			item.el.hidden = !show;
			if (show) {
				visibleGroups.add(item.group);
				visibleGroups.add(item.source);
				this.order.push(item);
			}
		}
		for (const h of this.heads || []) {
			const sourceShown = f.source === "all" || f.source === h.source;
			if (h.group === null) h.el.hidden = !sourceShown;
			else if (h.group === "empty") h.el.hidden = !sourceShown || visibleGroups.has(h.source);
			else h.el.hidden = !visibleGroups.has(h.group);
		}
		// chips: count of patches the chip adds within the other facets'
		// selection; hidden if no patch of the source has the tag at all
		for (const c of this.chips || []) {
			let n = 0, any = 0;
			for (const item of this.items) {
				if (f.source !== "all" && item.source !== f.source) continue;
				if (!this._facetTags(item, c.facet).includes(c.tag)) continue;
				any++;
				if (this._matches(item, c.facet)) n++;
			}
			const on = f[c.facet].includes(c.tag);
			c.el.classList.toggle("on", on);
			c.el.classList.toggle("zero", n === 0 && !on);
			c.el.hidden = any === 0 && !on;
			c.el.querySelector(".n").textContent = n;
		}
		const moreActive = ["character", "behaviour", "auto"].some((k) => f[k].length > 0);
		// rows of the "More" part: hidden while closed or without any chip
		for (const r of this.moreRows || []) {
			r.hidden = !f.more || !r.querySelector(".tag:not([hidden])");
		}
		if (this.moreBtn) {
			this.moreBtn.classList.toggle("on", f.more);
			this.moreBtn.classList.toggle("active", moreActive && !f.more);
		}
		if (this.clearBtn) this.clearBtn.classList.toggle("zero", !FACETS.some((k) => f[k].length > 0));
		this.loadWindow.querySelectorAll(".patch-source button").forEach((b) => {
			b.classList.toggle("on", b.dataset.source === f.source);
		});
		this._markCurrent();
	}

	// ---- save dialog ------------------------------------------------------

	_renderSaveInfo(info) {
		if (info.tagvocabulary) this.vocab = info.tagvocabulary;
		if (!this._tagsTouched) this.saveTags = [...(info.selectedtags || [])];
		this._renderSaveTags(info.auto || []);

		// Pre-fill name input from current patch name display.
		const nameInput = document.getElementById("savename");
		// A late /saveinfo reply must not overwrite a name being typed.
		if (!this._nameTouched) {
			nameInput.value = this.patchNameDisplay ? this.patchNameDisplay.textContent : "";
		}
		nameInput.oninput = () => (this._nameTouched = true);

		// Populate "overwrite existing" list. Each entry has an overwrite link
		// (click to save into that slot) + a separate delete button.
		const types = (this.vocab && this.vocab.type) || [];
		const existing = this.saveWindow.querySelector(".existing-patches");
		existing.textContent = "";
		for (const v of info.existingPatches || []) {
			const type = types.includes((v.tags || [])[0]) ? v.tags[0] : "";
			const wrap = document.createElement("div");
			wrap.className = "patch-row";
			wrap.style.setProperty("--cat", typeColor(type));
			const overwrite = document.createElement("a");
			overwrite.href = "#";
			overwrite.className = "patch-entry overwrite";
			overwrite.innerHTML = `<span class="category">${escapeHtml(type)}</span>${escapeHtml(v.name)}`;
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

	/** Tag chips of the save dialog; the automatic tags are shown only. */
	_renderSaveTags(auto) {
		const box = this.saveWindow.querySelector(".save-tags");
		if (!box || !this.vocab) return;
		box.textContent = "";
		const maxTypes = this.vocab.maxtypes || 2;
		const row = (facet, label) => {
			const r = document.createElement("div");
			r.className = `tag-row tag-row-${facet}`;
			const l = document.createElement("span");
			l.className = "tag-label";
			l.textContent = label;
			r.appendChild(l);
			for (const tag of this.vocab[facet] || []) {
				const b = document.createElement("button");
				b.type = "button";
				b.className = "tag";
				if (facet === "type") b.style.setProperty("--cat", typeColor(tag));
				b.textContent = tag;
				const on = this.saveTags.includes(tag);
				b.classList.toggle("on", on);
				if (facet === "type" && on && this._saveTypes()[0] === tag) b.classList.add("primary");
				b.addEventListener("click", () => {
					this._tagsTouched = true;
					const i = this.saveTags.indexOf(tag);
					if (i >= 0) {
						this.saveTags.splice(i, 1);
					} else if (facet === "type") {
						const typesNow = this._saveTypes();
						if (typesNow.length >= maxTypes) {
							// full: the new one replaces the second, the primary stays
							this.saveTags.splice(this.saveTags.indexOf(typesNow[typesNow.length - 1]), 1);
						}
						this.saveTags.push(tag);
					} else {
						this.saveTags.push(tag);
					}
					this._renderSaveTags(auto);
				});
				r.appendChild(b);
			}
			box.appendChild(r);
		};
		row("type", "Type");
		row("character", "Sound");
		row("behaviour", "Plays");
		const a = document.createElement("div");
		a.className = "tag-row tag-row-auto";
		a.innerHTML = `<span class="tag-label">Engine</span>`;
		for (const tag of auto) {
			const s = document.createElement("span");
			s.className = "tag fixed";
			s.textContent = tag;
			a.appendChild(s);
		}
		const hint = document.createElement("span");
		hint.className = "tag-hint";
		hint.textContent = `automatic · first type = main type, ${maxTypes} at most`;
		a.appendChild(hint);
		box.appendChild(a);
	}

	/** The picked Type tags in pick order (the first is the primary). */
	_saveTypes() {
		const types = (this.vocab && this.vocab.type) || [];
		return this.saveTags.filter((t) => types.includes(t));
	}

	_appendHeadline(parent, text) {
		const h = document.createElement("div");
		h.className = "headline";
		h.textContent = text;
		parent.appendChild(h);
		return h;
	}

	async _submitSave(overwriteId, overwriteName) {
		const name = document.getElementById("savename").value.trim();
		if (!name) return;
		const types = this._saveTypes();
		if (types.length === 0) {
			await modal.ask("Pick a type (Bass, Pad, Keys …) before saving.", "OK");
			return;
		}
		// types first, primary leading; the server normalises the rest
		const tags = [...types, ...this.saveTags.filter((t) => !types.includes(t))];
		const message = overwriteId
			? `Overwrite "${overwriteName}" with\n"${name}" (${types[0]})?`
			: `Save new patch\n"${name}" (${types[0]})?`;
		if (!(await modal.ask(message, overwriteId ? "Overwrite" : "Save"))) return;
		socket.send("/command/savepatch", JSON.stringify({
			action: "save",
			name: name,
			tags: tags,
			overwrite: overwriteId,
		}));
		this.closeAll();
	}
}

const FACETS = ["type", "character", "behaviour", "auto"];

// short engine marks on the list rows
const SHORT = { BLEP: "BLEP", Wavetable: "WT", Additive: "ADD", Exciter: "EXC", Mono: "MONO", Glide: "GLIDE" };

const FILTER_KEY = "synthpi.patchfilter";

/** The list filter of this browser (a view setting, not synth state). */
function loadFilter() {
	const f = { source: "all", more: false, type: [], character: [], behaviour: [], auto: [] };
	try {
		const s = JSON.parse(localStorage.getItem(FILTER_KEY));
		if (s && typeof s === "object") {
			if (["all", "user", "factory"].includes(s.source)) f.source = s.source;
			f.more = !!s.more;
			for (const k of FACETS) if (Array.isArray(s[k])) f[k] = s[k].filter((t) => typeof t === "string");
		}
	} catch (_e) {
		// no storage (private mode, kiosk without profile): defaults
	}
	return f;
}

function saveFilter(f) {
	try {
		localStorage.setItem(FILTER_KEY, JSON.stringify(f));
	} catch (_e) {
		// not persisted, still works
	}
}

// Type tags get fixed colours, muted against the dark rows; none is the teal
// of the loaded patch's fill (--tint-4). Untagged patches stay grey.
const TYPE_COLORS = {
	Bass: "#8fbf5a",
	Lead: "#e76f51",
	Pad: "#6a9fd4",
	Synth: "#b491ff",
	Keys: "#e9c46a",
	Organ: "#c9a227",
	Pluck: "#f4a261",
	Bell: "#9cc3e6",
	Perc: "#d4d0c8",
	Brass: "#d98a5f",
	Strings: "#c98fb0",
	Voice: "#e68fb4",
	FX: "#c7a98a",
	Template: "#8a847e",
};
function typeColor(type) {
	return TYPE_COLORS[type] || "#77706a";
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
