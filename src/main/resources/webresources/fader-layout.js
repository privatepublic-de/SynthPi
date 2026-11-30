// Builds the fader UI's pages (fader.html) from layout.js.
//
// Each page is a column grid; a module spans `span` columns as a subgrid with
// a header strip and one control per column (fader.css). Instanced modules
// (Filter 1 / 2) render every instance into one module, marked .sub with
// data-sub, and a header switch shows one at a time (fader.js initSegment).
// Mode rules become data-modes (fader.css hides what the current oscillator
// mode doesn't list) and ghost classes. The control classes (TouchFader,
// Select, Toggle, ...) are attached by fader.js afterwards, as before.

import { PAGES } from "./layout.js";

const GHOST_CLASS = { va: "va-dim", parallel: "parallel-only", digital: "digital-only" };
const VIEW_ICON = {
	pad: '<svg viewBox="0 0 24 24"><rect x="4" y="4" width="16" height="16" rx="2"/><path d="M12 4 V20 M4 12 H20"/><circle cx="15" cy="9" r="2"/></svg>',
	graph: '<svg viewBox="0 0 24 24"><path d="M3 19 L8 5 L12 12 H17 L21 19"/></svg>',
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
		...common(ctl, "tf", n),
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
			const plain = { modes: ctl.modes, ghost: ctl.ghost };
			const faders = ctl.paths.map((p, i) => fader(plain, n, p, ctl.labels[i], ctl.col + i));
			return graph + faders.join("");
		}
		case "pad":
			// XY pad + compact knobs, shown instead of the faders (fader-pads.js)
			return (
				`<div${attrs([
					...common(ctl, "xypad", n),
					["style", gridCol(ctl.col)],
					["data-x", fill(ctl.x, n)],
					["data-y", fill(ctl.y, n)],
					["data-xlabel", ctl.xlabel],
					["data-ylabel", ctl.ylabel],
				])}></div>` +
				`<div${attrs([...common(ctl, "knobs", n), ["style", gridCol(ctl.knobCol)]])}>${ctl.knobs
					.map((k) => `<div class="knob" data-osc="${esc(fill(k.path, n))}" data-label="${esc(k.label)}"></div>`)
					.join("")}</div>`
			);
		default:
			console.error(`fader-layout: control kind "${ctl.kind}" not placed`, ctl);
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
		case "segselect":
			return `<div${attrs([["class", "select seg-select"], ["data-osc", item.path], ["data-list", item.options.join(",")]])}></div>`;
		case "view":
			return `<div class="chip envview" title="${esc(mod.view.title)}">${VIEW_ICON[mod.view.kind]}</div>`;
		case "switch":
			return `<div class="seg" data-group="${esc(mod.switch)}">${mod.instances
				.map((i) => `<button data-sub="${i}" data-on="${esc(fill(item.onPath, i))}">${i}<span class="dot"></span></button>`)
				.join("")}</div>`;
		default:
			console.error(`fader-layout: header item kind "${item.kind}" not placed`, item);
			return "";
	}
}

/** header items: instanced ones ({n} in the path) once per instance */
function headerItems(items, mod) {
	return items
		.map((item) =>
			mod.instances && item.path && item.path.includes("{n}")
				? mod.instances.map((n) => headerItem(item, mod, n)).join("")
				: headerItem(item, mod),
		)
		.join("");
}

function titles(mod) {
	if (mod.title === null) return "";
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

function module(mod) {
	const cls = ["mod"];
	if (mod.scope) cls.push("has-scope");
	if (mod.ghost) cls.push(GHOST_CLASS[mod.ghost]);
	const header = mod.header || [];
	const left = header.filter((h) => h.left);
	const right = header.filter((h) => !h.left);
	const untitled = mod.title === null;
	const head =
		`<header${untitled ? ' class="untitled"' : ""}>` +
		titles(mod) +
		headerItems(left, mod) +
		(untitled ? "" : '<span class="sp"></span>') +
		headerItems(right, mod) +
		"</header>";
	const scope = mod.scope ? `<div class="scope"><canvas id="fscope-${mod.scope}"></canvas></div>` : "";
	const body = mod.controls
		.map((ctl) => (mod.instances ? mod.instances.map((n) => control(ctl, n)).join("") : control(ctl)))
		.join("");
	return `<div${attrs([["class", cls.join(" ")], ["style", `--span: ${mod.span}`], ["data-envmod", mod.view?.id]])}>${head}${scope}${body}</div>`;
}

function page(p) {
	const style = `grid-template-columns: repeat(${p.cols}, minmax(0, 1fr))`;
	const body = p.matrix ? '<div class="sources seg" data-group="mtx"></div>' : p.modules.map(module).join("");
	return `<section class="page ${p.tint}${p.matrix ? " mtx" : ""}" data-page="${p.id}" style="${style}">${body}</section>`;
}

/** Page tabs into `nav`, pages into `main` before `before` (the Out strip). */
export function buildFaderPages(nav, main, before) {
	nav.innerHTML = PAGES.map((p) => `<button data-page="${p.id}" class="${p.tint}">${esc(p.tab)}</button>`).join("");
	before.insertAdjacentHTML("beforebegin", PAGES.map(page).join(""));
}
