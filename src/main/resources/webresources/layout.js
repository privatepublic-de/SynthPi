// The synth's controls, grouped into modules, in the order every UI shows
// them. One source of truth for names, grouping and mode rules: both the
// Pi's fader UI and the desktop are built from this (layout-render.js), so a
// control is renamed, moved or hidden in one place.
//
// Page      { id, tab, tint, cols, rows, modules, modes }  tab = short page name;
//           modes as for controls: the tab only shows in them
//           (two pages may share a tab name in different modes);
//           rows: more rows of shorter faders, modules say their `row`;
//           piRows / piRow / piCol: the page's own grid (CSS
//           grid-template-rows / grid-row / grid-column) when it differs
//           from that order
// Module    { id, title, span, header, controls, ... }
//   title     "OSC 1"; null = no title (the controls name it)
//   header    items (below); false = no header strip, the first control
//             (a stack) sits in its place
//   titles    per oscillator mode, e.g. { exc: "OSC 1, 2" }
//   instances [1, 2]: one module per filter; "{n}" in paths and titles is
//             the instance, "{/n}" is "/n" but nothing for the first (Env 1
//             is /mod/env, Env 2 /mod/env/2). A UI may show them side by
//             side or switch between them (`switch` names that group: the
//             tabs switch the modules of that group only).
//   ghost     "va" | "split" | "digital": shown but inactive unless the
//             engine is VA / filter routing is Parallel or Per OSC (serial
//             routing is mono: no filter mix, no spread) / the delay is digital;
//             an inactive fader says why in its track (layout-render GHOST_WHY)
//   scope     oscillator number: waveform display for that oscillator
//   core      the page's main module(s), set apart so they read first: the
//             two oscillators / strings, the filter, the amp envelope, the LFO
//             (one per page at most, or one pair; FX and MTX have none)
//   inner     Pi: the module's slot is wider than its control columns; its
//             own grid of this many columns instead of the page's (oscPage)
//   view      { id, title, kind: "pad" }: the module can show its XY pad
//             instead of the plain faders (remembered per id)
//   off       on/off path ("{n}" = instance): the module's controls are
//             drawn dimmed while it is 0 (a switched-off filter)
// Control   { kind, path, label, col, ... }
//   kind      fader | select | toggle | stack (toggles in one column)
//             | envelope (ADSR: graph, with its four faders below on the
//             Pi; chips: [{ path, label, idleOn, tip }] its switches (Velocity,
//             Loop, Sync), drawn as chips in the graph's top right
//             corner, where no point of the curve can be) | pad (XY with the filter's response curve and a row of
//             horizontal faders below; x, y, type, faders[].path: paths;
//             vertical: the faders below are short vertical ones;
//             spectrum: oscillator number = the additive spectrum behind
//             the point instead of a filter curve, x Formant, y Focus)
//   idleOn    path: the fader is drawn dimmed while that parameter is 0
//             (Formant does nothing at Focus 0); it still works;
//             idleWhenOn: dimmed while it is on instead (the Turing Rate
//             with Key)
//   row       2: a second row of controls under the first
//   modes     oscillator modes that show it ("blep", "wt", "add", "exc", "fm");
//             missing = all
//   labels    per mode, e.g. { add: "Timbre", exc: "Excite" }
//   col       fader-UI column inside the module (1-based), or "2 / span 3"
//   foot      select only: [{ path, label, tip, idleOn, modes }] lamp chips
//             (on/off, like Mono) under its options: the module's switches,
//             kept out of the header (LFO Sync and Retrig under Shape, the
//             filter's On under Type, OSC 2 Key under Wave)
//   stack     items: [{ path, label, lamp, tip, idleOn }]: toggles in a
//             column; lamp = a lamp chip (on/off) instead of a big button
//             (Mono, the Turing clock's Sync and Key)
//   routing   options (path, like a select) in a row over the drawing of
//             the filters' signal flow (routing.js), two columns wide
//   bipolar   centred value; mix: a two-way balance; serverLabel: show the
//             synth's own value text (units like "st", "¢", "Hz")
//   steps     fader: a stepped fader over that many values (step i sends
//             i / (steps - 1), as the engine rounds it): tick marks, equal
//             finger travel per step, the wheel and arrow keys one step;
//             rest: the step a double-tap returns to (default 0). Value
//             text from the synth (wave and ratio names)
//   hideLabel select: no label line over the options (Engine's Mode: the
//             module title says it); still its accessible name
//   mod       fader: the matrix column (matrix.js TARGETS index) that
//             modulates it, or one per instance ({ 1: 6, 2: 7 }); its label
//             then shows as a pill, a button to its routings
//             (modsources.js). pad: xmod / ymod, the same for its x / y axis. Additive's
//             spectrum faders get theirs from their picks (addmods.js)
// Header items: { kind: toggle | pick | segselect | view | switch | steps | modbtn, ... }
//   steps: the Turing machine's line, one bar per step
//   toggle: a lamp chip in the header, the last resort for a module's
//   switch (OSC 2 Sync: the oscillator's own setting, no column for it);
//   idleOn path = drawn dimmed while that parameter is 0; tip = hover text
//   pick: options, tip; modbtn: { osc } the additive "Mod" button
//   modes as for controls; left: true = next to the title (otherwise
//   pushed to the right edge);
//   switch = the instance switch, drawn as tabs "<title> 1" / "<title> 2"
//   in place of the title: onPath = each tab's name dims while that instance is
//   off (filters); mod = its matrix source name ("LFO {n}"), each tab
//   gets its count badge instead (modsources.js), view = the view toggle
// modSource: a module that is a matrix source (Turing): its title gets
//   its count badge and a tap on it opens its routings (modsheet.js)

/** The oscillator engines in the order of the synth's /osc/mode steps
 * (P.OscillatorMode): the key pages and controls use in `modes`, and the
 * name the synth shows. Add an engine here (and a fader.css mode rule). */
export const OSC_ENGINES = [
	{ key: "blep", name: "VA" },
	{ key: "wt", name: "Table" },
	{ key: "add", name: "Additive" },
	{ key: "exc", name: "Exciter" },
	{ key: "fm", name: "FM" },
];
export const OSC_MODES = OSC_ENGINES.map((e) => e.key);
/** an /osc/mode value as its engine key */
export const modeKeyOf = (v) => OSC_MODES[Math.round(v * (OSC_MODES.length - 1))] ?? OSC_MODES[0];

const WAVES = ["Sine", "Tri", "Saw", "Pulse"];
const WAVESETS = ["Gap Saw", "Hollow", "Metal", "Octave", "FM", "Vowels", "Keys", "Fold"];
export const FILTER_TYPES = ["LP24", "LP12", "BP", "HP", "Notch", "Allpass"];
const ADSR = ["Attack", "Decay", "Sustain", "Release"];
// Additive mode: what each oscillator's two "Shape" matrix columns (Wave n,
// PW n) modulate, picked in their OSC module (AdditiveOscillator order). The
// matrix then names those columns after their target, e.g. "Formant 1".
export const ADD_DESTS = ["Bright", "Odd/Even", "Formant", "Focus", "Stretch", "Comb"];
/** Matrix column names per oscillator mode (matrix column → name), where
 * they differ from MATRIX below. "—" marks a column that engine doesn't
 * read: VA has no wave to sweep (PW n is its Shape fader), Table and
 * Exciter have no pulse width (Exciter: Wave n is string n's Excite, LFO at
 * note start). Exciter calls its oscillators strings, FM pairs (each a
 * modulator → carrier operator pair). Additive names its Shape columns
 * after their picks (ADD_MTX_COLUMNS). FM: Wave n is pair n's Amount (the
 * index), PW n its Feedback. */
export const MTX_MODE_NAMES = {
	blep: { 2: "Shape 1", 3: "Shape 2", 4: "—", 5: "—" },
	wt: { 2: "—", 3: "—" },
	exc: { 4: "Excite 1", 5: "Excite 2", 2: "—", 3: "—", 1: "String 2", 13: "String 1·2" },
	fm: { 4: "Amount 1", 5: "Amount 2", 2: "Feedback 1", 3: "Feedback 2", 1: "Pair 2", 13: "Pair 1·2" },
};
/** matrix column (matrix.js TARGETS index) → [its destination pick, oscillator, default] */
export const ADD_MTX_COLUMNS = {
	2: ["/osc/1/add/pwdest", 1, 1],
	3: ["/osc/2/add/pwdest", 2, 1],
	4: ["/osc/1/add/wavedest", 1, 0],
	5: ["/osc/2/add/wavedest", 2, 0],
};

/** one oscillator's column on the additive OSC page: title, the targets of
 * its two matrix columns, spectrum display, then two rows of faders: the
 * overall shape (Bright, Odd/Even, Comb), the peak and the partials'
 * positions (Formant, Focus, Stretch). The pad view (default) shows the
 * spectrum large instead: drag the formant peak in it (x Formant, y Focus),
 * the other four as short faders in a row below. Both oscillators share the view. */
function addOsc(n) {
	return {
		id: `add${n}`, title: `OSC ${n}`, span: 3, scope: n, core: true,
		view: { id: "addspectrum", kind: "pad", title: "Spectrum Pad / Faders" },
		// the view chip (shared, both switch together) only on OSC 1: OSC 2's
		// header holds Sync instead, and with all four the Pi's wider font
		// pushed Mod out; Sync last, at the right edge as on every engine's
		// page; Mod: the oscillator's two matrix columns, their targets and
		// depths (modsheet.js)
		header: n === 2
			? [{ kind: "modbtn", osc: n }, { kind: "toggle", path: "/osc/2/sync", label: "Sync", tip: "OSC 2 restarts with every cycle of OSC 1" }]
			: [{ kind: "view" }, { kind: "modbtn", osc: n }],
		controls: [
			{
				kind: "pad", col: "1 / span 3", spectrum: n, vertical: true,
				x: `/osc/${n}/add/formant`, y: `/osc/${n}/add/focus`, xlabel: "Formant", ylabel: "Focus",
				faders: [
					{ path: `/osc/${n}/wave`, label: "Bright" },
					{ path: `/osc/${n}/pw`, label: "Odd/Ev", bipolar: true }, // short: four equal columns
					{ path: `/osc/${n}/add/comb`, label: "Comb" },
					{ path: `/osc/${n}/add/stretch`, label: "Stretch", bipolar: true },
				],
			},
			{ kind: "fader", path: `/osc/${n}/wave`, label: "Bright", col: 1 },
			{ kind: "fader", path: `/osc/${n}/pw`, label: "Odd/Even", bipolar: true, col: 2 },
			{ kind: "fader", path: `/osc/${n}/add/comb`, label: "Comb", col: 3 },
			{ kind: "fader", path: `/osc/${n}/add/formant`, label: "Formant", col: 1, row: 2, idleOn: `/osc/${n}/add/focus` },
			{ kind: "fader", path: `/osc/${n}/add/focus`, label: "Focus", col: 2, row: 2 },
			{ kind: "fader", path: `/osc/${n}/add/stretch`, label: "Stretch", bipolar: true, col: 3, row: 2 },
		],
	};
}

// modules on both OSC pages (the additive one and the others')
const ENGINE = {
	id: "engine", title: "Engine", span: 1,
	controls: [
		{ kind: "select", path: "/osc/mode", label: "Mode", hideLabel: true, options: OSC_ENGINES.map((e) => e.name), col: 1 },
	],
};
const OSC2_TUNE = {
	id: "osc2tune", title: "OSC 2 Tune", titles: { exc: "String 2 Tune", fm: "Pair 2 Tune" }, span: 2,
	controls: [
		{ kind: "fader", path: "/osc/2/tuning", label: "Semi", bipolar: true, serverLabel: true, col: 1, mod: 1 },
		{ kind: "fader", path: "/osc/2/tuning/fine", label: "Fine", bipolar: true, serverLabel: true, col: 2 },
	],
};
// Glide and Mono act on the whole voice; no header: the Mono toggle (a lamp
// chip like the headers' on/off switches) takes its place, the fader names itself
const GLIDE = {
	id: "glide", title: null, span: 1, header: false,
	controls: [
		{ kind: "stack", col: 1, items: [{ path: "/osc/mono", label: "Mono", lamp: true }] },
		{ kind: "fader", path: "/osc/gliderate", label: "Glide", col: 1 },
	],
};

const SYNC_LOOP_TIP = "With Loop on: one loop lasts the Decay fader's note value of the MIDI clock";

/** ADSR envelope control: paths base/1..4, its switches as chips in the graph;
 * mods: the matrix column of each fader (A, D, S, R), where it has one */
function envelope(base, col, velocity, mods) {
	const chips = [
		{ path: velocity, label: "Velocity" },
		{ path: `${base}/loop`, label: "Loop" },
		{ path: `${base}/sync`, label: "Sync", idleOn: `${base}/loop`, tip: SYNC_LOOP_TIP },
	];
	return { kind: "envelope", paths: [1, 2, 3, 4].map((i) => `${base}/${i}`), labels: ADSR, col, chips, mods };
}

// The OSC page's modules (VA, Table; per-mode controls inside)
const OSC1_STD = {
	id: "osc1", title: "OSC 1", span: 2, scope: 1, core: true,
	controls: [
		{ kind: "select", path: "/osc/1/wave", label: "Wave", options: WAVES, stepFloor: true, col: 1, modes: ["blep"] },
		{ kind: "fader", path: "/osc/1/wave", label: "Wave", col: 1, modes: ["wt"], mod: 4 },
		{ kind: "fader", path: "/osc/1/pw", label: "Shape", bipolar: true, col: 2, modes: ["blep"], mod: 2 },
		{ kind: "select", path: "/osc/1/waveset", label: "Set", options: WAVESETS, stepFloor: true, col: 2, modes: ["wt"] },
	],
};
// Exciter: one module per string, the burst it gets on a note (Excite), how
// fast its highs die away (Damping), how long it rings at all (Decay) and
// where it's plucked (Position). String 1 keeps the old Excite/Damping paths.
export const EXC_PATHS = {
	1: { excite: "/osc/1/wave", damping: "/osc/2/wave", decay: "/osc/1/exc/decay", position: "/osc/1/exc/position" },
	2: { excite: "/osc/2/exc/excite", damping: "/osc/2/exc/damping", decay: "/osc/2/exc/decay", position: "/osc/2/exc/position" },
};
/** one string's column on the Exciter OSC page: display, then 2×2 faders */
function excString(n) {
	return {
		id: `exc${n}`, title: `String ${n}`, span: 2, scope: n, core: true,
		header: n === 2 ? [{ kind: "toggle", path: "/osc/2/sync", label: "Sync", tip: "String 2 restarts with every cycle of String 1" }] : undefined,
		controls: [
			{ kind: "fader", path: EXC_PATHS[n].excite, label: "Excite", col: 1, mod: n === 1 ? 4 : 5 },
			{ kind: "fader", path: EXC_PATHS[n].damping, label: "Damping", col: 2 },
			{ kind: "fader", path: EXC_PATHS[n].decay, label: "Decay", col: 1, row: 2 },
			{ kind: "fader", path: EXC_PATHS[n].position, label: "Position", col: 2, row: 2 },
		],
	};
}
// FM: each oscillator a modulator -> carrier pair, so FM names them Pair 1
// and 2 (as Exciter says String). Display, then the pair's
// pitch (Ratio, Fine), its depth (Amount, Feedback: the matrix's Wave n and
// PW n columns) and the two operators' waves. Ratio and the waves are
// stepped faders (FmOscillator.RATIOS, FmWaves.NAMES; value text from the
// synth): eight options don't fit a half-height cell as a list.
function fmOsc(n) {
	const p = (k) => `/osc/${n}/fm/${k}`;
	return {
		id: `fm${n}`, title: `Pair ${n}`, span: 3, scope: n, core: true,
		header: n === 2 ? [{ kind: "toggle", path: "/osc/2/sync", label: "Sync", tip: "Pair 2 restarts with every cycle of Pair 1" }] : undefined,
		controls: [
			{ kind: "fader", path: p("ratio"), label: "Ratio", steps: 20, rest: 2, col: 1 },
			{ kind: "fader", path: p("amount"), label: "Amount", col: 2, mod: n === 1 ? 4 : 5 },
			{ kind: "fader", path: p("modwave"), label: "Mod Wave", steps: 8, col: 3 },
			{ kind: "fader", path: p("fine"), label: "Fine", bipolar: true, serverLabel: true, col: 1, row: 2 },
			{ kind: "fader", path: p("feedback"), label: "Feedback", col: 2, row: 2, mod: n === 1 ? 2 : 3 },
			{ kind: "fader", path: p("carwave"), label: "Car Wave", steps: 8, col: 3, row: 2 },
		],
	};
}
const OSC2_STD = {
	id: "osc2", title: "OSC 2", span: 2, scope: 2, core: true,
	// Sync acts on OSC 2: it restarts with OSC 1's cycle
	header: [{ kind: "toggle", path: "/osc/2/sync", label: "Sync", tip: "OSC 2 restarts with every cycle of OSC 1" }],
	controls: [
		// only the VA oscillator reads OSC 2 keytracking (BlepOscillator)
		{
			kind: "select", path: "/osc/2/wave", label: "Wave", options: WAVES, stepFloor: true, col: 1, modes: ["blep"],
			foot: [{ path: "/osc/2/keytrack", label: "Key", tip: "Keytracking (off: OSC 2 keeps one pitch on every key)" }],
		},
		{ kind: "fader", path: "/osc/2/wave", label: "Wave", col: 1, modes: ["wt"], mod: 5 },
		{ kind: "fader", path: "/osc/2/pw", label: "Shape", bipolar: true, col: 2, modes: ["blep"], mod: 3 },
		{ kind: "select", path: "/osc/2/waveset", label: "Set", options: WAVESETS, stepFloor: true, col: 2, modes: ["wt"] },
	],
};
// the wave as a strip of glyphs over the level fader and its divider (where
// the OSC modules show their scope): ÷3 and ÷5 are subharmonics, an octave and a fifth, two octaves and a
// major third down
const SUB = {
	id: "sub", title: "Sub", span: 2,
	controls: [
		{ kind: "fader", path: "/osc/sub/volume", label: "Level", col: 1 },
		{ kind: "select", path: "/osc/sub/divide", label: "Divide", options: ["−1 Oct", "÷3", "−2 Oct", "÷5"], col: 2 },
		{ kind: "select", path: "/osc/sub/wave", label: "Wave", options: ["Tri", "Saw", "Square"], strip: true, hideLabel: true },
	],
};
// everything that goes into the filters: the oscillators' balance, ring
// modulation, noise and the input gain (2×2), plus OSC 2 sync
const OSC_MIX = {
	id: "oscmix", title: "Mix", span: 2,
	controls: [
		{ kind: "fader", path: "/osc/mix", label: "OSC 1·2", labels: { exc: "String 1·2", fm: "Pair 1·2" }, mix: true, col: 1, mod: 13 },
		{ kind: "fader", path: "/osc/2/am", label: "Ringmod", col: 2, mod: 9 },
		{ kind: "fader", path: "/osc/noiselevel", label: "Noise", col: 1, row: 2, mod: 8 },
		{ kind: "fader", path: "/osc/gain", label: "Gain", col: 2, row: 2 },
	],
};

/** Every engine's OSC page on the Pi: one 11-column, two-row grid with the
 * same slots, so switching engines keeps everything shared in place: engine
 * over mono/glide on the left, the two oscillators (strings) in the middle,
 * OSC 2 tune and an engine extra (Sub, Partials) next to them, the source
 * mix on the right. A slot is wider than some modules: those spread their
 * controls over it (`inner`), the faders keep their width. */
const OSC_SLOTS = {
	engine: ["1", "1"],
	glide: ["2", "1"],
	osc1: ["1 / span 2", "2 / span 3"],
	osc2: ["1 / span 2", "5 / span 3"],
	tune: ["1", "8 / span 2"],
	// engines without an extra (Table, Exciter): the tune faders take its
	// row too, longer for finer Fine steps, instead of leaving a hole
	tuneTall: ["1 / span 2", "8 / span 2"],
	extra: ["2", "8 / span 2"],
	mix: ["1 / span 2", "10 / span 2"],
};
/** an OSC page: modules in desktop order, each [slot, module] */
function oscPage(id, modes, mods) {
	return {
		id, tab: "OSC", tint: "catosc", cols: 11, modes,
		piRows: "repeat(2, minmax(0, 1fr))",
		modules: mods.map(([slot, mod]) => {
			const [piRow, piCol] = OSC_SLOTS[slot];
			const slotCols = Number(piCol.split("span ")[1] || 1);
			// fewer control columns than the slot: own grid on the Pi
			const inner = slotCols > mod.span ? mod.span : undefined;
			return { ...mod, piRow, piCol, inner };
		}),
	};
}

export const PAGES = [
	// VA: the only engine with the sub oscillator
	oscPage("osc", ["blep"], [
		["engine", ENGINE], ["glide", GLIDE], ["osc1", OSC1_STD], ["osc2", OSC2_STD],
		["tune", OSC2_TUNE], ["extra", SUB], ["mix", OSC_MIX],
	]),
	// Table: no extra
	oscPage("oscx", ["wt"], [
		["engine", ENGINE], ["glide", GLIDE], ["osc1", OSC1_STD], ["osc2", OSC2_STD],
		["tuneTall", OSC2_TUNE], ["mix", OSC_MIX],
	]),
	// Exciter: each string a column of its own (display, Excite, Damping
	// over Decay, Position)
	oscPage("oscexc", ["exc"], [
		["engine", ENGINE], ["glide", GLIDE], ["osc1", excString(1)], ["osc2", excString(2)],
		["tuneTall", OSC2_TUNE], ["mix", OSC_MIX],
	]),
	// Additive: every spectrum control of both oscillators at once, and the
	// partials' decay and shimmer as the extra
	oscPage("add", ["add"], [
		["engine", ENGINE], ["glide", GLIDE], ["osc1", addOsc(1)], ["osc2", addOsc(2)],
		["tune", OSC2_TUNE],
		["extra", {
			id: "partials", title: "Partials", span: 2,
			controls: [
				{ kind: "fader", path: "/osc/add/decay", label: "Decay", col: 1 },
				{ kind: "fader", path: "/osc/add/shimmer", label: "Shimmer", col: 2 },
			],
		}],
		["mix", OSC_MIX],
	]),
	// FM: two modulator -> carrier pairs, the depth's (index's) Decay and Key
	// scaling as the extra
	oscPage("oscfm", ["fm"], [
		["engine", ENGINE], ["glide", GLIDE], ["osc1", fmOsc(1)], ["osc2", fmOsc(2)],
		["tune", OSC2_TUNE],
		["extra", {
			id: "fmindex", title: "FM Depth", span: 2,
			controls: [
				{ kind: "fader", path: "/osc/fm/decay", label: "Decay", col: 1 },
				{ kind: "fader", path: "/osc/fm/key", label: "Key Scale", bipolar: true, serverLabel: true, col: 2 },
			],
		}],
		["mix", OSC_MIX],
	]),
	{
		id: "flt", tab: "FLT", tint: "cat1", cols: 10,
		modules: [
			{
				id: "filter", title: "Filter", span: 5, core: true, instances: [1, 2], switch: "flt", off: "/filter/{n}/enable",
				view: { id: "filter", kind: "pad", title: "Pad / Faders" },
				header: [
					{ kind: "switch", onPath: "/filter/{n}/enable", left: true },
					{ kind: "view" },
				],
				controls: [
					{
						kind: "select", path: "/filter/{n}/type", label: "Type", options: FILTER_TYPES, col: 1,
						foot: [{ path: "/filter/{n}/enable", label: "On" }],
					},
					{
						kind: "pad", col: "2 / span 4", type: "/filter/{n}/type",
						x: "/filter/{n}/freq", y: "/filter/{n}/res", xlabel: "Cutoff", ylabel: "Reso", xmod: { 1: 6, 2: 7 }, ymod: { 1: 17, 2: 18 },
						faders: [{ path: "/filter/{n}/overload", label: "Drive" }, { path: "/filter/{n}/kbdtracking", label: "Keytrack" }],
					},
					{ kind: "fader", path: "/filter/{n}/freq", label: "Cutoff", col: 2, mod: { 1: 6, 2: 7 } },
					{ kind: "fader", path: "/filter/{n}/res", label: "Reso", col: 3, mod: { 1: 17, 2: 18 } },
					{ kind: "fader", path: "/filter/{n}/overload", label: "Drive", col: 4 },
					{ kind: "fader", path: "/filter/{n}/kbdtracking", label: "Keytrack", col: 5 },
				],
			},
			{
				id: "fltenv", title: "Filter {n} Env", span: 5, instances: [1, 2], switch: "flt", off: "/filter/{n}/enable",
				controls: [
					{ kind: "fader", path: "/filter/{n}/env/amount", label: "Amount", bipolar: true, col: 1 },
					envelope("/filter/{n}/env", 2, "/filter/{n}/velocity"),
				],
			},
		],
	},
	{
		// the voice's output stage, after the filters: how they combine,
		// their stereo spread (per voice, so only with two filter paths),
		// then the amp
		id: "amp", tab: "AMP", tint: "cat4", cols: 8,
		modules: [
			{
				id: "filters", title: "Filters", span: 4,
				controls: [
					// the three options over a drawing of the signal flow (routing.js)
					{ kind: "routing", path: "/filter/parallel", label: "Routing", options: ["Serial", "Parallel", "Per OSC"], col: "1 / span 2" },
					{ kind: "fader", path: "/filter/parallelmix", label: "Filter 1·2", mix: true, ghost: "split", col: 3 },
					{ kind: "fader", path: "/fx/spread", label: "Spread", ghost: "split", col: 4 },
				],
			},
			{
				id: "ampenv", title: "Amp Env", span: 4, core: true,
				// Decay and Release share the Time column
				controls: [envelope("/amp/env", 1, "/amp/velocity", [19, 20, undefined, 20])],
			},
		],
	},
	{
		// two rows, two stacks: Color over Chorus, Delay over Reverb; the
		// reverb's Type makes it one column wider than the delay above it,
		// whose columns line up with the reverb's (Type over Type, Amount
		// over Amount)
		id: "fx", tab: "FX", tint: "catfx", cols: 10,
		piRows: "repeat(2, minmax(0, 1fr))",
		modules: [
			{
				// two faders in the middle of the Chorus's four columns, at
				// their width: an own four-column grid, the outer two empty
				id: "color", title: "Color", span: 2, piRow: 1, piCol: "1 / span 4", inner: 4,
				controls: [
					{ kind: "fader", path: "/fx/overdrive", label: "Drive", col: 2 },
					{ kind: "fader", path: "/amp/bassboost", label: "Bass", col: 3 },
				],
			},
			{
				// its type first, like the delay's
				id: "chorus", title: "Chorus", span: 4, piRow: 2, piCol: "1 / span 4",
				controls: [
					{ kind: "select", path: "/fx/chorus/ensemble", label: "Type", options: ["Sweep", "Ensemble"], col: 1 },
					{ kind: "fader", path: "/fx/chorus/drywet", label: "Amount", col: 2 },
					{ kind: "fader", path: "/fx/chorus/rate", label: "Rate", bipolar: true, serverLabel: true, col: 3 },
					{ kind: "fader", path: "/fx/chorus/depth", label: "Depth", bipolar: true, serverLabel: true, col: 4 },
				],
			},
			{
				// its type and Sync in a column of their own, like the LFO's Shape
				id: "delay", title: "Delay", span: 5, piRow: 1, piCol: "5 / span 5",
				controls: [
					{
						kind: "select", path: "/fx/delay/type", label: "Type", options: ["Tape", "Digital"], col: 1,
						foot: [{ path: "/fx/delay/sync", label: "Sync", tip: "Time and Time R in note values of the MIDI clock" }],
					},
					{ kind: "fader", path: "/fx/delay/wet", label: "Amount", col: 2 },
					{ kind: "fader", path: "/fx/delay/rate", label: "Time", col: 3, mod: 10 },
					{ kind: "fader", path: "/fx/delay/rateright", label: "Time R", ghost: "digital", col: 4 },
					{ kind: "fader", path: "/fx/delay/feedback", label: "Feedback", col: 5 },
				],
			},
			{
				// its type first, like the chorus's and the delay's
				id: "reverb", title: "Reverb", span: 6, piRow: 2, piCol: "5 / span 6",
				controls: [
					{ kind: "select", path: "/fx/reverb/type", label: "Type", options: ["Room", "Plate"], col: 1 },
					{ kind: "fader", path: "/fx/reverb/oneknob", label: "Amount", col: 2 },
					{ kind: "fader", path: "/fx/reverb/size", label: "Size", col: 3 },
					{ kind: "fader", path: "/fx/reverb/damp", label: "Damp", col: 4 },
					{ kind: "fader", path: "/fx/reverb/width", label: "Width", col: 5 },
					{ kind: "fader", path: "/fx/reverb/predelay", label: "Pre-delay", col: 6 },
				],
			},
		],
	},
	{
		id: "mod", tab: "MOD", tint: "cat2", cols: 12,
		modules: [
			{
				id: "lfo", title: "LFO", span: 3, core: true, instances: [1, 2], switch: "lfo",
				header: [
					{ kind: "switch", mod: "LFO {n}", left: true },
				],
				controls: [
					{
						kind: "select", path: "/mod/{n}/type", label: "Shape", options: ["Sine", "Tri", "Down", "Up", "Square", "S&H"], col: 1,
						foot: [
							{ path: "/mod/{n}/sync", label: "Sync", tip: "Rate in note values of the MIDI clock" },
							{ path: "/mod/{n}/reset", label: "Retrig", tip: "Restart the LFO on each note" },
						],
					},
					{ kind: "fader", path: "/mod/{n}/rate", label: "Rate", col: 2, mod: { 1: 12, 2: 16 } },
					{ kind: "fader", path: "/mod/{n}/amount", label: "Depth", col: 3, mod: { 1: 11, 2: 15 } },
				],
			},
			{
				id: "modenv", title: "Env", span: 4, instances: [1, 2], switch: "env",
				header: [{ kind: "switch", mod: "Env {n}", left: true }],
				controls: [envelope("/mod/env{/n}", 1, "/mod/env{/n}/velsens")],
			},
			{
				// a looping line of step values (TuringMachine.java)
				id: "turing", title: "Turing", span: 5, modSource: "Turing",
				header: [{ kind: "steps", left: true }],
				controls: [
					{
						kind: "stack", label: "Clock", col: 1,
						items: [
							{ path: "/turing/sync", label: "Sync", lamp: true, idleOn: "/turing/key", idleWhenOn: true, tip: "Rate in note values of the MIDI clock, step 1 on the bar" },
							{ path: "/turing/key", label: "Key", lamp: true, tip: "A step per note instead of the clock: each note holds its step" },
						],
					},
					{ kind: "fader", path: "/turing/rate", label: "Rate", serverLabel: true, idleOn: "/turing/key", idleWhenOn: true, col: 2 },
					{ kind: "fader", path: "/turing/length", label: "Length", serverLabel: true, col: 3 },
					{ kind: "fader", path: "/turing/chance", label: "Chance", col: 4 },
					{ kind: "fader", path: "/turing/jitter", label: "Jitter", idleOn: "/turing/chance", col: 5 },
				],
			},
		],
	},
	// MTX: built from MATRIX below (one module per target group)
	{ id: "mtx", tab: "MTX", tint: "catv", cols: 21, matrix: true, modules: [] },
];

/** Modulation matrix: sources (rows of matrix.js PATHS) and target groups,
 * [target index into matrix.js TARGETS / PATHS columns, label], optional
 * group titles per oscillator mode. A column's label is its target control's
 * label (with the instance where there are two), so the matrix, the marks
 * and the routing sheet use the names the pages show. In additive mode the
 * Shape columns are named after their targets (ADD_MTX_COLUMNS). */
export const MATRIX = {
	sources: ["LFO 1", "LFO 2", "Env 1", "Env 2", "Wheel", "Pressure", "Velocity", "Key", "Turing"],
	groups: [
		["Pitch", [[0, "All"], [1, "OSC 2"]]],
		// per oscillator: Wave n, PW n (additive: the two targets picked in OSC n, same order)
		["Shape", [[4, "Wave 1"], [2, "PW 1"], [5, "Wave 2"], [3, "PW 2"]], { add: "Spectrum", exc: "Strings", fm: "FM" }],
		["Filter", [[6, "Cutoff 1"], [7, "Cutoff 2"], [17, "Reso 1"], [18, "Reso 2"]]],
		["Level", [[8, "Noise"], [9, "Ringmod"], [13, "OSC 1·2"], [14, "Volume"]]],
		["Mod", [[10, "Delay Time"], [11, "LFO 1 Depth"], [12, "LFO 1 Rate"], [15, "LFO 2 Depth"], [16, "LFO 2 Rate"]]],
		["Amp Env", [[19, "Attack"], [20, "Time"]]],
	],
	// the Pi shows the matrix in two halves (too narrow for 21 columns):
	// [switch label, number of groups], left to right; the desktop shows all
	halves: [["Tone", 3], ["Level · Time", 3]],
};
