// WebSocket layer for SynthPi.
// Single shared Socket singleton; controls register interest in specific paths
// or path-prefix groups; outbound user changes go through send() / sendCommand().

const RECONNECT_MS = 2000;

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
	 * ignores input meanwhile: show that (body.warming, progress in
	 * data-warmup) until /status says it's ready. One request a second, no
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
				body.dataset.warmup = st.state === "warming" ? `${Math.round(st.progress * 100)} %` : "";
				body.classList.add("warming");
				await new Promise((res) => setTimeout(res, 1000));
			}
		} finally {
			body.classList.remove("warming");
			delete body.dataset.warmup;
			this._warmupWatch = false;
		}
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

	_dispatch(text) {
		// Server frames may contain multiple newline-separated messages.
		const lines = text.split("\n");
		for (let i = 0; i < lines.length; i++) {
			const msg = lines[i];
			if (!msg) continue;
			const eq = msg.indexOf("=");
			if (eq < 0) continue;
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
				continue;
			}

			const num = parseFloat(value);
			if (!Number.isNaN(num)) this.values.set(path, num);
			const subs = this.paramSubs.get(path);
			if (subs) {
				for (let j = 0; j < subs.length; j++) subs[j](num);
			}
		}
	}
}

/**
 * Server labels are locale-formatted ("50,0", "0,34s"): use a decimal point,
 * and show unitless decimal values as whole numbers ("50").
 */
export function formatLabel(text) {
	const t = String(text).trim().replace(/(\d),(\d)/g, "$1.$2");
	return /^-?\d+\.\d+$/.test(t) ? String(Math.round(parseFloat(t))) : t;
}

export const socket = new Socket();
