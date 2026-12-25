// Settings modal: MIDI port selection, polyphony, pitch bend range + fix, audio
// buffer size, audio device, output limiter. Triggered by the gear button in the
// status bar; uses /command/settings/load + /settings response. Like every
// control of the synth, a change applies at once (/command/settings/save with
// the full JSON object); there is no Save button and nothing to lose on ×.
// Only a new output device, buffer size or Two-Core Rendering asks first: the synth restarts for it.
//
// The "transfer performance data" field still lives on the server but no longer
// has UI. We preserve its current value on save (object spread of _lastSettings)
// so it doesn't get silently flipped off.

import { socket } from "./socket.js";
import * as modal from "./modal.js";
import { Wifi } from "./wifi.js";
import { fillCredits } from "./credits.js";
import { Backup } from "./backup.js";
import { isDaylight, setDaylight } from "./daylight.js";

class Settings {
	constructor() {
		this.modalEl = document.getElementById("settingswindow");
		this._lastSettings = null;
		// Raw JSON of the last /settings answer (or of what was sent since);
		// the dialog opens instantly from it and a newer answer only replaces
		// the form while it's untouched.
		this._settingsJSON = null;
		this._dirty = false;

		const btn = document.getElementById("btn-settings");
		if (btn) btn.addEventListener("click", () => this.open());

		// One tab per kind of setting, in the header beside the title, so each
		// fits the Pi's screen without scrolling. The tab shown is kept here,
		// since every /settings answer redraws the form.
		this._tab = "system";
		this.tabsEl = document.createElement("nav");
		this.tabsEl.className = "set-tabs";
		this.tabsEl.setAttribute("role", "tablist");
		this.tabsEl.innerHTML = TABS.map(([key, label]) =>
			`<button type="button" role="tab" data-tab="${key}">${label}</button>`).join("");
		this.tabsEl.addEventListener("click", (e) => {
			const b = e.target.closest("button[data-tab]");
			if (!b) return;
			this._showTab(b.dataset.tab);
			this._pollLoad();
		});
		const title = this.modalEl.querySelector(".modal-header > span");
		title.after(this.tabsEl);
		// the Wi-Fi view (wifi.js) lives in the dialog too, with its own fields
		this.wifi = new Wifi(this.modalEl);
		this.wifi.onRow = () => this._showTab(this._tab); // System may come or go with it
		this.backup = new Backup(this.modalEl);
		const ours = (e) => !e.target.closest(".wifi-view");
		this.modalEl.addEventListener("input", (e) => ours(e) && e.target.name !== "daylight" && (this._dirty = true));
		this.modalEl.addEventListener("change", (e) => ours(e) && this._changed(e));

		socket.onCommand("/settings", (path, value) => {
			if (value === this._settingsJSON) return;
			if (this._dirty && this.modalEl.classList.contains("shown")) return;
			try {
				this._render(JSON.parse(value));
				this._settingsJSON = value;
			} catch (e) {
				console.error("malformed /settings payload", e);
			}
		});

		socket.onCommand("/shuttingdown", (path, value) => {
			modal.closeAll();
			showShutdownScreen(value === "reboot");
		});

		socket.onCommand("/restarting", (path, value) => {
			modal.closeAll();
			document.body.classList.add("restarting");
		});
	}

	/** Open now (cached or "Loading…"), refresh from the synth in background. */
	open() {
		if (this._settingsJSON === null) {
			this.modalEl.querySelector(".settings-content").innerHTML = '<div class="loading">Loading settings…</div>';
		}
		this._dirty = false;
		this.wifi.reset();
		modal.open(this.modalEl);
		socket.send("/command/settings/load", 1);
		this.wifi.refresh();
		this.backup.refresh();
		this._pollLoad();
	}

	/** Temperature and audio load, asked for every other second while the
	 * dialog is open, and only while the System tab shows them. */
	async _pollLoad() {
		clearTimeout(this._loadTimer);
		// no sensor (the Mac), or no form yet: _render starts it then
		if (!this._lastSettings?.systemload) return;
		const poll = (this._loadPoll = {}); // a later open() takes over
		const row = this.modalEl.querySelector(".load-row");
		if (row && row.offsetParent && !document.hidden) {
			try {
				// (the first answer after a pause has no load: the last one stays till then)
				const { load, peak } = this._load || {};
				this._load = { load, peak, ...await (await fetch("/system/load")).json() };
			} catch {
				this._load = null;
			}
			if (poll !== this._loadPoll) return;
			this._fillLoad();
		}
		if (!this.modalEl.classList.contains("shown")) return;
		// the first answer has no load yet: it is measured from then on
		const wait = this._load?.load === undefined ? 400 : 2000;
		this._loadTimer = setTimeout(() => this._pollLoad(), wait);
	}

	_fillLoad() {
		const row = this.modalEl.querySelector(".load-row");
		if (!row) return;
		const l = this._load || {};
		const put = (cls, text) => {
			const el = row.querySelector(cls);
			if (el.textContent !== text) el.textContent = text;
		};
		put(".load-temp", l.temp === undefined ? "–" : `${l.temp} °C`);
		put(".load-audio", l.load === undefined ? "–" : `${l.load} % (peak ${l.peak} %)`);
	}

	_render(s) {
		const first = !this._lastSettings;
		this._lastSettings = s;

		// Enabled ports first; the rest (e.g. the 16 VirMIDI subdevices on the
		// Pi, Java's "Real Time Sequencer") collapse behind "More ports".
		const ports = s.midiports || [];
		const enabledCount = ports.filter((p) => p.enabled).length;
		const portRow = (p) => {
			const channelOptions = [
				`<option value="0" ${p.channel === 0 ? "selected" : ""}>All channels</option>`,
				...range(1, 17).map((n) =>
					`<option value="${n}" ${p.channel === n ? "selected" : ""}>Channel ${n}</option>`),
			].join("");
			const cls = ["midi-port-row"];
			if (!p.available) cls.push("port-unavailable");
			if (!p.enabled && enabledCount > 0) cls.push("port-more");
			return `
				<div class="${cls.join(" ")}">
					<label class="port-switch" title="${escHtml(p.vendor || "")}">
						<span class="set-name"><span class="port-name">${escHtml(p.name)}</span>${!p.available ? "<small>Not connected</small>" : ""}</span>
						<input type="checkbox" class="sw-input" name="midiport" data-key="${escHtml(p.key)}" ${p.enabled ? "checked" : ""}><span class="sw-track" aria-hidden="true"></span>
					</label>
					<select name="midichan" data-key="${escHtml(p.key)}">${channelOptions}</select>
				</div>`;
		};
		const moreCount = enabledCount > 0 ? ports.length - enabledCount : 0;
		const portsSection = ports.length > 0
			? `<div class="midi-port-list">${ports.map(portRow).join("")}</div>
			   ${moreCount > 0 ? `<button type="button" class="ports-more">More Inputs (${moreCount})</button>` : ""}`
			: `<div class="midi-port-list-empty">No MIDI inputs connected.</div>`;

		const polyOptions = range(2, 9).map((n) =>
			`<option value="${n}" ${s.polyphonyvoices === n ? "selected" : ""}>${n} voices</option>`).join("");
		const bendOptions = range(1, 13).map((n) =>
			`<option value="${n}" ${s.pitchbendrange === n ? "selected" : ""}>${n} semitone${n > 1 ? "s" : ""}</option>`).join("");
		const bufferOptions = [32, 64, 96, 128, 256, 512].map((n) =>
			`<option value="${n}" ${s.audiobuffersize === n ? "selected" : ""}>${n} samples</option>`).join("");

		const curveOptions = ["Softer", "Soft", "Normal", "Hard", "Harder", "Fixed"].map((n) =>
			`<option value="${n.toLowerCase()}" ${(s.velocitycurve || "normal") === n.toLowerCase() ? "selected" : ""}>${n}</option>`).join("");

		const pressureOptions = ["Softer", "Soft", "Normal", "Hard", "Harder"].map((n) =>
			`<option value="${n.toLowerCase()}" ${(s.pressurecurve || "normal") === n.toLowerCase() ? "selected" : ""}>${n}</option>`).join("");

		const devices = s.audiodevices || [];
		const deviceOptions = [
			`<option value="" ${!s.audiodevicename ? "selected" : ""}>System Default</option>`,
			...devices.map((d) =>
				`<option value="${escHtml(d)}" ${s.audiodevicename === d ? "selected" : ""}>${escHtml(d)}</option>`),
		].join("");

		const sw = (name, on) =>
			`<input type="checkbox" class="sw-input" name="${name}" ${on ? "checked" : ""}><span class="sw-track" aria-hidden="true"></span>`;
		const name = (title, hint) => `<span class="set-name">${title}${hint ? `<small>${hint}</small>` : ""}</span>`;

		// Power and Brightness first: once the synth is set up, they are what
		// this dialog is opened for on the Pi. Neither exists on the Mac.
		const power = s.systemcontrol ? `
				<div class="setting-row system-row">
					${name("Power", "Shut down before unplugging, so the SD card stays intact")}
					<span class="system-buttons">
						<button type="button" class="system-reboot">Restart</button>
						<button type="button" class="system-poweroff">Shut Down</button>
					</span>
				</div>` : "";
		const brightnessRow = s.displaybacklight ? `
				<label class="setting-row brightness-row">
					${name("Brightness", "Lower draws less power")}
					<span class="range-wrap" style="--pct: ${pct(s.displaybrightness)}">
						<input type="range" name="displaybrightness" min="10" max="100" step="5" value="${s.displaybrightness}">
						<span class="displaybrightness-value">${s.displaybrightness} %</span>
					</span>
				</label>` : "";

		// this screen's own (daylight.js), never sent to the synth
		const daylightRow = `
				<label class="setting-row">
					${name("Daylight Display", "Black on white, for bright rooms and sun. This screen only")}
					${sw("daylight", isDaylight())}
				</label>`;

		// live values, filled by _pollLoad: never part of the /settings answer,
		// which redraws the form whenever it changes
		const loadRow = s.systemload ? `
				<div class="setting-row load-row">
					${name("Temperature and Load", "Above 80 °C the Pi slows down, near 100 % the sound drops out")}
					<span class="load-values"><span class="load-temp"></span><span class="load-audio"></span></span>
				</div>` : "";

		// with nothing but the daylight switch on System (the Mac), open on Sound
		if (first && !power && !brightnessRow && !loadRow) this._tab = "sound";

		const content = this.modalEl.querySelector(".settings-content");
		content.innerHTML = `
			<div class="settings-form">
				<div class="set-tab" data-tab="system" role="tabpanel">
					<section class="set-group set-system">${power}${brightnessRow}${daylightRow}${loadRow}</section>
					<div class="wifi-section"></div>
				</div>
				<div class="set-tab" data-tab="sound" role="tabpanel">
					<label class="setting-row">${name("Polyphony", "Most voices at once. Fewer need less computing power")}<select name="polyphonyvoices">${polyOptions}</select></label>
					<label class="setting-row">${name("Pitch Bend Range")}<select name="pitchbendrange">${bendOptions}</select></label>
					<label class="setting-row">${name("Output Limiter", "Keeps loud chords from clipping")}${sw("limiterenabled", s.limiterenabled)}</label>
					<label class="setting-row">${name("Output Device", "Restarts the synth")}<select name="audiodevicename">${deviceOptions}</select></label>
					<label class="setting-row">${name("Buffer Size", "Smaller: less delay. Larger: fewer dropouts. Restarts the synth")}<select name="audiobuffersize">${bufferOptions}</select></label>
					<label class="setting-row">${name("Two-Core Rendering", "Half the voices on a second core, for heavy patches. Restarts the synth")}${sw("voicethreads", s.voicethreads === 2)}</label>
				</div>
				<div class="set-tab" data-tab="midi" role="tabpanel">
					<label class="setting-row">${name("Velocity Curve", "Soft: less force for loud notes. Hard: more. MIDI keyboards only")}<select name="velocitycurve">${curveOptions}</select></label>
					<label class="setting-row">${name("Pressure Curve", "Soft: less force for full effect. Hard: ignores a resting finger")}<select name="pressurecurve">${pressureOptions}</select></label>
					<label class="setting-row">${name("Standard Pitch Bend", "On for macOS. If bends jump or go the wrong way, try the other setting")}${sw("pitchbendfix", s.pitchbendfix)}</label>
					<label class="setting-row">${name("Follow MIDI Clock", "Synced LFOs, loops and delay follow a MIDI clock, not the tempo button")}${sw("midiclock", s.midiclock !== false)}</label>
					<label class="setting-row">${name("Program Numbers From 0", "Slots count 0–127, like MIDI program changes")}${sw("programfrom0", s.programfrom0)}</label>
					<div class="setting-row">
						${name("Controller Assignments", "Back to the standard ones, forgetting what MIDI Learn set")}
						<span class="system-buttons"><button type="button" class="cc-reset">Reset</button></span>
					</div>
				</div>
				<div class="set-tab" data-tab="inputs" role="tabpanel">
					${portsSection}
				</div>
				<div class="set-tab" data-tab="backup" role="tabpanel"></div>
				<div class="set-tab credits" data-tab="credits" role="tabpanel"></div>
			</div>
		`;
		fillCredits(content.querySelector(".credits"));
		this.backup.fill();
		this.wifi.fillRow();
		this._fillLoad();
		if (!this._load) this._pollLoad(); // the first form comes after open()
		const poweroff = content.querySelector(".system-poweroff");
		if (poweroff) {
			poweroff.addEventListener("click", async () => {
				if (await modal.ask("Shut down the SynthPi?\nUnsaved patch changes are kept as the current sound.", "Shut Down")) {
					socket.send("/command/system/poweroff", 1);
				}
			});
			content.querySelector(".system-reboot").addEventListener("click", async () => {
				if (await modal.ask("Restart the SynthPi?", "Restart")) {
					socket.send("/command/system/reboot", 1);
				}
			});
		}
		content.querySelector(".cc-reset").addEventListener("click", async () => {
			if (await modal.ask("Reset all controller assignments?\nWhat you set with MIDI Learn is forgotten.", "Reset")) {
				socket.send("/command/learn/reset", 1);
			}
		});
		const more = content.querySelector(".ports-more");
		if (more) {
			more.addEventListener("click", () => {
				content.querySelector(".midi-port-list").classList.add("show-all");
				more.remove();
			});
		}
		const brightness = content.querySelector('[name="displaybrightness"]');
		if (brightness) {
			brightness.addEventListener("input", () => {
				content.querySelector(".displaybrightness-value").textContent = `${brightness.value} %`;
				brightness.parentElement.style.setProperty("--pct", pct(brightness.value));
				// The kiosk's WPE WebKit fires no "change" when a touch drag on a
				// range input ends, so the value is also sent a moment after the
				// last move (once: _changed skips a value already sent).
				clearTimeout(this._brightnessTimer);
				this._brightnessTimer = setTimeout(() => this._sendBrightness(), 250);
			});
		}
	}

	/** Sends the brightness slider's value unless it was already sent. */
	_sendBrightness() {
		const el = this.modalEl.querySelector('.settings-content [name="displaybrightness"]');
		if (el && parseInt(el.value) !== this._lastSettings.displaybrightness) this._save();
	}

	/** Shows tab `key`, or the first one with something in it. */
	_showTab(key) {
		const panels = Array.from(this.modalEl.querySelectorAll(".settings-content .set-tab"));
		const has = (p) => p.dataset.tab !== "system" || p.querySelector(".setting-row");
		const shown = panels.find((p) => p.dataset.tab === key && has(p)) || panels.find(has);
		if (!shown) return;
		this._tab = shown.dataset.tab;
		for (const p of panels) p.hidden = p !== shown;
		for (const b of this.tabsEl.querySelectorAll("button")) {
			const on = b.dataset.tab === this._tab;
			b.classList.toggle("on", on);
			b.setAttribute("aria-selected", on ? "true" : "false");
			b.hidden = !panels.some((p) => p.dataset.tab === b.dataset.tab && has(p));
		}
		this.modalEl.scrollTop = 0;
	}

	/** A setting changed: apply it now. A new output device, buffer size or
	 * voice thread count restarts the synth, so those ask first and go back if not. */
	async _changed(e) {
		const el = e.target;
		if (!el.name) return;
		if (el.name === "daylight") {
			setDaylight(el.checked);
			return;
		}
		if (el.name === "displaybrightness") {
			clearTimeout(this._brightnessTimer);
			this._sendBrightness();
			return;
		}
		if (el.name === "audiodevicename") {
			const now = this._lastSettings.audiodevicename || "";
			if (el.value === now) return;
			const name = el.value || "the system default";
			if (await modal.ask(`Play through ${name}?\nThis restarts the synth.`, "Restart")) {
				this._save(el.value);
				modal.closeAll();
			} else {
				el.value = now;
				el.dispatchEvent(new Event("change")); // not bubbling: only the select sheet's button follows
			}
			return;
		}
		if (el.name === "voicethreads") {
			const now = this._lastSettings.voicethreads === 2;
			if (el.checked === now) return;
			const ask = el.checked ? "Render the voices on two cores?" : "Render the voices on one core?";
			if (await modal.ask(`${ask}\nThis restarts the synth.`, "Restart")) {
				this._save(this._lastSettings.audiodevicename, this._lastSettings.audiobuffersize, el.checked ? 2 : 1);
				modal.closeAll();
			} else {
				el.checked = now;
			}
			return;
		}
		if (el.name === "audiobuffersize") {
			const now = String(this._lastSettings.audiobuffersize);
			if (el.value === now) return;
			if (await modal.ask(`Use a buffer of ${el.value} samples?\nThis restarts the synth.`, "Restart")) {
				this._save(this._lastSettings.audiodevicename, parseInt(el.value));
				modal.closeAll();
			} else {
				el.value = now;
				el.dispatchEvent(new Event("change")); // not bubbling: only the select sheet's button follows
			}
			return;
		}
		this._save();
	}

	/** Sends the form. The output device, buffer size and voice threads only as
	 * confirmed (`device`, `buffer`, `threads`): a stored device that isn't connected shows as
	 * System Default, a buffer size not in the list as another, and sending
	 * that along with another setting would restart the synth. */
	_save(device = this._lastSettings.audiodevicename, buffer = this._lastSettings.audiobuffersize,
		threads = this._lastSettings.voicethreads) {
		const form = this.modalEl.querySelector(".settings-content .settings-form");
		const get = (name) => form.querySelector(`[name="${name}"]`);

		const midiports = Array.from(form.querySelectorAll('[name="midiport"]')).map((cb) => {
			const chanEl = form.querySelector(`[name="midichan"][data-key="${CSS.escape(cb.dataset.key)}"]`);
			return {
				key: cb.dataset.key,
				enabled: cb.checked,
				channel: chanEl ? parseInt(chanEl.value) : 0,
			};
		});

		const data = {
			...this._lastSettings,
			midiports,
			polyphonyvoices: parseInt(get("polyphonyvoices").value),
			pitchbendrange: parseInt(get("pitchbendrange").value),
			pitchbendfix: get("pitchbendfix").checked,
			audiobuffersize: buffer,
			voicethreads: threads,
			audiodevicename: device,
			limiterenabled: get("limiterenabled").checked,
			velocitycurve: get("velocitycurve").value,
			pressurecurve: get("pressurecurve").value,
			midiclock: get("midiclock").checked,
			programfrom0: get("programfrom0").checked,
		};
		if (get("displaybrightness")) {
			data.displaybrightness = parseInt(get("displaybrightness").value);
		}
		this._lastSettings = data;
		this._settingsJSON = JSON.stringify(data);
		socket.send("/command/settings/save", this._settingsJSON);
	}
}

/** Full-screen notice while the machine powers off or reboots. socket.js
 * removes body.shuttingdown when the connection comes back (after a reboot). */
function showShutdownScreen(reboot) {
	let el = document.getElementById("shutdown-screen");
	if (!el) {
		el = document.createElement("div");
		el.id = "shutdown-screen";
		el.innerHTML = '<div class="shutdown-title"></div><div class="shutdown-text"></div>';
		document.body.appendChild(el);
	}
	el.querySelector(".shutdown-title").textContent = reboot ? "Restarting…" : "Shutting Down…";
	el.querySelector(".shutdown-text").textContent = reboot
		? "The SynthPi will be back in about a minute."
		: "Unplug the power once the green light on the Pi has stopped flashing (about 15 seconds).";
	document.body.classList.add("shuttingdown");
}

/** Brightness 10–100 as the slider's filled share, 0–1. */
function pct(v) {
	return ((v - 10) / 90).toFixed(3);
}

const TABS = [["system", "System"], ["sound", "Sound"], ["midi", "MIDI"], ["inputs", "MIDI Inputs"], ["backup", "Backup"], ["credits", "Credits"]];

function range(start, endExclusive) {
	const out = [];
	for (let i = start; i < endExclusive; i++) out.push(i);
	return out;
}

function escHtml(str) {
	return String(str)
		.replace(/&/g, "&amp;")
		.replace(/"/g, "&quot;")
		.replace(/</g, "&lt;")
		.replace(/>/g, "&gt;");
}

export function initSettings() {
	return new Settings();
}
