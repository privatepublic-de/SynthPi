// Modulation marks. Faders and the XY pads show how far their routings can
// move them, statically: "/mod/range=path:low:high;..." (ModView.java), sent
// when a setting changed. On a fader the reach is a dimension line, |<--->| on
// end, up the track's right edge and through the cap (fader.css), on the pad
// a bar on each axis's edge. Nothing on them moves while notes play: live marks there
// made the page restless.
//
// What does follow the sound: "/mod/view=path:position;..." (at most 30 times
// a second, only when something moved; the newest note's values) for the
// displays that draw a control's live position themselves (onLive: the Wave
// Set's line, the desktop's curves), and "/env/view" for the envelope dots.
//
// No transition and no frame loop on the Pi: a mark steps and repaints its own
// few pixels, as the level meter does (fader.css).

import { socket } from "./socket.js";

// Marks on a page that isn't shown are left alone (half of all updates, and
// the Pi's browser is slow at them); a page that comes up gets its own at once.

/** path -> the controls that show it: { el, reach, page, axis: "" (fader) | "x" | "y", flip },
 * or { el, follow } for a display. A pad's range is set on its mark (on the pad
 * it would restyle all in it); a fader's on the fader, which its cap and track
 * both read (a few elements, and only when a setting changes). */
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

/** a display that shows how far a control can be moved: fn([low, high] or
 * undefined without a routing), when a setting changed, while el's page is shown */
export function onRange(path, el, fn) {
	add(path, { el, range: fn });
}

/** the dots on a display that say where each sounding note is on it (the
 * envelope graphs, the LFO's shape), laid over it right after the element
 * `under`: returns place([[left, top], ...]), CSS lengths, the newest note's
 * first (bright and on top, the others' tinted), null for one not to show. */
export function noteDots(under) {
	const dots = [];
	return (points) => {
		while (dots.length < points.length) {
			const dot = document.createElement("i");
			dot.className = dots.length ? "note-dot other" : "note-dot";
			under.after(dot); // under those made before
			dots.push(dot);
		}
		dots.forEach((dot, i) => {
			const at = points[i];
			if (dot.hidden !== !at) dot.hidden = !at;
			if (at) [dot.style.left, dot.style.top] = at;
		});
	};
}

/** an envelope graph: fn(positions), the newest note's first (-1 at rest),
 * then the other sounding notes', none if all are at rest. A position counts
 * the stages: 0..1 attack, 1..2 decay, 3 sustain, 4..5 release, 5..6 the Delay
 * before the attack, the part after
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
const followAll = (c, v) => c.follow(v ?? []);

/** faders and pads show no live position: only displays follow it */
function drawMark(c, v) {
	if (c.follow) follow(c, v);
}

function drawRange(c, v) {
	if (c.range) return c.range(v);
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
		// the dimension line on the track, under the cap (which draws its own share)
		track.querySelector(".tf-cap").insertAdjacentHTML("beforebegin", '<i class="tf-reach"><i class="tf-mark"><b></b><b></b></i></i>');
		add(el.dataset.osc, { el, reach: el, axis: "", flip: el.dataset.mix !== undefined });
	});
	document.querySelectorAll(".xypad").forEach((el) => {
		const field = el.querySelector(".xy-field");
		field.querySelector(".xy-h").insertAdjacentHTML("beforebegin", '<i class="xy-reach"></i>');
		const parts = { el: field, reach: field.querySelector(".xy-reach") };
		add(el.dataset.x, { ...parts, axis: "x" });
		add(el.dataset.y, { ...parts, axis: "y" });
	});

	const views = [new View("/mod/view", drawMark), new View("/mod/range", drawRange), new View("/env/view", followAll, envelopes)];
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
