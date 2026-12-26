// Patch load / save / init / randomize.
//
// Patches carry tags (PatchTags.java): Type (1-2, equal: a patch with two is
// listed under both, its colour bar split), Character and Behaviour (any number), plus
// automatic ones (engine, Mono, Glide) the server derives from the values.
// The list filters by tags and source (User / Factory, a facet like the
// others) or shows the Banks grid; the save dialog sets the hand-set tags.
//
// Wires the four buttons in the status bar to commands, then handles the
// /patchlist and /saveinfo JSON responses by populating the matching modal
// dialog. Modals are simple display:none/block + dimmer overlay; no fade
// animations — keeps the JS small and the visual transition adequate.

import { socket } from "./socket.js";
import * as modal from "./modal.js";
import { isKiosk } from "./kiosk.js";
import { initOnScreenKeyboard } from "./osk.js";
import { ENGINES_SHOWN, OSC_ENGINES, ENGINE_PATHS, modeKeyOf } from "./layout.js";
import { engineGlyph } from "./controls.js";
import { InitPicker } from "./initpicker.js";
import { BankGrid, FACTORY_BANKS, USER_BANKS, isUserBank, onNumbering, parsePlace, setFromZero, slotLabel } from "./banks.js";

const USER_BANK_LIST = Array.from({ length: USER_BANKS }, (_, i) => FACTORY_BANKS + i);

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
		// Previous / next stepping (fader.html): patches in list order and the
		// one loaded from here. The server only reports the loaded patch's
		// name, so `currentId` is kept while the names the server reports are
		// the ones we asked for; any other name (MIDI program change, init,
		// randomize, another browser) drops it and the position is found by
		// name instead.
		this.order = [];
		this.currentId = null;
		this.pendingNames = []; // names of loads sent, not yet reported back
		// Tag filter of the patch list (PLAN.md §2a in patches/triage-2026-12-04.zip): one set per
		// facet, the source (User / Factory) one of them. OR inside a facet, AND across facets. Previous/next
		// steps through what the filter shows.
		this.items = []; // every listed patch, once, in display order (its first row)
		this.rows = []; // a row per patch and Type tag, display order
		onNumbering(() => this.items.forEach((item) => this._labelRow(item)));
		this.vocab = null;
		this.filter = loadFilter();
		// name search: a part of the name, any case and accents; Clear empties
		// it, and so does closing the browser (previous / next would step
		// through its matches alone). The kiosk types it on the on-screen
		// keyboard.
		this.search = "";
		this.searchEl = document.createElement("input");
		this.searchEl.type = "search";
		this.searchEl.className = "patch-search";
		this.searchEl.placeholder = "Search Names";
		this.searchEl.setAttribute("aria-label", "Search patch names");
		this.searchEl.autocomplete = "off";
		this.searchEl.spellcheck = false;
		this.searchEl.addEventListener("input", () => {
			this.search = foldName(this.searchEl.value.trim());
			this._applyFilter();
			this.loadWindow.querySelector(".listcontent").scrollTop = 0; // the first matches
		});
		if (isKiosk) initOnScreenKeyboard([this.searchEl]);
		new MutationObserver(() => {
			if (this.search && !this.loadWindow.classList.contains("shown")) {
				this.searchEl.value = "";
				this.search = "";
				this._applyFilter();
			}
		}).observe(this.loadWindow, { attributes: true, attributeFilter: ["class"] });
		// save dialog: the tags picked, kept while the dialog is open
		this.saveTags = [];
		this._tagsTouched = false;
		// where the loaded patch sits ({bank, slot}, from /patch/slot), or null
		this.place = null;
		// a slot picked for Save as New (an empty slot tapped), or null
		this.saveTarget = null;
		this.newSlot = null;
		this.slotDisplay = document.getElementById("patch-slot");

		// Banks view of the browser: the header's List / Banks switch swaps
		// the tag filter and the list for the bank grid
		this.browseGrid = new BankGrid({
			banks: () => this._browseBanks(),
			cell: (b, p, at) => this._browseCell(b, p, at),
			title: "Banks",
			// previous / next steps through the shown bank
			onShow: () => {
				if (this.filter && this.filter.view === "banks") this.order = this.browseGrid.patchesOf(this.browseGrid.bank);
			},
		});
		this.browseGrid.el.classList.add("browse-banks");
		this.loadWindow.querySelector(".listcontent").after(this.browseGrid.el);
		// the loaded patch's play hint, under the list and the bank grid alike
		this.hintEl = document.createElement("div");
		this.hintEl.className = "patch-hint";
		this.loadWindow.append(this.hintEl);
		// save dialog: pick a slot (replace a patch or fill an empty one)
		this.saveGrid = new BankGrid({
			banks: () => USER_BANK_LIST,
			cell: (b, p, at) => this._saveCell(b, p, at),
			title: "Your banks",
		});
		this.saveWindow.querySelector(".existing-patches").appendChild(this.saveGrid.el);

		WIDE_LIST.addEventListener("change", () => this._columnOrder());
		this._wireToolbar();
		this._wireServerListeners();
		// prefetch so even the first open is instant
		setTimeout(() => socket.send("/command/listpatches", 1), 2000);
	}

	/** Open the patch list now (cached or "Loading…"), refresh in background. */
	openPatchList() {
		if (this.listJSON === null) {
			this.loadWindow.querySelector(".listcontent").innerHTML = '<div class="loading">Loading patches…</div>';
		}
		modal.open(this.loadWindow);
		this._fitShownBand(); // measured hidden before: now it has its width
		this._scrollToCurrent();
		socket.send("/command/listpatches", 1);
	}

	/** Open the save dialog now (cached or "Loading…"), refresh in background.
	 * Until this open's reply arrives the cached info may name another patch
	 * as the loaded one, so "Save" (over it) waits for the reply. */
	openSave(target = null) {
		this.saveTarget = target;
		this._nameTouched = false;
		this._tagsTouched = false;
		this.saveFresh = false;
		this._showSaveView("main");
		if (this.saveJSON !== null) {
			this._renderSaveInfo(JSON.parse(this.saveJSON));
		} else {
			this._renderSaveActions();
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
		// Save sits in the patch list's header, beside Randomize
		onClick("btn-patch-save", () => {
			modal.closeAll();
			this.openSave();
		});
		this._wireSaveDialog();
		// Init and Randomize sit in the patch list's fixed header too. Init
		// opens the picker: an engine's Init, plain or with a style template.
		this.initPicker = new InitPicker();
		onClick("btn-init", () => this.initPicker.open());
		onClick("patch-prev", () => this.step(-1));
		onClick("patch-next", () => this.step(1));
		// Randomize rolls any engines; its second part keeps them: a tile
		// per engine, its drawing in its colour, one when both oscillators share it
		let engineName = OSC_ENGINES[0].name;
		const roll = async (engineOnly) => {
			if (this.warnRandomize) {
				const q = engineOnly
					? `Randomize the current sound, keeping its engines (${engineName})?`
					: "Randomize the current sound?";
				if (!(await modal.ask(q, "Randomize"))) return;
				this.warnRandomize = false;
			}
			socket.send("/command/randomize", engineOnly ? "engine" : 1);
		};
		onClick("btn-random", () => roll(false));
		onClick("btn-random-engine", () => roll(true));
		const engineBtn = document.getElementById("btn-random-engine");
		if (engineBtn) {
			const name = socket.batched(() => {
				const keys = [1, 2].map((n) => modeKeyOf(socket.value(ENGINE_PATHS[n]) ?? 0));
				const engines = [...new Set(keys)].map((k) => ENGINES_SHOWN.find((e) => e.key === k));
				engineName = engines.map((e) => e.name).join(" + ");
				engineBtn.innerHTML = engines.map((e) => `<span class="tile" data-engine="${e.key}">${engineGlyph(e.glyph)}</span>`).join("");
				engineBtn.title = `A random sound with the same engines: ${engineName}`;
				engineBtn.setAttribute("aria-label", `Randomize, keeping the engines: ${engineName}`);
			});
			for (const path of Object.values(ENGINE_PATHS)) socket.onParam(path, name);
		}
	}

	_wireServerListeners() {
		// Prefix strings here must NOT include the trailing "=" — socket.js
		// splits on "=" first, so subscribers see the path without it.
		socket.onCommand("/patchlist", (path, value) => {
			if (value === this.listJSON) return; // unchanged: keep the DOM
			try {
				this._renderPatchList(JSON.parse(value));
				this.listJSON = value;
				// ids are positions: in a new list the loaded patch is found by its slot
				this.currentId = null;
				this._markCurrent();
			} catch (e) {
				console.error("malformed /patchlist payload", e);
			}
		});
		socket.onCommand("/saveinfo", (path, value) => {
			this.saveFresh = true;
			if (value === this.saveJSON) {
				this._renderSaveActions(); // unchanged: only enable "Save"
				return;
			}
			try {
				this._renderSaveInfo(JSON.parse(value));
				this.saveJSON = value;
			} catch (e) {
				console.error("malformed /saveinfo payload", e);
			}
		});
		// the sound was edited since it was loaded, saved or initialised
		socket.onCommand("/patch/modified", (path, value) => {
			this.edited = value === "1";
			this._renderPatchButton();
		});
		// an edited sound a load, Init or Randomize replaced: Back in the
		// browser's header brings it back (a swap, so nothing is lost). No
		// mark on the patch button: beside the new patch's name it read as
		// that patch being edited
		const kept = document.getElementById("patch-kept");
		if (kept) {
			kept.addEventListener("click", () => socket.send("/command/restoreedited", 1));
			socket.onCommand("/patch/kept", (path, value) => {
				kept.hidden = !value;
				const t = value ? `Back to ${value}, as you left it` : "";
				kept.title = t;
				kept.setAttribute("aria-label", t);
			});
		}
		// a program change hit an empty slot: the sound stays, the button says
		// so for a moment, then shows the patch name again
		socket.onCommand("/patch/empty", (path, value) => {
			const at = parsePlace(value);
			if (at) this._flash(`${slotLabel(at.bank, at.slot)} is empty`);
		});
		// a save was refused (the slot was taken meanwhile, …)
		socket.onCommand("/patch/notice", (path, value) => this._flash(value));
		// where the loaded patch sits; comes just before /patch/name
		socket.onCommand("/patch/slot", (path, value) => {
			this.place = parsePlace(value);
			if (this.place) this.browseGrid.showSlot(this.place.bank, this.place.slot);
			this.browseGrid.mark(this.place);
			this._renderSlot();
		});
		// /patch/name carries a string, not a number — handle as command.
		socket.onCommand("/patch/name", (path, value) => {
			if (this.emptyTimer) {
				clearTimeout(this.emptyTimer);
				this.emptyTimer = null;
				this._renderSlot();
			}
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
	}

	/** The patch button's dot: the sound has changes. */
	_renderPatchButton() {
		const btn = document.getElementById("patch-btn");
		if (!btn) return;
		btn.classList.toggle("modified", !!this.edited);
		btn.title = this.edited ? "Load a patch. The current sound has changes." : "Load a patch";
	}

	/** A short note in place of the patch name, then the name again. */
	_flash(text) {
		const el = this.patchNameDisplay;
		if (!el) return;
		if (!this.emptyTimer) this.nameBeforeEmpty = el.textContent;
		clearTimeout(this.emptyTimer);
		el.textContent = text;
		if (this.slotDisplay) this.slotDisplay.hidden = true;
		this.emptyTimer = setTimeout(() => {
			this.emptyTimer = null;
			el.textContent = this.nameBeforeEmpty;
			this._renderSlot();
		}, 2500);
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
		const at = this.place;
		if (at) {
			const i = list.findIndex((p) => p.midibank === at.bank && p.slot === at.slot);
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
		const p = i >= 0 ? this.order[i] : null;
		this.browseGrid.mark(p && Number.isInteger(p.slot) ? { bank: p.midibank, slot: p.slot } : this.place);
		this.loadWindow.querySelectorAll(".patch-entry[data-id]").forEach((el) => {
			el.classList.toggle("current", el.dataset.id === id);
		});
		this._renderHint();
	}

	/** How to play the loaded patch, as its author wrote it. By id or place
	 * only, never by name: an Init or a random patch may be called like a
	 * stored one. Empty for patches without a hint (its room stays, so the
	 * list doesn't move). */
	_renderHint() {
		const at = this.place;
		const item = this.currentId !== null
			? this.items.find((p) => p.id === this.currentId)
			: at && this.items.find((p) => p.midibank === at.bank && p.slot === at.slot);
		const text = (item && item.hint) || "";
		// a sentence on screen; the bank's files write it in lower case
		this.hintEl.textContent = text && text[0].toUpperCase() + text.slice(1);
	}

	_renderPatchList(data) {
		this.vocab = data.tagvocabulary || this.vocab;
		const types = (this.vocab && this.vocab.type) || [];
		const list = this.loadWindow.querySelector(".listcontent");
		list.textContent = "";
		this.items = [];
		// One list of both sources, by name (the Banks view shows the slot
		// order); of two with the same name the user's comes first. Rows are
		// made once here; _layout places them under their type's header.
		const all = [
			...(data.user || []).map((p) => ({ ...p, source: "user" })),
			...(data.factory || []).map((p) => ({ ...p, source: "factory" })),
		].sort((a, b) => a.name.localeCompare(b.name, "en", { sensitivity: "base", numeric: true }));
		all.forEach((item, i) => {
			item.tags = item.tags || [];
			item.auto = item.auto || [];
			item.base = i; // position by name, kept within the type
			// its Type tags, equal: a row under each (none: under Untagged)
			item.types = typesOf(types, item.tags);
			item.slotEls = [];
			item.rows = (item.types.length ? item.types : [""]).map((type) => ({ item, type, el: this._patchRow(item, type) }));
			this.items.push(item);
		});
		// shown while User is picked and there are none
		this.userEmpty = document.createElement("div");
		this.userEmpty.className = "empty";
		this.userEmpty.textContent = "No patches of yours yet. Save above keeps the current sound.";
		setFromZero(data.programfrom0);
		this.browseGrid.setPatches(this.items);
		this.initPicker?.setPatches(this.items);
		this.noMatch = document.createElement("div");
		this.noMatch.className = "empty";
		this.noMatch.textContent = "No patch matches. Drop a lit tag, shorten the name, or Clear.";
		this._renderFilter();
		this._applyFilter();
		this._scrollToCurrent(); // list arrived or changed while open
	}

	/** Puts the rows in order under one header per type: a patch with two
	 * Type tags has a row under each (_applyFilter shows only the rows under
	 * picked types while some are picked). Sets this.rows, this.heads and
	 * this.items (each patch once, where its first row is) in display order. */
	_layout() {
		if (!this.noMatch) return; // no list yet
		const types = (this.vocab && this.vocab.type) || [];
		const byName = (a, b) => typeOrder(types, a, b);
		const list = this.loadWindow.querySelector(".listcontent");
		const scroll = list.scrollTop;
		const frag = document.createDocumentFragment();
		this.heads = [];
		const rows = this.items.flatMap((item) => item.rows);
		rows.sort((a, b) => byName(a.type, b.type) || a.item.base - b.item.base);
		// a header for each type; the group key hides it with its rows
		let lastType = null;
		for (const { el, type } of rows) {
			if (type !== lastType) {
				const head = document.createElement("div");
				head.className = "cat-head";
				head.textContent = type || "Untagged";
				frag.appendChild(head);
				this.heads.push({ el: head, group: type });
				lastType = type;
			}
			frag.appendChild(el);
		}
		this.rows = rows;
		this.items = [...new Set(rows.map((r) => r.item))];
		frag.append(this.userEmpty, this.noMatch);
		list.textContent = "";
		list.appendChild(frag);
		list.scrollTop = scroll;
	}

	/** The list is a grid of two columns (three on a wide desktop, WIDE_LIST)
	 * filled row by row; each type's shown patches should read down the first
	 * column, then down the next. So the rows of each group are put in the
	 * order that fills it that way, the hidden ones after them. this.items and this.order keep name order,
	 * for previous / next. */
	_columnOrder() {
		const cols = document.body.classList.contains("desk") && WIDE_LIST.matches ? 3 : 2;
		for (const h of this.heads || []) {
			const mine = this.rows.filter((row) => row.type === h.group);
			const shown = mine.filter((row) => !row.el.hidden);
			// the first `longer` columns hold one row more than the others
			const least = Math.floor(shown.length / cols), longer = shown.length % cols;
			const els = shown.map((_, i) => {
				const r = Math.floor(i / cols), c = i % cols;
				return shown[c * least + Math.min(c, longer) + r].el;
			});
			for (const row of mine) if (row.el.hidden) els.push(row.el);
			h.el.after(...els);
		}
	}

	/** Centre the loaded patch in the open patch list (the list scrolls,
	 * the dialog header stays put; fader.css). */
	_scrollToCurrent() {
		if (!this.loadWindow.classList.contains("shown")) return;
		if (this.filter.view === "banks") {
			if (this.place) this.browseGrid.showSlot(this.place.bank, this.place.slot);
			return;
		}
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

	/** A row of `item` under the heading of `type` (_applyFilter writes its
	 * type line). */
	_patchRow(item, type) {
		const wrap = document.createElement("div");
		wrap.className = "patch-row";
		const link = document.createElement("a");
		link.href = "#";
		link.className = "patch-entry";
		link.dataset.id = item.id;
		const name = document.createElement("span");
		name.className = "pname";
		name.textContent = item.name;
		const meta = document.createElement("span");
		meta.className = "meta";
		meta.textContent = item.auto.join(", ");
		// whose it is and where it sits: "U1·3" / "F1·13", as on the patch button
		const slot = document.createElement("span");
		slot.className = `slot ${item.source}`;
		slot.title = item.source === "user" ? "User patch" : "Factory patch";
		item.slotEls.push(slot);
		this._labelRow(item);
		link.append(name, meta, slot);
		// the list stays open: browse and audition patches one tap each
		// (the loaded one is highlighted); × or the dimmer closes it
		link.addEventListener("click", (ev) => {
			ev.preventDefault();
			this.loadPatch(item);
		});
		wrap.appendChild(link);
		if (item.source === "user") {
			wrap.appendChild(this._deleteButton(item, Number.isInteger(item.midibank) && Number.isInteger(item.slot)
				? slotLabel(item.midibank, item.slot) : "your patches", "row-del"));
		}
		return wrap;
	}

	/** A row's slot mark, again when the slot numbering changes. */
	_labelRow(item) {
		const text = Number.isInteger(item.midibank) && Number.isInteger(item.slot)
			? slotLabel(item.midibank, item.slot)
			: SOURCE_TAGS[item.source];
		for (const el of item.slotEls) el.textContent = text;
	}

	// ---- tag filter -------------------------------------------------------

	/** Tags of an item in one facet (the automatic ones and the source
	 * count as facets). */
	_facetTags(item, facet) {
		if (facet === "source") return [SOURCE_TAGS[item.source]];
		return facet === "auto" ? item.auto : item.tags;
	}

	/** Does the item pass every facet except `except`? The factory's
	 * templates (Init and style templates, F1·112–127, reached through
	 * Init) only show while the Template tag is picked, unless
	 * `withTemplates`; your own templates always show. */
	_matches(item, except, withTemplates = false) {
		const f = this.filter;
		if (!withTemplates && item.source === "factory" && item.tags.includes(TEMPLATE_TAG) && !f.type.includes(TEMPLATE_TAG)) return false;
		if (this.search && !(item.folded ??= foldName(item.name)).includes(this.search)) return false;
		for (const facet of FACETS) {
			if (facet === except) continue;
			const sel = f[facet];
			if (sel.length === 0) continue;
			const tags = this._facetTags(item, facet);
			if (!sel.some((t) => tags.includes(t))) return false;
		}
		return true;
	}

	/** Builds the facet tabs, the chip bands and the List / Banks switch (once per
	 * list). One band shows at a time, always two chip rows high, so the list
	 * below never moves when a tab or a chip is tapped. */
	_renderFilter() {
		const box = this.loadWindow.querySelector(".patch-filter");
		if (!box || !this.vocab) return;
		box.textContent = "";
		this.chips = [];
		this.tabs = [];
		this.bands = {};
		const tabs = document.createElement("div");
		tabs.className = "facet-tabs";
		tabs.setAttribute("role", "tablist");
		// the source first, two tabs of its own before the facet tabs (no
		// band): one picks only that source, picked again shows both
		for (const tag of Object.values(SOURCE_TAGS)) {
			const b = document.createElement("button");
			b.type = "button";
			b.className = "src";
			b.title = tag === SOURCE_TAGS.user ? "Only your patches" : "Only the factory's patches";
			b.innerHTML = `${tag}<span class="n"></span>`;
			b.addEventListener("click", () => {
				const only = this.filter.source.length === 1 && this.filter.source[0] === tag;
				this.filter.source = only ? [] : [tag];
				this._applyFilter();
			});
			this.chips.push({ el: b, facet: "source", tag });
			tabs.appendChild(b);
		}
		for (const t of FILTER_TABS) {
			const b = document.createElement("button");
			b.type = "button";
			b.setAttribute("role", "tab");
			b.title = t.title;
			b.innerHTML = `${t.label}<span class="n"></span>`;
			// a tap on the shown tab folds its chips away (more rows of
			// patches, on the Pi most of all); any tab unfolds them again
			b.addEventListener("click", () => {
				this.filter.fold = this.filter.tab === t.key && !this.filter.fold;
				this.filter.tab = t.key;
				this._applyFilter();
			});
			tabs.appendChild(b);
			this.tabs.push({ el: b, ...t });
		}
		tabs.appendChild(this.searchEl);
		const clear = document.createElement("button");
		clear.type = "button";
		clear.className = "tag-clear";
		clear.title = "Clear the filter";
		clear.textContent = "Clear";
		clear.addEventListener("click", () => {
			for (const facet of FACETS) this.filter[facet] = [];
			this.searchEl.value = "";
			this.search = "";
			this._applyFilter();
		});
		tabs.appendChild(clear);
		this.clearBtn = clear;
		box.appendChild(tabs);
		for (const t of FILTER_TABS) {
			const band = tagBand(this.vocab, t.key, (facet, tag) => {
				const b = document.createElement("button");
				b.type = "button";
				b.innerHTML = `<span class="t">${escapeHtml(tag)}</span><span class="n"></span>`;
				b.addEventListener("click", () => this._toggleFilter(facet, tag));
				this.chips.push({ el: b, facet, tag });
				return b;
			});
			band.setAttribute("role", "tabpanel");
			box.appendChild(band);
			this.bands[t.key] = band;
		}
		// List / Banks: the segmented switch in the dialog header
		this.loadWindow.querySelectorAll(".patch-view button").forEach((b) => {
			b.onclick = () => {
				this.filter.view = b.dataset.view;
				this._applyFilter();
				this._scrollToCurrent();
			};
		});
	}

	_fitShownBand() {
		const band = this.bands && this.bands[this.filter.tab];
		if (band && !band.hidden) requestAnimationFrame(() => fitTags(band));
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
		const banks = f.view === "banks";
		this.loadWindow.dataset.view = banks ? "banks" : "list";
		this._layout();
		const shownGroups = new Set();
		this.order = [];
		// while types are picked, a patch shows under the picked ones alone;
		// previous / next visit it once, where it shows first
		const picked = f.type;
		const matching = new Set(this.items.filter((item) => this._matches(item, null)));
		const stepped = new Set();
		for (const row of this.rows) {
			const show = matching.has(row.item) && (picked.length === 0 || picked.includes(row.type));
			row.el.hidden = !show;
			if (!show) continue;
			// every row says all its types; while types are picked, the one it
			// is listed under stands out
			typeLine(row.el, row.item.types, picked.length === 0 ? null : row.type);
			shownGroups.add(row.type);
			if (!banks && !stepped.has(row.item)) {
				stepped.add(row.item);
				this.order.push(row.item);
			}
		}
		// the Banks view steps through the shown bank in slot order, the tag
		// filter left aside
		if (banks) this.order = this.browseGrid.patchesOf(this.browseGrid.bank);
		const hasUser = this.items.some((i) => i.source === "user");
		// User alone picked and none there: say how to make one
		const userEmpty = !hasUser && f.source.length === 1 && f.source[0] === SOURCE_TAGS.user;
		for (const h of this.heads || []) h.el.hidden = !shownGroups.has(h.group);
		this._columnOrder();
		if (this.userEmpty) this.userEmpty.hidden = !userEmpty;
		// nothing passes the filter (unless the User note says why)
		if (this.noMatch) this.noMatch.hidden = this.order.length > 0 || userEmpty;
		// chips: count of patches the chip adds within the other facets'
		// selection. Chips never hide (the grid would get holes): a chip no
		// patch would pass dims.
		for (const c of this.chips || []) {
			let n = 0;
			for (const item of this.items) {
				if (!this._facetTags(item, c.facet).includes(c.tag)) continue;
				if (this._matches(item, c.facet, c.tag === TEMPLATE_TAG)) n++;
			}
			const on = f[c.facet].includes(c.tag);
			c.el.classList.toggle("on", on);
			c.el.classList.toggle("zero", n === 0 && !on);
			c.el.querySelector(".n").textContent = n;
		}
		if (!FILTER_TABS.some((t) => t.key === f.tab)) f.tab = FILTER_TABS[0].key;
		for (const t of this.tabs || []) {
			const on = t.key === f.tab && !f.fold;
			const picked = t.facets.reduce((sum, k) => sum + f[k].length, 0);
			t.el.classList.toggle("on", on);
			t.el.setAttribute("aria-selected", on ? "true" : "false");
			t.el.querySelector(".n").textContent = picked || "";
			this.bands[t.key].hidden = !on;
		}
		this._fitShownBand();
		if (this.clearBtn) this.clearBtn.classList.toggle("zero", !this.search && !FACETS.some((k) => f[k].length > 0));
		this.loadWindow.querySelectorAll(".patch-view button").forEach((b) => {
			const on = b.dataset.view === f.view;
			b.classList.toggle("on", on);
			b.setAttribute("aria-pressed", on ? "true" : "false");
		});
		this._markCurrent();
	}

	// ---- banks ------------------------------------------------------------

	/** Factory banks that hold patches (F1 always), then every user bank. */
	_browseBanks() {
		const out = [0];
		for (let b = 1; b < FACTORY_BANKS; b++) {
			if (this.browseGrid.patchesOf(b).length) out.push(b);
		}
		return out.concat(USER_BANK_LIST);
	}

	/** A slot of the browser's grid: a patch loads; an empty user slot offers
	 * to save the current sound there. */
	_browseCell(b, p, at) {
		if (p) {
			typeLine(b, p.types);
			b.title = `${slotLabel(at.bank, at.slot)} ${p.name}`;
			b.addEventListener("click", () => {
				this.loadPatch(p);
				this.browseGrid.mark({ bank: at.bank, slot: at.slot });
			});
			if (isUserBank(at.bank)) b.appendChild(this._deleteButton(p, slotLabel(at.bank, at.slot), "cell-del"));
		} else if (isUserBank(at.bank)) {
			b.title = `${slotLabel(at.bank, at.slot)} is empty: save the current sound here`;
			b.querySelector(".pname").textContent = "Save Here";
			b.classList.add("free");
			b.addEventListener("click", () => {
				modal.closeAll();
				this.openSave(at);
			});
		} else {
			b.disabled = true;
		}
	}

	/** The loaded patch's slot before its name on the patch button. */
	_renderSlot() {
		const el = this.slotDisplay;
		if (!el) return;
		el.textContent = this.place ? slotLabel(this.place.bank, this.place.slot) : "";
		el.hidden = !this.place;
	}

	// ---- save dialog ------------------------------------------------------
	//
	// Three views in one dialog (data-view on #savepatchwindow):
	// main    name, a one-line tag summary and the save buttons. With a user
	//         patch loaded, "Save" replaces it; "Save as new" always adds one.
	// tags    the tag picker (Type, Sound, Plays), opened from the summary.
	// replace the user patches, to save over another one (or delete one).

	_wireSaveDialog() {
		const w = this.saveWindow;
		w.querySelector(".save-back").addEventListener("click", () => this._showSaveView("main"));
		w.querySelector(".save-tagline").addEventListener("click", () => this._showSaveView("tags"));
		w.querySelector(".save-replace-open").addEventListener("click", () => this._showSaveView("replace"));
		document.getElementById("saveupdate").addEventListener("click", () => {
			const l = this.saveLoaded;
			if (l && l.source === "user") this._submitSave(l.id, l.name, true);
		});
		document.getElementById("savebutton").addEventListener("click", () =>
			this._submitSave(null, null, false, this.saveTarget));
		const nameInput = document.getElementById("savename");
		nameInput.addEventListener("input", () => {
			this._nameTouched = true;
			this._renderSaveActions();
		});
		nameInput.addEventListener("keydown", (e) => {
			if (e.key !== "Enter") return;
			e.preventDefault();
			// Enter does what the main button says
			const up = document.getElementById("saveupdate");
			(up.hidden || this.saveTarget ? document.getElementById("savebutton") : up).click();
		});
	}

	_showSaveView(view) {
		const w = this.saveWindow;
		w.dataset.view = view;
		w.querySelector(".save-title").textContent =
			view === "tags" ? "Tags" : view === "replace" ? "Choose a Slot" : "Save Patch";
		w.scrollTop = 0;
		if (view === "main") this._renderSaveSummary();
	}

	_renderSaveInfo(info) {
		if (info.tagvocabulary) this.vocab = info.tagvocabulary;
		setFromZero(info.programfrom0);
		this.saveAuto = info.auto || [];
		this.saveLoaded = info.loaded || null;
		this.newSlot = info.newslot ? { bank: info.newslot.midibank, slot: info.newslot.slot } : null;
		// A sound started from a template (Init VA, …) is not a template
		// itself: Template is not handed on, and the name starts empty, so
		// you have to choose both. Only your own templates keep the tag, and
		// it can always be ticked by hand.
		const selected = info.selectedtags || [];
		const fromTemplate = selected.includes("Template")
			&& !(this.saveLoaded && this.saveLoaded.source === "user");
		if (!this._tagsTouched) {
			this.saveTags = fromTemplate ? selected.filter((t) => t !== "Template") : [...selected];
		}
		this._renderSaveTags();
		this._renderSaveSummary();

		// Pre-fill name input from current patch name display.
		const nameInput = document.getElementById("savename");
		// A late /saveinfo reply must not overwrite a name being typed.
		// A sound that only Save as New can keep (a factory patch, an edit
		// of one) gets a name no patch has yet ("Squelch 2"): two patches of
		// one name read as the same sound in the list.
		if (!this._nameTouched) {
			const name = fromTemplate || !this.patchNameDisplay ? "" : this.patchNameDisplay.textContent;
			const own = this.saveLoaded && this.saveLoaded.source === "user";
			nameInput.value = name && !own ? this._freeName(name) : name;
		}
		this._renderSaveActions();
		this._renderSlots(info.existingPatches || []);

		// Kiosk: no automatic focus, or the on-screen keyboard would cover
		// the buttons; tapping the name field opens it.
		if (!isKiosk && !this._nameTouched && this.saveWindow.dataset.view === "main") {
			nameInput.focus();
			nameInput.select();
		}
	}

	/** `name`, or if a patch has it the first "name 2", "name 3", … none has */
	_freeName(name) {
		const taken = new Set(this.items.map((i) => i.name.toLowerCase()));
		if (!taken.has(name.toLowerCase())) return name;
		const m = name.match(/^(.*\S)\s+(\d+)$/);
		const base = m ? m[1] : name;
		for (let n = m ? Number(m[2]) + 1 : 2; n < 1000; n++) {
			const next = `${base} ${n}`;
			if (!taken.has(next.toLowerCase())) return next;
		}
		return name;
	}

	/** The save buttons and the line under them say what will happen. */
	_renderSaveActions() {
		const loaded = this.saveLoaded;
		const own = !!loaded && loaded.source === "user";
		const name = document.getElementById("savename").value.trim();
		const update = document.getElementById("saveupdate");
		const asNew = document.getElementById("savebutton");
		update.hidden = !own;
		update.disabled = !this.saveFresh || !name;
		asNew.disabled = !name;
		asNew.classList.toggle("save-primary", !own);
		// a slot picked from the grid makes Save as New the main button
		asNew.classList.toggle("save-primary", !own || !!this.saveTarget);
		update.classList.toggle("save-primary", own && !this.saveTarget);
		const note = this.saveWindow.querySelector(".save-main .save-note");
		const to = this.saveTarget || this.newSlot;
		const where = to ? slotLabel(to.bank, to.slot) : null;
		const at = (l) => (Number.isInteger(l.slot) ? ` in ${slotLabel(l.midibank, l.slot)}` : "");
		let text = "";
		if (!name) {
			text = "Type a name to save.";
		} else if (own && !this.saveTarget) {
			text = name === loaded.name
				? `Save replaces your patch “${loaded.name}”${at(loaded)}.`
				: `Save replaces your patch “${loaded.name}”${at(loaded)} and renames it “${name}”.`;
		} else if (loaded && loaded.source === "factory") {
			text = `“${loaded.name}” is a factory patch and stays as it is. Save as New puts your version${where ? ` in ${where}` : ""}.`;
		} else if (where) {
			text = `Save as New puts it in ${where}.`;
		} else if (this.saveFresh || this.saveJSON !== null) {
			text = "This sound is not saved yet.";
		}
		note.textContent = text;
	}

	/** The Tags row of the main view: the picked tags as chips (types
	 * first), then the automatic ones as text. */
	_renderSaveSummary() {
		const box = this.saveWindow.querySelector(".save-tagsummary");
		if (!box) return;
		box.textContent = "";
		const types = this._saveTypes();
		if (types.length === 0) {
			const s = document.createElement("span");
			s.className = "tag need";
			s.textContent = "Add a Type";
			box.appendChild(s);
		}
		const edit = this.saveWindow.querySelector(".save-tagline-edit");
		if (edit) edit.hidden = types.length === 0; // the chip says it then
		for (const tag of [...types, ...this.saveTags.filter((t) => !types.includes(t))]) {
			const s = document.createElement("span");
			s.className = "tag on";
			s.textContent = tag;
			box.appendChild(s);
		}
		if ((this.saveAuto || []).length) {
			const s = document.createElement("span");
			s.className = "save-auto";
			s.textContent = this.saveAuto.join(", ");
			s.title = "Set by the sound";
			box.appendChild(s);
		}
	}

	/** The tag picker view, on the same grid as the list filter: Type, then
	 * Sound and Plays side by side. The automatic tags are only shown on the
	 * main view. */
	_renderSaveTags() {
		const box = this.saveWindow.querySelector(".save-tags");
		if (!box || !this.vocab) return;
		box.textContent = "";
		const maxTypes = this.vocab.maxtypes || 2;
		const types = this._saveTypes();
		// two types picked: the others are off until one of the two is
		// dropped (nothing is swapped behind your back)
		const full = types.length >= maxTypes;
		const make = (facet, tag) => {
			const b = document.createElement("button");
			b.type = "button";
			b.textContent = tag;
			const on = this.saveTags.includes(tag);
			b.classList.toggle("on", on);
			if (facet === "type" && !on && full) {
				b.disabled = true;
				b.classList.add("zero");
			}
			b.addEventListener("click", () => {
				this._tagsTouched = true;
				const i = this.saveTags.indexOf(tag);
				if (i >= 0) this.saveTags.splice(i, 1);
				else this.saveTags.push(tag);
				this._renderSaveTags();
			});
			return b;
		};
		// group titles on the grid too: Plays stands over its chips
		const labels = (items) => {
			const r = document.createElement("div");
			r.className = "tag-band-labels";
			items.forEach(([text, col], i) => {
				const l = document.createElement("span");
				l.textContent = text;
				const end = i + 1 < items.length ? items[i + 1][1] : GRID_COLUMNS + 1;
				l.style.gridColumn = `${col} / ${end}`;
				// over a group set off from the one before it (tagBand's group-start)
				if (i > 0 && col === Math.ceil((this.vocab.character || []).length / 2) + 1) l.classList.add("group-start");
				r.appendChild(l);
			});
			box.appendChild(r);
		};
		labels([[`Type: one or ${maxTypes === 2 ? "two" : `up to ${maxTypes}`}`, 1]]);
		box.appendChild(tagBand(this.vocab, "type", make));
		const plays = (this.vocab.behaviour || []).length;
		labels([["Sound", 1], ["Plays", GRID_COLUMNS - Math.ceil(plays / 2) + 1]]);
		box.appendChild(tagBand(this.vocab, "sound", make));
		requestAnimationFrame(() => fitTags(box));
		const foot = document.createElement("div");
		foot.className = "save-foot";
		const hint = document.createElement("span");
		hint.className = "save-note" + (types.length === 0 ? " need" : "");
		hint.textContent = types.length === 0
			? "Pick a type to save."
			: full
				? `Listed under ${types[0]} and ${types[1]}. Drop one to pick another.`
				: "";
		const done = document.createElement("button");
		done.type = "button";
		done.className = "save-primary";
		done.textContent = "Done";
		done.addEventListener("click", () => this._showSaveView("main"));
		foot.append(hint, done);
		box.appendChild(foot);
	}

	/** The user banks, to save into an empty slot or over a patch (each
	 * patch with a delete button). Opens on the bank the save goes to. */
	_renderSlots(patches) {
		this.saveGrid.setPatches(patches);
		const l = this.saveLoaded;
		const to = this.saveTarget
			|| (l && l.source === "user" && Number.isInteger(l.slot) ? { bank: l.midibank, slot: l.slot } : null)
			|| this.newSlot;
		if (to) this.saveGrid.showSlot(to.bank, to.slot);
		this.saveGrid.mark(l && l.source === "user" && Number.isInteger(l.slot) ? { bank: l.midibank, slot: l.slot } : null);
		const own = l && l.source === "user";
		this.saveWindow.querySelector(".save-replace .save-note").textContent = own
			? "Pick an empty slot to save there (your patch stays where it is), or a patch to replace it."
			: "Pick an empty slot to save there, or a patch to replace it.";
	}

	/** A slot of the save dialog's grid. */
	_saveCell(b, p, at) {
		const label = slotLabel(at.bank, at.slot);
		if (!p) {
			b.querySelector(".pname").textContent = "Save Here";
			b.classList.add("free");
			b.title = `Save the current sound in ${label}`;
			b.addEventListener("click", () => this._submitSave(null, null, false, at));
			return;
		}
		typeLine(b, typesOf((this.vocab && this.vocab.type) || [], p.tags || []));
		const loadedId = this.saveLoaded && this.saveLoaded.source === "user" ? this.saveLoaded.id : null;
		b.title = `Replace ${label} “${p.name}” with the current sound`;
		b.addEventListener("click", () => this._submitSave(p.id, p.name, p.id === loadedId));
		// the server answers with a fresh /saveinfo (stays in this view)
		b.appendChild(this._deleteButton(p, label, "cell-del"));
	}

	/** ✕ that deletes user patch `p` (shown as `label`) after asking. It
	 * sits inside a row or slot button, so its tap goes no further. The
	 * name goes along: ids are positions, and a stale list must not delete
	 * another patch. Both lists are asked for again. */
	_deleteButton(p, label, cls) {
		const del = document.createElement("span");
		del.className = cls;
		del.setAttribute("role", "button");
		del.tabIndex = 0;
		del.textContent = "✕";
		del.title = `Delete ${label} “${p.name}”`;
		del.setAttribute("aria-label", del.title);
		const go = async (ev) => {
			ev.preventDefault();
			ev.stopPropagation();
			if (!(await modal.ask(`Delete your patch “${p.name}” in ${label}? This can't be undone.`, "Delete"))) return;
			socket.send("/command/savepatch", JSON.stringify({ action: "delete", overwrite: p.id, overwritename: p.name }));
			this.currentId = null; // ids move up: find the loaded one by name
			socket.send("/command/listpatches", 1);
		};
		del.addEventListener("click", go);
		del.addEventListener("keydown", (ev) => {
			if (ev.key === "Enter" || ev.key === " ") go(ev);
		});
		return del;
	}

	/** The picked Type tags. */
	_saveTypes() {
		const types = (this.vocab && this.vocab.type) || [];
		return this.saveTags.filter((t) => types.includes(t));
	}

	/** Save as a new patch (no id; into `target` {bank, slot} if given, else
	 * where the server puts it), or over the user patch `overwriteId`
	 * (`overwriteName` is what it is called now: the server checks it). */
	async _submitSave(overwriteId, overwriteName, isLoaded, target = null) {
		const name = document.getElementById("savename").value.trim();
		if (!name) return;
		const types = this._saveTypes();
		if (types.length === 0) {
			this._showSaveView("tags");
			return;
		}
		// types first, as the server stores them
		const tags = [...types, ...this.saveTags.filter((t) => !types.includes(t))];
		if (overwriteId) {
			const message = isLoaded
				? (name === overwriteName
					? `Replace your patch “${overwriteName}” with the current sound?`
					: `Replace your patch “${overwriteName}” with the current sound and rename it “${name}”?`)
				: `Replace your patch “${overwriteName}” with the current sound, named “${name}”? “${overwriteName}” will be gone.`;
			if (!(await modal.ask(message, "Replace"))) return;
		}
		const msg = {
			action: "save",
			name: name,
			tags: tags,
			overwrite: overwriteId,
			overwritename: overwriteName,
		};
		// into a picked empty slot (the server checks it is still free)
		if (!overwriteId && target) {
			msg.midibank = target.bank;
			msg.slot = target.slot;
		}
		socket.send("/command/savepatch", JSON.stringify(msg));
		this.closeAll();
	}
}

const FACETS = ["type", "character", "behaviour", "auto", "source"];

// the source facet's chips (in the tab row): where a patch comes from
const SOURCE_TAGS = { user: "User", factory: "Factory" };
// the tag of the Init and style templates: the factory's are hidden from the list unless picked
const TEMPLATE_TAG = "Template";

// The filter shows one band of chips at a time, chosen by these tabs.
const FILTER_TABS = [
	{ key: "type", label: "Type", title: "What kind of sound", facets: ["type"] },
	{ key: "sound", label: "Sound", title: "How it sounds and how it plays", facets: ["character", "behaviour"] },
	{ key: "engine", label: "Engine", title: "Oscillator engines, Mono and Glide (set by the sound)", facets: ["auto"] },
];

// Chips sit on one grid of GRID_COLUMNS columns and two rows, the same in
// the list filter and the save dialog, so a tag is always in the same spot.
// Type fills it row by row (7 + 7); the other facets but the engines stand in pairs,
// one above the other: opposites where there are some (Bright over Dark).
const GRID_COLUMNS = 7;

// the desktop's list has three columns from this width; the same query as
// #patchlistwindow's in fader.css
const WIDE_LIST = window.matchMedia("(min-width: 1140px)");
const PAIR_ORDER = {
	character: ["Bright", "Dark", "Clean", "Dirty", "Warm", "Metallic", "Airy", "Hollow"],
	behaviour: ["Punchy", "Slow", "Rhythmic", "Evolving", "Expressive"],
	auto: [...ENGINES_SHOWN.filter((e) => !e.silent).map((e) => e.name), "Mono", "Glide"],
};

// Types in the order of the factory banks (PAGE_NAMES in banks.js), so a type
// has the same place in the chips, the list's headers and the banks.
const TYPE_ORDER = [
	"Keys", "Pluck", "Bell", "Perc", "Organ", // F1
	"Bass", "Lead", "Brass", "Synth", // F2
	"Pad", "Strings", "Voice", // F3
	"FX", // F4
];

/** Types in TYPE_ORDER, the same in the list's headers, the chips and a
 * patch's own types; then a type missing there, Template (only listed while
 * picked), and Untagged or a type the vocabulary lost. */
function typeOrder(types, a, b) {
	const rank = (t) => {
		if (!types.includes(t)) return TYPE_ORDER.length + 2;
		if (t === TEMPLATE_TAG) return TYPE_ORDER.length + 1;
		const i = TYPE_ORDER.indexOf(t);
		return i < 0 ? TYPE_ORDER.length : i;
	};
	return rank(a) - rank(b) || a.localeCompare(b, "en", { sensitivity: "base" });
}

/** The vocabulary of a facet in display order (unknown tags at the end). */
function displayOrder(vocab, facet) {
	const tags = vocab[facet] || [];
	if (facet === "type") return [...tags].sort((a, b) => typeOrder(tags, a, b));
	const pref = PAIR_ORDER[facet];
	if (!pref) return tags;
	return [...pref.filter((t) => tags.includes(t)), ...tags.filter((t) => !pref.includes(t))];
}

/** One band of chips for a filter tab ("type", "sound", "engine"), placed on
 * the shared grid. `make(facet, tag)` returns the chip element. Sound puts
 * Plays at the right edge; Engine puts Mono and Glide there,
 * its engines row by row. */
function tagBand(vocab, key, make) {
	const band = document.createElement("div");
	band.className = `tag-band tag-band-${key}`;
	const chip = (facet, tag, col, row) => {
		const el = make(facet, tag);
		el.classList.add("tag");
		el.style.gridColumn = String(col);
		el.style.gridRow = String(row);
		band.appendChild(el);
	};
	let lastCol = 0; // the last column taken so far
	const pairs = (facet, tags, firstCol) => {
		// a group that starts right after the one before it (Plays after
		// Sound once Plays needs three columns) is set off by a gap and a rule
		const abuts = lastCol > 0 && firstCol === lastCol + 1;
		tags.forEach((tag, i) => {
			const col = firstCol + Math.floor(i / 2);
			chip(facet, tag, col, 1 + (i % 2));
			if (abuts && col === firstCol) band.lastElementChild.classList.add("group-start");
			lastCol = Math.max(lastCol, col);
		});
	};
	const right = (n) => GRID_COLUMNS - Math.ceil(n / 2) + 1; // first column of a right-hand group
	if (key === "type") {
		displayOrder(vocab, "type").forEach((tag, i) =>
			chip("type", tag, 1 + (i % GRID_COLUMNS), 1 + Math.floor(i / GRID_COLUMNS)));
	} else if (key === "sound") {
		pairs("character", displayOrder(vocab, "character"), 1);
		const plays = displayOrder(vocab, "behaviour");
		pairs("behaviour", plays, right(plays.length));
	} else if (key === "engine") {
		const tags = displayOrder(vocab, "auto");
		const engines = tags.filter((t) => t !== "Mono" && t !== "Glide");
		// the engines read along the rows, as in the Init picker: a family stays together
		const cols = Math.ceil(engines.length / 2);
		engines.forEach((tag, i) => chip("auto", tag, 1 + (i % cols), 1 + Math.floor(i / cols)));
		lastCol = cols;
		const voice = tags.filter((t) => t === "Mono" || t === "Glide");
		pairs("auto", voice, right(voice.length));
	}
	return band;
}

/** Steps a chip's name down a font size, twice at most, where it is wider
 * than its chip (the Pi's font runs wide: "Expressive" in a seventh of the
 * dialog). Measured on the shown band only; counts change its room, so it
 * runs after each count update. */
function fitTags(root) {
	root.querySelectorAll(".tag .t").forEach((t) => {
		if (!t.clientWidth) return;
		const chip = t.parentElement;
		chip.classList.remove("fit-1", "fit-2");
		if (t.scrollWidth <= t.clientWidth) return;
		chip.classList.add("fit-1");
		if (t.scrollWidth > t.clientWidth) chip.classList.replace("fit-1", "fit-2");
	});
}

/** a name for the search: lower case, no accents */
function foldName(name) {
	return name.normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
}

// engine tags before they were named as on the OSC page's Mode buttons:
// a filter saved by an older version still finds its patches
const OLD_ENGINE_TAGS = { BLEP: "VA", Wavetable: "Table" };

const FILTER_KEY = "synthpi.patchfilter";

/** The list filter of this browser (a view setting, not synth state). */
function loadFilter() {
	// folded: the chip band hidden under its tab, at first on the Pi page
	// alone (its dialog shows five rows of patches under the chips)
	const fold = !document.body.classList.contains("desk");
	const f = { view: "list", tab: "type", fold, type: [], character: [], behaviour: [], auto: [], source: [] };
	try {
		const s = JSON.parse(localStorage.getItem(FILTER_KEY));
		if (s && typeof s === "object") {
			if (["list", "banks"].includes(s.view)) f.view = s.view;
			// saved before Source was a facet: one string, Banks among them
			if (s.source === "banks") f.view = "banks";
			else if (SOURCE_TAGS[s.source]) s.source = [SOURCE_TAGS[s.source]];
			if (FILTER_TABS.some((t) => t.key === s.tab)) f.tab = s.tab;
			if (typeof s.fold === "boolean") f.fold = s.fold;
			for (const k of FACETS) if (Array.isArray(s[k])) f[k] = s[k].filter((t) => typeof t === "string").map((t) => OLD_ENGINE_TAGS[t] || t);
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

/** A patch's Type tags (at most two, equal) in display order. */
function typesOf(vocabTypes, tags) {
	return tags.filter((t) => vocabTypes.includes(t)).sort((a, b) => typeOrder(vocabTypes, a, b));
}

/** Writes a row or slot's types in words on a small line under its name
 * (.stack, fader.css), again when they change, the type `hit` marked. No
 * types: the name stands alone. */
function typeLine(el, types, hit = null) {
	let line = el.querySelector(".types");
	if (!line) {
		if (!types.length) return;
		const name = el.querySelector(".pname");
		const stack = document.createElement("span");
		stack.className = "stack";
		name.replaceWith(stack);
		line = document.createElement("span");
		line.className = "types";
		stack.append(name, line);
	}
	const key = `${types.join(", ")}|${hit || ""}`;
	if (line.dataset.key === key) return;
	line.dataset.key = key;
	line.textContent = "";
	types.forEach((t, i) => {
		if (i) line.append(", ");
		const word = document.createElement("span");
		word.textContent = t;
		if (t === hit) word.className = "hit";
		line.append(word);
	});
	line.hidden = !types.length;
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
