// The Granular engine's samples, on both UIs.
//
// Keeps each oscillator's sample: the name its patch asks for
// (/osc/n/gran/sample, from every full update and every pick) and the one
// that plays (/sample-outline.json?osc=n: its outline, length, root key;
// fetched again on /osc/n/gran/loaded). They differ while a sample loads, and
// when its file is missing: the fallback plays, the patch keeps the name.
// onSample tells the picture (fader-scope.js) and the pickers.
//
// The picker (layout.js samplePick, in the Sample extra's caption line): a
// button with the sample's name that opens a sheet of every sample
// (/samples.json, again on /samples/changed), the current one lit. A pick
// sends /command/samplepick: Root follows the file's root key. On the
// desktop the sheet ends in Upload WAV…: the file is posted to
// /samples/upload (a name taken asks first) and then picked. The Pi kiosk
// has no file dialog: its samples are copied into ~/synthpi/samples.

import { socket } from "./socket.js";
import { ask } from "./modal.js";

const DESK = document.body.classList.contains("desk");
const state = {
	1: { wanted: "", sample: null },
	2: { wanted: "", sample: null },
};
const listeners = [];
let list = null; // [{ name, label, bundled }]

/** the name as shown: without ".wav" */
export const labelOf = (name) => String(name || "").replace(/\.wav$/i, "");

/** cb(n, { wanted, sample }) on every change of oscillator n's sample;
 * sample: { name, seconds, root, outline: [min, max, …] in −1..1 } or null */
export function onSample(cb) {
	listeners.push(cb);
}

export function sampleOf(n) {
	return state[n];
}

function changed(n) {
	for (const cb of listeners) cb(n, state[n]);
}

const fetchSoon = { 1: null, 2: null };
function fetchOutline(n) {
	// a patch load sends both names and a sample swap its "loaded": once per frame
	if (fetchSoon[n]) return;
	fetchSoon[n] = requestAnimationFrame(async () => {
		fetchSoon[n] = null;
		try {
			const r = await fetch(`/sample-outline.json?osc=${n}`, { cache: "no-store" });
			const d = await r.json();
			state[n].sample = d.name ? { name: d.name, seconds: d.seconds, root: d.root, outline: d.outline.map((v) => v / 1000) } : null;
			changed(n);
		} catch (e) {
			// the synth is restarting: the next full update asks again
		}
	});
}

async function loadList() {
	try {
		const r = await fetch("/samples.json", { cache: "no-store" });
		list = (await r.json()).samples;
	} catch (e) {
		list = null;
	}
	return list;
}

// ---- the picker -------------------------------------------------------------

let sheet = null;
let sheetOsc = 1; // the oscillator the sheet picks for
function ensureSheet() {
	if (sheet) return sheet;
	sheet = document.createElement("div");
	sheet.className = "select-sheet sample-sheet";
	sheet.innerHTML = '<div class="select-sheet-list" role="listbox"></div><input type="file" accept=".wav,audio/wav,audio/x-wav" hidden>';
	sheet.addEventListener("click", (e) => {
		if (e.target === sheet) closeSheet();
	});
	document.addEventListener("keydown", (e) => {
		if (e.key === "Escape" && sheet.classList.contains("shown")) {
			closeSheet();
			e.stopImmediatePropagation();
		}
	}, true);
	const input = sheet.querySelector("input[type=file]");
	input.addEventListener("change", () => {
		if (input.files[0]) upload(sheetOsc, input.files[0]);
	});
	document.body.appendChild(sheet);
	return sheet;
}

function closeSheet() {
	sheet?.classList.remove("shown");
}

function pick(n, name) {
	socket.send("/command/samplepick", `${n} ${name}`);
}

async function openPicker(n) {
	const s = ensureSheet();
	sheetOsc = n;
	const box = s.querySelector(".select-sheet-list");
	box.innerHTML = '<div class="sample-sheet-wait">…</div>';
	s.classList.add("shown");
	const items = (await loadList()) || [];
	box.innerHTML = "";
	const head = document.createElement("div");
	head.className = "sample-sheet-head";
	head.textContent = `OSC ${n} Sample`;
	box.appendChild(head);
	let bundled = null;
	for (const it of items) {
		if (bundled !== null && bundled !== it.bundled) box.appendChild(Object.assign(document.createElement("hr")));
		bundled = it.bundled;
		const b = document.createElement("button");
		b.type = "button";
		b.textContent = it.label;
		b.title = it.bundled ? "Built in" : it.name;
		if (it.name === state[n].wanted) b.classList.add("on");
		b.addEventListener("click", () => {
			if (it.name !== state[n].wanted) pick(n, it.name);
			closeSheet();
		});
		box.appendChild(b);
	}
	if (!items.some((it) => !it.bundled)) {
		const hint = document.createElement("div");
		hint.className = "sample-sheet-hint";
		hint.textContent = DESK ? "Your own samples: Upload WAV below, or copy them into ~/synthpi/samples." : "Your own samples: upload them on the desktop page, or copy them into ~/synthpi/samples.";
		box.appendChild(hint);
	}
	if (DESK) {
		const up = document.createElement("button");
		up.type = "button";
		up.className = "sample-upload";
		up.textContent = "Upload WAV…";
		up.addEventListener("click", () => {
			const input = s.querySelector("input[type=file]");
			input.value = "";
			input.click();
		});
		box.appendChild(up);
	}
	const on = box.querySelector(".on");
	if (on) on.scrollIntoView({ block: "center" });
}

/** a file name the synth takes: letters, digits and a few signs, ending in .wav */
function safeName(name) {
	const base = labelOf(name).replace(/[^\p{L}\p{N} _.,()+'&-]+/gu, "-").replace(/^\.+/, "").slice(0, 110) || "Sample";
	return `${base}.wav`;
}

async function upload(n, file) {
	const name = safeName(file.name);
	const post = (replace) => fetch(`/samples/upload?name=${encodeURIComponent(name)}${replace ? "&replace=1" : ""}`, { method: "POST", body: file });
	closeSheet();
	try {
		let r = await post(false);
		let d = await r.json();
		if (!d.ok && d.exists) {
			if (!(await ask(`Replace your sample “${labelOf(name)}” with this file?`, "Replace"))) return;
			r = await post(true);
			d = await r.json();
		}
		if (!d.ok) {
			await ask(`“${file.name}” was not added: ${d.reason}.`, "OK");
			return;
		}
		pick(n, d.name);
	} catch (e) {
		await ask(`“${file.name}” was not added: the synth didn't answer.`, "OK");
	}
}

function showName(el, n) {
	const st = state[n];
	const label = el.querySelector(".sp-name");
	const text = labelOf(st.wanted) || "—";
	if (label.textContent !== text) label.textContent = text;
	// missing: the patch names a file the synth doesn't have (the fallback plays)
	const missing = !!(st.wanted && st.sample && st.sample.name !== st.wanted);
	el.classList.toggle("missing", missing);
	el.title = missing ? `“${labelOf(st.wanted)}” is missing: “${labelOf(st.sample.name)}” plays` : `OSC ${n} sample: ${labelOf(st.wanted)}`;
}

export function initSamples() {
	const pickers = [...document.querySelectorAll(".samplepick[data-sample-osc]")];
	for (const el of pickers) {
		const n = Number(el.dataset.sampleOsc);
		el.querySelector("button").addEventListener("click", () => openPicker(n));
	}
	const redraw = (n) => pickers.forEach((el) => Number(el.dataset.sampleOsc) === n && showName(el, n));
	onSample(redraw);
	for (const n of [1, 2]) {
		socket.onCommand(`/osc/${n}/gran/sample`, (_p, value) => {
			if (value !== state[n].wanted) {
				state[n].wanted = value;
				changed(n);
			}
			fetchOutline(n); // every full update: the playing one may differ
		});
		socket.onCommand(`/osc/${n}/gran/loaded`, () => fetchOutline(n));
	}
	socket.onCommand("/samples/changed", () => {
		list = null;
		if (sheet?.classList.contains("shown")) closeSheet();
	});
}
