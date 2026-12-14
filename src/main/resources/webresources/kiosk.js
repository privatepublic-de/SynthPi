// Kiosk helpers for the Pi touchscreen (fader.html?kiosk, fader.js).

import { socket } from "./socket.js";

/** True when the page was opened with ?kiosk (Raspberry Pi touchscreen). */
export const isKiosk = new URLSearchParams(location.search).has("kiosk");

/**
 * Touches keep the backlight awake (server-side DisplayDimmer). Control drags
 * already send messages; this covers taps on empty areas, tabs and buttons.
 */
export function startActivityPing() {
	signalDisplayReady();
	initIdleScreen();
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

/**
 * While the backlight is dimmed (server-side DisplayDimmer, /display/idle=1)
 * the page shows the SynthPi mark over a dark scrim. A tap anywhere wakes:
 * that first tap only closes the overlay and never reaches the control
 * underneath. A MIDI note or another browser wakes it too (/display/idle=0).
 * Static on purpose: repaints on the Pi starve the audio thread. Sends
 * nothing when it opens, since every message counts as activity.
 */
function initIdleScreen() {
	const el = document.createElement("div");
	el.id = "idle-screen";
	el.hidden = true;
	// a station bug in the corner, the loaded patch as the title of the screen
	el.innerHTML = `
		<div class="idle-bug" aria-hidden="true">
			<svg viewBox="272 60 256 256">
				<circle class="idle-disc" cx="400" cy="188" r="112" stroke-width="8"/>
				<path class="idle-wave idle-wave-edge" d="M272 210 H366 V128 L456 210 H528" stroke-width="32"/>
				<path class="idle-wave idle-wave-line" d="M272 210 H366 V128 L456 210 H528" stroke-width="15"/>
			</svg>
			<span>SynthPi</span>
		</div>
		<div class="idle-title">
			<div class="idle-slot"></div>
			<div class="idle-patch"></div>
		</div>
		<div class="idle-hint">Tap the screen or play a note</div>`;
	document.body.appendChild(el);
	const slot = el.querySelector(".idle-slot");
	const patch = el.querySelector(".idle-patch");

	const show = (on) => {
		if (on) {
			const name = document.getElementById("patch-name")?.textContent || "";
			const slotEl = document.getElementById("patch-slot");
			patch.textContent = name;
			// long names step down a size instead of being cut off
			patch.dataset.len = name.length > 26 ? "long" : name.length > 15 ? "mid" : "short";
			slot.textContent = slotEl && !slotEl.hidden ? slotEl.textContent : "";
		}
		el.hidden = !on;
	};
	socket.onCommand("/display/idle", (path, value) => show(value === "1"));

	// swallow the whole wake gesture: the pointerdown (the activity ping on
	// document still sees it and wakes the backlight), then hide on pointerup
	// and drop the click that follows, so nothing underneath fires
	const stop = (ev) => {
		ev.preventDefault();
		ev.stopPropagation();
	};
	el.addEventListener("pointerdown", stop);
	el.addEventListener("pointerup", (ev) => {
		stop(ev);
		show(false);
		const eatClick = (c) => {
			c.preventDefault();
			c.stopPropagation();
		};
		document.addEventListener("click", eatClick, { capture: true, once: true });
		setTimeout(() => document.removeEventListener("click", eatClick, { capture: true }), 400);
	});
}
