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
//   only      "frost" | "room": shown while the reverb's Type is Frost / is not,
//             two controls sharing one place
//   ghost     "split" | "digital" | "flanger" | "lpg": shown but inactive
//             unless filter routing is Parallel or Per OSC (serial
//             routing is mono: no filter mix, no spread) / the delay is digital
//             / the Chorus Type is Flanger / the Amp's Mode is LPG or LP;
//             an inactive fader says why in its track (layout-render GHOST_WHY)
//   scope     oscillator number: waveform display for that oscillator
//   picture   "set" | "ring", with scope: the module is that picture alone,
//             under its title (fader-scope.js), and has no controls
//   samplePick with scope: the display is the Granular sample's button, its
//             name in a chip in the top right corner (samples.js)
//   inner     Pi: the module's slot is wider than its control columns; its
//             own grid of this many columns instead of the page's (oscBlock)
//   view      { id, title, kind: "pad" }: the module can show its XY pad
//             instead of the plain faders (remembered per id)
//   off       on/off path ("{n}" = instance): the module's controls are
//             drawn without their colour while it is 0 (a filter that is off)
// Control   { kind, path, label, col, ... }
//   kind      fader | select | toggle | stack (toggles in one column)
//             | envelope (ADSR: graph, with its four faders below on the
//             Pi; delay: path of a fifth, before Attack; chips: [{ path, label, idleOn, tip }] its switches (Velocity,
//             Loop, Sync, One Shot), drawn as chips in the graph's top right
//             corner, where no point of the curve can be)
//             | pad (XY with the filter's response curve; x, y, type,
//             faders[].path: paths; faders: a row of short ones below it;
//             spectrum: oscillator number = the additive spectrum behind
//             the point instead of a filter curve, x Formant, y Focus)
//   idleOn    path: the fader is drawn dimmed while that parameter is 0
//             (Formant does nothing at Focus 0); it still works;
//             idleWhenOn: dimmed while it is on instead (the Turing Rate
//             with Key)
//   zones     fader, bipolar: [[name, from], ...] what joins in where, upwards
//             (Frost's Shimmer, its intervals: FrostReverb.interval): lines
//             and names on the track, in the drag bubble all that play
//   row       2: a second row of controls under the first
//   title     a module's caption; an array: one per column (a side
//             module whose two columns do different jobs)
//   tall      true: in a module with a second row, the control spans both
//             (a select, the routing drawing beside stacked faders)
//   under     fader: a short one under the column's switches (a stack) or
//             the module's display, level with the envelope faders beside it
//             (the MOD page's LFO and Turing)
//   col       fader-UI column inside the module (1-based), or "2 / span 3"
//   foot      select only: [{ path, label, tip, idleOn }] switches
//             (on/off, like Mono) under its options: the module's switches,
//             kept out of the header (LFO Sync and Retrig under Shape, the
//             OSC 2 Key Follow under Wave)
//   lead      select only: as foot, but at the top of the column, over the
//             label: a switch for the whole module (the filter's On)
//   stack     items: [{ path, label, tip, idleOn }]: switches in a
//             column (Mono, the Turing clock's Sync and Per Note)
//   routing   options (path, like a select) in a row over the drawing of
//             the filters' signal flow (routing.js), two columns wide
//   drivecurve  no path: the Drive's transfer curve (drive-curve.js)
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
//   lfoview, steps: displays over the module's `under` faders, as high as the
//             page's Env graph: LFO n's shape with a dot where it is now
//             (lfoview.js), the Turing machine's line, a bar per step (turing.js)
//   hideLabel select: no label line over the options (the Sub's Wave: the
//             module title says it); still its accessible name
//   mod       fader: the matrix column (matrix.js TARGETS index) that
//             modulates it, or one per instance ({ 1: 6, 2: 7 }); its label
//             then shows as a pill, a button to its routings
//             (modsources.js). Additive's spectrum
//             faders get theirs from their picks (addmods.js)
// Header items: { kind: toggle | pick | segselect | view | switch, ... }
//   toggle: a lamp chip in the header, the last resort for a module's
//   switch;
//   idleOn path = drawn dimmed while that parameter is 0; tip = hover text
//   pick: options, tip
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
	{ key: "modal", name: "Modal" },
	// no sound (format 25): no module, no extra, no Init, no engine tag
	{ key: "off", name: "Off", silent: true },
];
const OSC_MODES = OSC_ENGINES.map((e) => e.key);
/** The engines as the lists show them: by family (shaped oscillators, spectra
 * and recordings, physical models, Off), each leading to the next; the colours
 * follow it round the wheel (fader.css --eng-*). Display only: OSC_ENGINES'
 * order is what values, slot codes and Init commands count by. `glyph`: the
 * engine's drawing in its drop-down, a path in a 32 × 18 box. */
const ENGINE_FAMILIES = [
	{
		blep: "M2 15L16 3V15L30 3V15", // saw
		west: "M2 9C4 1 6 1 8 6S11 8 13 3S16 15 19 15S21 9 23 12S27 17 30 9", // a folded sine
		fm: "M2 9C4 0 7 0 9 9S12 18 14 9S15 0 17 9S18 18 20 9S22 0 24 9S28 18 30 9", // a sine swept in frequency
	},
	{
		add: "M4 16V2M10 16V6M16 16V9M22 16V11M28 16V13", // partials
		wt: "M2 13L8 5L14 13M10 9L16 5L22 13M18 9L24 5L30 13", // waves behind each other
		gran: "M3 9V9.1M8 5V13M13 8V10M18 2V16M23 6V12M28 8V10", // grains
	},
	{
		exc: "M2 9L4 3L6.5 16L9 5L11 11.5L13.5 2.5L16 14L18.5 6.5L21 11.5L23.5 7.5L26 10L28 8.5L30 9", // the noise burst that excites the string
		modal: "M2 9C3 -2 6 -2 7.5 9S11 17 13 9S16 4 18 9S21 12.5 23 9S26 8.5 30 9", // struck, ringing out
	},
	{ off: "M10 9H22" },
];
/** OSC_ENGINES in display order, each with its `index` there (what its value
 * counts), its glyph, and `first` where a family starts */
export const ENGINES_SHOWN = ENGINE_FAMILIES.flatMap((family) => Object.entries(family).map(([key, glyph], i) => {
	const index = OSC_MODES.indexOf(key);
	return { ...OSC_ENGINES[index], index, glyph, first: i === 0 };
}));
/** each oscillator's engine parameter (OSC 1's path is older than OSC 2's) */
export const ENGINE_PATHS = { 1: "/osc/mode", 2: "/osc/2/mode" };
/** an engine parameter's value as its engine key */
export const modeKeyOf = (v) => OSC_MODES[Math.round(v * (OSC_MODES.length - 1))] ?? OSC_MODES[0];
/** an engine parameter's value as the engine's name */
export const engineNameOf = (v) => OSC_ENGINES.find((e) => e.key === modeKeyOf(v)).name;
/** the engines oscillator n can't play, as their indices in OSC_ENGINES (OSC 1: Modal) */
// engines an oscillator can't take (an engine with osc1Only / osc2Only: none since Modal plays on both)
export const hiddenEngines = (n) => OSC_ENGINES.flatMap((e, i) => ((n === 1 ? e.osc2Only : e.osc1Only) ? [i] : []));
/** the engine key oscillator n has now (fader.js wireOscBlocks) */
export const engineOf = (n) => document.body.dataset[`osc${n}`] || OSC_MODES[0];

const WAVES = ["Sine", "Tri", "Saw", "Pulse"];
const WAVESETS = ["Sync", "Reso", "Bits", "Glass", "Scan", "Vowels", "Keys", "Fold"];
export const FILTER_TYPES = ["LP24", "LP12", "BP", "HP", "Notch", "Allpass"];
const ADSR = ["Attack", "Decay", "Sustain", "Release"];
/** The modulation slots' target codes (ModMatrix.java, fixed: never
 * renumbered), for the controls' `mod`: what a slot aims at to move them. */
export const MT = {
	PITCH: 1, PITCH2: 2, MIX: 3, RING: 4, NOISE: 5, CUTOFF1: 6, CUTOFF2: 7, RESO1: 8, RESO2: 9,
	LFO1_DEPTH: 10, LFO1_RATE: 11, LFO2_DEPTH: 12, LFO2_RATE: 13, LEVEL: 14, AMP_ATTACK: 15, AMP_TIME: 16,
	PITCH1: 27, DELAY_TIME: 896,
	ENV_AMOUNT1: 17, ENV_AMOUNT2: 18, DRIVE1: 19, DRIVE2: 20, FILTER_MIX: 21, SPREAD: 22, COLOR: 23, RESPONSE: 24,
	ENV1_TIME: 25, ENV2_TIME: 26, OSC1_LEVEL: 28, OSC2_LEVEL: 29,
	DELAY_FEEDBACK: 897, DELAY_MIX: 898, CHORUS_MIX: 899, CHORUS_RATE: 900, CHORUS_DEPTH: 901, CHORUS_FEEDBACK: 902,
	REVERB_AMOUNT: 903, OVERDRIVE: 904, OUT_VOLUME: 905, TURING_RATE: 906, TURING_CHANCE: 907, TURING_JITTER: 908, REVERB_FREEZE: 909,
};
/** the code of oscillator n's (1, 2) control k of engine key: 128 + 32 · engine + k for
 * OSC 1, from 512 for OSC 2 (k: ModMatrix K_*, each engine's targets in order) */
export const oscTarget = (n, key, k) => (n === 1 ? 128 : 512) + 32 * OSC_MODES.indexOf(key) + k;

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
				x: `/osc/${n}/add/formant`, y: `/osc/${n}/add/focus`, xlabel: "Formant", ylabel: "Focus", xmod: oscTarget(n, "add", 2), ymod: oscTarget(n, "add", 3),
				faders: [
					{ path: `/osc/${n}/wave`, label: "Bright", mod: oscTarget(n, "add", 0) },
					{ path: `/osc/${n}/pw`, label: "Odd/Even", mod: oscTarget(n, "add", 1), bipolar: true }, // fitLabels steps it down in the four equal columns
					{ path: `/osc/${n}/add/comb`, label: "Comb", mod: oscTarget(n, "add", 5) },
					{ path: `/osc/${n}/add/stretch`, label: "Stretch", mod: oscTarget(n, "add", 4), bipolar: true },
				],
			},
			{ kind: "fader", path: `/osc/${n}/wave`, label: "Bright", mod: oscTarget(n, "add", 0), col: 1 },
			{ kind: "fader", path: `/osc/${n}/pw`, label: "Odd/Even", mod: oscTarget(n, "add", 1), bipolar: true, col: 2 },
			{ kind: "fader", path: `/osc/${n}/add/comb`, label: "Comb", mod: oscTarget(n, "add", 5), col: 3 },
			{ kind: "fader", path: `/osc/${n}/add/formant`, label: "Formant", mod: oscTarget(n, "add", 2), col: 1, row: 2, idleOn: `/osc/${n}/add/focus` },
			{ kind: "fader", path: `/osc/${n}/add/focus`, label: "Focus", mod: oscTarget(n, "add", 3), col: 2, row: 2 },
			{ kind: "fader", path: `/osc/${n}/add/stretch`, label: "Stretch", mod: oscTarget(n, "add", 4), bipolar: true, col: 3, row: 2 },
		],
	};
}

/** an oscillator's tuning against the played key; OSC 2's Semi is the
 * matrix's Pitch 2 column (OSC 1 has none: Pitch moves both). Fine is a
 * trim in cents (`cents`: a cap held back and a scale of cents, fader.js) */
const tune = (n) => ({
	id: `osc${n}tune`, title: "Tune", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/tuning`, label: "Semi", bipolar: true, serverLabel: true, col: 1, mod: [MT.PITCH, n === 1 ? MT.PITCH1 : MT.PITCH2] },
		{ kind: "fader", path: `/osc/${n}/tuning/fine`, label: "Fine ¢", bipolar: true, serverLabel: true, cents: true, col: 2 },
	],
});
// how the voice plays: Mono, OSC 2's hard sync to OSC 1, and Glide in the
// second row, level with Mix's lower faders beside it; Unison (how many
// voices play each note, AnalogSynth.play: poly has 8 / that many notes) over its Detune. Voice
// and Mix share three of the page's columns, two narrower ones each (inner)
const GLIDE = {
	id: "glide", title: "Voice", span: 1.5, inner: 2, piCol: "9",
	controls: [
		{
			kind: "stack", col: 1,
			items: [
				{ path: "/osc/mono", label: "Mono" },
				{ path: "/osc/2/sync", label: "Sync 2", tip: "OSC 2 restarts with every cycle of OSC 1" },
			],
		},
		{ kind: "fader", path: "/osc/gliderate", label: "Glide", serverLabel: true, col: 1, row: 2 },
		// the count is taken at each note; how wide the voices stand is the AMP page's Spread
		{ kind: "fader", path: "/osc/unison", label: "Unison", steps: 8, col: 2 },
		{ kind: "fader", path: "/osc/unison/detune", label: "Detune", serverLabel: true, ghost: "unison", col: 2, row: 2 },
	],
};

const SYNC_LOOP_TIP = "With Loop on: one loop lasts the note values of Attack and Decay together, on the MIDI clock";
const STRIKE_TIP = "Every note plays attack and decay to zero, however long the key is held: Sustain and Release do nothing (not with Loop)";

const ONESHOT_TIP = "Every note plays the envelope once to its end, however long the key is held: Delay, Attack, Decay to the Sustain level, then Release (not with Loop)";

/** ADSR envelope control: paths base/1..4, its switches as chips in the graph;
 * mods: the slot target code of each fader (A, D, S, R), where it has one;
 * delay: whether it can wait before its attack (a Delay fader first), oneShot:
 * whether it has that switch (both all but the Amp Env); strike: the Amp Env's Strike path (its switch is the Amp
 * module's), the graph draws it */
function envelope(base, col, velocity, { mods, delay, oneShot, strike } = {}) {
	const chips = [
		{ path: velocity, label: "Velocity" },
		{ path: `${base}/loop`, label: "Loop" },
		{ path: `${base}/sync`, label: "Sync", idleOn: `${base}/loop`, tip: SYNC_LOOP_TIP },
	];
	if (oneShot) chips.push({ path: `${base}/oneshot`, label: "One Shot", idleOn: `${base}/loop`, idleWhenOn: true, tip: ONESHOT_TIP });
	return { kind: "envelope", paths: [1, 2, 3, 4].map((i) => `${base}/${i}`), labels: ADSR, col, chips, mods, loop: `${base}/loop`, delay: delay && `${base}/delay`, oneShot: oneShot && `${base}/oneshot`, strike };
}

// VA: the wave and its Shape
function vaOsc(n) {
	return {
		id: `va${n}`, engine: "blep", title: null, header: false, span: 2, scope: n,
		controls: [
			{
				kind: "select", path: `/osc/${n}/wave`, label: "Wave", options: WAVES, glyphs: true, stepFloor: true, col: 1,
				// only the VA oscillator reads OSC 2 keytracking (BlepOscillator)
				foot: n === 2 ? [{ path: "/osc/2/keytrack", label: "Key Follow", tip: "OSC 2 follows the played key (off: it keeps one pitch on every key)" }] : undefined,
			},
			{ kind: "fader", path: `/osc/${n}/pw`, label: "Shape", bipolar: true, col: 2, mod: oscTarget(n, "blep", 0) },
		],
	};
}
// Table: the position in the wave set, and the set
function tableOsc(n) {
	return {
		id: `wt${n}`, engine: "wt", title: null, header: false, span: 2, scope: n,
		controls: [
			{ kind: "fader", path: `/osc/${n}/wave`, label: "Wave", col: 1, mod: oscTarget(n, "wt", 0) },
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
			{ kind: "fader", path: EXC_PATHS[n].excite, label: "Excite", col: 1, mod: oscTarget(n, "exc", 0) },
			{ kind: "fader", path: EXC_PATHS[n].damping, label: "Damping", col: 2, mod: oscTarget(n, "exc", 2) },
			{ kind: "fader", path: EXC_PATHS[n].decay, label: "Decay", col: 1, row: 2, mod: oscTarget(n, "exc", 3) },
			{ kind: "fader", path: EXC_PATHS[n].position, label: "Position", col: 2, row: 2, mod: oscTarget(n, "exc", 1) },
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
			{ kind: "fader", path: p("amount"), label: "Amount", col: 2, mod: oscTarget(n, "fm", 0) },
			{ kind: "fader", path: p("modwave"), label: "Mod Wave", steps: 8, col: 3 },
			{ kind: "fader", path: p("fine"), label: "Fine ¢", bipolar: true, serverLabel: true, cents: true, col: 1, row: 2, mod: oscTarget(n, "fm", 2) },
			{ kind: "fader", path: p("feedback"), label: "Feedback", col: 2, row: 2, mod: oscTarget(n, "fm", 1) },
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
			{ kind: "fader", path: p("index"), label: "Index", serverLabel: true, col: 2, mod: oscTarget(n, "west", 1) },
			{ kind: "fader", path: p("timbre"), label: "Timbre", serverLabel: true, col: 3, mod: oscTarget(n, "west", 0) },
			{ kind: "fader", path: p("modwave"), label: "Mod Wave", steps: 3, glyphs: "wave", col: 1, row: 2, ...ownMod },
			{ kind: "fader", path: p("am"), label: "AM", serverLabel: true, col: 2, row: 2, mod: oscTarget(n, "west", 3) },
			{ kind: "fader", path: p("symmetry"), label: "Symmetry", bipolar: true, serverLabel: true, col: 3, row: 2, mod: oscTarget(n, "west", 2) },
		],
	};
}
// Modal: a modal resonator after Mutable Instruments Elements
// (ModalOscillator). The body on the left and in the middle: how its
// partials are spaced (Geometry: plate, harmonic string, bar, bell, glass),
// how long it rings (Damping), how dull its high partials are (Brightness),
// where it's struck (Position; the middle: odd partials only, a tube). On
// the right what strikes it (Exciter, a stepped fader: Mallet, Pluck, Rain,
// Blow, Bow, and on OSC 2 OSC 1's signal) and how bright that is (Timbre).
const MODAL_EXCITERS = { 1: 5, 2: 6 }; // OSC 2's sixth: OSC 1's signal
function modalOsc(n) {
	const p = (k) => `/osc/${n}/modal/${k}`;
	return {
		id: `modal${n}`, engine: "modal", title: null, header: false, span: 3, scope: n,
		controls: [
			{ kind: "fader", path: p("geometry"), label: "Geometry", serverLabel: true, col: 1, mod: oscTarget(n, "modal", 0) },
			{ kind: "fader", path: p("damping"), label: "Damping", serverLabel: true, col: 2, mod: oscTarget(n, "modal", 2) },
			{ kind: "fader", path: p("exciter"), label: "Exciter", steps: MODAL_EXCITERS[n], serverLabel: true, col: 3 },
			{ kind: "fader", path: p("brightness"), label: "Brightness", serverLabel: true, col: 1, row: 2, mod: oscTarget(n, "modal", 1) },
			{ kind: "fader", path: p("position"), label: "Position", serverLabel: true, col: 2, row: 2, mod: oscTarget(n, "modal", 3) },
			{ kind: "fader", path: p("timbre"), label: "Timbre", serverLabel: true, col: 3, row: 2, mod: oscTarget(n, "modal", 4) },
		],
	};
}
// Off: the oscillator plays nothing; its block holds only the word (fader.css)
const offOsc = (n) => ({ id: `off${n}`, engine: "off", title: null, header: false, span: 3, controls: [] });
// Granular: grains read from a sample. Display (the sample's outline), then
// where grains start (Position: the matrix's Wave n column), how long they
// last (Width: PW n) and how many start a second (Density); the playhead's
// speed through the sample (Movement: backwards, frozen in the middle,
// forwards), a random offset of each start (Spray) and the grains' shape
// (Window). The display is the sample's button: its name in the corner, a
// tap opens the list (samples.js; on the other block it selects that one
// first, like the engine's name). Its Root and Key Follow are its extra.
function granOsc(n) {
	const p = (k) => `/osc/${n}/gran/${k}`;
	return {
		id: `gran${n}`, engine: "gran", title: null, header: false, span: 3, scope: n, samplePick: true,
		controls: [
			{ kind: "fader", path: p("position"), label: "Position", serverLabel: true, col: 1, mod: oscTarget(n, "gran", 0) },
			{ kind: "fader", path: p("width"), label: "Width", serverLabel: true, col: 2, mod: oscTarget(n, "gran", 1) },
			{ kind: "fader", path: p("density"), label: "Density", serverLabel: true, col: 3, mod: oscTarget(n, "gran", 2) },
			{ kind: "fader", path: p("movement"), label: "Movement", bipolar: true, serverLabel: true, col: 1, row: 2, mod: oscTarget(n, "gran", 3) },
			{ kind: "fader", path: p("spray"), label: "Spray", serverLabel: true, col: 2, row: 2, mod: oscTarget(n, "gran", 4) },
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
/** Env 1 / 2 Time: the slot target on each envelope's Decay and Release */
const ENV_TIME = { 1: 25, 2: 26 };
const vaSub = (n) => ({
	id: `sub${n}`, engine: "blep", title: "Sub", span: 2, side: true, inner: 3,
	controls: [
		{ kind: "fader", path: `${SUB_PATHS[n]}/wave`, label: "Wave", steps: 3, glyphs: "wave", col: 1 },
		{ kind: "fader", path: `${SUB_PATHS[n]}/divide`, label: "Divide", steps: 4, col: 2 },
		{ kind: "fader", path: `${SUB_PATHS[n]}/volume`, label: "Level", col: 3, mod: oscTarget(n, "blep", 1) },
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
		{ kind: "fader", path: `/osc/${n}/add/shimmer`, label: "Shimmer", col: 2, mod: oscTarget(n, "add", 6) },
	],
});
// Granular: the oscillator's sample (picked on its display), the key that
// plays it as it is (Root), how far quiet parts of it are raised to its
// loudest (Even), Key Follow (off:
// every key plays the sample at its own pitch) and Once (Movement plays it
// once, no loop: a pluck or a strike that ends)
const sample = (n) => ({
	id: `sample${n}`, engine: "gran", title: "Sample", span: 2, side: true, inner: 3, ...(n === 2 ? { source: "sample" } : {}),
	controls: [
		{ kind: "fader", path: `/osc/${n}/gran/root`, label: "Root", serverLabel: true, col: 1 },
		{ kind: "fader", path: `/osc/${n}/gran/even`, label: "Even", serverLabel: true, col: 2 },
		{
			kind: "stack", col: 3,
			items: [
				{ path: `/osc/${n}/gran/key`, label: "Key Follow", tip: "The sample follows the played key (off: every key plays it at its own pitch)" },
				{ path: `/osc/${n}/gran/once`, label: "Once", tip: "Movement plays the sample once: the playhead stops at its end (backwards: at its start) instead of looping" },
			],
		},
	],
});
// ... and on OSC 2, with OSC 1's signal as the source instead of a sample
// (source: fader.js wireOscBlocks shows one of the two): how much of the
// grains is recorded again (Feedback, "Fdbk": the Pi's font leaves no room
// for the whole name; its slot target has it), how many of them play backwards
const buffer = {
	id: "buffer2", engine: "gran", title: "Buffer", span: 2, side: true, inner: 3, source: "osc1",
	controls: [
		{ kind: "fader", path: "/osc/2/gran/feedback", label: "Fdbk", tip: "Feedback: how much of the grains is recorded again", serverLabel: true, col: 1, ghost: "osc1", mod: oscTarget(2, "gran", 5) },
		{ kind: "fader", path: "/osc/2/gran/reverse", label: "Reverse", serverLabel: true, col: 2, ghost: "osc1", mod: oscTarget(2, "gran", 6) },
		{ kind: "stack", col: 3, items: [{ path: "/osc/2/gran/once", label: "Once", tip: "A slowed or reversed Movement plays the recorded note once instead of looping" }] },
	],
};
// FM: the depth (index) over the note (Contour: left it falls, right it
// rises from 0, the centre static) and across the keyboard (Key Scale); on
// OSC 2 also OSC 1's signal, for four operators (OSC 1 In: left into the
// modulator, right into the carrier; its slot target is "OSC 1 In 2"): three
// columns in the extra's two then, too narrow for "Key Scale" on the Pi
const fmDepth = (n) => ({
	id: `fmindex${n}`, engine: "fm", title: "FM Depth", span: 2, side: true, ...(n === 2 ? { inner: 3 } : {}),
	controls: [
		{ kind: "fader", path: `/osc/${n}/fm/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		{ kind: "fader", path: `/osc/${n}/fm/key`, label: n === 2 ? "Key" : "Key Scale", bipolar: true, serverLabel: true, col: 2 },
		...(n === 2 ? [{ kind: "fader", path: "/osc/2/fm/osc1", label: "OSC 1", bipolar: true, serverLabel: true, col: 3, mod: oscTarget(2, "fm", 3) }] : []),
	],
});
// West: the fold depth over the note (Contour: left it falls, right it rises
// from none, the centre static); OSC 2: its modulator, its own or OSC 1
// West: Contour moves the fold over the note; on OSC 2 the OSC 1 switch
// picks its modulator, so it has its own caption, Mod
const westFold = (n) => ({
	id: `westfold${n}`, engine: "west", title: n === 2 ? ["Fold", "Mod"] : "Fold", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/west/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		...(n === 2 ? [{
			kind: "stack", col: 2,
			items: [{ path: "/osc/2/west/modsrc", label: "OSC 1", tip: "Modulated by OSC 1: its signal is the modulator, not OSC 2's own (Ratio and Mod Wave rest)" }],
		}] : []),
	],
});
// Modal: Brightness over the note (Contour: left the high partials die
// away, right they bloom in), and the exciter's own control, its name
// following the Exciter fader (nameBy): the mallet's Mute on release, the
// pluck's Pick (how long it drags), the rain's Density, how much breath goes
// through the Tube, the bow's Pressure, the Choke on the held ring under OSC 1
const MODAL_META = ["Mute", "Pick", "Density", "Tube", "Pressure", "Choke"];
const modalBody = (n) => ({
	id: `modalbody${n}`, engine: "modal", title: "Body", span: 2, side: true,
	controls: [
		{ kind: "fader", path: `/osc/${n}/modal/contour`, label: "Contour", bipolar: true, serverLabel: true, col: 1 },
		{
			kind: "fader", path: `/osc/${n}/modal/meta`, label: MODAL_META[0], serverLabel: true, col: 2,
			nameBy: { path: `/osc/${n}/modal/exciter`, names: MODAL_META.slice(0, MODAL_EXCITERS[n]) },
		},
	],
});
// everything that goes into the filters: the oscillators' levels, each in its
// engine's colour, ring modulation and noise (2×2). OSC 1·2, a slot's
// crossfade between the two levels, has no fader: both labels list it
const OSC_MIX = {
	id: "oscmix", title: "Mix", span: 1.5, inner: 2, piCol: "10",
	controls: [
		{ kind: "fader", path: "/osc/1/level", label: "Level 1", ghost: "osc1", col: 1, mod: [MT.OSC1_LEVEL, MT.MIX] },
		{ kind: "fader", path: "/osc/2/level", label: "Level 2", ghost: "osc2", col: 2, mod: [MT.OSC2_LEVEL, MT.MIX] },
		{ kind: "fader", path: "/osc/2/am", label: "Ringmod", col: 1, row: 2, mod: MT.RING },
		{ kind: "fader", path: "/osc/noiselevel", label: "Noise", col: 2, row: 2, mod: MT.NOISE },
	],
};

/** An oscillator's block. The OSC page has 11 columns: the two blocks, then
 * Voice (Mono, Unison, Sync 2, Glide) and the sources' mix on the right. Of the blocks,
 * the selected one five columns wide (its engine's controls and what belongs
 * beside them), the other three (its engine's controls alone, all in use),
 * fader.css .oscblock. A block's engine controls take three columns: modules
 * with fewer spread over them (`inner`), the faders keep their width. */
const oscBlock = (n) => ({
	id: `osc${n}`, osc: n, title: `OSC ${n}`, span: 3,
	// Additive's: its spectrum view, and its two matrix columns, their
	// targets and depths (modsheet.js); in the wide header only
	header: [{ kind: "view", engine: "add", view: addOsc(n).view }],
	parts: [
		...[vaOsc(n), tableOsc(n), addOsc(n), excOsc(n), fmOsc(n), granOsc(n), westOsc(n), modalOsc(n), offOsc(n)].map((m) => ({ ...m, inner: m.span < 3 ? m.span : undefined })),
		tune(n),
		vaSub(n), waveSet(n), partials(n), ring(n), fmDepth(n), sample(n), ...(n === 2 ? [buffer] : []), westFold(n), modalBody(n),
	],
});

export const PAGES = [
	{
		id: "osc", tab: "OSC", tint: "catosc", cols: 11,
		// the last three as two, for Voice and Mix
		piCols: "repeat(8, minmax(0, 1fr)) repeat(2, minmax(0, 1.5fr))",
		modules: [oscBlock(1), oscBlock(2), GLIDE, OSC_MIX],
	},
	{
		id: "flt", tab: "FLT", tint: "cat1", cols: 11,
		// Env Amount a little wider: its name needs it in the Pi's font
		piCols: "repeat(5, minmax(0, 1fr)) minmax(0, 1.12fr) repeat(5, minmax(0, 1fr))",
		modules: [
			{
				// a filter and its envelope, one panel: the pad and the envelope's
				// graph over one row of faders, each over its own
				id: "filter", title: "Filter", span: 11, instances: [1, 2], switch: "flt", off: "/filter/{n}/enable",
				header: [{ kind: "switch", onPath: "/filter/{n}/enable", left: true }],
				controls: [
					{
						kind: "select", path: "/filter/{n}/type", label: "Type", options: FILTER_TYPES, col: 1,
						lead: [{ path: "/filter/{n}/enable", label: "On" }],
					},
					{
						kind: "pad", col: "2 / span 5", type: "/filter/{n}/type",
						x: "/filter/{n}/freq", y: "/filter/{n}/res", xlabel: "Cutoff", ylabel: "Reso", xmod: { 1: MT.CUTOFF1, 2: MT.CUTOFF2 }, ymod: { 1: MT.RESO1, 2: MT.RESO2 },
					},
					{ kind: "fader", path: "/filter/{n}/freq", label: "Cutoff", col: 2, row: 2, mod: { 1: MT.CUTOFF1, 2: MT.CUTOFF2 } },
					{ kind: "fader", path: "/filter/{n}/res", label: "Reso", col: 3, row: 2, mod: { 1: MT.RESO1, 2: MT.RESO2 } },
					{ kind: "fader", path: "/filter/{n}/overload", label: "Drive", col: 4, row: 2, mod: { 1: MT.DRIVE1, 2: MT.DRIVE2 } },
					{ kind: "fader", path: "/filter/{n}/kbdtracking", label: "Key Follow", tip: "The cutoff follows the played key", col: 5, row: 2 },
					{ kind: "fader", path: "/filter/{n}/env/amount", label: "Env Amount", bipolar: true, col: 6, row: 2, mod: { 1: MT.ENV_AMOUNT1, 2: MT.ENV_AMOUNT2 } },
					envelope("/filter/{n}/env", 7, "/filter/{n}/velocity", { delay: true, oneShot: true }),
				],
			},
		],
	},
	{
		// the voice's output stage, after the filters: how they combine,
		// their stereo spread (of a voice's two filter paths, and of a
		// unison's voices),
		// then the amp (VCA or lowpass gate) and its envelope
		id: "amp", tab: "AMP", tint: "cat4", cols: 11,
		modules: [
			{
				// the drawing takes the room, its two faders stacked beside it
				id: "filters", title: "Filters", span: 5,
				controls: [
					// the three options over a drawing of the signal flow (routing.js)
					{ kind: "routing", path: "/filter/parallel", label: "Routing", options: ["Serial", "Parallel", "Per OSC"], col: "1 / span 4", tall: true },
					{ kind: "fader", path: "/filter/parallelmix", label: "Filter 1·2", mix: true, ghost: "split", col: 5, mod: MT.FILTER_MIX },
					{ kind: "fader", path: "/fx/spread", label: "Spread", ghost: "spread", col: 5, row: 2, mod: MT.SPREAD },
				],
			},
			{
				// the amp, the voice's last stage after the filters, in signal
				// order before the envelope that drives it (as the routing
				// drawing shows it under the filters): Mode VCA (the amp
				// envelope alone) or the lowpass gate (AnalogSynthVoice.
				// lpgVactrol: a vactrol after the envelope opens a lowpass on
				// the voice's output and, as LPG, the level too); Response:
				// how slowly it falls, Color: how far it opens (both stacked,
				// ghosts as VCA)
				id: "gate", title: "Amp", span: 2,
				controls: [
					{
						kind: "select", path: "/amp/lpg/mode", label: "Mode", options: ["VCA", "LPG", "LP"], col: 1, tall: true,
						foot: [{ path: "/amp/env/strike", label: "Strike", tip: STRIKE_TIP }],
					},
					{ kind: "fader", path: "/amp/lpg/response", label: "Response", serverLabel: true, ghost: "lpg", col: 2, mod: MT.RESPONSE },
					{ kind: "fader", path: "/amp/lpg/color", label: "Color", serverLabel: true, ghost: "lpg", col: 2, row: 2, mod: MT.COLOR },
				],
			},
			{
				id: "ampenv", title: "Amp Env", span: 4,
				// Decay and Release share the Time column
				controls: [envelope("/amp/env", 1, "/amp/velocity", { mods: [MT.AMP_ATTACK, MT.AMP_TIME, undefined, MT.AMP_TIME], strike: "/amp/env/strike" })],
			},
		],
	},
	{
		// two rows, two stacks as wide as each other: Drive & Bass over Chorus, five
		// columns, Delay over Reverb, six, their columns lined up (Type over
		// Type, Amount over Amount)
		id: "fx", tab: "FX", tint: "catfx", cols: 11,
		piRows: "repeat(2, minmax(0, 1fr))",
		modules: [
			{
				// in signal order: the Drive, the curve it makes, the Bass after it
				id: "color", title: "Drive & Bass", span: 5, piRow: 1, piCol: "1 / span 5",
				controls: [
					{ kind: "fader", path: "/fx/overdrive", label: "Drive", col: 1, mod: MT.OVERDRIVE },
					{ kind: "drivecurve", label: "Drive Curve", col: "2 / span 3" },
					{ kind: "fader", path: "/amp/bassboost", label: "Bass", col: 5 },
				],
			},
			{
				// its type first, like the delay's
				id: "chorus", title: "Chorus", span: 5, piRow: 2, piCol: "1 / span 5",
				controls: [
					{ kind: "select", path: "/fx/chorus/ensemble", label: "Type", options: ["Sweep", "Ensemble", "Flanger"], col: 1 },
					{ kind: "fader", path: "/fx/chorus/drywet", label: "Amount", col: 2, mod: MT.CHORUS_MIX },
					{ kind: "fader", path: "/fx/chorus/rate", label: "Rate", bipolar: true, serverLabel: true, col: 3, mod: MT.CHORUS_RATE },
					{ kind: "fader", path: "/fx/chorus/depth", label: "Depth", bipolar: true, serverLabel: true, col: 4, mod: MT.CHORUS_DEPTH },
					{ kind: "fader", path: "/fx/chorus/feedback", label: "Feedback", bipolar: true, serverLabel: true, ghost: "flanger", col: 5, mod: MT.CHORUS_FEEDBACK },
				],
			},
			{
				// Sync beside the two times it switches; Feedback last, as the Chorus's
				id: "delay", title: "Delay", span: 6, piRow: 1, piCol: "6 / span 6",
				controls: [
					{ kind: "select", path: "/fx/delay/type", label: "Type", options: ["Tape", "Digital"], col: 1 },
					{ kind: "fader", path: "/fx/delay/wet", label: "Amount", col: 2, mod: MT.DELAY_MIX },
					{ kind: "fader", path: "/fx/delay/rate", label: "Time", col: 3, mod: MT.DELAY_TIME },
					{ kind: "fader", path: "/fx/delay/rateright", label: "Time R", ghost: "digital", col: 4 },
					{ kind: "stack", col: 5, items: [{ path: "/fx/delay/sync", label: "Sync", tip: "Time and Time R in note values of the MIDI clock" }] },
					{ kind: "fader", path: "/fx/delay/feedback", label: "Feedback", col: 6, mod: MT.DELAY_FEEDBACK },
				],
			},
			{
				// its type first, like the chorus's and the delay's
				id: "reverb", title: "Reverb", span: 6, piRow: 2, piCol: "6 / span 6",
				controls: [
					{ kind: "select", path: "/fx/reverb/type", label: "Type", options: ["Room", "Frost", "Plate"], col: 1,
						foot: [{ path: "/fx/reverb/freeze", label: "Freeze", only: "frost", mod: MT.REVERB_FREEZE, tip: "Frost stops listening and plays on with what it holds" }] },
					{ kind: "fader", path: "/fx/reverb/oneknob", label: "Amount", col: 2, mod: MT.REVERB_AMOUNT },
					{ kind: "fader", path: "/fx/reverb/size", label: "Size", nameBy: { path: "/fx/reverb/type", names: ["Size", "Memory", "Size"] }, col: 3 },
					{ kind: "fader", path: "/fx/reverb/damp", label: "Damping", col: 4 },
					{ kind: "fader", path: "/fx/reverb/width", label: "Width", col: 5 },
					// one place, two controls: Frost comes late by itself
					{ kind: "fader", path: "/fx/reverb/predelay", label: "Pre-delay", only: "room", col: 6 },
					{ kind: "fader", path: "/fx/reverb/shimmer", label: "Shimmer", bipolar: true, serverLabel: true, only: "frost", col: 6,
						zones: [["Oct ↓", 0], ["Oct", 0.5], ["5th", 0.625], ["7th", 0.75], ["9th", 0.875]] },
				],
			},
		],
	},
	{
		id: "mod", tab: "MOD", tint: "cat2", cols: 13,
		// the LFO's a little wider: room for its two tabs and its shape
		piCols: "repeat(3, minmax(0, 1.12fr)) repeat(10, minmax(0, 1fr))",
		modules: [
			{
				id: "lfo", title: "LFO", span: 3, instances: [1, 2], switch: "lfo",
				header: [{ kind: "switch", mod: "LFO {n}", left: true }],
				controls: [
					{
						kind: "select", path: "/mod/{n}/type", label: "Shape", options: ["Sine", "Tri", "Down", "Up", "Square", "S&H"], glyphs: true, stepCut: true, col: 1,
						foot: [
							{ path: "/mod/{n}/sync", label: "Sync", tip: "Rate in note values of the MIDI clock" },
							{ path: "/mod/{n}/reset", label: "Retrig", tip: "Restart the LFO on each note" },
						],
					},
					// the shape over the faders, level with the Env graph and its faders
					{ kind: "lfoview", col: "2 / span 2" },
					{ kind: "fader", path: "/mod/{n}/rate", label: "Rate", col: 2, under: true, mod: { 1: MT.LFO1_RATE, 2: MT.LFO2_RATE } },
					{ kind: "fader", path: "/mod/{n}/amount", label: "Depth", col: 3, under: true, mod: { 1: MT.LFO1_DEPTH, 2: MT.LFO2_DEPTH } },
				],
			},
			{
				id: "modenv", title: "Env", span: 5, instances: [1, 2], switch: "env",
				header: [{ kind: "switch", mod: "Env {n}", left: true }],
				controls: [envelope("/mod/env{/n}", 1, "/mod/env{/n}/velsens", { mods: [undefined, ENV_TIME, undefined, ENV_TIME], delay: true, oneShot: true })],
			},
			{
				// a looping line of step values (TuringMachine.java)
				id: "turing", title: "Turing", span: 5, modSource: "Turing",
				controls: [
					{
						kind: "stack", col: 1,
						items: [
							{ path: "/turing/sync", label: "Sync", idleOn: "/turing/key", idleWhenOn: true, tip: "Rate in note values of the MIDI clock, step 1 on the bar" },
							{ path: "/turing/key", label: "Per Note", tip: "A step per note instead of the clock: each note holds its step" },
						],
					},
					{ kind: "steps", col: "2 / span 4" },
					// under the switches and the steps, level with the Env faders beside them (fader.css)
					{ kind: "fader", path: "/turing/lag", label: "Lag", serverLabel: true, col: 1, under: true },
					{ kind: "fader", path: "/turing/rate", under: true, label: "Rate", serverLabel: true, idleOn: "/turing/key", idleWhenOn: true, col: 2, mod: MT.TURING_RATE },
					{ kind: "fader", path: "/turing/length", under: true, label: "Length", serverLabel: true, col: 3 },
					{ kind: "fader", path: "/turing/chance", under: true, label: "Chance", col: 4, mod: MT.TURING_CHANCE },
					{ kind: "fader", path: "/turing/jitter", under: true, label: "Jitter", idleOn: "/turing/chance", col: 5, mod: MT.TURING_JITTER },
				],
			},
		],
	},
	// MTX: the 12 modulation slots (slotlist.js)
	{ id: "mtx", tab: "MTX", tint: "catv", cols: 10, matrix: true, modules: [] },
];

