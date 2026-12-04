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
		// Tag filter of the patch list (PLAN.md §2a in patches/triage-2026-12-04.zip): source plus one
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

	/** Open the save dialog now (cached or "Loading…"), refresh in background.
	 * Until this open's reply arrives the cached info may name another patch
	 * as the loaded one, so "Save" (over it) waits for the reply. */
	openSave() {
		this._nameTouched = false;
		this._tagsTouched = false;
		this.saveFresh = false;
		this._showSaveView("main");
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
		this._wireSaveDialog();
		// both pages: Init and Randomize sit in the patch list's fixed header
		onClick("patch-init", () => {
			socket.send("/command/initpatch", 1);
			this.closeAll();
		});
		onClick("patch-prev", () => this.step(-1));
		onClick("patch-next", () => this.step(1));
		onClick("btn-init", async () => {
			if (await modal.ask("Start a new patch from scratch?", "Init patch")) {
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
			const btn = document.getElementById("patch-btn");
			if (!btn) return;
			const on = value === "1";
			btn.classList.toggle("modified", on);
			btn.title = on ? "Load a patch (the current sound is edited)" : "Load a patch";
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
		section("user", "Your patches", data.user);
		section("factory", "Factory patches", data.factory);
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
		document.getElementById("savebutton").addEventListener("click", () => this._submitSave());
		const nameInput = document.getElementById("savename");
		nameInput.addEventListener("input", () => {
			this._nameTouched = true;
			this._renderSaveActions();
		});
		nameInput.addEventListener("keydown", (e) => {
			if (e.key !== "Enter") return;
			e.preventDefault();
			// Enter does what the first button says
			const up = document.getElementById("saveupdate");
			(up.hidden ? document.getElementById("savebutton") : up).click();
		});
	}

	_showSaveView(view) {
		const w = this.saveWindow;
		w.dataset.view = view;
		w.querySelector(".save-title").textContent =
			view === "tags" ? "Tags" : view === "replace" ? "Save over another patch" : "Save patch";
		w.scrollTop = 0;
		if (view === "main") this._renderSaveSummary();
	}

	_renderSaveInfo(info) {
		if (info.tagvocabulary) this.vocab = info.tagvocabulary;
		if (!this._tagsTouched) this.saveTags = [...(info.selectedtags || [])];
		this.saveAuto = info.auto || [];
		this.saveLoaded = info.loaded || null;
		this._renderSaveTags();
		this._renderSaveSummary();

		// Pre-fill name input from current patch name display.
		const nameInput = document.getElementById("savename");
		// A late /saveinfo reply must not overwrite a name being typed.
		if (!this._nameTouched) {
			nameInput.value = this.patchNameDisplay ? this.patchNameDisplay.textContent : "";
		}
		this._renderSaveActions();
		this._renderReplaceList(info.existingPatches || []);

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
		const note = this.saveWindow.querySelector(".save-main .save-note");
		let text = "";
		if (!name) {
			text = "Type a name to save.";
		} else if (own) {
			text = name === loaded.name
				? `Save replaces your patch “${loaded.name}”.`
				: `Save replaces your patch “${loaded.name}” and renames it “${name}”.`;
		} else if (loaded && loaded.source === "factory") {
			text = `“${loaded.name}” is a factory patch and stays as it is. Your version is saved as a new patch.`;
		} else if (this.saveFresh || this.saveJSON !== null) {
			text = "This sound is not saved yet.";
		}
		note.textContent = text;
	}

	/** One line on the main view: the picked tags, then the automatic ones. */
	_renderSaveSummary() {
		const box = this.saveWindow.querySelector(".save-tagsummary");
		if (!box) return;
		box.textContent = "";
		const types = this._saveTypes();
		if (types.length === 0) {
			const s = document.createElement("span");
			s.className = "save-needtype";
			s.textContent = "A type is needed to save";
			box.appendChild(s);
		}
		// the row's action says what a tap does
		const edit = this.saveWindow.querySelector(".save-tagline-edit");
		if (edit) edit.textContent = types.length === 0 ? "Pick a type" : "Change";
		for (const tag of [...types, ...this.saveTags.filter((t) => !types.includes(t))]) {
			const s = document.createElement("span");
			s.className = "tag on";
			if (types.includes(tag)) s.style.setProperty("--cat", typeColor(tag));
			else s.classList.add("plain");
			s.textContent = tag;
			box.appendChild(s);
		}
		for (const tag of this.saveAuto || []) {
			const s = document.createElement("span");
			s.className = "tag fixed";
			s.textContent = tag;
			box.appendChild(s);
		}
	}

	/** The tag picker view; the automatic tags are only shown on the main view. */
	_renderSaveTags() {
		const box = this.saveWindow.querySelector(".save-tags");
		if (!box || !this.vocab) return;
		box.textContent = "";
		const maxTypes = this.vocab.maxtypes || 2;
		const types = this._saveTypes();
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
				if (facet === "type" && on && types.length > 1 && types[0] === tag) {
					b.insertAdjacentHTML("beforeend", '<span class="n">main</span>');
				}
				b.addEventListener("click", () => {
					this._tagsTouched = true;
					const i = this.saveTags.indexOf(tag);
					if (i >= 0) {
						this.saveTags.splice(i, 1);
					} else if (facet === "type") {
						const typesNow = this._saveTypes();
						if (typesNow.length >= maxTypes) {
							// full: the new one replaces the second, the main type stays
							this.saveTags.splice(this.saveTags.indexOf(typesNow[typesNow.length - 1]), 1);
						}
						this.saveTags.push(tag);
					} else {
						this.saveTags.push(tag);
					}
					this._renderSaveTags();
				});
				r.appendChild(b);
			}
			box.appendChild(r);
		};
		row("type", "Type");
		row("character", "Sound");
		row("behaviour", "Plays");
		const foot = document.createElement("div");
		foot.className = "save-tags-foot";
		const hint = document.createElement("span");
		hint.className = "save-note" + (types.length === 0 ? " need" : "");
		hint.textContent = types.length === 0
			? "Pick a type to save."
			: `Up to ${maxTypes} types; the first one picked is the main type (colour and group in the list).`;
		const done = document.createElement("button");
		done.type = "button";
		done.className = "save-primary";
		done.textContent = "Done";
		done.addEventListener("click", () => this._showSaveView("main"));
		foot.append(hint, done);
		box.appendChild(foot);
	}

	/** The user patches, to save over one of them, each with a delete button. */
	_renderReplaceList(patches) {
		const types = (this.vocab && this.vocab.type) || [];
		const existing = this.saveWindow.querySelector(".existing-patches");
		existing.textContent = "";
		const loadedId = this.saveLoaded && this.saveLoaded.source === "user" ? this.saveLoaded.id : null;
		let shown = 0;
		for (const v of patches) {
			if (v.id === loadedId) continue; // that's what "Save" does
			shown++;
			const type = types.includes((v.tags || [])[0]) ? v.tags[0] : "";
			const wrap = document.createElement("div");
			wrap.className = "patch-row";
			wrap.style.setProperty("--cat", typeColor(type));
			const overwrite = document.createElement("a");
			overwrite.href = "#";
			overwrite.className = "patch-entry overwrite";
			overwrite.innerHTML = `<span class="category">${escapeHtml(type)}</span><span class="pname">${escapeHtml(v.name)}</span>`;
			overwrite.addEventListener("click", (ev) => {
				ev.preventDefault();
				this._submitSave(v.id, v.name, false);
			});
			const del = document.createElement("a");
			del.href = "#";
			del.className = "patch-delete";
			del.textContent = "✕";
			del.title = `Delete patch ${v.name}`;
			del.addEventListener("click", async (ev) => {
				ev.preventDefault();
				ev.stopPropagation();
				if (await modal.ask(`Delete your patch “${v.name}”? This can't be undone.`, "Delete")) {
					// the server answers with a fresh list (stays in this view)
					socket.send("/command/savepatch", JSON.stringify({action: "delete", overwrite: v.id}));
				}
			});
			wrap.appendChild(overwrite);
			wrap.appendChild(del);
			existing.appendChild(wrap);
		}
		if (shown === 0) {
			existing.innerHTML = '<div class="empty"><em>No other patches of yours yet.</em></div>';
		}
		this.saveWindow.querySelector(".save-replace-open").hidden = shown === 0;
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

	/** Save as a new patch (no id), or over the user patch `overwriteId`
	 * (`overwriteName` is what it is called now: the server checks it). */
	async _submitSave(overwriteId, overwriteName, isLoaded) {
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
		socket.send("/command/savepatch", JSON.stringify({
			action: "save",
			name: name,
			tags: tags,
			overwrite: overwriteId,
			overwritename: overwriteName,
		}));
		this.closeAll();
	}
}

const FACETS = ["type", "character", "behaviour", "auto"];

// engine tags before they were named as on the OSC page's Mode buttons:
// a filter saved by an older version still finds its patches
const OLD_ENGINE_TAGS = { BLEP: "VA", Wavetable: "Table" };

const FILTER_KEY = "synthpi.patchfilter";

/** The list filter of this browser (a view setting, not synth state). */
function loadFilter() {
	const f = { source: "all", more: false, type: [], character: [], behaviour: [], auto: [] };
	try {
		const s = JSON.parse(localStorage.getItem(FILTER_KEY));
		if (s && typeof s === "object") {
			if (["all", "user", "factory"].includes(s.source)) f.source = s.source;
			f.more = !!s.more;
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
