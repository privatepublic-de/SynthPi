// Entry point of both UIs, built from the same module layout (layout.js):
//  - fader.html: the Raspberry Pi 800×480 touchscreen. Pages of modules on a
//    fixed column grid, large vertical faders with relative drag.
//  - index.html (body.desk): the desktop. The same pages in two panes side
//    by side, each with its own tabs, plus the on-screen keyboard, MIDI
//    learn and an overview of the whole matrix on the MTX page.
// Shared: socket / controls / patch & settings dialogs, Out strip, envelope
// graphs, scopes.

import { socket, formatLabel } from "./socket.js";
import { Toggle, Select, GLYPHS } from "./controls.js";
import { initPatches } from "./patches.js";
import { initSettings } from "./settings.js";
import { initTempo } from "./tempo.js";
import { PATHS, isDepth, depthText, depthLabel, curvedText } from "./matrix.js";
import { MATRIX, ADD_DESTS, ADD_MTX_COLUMNS, SHAPE_COLUMNS, ENGINE_PATHS, engineOf, modeKeyOf, shapeColumnName, cellRead } from "./layout.js";
import { buildFaderPages, buildDeskPanes } from "./layout-render.js";
import { initLearn } from "./learn.js";
import { initKeyboard } from "./keyboard.js";
import { isKiosk, startActivityPing } from "./kiosk.js";
import { initSamples } from "./samples.js";
import { initGrainView } from "./grainview.js";
import { initSelectSheets } from "./selectsheet.js";
import { initOnScreenKeyboard } from "./osk.js";
import { initFaderScopes } from "./fader-scope.js";
import { initEnvGraphs } from "./envgraph.js";
import { initPads } from "./fader-pads.js";
import { initAddMods } from "./addmods.js";
import { initModSources, routedColumns, watchSource } from "./modsources.js";
import { initModSheet } from "./modsheet.js";
import { initRouting } from "./routing.js";
import { initTuringSteps } from "./turing.js";
import { initLfoView } from "./lfoview.js";
import { initModView } from "./modview.js";
import { initNoteStrip } from "./notestrip.js";

const OSC_KEY = "synthpi.fader.osc";
const PAGE_KEY = "synthpi.fader.page";
const DESK_PANES_KEY = "synthpi.desk.panes";
// window height from which the desktop stacks two rows of panes
const DESK_TWO_ROWS_H = 940;
// Matrix sources and target groups come from layout.js (MATRIX).
const MTX_GROUPS = MATRIX.groups;
const MTX_SOURCES = MATRIX.sources;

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
		Trapez: capGlyph("M2 12 L8 2 L20 2 L26 12"),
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
			this.el.innerHTML = '<span class="db-name"></span><span class="db-value"></span><span class="db-fine" hidden></span>';
			[this.name, this.value, this.fineEl] = this.el.children;
			document.body.appendChild(this.el);
		}
		// the page's colour (--color is set on the page, the bubble is on the body)
		this.el.style.setProperty("--color", getComputedStyle(fader.el).getPropertyValue("--color"));
		this.name.textContent = fader.labelEl.textContent;
		this.text(fader.capValue());
		this.fine("");
		this.el.hidden = false;
		this.move(e);
		return true;
	},
	text(t) {
		this.value.textContent = t;
	},
	/** the fine control's speed ("×¼"), "" at full speed */
	fine(t) {
		if (this.fineText === t) return;
		this.fineText = t;
		this.fineEl.textContent = t;
		this.fineEl.hidden = !t;
	},
	/** above the finger, kept on screen; beside it where there's no room above */
	move(e) {
		const w = this.el.offsetWidth;
		const h = this.el.offsetHeight;
		const gap = 56; // clears a fingertip
		let x = e.clientX - w / 2;
		let y = e.clientY - gap - h;
		if (y < 4) {
			y = Math.max(4, e.clientY - h / 2);
			x = e.clientX + gap / 2 + w < innerWidth ? e.clientX + gap / 2 : e.clientX - gap / 2 - w;
		}
		x = Math.min(Math.max(4, x), innerWidth - w - 4);
		this.el.style.transform = `translate(${Math.round(x)}px, ${Math.round(y)}px)`;
	},
	hide() {
		if (this.el) this.el.hidden = true;
	},
};

/**
 * Touch fader, vertical; .horiz: horizontal (left = 0). Drag is relative (moves from the current value, the
 * first touch never jumps; past an end it holds until the finger comes back);
 * double-tap resets to centre (bipolar) or 0; the finger beside the fader
 * moves it slower (fine control, FINE), and the small twitch of a lifting
 * finger is taken back (lift-off settle, LIFT_MS); the
 * mouse wheel (desktop) moves it in 0..127 steps, with Shift one at a time.
 * data-push-return (the pitch wheels: the keyboard row, the note strip): springs back
 * to its rest (centre / 0) on release, and takes no mouse wheel.
 * Value display: server label (/label<path>) when available, else 0..127,
 * signed % for bipolar (a matrix depth: as the engine applies it, matrix.js depthText;
 * Pitch 2 in st; Env Amount and Stretch on their curves, curvedText),
 * "a : b" for mix faders.
 * Mix faders (OSC 1·2, Filter 1·2) are drawn centred and upside down: the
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
						this.cap.textContent = t;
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
		this.scale = 1;
		// recent moves for the settle: time, raw finger travel so far, value after it
		this.hist = [[now, 0, this.value]];
		this.travelled = 0;
	}

	/** finger speed factor from its distance beside the track */
	_fineScale(e) {
		if (!this.fineOn) return 1;
		const c = this.horiz ? e.clientY : e.clientX;
		const d = Math.max(this.side[0] - c, c - this.side[1], 0);
		for (const [at, scale, text] of FINE) {
			if (d > at) {
				if (this.bubble) dragBubble.fine(text);
				return scale;
			}
		}
		if (this.bubble) dragBubble.fine("");
		return 1;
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
		if (this.bubble) dragBubble.move(e);
		const step = Math.abs(c - this.last);
		this.moved += step;
		this.travelled += step;
		// pos is not clamped: dragging past an end keeps counting, and the
		// value only leaves the end once the finger is back where it got
		// there. A clamped pos turned any jitter beyond the end (the panel
		// edge, a finger rolling) straight into movement off the end.
		this.pos += dir * (c - this.last) * this._fineScale(e);
		this.last = c;
		const v = this._valueOf(this.pos);
		if (this.fineOn) {
			const h = this.hist;
			h.push([performance.now(), this.travelled, v]);
			// keep what the settle looks back on, and a little more
			while (h.length > 2 && h[1][0] < h[h.length - 1][0] - LIFT_MS - SETTLE_MS - 50) h.shift();
		}
		if (v === this.value) return;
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
		if (this.bubble) dragBubble.hide();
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
		this.wheel += this.horiz ? e.deltaX || -e.deltaY : -e.deltaY;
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
		if (this.mix) {
			const p = Math.round(v * 100);
			this.cap.textContent = `${100 - p}:${p}`;
		} else if (this.bipolar && isDepth(this.path)) {
			this.cap.textContent = depthText(this.path, v); // as the engine applies it
			this.capText = depthLabel(this.path, v); // with its unit: bubble, aria
		} else if (this.bipolar && curvedText(this.path, v) !== null) {
			this.cap.textContent = curvedText(this.path, v); // Env Amount, Stretch
		} else if (this.bipolar) {
			const p = Math.round((v - 0.5) * 200);
			this.cap.textContent = p > 0 ? `+${p}` : `${p}`;
		} else {
			this.cap.textContent = Math.round(127 * v);
		}
		this._valueText();
	}

	_valueText() {
		this.el.setAttribute("aria-valuetext", this.capValue());
		if (this.bubble) dragBubble.text(this.capValue());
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
 * three columns, two rows; layout-render.js buildDeskPanes makes them all),
 * each with its own tabs; a page lives in one pane at a time and moves into
 * the pane that shows it. Choosing a page another pane shows swaps the two.
 * Returns the panes in use (a getter: the count follows the window) and
 * show(pane, id).
 */
function initTabs(isDesk) {
	const pages = [...document.querySelectorAll(".page")];
	const byId = (id) => pages.find((p) => p.dataset.page === id);
	const all = isDesk
		? [...document.querySelectorAll(".pane")].map((el) => ({ el, nav: el.querySelector("nav"), body: el.querySelector(".pane-body"), page: null }))
		: [{ el: null, nav: document.getElementById("tabs"), body: null, page: null }];
	let panes = isDesk ? [] : all;
	const key = isDesk ? DESK_PANES_KEY : PAGE_KEY;
	const refresh = () => {
		for (const pane of panes) {
			pane.nav.querySelectorAll("button").forEach((t) => {
				const elsewhere = panes.some((q) => q !== pane && q.page === t.dataset.page);
				t.classList.toggle("on", t.dataset.page === pane.page);
				t.classList.toggle("elsewhere", elsewhere);
				t.title = elsewhere ? "Shown in another pane: click to swap the two" : "";
			});
		}
		pages.forEach((p) => p.classList.toggle("shown", panes.some((q) => q.page === p.dataset.page)));
		store(key, panes.map((q) => q.page).join(","));
		fitLabels();
	};
	const place = (pane, id) => {
		pane.page = id;
		if (pane.body) pane.body.appendChild(byId(id));
	};
	const show = (pane, id) => {
		if (pane.page === id) return;
		const other = panes.find((q) => q !== pane && q.page === id);
		if (other) place(other, pane.page);
		place(pane, id);
		refresh();
	};
	all.forEach((pane) => pane.nav.querySelectorAll("button").forEach((t) => t.addEventListener("click", () => show(pane, t.dataset.page))));
	// pages for panes that have none yet: the saved ones first, then the
	// tabs in order
	const ids = [...all[0].nav.querySelectorAll("button")].map((b) => b.dataset.page);
	// (the OSC page was one page per engine once: "oscx", "add", …)
	const resolve = (id) => (ids.includes(id) ? id : /^(osc|add)/.test(id) ? "osc" : null);
	const saved = (store(key) || "").split(",").map(resolve).filter(Boolean);
	const fill = () => {
		for (const pane of panes) {
			if (pane.page) continue;
			const id = [...saved, ...ids].find((x) => !panes.some((q) => q.page === x));
			if (id) place(pane, id);
		}
	};
	if (!isDesk) {
		place(all[0], saved[0] || "osc");
		refresh();
		return { get panes() { return panes; }, show };
	}
	const main = document.getElementById("main");
	const layout = () => {
		const { cols, rows } = deskGrid();
		const n = Math.min(cols * rows, all.length);
		main.style.setProperty("--cols", String(cols));
		main.style.setProperty("--rows", String(rows));
		all.forEach((pane, i) => {
			const used = i < n;
			pane.el.hidden = !used;
			pane.el.classList.toggle("c1", i % cols === 0);
			pane.el.classList.toggle("r1", i < cols);
			if (!used) pane.page = null;
		});
		if (n === panes.length) return;
		panes = all.slice(0, n);
		fill();
		refresh();
	};
	layout();
	let timer = 0;
	window.addEventListener("resize", () => {
		clearTimeout(timer);
		timer = setTimeout(() => {
			layout();
			fitLabels(); // the columns changed, also with the same panes
		}, 150);
	});
	return { get panes() { return panes; }, show };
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
function fitLabels() {
	if (fitQueued) return;
	fitQueued = true;
	requestAnimationFrame(() => {
		fitQueued = false;
		// the desktop matrix's column heads too: a word wider than its
		// ~23 px column in a narrow pane ("Amount", "Stretch") steps down;
		// and an option list's words ("Ensemble" in a two-column desktop pane)
		document.querySelectorAll(".page.shown:not(.mtx) .tf > label, .page.shown .mtx-map > .mtx-col, .page.shown .select > .option:not(:has(svg))").forEach((l) => {
			if (!l.clientWidth) return;
			l.classList.remove("fit-1", "fit-2");
			if (!tooWide(l)) return;
			l.classList.add("fit-1");
			if (tooWide(l)) l.classList.replace("fit-1", "fit-2");
		});
	});
}

/** Desktop pane grid for the window: columns of at least ~560 px (one below
 * 1180 px, like the Pi), and a second row once both rows get pages about
 * 80 % of the Pi's height. */
function deskGrid() {
	const w = window.innerWidth;
	const h = window.innerHeight;
	const cols = w < 1180 ? 1 : w < 2100 ? 2 : 3;
	const rows = cols > 1 && h >= DESK_TWO_ROWS_H ? 2 : 1;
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
			target.style.setProperty("--pz", String(Math.floor(z * 20) / 20));
		}
	});
	document.querySelectorAll(".pane-body").forEach((b) => ro.observe(b));
}

/** A short fader under a column's switches (layout.js `under`: the Turing
 * Lag) starts level with the envelope faders beside it: its module's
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
	buttons.forEach((b) => b.addEventListener("click", () => show(b.dataset.sub)));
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
		this.options.forEach((opt, i) => {
			const b = document.createElement("button");
			b.textContent = opt;
			b.dataset.value = i;
			b.addEventListener("click", (e) => {
				e.stopPropagation();
				this._choose(i);
			});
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
		this.button.innerHTML = `${this.options[i]}<span class="caret">▾</span>`;
		if (this.el.dataset.name) this.button.ariaLabel = `${this.el.dataset.name}: ${this.options[i]}`;
		this.menu.querySelectorAll("button").forEach((b, j) => b.classList.toggle("on", j === i));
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

/** MTX page: source segment + one module per target group, per source;
 * the desktop adds the overview (matrixMap) between them. */
function buildMatrix(isDesk) {
	const page = document.querySelector('.page[data-page="mtx"]');
	const seg = page.querySelector(".sources");
	const srcTabs = [];
	MTX_SOURCES.forEach((name, r) => {
		const b = document.createElement("button");
		b.dataset.sub = String(r);
		b.dataset.modSrc = name; // its count badge (modsources.js)
		b.innerHTML = `${name}<span class="mc">0</span>`;
		srcTabs.push(b);
		seg.appendChild(b);
	});
	const map = isDesk ? matrixMap(page, seg) : null;
	wireLfoMute(page, srcTabs, map);
	for (const [title, targets] of MTX_GROUPS) {
		const mod = document.createElement("div");
		mod.className = "mod";
		mod.style.setProperty("--span", targets.length);
		mod.dataset.half = String(halfOf(MTX_GROUPS.findIndex(([t]) => t === title)));
		mod.innerHTML = `<header><span class="t">${title}</span></header>`;
		targets.forEach(([c, label], col) => {
			MTX_SOURCES.forEach((_name, r) => {
				const path = PATHS[r][c];
				const el = document.createElement("div");
				el.className = path ? "tf narrow sub" : "na sub";
				el.dataset.sub = String(r);
				el.style.gridColumn = String(col + 1);
				if (path) {
					el.dataset.osc = path;
					el.dataset.label = label;
					el.dataset.mtxCol = String(c);
					el.dataset.bipolar = "";
				} else {
					el.innerHTML = `<span>${label}</span>`;
				}
				mod.appendChild(el);
			});
		});
		page.appendChild(mod);
	}
	initSegment(seg, page);
	map?.select("0");
	if (!isDesk) matrixHalves(page);
	layoutMatrix();
}

/** the Pi's matrix half (MATRIX.halves) of group g */
function halfOf(g) {
	let end = 0;
	for (const [h, [, n]] of MATRIX.halves.entries()) if (g < (end += n)) return h;
	return MATRIX.halves.length - 1;
}

const mtx = { half: null, dead: new Set() }; // half: null on the desktop (all groups)

/** the MTX page's grid columns: the shown groups' targets, a dead column
 * (named "—" with this engine) at half width, its room to the live ones (the
 * modules and the desktop overview are subgrids of these columns) */
function layoutMatrix() {
	const page = document.querySelector('.page[data-page="mtx"]');
	if (!page) return;
	const cols = MTX_GROUPS.filter((_g, i) => mtx.half === null || halfOf(i) === mtx.half)
		.flatMap(([, targets]) => targets)
		.map(([c]) => (mtx.dead.has(String(c)) ? "minmax(0, 0.5fr)" : "minmax(0, 1fr)"));
	page.style.gridTemplateColumns = cols.join(" ");
}

/** Pi: a row of two tabs under the source tabs shows one half of the
 * target groups each (the source row needs its full width for its nine tabs
 * and their badges): pick a source, then its targets; showInMatrix shows
 * the half of a column (an mtx-column event). Each tab's badge counts the
 * picked source's routings in its half, so a hidden one is never a guess. */
function matrixHalves(page) {
	const sw = document.createElement("div");
	sw.className = "mtx-halves seg";
	sw.setAttribute("role", "tablist");
	sw.setAttribute("aria-label", "Matrix targets");
	MATRIX.halves.forEach(([label], h) => {
		const b = document.createElement("button");
		b.type = "button";
		b.setAttribute("role", "tab");
		b.dataset.half = String(h);
		b.innerHTML = `${label}<span class="mc">0</span>`;
		sw.appendChild(b);
	});
	// matrix column → its half
	const halfOfCol = new Map();
	MTX_GROUPS.forEach(([, targets], g) => targets.forEach(([c]) => halfOfCol.set(Number(c), halfOf(g))));
	const counts = () => {
		const r = Number(page.querySelector(".sources button.on")?.dataset.sub ?? 0);
		const n = MATRIX.halves.map(() => 0);
		for (const c of routedColumns(r)) n[halfOfCol.get(c) ?? 0]++;
		sw.querySelectorAll("button").forEach((b, h) => {
			const mc = b.querySelector(".mc");
			const t = String(n[h]);
			if (mc.textContent !== t) mc.textContent = t; // touch only what changed: Pi repaints
			b.classList.toggle("mod-live", n[h] > 0);
		});
	};
	page.querySelector(".sources").addEventListener("click", counts); // after the tab's own handler
	MTX_SOURCES.forEach((_n, r) => watchSource(r, counts));
	page.querySelector(".sources").after(sw);
	page.classList.add("halves");
	const show = (h) => {
		mtx.half = h;
		sw.querySelectorAll("button").forEach((b) => {
			const on = Number(b.dataset.half) === h;
			b.classList.toggle("on", on);
			b.ariaSelected = String(on);
		});
		page.querySelectorAll(".mod[data-half]").forEach((m) => m.classList.toggle("hidden", Number(m.dataset.half) !== h));
		layoutMatrix();
	};
	sw.addEventListener("click", (e) => {
		const b = e.target.closest("button");
		if (b) show(Number(b.dataset.half));
	});
	counts();
	page.addEventListener("mtx-column", (e) => {
		const m = page.querySelector(`.tf[data-mtx-col="${e.detail}"]`)?.closest(".mod");
		if (m) show(Number(m.dataset.half));
	});
	show(0);
}

/** column names too wide for a narrow pane's 21 columns, with a soft hyphen
 * where they may break ("Ring-" "mod") */
// soft hyphens for the words too wide for a narrow pane's ~23 px column
const HEAD_BREAKS = {
	Feedback: "Feed\u00adback", Ringmod: "Ring\u00admod", Volume: "Vol\u00adume",
	Formant: "For\u00admant", Position: "Posi\u00adtion", Amount: "A\u00admount",
};
const headText = (name) => name.replace(/[A-Za-z]+/g, (w) => HEAD_BREAKS[w] ?? w);

/**
 * Desktop MTX page: every source × target at once, read as a table. The
 * target groups and names head the columns, one row per source below
 * (its name on the left picks it: the source tabs are hidden), the faders of
 * the picked source under the table in the same columns. A cell draws its
 * amount like a tiny bipolar fader (up from the middle for positive, down
 * for negative); a click on a cell picks its source and points at its fader.
 */
function matrixMap(page, seg) {
	const map = document.createElement("div");
	map.className = "mtx-map";
	const cols = MTX_GROUPS.flatMap(([, targets]) => targets.map(([c, label]) => ({ c, label })));
	const tab = (r) => seg.querySelector(`button[data-sub="${r}"]`);
	const ROW0 = 3; // rows 1-2: group titles, target names
	// column heads: group titles over their columns, then the target names
	// (wireMatrixTargets names the Shape columns, as the faders)
	const heads = {};
	let k0 = 1;
	for (const [title, targets] of MTX_GROUPS) {
		const g = document.createElement("div");
		g.className = "mtx-group";
		g.textContent = title;
		g.style.gridArea = `1 / ${k0} / 2 / span ${targets.length}`;
		map.appendChild(g);
		targets.forEach(([c, label], i) => {
			const h = document.createElement("div");
			h.className = "mtx-col";
			h.dataset.c = String(c);
			h.dataset.label = label;
			h.textContent = headText(label);
			h.style.gridArea = `2 / ${k0 + i}`;
			map.appendChild(h);
			heads[c] = h;
		});
		k0 += targets.length;
	}
	const rows = [];
	MTX_SOURCES.forEach((name, r) => {
		const row = [];
		// the picked row's band, under its name and cells
		const band = document.createElement("span");
		band.className = "mtx-band";
		band.dataset.r = String(r);
		band.style.gridArea = `${r + ROW0} / 1 / ${r + ROW0 + 1} / -1`;
		map.appendChild(band);
		row.push(band);
		const src = document.createElement("button");
		src.type = "button";
		src.className = "mtx-map-src";
		src.dataset.r = String(r);
		src.dataset.modSrc = name; // its count badge (modsources.js)
		src.innerHTML = `${name}<span class="mc">0</span>`;
		src.style.gridArea = `${r + ROW0} / 1`;
		src.addEventListener("click", () => tab(r).click());
		map.appendChild(src);
		row.push(src);
		cols.forEach(({ c, label: colLabel }, k) => {
			const path = PATHS[r][c];
			const cell = document.createElement(path ? "button" : "span");
			cell.className = path ? "mtx-cell" : "mtx-cell off";
			cell.dataset.r = String(r);
			cell.dataset.c = String(c);
			cell.style.gridArea = `${r + ROW0} / ${k + 1}`;
			row.push(cell);
			map.appendChild(cell);
			if (!path) return;
			cell.type = "button";
			cell.innerHTML = "<i></i>";
			cell.setAttribute("aria-label", `${name} to ${colLabel}`);
			const fill = cell.firstChild;
			let value = 0.5;
			socket.onParam(path, (v) => {
				value = v;
				const d = v - 0.5;
				cell.classList.toggle("set", Math.abs(d) > 0.004);
				fill.style.top = d > 0 ? `${50 - d * 100}%` : "50%";
				fill.style.height = `${Math.abs(d) * 100}%`;
			});
			// the fader's label: what the column modulates now
			const fader = () => page.querySelector(`.tf[data-osc="${path}"]`);
			const amount = () => depthLabel(path, value);
			cell.addEventListener("focus", () => cell.setAttribute("aria-label", `${name} to ${fader()?.ariaLabel} ${amount()}`));
			cell.addEventListener("pointerenter", () => {
				cell.title = `${name} → ${fader()?.ariaLabel} ${amount()}`;
				heads[c].classList.add("hint");
				src.classList.add("hint");
			});
			cell.addEventListener("pointerleave", () => {
				heads[c].classList.remove("hint");
				src.classList.remove("hint");
			});
			cell.addEventListener("click", () => {
				tab(r).click();
				const f = fader();
				f.classList.remove("pointed");
				void f.offsetWidth; // restart the animation
				f.classList.add("pointed");
			});
		});
		rows.push(row);
	});
	seg.after(map);
	// beside the faders: whose they are
	const who = document.createElement("div");
	who.className = "mtx-who";
	page.appendChild(who);
	const select = (sub) => {
		rows.forEach((row, r) => row.forEach((el) => el.classList.toggle("cur", String(r) === sub)));
		who.textContent = `${MTX_SOURCES[Number(sub)]} to`;
		who.dataset.r = sub;
	};
	seg.querySelectorAll("button").forEach((b) => b.addEventListener("click", () => select(b.dataset.sub)));
	return { select, el: map };
}

/**
 * Names the matrix Shape columns after what they move in each oscillator's
 * engine ("Shape 1", "Amount 2"; additive: its picks, "Formant 1";
 * layout.js shapeColumnName). A column the engine doesn't read is named "—"
 * and drawn dimmed (.dead), its overview cells too; so is a source the
 * engine doesn't read in a column it reads (layout.js cellRead: Excite).
 */
function wireMatrixTargets(faders) {
	const dest = {};
	let drawn = null; // engines and picks last named: a patch load of the same engines changes nothing
	const relabel = () => {
		const state = `${engineOf(1)} ${engineOf(2)} ${JSON.stringify(dest)}`;
		if (state === drawn) return;
		drawn = state;
		mtx.dead.clear();
		for (const col of Object.keys(SHAPE_COLUMNS)) {
			// may break after "/" ("Odd/" + "Even 1"): matrix columns are narrow
			const name = shapeColumnName(col, dest[col])?.replace("/", "/\u200b") ?? "—";
			const dead = name === "—";
			if (dead) mtx.dead.add(col);
			for (const f of faders) {
				if (f.el.dataset.mtxCol !== col) continue;
				f.setLabel(name);
				// a source this engine doesn't read in the column (Excite) too
				f.el.classList.toggle("dead", dead || !cellRead(col, f.el.dataset.sub));
			}
			document.querySelectorAll(`.mtx-col[data-c="${col}"]`).forEach((h) => {
				h.textContent = headText(name);
				h.classList.toggle("dead", dead);
			});
			document.querySelectorAll(`.mtx-cell[data-c="${col}"]`).forEach((c) => c.classList.toggle("dead", dead || !cellRead(col, c.dataset.r)));
		}
		layoutMatrix();
		fitLabels(); // the heads' names changed
	};
	const soon = socket.batched(relabel);
	// a depth left in a column the engine doesn't read keeps its fader
	// (dimmed) so it can be seen and set back; an unused one shows its name alone
	for (const f of faders) {
		if (!(f.el.dataset.mtxCol in SHAPE_COLUMNS) || !f.el.dataset.osc) continue;
		socket.onParam(f.el.dataset.osc, (v) => f.el.classList.toggle("set", Math.abs(v - 0.5) > 0.004));
	}
	for (const [col, [path]] of Object.entries(ADD_MTX_COLUMNS)) {
		socket.onParam(path, (v) => {
			dest[col] = Math.round(v * (ADD_DESTS.length - 1));
			soon();
		});
	}
	for (const path of Object.values(ENGINE_PATHS)) socket.onParam(path, soon);
	relabel();
}

/**
 * MTX: an LFO's routings only move anything while its Depth (MOD page) is
 * up, or something modulates that Depth (the matrix "LFO n Depth" column).
 * Otherwise its source tab, its faders and its overview row are dimmed
 * (modsources.js works out the state and its badges and pills).
 */
function wireLfoMute(page, tabs, map) {
	[0, 1].forEach((r) =>
		watchSource(r, ({ muted }) => {
			const tab = tabs[r];
			tab.classList.toggle("muted", muted);
			tab.title = muted ? `${MTX_SOURCES[r]} Depth is 0 (MOD page): its routings do nothing` : "";
			page.classList.toggle(`mute-${r}`, muted);
			map?.el.classList.toggle(`mute-${r}`, muted);
		}),
	);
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
			const shown = (p) => (p.dataset.engine ?? engine) === engine && (on || !p.classList.contains("side"));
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
			const t = [`/osc/${n}/tuning`, `/osc/${n}/tuning/fine`].map((p) => tune[p]).find((x) => x && parseFloat(x));
			const text = t ? (parseFloat(t) > 0 && !t.startsWith("+") ? `+${t}` : t) : "";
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
	buildMatrix(isDesk);
	const faders = [...document.querySelectorAll(".tf")].map((el) => new TouchFader(el));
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
	document.getElementById("btn-panic").addEventListener("click", () => socket.send("/command/panic", 1));
	initSelectSheets();
	initOutStrip();
	initPads(); // first: the additive pads hold spectrum canvases the scopes draw into
	initFaderScopes();
	initSamples();
	initGrainView();
	initEnvGraphs();
	wireUnderFaders();
	initAddMods();
	initModSources(tabs);
	initModSheet((el) => new TouchFader(el));
	initRouting();
	wireOscBlocks();
	wireGhosts();
	wireMatrixTargets(faders);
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
		initKeyboard();
	} else {
		initNoteStrip();
	}
});
