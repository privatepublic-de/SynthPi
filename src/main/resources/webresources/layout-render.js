// Builds both UIs from layout.js: the same pages, modules and controls.
//
// Each page is a column grid; a module spans `span` columns as a subgrid
// with a header strip and one control per column (fader.css). Instanced
// modules (Filter 1 / 2) render every instance into one module, marked .sub
// with data-sub, and a header switch shows one at a time (fader.js
// initSegment). Faders are touch faders; envelopes and the filter pad can be
// switched to plain faders (view chip); envelope modules show the graph with
// its ADSR faders below.
// Pi (fader.html): one page at a time, chosen by the top bar's tabs.
// Desktop (index.html): the same pages in two panes side by side, each with
// its own tabs (fader.js initTabs); nothing is drawn differently.
// An oscillator's block (layout.js parts) is a module with modules inside:
// one per engine and the ones beside it; fader.js wireOscBlocks shows those
// of its engine and, beside them, those of the selected oscillator. Inactive
// controls get ghost classes. The control classes are attached by fader.js
// afterwards.

import { ENGINE_PATHS, OSC_ENGINES, PAGES, hiddenEngines } from "./layout.js";

const GHOST_CLASS = { split: "split-only", digital: "digital-only", flanger: "flanger-only", lpg: "lpg-only", unison: "unison-only", spread: "spread-only", osc1: "osc1-only", osc2: "osc2-only" };
// what an inactive (ghost) fader shows in its empty track
const GHOST_WHY = { split: "Off in Serial routing", digital: "Digital only", flanger: "Flanger only", lpg: "Off in VCA mode", unison: "Needs Unison", spread: "Off in Serial routing", osc1: "OSC 1 is off", osc2: "OSC 2 is off" };
const VIEW_ICON = {
	pad: '<svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16" rx="2"/><path d="M12 4 V20 M4 12 H20"/><circle cx="15" cy="9" r="2"/></svg>',
};

const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");
// "{n}" = the instance; "{/n}" = "/n", nothing for the first (Env 1 / 2 paths)
const fill = (s, n) => (n === undefined ? s : String(s).replace(/\{n\}/g, n).replace(/\{\/n\}/g, String(n) === "1" ? "" : `/${n}`));

/** attribute string from [name, value] pairs; value true = bare attribute */
function attrs(pairs) {
	let out = "";
	for (const [k, v] of pairs) {
		if (v === undefined || v === null || v === false) continue;
		out += v === true ? ` ${k}` : ` ${k}="${esc(v)}"`;
	}
	return out;
}

/** class list + shared attributes for a control (ghost, instance) */
function common(ctl, base, n) {
	const cls = [base];
	if (ctl.ghost) cls.push(GHOST_CLASS[ctl.ghost]);
	if (ctl.only) cls.push(`only-${ctl.only}`); // shares its place with another
	if (ctl.row === 2) cls.push("r2"); // second row of controls in its module
	if (ctl.tall) cls.push("tall"); // both rows
	if (ctl.under) cls.push("under"); // a short fader under the column's switches
	if (n !== undefined) cls.push("sub");
	return [
		["class", cls.join(" ")],
		["data-sub", n !== undefined ? String(n) : undefined],
	];
}

// a control's slot target codes (layout.js MT, oscTarget): a code, a list
// of codes (the Semi faders: Pitch and its own), or one per instance ({ 1: 6, 2: 7 })
const mtxCol = (m, n) => (m === undefined ? undefined : Array.isArray(m) ? m.join(" ") : String(typeof m === "object" ? m[n] : m));

const gridCol = (col) => (col === undefined ? "" : `grid-column: ${col}`);

function fader(ctl, n, path = ctl.path, label = ctl.label, col = ctl.col) {
	return `<div${attrs([
		...common(ctl, "tf", n),
		["style", gridCol(col)],
		["data-osc", fill(path, n)],
		["data-label", label],
		["data-bipolar", !!ctl.bipolar],
		["data-server-label", !!ctl.serverLabel],
		["data-mix", !!ctl.mix],
		["data-cents", !!ctl.cents],
		["data-zones", ctl.zones ? ctl.zones.map(([name, from]) => `${name}:${from}`).join(",") : undefined],
		["data-steps", ctl.steps ? String(ctl.steps) : undefined],
		["data-cap-glyphs", typeof ctl.glyphs === "string" ? ctl.glyphs : undefined],
		["data-rest", ctl.rest ? String(ctl.rest) : undefined],
		["data-why", ctl.ghost ? GHOST_WHY[ctl.ghost] : undefined],
		["data-idle-on", ctl.idleOn ? fill(ctl.idleOn, n) : undefined],
		["data-idle-when-on", !!ctl.idleWhenOn],
		["data-mtx", mtxCol(ctl.mod, n)],
		// a name that follows another parameter's steps (Modal's exciter control)
		["data-name-by", ctl.nameBy ? fill(ctl.nameBy.path, n) : undefined],
		["data-names", ctl.nameBy ? ctl.nameBy.names.join(",") : undefined],
	])}></div>`;
}

function control(ctl, n) {
	switch (ctl.kind) {
		case "fader":
			return fader(ctl, n);
		case "select":
			// strip: the options in a row of glyphs in one dark well, over
			// every column of the module (the Sub's Wave)
			return `<div${attrs([
				...common(ctl, ctl.strip ? "select strip" : "select vertical col", n),
				["style", gridCol(ctl.col)],
				["data-glyphs", !!(ctl.strip || ctl.glyphs)],
				["data-label", ctl.hideLabel ? undefined : ctl.label],
				["aria-label", ctl.hideLabel ? ctl.label : undefined],
				["data-osc", fill(ctl.path, n)],
				["data-list", ctl.options.join(",")],
				["data-step-floor", !!ctl.stepFloor],
				["data-step-cut", !!ctl.stepCut],
			])}>${ctl.lead ? switches(ctl.lead, n, "lead") : ""}${ctl.foot ? switches(ctl.foot, n) : ""}</div>`;
		case "routing":
			// the options in a row over the signal-flow drawing (routing.js)
			return `<div${attrs([...common(ctl, "col routing", n), ["style", gridCol(ctl.col)], ["data-label", ctl.label]])}><div${attrs([
				["class", "select routing-opts"],
				["data-osc", fill(ctl.path, n)],
				["data-list", ctl.options.join(",")],
			])}></div><div class="routing-flow"></div></div>`;
		case "drivecurve":
			// the Drive's transfer curve (drive-curve.js)
			return `<div${attrs([...common(ctl, "col drivecol", n), ["style", gridCol(ctl.col)], ["data-label", ctl.label]])}><div class="drive-curve" title="Level in (left to right) against level out; the dashed line is the signal unchanged"></div></div>`;
		case "stack":
			return `<div${attrs([...common(ctl, "col stack", n), ["style", gridCol(ctl.col)], ["data-label", ctl.label]])}>${
				switches(ctl.items, n)
			}</div>`;
		case "steps":
			// the Turing machine's line (turing.js)
			return `<div${attrs([...common(ctl, "view tm-steps", n), ["style", gridCol(ctl.col)], ["title", "The Turing machine's steps, the one played now lit"], ["aria-hidden", "true"]])}></div>`;
		case "lfoview":
			// LFO n's shape and where it is now (lfoview.js)
			return `<div${attrs([...common(ctl, "view lfo-live", n), ["style", gridCol(ctl.col)], ["data-lfo", n], ["title", `LFO ${n} now, as it moves pitch and cutoff: a dot for each note, the newest bright`], ["aria-hidden", "true"]])}><div><svg viewBox="0 0 100 100" preserveAspectRatio="none"><path/></svg></div></div>`;
		case "envelope": {
			// graph over its faders' columns + the faders (envgraph.js), Delay first,
			// its switches as lamps in the graph's corner
			const chips = ctl.chips ? lamps(ctl.chips, n, "env-chips") : "";
			const graph = `<div${attrs([
				...common(ctl, "envgraph", n),
				["style", `grid-column: ${ctl.col} / span ${ctl.delay ? 5 : 4}`],
				["data-paths", ctl.paths.map((p) => fill(p, n)).join(",")],
				["data-loop", ctl.loop ? fill(ctl.loop, n) : undefined],
				["data-delay", ctl.delay ? fill(ctl.delay, n) : undefined],
				["data-oneshot", ctl.oneShot ? fill(ctl.oneShot, n) : undefined],
				["data-strike", ctl.strike ? fill(ctl.strike, n) : undefined],
			])}>${chips}</div>`;
			// a looping envelope has no sustain (EnvADSR): its fader dims
			const unused = (i) => (ctl.loop && i === 2 ? { idleOn: ctl.loop, idleWhenOn: true } : {});
			const faders = ctl.paths.map((p, i) => fader({ ghost: ctl.ghost, mod: ctl.mods?.[i], ...unused(i) }, n, p, ctl.labels[i], ctl.col + i + (ctl.delay ? 1 : 0)));
			if (ctl.delay) faders.unshift(fader({ ghost: ctl.ghost }, n, ctl.delay, "Delay", ctl.col));
			return graph + faders.join("");
		}
		case "pad":
			// XY pad (fader-pads.js), over the module's faders (filter) or with
			// a row of short faders of its own, shown instead of them (additive)
			return (
				`<div${attrs([...common(ctl, "padcol", n), ["style", gridCol(ctl.col)]])}>` +
				`<div${attrs([
					["class", "xypad"],
					["data-x", fill(ctl.x, n)],
					["data-y", fill(ctl.y, n)],
					["data-type", ctl.type ? fill(ctl.type, n) : undefined],
					["data-spectrum", ctl.spectrum],
					["data-xlabel", ctl.xlabel],
					["data-ylabel", ctl.ylabel],
					["data-xmtx", mtxCol(ctl.xmod, n)],
					["data-ymtx", mtxCol(ctl.ymod, n)],
				])}></div>` +
				(!ctl.faders ? "" : `<div class="pad-faders vert">${ctl.faders
					.map((f) => `<div${attrs([["class", "tf"], ["data-osc", fill(f.path, n)], ["data-label", f.label], ["data-bipolar", !!f.bipolar], ["data-mtx", mtxCol(f.mod, n)]])}></div>`)
					.join("")}</div>`) +
				"</div>"
			);
		default:
			console.error(`layout-render: control kind "${ctl.kind}" not placed`, ctl);
			return "";
	}
}

/** switches in a column (over or under a select's options, a stack): the
 * name over a slide switch */
function switches(items, n, cls = "") {
	return `<div class="switches${cls ? ` ${cls}` : ""}">${items
		.map((it) => `<div${attrs([["class", `toggle sw${it.only ? ` only-${it.only}` : ""}`], ...switchAttrs(it, n), ["aria-label", it.label]])}>${switchName(it, n)}<span class="sw-track"></span></div>`)
		.join("")}</div>`;
}

/** a switch's name; of a matrix target the pill that opens its routings (as a pad's axis names) */
const switchName = (it, n) =>
	it.mod === undefined ? `<span class="sw-name">${esc(it.label)}</span>` : `<span${attrs([["class", "sw-name"], ["data-mtx", mtxCol(it.mod, n)]])}><b>${esc(it.label)}</b></span>`;

/** switches on a display (the envelope graph's corner) or in a header: lamp
 * chips in one dark well; extra = attributes of the well (an instance's data-sub) */
function lamps(items, n, cls = "", extra = []) {
	return `<div${attrs([["class", "lamps" + (cls ? ` ${cls}` : "") + (extra.length ? " sub" : "")], ...extra])}>${items
		.map((it) => chip(it, n))
		.join("")}</div>`;
}

/** an on/off lamp chip */
function chip(item, n) {
	return `<div${attrs([["class", "toggle chip"], ...switchAttrs(item, n)])}>${esc(item.label)}</div>`;
}

const switchAttrs = (item, n) => [
	["data-osc", fill(item.path, n)],
	["title", item.tip],
	["data-idle-on", item.idleOn ? fill(item.idleOn, n) : undefined],
	["data-idle-when-on", !!item.idleWhenOn],
];

function headerItem(item, mod, n) {
	switch (item.kind) {
		case "toggle":
			return lamps([item], n, "", n !== undefined ? [["data-sub", String(n)]] : []);
		case "pick":
			return `<div${attrs([["class", "pick chip"], ["data-osc", item.path], ["data-list", item.options.join(",")], ["title", item.tip]])}></div>`;
		case "segselect":
			return `<div${attrs([["class", "select seg-select"], ["data-osc", item.path], ["data-list", item.options.join(",")]])}></div>`;
		case "view":
			return `<div${attrs([["class", "chip envview"], ["data-view", (item.view ?? mod.view).id], ["data-for-engine", item.engine], ["title", (item.view ?? mod.view).title]])}>${VIEW_ICON[(item.view ?? mod.view).kind]}</div>`;
		case "switch":
			// tabs that stand in for the module's title: "Filter 1",
			// "Filter 2", drawn like the MTX source tabs. A matrix source
			// (LFO) has its count badge after its name (modsources.js);
			// an instance that can be off (filter) dims its name while off,
			// with no lamp: its one switch is the On lamp in the module
			return `<div class="seg itabs" role="tablist" data-group="${esc(mod.switch)}">${mod.instances
				.map((i) =>
					item.mod
						? `<button role="tab" data-sub="${i}" data-mod-src="${esc(fill(item.mod, i))}">${esc(mod.title)} ${i}<span class="mc">0</span></button>`
						: `<button role="tab" data-sub="${i}" data-on="${esc(fill(item.onPath, i))}">${esc(mod.title)} ${i}</button>`,
				)
				.join("")}</div>`;
		default:
			console.error(`layout-render: header item kind "${item.kind}" not placed`, item);
			return "";
	}
}

/** header items: instanced ones ({n} in the path) once per instance */
function headerItems(items, mod) {
	return items
		.map((item) => {
			const own = item.path && item.path.includes("{n}");
			return mod.instances && own ? mod.instances.map((n) => headerItem(item, mod, n)).join("") : headerItem(item, mod);
		})
		.join("");
}

function titles(mod) {
	if (mod.title === null) return "";
	if (mod.instances && mod.title.includes("{n}")) {
		return mod.instances.map((n) => `<span class="t sub" data-sub="${n}">${esc(fill(mod.title, n))}</span>`).join("");
	}
	// a matrix source (Turing): the title takes the count badge and opens its routing sheet on a tap
	// one caption per column (a side module whose columns do different jobs)
	if (Array.isArray(mod.title)) return mod.title.map((t) => `<span class="t">${esc(t)}</span>`).join("");
	if (mod.modSource) return `<button type="button" class="t modsrc" data-mod-src="${esc(mod.modSource)}">${esc(mod.title)}<span class="mc">0</span></button>`;
	return `<span class="t">${esc(mod.title)}${mod.shared ? '<span class="both"> 1+2</span>' : ""}</span>`;
}

/** grid placement of a module: its own `piRow` / `piCol`, else its row */
function gridPlace(mod) {
	const r = mod.piRow ?? mod.row;
	return (r ? `; grid-row: ${r}` : "") + (mod.piCol ? `; grid-column: ${mod.piCol}` : "");
}

/** an oscillator's block: its number as a badge and its engine's name as
 * the title (a tap on either selects the block; on the selected one the
 * engine opens its drop-down, fader.js wireOscBlocks), its tuning while
 * its Tune faders are away, then its modules */
function block(mod) {
	const n = mod.osc;
	return `<div${attrs([["class", "mod oscblock"], ["data-mod", mod.id], ["data-osc-n", n]])}>` +
		`<header><button type="button" class="oscname" title="Select ${esc(mod.title)}: shows what belongs to it" aria-label="${esc(mod.title)}">${n}</button>` +
		`<div${attrs([["class", "pick enginepick"], ["data-osc", ENGINE_PATHS[n]], ["data-list", OSC_ENGINES.map((e) => e.name).join(",")], ["data-hide", hiddenEngines(n).join(",") || undefined], ["data-stay", true], ["data-name", `${mod.title} engine`]])}></div>` +
		`<span class="tuneval" title="${esc(mod.title)} tuning"></span>` +
		`<span class="sp"></span>${headerItems(mod.header, mod)}</header>` +
		mod.parts.map((m) => module(m, m.side ? "part side" : "part")).join("") +
		"</div>";
}

function module(mod, role) {
	if (mod.parts) return block(mod);
	const cls = ["mod"];
	if (role) cls.push(role);
	if (mod.picture) cls.push("has-picture");
	else if (mod.scope) cls.push("has-scope");
	if (mod.inner) cls.push("inner");
	if (mod.span === 1) cls.push("one-col"); // title centred over its one column
	if (mod.header === false) cls.push("headless");
	if (mod.controls.some((c) => c.row === 2)) cls.push("two-rows");
	if (mod.controls.some((c) => c.under)) cls.push("has-under");
	if (mod.controls.some((c) => c.strip)) cls.push("has-strip");
	if (mod.ghost) cls.push(GHOST_CLASS[mod.ghost]);
	// envelopes: always the graph; on the Pi with its ADSR faders below
	if (mod.controls.some((c) => c.kind === "envelope")) cls.push("graph-view", "has-env");
	const header = mod.header || [];
	const left = header.filter((h) => h.left);
	const right = header.filter((h) => !h.left);
	const untitled = mod.title === null;
	const tabbed = header.some((h) => h.kind === "switch"); // the tabs are the title
	const head = mod.header === false ? "" :
		`<header${untitled ? ' class="untitled"' : tabbed ? ' class="tabbed"' : Array.isArray(mod.title) ? ' class="percol"' : ""}>` +
		(tabbed ? "" : titles(mod)) +
		headerItems(left, mod) +
		(untitled ? "" : '<span class="sp"></span>') +
		headerItems(right, mod) +
		"</header>";
	// Granular: the display is the sample's button, its name in the corner (samples.js)
	const pick = mod.samplePick ? `<button type="button" class="samplepick" data-sample-osc="${mod.scope}" aria-haspopup="dialog"><span class="sp-name"></span><span class="caret">▾</span></button>` : "";
	const scope = mod.scope ? `<div class="scope"><canvas${attrs([["data-scope", mod.scope], ["data-picture", mod.picture]])}></canvas>${pick}</div>` : "";
	const body = mod.controls
		.map((ctl) => {
			return mod.instances ? mod.instances.map((n) => control(ctl, n)).join("") : control(ctl);
		})
		.join("");
	return `<div${attrs([
		["class", cls.join(" ")],
		["style", `--span: ${mod.span}${gridPlace(mod)}` + (mod.inner ? `; --inner: ${mod.inner}` : "")],
		["data-mod", mod.id],
		["data-engine", mod.engine],
		["data-source", mod.source],
		["data-switch", mod.switch],
		["data-envmod", mod.view?.id],
		["data-off", mod.off],
	])}>${head}${scope}${body}</div>`;
}

function page(p) {
	let style = p.matrix ? "" : `grid-template-columns: ${p.piCols || "repeat(" + p.cols + ", minmax(0, 1fr))"}`;
	if (p.piRows) style += `; grid-template-rows: ${p.piRows}`;
	else if (p.rows) style += `; grid-template-rows: repeat(${p.rows}, minmax(0, 1fr))`;
	const body = p.matrix ? "" : p.modules.map((m) => module(m)).join("");
	return `<section${attrs([
		// has-core: a page with a selected block (the oscillators'); its other
		// modules step back (fader.css .mod.core)
		["class", `page ${p.tint}${p.matrix ? " mtx" : ""}${p.rows ? " rows" : ""}${p.modules.some((m) => m.parts) ? " has-core" : ""}`],
		["data-page", p.id],
		["style", style],
	])}>${body}</section>`;
}

const tabs = () =>
	PAGES.map(
		(p) => `<button${attrs([["data-page", p.id], ["class", p.tint]])}>${esc(p.tab)}</button>`,
	).join("");

/** Pi: page tabs into `nav`, pages into `main` before `before` (the Out strip). */
export function buildFaderPages(nav, main, before) {
	nav.innerHTML = tabs();
	before.insertAdjacentHTML("beforebegin", PAGES.map(page).join(""));
}

/** Desktop: `count` panes, each with a title, the page tabs and a body, into
 * `container`; the pages go into the first pane (fader.js initTabs moves
 * each into the pane that shows it). */
export function buildDeskPanes(container, count) {
	let html = "";
	for (let i = 0; i < count; i++) html += `<div class="pane" data-pane="${i}"><h2 class="pane-title" hidden><span></span></h2><nav class="tabs">${tabs()}</nav><div class="pane-body"></div></div>`;
	container.insertAdjacentHTML("afterbegin", html);
	container.querySelector(".pane-body").innerHTML = PAGES.map(page).join("");
}
