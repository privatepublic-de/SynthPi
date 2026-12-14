// Patch load / save / init / randomize.
//
// Patches carry tags (PatchTags.java): Type (1-2, the first is the primary
// type: colour and grouping), Character and Behaviour (any number), plus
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
import { OSC_ENGINES, modeKeyOf } from "./layout.js";
import { InitPicker } from "./initpicker.js";
import { BankGrid, FACTORY_BANKS, USER_BANKS, isUserBank, parsePlace, setFromZero, slotLabel } from "./banks.js";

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
		// Previous / next stepping (fader.html): patches in list order (user,
		// then factory) and the one loaded from here. The server only reports
		// the loaded patch's name, so `currentId` is kept while the names the
		// server reports are the ones we asked for; any other name (MIDI program
		// change, init, randomize, another browser) drops it and the position
		// is found by name instead.
		this.order = [];
		this.currentId = null;
		this.pendingNames = []; // names of loads sent, not yet reported back
		// Tag filter of the patch list (PLAN.md §2a in patches/triage-2026-12-04.zip): one set per
		// facet, the source (User / Factory) one of them. OR inside a facet, AND across facets. Previous/next
		// steps through what the filter shows.
		this.items = []; // every listed patch, display order, with its row
		this.vocab = null;
		this.filter = loadFilter();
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
		// save dialog: pick a slot (replace a patch or fill an empty one)
		this.saveGrid = new BankGrid({
			banks: () => USER_BANK_LIST,
			cell: (b, p, at) => this._saveCell(b, p, at),
			title: "Your banks",
		});
		this.saveWindow.querySelector(".existing-patches").appendChild(this.saveGrid.el);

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
		onClick("btn-random", async () => {
			if (this.warnRandomize) {
				if (!(await modal.ask("Randomize all parameters of the current patch?", "Randomize"))) return;
				this.warnRandomize = false;
			}
			socket.send("/command/randomize", this.engineLock ? "engine" : 1);
		});
		this._wireEngineLock();
	}

	/** The lock beside Randomize: pressed, a roll stays in the loaded
	 * sound's engine (named on it, in its colour). Kept per browser. */
	_wireEngineLock() {
		const lock = document.getElementById("btn-random-lock");
		if (!lock) return;
		const name = lock.querySelector(".lockname");
		let engine = OSC_ENGINES[0].name;
		this.engineLock = loadFlag(LOCK_KEY);
		const render = () => {
			name.textContent = engine;
			lock.setAttribute("aria-pressed", this.engineLock ? "true" : "false");
			lock.title = this.engineLock
				? `Randomize stays in ${engine}. Tap to roll any engine.`
				: `Randomize rolls any engine. Tap to stay in ${engine}.`;
		};
		lock.addEventListener("click", () => {
			this.engineLock = !this.engineLock;
			saveFlag(LOCK_KEY, this.engineLock);
			render();
		});
		socket.onParam("/osc/mode", (v) => {
			engine = OSC_ENGINES.find((e) => e.key === modeKeyOf(v)).name;
			render();
		});
		render();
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
		// an edited sound a load, Init or Randomize replaced: a ring on the
		// patch button, and Back in the browser's header brings it back (a
		// swap, so nothing is lost)
		const kept = document.getElementById("patch-kept");
		if (kept) {
			kept.addEventListener("click", () => socket.send("/command/restoreedited", 1));
			socket.onCommand("/patch/kept", (path, value) => {
				this.keptName = value;
				kept.hidden = !value;
				const t = value ? `Back to ${value}, as you left it` : "";
				kept.title = t;
				kept.setAttribute("aria-label", t);
				this._renderPatchButton();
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

	/** The patch button's dot (edited) or ring (an edited sound is kept). */
	_renderPatchButton() {
		const btn = document.getElementById("patch-btn");
		if (!btn) return;
		btn.classList.toggle("modified", !!this.edited);
		btn.classList.toggle("kept", !!this.keptName);
		btn.title = this.edited ? "Load a patch (the current sound is edited)"
			: this.keptName ? `Load a patch (${this.keptName}, edited, is kept: Back in the list)`
			: "Load a patch";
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
	}

	_renderPatchList(data) {
		this.vocab = data.tagvocabulary || this.vocab;
		const types = (this.vocab && this.vocab.type) || [];
		const list = this.loadWindow.querySelector(".listcontent");
		list.textContent = "";
		this.items = [];
		this.sections = [];
		// rows are made once here; _layout places them under their headers
		const section = (source, title, patches) => {
			const headline = this._appendHeadline(list, title);
			headline.dataset.source = source;
			const sec = { source, headline, items: [], empty: null };
			(patches || []).forEach((p, base) => {
				const item = {
					...p,
					source,
					tags: p.tags || [],
					auto: p.auto || [],
					base, // position within the type: slot order, or name for user patches
				};
				item.type = types.includes(item.tags[0]) ? item.tags[0] : "";
				item.el = this._patchRow(item);
				sec.items.push(item);
				this.items.push(item);
			});
			if (source === "user") {
				// shown while User is picked and there are none
				const empty = document.createElement("div");
				empty.className = "empty";
				empty.textContent = "No patches of yours yet. Save a sound with the save button in the top bar.";
				sec.empty = empty;
			}
			this.sections.push(sec);
		};
		// both come in bank and slot order; user patches go by name within a
		// type, factory patches keep their slot order (the Banks view shows it)
		const byName = (a, b) => (a.name < b.name ? -1 : a.name > b.name ? 1 : 0);
		section("user", "Your Patches", (data.user || []).slice().sort(byName));
		section("factory", "Factory Patches", data.factory);
		setFromZero(data.programfrom0);
		this.browseGrid.setPatches(this.items);
		this.initPicker?.setPatches(this.items);
		this.noMatch = document.createElement("div");
		this.noMatch.className = "empty";
		this.noMatch.textContent = "No patch has all of these tags. Tap a lit tag to drop it, or Clear.";
		list.appendChild(this.noMatch);
		this._renderFilter();
		this._applyFilter();
		this._scrollToCurrent(); // list arrived or changed while open
	}

	/** Puts the rows in order under one header per type and section. A
	 * patch is listed once, under its primary type; while Type tags are
	 * picked, under a picked type it carries (its primary if picked), so a
	 * Keys filter shows every match under Keys. Sets item.group, this.heads
	 * and this.items in display order. */
	_layout() {
		if (!this.sections) return;
		const types = (this.vocab && this.vocab.type) || [];
		const picked = this.filter.type || [];
		const rank = (t) => {
			const i = types.indexOf(t);
			return i < 0 ? types.length : i;
		};
		const groupType = (item) => {
			if (picked.length === 0 || picked.includes(item.type)) return item.type;
			return picked.find((t) => item.tags.includes(t)) ?? item.type;
		};
		const list = this.loadWindow.querySelector(".listcontent");
		const scroll = list.scrollTop;
		const frag = document.createDocumentFragment();
		this.heads = [];
		this.items = [];
		for (const sec of this.sections) {
			frag.appendChild(sec.headline);
			this.heads.push({ el: sec.headline, source: sec.source, group: null });
			const rows = sec.items.map((item) => ({ item, type: groupType(item) }));
			rows.sort((a, b) => rank(a.type) - rank(b.type) || a.item.base - b.item.base);
			// a header for each type; the group key hides it with its rows
			let lastType = null;
			for (const { item, type } of rows) {
				const group = `${sec.source}:${type}`;
				if (type !== lastType) {
					const head = document.createElement("div");
					head.className = "cat-head";
					head.style.setProperty("--cat", typeColor(type));
					// no count: the Type chips count every patch with that tag (also as
					// second type), the heading only those it leads; two numbers that
					// disagree read as an error
					head.textContent = type || "Untagged";
					frag.appendChild(head);
					this.heads.push({ el: head, source: sec.source, group });
					lastType = type;
				}
				item.group = group;
				frag.appendChild(item.el);
				this.items.push(item);
			}
			if (sec.empty) {
				frag.appendChild(sec.empty);
				this.heads.push({ el: sec.empty, source: sec.source, group: "empty" });
			}
		}
		if (this.noMatch) frag.appendChild(this.noMatch);
		list.textContent = "";
		list.appendChild(frag);
		list.scrollTop = scroll;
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
		meta.textContent = item.auto.join(" ");
		link.append(name, meta);
		// the list stays open: browse and audition patches one tap each
		// (the loaded one is highlighted); × or the dimmer closes it
		link.addEventListener("click", (ev) => {
			ev.preventDefault();
			this.loadPatch(item);
		});
		wrap.appendChild(link);
		return wrap;
	}

	// ---- tag filter -------------------------------------------------------

	/** Tags of an item in one facet (the automatic ones and the source
	 * count as facets). */
	_facetTags(item, facet) {
		if (facet === "source") return [SOURCE_TAGS[item.source]];
		return facet === "auto" ? item.auto : item.tags;
	}

	/** Does the source filter let this source's patches through? */
	_sourceShown(source) {
		const sel = this.filter.source;
		return sel.length === 0 || sel.includes(SOURCE_TAGS[source]);
	}

	/** Does the item pass every facet except `except`? */
	_matches(item, except) {
		const f = this.filter;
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
		for (const t of FILTER_TABS) {
			const b = document.createElement("button");
			b.type = "button";
			b.setAttribute("role", "tab");
			b.title = t.title;
			b.innerHTML = `${t.label}<span class="n"></span>`;
			b.addEventListener("click", () => {
				this.filter.tab = t.key;
				this._applyFilter();
			});
			tabs.appendChild(b);
			this.tabs.push({ el: b, ...t });
		}
		const clear = document.createElement("button");
		clear.type = "button";
		clear.className = "tag-clear";
		clear.title = "Clear the filter";
		clear.textContent = "Clear";
		clear.addEventListener("click", () => {
			for (const facet of FACETS) this.filter[facet] = [];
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
		const groupCount = new Map();
		this.order = [];
		for (const item of this.items) {
			const show = this._matches(item, null);
			item.el.hidden = !show;
			if (show) {
				groupCount.set(item.group, (groupCount.get(item.group) || 0) + 1);
				groupCount.set(item.source, (groupCount.get(item.source) || 0) + 1);
				if (!banks) this.order.push(item);
			}
		}
		// the Banks view steps through the shown bank in slot order, the tag
		// filter left aside
		if (banks) this.order = this.browseGrid.patchesOf(this.browseGrid.bank);
		// section titles only while both sources are listed and both have
		// patches; the Source chips say it otherwise
		const hasUser = this.items.some((i) => i.source === "user");
		const both = this._sourceShown("user") && this._sourceShown("factory") && hasUser;
		// User alone picked and none there: say how to make one
		const userEmpty = !hasUser && f.source.length === 1 && f.source[0] === SOURCE_TAGS.user;
		for (const h of this.heads || []) {
			if (h.group === null) h.el.hidden = !both;
			else if (h.group === "empty") h.el.hidden = !userEmpty;
			else {
				const n = groupCount.get(h.group) || 0;
				h.el.hidden = n === 0;
			}
		}
		// nothing passes the filter (unless the User note says why)
		if (this.noMatch) this.noMatch.hidden = this.order.length > 0 || userEmpty;
		// chips: count of patches the chip adds within the other facets'
		// selection. Chips never hide (the grid would get holes): a chip no
		// patch would pass dims.
		for (const c of this.chips || []) {
			let n = 0;
			for (const item of this.items) {
				if (!this._facetTags(item, c.facet).includes(c.tag)) continue;
				if (this._matches(item, c.facet)) n++;
			}
			const on = f[c.facet].includes(c.tag);
			c.el.classList.toggle("on", on);
			c.el.classList.toggle("zero", n === 0 && !on);
			c.el.querySelector(".n").textContent = n;
		}
		if (!FILTER_TABS.some((t) => t.key === f.tab)) f.tab = FILTER_TABS[0].key;
		for (const t of this.tabs || []) {
			const on = t.key === f.tab;
			const picked = t.facets.reduce((sum, k) => sum + f[k].length, 0);
			t.el.classList.toggle("on", on);
			t.el.setAttribute("aria-selected", on ? "true" : "false");
			t.el.querySelector(".n").textContent = picked || "";
			this.bands[t.key].hidden = !on;
		}
		if (this.clearBtn) this.clearBtn.classList.toggle("zero", !FACETS.some((k) => f[k].length > 0));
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
			b.style.setProperty("--cat", typeColor(p.type));
			b.title = `${slotLabel(at.bank, at.slot)} ${p.name}`;
			b.addEventListener("click", () => {
				this.loadPatch(p);
				this.browseGrid.mark({ bank: at.bank, slot: at.slot });
			});
		} else if (isUserBank(at.bank)) {
			b.title = `${slotLabel(at.bank, at.slot)} is empty: save the current sound here`;
			b.querySelector(".pname").textContent = "Save here";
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
		if (!this._nameTouched) {
			nameInput.value = fromTemplate || !this.patchNameDisplay ? "" : this.patchNameDisplay.textContent;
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

	/** The Tags row of the main view: the picked tags as chips (types first,
	 * the leading one marked), then the automatic ones as text. */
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
			if (types.includes(tag)) s.style.setProperty("--cat", typeColor(tag));
			if (types.length > 1 && tag === types[0]) s.classList.add("lead");
			s.textContent = tag;
			box.appendChild(s);
		}
		if ((this.saveAuto || []).length) {
			const s = document.createElement("span");
			s.className = "save-auto";
			s.textContent = this.saveAuto.join(" ");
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
		const make = (facet, tag) => {
			const b = document.createElement("button");
			b.type = "button";
			b.textContent = tag;
			const on = this.saveTags.includes(tag);
			b.classList.toggle("on", on);
			if (facet === "type" && on && types.length > 1 && types[0] === tag) b.classList.add("lead");
			b.addEventListener("click", () => {
				this._tagsTouched = true;
				const i = this.saveTags.indexOf(tag);
				if (i >= 0) {
					this.saveTags.splice(i, 1);
				} else if (facet === "type") {
					const typesNow = this._saveTypes();
					if (typesNow.length >= maxTypes) {
						// full: the new one replaces the second, the leading type stays
						this.saveTags.splice(this.saveTags.indexOf(typesNow[typesNow.length - 1]), 1);
					}
					this.saveTags.push(tag);
				} else {
					this.saveTags.push(tag);
				}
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
				r.appendChild(l);
			});
			box.appendChild(r);
		};
		labels([[`Type: up to ${maxTypes}, the first one picked leads`, 1]]);
		box.appendChild(tagBand(this.vocab, "type", make));
		const plays = (this.vocab.behaviour || []).length;
		labels([["Sound", 1], ["Plays", GRID_COLUMNS - Math.ceil(plays / 2) + 1]]);
		box.appendChild(tagBand(this.vocab, "sound", make));
		const foot = document.createElement("div");
		foot.className = "save-foot";
		const hint = document.createElement("span");
		hint.className = "save-note" + (types.length === 0 ? " need" : "");
		hint.textContent = types.length === 0
			? "Pick a type to save."
			: types.length > 1
				? `${types[0]} leads: its colour and group in the patch list.`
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
			? "Tap an empty slot to save there (your patch stays where it is), or a patch to replace it."
			: "Tap an empty slot to save there, or a patch to replace it.";
	}

	/** A slot of the save dialog's grid. */
	_saveCell(b, p, at) {
		const label = slotLabel(at.bank, at.slot);
		if (!p) {
			b.querySelector(".pname").textContent = "Save here";
			b.classList.add("free");
			b.title = `Save the current sound in ${label}`;
			b.addEventListener("click", () => this._submitSave(null, null, false, at));
			return;
		}
		const types = (this.vocab && this.vocab.type) || [];
		b.style.setProperty("--cat", typeColor(types.includes((p.tags || [])[0]) ? p.tags[0] : ""));
		const loadedId = this.saveLoaded && this.saveLoaded.source === "user" ? this.saveLoaded.id : null;
		b.title = `Replace ${label} “${p.name}” with the current sound`;
		b.addEventListener("click", () => this._submitSave(p.id, p.name, p.id === loadedId));
		const del = document.createElement("span");
		del.className = "cell-del";
		del.setAttribute("role", "button");
		del.textContent = "✕";
		del.title = `Delete ${label} “${p.name}”`;
		del.addEventListener("click", async (ev) => {
			ev.stopPropagation();
			if (await modal.ask(`Delete your patch “${p.name}” in ${label}? This can't be undone.`, "Delete")) {
				// the server answers with a fresh list (stays in this view)
				socket.send("/command/savepatch", JSON.stringify({ action: "delete", overwrite: p.id }));
			}
		});
		b.appendChild(del);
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
		// types first, primary leading; the server normalises the rest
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

// the source facet's chips: where a patch comes from
const SOURCE_TAGS = { user: "User", factory: "Factory" };

// The filter shows one band of chips at a time, chosen by these tabs.
const FILTER_TABS = [
	{ key: "type", label: "Type", title: "What kind of sound", facets: ["type"] },
	{ key: "sound", label: "Sound", title: "How it sounds and how it plays", facets: ["character", "behaviour"] },
	{ key: "engine", label: "Engine", title: "Oscillator mode, Mono and Glide (set by the sound)", facets: ["auto"] },
	{ key: "source", label: "Source", title: "Your patches or the factory's", facets: ["source"] },
];

// Chips sit on one grid of GRID_COLUMNS columns and two rows, the same in
// the list filter and the save dialog, so a tag is always in the same spot.
// Type fills it row by row (7 + 7); the other facets stand in pairs, one
// above the other: opposites where there are some (Bright over Dark).
const GRID_COLUMNS = 7;
const PAIR_ORDER = {
	character: ["Bright", "Dark", "Clean", "Dirty", "Warm", "Metallic", "Airy", "Hollow"],
	behaviour: ["Punchy", "Slow", "Evolving", "Expressive"],
	auto: [...OSC_ENGINES.map((e) => e.name), "Mono", "Glide"],
};

/** The vocabulary of a facet in display order (unknown tags at the end). */
function displayOrder(vocab, facet) {
	const tags = vocab[facet] || [];
	const pref = PAIR_ORDER[facet];
	if (!pref) return tags;
	return [...pref.filter((t) => tags.includes(t)), ...tags.filter((t) => !pref.includes(t))];
}

/** One band of chips for a filter tab ("type", "sound", "engine", "source"),
 * placed on the shared grid. `make(facet, tag)` returns the chip element.
 * Sound puts Plays at the right edge; Engine puts Mono and Glide there;
 * Source stands User over Factory. */
function tagBand(vocab, key, make) {
	const band = document.createElement("div");
	band.className = `tag-band tag-band-${key}`;
	const chip = (facet, tag, col, row) => {
		const el = make(facet, tag);
		el.classList.add("tag");
		if (facet === "type") el.style.setProperty("--cat", typeColor(tag));
		el.style.gridColumn = String(col);
		el.style.gridRow = String(row);
		band.appendChild(el);
	};
	const pairs = (facet, tags, firstCol) => {
		tags.forEach((tag, i) => chip(facet, tag, firstCol + Math.floor(i / 2), 1 + (i % 2)));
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
		pairs("auto", engines, 1);
		const voice = tags.filter((t) => t === "Mono" || t === "Glide");
		pairs("auto", voice, right(voice.length));
	} else if (key === "source") {
		pairs("source", Object.values(SOURCE_TAGS), 1);
	}
	return band;
}

// engine tags before they were named as on the OSC page's Mode buttons:
// a filter saved by an older version still finds its patches
const OLD_ENGINE_TAGS = { BLEP: "VA", Wavetable: "Table" };

const FILTER_KEY = "synthpi.patchfilter";

/** The list filter of this browser (a view setting, not synth state). */
function loadFilter() {
	const f = { view: "list", tab: "type", type: [], character: [], behaviour: [], auto: [], source: [] };
	try {
		const s = JSON.parse(localStorage.getItem(FILTER_KEY));
		if (s && typeof s === "object") {
			if (["list", "banks"].includes(s.view)) f.view = s.view;
			// saved before Source was a facet: one string, Banks among them
			if (s.source === "banks") f.view = "banks";
			else if (SOURCE_TAGS[s.source]) s.source = [SOURCE_TAGS[s.source]];
			if (FILTER_TABS.some((t) => t.key === s.tab)) f.tab = s.tab;
			for (const k of FACETS) if (Array.isArray(s[k])) f[k] = s[k].filter((t) => typeof t === "string").map((t) => OLD_ENGINE_TAGS[t] || t);
		}
	} catch (_e) {
		// no storage (private mode, kiosk without profile): defaults
	}
	return f;
}

// the engine lock beside Randomize, kept like the filter
const LOCK_KEY = "synthpi.randomlock";

function loadFlag(key) {
	try {
		return localStorage.getItem(key) === "1";
	} catch (_e) {
		return false;
	}
}

function saveFlag(key, on) {
	try {
		localStorage.setItem(key, on ? "1" : "0");
	} catch (_e) {
		// not persisted, still works
	}
}

function saveFilter(f) {
	try {
		localStorage.setItem(FILTER_KEY, JSON.stringify(f));
	} catch (_e) {
		// not persisted, still works
	}
}

// Type tags get fixed colours, muted against the dark rows; none is the teal
// of the AMP page and the Out strip (--tint-4). Untagged patches stay grey.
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
