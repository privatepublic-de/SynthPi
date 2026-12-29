// Entry point of both UIs, built from the same module layout (layout.js):
//  - fader.html: the Raspberry Pi 800×480 touchscreen. Pages of modules on a
//    fixed column grid, large vertical faders with relative drag.
//  - index.html (body.desk): the desktop. The same pages in two panes side
//    by side, each with its own tabs, plus the on-screen keyboard and
//    MIDI learn.
// Shared: socket / controls / patch & settings dialogs, Out strip, envelope
// graphs, scopes.

import { socket, formatLabel } from "./socket.js";
import { Toggle, Select, GLYPHS, engineGlyph, onPress, wheelTurn } from "./controls.js";
import { initPatches } from "./patches.js";
import { initSettings } from "./settings.js";
import { initTempo } from "./tempo.js";
import { isDepth, depthText, depthLabel, curvedText } from "./matrix.js";
import { ENGINES_SHOWN, ENGINE_PATHS, engineOf, modeKeyOf } from "./layout.js";
import { buildFaderPages, buildDeskPanes } from "./layout-render.js";
import { initLearn } from "./learn.js";
import { initKeyboard, keyboardShown } from "./keyboard.js";
import { isKiosk, startActivityPing } from "./kiosk.js";
import { initSamples } from "./samples.js";
import { initGrainView } from "./grainview.js";
import { initSelectSheets } from "./selectsheet.js";
import { initOnScreenKeyboard } from "./osk.js";
import { initFaderScopes } from "./fader-scope.js";
import { initEnvGraphs } from "./envgraph.js";
import { initPads } from "./fader-pads.js";
import { initModSources } from "./modsources.js";
import { initSlotList } from "./slotlist.js";
import { initModSheet } from "./modsheet.js";
import { initRouting } from "./routing.js";
import { initDriveCurve } from "./drive-curve.js";
import { initTuringSteps } from "./turing.js";
import { initLfoView } from "./lfoview.js";
import { initModView } from "./modview.js";
import { initNoteStrip } from "./notestrip.js";

const OSC_KEY = "synthpi.fader.osc";
const PAGE_KEY = "synthpi.fader.page";
const DESK_PANES_KEY = "synthpi.desk.panes"; // one or two panes: their pages
const DESK_LAST_KEY = "synthpi.desk.last"; // three or more: the last pane's page
// window height from which the desktop stacks two rows of panes
const DESK_TWO_ROWS_H = 940;
const DESK_KEYBOARD_H = 112; // what the keyboard row takes of it; hidden, two rows fit that much sooner

const clamp01 = (v) => Math.min(1, Math.max(0, v));
// Fader detents, in px of finger travel. The touch panel reports a last move
// of a few px as the finger lifts, which nudged a fader just set to 0 back to
// 1..3 (worst on short faders: ~1.4 of 127 per px on a half-height one). The
// ends hold for END_DETENT px, the centre of bipolar faders for 2 × MID_DETENT.
const END_DETENT = 8;
const MID_DETENT = 5;
// Double-tap: each touch shorter than this, with less than TAP_SLOP px of travel.
const TAP_GAP_MS = 300;
const TAP_SLOP = 6;
// Lift-off settle: a finger leaving the glass moves a little, often quickly,
// after it has come to rest on the value. If the last LIFT_MS before the
// release travelled less than FLICK_PX and much faster than the finger
// moved over the SETTLE_MS before it, the fader goes back to its value from
// LIFT_MS before the release. A fast deliberate move travels further.
const LIFT_MS = 90;
const SETTLE_MS = 250;
const FLICK_PX = 24;
const FLICK_SPEEDUP = 3;
// Fine control: the farther the finger is beside the fader (beside its
// track, across the direction it moves), the slower the value follows.
// Up to FINE_NEAR px beside the track: full speed; then ×¼; beyond FINE_FAR: ×⅛.
const FINE_NEAR = 24;
const FINE_FAR = 96;
const FINE = [
	[FINE_FAR, 1 / 8, "×⅛"],
	[FINE_NEAR, 1 / 4, "×¼"],
];
// back to the faster zone only this far inside its border, so a finger
// resting on the border doesn't flip between the two
const FINE_HOLD = 6;
// WebKit (cog on the Pi) turns a touch drag that runs off the fader into
// wheel events, which moved the fader against the drag (down past the bottom
// raised it). Wheel input is ignored while a touch is down and for
// TOUCH_WHEEL_QUIET_MS after it (scroll momentum).
const TOUCH_WHEEL_QUIET_MS = 1000;
const touchesDown = new Set();
let lastTouch = -Infinity;
// Hover styles are for the mouse alone: a touch that starts a scroll in a
// list left the item under the finger lit. html.touch-input switches them off
// (the CSS's :where(html:not(.touch-input)) rules) from the first touch until
// a mouse moves again. Not a (hover: hover) query: what the Pi's kiosk browser
// reports for its touchscreen is not to be relied on. And it sends a mouse
// pointermove of its own after a touch (after a scroll: where the scroll
// started, lighting the row now there), so a mouse move counts only
// TOUCH_MOUSE_QUIET_MS after the last touch.
const TOUCH_MOUSE_QUIET_MS = 1000;
const touchSeen = (e) => {
	if (e.pointerType === "mouse") {
		if (e.type === "pointermove" && performance.now() - lastTouch > TOUCH_MOUSE_QUIET_MS) {
			document.documentElement.classList.remove("touch-input");
		}
		return;
	}
	if (e.pointerType !== "touch") return;
	if (e.type === "pointerdown") document.documentElement.classList.add("touch-input");
	lastTouch = performance.now();
	if (e.type === "pointerdown") touchesDown.add(e.pointerId);
	else if (e.type !== "pointermove") touchesDown.delete(e.pointerId);
};
for (const t of ["pointerdown", "pointermove", "pointerup", "pointercancel"]) {
	window.addEventListener(t, touchSeen, true);
}


/** Shapes a glyph fader's cap draws for the synth's value names, by the
 * fader's set (layout.js glyphs): Granular's grain windows, one grain each,
 * its rise and fall; the Sub's waves, two cycles as the option glyphs. */
const capGlyph = (d) => `<svg viewBox="0 0 28 14" aria-hidden="true"><path d="${d}"/></svg>`;
const CAP_GLYPHS = {
	window: {
		Hann: capGlyph("M2 12 C7.5 12 9.5 2 14 2 S20.5 12 26 12"),
		Tri: capGlyph("M2 12 L14 2 L26 12"),
		Trapezoid: capGlyph("M2 12 L8 2 L20 2 L26 12"),
		Square: capGlyph("M2 12 L3 2 L25 2 L26 12"),
	},
	wave: GLYPHS,
};

/**
 * The value over the finger while a fader is dragged: the cap under the
 * finger can't be read. One element for all faders, on the body (outside
 * zoomed desktop panes, so clientX/Y place it). Touch and pen everywhere,
 * any pointer on the Pi page (its kiosk may report the touchscreen as a
 * mouse); a desktop mouse sees the cap. Only text and a transform change
 * while the finger moves, nothing animates (Pi repaints cost audio).
 */
const dragBubble = {
	el: null,
	show(fader, e) {
		if (e.pointerType === "mouse" && document.body.classList.contains("desk")) return false;
		if (!this.el) {
			this.el = document.createElement("div");
			this.el.className = "drag-bubble";
			this.el.setAttribute("aria-hidden", "true");
			this.el.innerHTML = '<span class="db-name"></span><span class="db-value"></span><span class="db-zones"></span><span class="db-fine" hidden></span>';
			[this.name, this.value, this.zonesEl, this.fineEl] = this.el.children;
			document.body.appendChild(this.el);
		}
		// the page's colour (--color is set on the page, the bubble is on the body)
		this.el.style.setProperty("--color", getComputedStyle(fader.el).getPropertyValue("--color"));
		this.name.textContent = fader.labelEl.textContent;
		this.keep = null;
		this.text(fader.capValue());
		this.zones(fader.zoneText());
		this.fine("");
		this.el.hidden = false;
		this.move(e);
		return true;
	},
	text(t) {
		if (this.value.textContent === t) return;
		this.value.textContent = t;
		// a wider text grows over the fine scale: place it again
		if (this.keep) this.move(this.at, this.keep);
	},
	/** what plays at the value (zones), under it; a fader with zones keeps the line */
	zones(t) {
		if (this.zonesEl.textContent !== t) this.zonesEl.textContent = t;
	},
	/** the fine control's speed ("×¼"), "" at full speed */
	fine(t) {
		if (this.fineText === t) return;
		this.fineText = t;
		this.fineEl.textContent = t;
		this.fineEl.hidden = !t;
	},
	/** above the finger, kept on screen; beside it where there's no room above;
	 * clear of the fine scale (keep: where that is) while it shows, on the
	 * track's other side where the screen's edge leaves no room; only over a
	 * horizontal fader at the top of the screen it covers some of the scale,
	 * beside the pointer */
	move(e, keep = null) {
		this.at = e;
		this.keep = keep;
		const w = this.el.offsetWidth;
		const h = this.el.offsetHeight;
		const gap = 56; // clears a fingertip
		let x = e.clientX - w / 2;
		let y = e.clientY - gap - h;
		if (y < 4) {
			y = Math.max(4, e.clientY - h / 2);
			x = e.clientX + gap / 2 + w < innerWidth ? e.clientX + gap / 2 : e.clientX - gap / 2 - w;
		}
		if (keep) {
			if (!keep.horiz && keep.out > 0) {
				x = Math.max(x, keep.far + 8);
				if (x + w > innerWidth - 4) x = keep.other - 8 - w;
			} else if (!keep.horiz) {
				x = Math.min(x, keep.far - 8 - w);
				if (x < 4) x = keep.other + 8;
			} else if (keep.out > 0) y = Math.max(4, keep.track - 10 - h); // finger under the fader: over it
		}
		x = Math.min(Math.max(4, x), innerWidth - w - 4);
		this.el.style.transform = `translate(${Math.round(x)}px, ${Math.round(y)}px)`;
	},
	hide() {
		if (this.el) this.el.hidden = true;
	},
};

const UNITS = { s: 1000, k: 1000, kHz: 1000 }; // against ms and Hz
const NOTES = ["C", "C♯", "D", "D♯", "E", "F", "F♯", "G", "G♯", "A", "A♯", "B"];

/** the number a value's text stands for, null for a name ("Off", "1/8T");
 * cents: ¢ as a share of a semitone (a pitch depth changes to st) */
function numberOf(text, mix, cents) {
	const note = /^([A-G]♯?)(-?\d+)$/.exec(text);
	if (note) return NOTES.indexOf(note[1]) + 12 * Number(note[2]);
	const m = /^(?:[↑↓] )?([+\-−×÷]*)(\d+(?:\.\d+)?)\s*([^\d\s/:]*)$/.exec(mix ? text.split(/[/:]/)[0] : text);
	if (!m) return null;
	const x = Number(m[2]) * (UNITS[m[3]] || (cents && m[3] === "¢" ? 0.01 : 1));
	return /[-−]/.test(m[1]) ? -x : x;
}

/** a value's text as short as the fine scale's numbers: "1.50 s" → "1.5s",
 * "200 Hz" → "200" */
function shortText(text) {
	const m = /^(?:[↑↓] )?([+\-−×÷]*)(\d+)(\.\d+)?\s*(s|k|kHz)?(?: ?(?:Hz|ms|%|¢|st|steps|dB))?$/.exec(text);
	return m ? m[1] + m[2] + (m[3] || "").replace(/\.?0+$/, "") + (m[4] ? m[4][0] : "") : text;
}

/** the steps a scale may count in, each a multiple of the one before */
const DECADES = [];
for (let k = -2; k < 5; k++) DECADES.push(10 ** k, 5 * 10 ** k);
const SEMITONES = [0.01, 0.05, 0.1, 0.5, 1, 6, 12, 24];

/**
 * The marks (sorted by .at, a screen position; .x their numbers) that fit
 * with gap px between them. Each stretch counts in the smallest step (1, 5,
 * 10, 50 … or semitones, octaves) that leaves the gap there, as on a slide
 * rule: curved faders are dense at one end. The ends and the centre always.
 */
function thinned(marks, gap, steps) {
	const keep = [];
	const last = marks.length - 1;
	marks.forEach((m, i) => {
		let rank = m.rest || i === 0 || i === last ? 99 : 0;
		if (!rank && m.x !== null) {
			// how fast the numbers run here
			const [a, b] = [marks[i - 1], marks[i + 1]];
			const slope = Math.abs((b.x ?? m.x) - (a.x ?? m.x)) / (b.at - a.at);
			const on = (step) => Math.abs(m.x / step - Math.round(m.x / step)) < 1e-4;
			const k = steps.findIndex((step) => step >= slope * gap);
			if (k < 0 || !on(steps[k])) return;
			rank = 1;
			while (k + rank < steps.length && on(steps[k + rank])) rank++;
		}
		// where the step changes two may still crowd: the rounder one stays
		while (keep.length && m.at - keep[keep.length - 1].at < gap - 1) {
			if (keep[keep.length - 1].rank >= rank) return;
			keep.pop();
		}
		keep.push({ ...m, rank });
	});
	return keep;
}

/**
 * The fine scale: while the finger moves a fader slowly (FINE), a ruler
 * stands beside the track on the finger's side, drawn as large as the finger
 * moves (twice as large at ×⅛ as at ×¼). It has a tick for every value the
 * fader can show and none between them (semitones, ms, a depth's 0.1 steps:
 * TouchFader._loadMarks), some of them long and numbered; where they'd crowd
 * only the round ones. The centre is a bold line. A notch in the colour
 * marks where the drag started; in the ×¼ zone a dashed line, labelled,
 * marks where ×⅛ begins. The ruler stands still under the moving finger,
 * only its pointer moves, from value to value (a transform): the canvas is
 * drawn on a zone change and where a detent takes the value, not per move (Pi
 * repaints cost audio). One for all faders, on the body in screen px, like the
 * bubble; with two faders dragged at once it stays with the first that needs
 * it (owner), or their moves would redraw it in turns.
 */
const RULE_GAP = 2; // between the cap's edge and the ruler
const ruleWidth = (horiz) => (horiz ? 34 : 46); // the numbers stand beside the ticks, or under them
const POINTER = 16; // the pointer's length (fader.css .fine-pointer)
const fineScale = {
	el: null,
	owner: null, // the fader it shows for, null: hidden
	/** out: +1 right of / under the track, -1 left of / above it */
	show(fader, e, out) {
		if (this.owner && this.owner !== fader) return;
		if (!this.el) {
			this.el = document.createElement("canvas");
			this.el.className = "fine-scale";
			this.pointer = document.createElement("div");
			this.pointer.className = "fine-pointer";
			for (const el of [this.el, this.pointer]) {
				el.setAttribute("aria-hidden", "true");
				document.body.appendChild(el);
			}
		}
		const { horiz, scale, marks } = fader;
		const at = horiz ? e.clientX : e.clientY; // the finger along the fader
		// the way pos grows on the screen, and where pos 0 lies
		const dir = (fader.mix ? -1 : 1) * (horiz ? 1 : -1);
		const zero = at - dir * fader._hand(fader.pos);
		const track = fader.side[out > 0 ? 1 : 0];
		if (!this.owner || out !== this.out || scale !== this.scale || marks !== this.marks || Math.abs(zero - this.zero) > 1) {
			Object.assign(this, { out, scale, zero, marks, dir });
			this.rect = {
				horiz, out, track,
				far: track + out * (fader.ruleAt + ruleWidth(horiz)), // the ruler's outer edge
				other: fader.side[out > 0 ? 0 : 1] - out * fader.ruleAt, // past the cap on the track's other side
			};
			this._draw(fader, track);
		}
		// over the ticks, not the numbers: the side away from the fingertip
		const near = out > 0 ? track + fader.ruleAt : track - fader.ruleAt - POINTER;
		const on = this._along(fader, fader._markPos(fader.value));
		const [x, y] = horiz ? [on, near] : [near, on];
		this.pointer.style.transform = `translate(${Math.round(x)}px, ${Math.round(y)}px)`;
		if (!this.owner) {
			this.el.hidden = this.pointer.hidden = false;
			this.owner = fader;
		}
	},
	hide(fader) {
		if (this.owner !== fader) return;
		this.el.hidden = this.pointer.hidden = true;
		this.owner = null;
	},
	/** a finger pos on the screen */
	_along(fader, pos) {
		return this.zero + this.dir * fader._hand(pos);
	},
	_draw(fader, track) {
		const { horiz, steps, scale } = fader;
		const { out } = this;
		const style = getComputedStyle(fader.el);
		const css = (name) => style.getPropertyValue(name).trim();
		// something off (an idle slot, a filter) has a colour too dark for a thin mark
		const own = css("--color");
		const color = own && own !== css("--unlit") ? own : css("--ink");
		this.pointer.classList.toggle("horiz", horiz);
		this.pointer.style.setProperty("--color", color);
		const screen = horiz ? innerWidth : innerHeight;
		const wide = FINE_FAR + 18; // across: the track's edge to the ×⅛ border's label
		const [w, h] = horiz ? [screen, wide] : [wide, screen];
		const dpr = devicePixelRatio || 1;
		this.el.width = Math.round(w * dpr); // clears it
		this.el.height = Math.round(h * dpr);
		this.el.style.width = `${w}px`;
		this.el.style.height = `${h}px`;
		const near = Math.round(out > 0 ? track : track - wide);
		this.el.style.transform = horiz ? `translate(0, ${near}px)` : `translate(${near}px, 0)`;
		const g = this.el.getContext("2d");
		g.scale(dpr, dpr);
		g.textAlign = "center";
		g.textBaseline = "middle";
		// a rectangle: a0..a1 px out from the track, s0..s1 along the screen
		const box = (fill, a0, a1, s0, s1) => {
			const a = out > 0 ? a0 : wide - a1;
			g.fillStyle = fill;
			if (horiz) g.fillRect(s0, a, s1 - s0, a1 - a0);
			else g.fillRect(a, s0, a1 - a0, s1 - s0);
		};
		const write = (text, fill, a, s) => {
			const across = out > 0 ? a : wide - a;
			g.fillStyle = fill;
			g.fillText(text, horiz ? s : across, horiz ? across : s);
		};
		const along = (pos) => this._along(fader, pos);
		const [A0, A1] = [fader.ruleAt, fader.ruleAt + ruleWidth(horiz)];
		const [s0, s1] = [along(0), along(steps ? fader.travel : fader.span)].sort((a, b) => a - b).map(Math.round);
		box(css("--page-bg"), A0 - 3, A1 + 3, s0 - 5, s1 + 5);
		box(css("--line"), A0, A1, s0 - 2, s1 + 2);
		box(css("--plate"), A0 + 2, A1 - 2, s0, s1);
		const [ink, inkDim, inkOff] = [css("--ink"), css("--ink-dim"), css("--ink-off")];
		if (this.marks) {
			const marks = this.marks.map((m) => ({ ...m, at: along(m.pos) })).sort((a, b) => a.at - b.at);
			const tick = (m, len, thick, fill) => {
				const s = Math.round(m.at - thick / 2);
				if (s > -thick && s < screen) box(fill, A0 + 2, A0 + 2 + len, s, s + thick);
			};
			for (const m of thinned(marks, 5, fader.markSteps)) tick(m, m.rank > 1 ? 8 : 6, 1, inkDim);
			g.font = `11px ${css("--font-cond")}`;
			const room = horiz ? 40 : A1 - A0 - 18;
			const width = (m) => g.measureText(shortText(m.text)).width;
			for (const m of thinned(marks, horiz ? 40 : 14, fader.markSteps)) {
				tick(m, m.rest ? 14 : 10, m.rest ? 4 : 2, ink);
				const half = horiz ? width(m) / 2 : 6;
				if (width(m) > room) continue;
				// inside the ruler: an end's number would stick out
				const s = Math.min(Math.max(m.at, s0 + half + 2), s1 - half - 2);
				if (s > -20 && s < screen + 20) write(shortText(m.text), ink, horiz ? A1 - 9 : A0 + 15 + room / 2, s);
			}
		}
		// where the drag started: a notch from the outer edge
		const from = Math.round(along(fader._markPos(fader.from)));
		box(color, A1 - 4, A1 + 3, from - 3, from + 3);
		if (scale !== FINE[0][1]) {
			const [b0, b1] = [Math.max(s0, 0), Math.min(s1, screen)];
			for (let s = b0; s < b1; s += 12) box(inkOff, FINE_FAR - 1, FINE_FAR + 1, s, Math.min(s + 6, b1));
			// its name, at the top (left) end of what shows
			const [tw, th] = horiz ? [20, 34] : [34, 20]; // across, along
			box(css("--plate"), FINE_FAR - tw / 2, FINE_FAR + tw / 2, b0 + 4, b0 + 4 + th);
			g.font = `13px ${css("--font-cond")}`;
			write(FINE[0][2], inkDim, FINE_FAR, b0 + 4 + th / 2);
		}
	},
};

/**
 * Touch fader, vertical; .horiz: horizontal (left = 0). Drag is relative (moves from the current value, the
 * first touch never jumps; past an end it holds until the finger comes back);
 * double-tap resets to centre (bipolar) or 0; the finger beside the fader
 * moves it slower (fine control, FINE, with a ruler: fineScale), and the small twitch of a lifting
 * finger is taken back (lift-off settle, LIFT_MS); the
 * mouse wheel (desktop) moves it in 0..127 steps, with Shift one at a time.
 * data-push-return (the pitch wheels: the keyboard row, the note strip): springs back
 * to its rest (centre / 0) on release, and takes no mouse wheel.
 * Value display: server label (/label<path>) when available, else 0..127,
 * signed % for bipolar (a matrix depth: as the engine applies it, matrix.js depthText;
 * Pitch 2 in st; Env Amount and Stretch on their curves, curvedText),
 * "a : b" for mix faders.
 * The mix fader (Filter 1·2) is drawn centred and upside down: the
 * first source at the top ("1"), the second at the bottom ("2"); the value
 * sent is unchanged (0 = first source only).
 * data-steps N (FM Ratio and waves): a stepped fader. Step i is the value
 * i / (N - 1), what the engine rounds to; every step gets the same finger
 * travel (no end detents), ticks mark them, the wheel and the arrow keys
 * move a step, a double-tap returns to step data-rest (default 0).
 */
class TouchFader {
	constructor(el) {
		this.el = el;
		this.path = el.dataset.osc;
		this.mix = el.dataset.mix !== undefined;
		this.pushReturn = el.dataset.pushReturn !== undefined;
		this.bipolar = el.dataset.bipolar !== undefined || this.mix;
		this.useServerLabel = !this.bipolar || this.mix || el.dataset.serverLabel !== undefined;
		this.serverLabel = false;
		this.active = false;
		this.lastTap = 0;
		this.horiz = el.classList.contains("horiz");
		this.capGlyphs = CAP_GLYPHS[el.dataset.capGlyphs] || null;
		this.steps = this.bipolar ? 0 : parseInt(el.dataset.steps || "0", 10);
		if (this.steps < 2) this.steps = 0;
		this.rest = this.steps ? parseInt(el.dataset.rest || "0", 10) / (this.steps - 1) : 0;
		el.innerHTML = '<div class="tf-track"><div class="tf-fill"></div><div class="tf-mid"></div><div class="tf-cap"></div></div><label></label>';
		if (this.bipolar) el.classList.add("bipolar");
		this.track = el.querySelector(".tf-track");
		this.fill = el.querySelector(".tf-fill");
		this.cap = el.querySelector(".tf-cap");
		if (this.mix) {
			el.classList.add("mix");
			// under the cap (before it in the track), so the cap covers them at the ends
			this.cap.insertAdjacentHTML("beforebegin", '<span class="tf-end top">1</span><span class="tf-end bottom">2</span>');
		}
		if (this.steps) {
			// tick marks where the cap's centre sits at each step, under the cap
			el.classList.add("stepped");
			let ticks = "";
			for (let i = 0; i < this.steps; i++) {
				ticks += `<span class="tf-tick" style="--t:${i / (this.steps - 1)}"></span>`;
			}
			this.cap.insertAdjacentHTML("beforebegin", ticks);
		}
		if (el.dataset.cents !== undefined) {
			// a fine tune in cents (±100 at the ends, the quartic curve of
			// P.detuneCents): a scale at 1, 10 and 50 cents either way, where
			// the cap's centre sits at those values; the cap held back (fader.css)
			el.classList.add("cents");
			let marks = "";
			for (const c of [1, 10, 50]) {
				const half = Math.pow(c / 100, 0.25) / 2;
				for (const t of [0.5 + half, 0.5 - half]) {
					marks += `<span class="tf-cent c${c}" style="--t:${t.toFixed(4)}"></span>`;
				}
			}
			this.cap.insertAdjacentHTML("beforebegin", marks);
		}
		// what joins in where (layout.js zones): a line at each start, its name
		// in the middle of its stretch, by the cap's centre
		this.zones = (el.dataset.zones?.split(",") ?? []).map((z) => ({ name: z.split(":")[0], from: Number(z.split(":")[1]) }));
		this.cap.insertAdjacentHTML("beforebegin", this.zones
			.map(({ name, from }, i) => {
				const to = this.zones[i + 1]?.from ?? 1;
				return `${from > 0 ? `<span class="tf-zone" style="--t:${from}"></span>` : ""}<span class="tf-zone-name" style="--t:${(from + to) / 2}">${name}</span>`;
			})
			.join(""));
		// a ghost fader's reason, shown in its emptied track while inactive (fader.css)
		if (el.dataset.why) {
			const why = document.createElement("span");
			why.className = "tf-why";
			why.textContent = el.dataset.why;
			this.track.appendChild(why);
		}
		this.labelEl = el.querySelector("label");
		this.labelEl.textContent = el.dataset.label || "";
		if (el.dataset.label) el.setAttribute("aria-label", el.dataset.label);
		// a name that follows another parameter's steps (layout.js nameBy)
		if (el.dataset.nameBy) {
			const names = el.dataset.names.split(",");
			socket.onParam(el.dataset.nameBy, (v) => this.setLabel(names[Math.round(clamp01(v) * (names.length - 1))] ?? names[0]));
		}
		this._set(this.bipolar ? 0.5 : 0);

		el.addEventListener("pointerdown", (e) => this._down(e));
		// A drag is followed on the window: the Pi's browser (WPE) stops sending
		// a captured touch's moves to the fader once the finger leaves it, which
		// is where fine control happens.
		this._onMove = (e) => e.pointerId === this.pointerId && this._move(e);
		this._onEnd = (e) => e.pointerId === this.pointerId && this._release();
		el.addEventListener("lostpointercapture", () => this._release());
		this.wheel = 0;
		el.addEventListener("wheel", (e) => this._wheel(e), { passive: false });
		// keyboard (desktop): a slider; arrows one 0..127 step, Page ten,
		// Home / End the ends. Taps on the Pi never focus it (pointerdown
		// prevents that).
		if (!this.pushReturn) {
			el.tabIndex = 0;
			el.setAttribute("role", "slider");
			el.setAttribute("aria-valuemin", "0");
			el.setAttribute("aria-valuemax", "127");
			if (this.horiz) el.setAttribute("aria-orientation", "horizontal");
			el.addEventListener("keydown", (e) => this._key(e));
		}

		if (this.path) {
			// built after the synth sent its state (the routing sheet): start from it
			const known = socket.value(this.path);
			if (known !== undefined) this._set(known);
			socket.onParam(this.path, (v) => {
				if (!this.active) this._set(v);
			});
			if (this.useServerLabel) {
				socket.onLabel(this.path, (value) => {
					this.serverLabel = true;
					const t = formatLabel(value);
					this.capText = t;
					// a glyph fader (layout.js glyphs: Granular's Window, the
					// Sub's Wave) draws the value's shape; its name stays for
					// the bubble and aria
					if (this.capGlyphs?.[t]) {
						this.cap.innerHTML = this.capGlyphs[t];
						this.cap.title = t;
					} else {
						// a level's dB (Level 1 / 2, the Sub's, Volume): the number alone fits
						// beside a range mark, the bubble and aria have the unit; so
						// does the Turing's Length ("12 steps"). A Contour in a
						// narrow column (OSC 2's FM) leaves out its arrow, not its
						// unit: which side of the centre the cap is on says the same
						this.cap.textContent = (this.path === "/osc/2/fm/contour" ? t.replace(/^[↑↓] /, "") : t).replace(/ (?:dB|steps)$/, "");
					}
					this._valueText();
				});
			}
		}
	}

	/** the value as text: the synth's name for it where the cap shows a glyph */
	capValue() {
		if (this.bipolar && !this.serverLabel && isDepth(this.path)) return this.capText; // "+50 %"
		return this.serverLabel && this.capText !== undefined ? this.capText : this.cap.textContent;
	}

	/** the names of all that play at its value (zones), "" without: right of
	 * the centre each one joins the ones before, left of it there is one */
	zoneText() {
		const p = Math.round((this.value - 0.5) * 200);
		if (!this.zones.length || p === 0) return "";
		if (p < 0) return this.zones[0].name;
		return this.zones.filter((z) => z.from >= 0.5 && (this.value > z.from)).map((z) => z.name).join(" · ");
	}

	setLabel(text) {
		if (this.labelEl.textContent === text) return; // every load sets them all
		this.labelEl.textContent = text;
		this.el.setAttribute("aria-label", text);
		fitLabels();
	}

	_key(e) {
		const steps = { ArrowUp: 1, ArrowRight: 1, ArrowDown: -1, ArrowLeft: -1, PageUp: 10, PageDown: -10 }[e.key];
		let v;
		if (e.key === "Home") v = 0;
		else if (e.key === "End") v = 1;
		else if (steps && this.steps) v = this._step(this.value + Math.sign(steps) / (this.steps - 1));
		else if (steps) {
			const dir = this.mix && (e.key === "ArrowUp" || e.key === "ArrowDown") ? -1 : 1; // mix: up = first source
			v = clamp01(Math.round((this.value + (dir * steps) / 127) * 127) / 127);
			if (this.bipolar && (this.value - 0.5) * (v - 0.5) < 0) v = 0.5; // the centre stops a crossing
		} else return;
		e.preventDefault();
		if (v !== this.value) this._user(v);
	}

	_down(e) {
		e.preventDefault();
		const now = performance.now();
		// double-tap: two short touches that didn't move, so two quick drags
		// in a row never reset a fader
		if (!this.pushReturn && now - this.lastTap < TAP_GAP_MS) {
			this._user(this.bipolar ? 0.5 : this.rest);
			this.lastTap = 0;
			return;
		}
		this.downAt = now;
		this.moved = 0;
		this.el.setPointerCapture(e.pointerId);
		this.pointerId = e.pointerId;
		window.addEventListener("pointermove", this._onMove, true);
		window.addEventListener("pointerup", this._onEnd, true);
		window.addEventListener("pointercancel", this._onEnd, true);
		this.active = true;
		this.last = this._coord(e);
		// in screen px: the finger moves in those (a zoomed desktop pane)
		this.travel = zoomOf(this.track) * (this.horiz
			? Math.max(40, this.track.clientWidth - this.cap.offsetWidth)
			: Math.max(40, this.track.clientHeight - this.cap.offsetHeight));
		this.mid = this.bipolar ? 2 * MID_DETENT : 0;
		// a stepped fader has no end detents: its end steps are as wide as the others
		this.span = this.travel + (this.steps ? 0 : 2 * END_DETENT) + this.mid; // finger range, detents included
		this.pos = this._posOf(this.value);
		this.bubble = dragBubble.show(this, e);
		// fine control and settle: not for the springing pitch wheels, nor a desktop mouse
		this.fineOn = !this.pushReturn && !(e.pointerType === "mouse" && document.body.classList.contains("desk"));
		const r = this.track.getBoundingClientRect(); // screen px, zoom included
		this.side = this.horiz ? [r.top, r.bottom] : [r.left, r.right];
		// where the fine scale starts beside the track: past the cap's overhang
		const cap = this.cap.getBoundingClientRect();
		this.ruleAt = RULE_GAP + Math.round(Math.max(0, this.horiz ? r.top - cap.top : r.left - cap.left));
		this.scale = 1;
		this.out = 0; // the finger's side of the track: 1 right / under, -1 left / above
		this.from = this.value;
		this.marks = null; // the values it can show, asked for when fine control starts
		this.marksAsked = false;
		// recent moves for the settle: time, raw finger travel so far, value after it
		this.hist = [[now, 0, this.value]];
		this.travelled = 0;
	}

	/** finger speed factor from its distance beside the track */
	_fineScale(e) {
		if (!this.fineOn) return 1;
		const c = this.horiz ? e.clientY : e.clientX;
		const d = Math.max(this.side[0] - c, c - this.side[1], 0);
		if (d) this.out = c > this.side[1] ? 1 : -1;
		const zone = FINE.find(([at, scale]) => d > at - (this.scale <= scale ? FINE_HOLD : 0));
		if (this.bubble) dragBubble.fine(zone ? zone[2] : "");
		this.scale = zone ? zone[1] : 1;
		return this.scale;
	}

	/** the stretches of the finger's range: length, and whether the value holds there */
	_stretches() {
		if (this.steps) return [[this.travel, false]];
		const ends = [END_DETENT, true];
		if (!this.mid) return [ends, [this.travel, false], ends];
		return [ends, [this.travel / 2, false], [this.mid, true], [this.travel / 2, false], ends];
	}

	/** finger travel from pos 0 to pos at the speed now: slow where the value
	 * moves; the detents keep their size, stretched they'd be dead ways of up
	 * to 80 px */
	_hand(pos) {
		if (pos <= 0) return pos / this.scale;
		let h = 0;
		for (const [len, holds] of this._stretches()) {
			const speed = holds ? 1 : this.scale;
			if (pos <= len) return h + pos / speed;
			h += len / speed;
			pos -= len;
		}
		return h + pos / this.scale;
	}

	/** _hand backwards */
	_unhand(h) {
		if (h <= 0) return h * this.scale;
		let pos = 0;
		for (const [len, holds] of this._stretches()) {
			const speed = holds ? 1 : this.scale;
			if (h <= len / speed) return pos + h * speed;
			h -= len / speed;
			pos += len;
		}
		return pos + h * this.scale;
	}

	/** Finds the values this fader can show, for the fine scale: its texts
	 * over the whole range, from the synth where that names them
	 * (/value-texts.json, asked once a drag: a Sync or Type changes them). */
	async _loadMarks() {
		if (this.marksAsked) return;
		this.marksAsked = true;
		const drag = this.hist;
		let runs = []; // [from value, text]
		if (this.serverLabel) {
			try {
				const t = await (await fetch(`/value-texts.json?path=${encodeURIComponent(this.path)}`)).json();
				runs = t.from.map((v, k) => [v, formatLabel(t.text[k])]);
			} catch (_e) {
				return; // the ruler stays without ticks
			}
			if (this.hist !== drag) return; // released meanwhile
		} else {
			const n = 2048;
			for (let i = 0; i <= n; i++) {
				const text = this._textOf(i / n);
				if (!runs.length || runs[runs.length - 1][1] !== text) runs.push([i / n, text]);
			}
		}
		const marks = [];
		const mark = (v, from, to, text) => {
			const rest = this.bipolar && from <= 0.5 && to > 0.5;
			marks.push({ v: rest ? 0.5 : v, to, text, rest });
		};
		if (this.steps) {
			// one per step, by the text at it
			for (let i = 0; i < this.steps; i++) {
				const v = i / (this.steps - 1);
				let k = runs.length - 1;
				while (k > 0 && runs[k][0] > v + 1e-6) k--;
				mark(v, v, (i + 0.5) / (this.steps - 1), runs[k][1]);
			}
		} else {
			// each text's middle; the ends at their ends. What only shows within
			// half a step of an end can't be reached (_valueOf)
			const lo = 1 / 254;
			for (let k = 0; k < runs.length; k++) {
				const from = runs[k][0];
				const to = k + 1 < runs.length ? runs[k + 1][0] : 1 + 1e-6;
				if ((k && to <= lo) || (to <= 1 && from >= 1 - lo)) continue;
				mark(k === 0 ? 0 : to > 1 ? 1 : (from + to) / 2, from, to, runs[k][1]);
			}
		}
		const semis = marks.some((m) => / st$/.test(m.text));
		for (const m of marks) {
			m.pos = this._inner(m.v);
			m.x = numberOf(m.text, this.mix, semis);
		}
		this.markSteps = semis || marks.some((m) => /^[A-G]♯?-?\d+$/.test(m.text)) ? SEMITONES : DECADES;
		this.marks = marks;
	}

	/** a value's place on the fine scale: the detents' inner edges at the
	 * ends, the middle of the centre's */
	_inner(v) {
		if (this.steps) return this._posOf(v);
		if (v <= 0) return END_DETENT;
		if (v >= 1) return this.span - END_DETENT;
		return this._posOf(v);
	}

	/** where the fine scale marks v: at the tick of the text it shows */
	_markPos(v) {
		const m = this.marks?.find((k) => v < k.to);
		return m ? m.pos : this._inner(v);
	}

	/** the value to keep on release: the one before a lift-off twitch */
	_settled() {
		const h = this.hist;
		const end = performance.now();
		const travelAt = (t) => {
			// raw travel at time t (the last move at or before it)
			let i = h.length - 1;
			while (i > 0 && h[i][0] > t) i--;
			return h[i];
		};
		const atLift = travelAt(end - LIFT_MS);
		const lift = this.travelled - atLift[1];
		if (lift < 1 || lift >= FLICK_PX) return this.value;
		const before = atLift[1] - travelAt(end - LIFT_MS - SETTLE_MS)[1];
		if (lift / LIFT_MS < FLICK_SPEEDUP * (before / SETTLE_MS)) return this.value;
		return atLift[2];
	}

	_move(e) {
		if (!this.active) return;
		const dir = this.mix ? -1 : 1; // mix: up = towards the first source (0)
		const c = this._coord(e);
		const step = Math.abs(c - this.last);
		this.moved += step;
		this.travelled += step;
		// pos is not clamped: dragging past an end keeps counting, and the
		// value only leaves the end once the finger is back where it got
		// there. A clamped pos turned any jitter beyond the end (the panel
		// edge, a finger rolling) straight into movement off the end.
		const by = dir * (c - this.last);
		this.pos = this._fineScale(e) === 1 ? this.pos + by : this._unhand(this._hand(this.pos) + by);
		this.last = c;
		const v = this._valueOf(this.pos);
		if (this.fineOn) {
			const h = this.hist;
			h.push([performance.now(), this.travelled, v]);
			// keep what the settle looks back on, and a little more
			while (h.length > 2 && h[1][0] < h[h.length - 1][0] - LIFT_MS - SETTLE_MS - 50) h.shift();
		}
		if (v !== this.value) this._arrive(v);
		if (!this.bubble) return;
		if (this.scale < 1) {
			this._loadMarks();
			fineScale.show(this, e, this.out);
		} else fineScale.hide(this);
		dragBubble.move(e, fineScale.owner === this ? fineScale.rect : null);
	}

	/** the drag reached another value */
	_arrive(v) {
		// arriving at an end (or the centre) snaps into its detent: leaving it
		// takes the whole detent's travel, however briefly the finger got there
		if (this.steps) {
			// stepped: past an end it holds, like the detents
			if (v === 0) this.pos = Math.min(this.pos, this.travel / this.steps / 2);
			else if (v === 1) this.pos = Math.max(this.pos, this.travel - this.travel / this.steps / 2);
		} else if (v === 0) this.pos = Math.min(this.pos, 0);
		else if (v === 1) this.pos = Math.max(this.pos, this.span);
		else if (this.mid && v === 0.5) this.pos = this._posOf(v);
		this._user(v);
	}

	_release() {
		if (!this.active) return;
		this.active = false;
		window.removeEventListener("pointermove", this._onMove, true);
		window.removeEventListener("pointerup", this._onEnd, true);
		window.removeEventListener("pointercancel", this._onEnd, true);
		if (this.bubble) {
			dragBubble.hide();
			fineScale.hide(this);
		}
		this.bubble = false;
		const tap = this.moved < TAP_SLOP && performance.now() - this.downAt < TAP_GAP_MS;
		this.lastTap = tap ? performance.now() : 0;
		if (this.pushReturn) this._user(this.bipolar ? 0.5 : 0);
		else if (this.fineOn && !tap) {
			const v = this._settled();
			if (v !== this.value) this._user(v);
		}
		this.hist = null;
	}

	_wheel(e) {
		if (this.pushReturn) return;
		e.preventDefault();
		if (touchesDown.size || performance.now() - lastTouch < TOUCH_WHEEL_QUIET_MS) return;
		// a mouse notch is ~100 px of delta, a trackpad sends many small ones
		const per = e.shiftKey ? 40 : 12;
		this.wheel += (this.horiz && !e.shiftKey && e.deltaX) || -wheelTurn(e);
		const steps = Math.trunc(this.wheel / per);
		if (!steps) return;
		this.wheel -= steps * per;
		const dir = this.mix ? -1 : 1;
		if (this.steps) {
			const v = this._step(this.value + steps / (this.steps - 1));
			if (v !== this.value) this._user(v);
			return;
		}
		let v = clamp01(Math.round((this.value + (dir * steps) / 127) * 127) / 127);
		// bipolar: crossing the centre stops there
		if (this.bipolar && (this.value - 0.5) * (v - 0.5) < 0) v = 0.5;
		if (v !== this.value) this._user(v);
	}

	/** finger coordinate along the fader, growing towards 1 (up / right) */
	_coord(e) {
		return this.horiz ? e.clientX : -e.clientY;
	}

	/** finger position (0..span) → value: flat at both ends and (bipolar) at the centre */
	_valueOf(pos) {
		const v = this._rawValueOf(pos);
		// within half a 0..127 step of an end counts as the end: the cap shows 0 there
		return v < 1 / 254 ? 0 : v > 1 - 1 / 254 ? 1 : v;
	}

	/** a stepped fader's value nearest to v */
	_step(v) {
		return Math.round(clamp01(v) * (this.steps - 1)) / (this.steps - 1);
	}

	_rawValueOf(pos) {
		if (this.steps) {
			// equal travel per step
			const i = Math.min(this.steps - 1, Math.max(0, Math.floor((pos / this.travel) * this.steps)));
			return i / (this.steps - 1);
		}
		const u = pos - END_DETENT;
		const half = this.travel / 2;
		if (!this.mid) return clamp01(u / this.travel);
		if (u <= half) return 0.5 * clamp01(u / half);
		if (u <= half + this.mid) return 0.5;
		return 0.5 + 0.5 * clamp01((u - half - this.mid) / half);
	}

	/** value → finger position; at an end: the far side of its detent, at the
	 * centre: the middle of it, so a touch ending in a small twitch keeps it */
	_posOf(v) {
		// stepped: the middle of its step's travel
		if (this.steps) return ((Math.round(clamp01(v) * (this.steps - 1)) + 0.5) * this.travel) / this.steps;
		if (v <= 0) return 0;
		if (v >= 1) return this.span;
		const half = this.travel / 2;
		if (!this.mid) return END_DETENT + v * this.travel;
		if (v < 0.5) return END_DETENT + 2 * v * half;
		if (v === 0.5) return END_DETENT + half + this.mid / 2;
		return END_DETENT + half + this.mid + 2 * (v - 0.5) * half;
	}

	_user(v) {
		this._set(v);
		if (this.path) socket.send(this.path, v);
	}

	_set(v) {
		this.value = v;
		const pos = this.mix ? 1 - v : v; // position on the track, 0 = bottom
		if (this.mix) this.el.classList.toggle("to-first", v < 0.5);
		this.el.style.setProperty("--v", pos);
		const [start, size] = this.horiz ? ["left", "width"] : ["bottom", "height"];
		if (this.bipolar) {
			this.fill.style[start] = `${Math.min(pos, 0.5) * 100}%`;
			this.fill.style[size] = `${Math.abs(pos - 0.5) * 100}%`;
		} else {
			this.fill.style[start] = "0";
			this.fill.style[size] = `${v * 100}%`;
		}
		this.el.setAttribute("aria-valuenow", String(Math.round(127 * v)));
		if (this.serverLabel) return this._valueText();
		this.cap.textContent = this._textOf(v);
		if (this.bipolar && isDepth(this.path)) this.capText = depthLabel(this.path, v); // with its unit: bubble, aria
		this._valueText();
	}

	/** the cap's text for a value the synth doesn't name */
	_textOf(v) {
		if (this.mix) {
			const p = Math.round(v * 100);
			return `${100 - p}:${p}`;
		}
		if (!this.bipolar) return String(Math.round(127 * v));
		if (isDepth(this.path)) return depthText(this.path, v); // as the engine applies it
		const curved = curvedText(this.path, v); // Env Amount, Stretch
		if (curved !== null) return curved;
		const p = Math.round((v - 0.5) * 200);
		return p > 0 ? `+${p}` : `${p}`.replace("-", "−");
	}

	/** draws its value again: a slot's depth reads in other units on another target */
	redraw() {
		if (!this.active) this._set(this.value);
	}

	_valueText() {
		const zones = this.zoneText();
		this.el.setAttribute("aria-valuetext", this.capValue() + (zones && `, ${zones}`));
		if (this.bubble) {
			dragBubble.text(this.capValue());
			dragBubble.zones(zones);
		}
	}
}

function store(key, value) {
	try {
		if (value === undefined) return localStorage.getItem(key);
		localStorage.setItem(key, value);
	} catch (_e) {
		return null;
	}
}

/**
 * Page tabs. Pi: one pane (the top bar's tabs, the pages in #main), one page
 * at a time. Desktop: as many panes as the window fits (deskGrid: up to
 * three columns, two rows; layout-render.js buildDeskPanes makes them all);
 * a page lives in one pane at a time and moves into the pane that shows it.
 * One or two panes: each has all the tabs, and choosing a page the other
 * shows swaps the two. From three on the order is fixed: the panes show the
 * pages in tab order under a title drawn like the chosen tab, and only the last one chooses,
 * among the pages left (none left with six panes: a title too).
 * Returns the panes in use (a getter: the count follows the window), whether
 * their order is fixed, and show(pane, id).
 */
function initTabs(isDesk) {
	const pages = [...document.querySelectorAll(".page")];
	const byId = (id) => pages.find((p) => p.dataset.page === id);
	const all = isDesk
		? [...document.querySelectorAll(".pane")].map((el) => ({ el, title: el.querySelector(".pane-title"), nav: el.querySelector("nav"), body: el.querySelector(".pane-body"), page: null }))
		: [{ el: null, nav: document.getElementById("tabs"), body: null, page: null }];
	let panes = isDesk ? [] : all;
	const isFixed = () => panes.length > 2;
	const ids = [...all[0].nav.querySelectorAll("button")].map((b) => b.dataset.page);
	// (the OSC page was one page per engine once: "oscx", "add", …)
	const resolve = (id) => (ids.includes(id) ? id : /^(osc|add)/.test(id) ? "osc" : null);
	const saved = (key) => (store(key) || "").split(",").map(resolve).filter(Boolean);
	const refresh = () => {
		const fixed = isFixed();
		panes.forEach((pane, i) => {
			const titled = fixed && (i < panes.length - 1 || panes.length === ids.length);
			if (pane.title) {
				pane.title.hidden = !titled;
				pane.nav.hidden = titled;
				const tab = [...pane.nav.children].find((t) => t.dataset.page === pane.page);
				pane.title.firstChild.textContent = tab.textContent;
				pane.title.className = `pane-title ${byId(pane.page).classList[1]}`;
			}
			pane.nav.querySelectorAll("button").forEach((t) => {
				const elsewhere = panes.some((q) => q !== pane && q.page === t.dataset.page);
				t.hidden = fixed && elsewhere;
				t.classList.toggle("on", t.dataset.page === pane.page);
				t.classList.toggle("elsewhere", elsewhere);
				t.title = elsewhere ? "Shown in the other pane: click to swap the two" : "";
			});
		});
		pages.forEach((p) => p.classList.toggle("shown", panes.some((q) => q.page === p.dataset.page)));
		fitLabels();
	};
	const place = (pane, id) => {
		pane.page = id;
		const page = byId(id);
		if (pane.body && page.parentNode !== pane.body) pane.body.appendChild(page);
	};
	if (!isDesk) {
		const show = (pane, id) => {
			if (pane.page === id) return;
			place(pane, id);
			store(PAGE_KEY, id);
			refresh();
		};
		all[0].nav.querySelectorAll("button").forEach((t) => onPress(t, () => show(all[0], t.dataset.page)));
		place(all[0], saved(PAGE_KEY)[0] || "osc");
		refresh();
		return { panes, fixed: false, show };
	}
	// two choices, each kept while the window has the other kind of layout:
	// the pages of the one or two free panes, and the last pane's
	const free = [...new Set([...saved(DESK_PANES_KEY), ...ids])].slice(0, 2);
	let last = saved(DESK_LAST_KEY)[0];
	const arrange = () => {
		const n = panes.length;
		const rest = ids.slice(n - 1);
		const want = isFixed() ? [...ids.slice(0, n - 1), rest.includes(last) ? last : rest[0]] : free;
		panes.forEach((pane, i) => place(pane, want[i]));
		refresh();
	};
	const show = (pane, id) => {
		if (pane.page === id) return;
		if (isFixed()) {
			last = id;
			store(DESK_LAST_KEY, id);
		} else {
			const i = panes.indexOf(pane);
			if (free[1 - i] === id) free[1 - i] = pane.page;
			free[i] = id;
			store(DESK_PANES_KEY, free.join(","));
		}
		arrange();
	};
	all.forEach((pane) => pane.nav.querySelectorAll("button").forEach((t) => onPress(t, () => show(pane, t.dataset.page))));
	const main = document.getElementById("main");
	const layout = () => {
		const { cols, rows } = deskGrid();
		const n = Math.min(cols * rows, all.length);
		main.style.setProperty("--cols", String(cols));
		main.style.setProperty("--rows", String(rows));
		all.forEach((pane, i) => {
			pane.el.hidden = i >= n;
			pane.el.classList.toggle("c1", i % cols === 0);
			pane.el.classList.toggle("r1", i < cols);
			if (i >= n) pane.page = null;
		});
		if (n === panes.length) return;
		panes = all.slice(0, n);
		arrange();
	};
	layout();
	let timer = 0;
	window.addEventListener("resize", () => {
		clearTimeout(timer);
		timer = setTimeout(relayout, 150);
	});
	const relayout = () => {
		layout();
		fitLabels(); // the columns changed, also with the same panes
	};
	return { get panes() { return panes; }, get fixed() { return isFixed(); }, show, relayout };
}

/** A fader's name too wide for its column (the Pi's font runs wider, a
 * target's pill takes room too) steps down a size (.fit-1, .fit-2) instead
 * of ending in an ellipsis. Measured on the pages shown (a hidden one has
 * no width) once a page shows or a name changes; the MTX labels wrap. */
let fitQueued = false;
const textRange = document.createRange();
/** the text against the room inside the padding: WebKit's scrollWidth leaves
 * the padding after it out, so a pill's text could run onto its edge */
function tooWide(l) {
	textRange.selectNodeContents(l);
	const cs = getComputedStyle(l);
	const room = l.clientWidth - parseFloat(cs.paddingLeft) - parseFloat(cs.paddingRight);
	return textRange.getBoundingClientRect().width / zoomOf(l) > room + 1;
}
/** what each label was last fitted for: its text, look and room */
const fitted = new WeakMap();
const fitKey = (l) => `${l.textContent}|${l.className}|${l.clientWidth}|${l.parentElement.clientWidth}`;
function fitLabels() {
	if (fitQueued) return;
	fitQueued = true;
	requestAnimationFrame(() => {
		fitQueued = false;
		// and an option list's words ("Ensemble" in a two-column desktop pane),
		// a switch's name (Granular's Key Follow). First all are read, then all
		// written, never in turn: a layout per label made the OSC page take half
		// a second to show on the Pi. One that still has the room it was fitted
		// for is left alone
		const labels = [...document.querySelectorAll(".page.shown:not(.mtx) .tf > label, .page.shown .select > .option:not(:has(svg)), .page.shown .toggle.sw > .sw-name")]
			.filter((l) => l.clientWidth && fitted.get(l) !== fitKey(l));
		if (!labels.length) return;
		labels.forEach((l) => l.classList.remove("fit-1", "fit-2"));
		const wide = labels.filter(tooWide);
		wide.forEach((l) => l.classList.add("fit-1"));
		const wider = wide.filter(tooWide);
		wider.forEach((l) => l.classList.replace("fit-1", "fit-2"));
		labels.forEach((l) => fitted.set(l, fitKey(l)));
	});
}

/** Desktop pane grid for the window: columns of at least ~560 px (one below
 * 1180 px, like the Pi), and a second row once both rows get pages about
 * 80 % of the Pi's height. */
function deskGrid() {
	const w = window.innerWidth;
	const h = window.innerHeight;
	const cols = w < 1180 ? 1 : w < 2100 ? 2 : 3;
	const rows = cols > 1 && h >= DESK_TWO_ROWS_H - (keyboardShown() ? 0 : DESK_KEYBOARD_H) ? 2 : 1;
	return { cols, rows };
}

/** Desktop: a pane larger than the Pi's page (about 720 × 440 px) draws its
 * page larger by the factor both sides allow (desk.css zoom: --pz), at most
 * 1.5×, in steps of 0.05; never smaller. On a big screen the type and the
 * controls grow with the faders instead of 13 px labels over half-metre
 * tracks. Faders, envelopes and pick menus convert pointer moves by the
 * zoom they find (zoomOf). */
const PI_PAGE_W = 720, PI_PAGE_H = 440, PANE_ZOOM_MAX = 1.5;
function wirePaneZoom() {
	// only where CSS zoom draws larger and rects report it (pointer code
	// converts by that ratio); elsewhere the panes stay at 1×
	const probe = document.createElement("div");
	probe.style.cssText = "position:absolute;visibility:hidden;width:10px;height:1px;zoom:2";
	document.body.appendChild(probe);
	const ok = Math.abs(probe.getBoundingClientRect().width - 20) < 1 && probe.offsetWidth === 10;
	probe.remove();
	if (!ok) return;
	const ro = new ResizeObserver((entries) => {
		for (const { target, contentRect: r } of entries) {
			const z = Math.max(1, Math.min(r.width / PI_PAGE_W, r.height / PI_PAGE_H, PANE_ZOOM_MAX));
			target.parentElement.style.setProperty("--pz", String(Math.floor(z * 20) / 20));
		}
	});
	document.querySelectorAll(".pane-body").forEach((b) => ro.observe(b));
}

/** A short fader under a column's switches or a display (layout.js `under`:
 * the LFO's and the Turing's) starts level with the envelope faders beside it: its module's
 * second row takes the height of its page's envelope graph (fader.css
 * .has-under), which follows the graph's own width. Measured in layout px,
 * so a pane's zoom changes nothing; only on a resize (page shown, note strip,
 * window), never while notes play. */
function wireUnderFaders() {
	const pairs = [...document.querySelectorAll(".mod.has-under")].map((mod) => ({
		mod,
		graphs: [...mod.closest(".page").querySelectorAll(".mod.has-env > .envgraph")],
	}));
	if (!pairs.length) return;
	const sync = () => {
		for (const { mod, graphs } of pairs) {
			// the pane's zoom moves in steps of 0.05 (wirePaneZoom); zoomOf's
			// ratio of a rounded width is a hair off
			const h = Math.max(0, ...graphs.map((g) => g.getBoundingClientRect().height / (Math.round(zoomOf(g) * 20) / 20 || 1)));
			if (h > 0) mod.style.setProperty("--under-top", `${h.toFixed(2)}px`);
		}
	};
	const ro = new ResizeObserver(sync);
	pairs.forEach(({ graphs }) => graphs.forEach((g) => ro.observe(g)));
}

/** How much larger than its layout size an element is drawn (CSS zoom on
 * a desktop pane): screen px per layout px, 1 on the Pi. */
function zoomOf(el) {
	const w = el.offsetWidth;
	return w ? el.getBoundingClientRect().width / w || 1 : 1;
}

/** Segment buttons switching which .sub[data-sub] controls of a page show. */
function initSegment(segEl, page) {
	const buttons = segEl.querySelectorAll("button");
	const show = (sub) => {
		buttons.forEach((b) => {
			b.classList.toggle("on", b.dataset.sub === sub);
			if (b.role === "tab") b.ariaSelected = String(b.dataset.sub === sub);
		});
		// the modules of this tab group (two on FLT: Filter and its Env), else the page (MTX)
		const group = segEl.dataset.group;
		const scope = group && page.querySelector(`.mod[data-switch="${group}"]`) ? `.mod[data-switch="${group}"] .sub` : ".sub";
		page.querySelectorAll(scope).forEach((el) => el.classList.toggle("hidden", el.dataset.sub !== sub));
		// the instance shown, for the off look of the group's modules (.off-<n>)
		if (group) page.querySelectorAll(`.mod[data-switch="${group}"]`).forEach((m) => m.setAttribute("data-shown", sub));
	};
	buttons.forEach((b) => onPress(b, () => show(b.dataset.sub)));
	show(buttons[0].dataset.sub);
}

/**
 * Header chip showing the current choice of a list parameter; a tap opens a
 * small pop-up list right below it. Value mapping as controls.js Select.
 * data-stay (an oscillator's engine): the list stays open after a pick, to
 * try one after the other, also over the keys that play meanwhile; a tap
 * anywhere else closes it.
 */
class PickChip {
	static open = null;
	constructor(el) {
		this.el = el;
		this.path = el.dataset.osc;
		this.options = el.dataset.list.split(",");
		this.index = 0;
		this.stay = el.dataset.stay !== undefined;
		this.button = document.createElement("button");
		this.button.ariaHasPopup = "true";
		this.button.ariaExpanded = "false";
		this.menu = document.createElement("div");
		this.menu.className = "pick-menu";
		// data-hide: options this one can't take (layout.js hiddenEngines); the values keep their places
		const hide = new Set((el.dataset.hide || "").split(",").filter((x) => x !== "").map(Number));
		// the engines come by family, each with its drawing (layout.js ENGINES_SHOWN)
		const rows = el.classList.contains("enginepick") ? ENGINES_SHOWN : this.options.map((name, index) => ({ name, index }));
		this.glyphs = []; // by value, drawn before the name on the button
		rows.forEach(({ name, index: i, key, glyph, first }) => {
			if (hide.has(i)) return;
			if (first && this.menu.childElementCount) this.menu.appendChild(document.createElement("hr"));
			const b = document.createElement("button");
			b.textContent = name;
			if (glyph) {
				b.dataset.engine = key;
				this.glyphs[i] = engineGlyph(glyph);
				b.insertAdjacentHTML("afterbegin", engineGlyph(glyph));
			}
			b.dataset.value = i;
			// one that stays open takes the pick at once: nothing moves under the finger
			if (this.stay) onPress(b, () => this._choose(i));
			else b.addEventListener("click", () => this._choose(i));
			b.addEventListener("click", (e) => e.stopPropagation());
			this.menu.appendChild(b);
		});
		el.append(this.button, this.menu);
		this.button.addEventListener("click", (e) => {
			e.stopPropagation();
			this._toggle();
		});
		socket.onParam(this.path, (v) => this._show(Math.round(v * (this.options.length - 1))));
		this._show(0);
	}
	_show(i) {
		this.index = i;
		this.button.innerHTML = `${this.glyphs[i] ?? ""}${this.options[i]}<span class="caret">▾</span>`;
		if (this.el.dataset.name) this.button.ariaLabel = `${this.el.dataset.name}: ${this.options[i]}`;
		this.menu.querySelectorAll("button").forEach((b) => b.classList.toggle("on", Number(b.dataset.value) === i));
	}
	_toggle() {
		const willOpen = !this.el.classList.contains("open");
		if (PickChip.open) PickChip.open._close();
		if (willOpen) {
			this.el.classList.add("open");
			this.button.ariaExpanded = "true";
			PickChip.open = this;
			// keep the whole list on screen (picks mid-page, e.g. the additive
			// OSC strip): shift it up by what would hang below the bottom edge
			this.menu.style.transform = "";
			const r = this.menu.getBoundingClientRect();
			const over = Math.min(r.bottom - (window.innerHeight - 4), r.top - 4);
			if (over > 0) this.menu.style.transform = `translateY(${-over / zoomOf(this.menu)}px)`;
		}
	}
	_close() {
		this.el.classList.remove("open");
		this.button.ariaExpanded = "false";
		if (PickChip.open === this) PickChip.open = null;
	}
	_choose(i) {
		this._show(i);
		socket.send(this.path, i / (this.options.length - 1));
		if (!this.stay) this._close();
	}
}
document.addEventListener("click", (e) => {
	if (PickChip.open?.stay && e.target.closest("#notestrip, #keyboard")) return;
	PickChip.open?._close();
});
document.addEventListener("keydown", (e) => {
	if (e.key === "Escape" && PickChip.open) PickChip.open._close();
});

// Instant press feedback: mark tappable things on pointerdown (CSS .pressed),
// before the click (which only fires on release) runs any action.
// In a list that scrolls, a touch may be the start of a scroll: there the mark
// waits PRESS_DELAY_MS and is dropped once the finger moves PRESS_SLOP_PX (it
// lit the row a scroll started on). A tap quicker than the wait still clicks.
const PRESSABLE = "button, .toggle, .option, .patch-entry, .patch-delete";
const PRESS_DELAY_MS = 120;
const PRESS_SLOP_PX = 8;
const inScroller = (el) => {
	for (let p = el.parentElement; p && p !== document.body; p = p.parentElement) {
		if (p.scrollHeight > p.clientHeight + 1 && /auto|scroll/.test(getComputedStyle(p).overflowY)) return true;
	}
	return false;
};
document.addEventListener("pointerdown", (e) => {
	const el = e.target.closest(PRESSABLE);
	if (!el) return;
	const wait = e.pointerType === "touch" && inScroller(el);
	const x0 = e.clientX, y0 = e.clientY;
	let timer = 0;
	const end = () => {
		clearTimeout(timer);
		el.classList.remove("pressed");
		window.removeEventListener("pointerup", end, true);
		window.removeEventListener("pointercancel", end, true);
		window.removeEventListener("pointermove", move, true);
	};
	const move = (m) => {
		if (m.pointerId === e.pointerId && Math.hypot(m.clientX - x0, m.clientY - y0) > PRESS_SLOP_PX) end();
	};
	if (wait) {
		timer = setTimeout(() => el.classList.add("pressed"), PRESS_DELAY_MS);
		window.addEventListener("pointermove", move, true);
	} else el.classList.add("pressed");
	window.addEventListener("pointerup", end, true);
	window.addEventListener("pointercancel", end, true);
}, { capture: true, passive: true });

/** Out strip: output level meter, limiter gain reduction (the Limit display's
 * number and a bar filling it from the right), and the header light
 * (connection, fader.css) flashing on MIDI notes. */
function initOutStrip() {
	// the level meter fills the Volume track in place of its fill, left channel
	// left, under the cap: a sign of life and the overall level, the cap's
	// value stays the number to read
	const track = document.querySelector('#outstrip .tf[data-osc="/amp/volume"] .tf-track');
	const box = document.createElement("div");
	box.className = "tf-meters";
	box.setAttribute("aria-hidden", "true"); // the slider is Volume
	box.innerHTML = '<div class="meter-ch"><i></i></div><div class="meter-ch"><i></i></div>';
	track.prepend(box); // under the cap and the live marks
	const meters = [...box.querySelectorAll("i")];
	// linear peak -> % of a -48..0 dBFS scale
	const toPct = (v) => (v > 0 ? Math.max(0, Math.min(100, ((20 * Math.log10(v) + 48) / 48) * 100)) : 0);
	socket.onCommand("/meter/out", (_p, value) => {
		const peaks = value.split(",");
		for (let c = 0; c < 2; c++) meters[c].style.height = `${100 - toPct(parseFloat(peaks[c]))}%`;
	});
	const lim = document.getElementById("limiter");
	const limText = lim.querySelector("span");
	const gr = lim.querySelector("i");
	const GR_RANGE_DB = 12; // full bar: the usual few dB still show
	socket.onCommand("/label/limiter/reduction", (_p, value) => {
		// server sends (envelope - 1) * 0.2 + 1 30 times a second (P.VIEW_HZ) while the limiter
		// reduces, then 1 once
		const env = (parseFloat(value) - 1) / 0.2 + 1;
		const db = env > 1 ? 20 * Math.log10(env) : 0;
		lim.classList.toggle("active", db >= 0.1);
		limText.textContent = db >= 0.1 ? `−${db.toFixed(1)}` : "Limit";
		gr.style.width = `${Math.min(100, (db / GR_RANGE_DB) * 100)}%`;
	});
	const led = document.getElementById("midi-led");
	let ledTimer = null;
	socket.onPrefix("/play/note/", (_p, value) => {
		if (value.trim() !== "1") return;
		led.classList.add("on");
		clearTimeout(ledTimer);
		ledTimer = setTimeout(() => led.classList.remove("on"), 120);
	});
}

/**
 * Controls the engine is ignoring right now, drawn as such:
 *  - modules with an on/off path (layout.js `off`, the filters): each
 *    instance's controls lose their colour while it is off (.off-<n>).
 */
function wireInactive() {
	document.querySelectorAll(".mod[data-off]").forEach((mod) => {
		const subs = new Set([...mod.children].map((c) => c.dataset.sub).filter(Boolean));
		for (const n of subs) {
			socket.onParam(mod.dataset.off.replace(/\{n\}/g, n), (v) => mod.classList.toggle(`off-${n}`, v <= 0));
		}
	});
}

/**
 * The oscillators' blocks on the OSC page. Each shows the module of its
 * engine (body data-osc1 / data-osc2) in that engine's colour. The selected
 * one (body data-osc-sel, a tap on its name, header or display; OSC 2 at
 * first, remembered) is the wide one and shows what belongs beside it: OSC
 * 2's Tune, the engine's extra. The engine's controls look the same in both,
 * so only the block's width changes; OSC 2's header tells its tuning while
 * it isn't selected. No animation (Pi).
 */
function wireOscBlocks() {
	const body = document.body;
	const blocks = [...document.querySelectorAll(".oscblock")].map((el) => ({
		el,
		n: Number(el.dataset.oscN),
		name: el.querySelector(".oscname"),
		parts: [...el.querySelectorAll(".part")],
		chips: [...el.querySelectorAll("header > [data-for-engine]")],
	}));
	let selected = store(OSC_KEY) === "1" ? 1 : 2;
	const show = () => {
		body.dataset.oscSel = selected;
		body.classList.toggle("same-engine", engineOf(1) === engineOf(2));
		for (const { el, n, name, parts, chips } of blocks) {
			const engine = engineOf(n);
			const on = n === selected;
			body.style.setProperty(`--engine${n}`, `var(--eng-${engine})`);
			el.dataset.engine = engine;
			el.classList.toggle("core", on);
			name.ariaPressed = String(on);
			el.querySelector(".enginepick > button").ariaHasPopup = on ? "true" : "false";
			const shown = (p) => (p.dataset.engine ?? engine) === engine && (p.dataset.source ?? body.dataset.gran2) === body.dataset.gran2 && (on || !p.classList.contains("side"));
			parts.forEach((p) => p.classList.toggle("hidden", !shown(p)));
			chips.forEach((c) => c.classList.toggle("hidden", !on || c.dataset.forEngine !== engine));
		}
		fitLabels();
	};
	const select = (n) => {
		if (n === selected) return;
		selected = n;
		store(OSC_KEY, String(n));
		show();
	};
	for (const { el, n } of blocks) {
		el.addEventListener("click", (e) => {
			if (e.target.closest("header, .scope") && !e.target.closest(".pick, .chip")) select(n);
		});
		// two steps: the engine's name on the other block selects it, and
		// opens the drop-down only once the block is selected
		el.querySelector(".enginepick").addEventListener("click", (e) => {
			if (n === selected || !e.target.closest(".enginepick > button")) return;
			e.stopPropagation(); // before PickChip's own listener on the button
			PickChip.open?._close();
			select(n);
		}, { capture: true });
	}
	const soon = socket.batched(show); // both change in one patch load: once
	// Granular on OSC 2: a sample, or OSC 1's signal (layout.js source)
	body.dataset.gran2 = "sample";
	socket.onParam("/osc/2/gran/source", (v) => {
		const source = v > 0 ? "osc1" : "sample";
		if (source === body.dataset.gran2) return;
		body.dataset.gran2 = source;
		soon();
	});
	for (const [n, path] of Object.entries(ENGINE_PATHS)) {
		socket.onParam(path, (v) => {
			const key = modeKeyOf(v);
			if (key === body.dataset[`osc${n}`]) return; // every load sends it
			body.dataset[`osc${n}`] = key;
			soon();
		});
	}
	// each oscillator's tuning in its header, for when its faders are away:
	// the semitones, else the cents, nothing at 0
	const tune = {};
	const tuned = socket.batched(() => {
		for (const n of [1, 2]) {
			const t = [`/osc/${n}/tuning`, `/osc/${n}/tuning/fine`].map((p) => tune[p]).find((x) => /[1-9]/.test(x ?? ""));
			const text = t ?? "";
			for (const el of document.querySelectorAll(`.oscblock[data-osc-n="${n}"] .tuneval`)) el.textContent = text;
		}
	});
	for (const n of [1, 2]) {
		for (const p of [`/osc/${n}/tuning`, `/osc/${n}/tuning/fine`]) {
			socket.onLabel(p, (t) => {
				tune[p] = t;
				tuned();
			});
		}
	}
	show();
}

/** body data-* for the ghost controls (fader.css) */
function wireGhosts() {
	socket.onParam("/fx/delay/type", (v) => {
		document.body.dataset.delayType = v > 0 ? "digital" : "tape";
	});
	socket.onParam("/fx/chorus/ensemble", (v) => {
		document.body.dataset.chorusType = ["sweep", "ensemble", "flanger"][Math.round(v * 2)] || "sweep";
	});
	socket.onParam("/fx/reverb/type", (v) => {
		document.body.dataset.reverbType = ["room", "frost", "plate"][Math.round(clamp01(v) * 2)];
	});
	socket.onParam("/amp/lpg/mode", (v) => {
		document.body.dataset.ampMode = ["vca", "lpg", "lp"][Math.round(Math.max(0, Math.min(1, v)) * 2)] || "vca";
	});
	// Unison: from 2 voices (one step of 7 up)
	socket.onParam("/osc/unison", (v) => {
		document.body.dataset.unison = Math.round(v * 7) > 0 ? "on" : "off";
	});
	socket.onParam("/filter/parallel", (v) => {
		document.body.dataset.filterRouting = ["serial", "parallel", "perosc"][Math.round(v * 2)] || "serial";
	});
}

document.addEventListener("DOMContentLoaded", () => {
	socket.connect();
	if (isKiosk) {
		document.body.classList.add("kiosk");
		startActivityPing();
		initOnScreenKeyboard([document.getElementById("savename")]);
	}
	const isDesk = document.body.classList.contains("desk");
	if (isDesk) buildDeskPanes(document.getElementById("main"), 6);
	else buildFaderPages(document.getElementById("tabs"), document.getElementById("main"), document.getElementById("outstrip"));
	[...document.querySelectorAll(".tf")].forEach((el) => new TouchFader(el));
	initSlotList((el) => new TouchFader(el)); // the MTX page
	document.querySelectorAll(".toggle").forEach((el) => new Toggle(el));
	document.querySelectorAll(".select").forEach((el) => new Select(el));
	document.querySelectorAll(".pick").forEach((el) => new PickChip(el));
	// instance switches (Filter 1 / 2, LFO 1 / 2), one per module group of a page
	document.querySelectorAll(".mod .seg[data-group]").forEach((g) => initSegment(g, g.closest(".page")));
	// instance tabs of something that can be off (filters): dim while off
	document.querySelectorAll(".seg button[data-on]").forEach((b) => {
		const name = b.textContent;
		socket.onParam(b.dataset.on, (v) => {
			b.classList.toggle("off", v <= 0);
			b.title = v <= 0 ? `${name} is off (On, above Type)` : "";
		});
	});
	const tabs = initTabs(isDesk);
	if (isDesk) wirePaneZoom();
	initPatches();
	initSettings();
	initTempo();
	// Panic: All Sound Off + Reset All Controllers in the engine
	onPress(document.getElementById("btn-panic"), () => socket.send("/command/panic", 1));
	initSelectSheets();
	initOutStrip();
	initPads(); // first: the additive pads hold spectrum canvases the scopes draw into
	initFaderScopes();
	initSamples();
	initGrainView();
	initEnvGraphs();
	wireUnderFaders();
	initModSources(tabs);
	initModSheet((el) => new TouchFader(el));
	initRouting();
	initDriveCurve();
	wireOscBlocks();
	wireGhosts();
	wireInactive();
	// faders that do nothing while another parameter is 0 (Formant at Focus 0): dimmed, still usable
	document.querySelectorAll(".tf[data-idle-on], .toggle[data-idle-on]").forEach((el) => {
		const whenOn = "idleWhenOn" in el.dataset;
		socket.onParam(el.dataset.idleOn, (v) => el.classList.toggle("idle", whenOn ? v > 0 : v <= 0));
	});
	initTuringSteps();
	initLfoView();
	initModView();
	if (isDesk) {
		initLearn();
		initKeyboard(tabs.relayout);
	} else {
		initNoteStrip();
	}
});
