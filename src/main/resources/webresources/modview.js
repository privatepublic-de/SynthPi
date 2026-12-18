// Live modulation marks: where the matrix (on the filter pad also the filter's
// envelope and key tracking) puts a control right now, beside its cap, which
// stays where it was set. On a fader the mark is a second cap, an outline
// only, under the real one.
//
// "/mod/view=path:position;..." (ModView.java, at most 30 times a second,
// only when something moved): the newest note's values; a control that isn't
// listed has no mark. "/mod/range=path:low:high;...": how far its routings can
// move it, sent when a setting changed. An LFO too fast for 30 steps a second (above 10 Hz)
// shows as the range alone, with the mark in its middle.
//
// No transition and no frame loop on the Pi: a mark steps and repaints its own
// few pixels, as the level meter does (fader.css). On an XY pad: a hollow
// second dot, the range a tinted field.

import { socket } from "./socket.js";

// Marks on a page that isn't shown are left alone (half of all updates, and
// the Pi's browser is slow at them); a page that comes up gets its own at once.

/** path -> the controls that show it: { el, mark, reach, page, axis: "" (fader) | "x" | "y", flip }.
 * The positions are set on the marks themselves: on the fader or pad they
 * would be inherited by everything in it, and restyle it all. */
const controls = new Map();
/** the same for envelopes: Attack path -> graphs */
const envelopes = new Map();

function add(path, control, map = controls) {
	if (!map.has(path)) map.set(path, []);
	control.page = control.el.closest(".page"); // none: the Out strip, always there
	map.get(path).push(control);
}

/** a display that draws a control's live position itself: fn(0..1, or
 * undefined without one), while el's page is shown */
export function onLive(path, el, fn) {
	add(path, { el, follow: fn });
}

/** an envelope graph: fn(position, or undefined at rest). The position counts
 * the stages: 0..1 attack, 1..2 decay, 3 sustain, 4..5 release, the part after
 * the point being the time gone in it (EnvADSR.viewPosition) */
export function onEnvelope(attackPath, el, fn) {
	add(attackPath, { el, follow: fn }, envelopes);
}

const parse = (value) => new Map(value.trim().split(";").filter(Boolean).map((entry) => {
	const [path, ...numbers] = entry.split(":");
	return [path, numbers.map(Number)];
}));

const isShown = (c) => !c.page || c.page.classList.contains("shown");

/** one kind of message, drawn by draw(control, numbers or undefined) */
class View {
	constructor(path, draw, map = controls) {
		this.draw = draw;
		this.map = map;
		this.last = new Map();
		socket.onCommand(path, (_path, value) => this.update(parse(value)));
	}

	/** only what changed is touched, and only on the pages shown */
	update(next) {
		const last = this.last;
		this.last = next;
		for (const path of last.keys()) if (!next.has(path)) this.apply(path);
		for (const [path, v] of next) if (String(last.get(path)) !== String(v)) this.apply(path);
	}

	apply(path) {
		for (const c of this.map.get(path) ?? []) if (isShown(c)) this.draw(c, this.last.get(path));
	}

	/** a page came up */
	catchUp(page) {
		for (const [path, list] of this.map) {
			for (const c of list) if (c.page === page) this.draw(c, this.last.get(path));
		}
	}
}

const follow = (c, v) => c.follow(v?.[0]);

function drawMark(c, v) {
	if (c.follow) return follow(c, v);
	c.el.classList.toggle(`live${c.axis}`, !!v);
	if (v) c.mark.style.setProperty(`--m${c.axis}`, c.flip ? 1 - v[0] : v[0]);
	else c.mark.style.removeProperty(`--m${c.axis}`); // a pad's other axis may go on: back to the point's own
}

function drawRange(c, v) {
	if (c.follow) return;
	c.el.classList.toggle(`reach${c.axis}`, !!v);
	if (!v) {
		c.reach.style.removeProperty(`--lo${c.axis}`);
		c.reach.style.removeProperty(`--hi${c.axis}`);
		return;
	}
	const [lo, hi] = c.flip ? [1 - v[1], 1 - v[0]] : v;
	c.reach.style.setProperty(`--lo${c.axis}`, lo);
	c.reach.style.setProperty(`--hi${c.axis}`, hi);
}

export function initModView() {
	// (the matrix's and the routing sheet's faders are depths, never listed)
	document.querySelectorAll(".tf[data-osc]").forEach((el) => {
		const track = el.querySelector(".tf-track");
		if (!track || el.dataset.mtxCol !== undefined) return;
		// the mark goes under the cap: its outline where modulation has the value
		track.querySelector(".tf-cap").insertAdjacentHTML("beforebegin", '<i class="tf-reach"></i><i class="tf-live"></i>');
		add(el.dataset.osc, { el, mark: track.querySelector(".tf-live"), reach: track.querySelector(".tf-reach"), axis: "", flip: el.dataset.mix !== undefined });
	});
	document.querySelectorAll(".xypad").forEach((el) => {
		const field = el.querySelector(".xy-field");
		field.querySelector(".xy-h").insertAdjacentHTML("beforebegin", '<i class="xy-reach"></i>');
		field.insertAdjacentHTML("beforeend", '<i class="xy-live"></i>');
		const parts = { el: field, mark: field.querySelector(".xy-live"), reach: field.querySelector(".xy-reach") };
		add(el.dataset.x, { ...parts, axis: "x" });
		add(el.dataset.y, { ...parts, axis: "y" });
	});
	const views = [new View("/mod/view", drawMark), new View("/mod/range", drawRange), new View("/env/view", follow, envelopes)];
	const shown = new Set(document.querySelectorAll(".page.shown"));
	const watch = new MutationObserver((changes) => {
		for (const { target } of changes) {
			const now = target.classList.contains("shown");
			if (now && !shown.has(target)) views.forEach((v) => v.catchUp(target));
			now ? shown.add(target) : shown.delete(target);
		}
	});
	document.querySelectorAll(".page").forEach((p) => watch.observe(p, { attributes: true, attributeFilter: ["class"] }));
}
