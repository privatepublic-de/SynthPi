// Builds both UIs from layout.js: the Pi's fader pages (fader.html) and the
// desktop's rows (index.html). Same modules, names, order and mode rules;
// only the drawing differs.
//
// Pi: each page is a column grid; a module spans `span` columns as a subgrid
// with a header strip and one control per column (fader.css). Instanced
// modules (Filter 1 / 2) render every instance into one module, marked .sub
// with data-sub, and a header switch shows one at a time (fader.js
// initSegment). Faders are touch faders; envelopes and the filter pad can be
// switched to plain faders (view chip); envelope modules show the graph with
// its ADSR faders below.
// Desktop: the pages are rows (DESK_ROWS), instances sit side by side as
// modules of their own, faders are knobs (controls.js Rotary), envelopes are
// always graphs, and the matrix is a full grid.
// Mode rules become data-modes (fader.css hides what the current oscillator
// mode doesn't list) and ghost classes. The control classes are attached by
// fader.js afterwards.

import { PAGES, MATRIX } from "./layout.js";
import { PATHS } from "./matrix.js";

/** desktop rows: Pi pages, in tab order, side by side */
const DESK_ROWS = [["osc"], ["oscx"], ["oscexc"], ["add"], ["flt"], ["amp", "fx"], ["mod", "mtx"]];

let desk = false; // rendering for the desktop

const GHOST_CLASS = { va: "va-dim", split: "split-only", digital: "digital-only" };
const VIEW_ICON = {
	pad: '<svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16" rx="2"/><path d="M12 4 V20 M4 12 H20"/><circle cx="15" cy="9" r="2"/></svg>',
};

const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
const fill = (s, n) => (n === undefined ? s : String(s).replace(/\{n\}/g, n));

/** attribute string from [name, value] pairs; value true = bare attribute */
function attrs(pairs) {
	let out = "";
	for (const [k, v] of pairs) {
		if (v === undefined || v === null || v === false) continue;
		out += v === true ? ` ${k}` : ` ${k}="${esc(v)}"`;
	}
	return out;
}

/** class list + shared attributes for a control (modes, ghost, instance) */
function common(ctl, base, n) {
	const cls = [base];
	if (ctl.ghost) cls.push(GHOST_CLASS[ctl.ghost]);
	if (ctl.row === 2) cls.push("r2"); // second row of controls in its module
	if (n !== undefined) cls.push("sub");
	return [
		["class", cls.join(" ")],
		["data-sub", n !== undefined ? String(n) : undefined],
		["data-modes", ctl.modes ? ctl.modes.join(" ") : undefined],
	];
}

const gridCol = (col) => (col === undefined ? undefined : `grid-column: ${col}`);

function fader(ctl, n, path = ctl.path, label = ctl.label, col = ctl.col) {
	const labels = Object.entries(ctl.labels || {}).map(([mode, text]) => [`data-label-${mode}`, text]);
	return `<div${attrs([
		...common(ctl, desk ? "rotary" : "tf", n),
		["data-size", desk ? "small" : undefined],
		["style", gridCol(col)],
		["data-osc", fill(path, n)],
		["data-label", label],
		...labels,
		["data-bipolar", !!ctl.bipolar],
		["data-server-label", !!ctl.serverLabel],
		["data-mix", !!ctl.mix],
	])}></div>`;
}

function control(ctl, n) {
	switch (ctl.kind) {
		case "fader":
			return fader(ctl, n);
		case "select":
			return `<div${attrs([
				...common(ctl, "select vertical col", n),
				["style", gridCol(ctl.col)],
				["data-label", ctl.label],
				["data-osc", fill(ctl.path, n)],
				["data-list", ctl.options.join(",")],
				["data-step-floor", !!ctl.stepFloor],
			])}></div>`;
		case "stack":
			return `<div${attrs([...common(ctl, "col stack", n), ["style", gridCol(ctl.col)], ["data-label", ctl.label]])}>${ctl.items
				.map((it) => `<div class="toggle" data-osc="${esc(fill(it.path, n))}">${esc(it.label)}</div>`)
				.join("")}</div>`;
		case "envelope": {
			// graph over the four columns + the faders it replaces (envgraph.js)
			const graph = `<div${attrs([
				...common(ctl, "envgraph", n),
				["style", `grid-column: ${ctl.col} / span 4`],
				["data-paths", ctl.paths.map((p) => fill(p, n)).join(",")],
			])}></div>`;
			if (desk) return graph; // the desktop always shows the graph
			const plain = { modes: ctl.modes, ghost: ctl.ghost };
			const faders = ctl.paths.map((p, i) => fader(plain, n, p, ctl.labels[i], ctl.col + i));
			return graph + faders.join("");
		}
		case "pad":
			// XY pad over the full width, a row of horizontal faders below
			// (fader-pads.js), shown instead of the module's vertical faders;
			// the desktop shows the module's knobs
			if (desk) return "";
			return (
				`<div${attrs([...common(ctl, "padcol", n), ["style", gridCol(ctl.col)]])}>` +
				`<div${attrs([
					["class", "xypad"],
					["data-x", fill(ctl.x, n)],
					["data-y", fill(ctl.y, n)],
					["data-type", ctl.type ? fill(ctl.type, n) : undefined],
					["data-xlabel", ctl.xlabel],
					["data-ylabel", ctl.ylabel],
				])}></div>` +
				`<div class="pad-faders">${ctl.faders
					.map((f) => `<div class="tf horiz" data-osc="${esc(fill(f.path, n))}" data-label="${esc(f.label)}"></div>`)
					.join("")}</div></div>`
			);
		default:
			console.error(`layout-render: control kind "${ctl.kind}" not placed`, ctl);
			return "";
	}
}

function headerItem(item, mod, n) {
	const sub = n !== undefined ? [["data-sub", String(n)]] : [];
	const subCls = n !== undefined ? " sub" : "";
	switch (item.kind) {
		case "toggle":
			return `<div${attrs([
				["class", "toggle chip" + subCls], ...sub,
				["data-osc", fill(item.path, n)],
				["title", item.tip],
				["data-modes", item.modes ? item.modes.join(" ") : undefined],
			])}>${esc(item.label)}</div>`;
		case "pick":
			return `<div${attrs([["class", "pick chip"], ["data-osc", item.path], ["data-list", item.options.join(",")], ["title", item.tip]])}></div>`;
		case "modbtn":
			return `<button class="chip modbtn" type="button" data-mod-osc="${item.osc}" title="What the matrix modulates in OSC ${item.osc}">Mod</button>`;
		case "segselect":
			return `<div${attrs([["class", "select seg-select"], ["data-osc", item.path], ["data-list", item.options.join(",")]])}></div>`;
		case "view":
			if (desk) return "";
			return `<div class="chip envview" title="${esc(mod.view.title)}">${VIEW_ICON[mod.view.kind]}</div>`;
		case "switch":
			if (desk) return "";
			return `<div class="seg" data-group="${esc(mod.switch)}">${mod.instances
				.map((i) => `<button data-sub="${i}" data-on="${esc(fill(item.onPath, i))}">${i}<span class="dot"></span></button>`)
				.join("")}</div>`;
		default:
			console.error(`layout-render: header item kind "${item.kind}" not placed`, item);
			return "";
	}
}

/** header items: instanced ones ({n} in the path) once per instance.
 * Desktop (one module per instance, `inst`): that instance's items, and
 * shared ones (routing) on the first instance only. */
function headerItems(items, mod, inst) {
	return items
		.map((item) => {
			const own = item.path && item.path.includes("{n}");
			if (inst !== undefined) {
				if (own) return headerItem({ ...item, path: fill(item.path, inst) }, mod);
				return inst === mod.instances[0] ? headerItem(item, mod) : "";
			}
			return mod.instances && own ? mod.instances.map((n) => headerItem(item, mod, n)).join("") : headerItem(item, mod);
		})
		.join("");
}

function titles(mod, inst) {
	if (mod.title === null) return "";
	if (inst !== undefined) {
		const t = mod.title.includes("{n}") ? fill(mod.title, inst) : `${mod.title} ${inst}`;
		return `<span class="t">${esc(t)}</span>`;
	}
	if (mod.instances && mod.title.includes("{n}")) {
		return mod.instances.map((n) => `<span class="t sub" data-sub="${n}">${esc(fill(mod.title, n))}</span>`).join("");
	}
	if (mod.titles) {
		// per-mode titles: the plain one for every mode without its own
		const own = Object.keys(mod.titles);
		const rest = ["blep", "wt", "add", "exc"].filter((m) => !own.includes(m));
		let html = `<span class="t" data-modes="${rest.join(" ")}">${esc(mod.title)}</span>`;
		for (const [m, t] of Object.entries(mod.titles)) {
			html += `<span${attrs([["class", "t"], ["data-modes", m], ["title", mod.titleTips?.[m]]])}>${esc(t)}</span>`;
		}
		return html;
	}
	return `<span class="t">${esc(mod.title)}</span>`;
}

/** Pi grid placement of a module: its own `piRow` / `piCol`, else its (desktop) row */
function gridPlace(mod) {
	if (desk) return "";
	const r = mod.piRow ?? mod.row;
	return (r ? `; grid-row: ${r}` : "") + (mod.piCol ? `; grid-column: ${mod.piCol}` : "");
}

function module(mod, inst) {
	const cls = ["mod"];
	if (mod.scope) cls.push("has-scope");
	if (mod.core) cls.push("core");
	if (mod.span === 1) cls.push("one-col"); // title centred over its one column
	if (mod.header === false) cls.push("headless");
	if (mod.controls.some((c) => c.row === 2)) cls.push("two-rows");
	if (mod.ghost) cls.push(GHOST_CLASS[mod.ghost]);
	// envelopes: always the graph; on the Pi with its ADSR faders below
	if (mod.controls.some((c) => c.kind === "envelope")) cls.push("graph-view", ...(desk ? [] : ["has-env"]));
	const header = mod.header || [];
	const left = header.filter((h) => h.left);
	const right = header.filter((h) => !h.left);
	const untitled = mod.title === null;
	const head = mod.header === false ? "" :
		`<header${untitled ? ' class="untitled"' : ""}>` +
		titles(mod, inst) +
		headerItems(left, mod, inst) +
		(untitled ? "" : '<span class="sp"></span>') +
		headerItems(right, mod, inst) +
		"</header>";
	const scope = mod.scope ? `<div class="scope"><canvas data-scope="${mod.scope}"></canvas></div>` : "";
	const body = mod.controls
		.map((ctl) => {
			if (inst !== undefined) return control(fillCtl(ctl, inst));
			return mod.instances ? mod.instances.map((n) => control(ctl, n)).join("") : control(ctl);
		})
		.join("");
	return `<div${attrs([
		["class", cls.join(" ")],
		// Pi: the row of a multi-row page (the desktop gives each row its own .drow)
		["style", `--span: ${mod.span}${gridPlace(mod)}` + (mod.inner && !desk ? `; grid-template-columns: repeat(${mod.inner}, minmax(0, 1fr))` : "")],
		["data-envmod", desk ? undefined : mod.view?.id],
	])}>${head}${scope}${body}</div>`;
}

/** a control with its instance number filled into every path */
function fillCtl(ctl, n) {
	const out = { ...ctl };
	for (const k of ["path", "x", "y", "type"]) if (out[k]) out[k] = fill(out[k], n);
	if (out.paths) out.paths = out.paths.map((p) => fill(p, n));
	if (out.items) out.items = out.items.map((it) => ({ ...it, path: fill(it.path, n) }));
	if (out.faders) out.faders = out.faders.map((f) => ({ ...f, path: fill(f.path, n) }));
	return out;
}

function page(p) {
	let style = `grid-template-columns: repeat(${p.cols}, minmax(0, 1fr))`;
	if (p.piRows) style += `; grid-template-rows: ${p.piRows}`;
	else if (p.rows) style += `; grid-template-rows: repeat(${p.rows}, minmax(0, 1fr))`;
	const body = p.matrix ? '<div class="sources seg" data-group="mtx"></div>' : p.modules.map((m) => module(m)).join("");
	return `<section${attrs([
		["class", `page ${p.tint}${p.matrix ? " mtx" : ""}${p.rows ? " rows" : ""}`],
		["data-page", p.id],
		["data-modes", p.modes ? p.modes.join(" ") : undefined],
		["style", style],
	])}>${body}</section>`;
}

/** Pi: page tabs into `nav`, pages into `main` before `before` (the Out strip). */
export function buildFaderPages(nav, main, before) {
	desk = false;
	nav.innerHTML = PAGES.map(
		(p) => `<button${attrs([["data-page", p.id], ["class", p.tint], ["data-modes", p.modes ? p.modes.join(" ") : undefined]])}>${esc(p.tab)}</button>`,
	).join("");
	before.insertAdjacentHTML("beforebegin", PAGES.map(page).join(""));
}

/** Desktop matrix: one module, a grid of small knobs, sources × targets in
 * the Pi's groups (group titles over their targets). */
function deskMatrix() {
	const cols = MATRIX.groups.flatMap(([, targets]) => targets);
	let html = '<div class="mtxgrid"><span></span>';
	for (const [title, targets, titles] of MATRIX.groups) {
		html += `<span${attrs([
			["class", "mtx-group"],
			["style", `grid-column: span ${targets.length}`],
			["data-title", title],
			["data-title-add", titles?.add],
			["data-title-exc", titles?.exc],
		])}>${esc(title)}</span>`;
	}
	html += "<span></span>";
	for (const [c, label] of cols) html += `<span class="mtx-target" data-mtx-col="${c}" data-label="${esc(label)}">${esc(label)}</span>`;
	MATRIX.sources.forEach((src, r) => {
		html += `<span class="mtx-source">${esc(src)}</span>`;
		for (const [c, label] of cols) {
			const path = PATHS[r][c];
			html += path
				? `<div class="rotary" data-size="tiny" data-bipolar data-osc="${esc(path)}" data-mtx-col="${c}" data-src="${esc(src)}" data-target="${esc(label)}" title="${esc(`${src} → ${label}`)}"></div>`
				: '<span class="mtx-na"></span>';
		}
	});
	return `<div class="mod catv mtxmod" style="--span: 1"><header><span class="t">Matrix</span></header>${html}</div></div>`;
}

/** Desktop: rows of modules (Pi pages side by side) into `container`. */
export function buildDeskRows(container) {
	desk = true;
	const byId = Object.fromEntries(PAGES.map((p) => [p.id, p]));
	// a two-row page (additive OSC) becomes one desktop row per page row
	const split = (ids) => {
		const p = ids.length === 1 && byId[ids[0]];
		if (!p?.rows) return [{ ids }];
		return Array.from({ length: p.rows }, (_, r) => ({ ids, row: r + 1 }));
	};
	container.innerHTML = DESK_ROWS.flatMap(split).map(({ ids, row }) => {
		const tracks = []; // column sizes: knob pages share the width, the matrix is fixed
		const mods = ids
			.map((id) => {
				const p = byId[id];
				if (p.matrix) {
					tracks.push("auto"); // the grid's own width (desk.css)
					return `<div class="dpage ${p.tint}" style="display: contents">${deskMatrix()}</div>`;
				}
				// instanced modules side by side, a run of them per instance:
				// Filter 1, Filter 1 env, Filter 2, ...; LFO 1, LFO 2, Env 1, Env 2
				const list = [];
				const mods = row ? p.modules.filter((m) => m.row === row) : p.modules;
				for (let i = 0; i < mods.length; ) {
					if (!mods[i].instances) {
						list.push(module(mods[i++]));
						continue;
					}
					let j = i;
					while (j < mods.length && mods[j].instances) j++;
					for (const n of mods[i].instances) for (const m of mods.slice(i, j)) list.push(module(m, n));
					i = j;
				}
				let cols = 0;
				for (const m of mods) cols += m.span * (m.instances ? m.instances.length : 1);
				tracks.push(`repeat(${cols}, minmax(0, 1fr))`);
				return `<div class="dpage ${p.tint}" style="display: contents">${list.join("")}</div>`;
			})
			.join("");
		// a row of mode-bound pages (ADD) shows only in those modes
		const modes = ids.length === 1 ? byId[ids[0]].modes : undefined;
		return `<section${attrs([
			["class", "drow"],
			["data-page", ids.join(" ")],
			["data-modes", modes ? modes.join(" ") : undefined],
			["style", `grid-template-columns: ${tracks.join(" ")}`],
		])}>${mods}</section>`;
	}).join("");
	desk = false;
}
