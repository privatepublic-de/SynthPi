// Shared controls (Toggle, Select), bound to synth parameters through
// data-osc attributes.

import { socket } from "./socket.js";

/** Keyboard use for a div control: focusable, Enter / Space click it. */
export function pressable(el, role) {
	el.tabIndex = 0;
	if (role) el.setAttribute("role", role);
	el.addEventListener("keydown", (e) => {
		if (e.key !== "Enter" && e.key !== " ") return;
		e.preventDefault();
		el.click();
	});
}

/** A wheel event's turn up (negative) or down. With Shift held, macOS hands
 * a mouse wheel's turn over as a sideways one of the same sign. */
export const wheelTurn = (e) => (e.shiftKey && !e.deltaY ? e.deltaX : e.deltaY);

/** fn when a finger lands on el, not when it lifts (a tap's click comes 80 to
 * 150 ms later), any finger: a second one's tap makes no click, so a switch
 * works while another finger holds a note. The mouse and the keyboard still
 * click. Not for lists that scroll, nor for what replaces, saves or deletes
 * (sliding off cancels a click) or opens something under the finger. */
export function onPress(el, fn) {
	let pressed = false;
	el.addEventListener("pointerdown", (e) => {
		pressed = e.pointerType === "touch";
		if (pressed) fn(e);
	});
	el.addEventListener("click", (e) => {
		if (!pressed || !e.detail) fn(e); // detail 0: the keyboard
		pressed = false;
	});
}

export class Toggle {
	constructor(element) {
		this.element = element;
		this.path = element.dataset.osc || null;
		this.value = false;
		if (element.tagName !== "BUTTON") pressable(element, "switch");
		this._setValue(false);
		// (a tap on a modulatable switch's name opens its routings: modsheet.js)
		onPress(element, (e) => e.target.closest?.(".modlink") || this._userSetValue(!this.value));
		if (this.path) {
			socket.onParam(this.path, (v) => this._setValue(v > 0));
		}
	}

	_userSetValue(v) {
		this._setValue(v);
		if (this.path) socket.send(this.path, v ? 1 : 0);
	}

	_setValue(v) {
		this.value = v;
		this.element.classList.toggle("selected", v);
		if (this.element.getAttribute("role") === "switch") this.element.setAttribute("aria-checked", String(v));
	}
}

// option glyphs of a select (layout.js strip, glyphs): two cycles of the wave
const glyph = (d) => `<svg viewBox="0 0 28 14" aria-hidden="true"><path d="${d}"/></svg>`;
/** an engine's drawing (layout.js ENGINES_SHOWN): its row in the drop-down,
 * its block's header, the Randomize button's tiles */
export const engineGlyph = (d) => `<svg viewBox="0 0 32 18" aria-hidden="true"><path d="${d}"/></svg>`;
export const GLYPHS = {
	Sine: glyph("M1 7 C3.3 1.7 5.2 1.7 7.5 7 S11.7 12.3 14 7 S18.2 1.7 20.5 7 S24.7 12.3 27 7"),
	Tri: glyph("M1 7 L4.5 3 L11.5 11 L18.5 3 L25.5 11 L27 9.3"),
	Saw: glyph("M1 11 L14 3 L14 11 L27 3 L27 11"),
	// narrower than half, as a pulse is drawn; its Shape fader sets the real width
	Pulse: glyph("M1 11 L1 3 L5 3 L5 11 L14 11 L14 3 L18 3 L18 11 L27 11"),
	Square: glyph("M1 11 L1 3 L7.5 3 L7.5 11 L14 11 L14 3 L20.5 3 L20.5 11 L27 11"),
	// the LFO's ramps (Up is the Saw) and its random steps
	Down: glyph("M1 3 L14 11 L14 3 L27 11 L27 3"),
	Up: glyph("M1 11 L14 3 L14 11 L27 3 L27 11"),
	"S&H": glyph("M1 8 L5.5 8 L5.5 4 L10 4 L10 10 L14.5 10 L14.5 5.5 L19 5.5 L19 11 L23.5 11 L23.5 6.5 L27 6.5"),
};

export class Select {
	constructor(element) {
		this.element = element;
		this.path = element.dataset.osc || null;
		// "Floor-stepped" mapping: engine reads the param as
		// `(int)(val * N)` (e.g. WaveTables waveset). Round-trip via
		// `(idx + 0.5) / N` on send and `floor(v * N)` on receive so every
		// option maps to a unique bucket and idx=N-1 doesn't overflow.
		this.stepFloor = element.dataset.stepFloor !== undefined;
		// "Cut" mapping: the engine reads the param as `(int)(val * (N - 1))`
		// (the LFO's shape), so .3 is the second of six, not the third. Only
		// the way in differs: what a pick sends is the same either way
		this.stepCut = element.dataset.stepCut !== undefined;
		const options = element.dataset.list.split(",");
		this.optionCount = options.length;
		// the switches under the options (.switches, layout.js foot) stay last;
		// one over them (.lead) is first already
		const foot = element.querySelector(":scope > .switches:not(.lead)");
		const glyphs = element.dataset.glyphs !== undefined;
		options.forEach((opt, i) => {
			const html = glyphs && GLYPHS[opt]
				? `<div class="option" data-value="${i}" title="${opt}" aria-label="${opt}">${GLYPHS[opt]}</div>`
				: `<div class="option" data-value="${i}">${opt}</div>`;
			if (foot) foot.insertAdjacentHTML("beforebegin", html);
			else element.insertAdjacentHTML("beforeend", html);
		});
		this.optionElements = element.querySelectorAll(".option");
		element.setAttribute("role", "radiogroup");
		if (element.dataset.label) element.setAttribute("aria-label", element.dataset.label);
		this.optionElements.forEach((optEl) => {
			pressable(optEl, "radio");
			onPress(optEl, () => this._userSetValue(parseInt(optEl.dataset.value)));
		});
		this._setSelected(0);
		if (this.path) {
			socket.onParam(this.path, (v) => {
				const idx = this.stepFloor
					? Math.min(Math.floor(v * this.optionCount), this.optionCount - 1)
					: this.stepCut
						? Math.max(0, Math.min(this.optionCount - 1, Math.floor(v * (this.optionCount - 1) + 1e-3)))
						: Math.round(v * (this.optionCount - 1));
				this._setSelected(idx);
			});
		}
	}

	_userSetValue(idx) {
		this._setSelected(idx);
		if (this.path) {
			const v = this.stepFloor
				? (idx + 0.5) / this.optionCount
				: idx / (this.optionCount - 1);
			socket.send(this.path, v);
		}
	}

	_setSelected(idx) {
		this.selectedIndex = idx;
		this.optionElements.forEach((optEl) => {
			const on = parseInt(optEl.dataset.value) === idx;
			optEl.classList.toggle("selected", on);
			optEl.setAttribute("aria-checked", String(on));
		});
	}
}
