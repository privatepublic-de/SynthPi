// Tempo: the top bar button and its dialog, on the Pi and the desktop.
// The synth (sync.ClockInput) sends where the tempo of the synced LFOs,
// envelope loops and delay comes from:
//   /clock/state     0 = internal tempo, 1 = following a MIDI clock,
//                    2 = the clock is gone, its last tempo held
//   /clock/internal  the internal tempo, whole BPM
//   /clock/bpm       the clock's (last) tempo, once one was seen
// /command/tempo=<bpm> sets the internal tempo and makes it run, unless a
// clock is followed right now (a clock always wins, unless Follow MIDI
// Clock is switched off in the settings).

import { wheelTurn } from "./controls.js";
import { socket } from "./socket.js";
import * as modal from "./modal.js";

const MIN = 20, MAX = 300;
/** Drag distance per BPM, in px. */
const DRAG_PX = 4;
/** A pause longer than this starts a new tap sequence, in ms. */
const TAP_RESET_MS = 2000;
/** Tap intervals averaged. */
const TAP_KEEP = 4;

/** The current readout. */
const tempo = { state: 0, internal: 120, clock: null };

const clamp = (v) => Math.max(MIN, Math.min(MAX, Math.round(v)));

class Tempo {
	constructor() {
		this.win = document.getElementById("tempowindow");
		this.btn = document.getElementById("btn-tempo");
		if (!this.win || !this.btn) return;
		this.valueEl = this.win.querySelector(".tempo-value");
		this.numEl = this.valueEl.querySelector(".n");
		this.statusEl = this.win.querySelector(".tempo-status");
		this.useBtn = this.win.querySelector(".tempo-use");
		this.tapBtn = this.win.querySelector(".tempo-tap");
		this.dragging = false;
		this.taps = [];

		this.btn.addEventListener("click", () => modal.open(this.win));
		this.useBtn.addEventListener("click", () => this.set(tempo.internal));
		this._wireDrag();
		this._wireTap();
		// one BPM a tap: the drag is too coarse to land on 121
		this.stepBtns = [...this.win.querySelectorAll(".tempo-step")];
		this.stepBtns.forEach((b) => b.addEventListener("click", () => {
			if (!this.locked) this.set(tempo.internal + Number(b.dataset.step));
		}));

		const update = (key, parse) => (_p, value) => {
			tempo[key] = parse(value);
			this.render();
		};
		socket.onCommand("/clock/state", update("state", (v) => parseInt(v, 10) || 0));
		socket.onCommand("/clock/internal", update("internal", (v) => clamp(parseFloat(v))));
		socket.onCommand("/clock/bpm", update("clock", (v) => parseFloat(v)));
		this.render();
	}

	get locked() {
		return tempo.state === 1;
	}

	/** Set the internal tempo (it runs from now, unless a clock is followed). */
	set(bpm) {
		bpm = clamp(bpm);
		if (bpm !== tempo.internal || tempo.state !== 0) socket.send("/command/tempo", bpm);
		tempo.internal = bpm;
		if (tempo.state === 2) tempo.state = 0; // the synth confirms it
		this.render();
	}

	render() {
		const s = tempo.state;
		const clock = tempo.clock ?? tempo.internal;
		const shown = s === 0 ? tempo.internal : clock;
		this.btn.querySelector(".n").textContent = Math.round(shown);
		this.btn.classList.toggle("ext", s === 1);
		this.btn.classList.toggle("held", s === 2);
		this.btn.title = s === 1 ? "Tempo: following MIDI clock"
			: s === 2 ? "Tempo: MIDI clock gone, holding its last tempo"
			: "Tempo: internal";

		this.win.dataset.state = s;
		this.valueEl.classList.toggle("locked", s === 1);
		this.tapBtn.disabled = s === 1;
		this.stepBtns?.forEach((b) => (b.disabled = s === 1));
		if (!this.dragging) {
			this.numEl.textContent = s === 1 ? clock.toFixed(1) : tempo.internal;
		}
		this.statusEl.textContent = s === 1 ? "Following MIDI clock"
			: s === 2 ? `MIDI clock gone: holding ${clock.toFixed(1)} BPM`
			: "Internal tempo";
		this.useBtn.textContent = `Use Internal Tempo (${tempo.internal} BPM)`;
	}

	// drag up/down (touch or mouse), wheel, arrow keys
	_wireDrag() {
		const el = this.valueEl;
		let startY = 0, startBpm = 0, sent = 0, id = null;
		// the drag follows the finger anywhere on the screen: moves are taken
		// on the window, not on the number (WPE dropped them past the dialog)
		const move = (e) => {
			if (e.pointerId !== id) return;
			e.preventDefault();
			const bpm = clamp(startBpm + (startY - e.clientY) / DRAG_PX);
			this.numEl.textContent = bpm;
			if (bpm !== sent) {
				sent = bpm;
				this.set(bpm);
			}
		};
		const end = (e) => {
			if (e.pointerId !== id) return;
			id = null;
			this.dragging = false;
			window.removeEventListener("pointermove", move, true);
			window.removeEventListener("pointerup", end, true);
			window.removeEventListener("pointercancel", end, true);
			el.classList.remove("active");
			this.render();
		};
		el.addEventListener("pointerdown", (e) => {
			if (this.locked || id !== null) return;
			e.preventDefault();
			id = e.pointerId;
			this.dragging = true;
			startY = e.clientY;
			startBpm = sent = tempo.internal;
			try {
				el.setPointerCapture(id);
			} catch (_) { /* moves still arrive on the window */ }
			window.addEventListener("pointermove", move, { capture: true, passive: false });
			window.addEventListener("pointerup", end, true);
			window.addEventListener("pointercancel", end, true);
			el.classList.add("active");
		});
		el.addEventListener("wheel", (e) => {
			e.preventDefault();
			const turn = wheelTurn(e);
			if (this.locked || turn === 0) return;
			this.set(tempo.internal + (turn < 0 ? 1 : -1) * (e.shiftKey ? 10 : 1));
		}, { passive: false });
		el.addEventListener("keydown", (e) => {
			const step = { ArrowUp: 1, ArrowRight: 1, ArrowDown: -1, ArrowLeft: -1, PageUp: 10, PageDown: -10 }[e.key];
			if (!step || this.locked) return;
			e.preventDefault();
			this.set(tempo.internal + step);
		});
	}

	// the tempo of the last few taps; pointerdown, so a tap counts at once
	_wireTap() {
		this.tapBtn.addEventListener("pointerdown", (e) => {
			e.preventDefault();
			if (this.locked) return;
			const now = performance.now();
			const last = this.taps[this.taps.length - 1];
			if (last !== undefined && now - last > TAP_RESET_MS) this.taps = [];
			this.taps.push(now);
			if (this.taps.length > TAP_KEEP + 1) this.taps.shift();
			const n = this.taps.length - 1;
			if (n < 1) return;
			const avg = (this.taps[n] - this.taps[0]) / n;
			this.set(60000 / avg);
		});
	}
}

export function initTempo() {
	return new Tempo();
}
