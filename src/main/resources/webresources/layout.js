// The synth's controls, grouped into modules, in the order every UI shows
// them. One source of truth for names, grouping and mode rules: both the
// Pi's fader UI and the desktop are built from this (layout-render.js), so a
// control is renamed, moved or hidden in one place.
//
// Page      { id, tab, tint, cols, rows, modules }  tab = short page name;
//           rows: more rows of shorter faders, modules say their `row`;
//           piRows / piRow / piCol: the page's own grid (CSS
//           grid-template-rows / grid-row / grid-column) when it differs
//           from that order
// Module    { id, title, span, header, controls, ... }
//   title     "OSC 1"; null = no title (the controls name it)
//   header    items (below); false = no header strip, the first control
//             (a stack) sits in its place
//   engine    key of OSC_ENGINES: the module belongs to that engine, takes
//             its colour and shows while its oscillator has that engine
//   parts     an oscillator's block (osc: 1, 2): one frame and header (its
//             name, its engine as a drop-down) around modules of its own:
//             a module per engine, and beside it (side: true) what only the
//             selected oscillator shows: its Tune, its engine's extra
//             (Sub, Wave Set, Partials, Fade, FM Depth; fader.js wireOscBlocks)
//   shared    the module's parameters act on both oscillators: its title
//             says "1+2" while both have its engine
//   instances [1, 2]: one module per filter; "{n}" in paths and titles is
//             the instance, "{/n}" is "/n" but nothing for the first (Env 1
//             is /mod/env, Env 2 /mod/env/2). A UI may show them side by
//             side or switch between them (`switch` names that group: the
//             tabs switch the modules of that group only).
//   ghost     "split" | "digital" | "flanger": shown but inactive unless
//             filter routing is Parallel or Per OSC (serial
//             routing is mono: no filter mix, no spread) / the delay is digital
//             / the Chorus Type is Flanger;
//             an inactive fader says why in its track (layout-render GHOST_WHY)
//   scope     oscillator number: waveform display for that oscillator
//   picture   "set" | "ring", with scope: the module is that picture alone,
//             under its title (fader-scope.js), and has no controls
//   samplePick with scope: the display is the Granular sample's button, its
//             name in a chip in the top right corner (samples.js)
//   core      the page's main module(s), set apart so they read first: the
//             two oscillators / strings, the filter, the amp envelope, the LFO
//             (one per page at most, or one pair; FX and MTX have none)
//   inner     Pi: the module's slot is wider than its control columns; its
//             own grid of this many columns instead of the page's (oscBlock)
//   view      { id, title, kind: "pad" }: the module can show its XY pad
//             instead of the plain faders (remembered per id)
//   off       on/off path ("{n}" = instance): the module's controls are
//             drawn without their colour while it is 0 (a filter that is off)
// Control   { kind, path, label, col, ... }
//   kind      fader | select | toggle | stack (toggles in one column)
//             | envelope (ADSR: graph, with its four faders below on the
//             Pi; chips: [{ path, label, idleOn, tip }] its switches (Velocity,
//             Loop, Sync), drawn as chips in the graph's top right
//             corner, where no point of the curve can be)
//             | pad (XY with the filter's response curve; x, y, type,
//             faders[].path: paths; faders: a row of short ones below it;
//             spectrum: oscillator number = the additive spectrum behind
//             the point instead of a filter curve, x Formant, y Focus)
//   idleOn    path: the fader is drawn dimmed while that parameter is 0
//             (Formant does nothing at Focus 0); it still works;
//             idleWhenOn: dimmed while it is on instead (the Turing Rate
//             with Key)
//   row       2: a second row of controls under the first
//   under     fader: a short one under the column's switches (a stack),
//             level with the envelope faders beside it (the Turing Lag)
//   col       fader-UI column inside the module (1-based), or "2 / span 3"
//   foot      select only: [{ path, label, tip, idleOn }] switches
//             (on/off, like Mono) under its options: the module's switches,
//             kept out of the header (LFO Sync and Retrig under Shape, the
//             OSC 2 Key Follow under Wave)
//   lead      select only: as foot, but at the top of the column, over the
//             label: a switch for the whole module (the filter's On;
//             bare: no name over it)
//   stack     items: [{ path, label, tip, idleOn }]: switches in a
//             column (Mono, the Turing clock's Sync and Key)
//   routing   options (path, like a select) in a row over the drawing of
//             the filters' signal flow (routing.js), two columns wide
//   bipolar   centred value; mix: a two-way balance; serverLabel: show the
//             synth's own value text (units like "st", "¢", "Hz")
//   steps     fader: a stepped fader over that many values (step i sends
//             i / (steps - 1), as the engine rounds it): tick marks, equal
//             finger travel per step, the wheel and arrow keys one step;
//             rest: the step a double-tap returns to (default 0). Value
//             text from the synth (wave and ratio names)
//   glyphs    select: the options as wave symbols (controls.js GLYPHS), their
//             names as tooltips; a strip always has them. Stepped fader:
//             the cap draws the value's shape (fader.js CAP_GLYPHS, keyed
//             by the synth's value name: Granular's Window)
//   hideLabel select: no label line over the options (the Sub's Wave: the
//             module title says it); still its accessible name
//   mod       fader: the matrix column (matrix.js TARGETS index) that
//             modulates it, or one per instance ({ 1: 6, 2: 7 }); its label
//             then shows as a pill, a button to its routings
//             (modsources.js). Additive's spectrum
//             faders get theirs from their picks (addmods.js)
// Header items: { kind: toggle | pick | segselect | view | switch | steps | lfoview | modbtn, ... }
//   steps: the Turing machine's line, one bar per step
//   lfoview: path "/mod/{n}/...": LFO n's value now, a bar (lfoview.js)
//   toggle: a lamp chip in the header, the last resort for a module's
//   switch;
//   idleOn path = drawn dimmed while that parameter is 0; tip = hover text
//   pick: options, tip; modbtn: { osc } the additive "Mod" button
//   left: true = next to the title (otherwise pushed to the right edge);
//   switch = the instance switch, drawn as tabs "<title> 1" / "<title> 2"
//   in place of the title: onPath = each tab's name dims while that instance is
//   off (filters); mod = its matrix source name ("LFO {n}"), each tab
//   gets its count badge instead (modsources.js), view = the view toggle
// modSource: a module that is a matrix source (Turing): its title gets
//   its count badge and a tap on it opens its routings (modsheet.js)

/** The oscillator engines in the order of the synth's /osc/mode and
 * /osc/2/mode steps (P.OscillatorMode): the key modules name in `engine`,
 * and the name the synth shows. Add an engine here, its two modules to the
 * OSC page and its colour to fader.css (--eng-<key>). */
export const OSC_ENGINES = [
	{ key: "blep", name: "VA" },
	{ key: "wt", name: "Table" },
	{ key: "add", name: "Additive" },
	{ key: "exc", name: "Exciter" },
	{ key: "fm", name: "FM" },
	{ key: "gran", name: "Granular" },
	{ key: "west", name: "West" },
];
const OSC_MODES = OSC_ENGINES.map((e) => e.key);
/** each oscillator's engine parameter (OSC 1's path is older than OSC 2's) */
export const ENGINE_PATHS = { 1: "/osc/mode", 2: "/osc/2/mode" };
/** an engine parameter's value as its engine key */
export const modeKeyOf = (v) => OSC_MODES[Math.round(v * (OSC_MODES.length - 1))] ?? OSC_MODES[0];
/** an engine parameter's value as the engine's name */
export const engineNameOf = (v) => OSC_ENGINES.find((e) => e.key === modeKeyOf(v)).name;
/** the engine key oscillator n has now (fader.js wireOscBlocks) */
export const engineOf = (n) => document.body.dataset[`osc${n}`] || OSC_MODES[0];

const WAVES = ["Sine", "Tri", "Saw", "Pulse"];
const WAVESETS = ["Sync", "Reso", "Bits", "Glass", "Scan", "Vowels", "Keys", "Fold"];
export const FILTER_TYPES = ["LP24", "LP12", "BP", "HP", "Notch", "Allpass"];
const ADSR = ["Attack", "Decay", "Sustain", "Release"];
// Additive: what each oscillator's two "Shape" matrix columns (Wave n,
// PW n) modulate, picked in their OSC module (AdditiveOscillator order). The
// matrix then names those columns after their target, e.g. "Formant 1".
export const ADD_DESTS = ["Bright", "Odd/Even", "Formant", "Focus", "Stretch", "Comb"];
/** The matrix's Shape columns (matrix.js TARGETS index): whose they are and
 * which of the oscillator's two they are. Each is named after what it moves
 * in that oscillator's engine, with its number ("Shape 1", "Amount 2"). */
export const SHAPE_COLUMNS = { 4: [1, "wave"], 2: [1, "pw"], 5: [2, "wave"], 3: [2, "pw"] };
/** …per engine. null: the engine doesn't read that column ("—"): VA has no
 * wave to sweep, Table no pulse width. The Exciter takes Excite at note
 * start, Position all the time. FM: Amount is the index. Granular reads both
 * when a grain starts. West: Timbre is the fold, Index the FM. Additive names them after their
 * picks (ADD_MTX_COLUMNS). */
const SHAPE_NAMES = {
	blep: { wave: null, pw: "Shape" },
	wt: { wave: "Wave", pw: null },
	exc: { wave: "Excite", pw: "Position" },
	fm: { wave: "Amount", pw: "Feedback" },
	gran: { wave: "Position", pw: "Width" },
	west: { wave: "Timbre", pw: "Index" },
};
/** the name of Shape column c now, null if its oscillator's engine doesn't
 * read it; pick: the additive column's target (index into ADD_DESTS) */
export function shapeColumnName(c, pick) {
	const [osc, which] = SHAPE_COLUMNS[c];
	const key = engineOf(osc);
	const name = key === "add" ? ADD_DESTS[pick ?? ADD_MTX_COLUMNS[c][2]] : SHAPE_NAMES[key][which];
	return name && `${name} ${osc}`;
}
/** …and, where an engine reads a Shape column from some sources only, those
 * (matrix rows): the Exciter's Excite is read at note start, from the
 * synth-wide LFOs, Wheel, Velocity, Key and the Turing machine, not the
 * envelopes or pressure (ExciterOscillator.trigger, ModView.excite) */
const SHAPE_SOURCES = { exc: { wave: [0, 1, 4, 6, 7, 8] } };
/** whether source r (matrix row) moves anything through matrix column c now;
 * false for a Shape column its engine doesn't read at all, too */
export function cellRead(c, r) {
	if (!(c in SHAPE_COLUMNS)) return true;
	if (shapeColumnName(c) === null) return false;
	const [osc, which] = SHAPE_COLUMNS[c];
	return SHAPE_SOURCES[engineOf(osc)]?.[which]?.includes(Number(r)) ?? true;
}
/** matrix column (matrix.js TARGETS index) → [its destination pick, oscillator, default] */
export const ADD_MTX_COLUMNS = {
	2: ["/osc/1/add/pwdest", 1, 1],
	3: ["/osc/2/add/pwdest", 2, 1],
	4: ["/osc/1/add/wavedest", 1, 0],
	5: ["/osc/2/add/wavedest", 2, 0],
};

/** an additive oscillator: title, the targets of
 * its two matrix columns, spectrum display, then two rows of faders: the
 * overall shape (Bright, Odd/Even, Comb), the peak and the partials'
 * positions (Formant, Focus, Stretch). The pad view (default) shows the
 * spectrum large instead: drag the formant peak in it (x Formant, y Focus),
 * the other four as short faders in a row below. Both oscillators share the view. */
function addOsc(n) {
	return {
		id: `add${n}`, engine: "add", title: null, header: false, span: 3, scope: n,
		view: { id: "addspectrum", kind: "pad", title: "Spectrum Pad / Faders" },
		controls: [
			{
				kind: "pad", col: "1 / span 3", spectrum: n,
				x: `/osc/${n}/add/formant`, y: `/osc/${n}/add/focus`, xlabel: "Formant", ylabel: "Focus",
				faders: [
					{ path: `/osc/${n}/wave`, label: "Bright" },
					{ path: `/osc/${n}/pw`, label: "Odd/Even", bipolar: true }, // fitLabels steps it down in the four equal columns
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

/** an oscillator's tuning against the played key; OSC 2's Semi is the
 * matrix's Pitch 2 column (OSC 1 has none: Pitch moves both) */
const tune = (n) => ({
	id: `osc${n}tune`, title: "Tune", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/tuning`, label: "Semi", bipolar: true, serverLabel: true, col: 1, ...(n === 2 ? { mod: 1 } : {}) },
		{ kind: "fader", path: `/osc/${n}/tuning/fine`, label: "Fine", bipolar: true, serverLabel: true, col: 2 },
	],
});
// how the voice plays: Mono, OSC 2's hard sync to OSC 1, and Glide in the
// second row, level with Mix's lower faders beside it
const GLIDE = {
	id: "glide", title: "Voice", span: 1, piCol: "9",
	controls: [
		{
			kind: "stack", col: 1,
			items: [
				{ path: "/osc/mono", label: "Mono" },
				{ path: "/osc/2/sync", label: "Sync 2", tip: "OSC 2 restarts with every cycle of OSC 1" },
			],
		},
		{ kind: "fader", path: "/osc/gliderate", label: "Glide", col: 1, row: 2 },
	],
};

const SYNC_LOOP_TIP = "With Loop on: one loop lasts the Decay fader's note value of the MIDI clock";
const STRIKE_TIP = "Every note plays attack and decay to zero, however long the key is held: Sustain and Release do nothing (not with Loop)";

/** ADSR envelope control: paths base/1..4, its switches as chips in the graph;
 * mods: the matrix column of each fader (A, D, S, R), where it has one;
 * strike: the Amp Env's Strike path (its switch is the Amp module's), the graph draws it */
function envelope(base, col, velocity, mods, strike) {
	const chips = [
		{ path: velocity, label: "Velocity" },
		{ path: `${base}/loop`, label: "Loop" },
		{ path: `${base}/sync`, label: "Sync", idleOn: `${base}/loop`, tip: SYNC_LOOP_TIP },
	];
	return { kind: "envelope", paths: [1, 2, 3, 4].map((i) => `${base}/${i}`), labels: ADSR, col, chips, mods, loop: `${base}/loop`, strike };
}

// VA: the wave and its Shape
function vaOsc(n) {
	return {
		id: `va${n}`, engine: "blep", title: null, header: false, span: 2, scope: n,
		controls: [
			{
				kind: "select", path: `/osc/${n}/wave`, label: "Wave", options: WAVES, glyphs: true, stepFloor: true, col: 1,
				// only the VA oscillator reads OSC 2 keytracking (BlepOscillator)
				foot: n === 2 ? [{ path: "/osc/2/keytrack", label: "Key Follow", tip: "Keytracking (off: OSC 2 keeps one pitch on every key)" }] : undefined,
			},
			{ kind: "fader", path: `/osc/${n}/pw`, label: "Shape", bipolar: true, col: 2, mod: n === 1 ? 2 : 3 },
		],
	};
}
// Table: the position in the wave set, and the set
function tableOsc(n) {
	return {
		id: `wt${n}`, engine: "wt", title: null, header: false, span: 2, scope: n,
		controls: [
			{ kind: "fader", path: `/osc/${n}/wave`, label: "Wave", col: 1, mod: n === 1 ? 4 : 5 },
			{ kind: "select", path: `/osc/${n}/waveset`, label: "Set", options: WAVESETS, stepFloor: true, col: 2 },
		],
	};
}
// Exciter: each oscillator a plucked string, the burst it gets on a note (Excite), how
// fast its highs die away (Damping), how long it rings at all (Decay) and
// where it's plucked (Position). OSC 1 keeps the old Excite path.
export const EXC_PATHS = {
	1: { excite: "/osc/1/wave", damping: "/osc/1/exc/damping", decay: "/osc/1/exc/decay", position: "/osc/1/exc/position" },
	2: { excite: "/osc/2/exc/excite", damping: "/osc/2/exc/damping", decay: "/osc/2/exc/decay", position: "/osc/2/exc/position" },
};
/** an exciter oscillator: display, then 2×2 faders */
function excOsc(n) {
	return {
		id: `exc${n}`, engine: "exc", title: null, header: false, span: 2, scope: n,
		controls: [
			{ kind: "fader", path: EXC_PATHS[n].excite, label: "Excite", col: 1, mod: n === 1 ? 4 : 5 },
			{ kind: "fader", path: EXC_PATHS[n].damping, label: "Damp", col: 2 },
			{ kind: "fader", path: EXC_PATHS[n].decay, label: "Decay", col: 1, row: 2 },
			{ kind: "fader", path: EXC_PATHS[n].position, label: "Position", col: 2, row: 2, mod: n === 1 ? 2 : 3 },
		],
	};
}
// FM: each oscillator a modulator -> carrier pair. Display, then the pair's
// pitch (Ratio, Fine), its depth (Amount, Feedback: the matrix's Wave n and
// PW n columns) and the two operators' waves. Ratio and the waves are
// stepped faders (FmOscillator.RATIOS, FmWaves.NAMES; value text from the
// synth): eight options don't fit a half-height cell as a list.
function fmOsc(n) {
	const p = (k) => `/osc/${n}/fm/${k}`;
	return {
		id: `fm${n}`, engine: "fm", title: null, header: false, span: 3, scope: n,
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
// West: a complex oscillator (WestOscillator). Its modulator (Ratio: free
// rates on the lowest 8 steps, then ratios to the note; Mod Wave) on the
// left, how deep it modulates (Index: through-zero FM, the PW column; AM) in
// the middle, the wavefolder (Timbre: the Wave column; Symmetry) on the
// right. OSC 2 can take OSC 1 as its modulator: Ratio and Mod Wave rest then.
const WEST_RATIO_STEPS = 28, WEST_RATIO_X1 = 10;
function westOsc(n) {
	const p = (k) => `/osc/${n}/west/${k}`;
	const ownMod = n === 2 ? { idleOn: "/osc/2/west/modsrc", idleWhenOn: true } : {};
	return {
		id: `west${n}`, engine: "west", title: null, header: false, span: 3, scope: n,
		controls: [
			{ kind: "fader", path: p("ratio"), label: "Ratio", steps: WEST_RATIO_STEPS, rest: WEST_RATIO_X1, serverLabel: true, col: 1, ...ownMod },
			{ kind: "fader", path: p("index"), label: "Index", serverLabel: true, col: 2, mod: n === 1 ? 2 : 3 },
			{ kind: "fader", path: p("timbre"), label: "Timbre", serverLabel: true, col: 3, mod: n === 1 ? 4 : 5 },
			{ kind: "fader", path: p("modwave"), label: "Mod Wave", steps: 3, glyphs: "wave", col: 1, row: 2, ...ownMod },
			{ kind: "fader", path: p("am"), label: "AM", serverLabel: true, col: 2, row: 2 },
			{ kind: "fader", path: p("symmetry"), label: "Symmetry", bipolar: true, serverLabel: true, col: 3, row: 2 },
		],
	};
}
// Granular: grains read from a sample. Display (the sample's outline), then
// where grains start (Position: the matrix's Wave n column), how long they
// last (Width: PW n) and how many start a second (Density); the playhead's
// speed through the sample (Movement: backwards, frozen in the middle,
// forwards), a random offset of each start (Spray) and the grains' shape
// (Window). The display is the sample's button: its name in the corner, a
// tap opens the list (samples.js; on the other block it selects that one
// first, like the engine's name). Its Root and Key are its extra.
function granOsc(n) {
	const p = (k) => `/osc/${n}/gran/${k}`;
	return {
		id: `gran${n}`, engine: "gran", title: null, header: false, span: 3, scope: n, samplePick: true,
		controls: [
			{ kind: "fader", path: p("position"), label: "Position", serverLabel: true, col: 1, mod: n === 1 ? 4 : 5 },
			{ kind: "fader", path: p("width"), label: "Width", serverLabel: true, col: 2, mod: n === 1 ? 2 : 3 },
			{ kind: "fader", path: p("density"), label: "Density", serverLabel: true, col: 3 },
			{ kind: "fader", path: p("movement"), label: "Movement", bipolar: true, serverLabel: true, col: 1, row: 2 },
			{ kind: "fader", path: p("spray"), label: "Spray", serverLabel: true, col: 2, row: 2 },
			{ kind: "fader", path: p("window"), label: "Window", steps: 4, glyphs: "window", col: 3, row: 2 },
		],
	};
}
// The engines' extras, beside their oscillator's controls while it is selected:
// one for every engine, always the lower half, on both oscillators. Above it
// sits the oscillator's Tune, whatever the engine.
// VA: each oscillator's own sub, dividing its cycles (OSC 2's with Sync 2 on:
// OSC 1's), under a headline as every extra: its wave, its divider (÷3 and
// ÷5 are subharmonics, an octave and a fifth, two octaves and a major third
// down), both stepped faders (lists get too thin to touch there), its level.
// Three columns in the extra's two (inner).
const SUB_PATHS = { 1: "/osc/sub", 2: "/osc/2/sub" };
const vaSub = (n) => ({
	id: `sub${n}`, engine: "blep", title: "Sub", span: 2, side: true, inner: 3,
	controls: [
		{ kind: "fader", path: `${SUB_PATHS[n]}/wave`, label: "Wave", steps: 3, glyphs: "wave", col: 1 },
		{ kind: "fader", path: `${SUB_PATHS[n]}/divide`, label: "Divide", steps: 4, col: 2 },
		{ kind: "fader", path: `${SUB_PATHS[n]}/volume`, label: "Level", col: 3 },
	],
});
// Table: every wave of the set, the one Wave stands at lit
const waveSet = (n) => ({ id: `waveset${n}`, engine: "wt", title: "Wave Set", span: 2, side: true, scope: n, picture: "set", controls: [] });
// Exciter: how long a note rings (Damping, Decay)
const ring = (n) => ({ id: `ring${n}`, engine: "exc", title: "Fade", span: 2, side: true, scope: n, picture: "ring", controls: [] });
// Additive: the partials over the note (Contour: left the upper ones die
// away, right they bloom in, the centre static) and their detune (Shimmer)
const partials = (n) => ({
	id: `partials${n}`, engine: "add", title: "Partials", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/add/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		{ kind: "fader", path: `/osc/${n}/add/shimmer`, label: "Shimmer", col: 2 },
	],
});
// Granular: the oscillator's sample (picked on its display), the key that
// plays it as it is (Root), Key (off:
// every key plays the sample at its own pitch) and Once (Movement plays it
// once, no loop: a pluck or a strike that ends)
const sample = (n) => ({
	id: `sample${n}`, engine: "gran", title: "Sample", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/gran/root`, label: "Root", serverLabel: true, col: 1 },
		{
			kind: "stack", col: 2,
			items: [
				{ path: `/osc/${n}/gran/key`, label: "Key", tip: "Key tracking (off: every key plays the sample at its own pitch)" },
				{ path: `/osc/${n}/gran/once`, label: "Once", tip: "Movement plays the sample once: the playhead stops at its end (backwards: at its start) instead of looping" },
			],
		},
	],
});
// FM: the depth (index) over the note (Contour: left it falls, right it
// rises from 0, the centre static) and across the keyboard (Key Scale)
const fmDepth = (n) => ({
	id: `fmindex${n}`, engine: "fm", title: "FM Depth", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/fm/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		{ kind: "fader", path: `/osc/${n}/fm/key`, label: "Key Scale", bipolar: true, serverLabel: true, col: 2 },
	],
});
// West: the fold depth over the note (Contour: left it falls, right it rises
// from none, the centre static); OSC 2: its modulator, its own or OSC 1
const westFold = (n) => ({
	id: `westfold${n}`, engine: "west", title: "Fold", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/west/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		...(n === 2 ? [{
			kind: "stack", col: 2,
			items: [{ path: "/osc/2/west/modsrc", label: "OSC 1", tip: "Modulated by OSC 1: its signal is the modulator, not OSC 2's own (Ratio and Mod Wave rest)" }],
		}] : []),
	],
});
// everything that goes into the filters: the oscillators' balance, ring
// modulation, noise and the input gain (2×2)
const OSC_MIX = {
	id: "oscmix", title: "Mix", span: 2, piCol: "10 / span 2",
	controls: [
		{ kind: "fader", path: "/osc/mix", label: "OSC 1·2", mix: true, col: 1, mod: 13 },
		{ kind: "fader", path: "/osc/2/am", label: "Ringmod", col: 2, mod: 9 },
		{ kind: "fader", path: "/osc/noiselevel", label: "Noise", col: 1, row: 2, mod: 8 },
		{ kind: "fader", path: "/osc/gain", label: "Gain", col: 2, row: 2 },
	],
};

/** An oscillator's block. The OSC page has 11 columns: the two blocks, then
 * Mono, Sync 2 and Glide, and the sources' mix on the right. Of the blocks,
 * the selected one five columns wide (its engine's controls and what belongs
 * beside them), the other three (its engine's controls alone, all in use),
 * fader.css .oscblock. A block's engine controls take three columns: modules
 * with fewer spread over them (`inner`), the faders keep their width. */
const oscBlock = (n) => ({
	id: `osc${n}`, osc: n, title: `OSC ${n}`, span: 3,
	// Additive's: its spectrum view, and its two matrix columns, their
	// targets and depths (modsheet.js); in the wide header only
	header: [{ kind: "view", engine: "add", view: addOsc(n).view }, { kind: "modbtn", engine: "add", osc: n }],
	parts: [
		...[vaOsc(n), tableOsc(n), addOsc(n), excOsc(n), fmOsc(n), granOsc(n), westOsc(n)].map((m) => ({ ...m, inner: m.span < 3 ? m.span : undefined })),
		tune(n),
		vaSub(n), waveSet(n), partials(n), ring(n), fmDepth(n), sample(n), westFold(n),
	],
});

export const PAGES = [
	{
		id: "osc", tab: "OSC", tint: "catosc", cols: 11,
		modules: [oscBlock(1), oscBlock(2), GLIDE, OSC_MIX],
	},
	{
		id: "flt", tab: "FLT", tint: "cat1", cols: 10,
		modules: [
			{
				// a filter and its envelope, one panel: the pad and the envelope's
				// graph over one row of faders, each over its own
				id: "filter", title: "Filter", span: 10, core: true, instances: [1, 2], switch: "flt", off: "/filter/{n}/enable",
				header: [{ kind: "switch", onPath: "/filter/{n}/enable", left: true }],
				controls: [
					{
						kind: "select", path: "/filter/{n}/type", label: "Type", options: FILTER_TYPES, col: 1,
						lead: [{ path: "/filter/{n}/enable", label: "On", bare: true }],
					},
					{
						kind: "pad", col: "2 / span 5", type: "/filter/{n}/type",
						x: "/filter/{n}/freq", y: "/filter/{n}/res", xlabel: "Cutoff", ylabel: "Reso",
					},
					{ kind: "fader", path: "/filter/{n}/freq", label: "Cutoff", col: 2, row: 2, mod: { 1: 6, 2: 7 } },
					{ kind: "fader", path: "/filter/{n}/res", label: "Reso", col: 3, row: 2, mod: { 1: 17, 2: 18 } },
					{ kind: "fader", path: "/filter/{n}/overload", label: "Drive", col: 4, row: 2 },
					{ kind: "fader", path: "/filter/{n}/kbdtracking", label: "Key Follow", tip: "Keytracking: the cutoff follows the played key", col: 5, row: 2 },
					{ kind: "fader", path: "/filter/{n}/env/amount", label: "Env Amount", bipolar: true, col: 6, row: 2 },
					envelope("/filter/{n}/env", 7, "/filter/{n}/velocity"),
				],
			},
		],
	},
	{
		// the voice's output stage, after the filters: how they combine,
		// their stereo spread (per voice, so only with two filter paths),
		// then the amp (VCA or lowpass gate) and its envelope
		id: "amp", tab: "AMP", tint: "cat4", cols: 11,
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
				// the amp, the voice's last stage after the filters, in signal
				// order before the envelope that drives it (as the routing
				// drawing shows it under the filters): Mode VCA (the amp
				// envelope alone) or the lowpass gate (AnalogSynthVoice.
				// lpgVactrol: a vactrol after the envelope opens a lowpass on
				// the voice's output and, as LPG, the level too); Response:
				// how slowly it falls, Color: how far it opens
				id: "gate", title: "Amp", span: 3,
				controls: [
					{
						kind: "select", path: "/amp/lpg/mode", label: "Mode", options: ["VCA", "LPG", "LP"], col: 1,
						foot: [{ path: "/amp/env/strike", label: "Strike", tip: STRIKE_TIP }],
					},
					{ kind: "fader", path: "/amp/lpg/response", label: "Response", serverLabel: true, idleOn: "/amp/lpg/mode", col: 2 },
					{ kind: "fader", path: "/amp/lpg/color", label: "Color", serverLabel: true, idleOn: "/amp/lpg/mode", col: 3 },
				],
			},
			{
				id: "ampenv", title: "Amp Env", span: 4, core: true,
				// Decay and Release share the Time column
				controls: [envelope("/amp/env", 1, "/amp/velocity", [19, 20, undefined, 20], "/amp/env/strike")],
			},
		],
	},
	{
		// two rows, two stacks: Color over Chorus, Delay over Reverb; the
		// reverb's Type makes it one column wider than the delay above it,
		// whose columns line up with the reverb's (Type over Type, Amount
		// over Amount); the Chorus's Feedback leaves a column free beside Color
		id: "fx", tab: "FX", tint: "catfx", cols: 11,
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
				id: "chorus", title: "Chorus", span: 5, piRow: 2, piCol: "1 / span 5",
				controls: [
					{ kind: "select", path: "/fx/chorus/ensemble", label: "Type", options: ["Sweep", "Ensemble", "Flanger"], col: 1 },
					{ kind: "fader", path: "/fx/chorus/drywet", label: "Amount", col: 2 },
					{ kind: "fader", path: "/fx/chorus/rate", label: "Rate", bipolar: true, serverLabel: true, col: 3 },
					{ kind: "fader", path: "/fx/chorus/depth", label: "Depth", bipolar: true, serverLabel: true, col: 4 },
					{ kind: "fader", path: "/fx/chorus/feedback", label: "Feedback", bipolar: true, serverLabel: true, ghost: "flanger", col: 5 },
				],
			},
			{
				// its type and Sync in a column of their own, like the LFO's Shape
				id: "delay", title: "Delay", span: 5, piRow: 1, piCol: "6 / span 5",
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
				id: "reverb", title: "Reverb", span: 6, piRow: 2, piCol: "6 / span 6",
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
					{ kind: "lfoview", path: "/mod/{n}/type" },
				],
				controls: [
					{
						kind: "select", path: "/mod/{n}/type", label: "Shape", options: ["Sine", "Tri", "Down", "Up", "Square", "S&H"], glyphs: true, col: 1,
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
						kind: "stack", col: 1,
						items: [
							{ path: "/turing/sync", label: "Sync", idleOn: "/turing/key", idleWhenOn: true, tip: "Rate in note values of the MIDI clock, step 1 on the bar" },
							{ path: "/turing/key", label: "Key", tip: "A step per note instead of the clock: each note holds its step" },
						],
					},
					// under the switches, level with the Env faders beside it (fader.css)
					{ kind: "fader", path: "/turing/lag", label: "Lag", serverLabel: true, col: 1, under: true },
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
 * [target index into matrix.js TARGETS / PATHS columns, label].
 * A column's label is its target control's
 * label (with the instance where there are two), so the matrix, the marks
 * and the routing sheet use the names the pages show. The
 * Shape columns are named after each oscillator's engine (shapeColumnName). */
export const MATRIX = {
	sources: ["LFO 1", "LFO 2", "Env 1", "Env 2", "Wheel", "Pressure", "Velocity", "Key", "Turing"],
	groups: [
		["Pitch", [[0, "All"], [1, "OSC 2"]]],
		// two per oscillator, named by shapeColumnName
		["Shape", [[4, "Wave 1"], [2, "PW 1"], [5, "Wave 2"], [3, "PW 2"]]],
		["Filter", [[6, "Cutoff 1"], [7, "Cutoff 2"], [17, "Reso 1"], [18, "Reso 2"]]],
		["Level", [[8, "Noise"], [9, "Ringmod"], [13, "OSC 1·2"], [14, "Volume"]]],
		["Mod", [[10, "Delay Time"], [11, "LFO 1 Depth"], [12, "LFO 1 Rate"], [15, "LFO 2 Depth"], [16, "LFO 2 Rate"]]],
		["Amp Env", [[19, "Attack"], [20, "Time"]]],
	],
	// the Pi shows the matrix in two halves (too narrow for 21 columns):
	// [switch label, number of groups], left to right; the desktop shows all
	halves: [["Tone", 3], ["Level · Time", 3]],
};
