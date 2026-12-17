// Velocity of a note played on the screen (the Pi's note strip, the desktop
// keys): where the finger or the mouse lands on the key, softest at its top
// edge, hardest at its bottom edge. Sent as the MIDI velocity in
// /play/note/<n>=<velocity> (ControlMessageDispatcher: 1 alone means the
// default velocity, so the softest here is above it).

const SOFT = 24;
const HARD = 127;

export function velocityAt(el, clientY) {
	const r = el.getBoundingClientRect();
	const f = r.height > 0 ? (clientY - r.top) / r.height : 0.75;
	return Math.round(SOFT + (HARD - SOFT) * Math.min(1, Math.max(0, f)));
}
