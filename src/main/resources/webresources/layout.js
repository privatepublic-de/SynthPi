// The synth's controls, grouped into modules, in the order every UI shows
// them. One source of truth for names, grouping and mode rules: the Pi's
// fader UI (fader-layout.js) builds its pages from this, and other UIs are
// meant to as well, so a control is renamed, moved or hidden in one place.
//
// Page      { id, tab, tint, cols, modules }      tab = short page name
// Module    { id, title, span, header, controls, ... }
//   title     "OSC 1"; null = no title (the controls name it)
//   titles    per oscillator mode, e.g. { exc: "OSC 1, 2" }
//   instances [1, 2]: one module per filter; "{n}" in paths and titles is
//             the instance. A UI may show them side by side or switch
//             between them (`switch` names that group).
//   ghost     "va" | "parallel" | "digital": shown but inactive unless the
//             engine is VA / filters run in parallel / the delay is digital
//   scope     oscillator number: waveform display for that oscillator
//   view      { id, title, kind: "graph" | "pad" }: the module can show its
//             envelope / XY pad instead of the plain faders (remembered per id)
// Control   { kind, path, label, col, ... }
//   kind      fader | select | toggle | stack (toggles in one column)
//             | envelope (ADSR: graph + four faders) | pad (XY + knobs)
//   modes     oscillator modes that show it ("blep", "wt", "add", "exc");
//             missing = all
//   labels    per mode, e.g. { add: "Timbre", exc: "Excite" }
//   col       fader-UI column inside the module (1-based), or "2 / span 3"
//   bipolar   centred value; mix: a two-way balance; serverLabel: show the
//             synth's own value text (units like "st", "¢", "Hz")
// Header items: { kind: toggle | pick | segselect | view | switch, ... }
//   modes as for controls; left: true = next to the title (otherwise
//   pushed to the right edge);
//   switch = the instance switch (Filter 1 / 2), view = the view toggle

export const OSC_MODES = ["blep", "wt", "add", "exc"];

const WAVES = ["Sine", "Tri", "Saw", "Pulse"];
const WAVESETS = ["Analog", "Overtones", "Strings", "Keys", "Voices"];
const FILTER_TYPES = ["LP24", "LP12", "BP", "HP", "Notch", "Allpass"];
const ADSR = ["Attack", "Decay", "Sustain", "Release"];

/** ADSR envelope control: paths base/1..4 */
function envelope(base, col) {
	return { kind: "envelope", paths: [1, 2, 3, 4].map((i) => `${base}/${i}`), labels: ADSR, col };
}

export const PAGES = [
	{
		id: "osc", tab: "OSC", tint: "cat3", cols: 10,
		modules: [
			{
				id: "engine", title: "Engine", span: 1,
				controls: [
					{ kind: "select", path: "/osc/mode", label: "Mode", options: ["VA", "Table", "Additive", "Exciter"], col: 1 },
				],
			},
			{
				// Exciter: Excite (/osc/1/wave) and Damping (/osc/2/wave) act on
				// both strings, so both sit here, titled "OSC 1, 2".
				id: "osc1", title: "OSC 1", span: 2, scope: 1,
				titles: { exc: "OSC 1, 2" }, titleTips: { exc: "Exciter: both settings act on both strings" },
				controls: [
					{ kind: "select", path: "/osc/1/wave", label: "Wave", options: WAVES, stepFloor: true, col: 1, modes: ["blep"] },
					{ kind: "fader", path: "/osc/1/wave", label: "Wave", labels: { add: "Timbre", exc: "Excite" }, col: 1, modes: ["wt", "add", "exc"] },
					{ kind: "fader", path: "/osc/1/pw", label: "Width", col: 2, modes: ["blep"] },
					{ kind: "fader", path: "/osc/2/wave", label: "Damping", col: 2, modes: ["exc"] },
					{ kind: "select", path: "/osc/1/waveset", label: "Set", options: WAVESETS, stepFloor: true, col: 2, modes: ["wt"] },
				],
			},
			{
				id: "osc2", title: "OSC 2", span: 2, scope: 2,
				header: [
					{ kind: "toggle", path: "/osc/2/sync", label: "Sync" },
					// only the VA oscillator reads OSC 2 keytracking (BlepOscillator)
					{ kind: "toggle", path: "/osc/2/keytrack", label: "Key", tip: "Keytracking", modes: ["blep"] },
				],
				controls: [
					{ kind: "select", path: "/osc/2/wave", label: "Wave", options: WAVES, stepFloor: true, col: 1, modes: ["blep"] },
					{ kind: "fader", path: "/osc/2/wave", label: "Wave", labels: { add: "Timbre" }, col: 1, modes: ["wt", "add"] },
					{ kind: "fader", path: "/osc/2/pw", label: "Width", col: 2, modes: ["blep"] },
					{ kind: "select", path: "/osc/2/waveset", label: "Set", options: WAVESETS, stepFloor: true, col: 2, modes: ["wt"] },
				],
			},
			{
				id: "osc2tune", title: "OSC 2 tune", span: 2,
				controls: [
					{ kind: "fader", path: "/osc/2/tuning", label: "Semi", bipolar: true, serverLabel: true, col: 1 },
					{ kind: "fader", path: "/osc/2/tuning/fine", label: "Fine", bipolar: true, serverLabel: true, col: 2 },
				],
			},
			{
				id: "sub", title: "Sub", span: 2, ghost: "va",
				controls: [
					{ kind: "fader", path: "/osc/sub/volume", label: "Level", col: 1 },
					{
						kind: "stack", label: "Shape", col: 2,
						items: [{ path: "/osc/sub/low", label: "−2 oct" }, { path: "/osc/sub/square", label: "Square" }],
					},
				],
			},
			{
				// Glide and Mono act on the whole voice; the fader names it
				id: "glide", title: null, span: 1,
				header: [{ kind: "toggle", path: "/osc/mono", label: "Mono" }],
				controls: [{ kind: "fader", path: "/osc/gliderate", label: "Glide", col: 1 }],
			},
		],
	},
	{
		id: "flt", tab: "FLT", tint: "cat1", cols: 10,
		modules: [
			{
				id: "filter", title: "Filter", span: 5, instances: [1, 2], switch: "flt",
				view: { id: "filter", kind: "pad", title: "Pad / faders" },
				header: [
					{ kind: "switch", onPath: "/filter/{n}/enable", left: true },
					{ kind: "toggle", path: "/filter/{n}/enable", label: "On", left: true },
					{ kind: "view" },
					{ kind: "pick", path: "/filter/parallel", options: ["Serial", "Parallel", "Per OSC"], tip: "Routing" },
				],
				controls: [
					{ kind: "select", path: "/filter/{n}/type", label: "Type", options: FILTER_TYPES, col: 1 },
					{
						kind: "pad", col: "2 / span 3", knobCol: 5,
						x: "/filter/{n}/res", y: "/filter/{n}/freq", xlabel: "Reso", ylabel: "Cutoff",
						knobs: [{ path: "/filter/{n}/overload", label: "Drive" }, { path: "/filter/{n}/kbdtracking", label: "Keytrack" }],
					},
					{ kind: "fader", path: "/filter/{n}/freq", label: "Cutoff", col: 2 },
					{ kind: "fader", path: "/filter/{n}/res", label: "Reso", col: 3 },
					{ kind: "fader", path: "/filter/{n}/overload", label: "Drive", col: 4 },
					{ kind: "fader", path: "/filter/{n}/kbdtracking", label: "Keytrack", col: 5 },
				],
			},
			{
				id: "fltenv", title: "Filter {n} env", span: 5, instances: [1, 2], switch: "flt",
				view: { id: "flt", kind: "graph", title: "Graph / faders" },
				header: [
					{ kind: "view" },
					{ kind: "toggle", path: "/filter/{n}/env/loop", label: "Loop" },
					{ kind: "toggle", path: "/filter/{n}/velocity", label: "Velocity" },
				],
				controls: [
					{ kind: "fader", path: "/filter/{n}/env/amount", label: "Amount", bipolar: true, col: 1 },
					envelope("/filter/{n}/env", 2),
				],
			},
		],
	},
	{
		id: "amp", tab: "AMP", tint: "cat4", cols: 9,
		modules: [
			{
				id: "mix", title: "Mix", span: 5,
				controls: [
					{ kind: "fader", path: "/osc/mix", label: "OSC 1·2", mix: true, col: 1 },
					{ kind: "fader", path: "/filter/parallelmix", label: "Filter 1·2", mix: true, ghost: "parallel", col: 2 },
					{ kind: "fader", path: "/osc/noiselevel", label: "Noise", col: 3 },
					{ kind: "fader", path: "/osc/2/am", label: "Ringmod", col: 4 },
					{ kind: "fader", path: "/osc/gain", label: "Gain", col: 5 },
				],
			},
			{
				id: "ampenv", title: "Envelope", span: 4,
				view: { id: "amp", kind: "graph", title: "Graph / faders" },
				header: [
					{ kind: "view" },
					{ kind: "toggle", path: "/amp/env/loop", label: "Loop" },
					{ kind: "toggle", path: "/amp/velocity", label: "Velocity" },
				],
				controls: [envelope("/amp/env", 1)],
			},
		],
	},
	{
		id: "fx", tab: "FX", tint: "catfx", cols: 9,
		modules: [
			{
				id: "color", title: "Color", span: 3,
				controls: [
					{ kind: "fader", path: "/fx/overdrive", label: "Drive", col: 1 },
					{ kind: "fader", path: "/amp/bassboost", label: "Bass", col: 2 },
					{ kind: "fader", path: "/fx/spread", label: "Spread", col: 3 },
				],
			},
			{
				id: "space", title: "Space", span: 2,
				controls: [
					{ kind: "fader", path: "/fx/chorus/drywet", label: "Chorus", col: 1 },
					{ kind: "fader", path: "/fx/reverb/oneknob", label: "Reverb", col: 2 },
				],
			},
			{
				id: "delay", title: "Delay", span: 4,
				header: [{ kind: "segselect", path: "/fx/delay/type", options: ["Tape", "Digital"] }],
				controls: [
					{ kind: "fader", path: "/fx/delay/wet", label: "Amount", col: 1 },
					{ kind: "fader", path: "/fx/delay/rate", label: "Time", col: 2 },
					{ kind: "fader", path: "/fx/delay/rateright", label: "Time R", ghost: "digital", col: 3 },
					{ kind: "fader", path: "/fx/delay/feedback", label: "Feedback", col: 4 },
				],
			},
		],
	},
	{
		id: "mod", tab: "MOD", tint: "cat2", cols: 11,
		modules: [
			{
				id: "lfo", title: "LFO", span: 3,
				header: [{ kind: "toggle", path: "/mod/1/reset", label: "Key trig", tip: "Restart the LFO on each note" }],
				controls: [
					{ kind: "select", path: "/mod/1/type", label: "Shape", options: ["Sine", "Tri", "Down", "Up", "Square", "S&H"], col: 1 },
					{ kind: "fader", path: "/mod/1/rate", label: "Rate", col: 2 },
					{ kind: "fader", path: "/mod/1/amount", label: "Amount", col: 3 },
				],
			},
			{
				id: "modenv1", title: "Env 1", span: 4,
				view: { id: "mod1", kind: "graph", title: "Graph / faders" },
				header: [
					{ kind: "view" },
					{ kind: "toggle", path: "/mod/env/loop", label: "Loop" },
					{ kind: "toggle", path: "/mod/env/velsens", label: "Velocity" },
				],
				controls: [envelope("/mod/env", 1)],
			},
			{
				id: "modenv2", title: "Env 2", span: 4,
				view: { id: "mod2", kind: "graph", title: "Graph / faders" },
				header: [
					{ kind: "view" },
					{ kind: "toggle", path: "/mod/env/2/loop", label: "Loop" },
					{ kind: "toggle", path: "/mod/env/2/velsens", label: "Velocity" },
				],
				controls: [envelope("/mod/env/2", 1)],
			},
		],
	},
	// MTX: built from MATRIX below (one module per target group)
	{ id: "mtx", tab: "MTX", tint: "catv", cols: 15, matrix: true, modules: [] },
];

/** Modulation matrix: sources (rows of matrix.js PATHS) and target groups,
 * [target index into matrix.js TARGETS / PATHS columns, label]. */
export const MATRIX = {
	sources: ["LFO", "Env 1", "Env 2", "Wheel", "Pressure", "Velocity", "Key"],
	groups: [
		["Pitch", [[0, "All"], [1, "OSC 2"]]],
		["Shape", [[2, "PW 1"], [3, "PW 2"], [4, "Wave 1"], [5, "Wave 2"]]],
		["Filter", [[6, "Filter 1"], [7, "Filter 2"]]],
		["Level", [[8, "Noise"], [9, "Ring"], [13, "OSC mix"], [14, "Volume"]]],
		["Mod", [[10, "Delay"], [11, "LFO amt"], [12, "LFO rate"]]],
	],
};
