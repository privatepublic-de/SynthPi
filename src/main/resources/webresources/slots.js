// The modulation slots (ModMatrix.java, patches/MODMATRIX.md): 12 routings,
// each a source, a target, a depth, a via source that scales the depth, and
// an Invert switch for the via. Parameters /mtx/<n>/source|target|depth|via|
// invert (n 1–12); source, target and via are fixed codes stored as
// code / 1023. A whole slot is set in one message, /command/slot, so no
// half-built slot plays.
//
// This module keeps the slots as the synth has them and knows every code's
// name, group and law (keep it in step with ModMatrix.java). The MTX page
// (slotlist.js), the routing sheet (modsheet.js) and the marks
// (modsources.js) read it.

import { socket } from "./socket.js";
import { ENGINES_SHOWN, OSC_ENGINES, engineOf, MT, oscTarget } from "./layout.js";

export const SLOTS = 12;
export const CODE_MAX = 1023;
const FIELDS = ["source", "target", "depth", "via", "invert"];
export const slotPath = (n, f) => `/mtx/${n}/${f}`;

// ---- sources -----------------------------------------------------------------

/** the sources by code (0 none); bipolar ones scale a via as (x + 1) / 2;
 * global ones are the only ones a global target (the FX) takes */
export const SOURCES = [
	{ code: 1, name: "LFO 1", bipolar: true, global: true },
	{ code: 2, name: "LFO 2", bipolar: true, global: true },
	{ code: 3, name: "Env 1" },
	{ code: 4, name: "Env 2" },
	{ code: 5, name: "Wheel", global: true },
	{ code: 6, name: "Pressure", global: true },
	{ code: 7, name: "Velocity" },
	{ code: 8, name: "Key", bipolar: true },
	{ code: 9, name: "Turing", bipolar: true, global: true },
	{ code: 10, name: "Amp Env" },
	{ code: 11, name: "Random", bipolar: true },
	{ code: 12, name: "LPG" },
	{ code: 13, name: "Filter Env 1" },
	{ code: 14, name: "Filter Env 2" },
	{ code: 15, name: "Drift", bipolar: true },
];
const SOURCE_BY_CODE = new Map(SOURCES.map((s) => [s.code, s]));
export const sourceName = (code) => (code ? SOURCE_BY_CODE.get(code)?.name ?? `Source ${code}` : "None");
export const sourceCode = (name) => SOURCES.find((s) => s.name === name)?.code ?? 0;
export const isGlobalSource = (code) => !!SOURCE_BY_CODE.get(code)?.global;

// ---- targets -----------------------------------------------------------------

export const T = MT;
export { oscTarget };
const OSC1_BASE = 128, OSC2_BASE = 512, ENGINE_SPAN = 32, GLOBAL_BASE = 896;

/** each engine's targets in phase 1, by k (ModMatrix K_*), in P.OscillatorMode order */
const ENGINE_TARGETS = {
	blep: ["Shape", "Sub"],
	wt: ["Wave"],
	add: ["Bright", "Odd/Even", "Formant", "Focus", "Stretch", "Comb", "Shimmer"],
	exc: ["Excite", "Position", "Damping", "Decay"],
	fm: ["Amount", "Feedback", "Fine", "OSC 1 In"], // OSC 1 In: OSC 2 only (OSC2_ONLY)
	gran: ["Position", "Width", "Density", "Movement", "Spray", "Feedback", "Reverse"], // the last two: OSC 2 only, with OSC 1 as the source
	west: ["Timbre", "Index", "Symmetry", "AM"],
	modal: ["Geometry", "Brightness", "Damping", "Position", "Timbre"],
	off: [],
};
/** targets OSC 1 has none of: OSC 1's signal into OSC 2's FM and into its grains */
const OSC2_ONLY = [oscTarget(1, "fm", 3), oscTarget(1, "gran", 5), oscTarget(1, "gran", 6)];
const GRAN_LIVE = [oscTarget(2, "gran", 5), oscTarget(2, "gran", 6)];
const OSC1_IN = oscTarget(2, "fm", 3);
const ENGINE_KEYS = OSC_ENGINES.map((e) => e.key);

/** an engine target's oscillator (1, 2), 0 for any other code */
export const oscOf = (code) => (code >= OSC1_BASE && code < OSC2_BASE ? 1 : code >= OSC2_BASE && code < GLOBAL_BASE ? 2 : 0);
/** an engine target's engine key, null for any other code */
export function engineKeyOf(code) {
	if (!oscOf(code)) return null;
	return ENGINE_KEYS[Math.floor(((code - OSC1_BASE) % (OSC2_BASE - OSC1_BASE)) / ENGINE_SPAN)] ?? null;
}
const kOf = (code) => ((code - OSC1_BASE) % (OSC2_BASE - OSC1_BASE)) % ENGINE_SPAN;

const VOICE_NAMES = {
	[T.PITCH]: "Pitch", [T.PITCH1]: "Pitch 1", [T.PITCH2]: "Pitch 2", [T.OSC1_LEVEL]: "Level 1", [T.OSC2_LEVEL]: "Level 2", [T.MIX]: "OSC 1·2", [T.RING]: "Ringmod",
	[T.NOISE]: "Noise", [T.CUTOFF1]: "Cutoff 1", [T.CUTOFF2]: "Cutoff 2", [T.RESO1]: "Reso 1", [T.RESO2]: "Reso 2",
	[T.LFO1_DEPTH]: "LFO 1 Depth", [T.LFO1_RATE]: "LFO 1 Rate", [T.LFO2_DEPTH]: "LFO 2 Depth", [T.LFO2_RATE]: "LFO 2 Rate",
	[T.LEVEL]: "Level", [T.AMP_ATTACK]: "Amp Attack", [T.AMP_TIME]: "Amp Decay/Release", [T.DELAY_TIME]: "Delay Time",
	[T.ENV_AMOUNT1]: "Env Amount 1", [T.ENV_AMOUNT2]: "Env Amount 2", [T.DRIVE1]: "Drive 1", [T.DRIVE2]: "Drive 2",
	[T.FILTER_MIX]: "Filter 1·2", [T.SPREAD]: "Spread", [T.COLOR]: "LPG Color", [T.RESPONSE]: "LPG Response",
	[T.ENV1_TIME]: "Env 1 Decay/Release", [T.ENV2_TIME]: "Env 2 Decay/Release",
	[T.DELAY_FEEDBACK]: "Delay Feedback", [T.DELAY_MIX]: "Delay Amount", [T.CHORUS_MIX]: "Chorus Amount",
	[T.CHORUS_RATE]: "Chorus Rate", [T.CHORUS_DEPTH]: "Chorus Depth", [T.CHORUS_FEEDBACK]: "Chorus Feedback",
	[T.REVERB_AMOUNT]: "Reverb Amount", [T.OVERDRIVE]: "FX Drive", [T.OUT_VOLUME]: "Out Volume",
	[T.TURING_RATE]: "Turing Rate", [T.TURING_CHANCE]: "Turing Chance", [T.TURING_JITTER]: "Turing Jitter", [T.REVERB_FREEZE]: "Reverb Freeze",
};

/** a target's name: "Cutoff 1", "Formant 1" */
export function targetName(code) {
	if (!code) return "None";
	if (VOICE_NAMES[code]) return VOICE_NAMES[code];
	const key = engineKeyOf(code);
	const name = key && ENGINE_TARGETS[key][kOf(code)];
	if (!name) return `Target ${code}`;
	return `${name} ${oscOf(code)}`;
}

/** the picker's groups, left to right: [title, codes]; the oscillators'
 * groups are built from their engines (targetGroups) */
const VOICE_GROUPS = [
	["Pitch", [T.PITCH, T.PITCH1, T.PITCH2]],
	["Filter", [T.CUTOFF1, T.CUTOFF2, T.RESO1, T.RESO2, T.ENV_AMOUNT1, T.ENV_AMOUNT2, T.DRIVE1, T.DRIVE2]],
	["Level", [T.OSC1_LEVEL, T.OSC2_LEVEL, T.MIX, T.RING, T.NOISE, T.LEVEL, T.FILTER_MIX, T.SPREAD, T.COLOR, T.RESPONSE]],
	["Mod", [T.LFO1_DEPTH, T.LFO1_RATE, T.LFO2_DEPTH, T.LFO2_RATE, T.TURING_RATE, T.TURING_CHANCE, T.TURING_JITTER]],
	["Envelopes", [T.AMP_ATTACK, T.AMP_TIME, T.ENV1_TIME, T.ENV2_TIME]],
	["FX", [T.DELAY_TIME, T.DELAY_FEEDBACK, T.DELAY_MIX, T.CHORUS_MIX, T.CHORUS_RATE, T.CHORUS_DEPTH, T.CHORUS_FEEDBACK,
		T.REVERB_AMOUNT, T.REVERB_FREEZE, T.OVERDRIVE, T.OUT_VOLUME]],
];

/** every target group: Pitch, OSC 1, OSC 2 (each engine's targets, the
 * engine it plays now first, now: true), Filter, Level, Mod, Amp Env, FX.
 * [{ title, codes, engine?, now? }] */
export function targetGroups() {
	const osc = (n) => {
		const now = engineOf(n);
		// an engine an oscillator can't take (layout.js hiddenEngines): no targets of it there
		const keys = [now, ...ENGINES_SHOWN.filter((e) => e.key !== now && !e.silent && !e[n === 1 ? "osc2Only" : "osc1Only"]).map((e) => e.key)];
		return keys.map((key) => ({ title: `OSC ${n}`, engine: key, now: key === now, codes: ENGINE_TARGETS[key].map((_t, k) => oscTarget(n, key, k)).filter((c) => !OSC2_ONLY.includes(c)) }));
	};
	return [
		{ title: VOICE_GROUPS[0][0], codes: VOICE_GROUPS[0][1] },
		...osc(1),
		...osc(2),
		...VOICE_GROUPS.slice(1).map(([title, codes]) => ({ title, codes })),
	];
}

/** why a per-voice source or via is no use on a synth-wide target */
export const GLOBAL_ONLY = "FX, Out Volume and Turing only take LFO 1, LFO 2, Wheel, Pressure or Turing";
export const isGlobalTarget = (code) => code >= GLOBAL_BASE;
export const isPitchTarget = (code) => code === T.PITCH || code === T.PITCH1 || code === T.PITCH2;

/** what Excite reads at note-on (ExciterOscillator.trigger): the global LFOs, Turing, Wheel, Velocity, Key, Random, Drift */
const EXCITE_READS = new Set([1, 2, 5, 7, 8, 9, 11, 15]);

/**
 * Why a slot plays nothing now, or "" when it plays: another engine's
 * control, Excite from a source it doesn't read,
 * a global target from a per-voice source or via. The slot stays in the patch and
 * plays again when that changes.
 */
export function idleWhy(source, target, via = 0) {
	const key = engineKeyOf(target);
	if (key) {
		const osc = oscOf(target);
		const now = engineOf(osc);
		if (key !== now) return `OSC ${osc} plays ${OSC_ENGINES.find((e) => e.key === now).name} now`;
		if (key === "exc" && kOf(target) === 0 && source && !EXCITE_READS.has(source)) return "Excite only takes LFOs, Turing, Wheel, Velocity, Key, Random and Drift";
		if (GRAN_LIVE.includes(target) && !granLive) return "OSC 2's grains play a sample now, not OSC 1";
		if ((target === OSC1_IN || GRAN_LIVE.includes(target)) && engineOf(1) === "off") return "OSC 1 is off";
		return "";
	}
	if (isGlobalTarget(target) && source && !isGlobalSource(source)) return GLOBAL_ONLY;
	if (isGlobalTarget(target) && via && !isGlobalSource(via)) return `${GLOBAL_ONLY} as via`;
	// what the faders show as ghosts (layout.js ghost): the lowpass gate's
	// controls as VCA, the two paths' mix and spread in Serial routing (Spread also
	// places Unison's voices)
	if ((target === T.RESPONSE || target === T.COLOR) && ampMode === 0) return "off in VCA mode (Amp module)";
	if ((target === T.FILTER_MIX || (target === T.SPREAD && !unison)) && routing === 0) return "off in Serial routing (Filters module)";
	if (target === T.REVERB_FREEZE && !frost) return "the Reverb's Type is not Frost";
	const osc = target === T.OSC1_LEVEL ? 1 : target === T.OSC2_LEVEL ? 2 : 0;
	if (osc && engineOf(osc) === "off") return `OSC ${osc} is off`;
	return "";
}
/** …in a word, beside the end that is why: { source, target }, "" for none.
 * An LFO at Depth 0 too (isMuted) */
export function idleNote(source, target, via = 0) {
	const note = { source: isMuted(source) ? "Depth 0" : "", target: "" };
	if (!idleWhy(source, target, via)) return note;
	const key = engineKeyOf(target);
	if (key && key !== engineOf(oscOf(target))) note.target = OSC_ENGINES.find((e) => e.key === key).name;
	else if (GRAN_LIVE.includes(target) && !granLive) note.target = "Sample";
	else if (target === OSC1_IN || GRAN_LIVE.includes(target)) note.target = "OSC 1 Off";
	else if (target === T.REVERB_FREEZE && !frost && isGlobalSource(source)) note.target = "Not Frost";
	else if (isGlobalTarget(target) && isGlobalSource(source)) note.target = "Idle";
	else if (key || isGlobalTarget(target)) note.source = "No Effect";
	else if (target === T.OSC1_LEVEL || target === T.OSC2_LEVEL) note.target = "Off";
	else note.target = target === T.RESPONSE || target === T.COLOR ? "VCA" : "Serial";
	return note;
}
let granLive = false;
let ampMode = 0;
let frost = false;
let routing = 0;
let unison = false;

// ---- depths --------------------------------------------------------------------

/** a signed number: one decimal below 10, no sign on 0 */
function signed(x) {
	const a = Math.abs(x);
	const t = a < 9.95 ? a.toFixed(1) : String(Math.round(a));
	if (t === "0.0") return "0";
	return `${x > 0 ? "+" : "−"}${t}`;
}
const quartic = (v) => {
	const c = (v - 0.5) * 2;
	return Math.sign(c) * c * c * c * c;
};

/** a slot's depth on a target as a cap shows it: semitones (cents below one)
 * on the pitch targets (P.PITCH_OCTAVES = 4 at full depth), per cent of full
 * depth elsewhere, each with its unit (a bare "+2.6" on a time read like a
 * factor) */
export function depthText(target, v) {
	if (isPitchTarget(target)) {
		const st = quartic(v) * 48;
		if (Math.abs(st) < 0.995) {
			const ct = Math.round(st * 100);
			return ct === 0 ? "0" : `${ct > 0 ? "+" : "−"}${Math.abs(ct)} ¢`;
		}
		return `${signed(st)} st`;
	}
	const t = signed(quartic(v) * 100);
	return t === "0" ? t : `${t} %`;
}
/** …as words: titles, the drag bubble, aria ("+50 %", "+12 st") */
export const depthLabel = depthText;
/** a new routing's depth: small, so nothing jumps: +6 % of the travel, +½ st on a pitch target */
export const newDepth = (target) => (isPitchTarget(target) ? 0.66 : 0.75);

// ---- the slots as the synth has them --------------------------------------------

const code = (v) => Math.max(0, Math.min(CODE_MAX, Math.round((v ?? 0) * CODE_MAX)));

/** slot n (1–12): { n, source, target, depth (0..1), via, invert (bool) } */
export const slots = Array.from({ length: SLOTS }, (_x, i) => ({ n: i + 1, source: 0, target: 0, depth: 0.5, via: 0, invert: false }));

/** a slot that does something: a target, a source, a depth off the centre */
export const isRouted = (s) => s.target !== 0 && s.source !== 0 && Math.abs(s.depth - 0.5) > 0.004;
/** a slot that is in use (its target set): the list shows it as a routing */
export const isUsed = (s) => s.target !== 0;
/** the first free slot (1–12), 0 for none */
export const freeSlot = () => slots.find((s) => !isUsed(s))?.n ?? 0;

const watchers = [];
const changed = socket.batched(() => watchers.forEach((cb) => cb()));
/** cb() after the slots changed (once per update: a patch load sets all 60) */
export function onSlots(cb) {
	watchers.push(cb);
}

/** the depth's own subscribers (faders) get its value from the synth; the rest here */
for (const s of slots) {
	FIELDS.forEach((f) =>
		socket.onParam(slotPath(s.n, f), (v) => {
			if (f === "depth") s.depth = v;
			else if (f === "invert") s.invert = v >= 0.5;
			else s[f] = code(v);
			changed();
		}),
	);
	// a slot's engine targets change their meaning with the engines: marks too
}
/** LFO n's Depth knob (MOD page) and the slot target that moves it */
const LFO_DEPTH = { 1: ["/mod/1/amount", 10], 2: ["/mod/2/amount", 12] };
const lfoDepth = { 1: 1, 2: 1 };
for (const n of [1, 2]) {
	socket.onParam(LFO_DEPTH[n][0], (v) => {
		const was = lfoDepth[n] > 0;
		lfoDepth[n] = v;
		if (was !== v > 0) changed();
	});
}

/** an LFO at Depth 0 that no slot modulates: its routings do nothing */
export function isMuted(code) {
	const d = LFO_DEPTH[code];
	if (!d || lfoDepth[code] > 0) return false;
	return !slots.some((s) => s.target === d[1] && isRouted(s) && !idleWhy(s.source, s.target, s.via));
}

// the engines decide which slots are idle
socket.onParam("/osc/mode", () => changed());
socket.onParam("/osc/2/mode", () => changed());
// …and so do the Amp's Mode and the filter routing
socket.onParam("/osc/2/gran/source", (v) => {
	if (granLive === v > 0) return;
	granLive = v > 0;
	changed();
});
socket.onParam("/amp/lpg/mode", (v) => {
	const m = Math.round(Math.max(0, Math.min(1, v)) * 2);
	if (m === ampMode) return;
	ampMode = m;
	changed();
});
// …and the reverb's Type
socket.onParam("/fx/reverb/type", (v) => {
	const f = Math.round(v * 2) === 1;
	if (f === frost) return;
	frost = f;
	changed();
});
socket.onParam("/filter/parallel", (v) => {
	const r = Math.round(Math.max(0, Math.min(1, v)) * 2);
	if (r === routing) return;
	routing = r;
	changed();
});
// Spread places Unison's voices, in Serial routing too
socket.onParam("/osc/unison", (v) => {
	if (unison === Math.round(v * 7) > 0) return;
	unison = Math.round(v * 7) > 0;
	changed();
});

/** Sets a whole slot in one message (missing fields keep theirs). */
export function setSlot(n, fields) {
	const s = { ...slots[n - 1], ...fields };
	socket.send("/command/slot", `${n} ${s.source} ${s.target} ${s.depth} ${s.via} ${s.invert ? 1 : 0}`);
}
/** Empties slot n. */
export const clearSlot = (n) => setSlot(n, { source: 0, target: 0, depth: 0.5, via: 0, invert: false });

/** A new routing in the first free slot; returns its number, 0 when all are used. */
export function addRouting(source, target, depth = newDepth(target)) {
	const n = freeSlot();
	if (n) setSlot(n, { source, target, depth, via: 0, invert: false });
	return n;
}
