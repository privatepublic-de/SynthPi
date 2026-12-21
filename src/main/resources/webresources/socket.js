// WebSocket layer for SynthPi.
// Single shared Socket singleton; controls register interest in specific paths
// or path-prefix groups; outbound user changes go through send() / sendCommand().

import { CreditTicker } from "./credits.js";

const RECONNECT_MS = 2000;
// ?perf in the page's address: log the cost of full updates (_dispatchTimed)
const PERF = new URLSearchParams(location.search).has("perf");

class Socket {
	constructor() {
		this.ws = null;
		this.connected = false;
		this.outbox = [];
		this.paramSubs = new Map();    // path -> array of callbacks
		this.values = new Map();       // path -> last numeric value
		this.commandSubs = new Map();  // path -> single callback (exact match)
		this.prefixSubs = [];          // [prefix, callback]: e.g. /play/note/
		this.labelSubs = new Map();    // param path -> array of callbacks
		this.later = new Set();        // batched work waiting for the end of the dispatch
		this.dispatching = false;
	}

	connect() {
		const url = `ws://${location.host}/oscsocket`;
		this.ws = new WebSocket(url);
		this.ws.addEventListener("open", () => {
			this.connected = true;
			document.body.classList.remove("connecting", "restarting", "shuttingdown");
			// until the synth's full state is in (it ends with /patch/name),
			// the controls would show their zeros: keep them greyed (fader.css)
			document.body.classList.add("connected", "loading");
			clearTimeout(this._loadingTimer);
			this._loadingTimer = setTimeout(() => document.body.classList.remove("loading"), 5000);
			while (this.outbox.length) this.ws.send(this.outbox.shift());
			this._watchWarmup();
		});
		this.ws.addEventListener("close", () => {
			this.connected = false;
			document.body.classList.remove("connected");
			document.body.classList.add("connecting");
			setTimeout(() => this.connect(), RECONNECT_MS);
		});
		this.ws.addEventListener("message", (ev) => this._dispatch(ev.data));
	}

	/**
	 * Right after a start the synth spends a while warming up (JIT) and
	 * ignores input meanwhile: show that (body.warming, #warmup with its
	 * progress) until /status says it's ready. One request a second, no
	 * animation (repaints on the Pi starve the audio thread).
	 */
	async _watchWarmup() {
		if (this._warmupWatch) return;
		this._warmupWatch = true;
		const body = document.body;
		try {
			for (;;) {
				let st = null;
				try {
					const r = await fetch("/status", { cache: "no-store" });
					st = await r.json();
				} catch (e) {
					st = null; // older server or gone: the socket's own handling covers it
				}
				if (!st || st.state === "ready") break;
				this._showWarmup(st.state === "warming" ? st.progress : 0);
				body.classList.add("warming");
				await new Promise((res) => setTimeout(res, 1000));
			}
		} finally {
			body.classList.remove("warming");
			this._warmupBox?.remove();
			this._warmupBox = null;
			this._warmupWatch = false;
		}
	}

	/** The warm-up's box: a row of cells lit up to the progress (0..1), and
	 * the per cent, under it the credits, one at a time (credits.js). Changed
	 * once a second, no transition (but the desktop's fade of a new credit). */
	_showWarmup(progress) {
		const CELLS = 24;
		let box = this._warmupBox;
		if (!box) {
			box = this._warmupBox = document.createElement("div");
			box.id = "warmup";
			box.setAttribute("role", "progressbar");
			box.setAttribute("aria-label", "Warming up");
			box.setAttribute("aria-valuemin", "0");
			box.setAttribute("aria-valuemax", "100");
			box.innerHTML = `<div class="wh"><span>Warming up</span><b></b></div><div class="wc">${"<i></i>".repeat(CELLS)}</div><p>The controls respond once it's done.</p><div class="credit-now" aria-hidden="true"></div>`;
			document.body.appendChild(box);
			this._warmupCredits = new CreditTicker(box.querySelector(".credit-now"));
		}
		else this._warmupCredits.tick();
		const pc = Math.round(progress * 100);
		box.setAttribute("aria-valuenow", String(pc));
		box.querySelector("b").textContent = `${pc} %`;
		const lit = Math.round(progress * CELLS);
		box.querySelectorAll(".wc i").forEach((c, i) => c.classList.toggle("on", i < lit));
	}

	/** Send a parameter update or any other path=value message. */
	send(path, value) {
		const msg = `${path}=${value}`;
		if (this.connected) this.ws.send(msg);
		else this.outbox.push(msg);
		// Locally fan out to onParam listeners as if the server had echoed
		// the value back. The server only echoes the label to the
		// originating session (to avoid knob-fight on rotaries), so any
		// state-derived UI — mode-conditional subpanels, body attributes —
		// would otherwise stay stale until the next reload. Listeners that
		// also drive the originating control are idempotent (_setValue
		// against an already-current value is a no-op).
		const num = parseFloat(value);
		if (!Number.isNaN(num)) this.values.set(path, num);
		const subs = this.paramSubs.get(path);
		if (subs) {
			if (!Number.isNaN(num)) {
				for (let j = 0; j < subs.length; j++) subs[j](num);
			}
		}
	}

	/**
	 * Subscribe to inbound parameter updates for a specific path. Multiple
	 * subscribers per path are allowed (e.g. a knob and a labelled value
	 * display both watching /amp/volume).
	 */
	/** the last value of a parameter (received or sent), undefined before
	 * any: for controls built after the synth sent its state (modsheet.js) */
	value(path) {
		return this.values.get(path);
	}

	onParam(path, cb) {
		let subs = this.paramSubs.get(path);
		if (!subs) {
			subs = [];
			this.paramSubs.set(path, subs);
		}
		subs.push(cb);
		return () => {
			const arr = this.paramSubs.get(path);
			if (arr) {
				const i = arr.indexOf(cb);
				if (i >= 0) arr.splice(i, 1);
			}
		};
	}

	/**
	 * Subscribe to inbound non-numeric messages by exact path. Used for
	 * command-style responses like /patchlist, /saveinfo, /paramselected,
	 * /label/<param-path>, /waveform/oscN, /pagepatch, /patch/name. The
	 * callback receives (path, valueString).
	 *
	 * Note: this is exact-match only. Earlier the dispatcher did a
	 * startsWith / first-match-wins prefix search, which silently routed
	 * /label/osc/1/waveset into the /label/osc/1/wave subscriber (and
	 * the equivalent /mod/1/depth/pitch/2 vs /mod/1/depth/pitch in the
	 * matrix). Every existing subscriber wants exact match, so the
	 * "prefix" semantics was over-engineered and broken.
	 */
	onCommand(path, cb) {
		this.commandSubs.set(path, cb);
	}

	/**
	 * Subscribe to the synth's value text for a parameter (/label<path>,
	 * e.g. "0,34s", "11 st"). Unlike onCommand, any number of controls can
	 * listen to the same parameter (a knob and its twin on another page).
	 * The text arrives tidied: decimal point, unitless 0..100 values whole.
	 */
	onLabel(path, cb) {
		const key = `/label${path}`;
		let subs = this.labelSubs.get(key);
		if (!subs) {
			subs = [];
			this.labelSubs.set(key, subs);
			this.onCommand(key, (_p, value) => {
				const text = formatLabel(value);
				for (let i = 0; i < subs.length; i++) subs[i](text);
			});
		}
		subs.push(cb);
	}

	/**
	 * Subscribe to every inbound message whose path starts with `prefix`
	 * (e.g. "/play/note/" for all notes). Called in addition to exact-path
	 * subscribers, with (path, valueString).
	 */
	onPrefix(prefix, cb) {
		this.prefixSubs.push([prefix, cb]);
	}

	/**
	 * Work derived from many parameters (marks, column names, graphs): the
	 * returned function asks for fn to run once after the frame being
	 * dispatched, outside a dispatch at the next microtask. A patch load is
	 * one frame of ~700 messages: run per message, such work cost the Pi's
	 * kiosk about two seconds of JavaScript per load.
	 */
	batched(fn) {
		return () => {
			this.later.add(fn);
			if (!this.dispatching && this.later.size === 1) queueMicrotask(() => this._flush());
		};
	}

	_flush() {
		// what runs may ask for more (a mark for a watcher): run that too
		while (this.later.size) {
			const fns = [...this.later];
			this.later.clear();
			for (const fn of fns) fn();
		}
	}

	_dispatch(text) {
		// Server frames may contain multiple newline-separated messages.
		const lines = text.split("\n");
		if (PERF && lines.length > 50) {
			this._dispatchTimed(lines);
			return;
		}
		this.dispatching = true;
		try {
			for (let i = 0; i < lines.length; i++) {
				this._line(lines[i]);
			}
		} finally {
			this.dispatching = false;
			this._flush();
		}
	}

	/**
	 * ?perf: times a full update (a patch load) and logs it to the console
	 * (the Pi's kiosk writes it to its journal): the handlers' JavaScript,
	 * the style and layout it causes, the time until the frame is painted,
	 * and the costliest paths.
	 */
	_dispatchTimed(lines) {
		const byPath = new Map();
		const t0 = performance.now();
		this.dispatching = true;
		try {
			for (let i = 0; i < lines.length; i++) {
				const t = performance.now();
				this._line(lines[i]);
				const key = lines[i].slice(0, Math.max(0, lines[i].indexOf("="))).replace(/\d+/g, "#");
				byPath.set(key, (byPath.get(key) || 0) + performance.now() - t);
			}
		} finally {
			this.dispatching = false;
		}
		while (this.later.size) { // _flush, timed per function
			const fns = [...this.later];
			this.later.clear();
			for (const fn of fns) {
				const t = performance.now();
				fn();
				const key = `(batched ${fn.name || String(fn).split("\n")[0].slice(0, 40)})`;
				byPath.set(key, (byPath.get(key) || 0) + performance.now() - t);
			}
		}
		const t1 = performance.now();
		void document.body.offsetHeight; // style + layout now
		const t2 = performance.now();
		requestAnimationFrame(() => setTimeout(() => {
			const t3 = performance.now();
			const top = [...byPath].sort((a, b) => b[1] - a[1]).slice(0, 8)
				.map(([k, ms]) => `${k} ${ms.toFixed(1)}`).join(", ");
			console.log(`perf: full update ${lines.length} lines: js ${(t1 - t0).toFixed(0)} ms, `
				+ `style+layout ${(t2 - t1).toFixed(0)} ms, painted after ${(t3 - t0).toFixed(0)} ms; top: ${top}`);
		}, 0));
	}

	_line(msg) {
		if (!msg) return;
		const eq = msg.indexOf("=");
		if (eq < 0) return;
		const path = msg.slice(0, eq);
		const value = msg.slice(eq + 1);
		if (path === "/patch/name") document.body.classList.remove("loading");
		for (let k = 0; k < this.prefixSubs.length; k++) {
			if (path.startsWith(this.prefixSubs[k][0])) this.prefixSubs[k][1](path, value);
		}

		// Command-style exact-path subscribers win over numeric-parameter
		// subscribers, so e.g. /label/osc/1/wave doesn't fall through
		// to the /osc/1/wave rotary's parseFloat path.
		const cmdCb = this.commandSubs.get(path);
		if (cmdCb) {
			cmdCb(path, value);
			return;
		}

		const num = parseFloat(value);
		if (!Number.isNaN(num)) this.values.set(path, num);
		const subs = this.paramSubs.get(path);
		if (subs) {
			for (let j = 0; j < subs.length; j++) subs[j](num);
		}
	}
}

/**
 * Server labels are locale-formatted ("0,34 s"): use a decimal point. The
 * server rounds what should read whole (levels 0..100), so a decimal it
 * sends is meant: Formant 5.7, an FM index 1.5, a depth +0.9.
 */
export function formatLabel(text) {
	return String(text).trim().replace(/(\d),(\d)/g, "$1.$2");
}

export const socket = new Socket();
