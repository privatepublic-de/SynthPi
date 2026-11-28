// Kiosk helpers shared by index.html (app.js) and fader.html (fader.js).

import { socket } from "./socket.js";

/** True when the page was opened with ?kiosk (Raspberry Pi touchscreen). */
export const isKiosk = new URLSearchParams(location.search).has("kiosk");

/**
 * Touches keep the backlight awake (server-side DisplayDimmer). Control drags
 * already send messages; this covers taps on empty areas, tabs and buttons.
 */
export function startActivityPing() {
	signalDisplayReady();
	let lastPing = 0;
	document.addEventListener(
		"pointerdown",
		() => {
			const now = Date.now();
			if (now - lastPing > 1000) {
				lastPing = now;
				socket.send("/command/activity", 1);
			}
		},
		{ capture: true, passive: true },
	);
}

/**
 * At boot the backlight stays off (udev rule) until the page is really drawn:
 * wait for the server's initial parameter dump, let the browser paint twice,
 * then tell the server to switch the backlight on. Harmless when it's already
 * on (page reload, synth restart).
 */
function signalDisplayReady() {
	let sent = false;
	socket.onParam("/amp/volume", () => {
		if (sent) return;
		sent = true;
		requestAnimationFrame(() =>
			requestAnimationFrame(() => socket.send("/command/displayready", 1)),
		);
	});
}
