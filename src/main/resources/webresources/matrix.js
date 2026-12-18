// Modulation matrix path table: rows = sources, columns = targets, each cell
// the source's MOD_<TARGET>_AMOUNT parameter path (null = no routing).
// SOURCES / TARGETS name the rows and columns for reference; the UIs label
// and group them with layout.js MATRIX (layout-render.js, fader.js).

export const SOURCES = ["LFO 1", "LFO 2", "Mod Env 1", "Mod Env 2", "Mod Wheel", "Pressure", "Velocity", "Keyboard", "Turing"];
export const TARGETS = [
	"Pitch All", "Pitch 2", "PW 1", "PW 2", "Wave 1", "Wave 2",
	"Filter 1", "Filter 2", "Noise", "Ring", "Delay Time",
	"LFO Depth", "LFO Rate", "OSC Mix", "Vol",
	"LFO 2 Depth", "LFO 2 Rate",
	"Res 1", "Res 2", "Amp Attack", "Amp Time",
];

// 9×21 path table; null = source has no routing to that target.
// Columns 0-7: Pitch All, Pitch 2, PW 1, PW 2, Wave 1, Wave 2, Filter 1, Filter 2
// Columns 8-14: Noise, Ring, Delay Time, LFO Depth, LFO Rate, OSC Mix, Vol
// (LFO Depth / Rate = LFO 1's), columns 15-16: LFO 2 Depth, LFO 2 Rate,
// columns 17-20: Res 1, Res 2, Amp Env Attack, Amp Env Time (Decay + Release)
export const PATHS = [
	// LFO 1
	[
		"/mod/1/depth/pitch", "/mod/1/depth/pitch/2", "/mod/1/depth/pw/1", "/mod/1/depth/pw/2",
		"/mod/1/depth/wave/1", "/mod/1/depth/wave/2", "/mod/1/depth/filter/1", "/mod/1/depth/filter/2",
		"/mod/1/depth/noise", "/mod/1/depth/ring", "/mod/1/depth/delaytime",
		null, "/mod/1/depth/lforate", "/mod/1/depth/osc2vol", "/mod/1/depth/vol",
		"/mod/1/depth/lfo2amt", "/mod/1/depth/lfo2rate",
		"/mod/1/depth/res/1", "/mod/1/depth/res/2", "/mod/1/depth/attack", "/mod/1/depth/time",
	],
	// LFO 2
	[
		"/mod/2/depth/pitch", "/mod/2/depth/pitch/2", "/mod/2/depth/pw/1", "/mod/2/depth/pw/2",
		"/mod/2/depth/wave/1", "/mod/2/depth/wave/2", "/mod/2/depth/filter/1", "/mod/2/depth/filter/2",
		"/mod/2/depth/noise", "/mod/2/depth/ring", "/mod/2/depth/delaytime",
		"/mod/2/depth/lfoamt", "/mod/2/depth/lforate", "/mod/2/depth/osc2vol", "/mod/2/depth/vol",
		null, "/mod/2/depth/lfo2rate",
		"/mod/2/depth/res/1", "/mod/2/depth/res/2", "/mod/2/depth/attack", "/mod/2/depth/time",
	],
	// Mod Env 1
	[
		"/mod/env/depth/pitch", "/mod/env/depth/pitch/2", "/mod/env/depth/pw/1", "/mod/env/depth/pw/2",
		"/mod/env/depth/wave", "/mod/env/depth/wave/2", "/mod/env/depth/filter/1", "/mod/env/depth/filter/2",
		"/mod/env/depth/noise", "/mod/env/depth/am", null,
		"/mod/env/depth/lfoamt", "/mod/env/depth/lforate", "/mod/env/depth/osc2vol", null,
		"/mod/env/depth/lfo2amt", "/mod/env/depth/lfo2rate",
		"/mod/env/depth/res/1", "/mod/env/depth/res/2", "/mod/env/depth/attack", "/mod/env/depth/time",
	],
	// Mod Env 2
	[
		"/mod/env/2/depth/pitch", "/mod/env/2/depth/pitch/2", "/mod/env/2/depth/pw/1", "/mod/env/2/depth/pw/2",
		"/mod/env/2/depth/wave/1", "/mod/env/2/depth/wave/2", "/mod/env/2/depth/filter", "/mod/env/2/depth/filter/2",
		"/mod/env/2/depth/noise", "/mod/env/2/depth/ring", null,
		"/mod/env/2/depth/lfoamt", "/mod/env/2/depth/lforate", "/mod/env/2/depth/osc2vol", null,
		"/mod/env/2/depth/lfo2amt", "/mod/env/2/depth/lfo2rate",
		"/mod/env/2/depth/res/1", "/mod/env/2/depth/res/2", "/mod/env/2/depth/attack", "/mod/env/2/depth/time",
	],
	// Mod Wheel
	[
		"/mod/wheel/depth/pitch", "/mod/wheel/depth/pitch/2", "/mod/wheel/depth/pw/1", "/mod/wheel/depth/pw/2",
		"/mod/wheel/depth/wave/1", "/mod/wheel/depth/wave/2", "/mod/wheel/depth/filter/1", "/mod/wheel/depth/filter/2",
		"/mod/wheel/depth/noise", "/mod/wheel/depth/ring", "/mod/wheel/depth/delaytime",
		"/mod/wheel/depth/lfoamt", "/mod/wheel/depth/lforate", "/mod/wheel/depth/osc2vol", "/mod/wheel/depth/vol",
		"/mod/wheel/depth/lfo2amt", "/mod/wheel/depth/lfo2rate",
		"/mod/wheel/depth/res/1", "/mod/wheel/depth/res/2", "/mod/wheel/depth/attack", "/mod/wheel/depth/time",
	],
	// Pressure
	[
		"/mod/press/depth/pitch", "/mod/press/depth/pitch/2", "/mod/press/depth/pw/1", "/mod/press/depth/pw/2",
		"/mod/press/depth/wave/1", "/mod/press/depth/wave/2", "/mod/press/depth/filter", "/mod/press/depth/filter/2",
		"/mod/press/depth/noise", "/mod/press/depth/ring", "/mod/press/depth/delaytime",
		"/mod/press/depth/lfoamt", "/mod/press/depth/lfo", "/mod/press/depth/osc2vol", null,
		"/mod/press/depth/lfo2amt", "/mod/press/depth/lfo2rate",
		"/mod/press/depth/res/1", "/mod/press/depth/res/2", "/mod/press/depth/attack", "/mod/press/depth/time",
	],
	// Velocity
	[
		null, null, "/mod/vel/depth/pw/1", "/mod/vel/depth/pw/2",
		"/mod/vel/depth/wave/1", "/mod/vel/depth/wave/2", "/mod/vel/depth/filter/1", "/mod/vel/depth/filter/2",
		"/mod/vel/depth/noise", "/mod/vel/depth/ring", null,
		"/mod/vel/depth/lfoamt", null, "/mod/vel/depth/osc2vol", null,
		"/mod/vel/depth/lfo2amt", null,
		"/mod/vel/depth/res/1", "/mod/vel/depth/res/2", "/mod/vel/depth/attack", "/mod/vel/depth/time",
	],
	// Keyboard
	[
		"/mod/key/depth/pitch", "/mod/key/depth/pitch/2", "/mod/key/depth/pw/1", "/mod/key/depth/pw/2",
		"/mod/key/depth/wave/1", "/mod/key/depth/wave/2", "/mod/key/depth/filter/1", "/mod/key/depth/filter/2",
		"/mod/key/depth/noise", "/mod/key/depth/ring", null,
		"/mod/key/depth/lfoamt", "/mod/key/depth/lforate", "/mod/key/depth/osc2vol", null,
		"/mod/key/depth/lfo2amt", "/mod/key/depth/lfo2rate",
		"/mod/key/depth/res/1", "/mod/key/depth/res/2", "/mod/key/depth/attack", "/mod/key/depth/time",
	],
	// Turing
	[
		"/turing/depth/pitch", "/turing/depth/pitch/2", "/turing/depth/pw/1", "/turing/depth/pw/2",
		"/turing/depth/wave/1", "/turing/depth/wave/2", "/turing/depth/filter/1", "/turing/depth/filter/2",
		"/turing/depth/noise", "/turing/depth/ring", "/turing/depth/delaytime",
		"/turing/depth/lfoamt", "/turing/depth/lforate", "/turing/depth/osc2vol", "/turing/depth/vol",
		"/turing/depth/lfo2amt", "/turing/depth/lfo2rate",
		"/turing/depth/res/1", "/turing/depth/res/2", "/turing/depth/attack", "/turing/depth/time",
	],
];

const DEPTHS = new Set(PATHS.flat().filter(Boolean));

/** The depths the engine reads on the plain centred curve (ModView.depth):
 * Env 1 / 2 on the PW columns, Env 1 on Ring. All others are quartic. */
const PLAIN = new Set([
	"/mod/env/depth/pw/1", "/mod/env/depth/pw/2",
	"/mod/env/2/depth/pw/1", "/mod/env/2/depth/pw/2",
	"/mod/env/depth/am",
]);

/** is path a matrix depth */
export const isDepth = (path) => DEPTHS.has(path);

/**
 * A matrix depth (fader value 0..1, centre 0.5) as the engine applies it, in
 * per cent of full depth: for the targets that add to a control (Wave, PW,
 * Position, Mix, Res, ...) how far it moves that control, in per cent of its
 * travel, at the source's full swing. The quartic curve gives +50 at 84 % of
 * the fader's travel up from the centre, +6 at half way.
 */
export function depthPercent(path, v) {
	const c = (v - 0.5) * 2;
	return (PLAIN.has(path) ? c : Math.sign(c) * c * c * c * c) * 100;
}

/** depthPercent as text: one decimal below 10, a sign but none on 0 */
export function depthText(path, v, minus = "-") {
	const p = depthPercent(path, v);
	const a = Math.abs(p);
	const t = a < 9.95 ? a.toFixed(1) : String(Math.round(a));
	if (t === "0.0") return "0";
	return `${p > 0 ? "+" : minus}${t}`;
}
