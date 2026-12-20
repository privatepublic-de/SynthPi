// The Modal engine's partials, for the OSC page's display. A copy of the
// engine's laws (ModalOscillator, after Elements' ComputeFilters): keep the
// stiffness table, the Q loss by Brightness and Geometry and the Position
// weights the same. A partial's height is its weight (Position) times how
// long it rings against the fundamental (its Q, the square root, as heard),
// without the Contour (it moves Brightness while a note plays).

export const MODES = 32;
/** partials up to this many times the fundamental are drawn */
export const SPAN = 64;

/** Elements' lut_stiffness at Geometry g (0..1) */
function stiffness(g) {
	g = Math.max(0, Math.min(1, g));
	if (g >= 255 / 256) return 2;
	if (g < 0.25) return -(0.25 - g) * 0.25;
	if (g < 0.3) return 0;
	if (g < 0.9) return 0.01 * Math.pow(10, ((g - 0.3) / 0.6) * 2.005) - 0.01;
	const x = (g - 0.9) / 0.1;
	return 1.5 - Math.cos(x * x * Math.PI) / 2;
}

/** the partials: [{ ratio, level }] (level 0..1), up to SPAN × the fundamental */
export function modalModes({ geometry, brightness, position }) {
	let stiff = stiffness(geometry), stretch = 1;
	let ba = 1 - geometry;
	ba *= ba; ba *= ba; ba *= ba;
	const b = brightness * (1 - 0.2 * ba);
	let qLoss = b * (2 - b) * 0.85 + 0.15;
	const qLossRate = geometry * (2 - geometry) * 0.1;
	let q = 1;
	const out = [];
	for (let i = 0; i < MODES; i++) {
		const ratio = (i + 1) * stretch;
		if (ratio > 0 && ratio <= SPAN) {
			const weight = 0.5 + 0.5 * Math.cos(2 * Math.PI * position * i);
			out.push({ ratio, level: weight * Math.sqrt(q) });
		}
		stretch += stiff;
		stiff *= stiff < 0 ? 0.93 : 0.98;
		qLoss += qLossRate * (1 - qLoss);
		q *= qLoss;
	}
	return out;
}
