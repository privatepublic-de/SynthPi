// Note strip for the Pi touch screen (fader.html): an optional two-row
// keyboard docked under the page, opened from the top bar's keyboard button.
// Naturals on the bottom row, sharps in the top row between them (holes at
// E–F and B–C), 11 naturals = C to F an octave up. Same protocol as the
// desktop piano: /play/note/<n>=1|0, highlights follow the server's echo.
//
// Touch: every finger plays its own note; sliding a finger across the pads
// moves the note with it (glissando). Where a finger lands on a pad sets
// the note's velocity (velocity.js: soft at the top edge, hard at the
// bottom). Mod is the mod wheel: it stays where it is left. Hold latches: a tap toggles a note,
// switching Hold off releases them. No transitions or animation anywhere —
// repaints on the Pi starve the audio thread.

import { socket } from "./socket.js";
import { velocityAt } from "./velocity.js";

const OPEN_KEY = "synthpi.fader.notestrip";
const OCT_KEY = "synthpi.fader.notestrip.octave";
const NATURALS = [0, 2, 4, 5, 7, 9, 11];
const NATURAL_COUNT = 11;
const MIN_OCT = 0; // C-1 … the top key (F, an octave up) stays below 128
const MAX_OCT = 8;

const store = (key, value) => {
	try {
		if (value === undefined) return localStorage.getItem(key);
		localStorage.setItem(key, value);
	} catch (e) {
		return null;
	}
};

class NoteStrip {
	constructor(root, button) {
		this.root = root;
		this.button = button;
		this.keysEl = root.querySelector(".ns-keys");
		this.octLabel = root.querySelector(".ns-oct");
		this.holdBtn = root.querySelector(".ns-hold");
		const saved = parseInt(store(OCT_KEY), 10);
		this.octave = Number.isNaN(saved) ? 3 : Math.min(MAX_OCT, Math.max(MIN_OCT, saved));
		this.hold = false;
		this.fingers = new Map(); // pointerId → note
		this.fingerVel = new Map(); // pointerId → velocity of its touch-down
		this.count = new Uint8Array(128); // fingers per note
		this.latched = new Set();
		this.sounding = new Uint8Array(128); // server echo, for highlights
		this.keyOf = new Map(); // note → element

		this._build();
		for (let n = 0; n < 128; n++) {
			socket.onParam(`/play/note/${n}`, (v) => {
				this.sounding[n] = v > 0 ? 1 : 0;
				const el = this.keyOf.get(n);
				if (el) el.classList.toggle("on", v > 0);
			});
		}
		socket.onCommand("/play/allnotesoff", () => this._forget());

		this.keysEl.addEventListener("pointerdown", (e) => this._down(e));
		// on window: a finger that slides off the strip still ends its note
		window.addEventListener("pointermove", (e) => this._move(e));
		window.addEventListener("pointerup", (e) => this._up(e));
		window.addEventListener("pointercancel", (e) => this._up(e));
		root.querySelector(".ns-down").addEventListener("click", () => this._shift(-1));
		root.querySelector(".ns-up").addEventListener("click", () => this._shift(1));
		this.holdBtn.addEventListener("click", () => this._setHold(!this.hold));
		button.addEventListener("click", () => this.show(root.hidden));
		window.addEventListener("blur", () => this._releaseFingers());
		document.addEventListener("visibilitychange", () => {
			if (document.hidden) this._releaseFingers();
		});

		this.show(store(OPEN_KEY) === "1");
	}

	show(open) {
		const wasOpen = !this.root.hidden;
		this.root.hidden = !open;
		document.body.classList.toggle("notestrip-open", open);
		this.button.classList.toggle("on", open);
		this.button.setAttribute("aria-pressed", open ? "true" : "false");
		store(OPEN_KEY, open ? "1" : "0");
		if (!open) {
			this._releaseFingers();
			this._setHold(false);
			// the strip's Mod goes back to 0 with it: a wheel left up and no
			// longer shown would colour every patch
			if (wasOpen && socket.value("/play/mod/wheel") > 0) socket.send("/play/mod/wheel", 0);
		}
	}

	_build() {
		const base = 12 * (this.octave + 1); // MIDI 60 = C4
		this.keyOf.clear();
		const frag = document.createDocumentFragment();
		for (let i = 0; i < NATURAL_COUNT; i++) {
			const step = i % 7;
			const note = base + 12 * Math.floor(i / 7) + NATURALS[step];
			frag.appendChild(this._key(note, "nat", i * 2 + 1, step === 0 ? `C${Math.floor(note / 12) - 1}` : ""));
			// a sharp after C, D, F, G, A — not after E and B, not after the last key
			if (step !== 2 && step !== 6 && i < NATURAL_COUNT - 1) {
				frag.appendChild(this._key(note + 1, "sharp", i * 2 + 2, ""));
			}
		}
		this.keysEl.replaceChildren(frag);
		this.octLabel.textContent = `C${this.octave}`;
	}

	_key(note, kind, col, label) {
		const el = document.createElement("div");
		el.className = `ns-key ${kind}${label ? " c" : ""}`;
		el.style.gridColumn = `${col} / span 2`;
		el.dataset.note = note;
		if (label) el.textContent = label;
		if (this.sounding[note] || this.latched.has(note)) el.classList.add("on");
		this.keyOf.set(note, el);
		return el;
	}

	_keyAt(x, y) {
		const el = document.elementFromPoint(x, y);
		return el && el.classList.contains("ns-key") && this.keysEl.contains(el) ? el : null;
	}

	_noteAt(x, y) {
		const el = this._keyAt(x, y);
		return el ? +el.dataset.note : -1;
	}

	/** velocity of a finger at clientY on the key of `note` */
	_vel(note, y) {
		const el = this.keyOf.get(note);
		return el ? velocityAt(el, y) : 1;
	}

	_on(note, vel) {
		if (this.count[note]++ === 0 && !this.latched.has(note)) socket.send(`/play/note/${note}`, vel);
	}

	_off(note) {
		if (this.count[note] === 0) return;
		if (--this.count[note] === 0 && !this.latched.has(note)) socket.send(`/play/note/${note}`, 0);
	}

	_down(e) {
		e.preventDefault();
		const note = this._noteAt(e.clientX, e.clientY);
		if (note < 0) return;
		if (this.hold) {
			// latch: a tap toggles the note, no glissando
			if (this.latched.delete(note)) {
				if (this.count[note] === 0) socket.send(`/play/note/${note}`, 0);
			} else {
				if (this.count[note] === 0) socket.send(`/play/note/${note}`, this._vel(note, e.clientY));
				this.latched.add(note);
			}
			return;
		}
		// pointer capture would pin move events to the first key; release it
		// so elementFromPoint follows the finger across the pads
		if (e.target.hasPointerCapture && e.target.hasPointerCapture(e.pointerId)) {
			e.target.releasePointerCapture(e.pointerId);
		}
		const vel = this._vel(note, e.clientY);
		this.fingers.set(e.pointerId, note);
		this.fingerVel.set(e.pointerId, vel);
		this._on(note, vel);
	}

	_move(e) {
		if (!this.fingers.has(e.pointerId)) return;
		const note = this._noteAt(e.clientX, e.clientY);
		const prev = this.fingers.get(e.pointerId);
		if (note === prev || note < 0) return; // gaps between pads keep the note
		this.fingers.set(e.pointerId, note);
		// a slide keeps the velocity it started with (rows differ in height)
		this._on(note, this.fingerVel.get(e.pointerId) ?? 96);
		this._off(prev);
	}

	_up(e) {
		const note = this.fingers.get(e.pointerId);
		if (note === undefined) return;
		this.fingers.delete(e.pointerId);
		this.fingerVel.delete(e.pointerId);
		this._off(note);
	}

	_releaseFingers() {
		for (const note of this.fingers.values()) this._off(note);
		this.fingers.clear();
		this.fingerVel.clear();
	}

	_setHold(on) {
		this.hold = on;
		this.holdBtn.classList.toggle("on", on);
		this.holdBtn.setAttribute("aria-pressed", on ? "true" : "false");
		if (on) return;
		for (const note of this.latched) {
			if (this.count[note] === 0) socket.send(`/play/note/${note}`, 0);
		}
		this.latched.clear();
	}

	_shift(dir) {
		const oct = Math.min(MAX_OCT, Math.max(MIN_OCT, this.octave + dir));
		if (oct === this.octave) return;
		this.octave = oct;
		store(OCT_KEY, String(oct));
		this._build(); // held and latched notes keep sounding until released
	}

	/** Panic / All Notes Off: the engine forgot every note. */
	_forget() {
		this.fingers.clear();
		this.fingerVel.clear();
		this.count.fill(0);
		this.latched.clear();
		this.sounding.fill(0);
		for (const el of this.keyOf.values()) el.classList.remove("on");
	}
}

export function initNoteStrip() {
	const root = document.getElementById("notestrip");
	const button = document.getElementById("btn-keys");
	if (root && button) return new NoteStrip(root, button);
}
