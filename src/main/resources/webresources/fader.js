// Touch fader UI (fader.html) for the Raspberry Pi 800×480 touchscreen.
// One page per section, large vertical faders with relative drag, shared
// socket / controls / patch & settings dialogs from the main UI.

import { socket } from "./socket.js";
import { Toggle, Select } from "./controls.js";
import { initPatches } from "./patches.js";
import { initSettings } from "./settings.js";
import { SOURCES, TARGETS, PATHS } from "./matrix.js";
import { isKiosk, startActivityPing } from "./kiosk.js";

const OSC_MODE_NAMES = ["blep", "wt", "add", "exc"];
const PAGE_KEY = "synthpi.fader.page";
const MTX_SHORT = {
	"Pitch All": "Pitch", "Pitch 2": "Pitch 2", "Delay Time": "Delay",
	"LFO Amt": "LFO Amt", "LFO Rate": "LFO Rate", "OSC Mix": "O Mix",
};
const clamp01 = (v) => Math.min(1, Math.max(0, v));

/**
 * Vertical touch fader. Drag is relative (moves from the current value, the
 * first touch never jumps); double-tap resets bipolar faders to centre.
 * Value display: server label (/label<path>) when available, else 0..127,
 * signed % for bipolar, "a : b" for mix faders.
 */
class TouchFader {
	constructor(el) {
		this.el = el;
		this.path = el.dataset.osc;
		this.bipolar = el.dataset.bipolar !== undefined;
		this.mix = el.dataset.mix !== undefined;
		this.useServerLabel = !this.bipolar || el.dataset.serverLabel !== undefined;
		this.serverLabel = false;
		this.active = false;
		this.lastTap = 0;
		el.innerHTML = '<div class="tf-track"><div class="tf-fill"></div><div class="tf-cap"></div></div><label></label>';
		this.track = el.querySelector(".tf-track");
		this.fill = el.querySelector(".tf-fill");
		this.cap = el.querySelector(".tf-cap");
		this.labelEl = el.querySelector("label");
		this.labelEl.textContent = el.dataset.label || "";
		this._set(this.bipolar ? 0.5 : 0);

		el.addEventListener("pointerdown", (e) => this._down(e));
		el.addEventListener("pointermove", (e) => this._move(e));
		el.addEventListener("pointerup", () => (this.active = false));
		el.addEventListener("pointercancel", () => (this.active = false));
		el.addEventListener("lostpointercapture", () => (this.active = false));

		if (this.path) {
			socket.onParam(this.path, (v) => {
				if (!this.active) this._set(v);
			});
			if (this.useServerLabel) {
				socket.onCommand(`/label${this.path}`, (_p, value) => {
					this.serverLabel = true;
					this.cap.textContent = value;
				});
			}
		}
	}

	setLabel(text) {
		this.labelEl.textContent = text;
	}

	_down(e) {
		e.preventDefault();
		const now = e.timeStamp;
		if (this.bipolar && now - this.lastTap < 300) {
			this._user(0.5);
			this.lastTap = 0;
			return;
		}
		this.lastTap = now;
		this.el.setPointerCapture(e.pointerId);
		this.active = true;
		this.startY = e.clientY;
		this.startV = this.value;
		this.travel = Math.max(40, this.track.clientHeight - this.cap.offsetHeight);
	}

	_move(e) {
		if (!this.active) return;
		const v = clamp01(this.startV + (this.startY - e.clientY) / this.travel);
		if (v !== this.value) this._user(v);
	}

	_user(v) {
		this._set(v);
		if (this.path) socket.send(this.path, v);
	}

	_set(v) {
		this.value = v;
		this.el.style.setProperty("--v", v);
		if (this.bipolar) {
			this.fill.style.bottom = `${Math.min(v, 0.5) * 100}%`;
			this.fill.style.height = `${Math.abs(v - 0.5) * 100}%`;
		} else {
			this.fill.style.bottom = "0";
			this.fill.style.height = `${v * 100}%`;
		}
		if (this.serverLabel) return;
		if (this.mix) {
			const p = Math.round(v * 100);
			this.cap.textContent = `${100 - p}:${p}`;
		} else if (this.bipolar) {
			this.cap.textContent = `${Math.round((v - 0.5) * 200)}%`;
		} else {
			this.cap.textContent = Math.round(127 * v);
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

function initTabs() {
	const tabs = document.querySelectorAll("#tabs button");
	const pages = document.querySelectorAll(".page");
	const show = (name) => {
		tabs.forEach((t) => t.classList.toggle("on", t.dataset.page === name));
		pages.forEach((p) => p.classList.toggle("shown", p.dataset.page === name));
		store(PAGE_KEY, name);
	};
	tabs.forEach((t) => t.addEventListener("click", () => show(t.dataset.page)));
	const saved = store(PAGE_KEY);
	show(saved && document.querySelector(`.page[data-page="${saved}"]`) ? saved : "osc");
}

/** Button row switching which .sub[data-sub] block of a page is visible. */
function initSubswitch(switchEl, page) {
	const buttons = switchEl.querySelectorAll("button");
	const show = (sub) => {
		buttons.forEach((b) => b.classList.toggle("on", b.dataset.sub === sub));
		page.querySelectorAll(".sub").forEach((el) => el.classList.toggle("hidden", el.dataset.sub !== sub));
	};
	buttons.forEach((b) => b.addEventListener("click", () => show(b.dataset.sub)));
	show(buttons[0].dataset.sub);
}

function buildMatrix() {
	const page = document.querySelector('.page[data-page="mtx"]');
	const switchEl = page.querySelector(".subswitch");
	const container = document.getElementById("mtx-faders");
	SOURCES.forEach((src, r) => {
		const b = document.createElement("button");
		b.dataset.sub = String(r);
		b.textContent = src.replace("Mod ", "");
		switchEl.appendChild(b);
		const grp = document.createElement("div");
		grp.className = "grp sub";
		grp.dataset.sub = String(r);
		TARGETS.forEach((target, c) => {
			const path = PATHS[r][c];
			if (!path) return;
			const f = document.createElement("div");
			f.className = "tf narrow";
			f.dataset.osc = path;
			f.dataset.label = MTX_SHORT[target] || target;
			f.dataset.bipolar = "";
			grp.appendChild(f);
		});
		container.appendChild(grp);
	});
	initSubswitch(switchEl, page);
}

function wireModes(faders) {
	socket.onParam("/osc/mode", (v) => {
		const key = OSC_MODE_NAMES[Math.round(v * 3)] || "blep";
		document.body.dataset.oscMode = key;
		const attr = "label" + key.charAt(0).toUpperCase() + key.slice(1);
		for (const f of faders) {
			if (f.el.dataset.label !== undefined) f.setLabel(f.el.dataset[attr] || f.el.dataset.label);
		}
	});
	socket.onParam("/fx/delay/type", (v) => {
		document.body.dataset.delayType = v > 0 ? "digital" : "tape";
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
	}
	buildMatrix();
	document.querySelectorAll(".fui .page .grp[data-title]").forEach((g) => {
		const t = document.createElement("div");
		t.className = "grp-title";
		t.textContent = g.dataset.title;
		g.prepend(t);
	});
	const faders = [...document.querySelectorAll(".tf")].map((el) => new TouchFader(el));
	document.querySelectorAll(".toggle").forEach((el) => new Toggle(el));
	document.querySelectorAll(".select").forEach((el) => new Select(el));
	document.querySelectorAll('.subswitch[data-group="flt"]').forEach((s) => initSubswitch(s, s.closest(".page")));
	initTabs();
	initPatches();
	initSettings();
	document.getElementById("patch-name").addEventListener("click", () => socket.send("/command/listpatches", 1));
	wireModes(faders);
});
