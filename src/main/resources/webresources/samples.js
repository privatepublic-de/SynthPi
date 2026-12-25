// The Granular engine's samples, on both UIs.
//
// Keeps each oscillator's sample: the name its patch asks for
// (/osc/n/gran/sample, from every full update and every pick) and the one
// that plays (/sample-outline.json?osc=n: its outline, length, root key;
// fetched again on /osc/n/gran/loaded). They differ while a sample loads, and
// when its file is missing: the fallback plays, the patch keeps the name.
// onSample tells the picture (fader-scope.js) and the pickers.
//
// The picker (layout.js granOsc samplePick): the oscillator's display is the
// button, its name in a chip in the corner; on the selected block a tap
// opens a sheet of every sample
// (/samples.json, again on /samples/changed), the current one lit. A pick
// sends /command/samplepick: Root follows the file's root key. On the
// desktop the sheet ends in Upload WAV…: the file is posted to
// /samples/upload (a name taken asks first) and then picked. The Pi kiosk
// has no file dialog: its samples are copied into ~/synthpi/samples.
// Each of your own samples shows how many stored patches play it (uses, from
// the list). The head's Delete switches the sheet to deleting, on both UIs: a
// tap on one of your samples asks first, naming the patches that play it
// (/samples/uses) and whether the sound now does; they keep the name and play
// the fallback. Built-in samples can't be deleted. No rename: patches name
// their sample by file name.
//
// OSC 2 can take OSC 1's signal instead (/osc/2/gran/source): the sheet's
// first entry, "OSC 1", which the chip then says; picking a sample goes back
// (the synth clears the source).

import { socket } from "./socket.js";
import { ask } from "./modal.js";

const DESK = document.body.classList.contains("desk");
const state = {
	1: { wanted: "", sample: null },
	2: { wanted: "", sample: null, live: false, follows: true }, // live: OSC 1's signal, no sample
};
const listeners = [];
let list = null; // [{ name, label, bundled }]

/** the name as shown: without ".wav" */
export const labelOf = (name) => String(name || "").replace(/\.wav$/i, "");

/** cb(n, { wanted, sample, live }) on every change of oscillator n's sample;
 * sample: { name, seconds, root, outline: [min, max, …] in −1..1 } or null */
export function onSample(cb) {
	listeners.push(cb);
}

/** OSC 1's recording (LiveGrains): the seconds it keeps, and from which
 * Movement (0..1, ×0.95) the grains follow what is played */
export const LIVE_SECONDS = 2.5;
export const liveFollows = (v) => 4 * (2 * v - 1) * Math.abs(2 * v - 1) >= 0.95;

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
let deleting = false; // the sheet deletes instead of picking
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
	deleting = false;
}

function pick(n, name) {
	socket.send("/command/samplepick", `${n} ${name}`);
}

const usesText = (k) => (k === 1 ? "1 patch" : `${k} patches`);

async function openPicker(n) {
	const s = ensureSheet();
	sheetOsc = n;
	const box = s.querySelector(".select-sheet-list");
	if (!box.childElementCount) box.innerHTML = '<div class="sample-sheet-wait">…</div>';
	s.classList.add("shown");
	const items = (await loadList()) || [];
	const own = items.some((it) => !it.bundled);
	if (!own) deleting = false;
	s.classList.toggle("deleting", deleting);
	box.innerHTML = "";
	const head = document.createElement("div");
	head.className = "sample-sheet-head";
	const title = document.createElement("span");
	title.textContent = deleting ? "Pick a Sample to Delete" : `OSC ${n} Sample`;
	head.appendChild(title);
	if (own) {
		const del = document.createElement("button");
		del.type = "button";
		del.className = "sample-delete-mode";
		del.textContent = deleting ? "Done" : "Delete";
		del.addEventListener("click", () => {
			deleting = !deleting;
			openPicker(n);
		});
		head.appendChild(del);
	}
	box.appendChild(head);
	if (n === 2 && !deleting) {
		const b = document.createElement("button");
		b.type = "button";
		b.className = "sample-osc1";
		b.textContent = "OSC 1";
		const off = document.body.dataset.osc1 === "off";
		b.title = off ? "OSC 1 is off: nothing to record" : "Grains from OSC 1's signal, recorded as it plays";
		b.classList.toggle("faint", off);
		b.classList.toggle("on", state[2].live);
		b.addEventListener("click", () => {
			if (!state[2].live) socket.send("/osc/2/gran/source", 1);
			closeSheet();
		});
		head.insertBefore(b, head.children[1] ?? null);
	}
	let bundled = null;
	for (const it of items) {
		if (bundled !== null && bundled !== it.bundled) box.appendChild(Object.assign(document.createElement("hr")));
		bundled = it.bundled;
		const b = document.createElement("button");
		b.type = "button";
		const label = document.createElement("span");
		label.className = "sp-label";
		label.textContent = it.label;
		b.appendChild(label);
		if (!it.bundled) {
			const k = it.uses || 0;
			const c = document.createElement("span");
			c.className = "sp-uses" + (k ? "" : " none");
			c.textContent = k;
			b.appendChild(c);
		}
		b.title = it.bundled ? "Built in" : `${it.name}: in ${usesText(it.uses || 0)}`;
		if (it.name === state[n].wanted && !state[n].live) b.classList.add("on");
		if (deleting && it.bundled) b.disabled = true;
		b.addEventListener("click", () => {
			if (deleting) {
				if (!it.bundled) remove(it);
				return;
			}
			if (it.name !== state[n].wanted || state[n].live) pick(n, it.name);
			closeSheet();
		});
		box.appendChild(b);
	}
	if (!own) {
		const hint = document.createElement("div");
		hint.className = "sample-sheet-hint";
		hint.textContent = DESK ? "Your own samples: Upload WAV below, or copy them into ~/synthpi/samples." : "Your own samples: upload them on the desktop page, or copy them into ~/synthpi/samples.";
		box.appendChild(hint);
	}
	if (DESK && !deleting) {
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
	if (on && !deleting) on.scrollIntoView({ block: "center" });
}

/** asks, naming what plays the sample, then deletes it; the sheet stays */
async function remove(it) {
	let u = { patches: [], now: false, kept: false };
	try {
		u = await (await fetch(`/samples/uses?name=${encodeURIComponent(it.name)}`, { cache: "no-store" })).json();
	} catch (e) {
		// asked without the list
	}
	const lines = [`Delete your sample “${it.label}”?`];
	const p = u.patches;
	if (p.length) {
		const shown = p.slice(0, 4).join("\n");
		lines.push(`Played by ${usesText(p.length)}:\n${shown}${p.length > 4 ? `\n…and ${p.length - 4} more` : ""}`);
	} else {
		lines.push("No stored patch plays it.");
	}
	if (u.now) lines.push("The sound playing now uses it.");
	else if (u.kept) lines.push("Your kept edited sound uses it.");
	if (p.length || u.now || u.kept) lines.push("They keep its name and play “Voice” instead, until a file of that name is uploaded again.");
	if (!(await ask(lines.join("\n\n"), "Delete"))) return;
	try {
		const d = await (await fetch(`/samples/delete?name=${encodeURIComponent(it.name)}`, { method: "POST" })).json();
		if (!d.ok) await ask(`“${it.label}” was not deleted: ${d.reason}.`, "OK");
	} catch (e) {
		await ask(`“${it.label}” was not deleted: the synth didn't answer.`, "OK");
	}
	// /samples/changed draws the sheet again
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
	const text = st.live ? "OSC 1" : labelOf(st.wanted) || "—";
	if (label.textContent !== text) label.textContent = text;
	// missing: the patch names a file the synth doesn't have (the fallback plays)
	const missing = !!(!st.live && st.wanted && st.sample && st.sample.name !== st.wanted);
	el.classList.toggle("missing", missing);
	// following OSC 1, now is at the picture's right end: the name keeps to the left
	el.classList.toggle("left", !!st.live && st.follows);
	el.title = st.live ? "OSC 2's grains read OSC 1's signal" : missing ? `“${labelOf(st.wanted)}” is missing: “${labelOf(st.sample.name)}” plays` : `OSC ${n} sample: ${labelOf(st.wanted)}`;
	el.ariaLabel = el.title;
}

export function initSamples() {
	const pickers = [...document.querySelectorAll(".samplepick[data-sample-osc]")];
	for (const el of pickers) {
		const n = Number(el.dataset.sampleOsc);
		// the whole display; on the other block the tap selects it (fader.js)
		el.parentElement.addEventListener("click", () => {
			if (document.body.dataset.oscSel === String(n)) openPicker(n);
		});
	}
	const redraw = (n) => pickers.forEach((el) => Number(el.dataset.sampleOsc) === n && showName(el, n));
	onSample(redraw);
	socket.onParam("/osc/2/gran/movement", (v) => {
		if (state[2].follows === liveFollows(v)) return;
		state[2].follows = liveFollows(v);
		if (state[2].live) changed(2);
	});
	socket.onParam("/osc/2/gran/source", (v) => {
		if (state[2].live === v > 0) return;
		state[2].live = v > 0;
		changed(2);
	});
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
		if (sheet?.classList.contains("shown")) openPicker(sheetOsc);
	});
}
