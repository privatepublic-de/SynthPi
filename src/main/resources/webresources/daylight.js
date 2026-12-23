// The daylight look (daylight.css): dark ink on white, for bright rooms and
// sun. A property of the screen in front of you, not of the synth, so it is
// kept per browser (like the page tabs' choices): the Pi can stand in the sun
// while the desktop stays dark. Switched by hand in Settings.
//
// The class is set before the first paint by a line in the pages' <head>
// (KEY and the class name are repeated there); this module switches it live.

const KEY = "synthpi.daylight";
const root = document.documentElement;
const listeners = [];

export function isDaylight() {
	return root.classList.contains("daylight");
}

export function setDaylight(on) {
	try {
		localStorage.setItem(KEY, on ? "1" : "0");
	} catch { /* no storage: until the page is loaded again */ }
	apply(on);
}

/** fn(): the look changed. For canvases; CSS follows by itself. */
export function onDaylight(fn) {
	listeners.push(fn);
}

function apply(on) {
	if (on === isDaylight()) return;
	root.classList.toggle("daylight", on);
	for (const fn of listeners) fn();
}

// the same browser's other tabs
window.addEventListener("storage", (e) => {
	if (e.key === KEY) apply(e.newValue === "1");
});
