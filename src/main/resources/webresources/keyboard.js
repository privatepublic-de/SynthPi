// On-screen piano, computer-keyboard MIDI input, and pitch/mod wheels.
// All three are entry points for note play; group them in one module
// since they share the /play/note/<n>=<velocity>|0 protocol. The Mod wheel
// stays where it is left (a mouse cannot hold it while playing a key).
// The top bar's keyboard button hides the row (kept per browser); the
// computer keyboard plays on without it.

import { socket } from "./socket.js";
import { velocityAt } from "./velocity.js";

const FIRST_NOTE = 36;
const HIDDEN_KEY = "synthpi.desk.keyboard"; // "0" = hidden; its own key, the Pi page's strip has another

/** the row's state for this browser; also the pane grid's (fader.js), which has more room without it */
let shown = true;
try {
	shown = localStorage.getItem(HIDDEN_KEY) !== "0";
} catch { /* no storage: shown */ }
export const keyboardShown = () => shown;

// KEYMAP uses KeyboardEvent.code (layout-independent — refers to the
// physical US-QWERTY position), so a German-layout user pressing the
// physical Z position (labeled "Y") still gets the same MIDI offset.
// IntlBackslash is the German "<>" key left of Z. Two rows give two
// overlapping octaves; the top row starts at offset 12.
const KEYMAP = {
	IntlBackslash: -1,
	KeyZ: 0, KeyS: 1, KeyX: 2, KeyD: 3, KeyC: 4, KeyV: 5, KeyG: 6, KeyB: 7,
	KeyH: 8, KeyN: 9, KeyJ: 10, KeyM: 11,
	Comma: 12, KeyL: 13, Period: 14, Semicolon: 15, Slash: 16, Quote: 17,
	KeyQ: 12, Digit2: 13, KeyW: 14, Digit3: 15, KeyE: 16, KeyR: 17,
	Digit5: 18, KeyT: 19, Digit6: 20, KeyY: 21, Digit7: 22, KeyU: 23,
	KeyI: 24, Digit9: 25, KeyO: 26, Digit0: 27, KeyP: 28,
	BracketLeft: 29, Equal: 30, BracketRight: 31,
};

class Keyboard {
	/** onShow: called after the row was shown or hidden (the panes' room changed) */
	constructor(onShow) {
		this.root = document.getElementById("keyboard");
		this.releases = []; // per key: lets go of it if this page holds it
		this._wireOnScreenKeys();
		this._wireComputerKeyboard();
		this._wireButton(onShow);
	}

	/** The top bar's button. On the click, not the press: the page moves. */
	_wireButton(onShow) {
		const button = document.getElementById("btn-keys");
		// a Wheel or Pedal set here goes back when the row is hidden, or it would
		// colour every sound unseen; one only the MIDI controller moved stays
		const used = new Set();
		this.root.querySelectorAll('[data-osc="/play/mod/wheel"], [data-osc="/play/sustain"]').forEach((el) => {
			for (const type of ["pointerdown", "wheel", "keydown"]) {
				el.addEventListener(type, () => used.add(el.dataset.osc), { capture: true, passive: true });
			}
		});
		const render = () => {
			this.root.hidden = !shown;
			button.classList.toggle("on", shown);
			button.setAttribute("aria-pressed", String(shown));
		};
		render();
		button.addEventListener("click", () => {
			shown = !shown;
			try {
				localStorage.setItem(HIDDEN_KEY, shown ? "1" : "0");
			} catch { /* kept for this page only */ }
			if (!shown) {
				this.releases.forEach((release) => release());
				for (const path of used) if (socket.value(path) > 0) socket.send(path, 0);
				used.clear();
			}
			render();
			onShow();
		});
	}

	/**
	 * Each .wk / .bk div in the keyboard area is a momentary push button
	 * for a MIDI note. Mouse + touch press sends note-on; release sends
	 * note-off. Server echoes /play/note/N=1|0 back to set the .pressed
	 * class so highlights stay in sync across multiple browser tabs and
	 * external MIDI input.
	 */
	_wireOnScreenKeys() {
		const keys = document.querySelectorAll("#keyboard .wk, #keyboard .bk");
		keys.forEach((el, i) => {
			const note = FIRST_NOTE + i;
			const path = `/play/note/${note}`;
			el.dataset.osc = path;

			let pressed = false;
			const press = (y) => {
				if (pressed) return;
				pressed = true;
				socket.send(path, velocityAt(el, y)); // soft at the key's top, hard at its bottom
			};
			const release = () => {
				if (!pressed) return;
				pressed = false;
				socket.send(path, 0);
			};

			this.releases.push(release);
			el.addEventListener("mousedown", (e) => press(e.clientY));
			el.addEventListener("mouseup", release);
			el.addEventListener("mouseleave", release);
			el.addEventListener("touchstart", (e) => {
				e.preventDefault();
				press(e.changedTouches[0].clientY);
			}, { passive: false });
			el.addEventListener("touchend", release);
			el.addEventListener("touchcancel", release);

			// Server pushes /play/note/N=1|0 to all clients (including the
			// originator) so the visual highlight follows engine state.
			socket.onParam(path, (v) => {
				el.classList.toggle("pressed", v > 0);
			});
		});
		this._wirePressure(keys);
		// All Notes Off / Panic: the engine forgot every held key
		socket.onCommand("/play/allnotesoff", () => {
			keys.forEach((el) => el.classList.remove("pressed"));
		});
	}

	/**
	 * Aftertouch from MIDI keyboards: a held key fills from its front edge
	 * with the pressure its voice gets, the channel's or its own, whichever
	 * is higher. The synth sends "/play/pressure=channel;note:v,..." (0..127)
	 * on change, at most 30 times a second (P.pressureView). CSS shows it on
	 * .pressed keys only.
	 */
	_wirePressure(keys) {
		const shown = new Array(keys.length).fill(0);
		socket.onCommand("/play/pressure", (_p, value) => {
			const [channel, own = ""] = value.trim().split(";");
			const levels = new Array(keys.length).fill(Number(channel) || 0);
			for (const pair of own.split(",")) {
				const [note, v] = pair.split(":").map(Number);
				const i = note - FIRST_NOTE;
				if (i >= 0 && i < levels.length) levels[i] = Math.max(levels[i], v);
			}
			keys.forEach((el, i) => {
				if (levels[i] === shown[i]) return;
				shown[i] = levels[i];
				el.style.setProperty("--pressure", `${(levels[i] / 1.27).toFixed(1)}%`);
			});
		});
	}

	/**
	 * Physical computer keyboard → MIDI. ShiftLeft / ShiftRight cycle the
	 * octave (released-only to avoid spam). Held notes tracked by
	 * KeyboardEvent.code so the matching note-off uses the original MIDI
	 * number even if the octave shifted mid-hold.
	 */
	_wireComputerKeyboard() {
		let kbOctave = 4;
		const heldNotes = {};

		const captureEnabled = () => {
			const ae = document.activeElement;
			if (ae && (ae.tagName === "INPUT" || ae.tagName === "TEXTAREA" || ae.isContentEditable)) {
				return false;
			}
			// Modal open → don't steal keypresses.
			if (document.querySelector("#dimmer.shown")) return false;
			return true;
		};

		document.body.addEventListener("keydown", (e) => {
			if (e.repeat) return;
			if (!captureEnabled()) return;
			const offset = KEYMAP[e.code];
			if (typeof offset === "undefined") return;
			if (Object.prototype.hasOwnProperty.call(heldNotes, e.code)) return;
			const note = offset + 12 * kbOctave;
			if (note < 0 || note > 127) return;
			heldNotes[e.code] = note;
			socket.send(`/play/note/${note}`, 1);
			e.preventDefault();
		});

		document.body.addEventListener("keyup", (e) => {
			if (captureEnabled()) {
				if (e.code === "ShiftLeft" && kbOctave > 0) kbOctave--;
				else if (e.code === "ShiftRight" && kbOctave < 8) kbOctave++;
			}
			const note = heldNotes[e.code];
			if (typeof note === "undefined") return;
			delete heldNotes[e.code];
			socket.send(`/play/note/${note}`, 0);
			e.preventDefault();
		});

		// Page focus loss can swallow keyup (alt-tab, click outside browser)
		// — release everything proactively to avoid stuck notes.
		window.addEventListener("blur", () => {
			Object.keys(heldNotes).forEach((code) => {
				socket.send(`/play/note/${heldNotes[code]}`, 0);
				delete heldNotes[code];
			});
		});
	}
}

export function initKeyboard(onShow) {
	return new Keyboard(onShow);
}
