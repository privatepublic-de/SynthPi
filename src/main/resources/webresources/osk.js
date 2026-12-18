// On-screen keyboard for the kiosk (Raspberry Pi touchscreen has no
// keyboard). Attached to text inputs; appears when one gets focus and hides
// on "Done" or when the input loses focus. Keys act on pointerdown and
// prevent the default, so the input keeps its focus and caret.
//
// Words start with a capital letter automatically ("Decent Piano"); ⇧
// inverts that for the next letter. An input with data-osk="raw" (the Wi-Fi
// password) types exactly what is pressed: no automatic capitals, ⇧ is a
// caps lock, and #+= switches to every other printable ASCII symbol.

const ROWS = [
	["1", "2", "3", "4", "5", "6", "7", "8", "9", "0"],
	["q", "w", "e", "r", "t", "y", "u", "i", "o", "p"],
	["a", "s", "d", "f", "g", "h", "j", "k", "l", "-"],
	["shift", "z", "x", "c", "v", "b", "n", "m", ".", "back"],
	["clear", "'", "&", "space", "/", "done"],
];
const RAW_ROWS = [
	ROWS[0], ROWS[1], ROWS[2], ROWS[3],
	["sym", "clear", "@", "space", "_", "done"],
];
const SYM_ROWS = [
	["!", "@", "#", "$", "%", "^", "&", "*", "(", ")"],
	["-", "_", "=", "+", "[", "]", "{", "}", ";", ":"],
	["'", '"', ",", ".", "/", "?", "\\", "|", "`", "~"],
	["abc", "<", ">", "space", "back", "done"],
];
const LAYOUTS = { text: ROWS, raw: RAW_ROWS, sym: SYM_ROWS };
const LABELS = { shift: "⇧", back: "⌫", space: "", clear: "Clear", done: "Done", sym: "#+=", abc: "abc" };

let layout = "text";

let el = null;
let input = null;
let shiftToggled = false;
let repeatTimer = null;
let lastKeyAt = 0;

function atWordStart() {
	const pos = input.selectionStart;
	return pos === 0 || /\s/.test(input.value.charAt(pos - 1)) || input.selectionEnd - pos === input.value.length;
}

const isRaw = () => input?.dataset.osk === "raw";

function upper() {
	return isRaw() ? shiftToggled : atWordStart() !== shiftToggled;
}

function refreshCase() {
	const up = upper();
	el.classList.toggle("upper", up);
	el.querySelector('[data-key="shift"]')?.classList.toggle("on", shiftToggled);
}

function changed() {
	input.dispatchEvent(new Event("input", { bubbles: true }));
	refreshCase();
}

function insert(text) {
	input.setRangeText(text, input.selectionStart, input.selectionEnd, "end");
	if (!isRaw()) shiftToggled = false; // raw: ⇧ is a caps lock
	changed();
}

function backspace() {
	const s = input.selectionStart, e = input.selectionEnd;
	if (s !== e) {
		input.setRangeText("", s, e, "end");
	} else if (s > 0) {
		input.setRangeText("", s - 1, s, "end");
	}
	changed();
}

function stopRepeat() {
	clearTimeout(repeatTimer);
	repeatTimer = null;
}

function press(key) {
	switch (key) {
		case "shift":
			shiftToggled = !shiftToggled;
			refreshCase();
			break;
		case "back":
			backspace();
			// hold to repeat
			repeatTimer = setTimeout(function again() {
				backspace();
				repeatTimer = setTimeout(again, 70);
			}, 450);
			break;
		case "clear":
			input.value = "";
			changed();
			break;
		case "space":
			insert(" ");
			break;
		case "sym":
		case "abc":
			setLayout(key === "sym" ? "sym" : "raw");
			refreshCase();
			break;
		case "done":
			lastKeyAt = 0; // a deliberate blur: don't let the safety net refocus
			input.blur();
			break;
		default:
			insert(upper() ? key.toUpperCase() : key);
	}
}

const attr = (k) => k.replace(/&/g, "&amp;").replace(/"/g, "&quot;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

function setLayout(name) {
	if (layout === name && el.childElementCount) return;
	layout = name;
	el.innerHTML = LAYOUTS[name].map((row) =>
		`<div class="osk-row">${row.map((k) =>
			`<button type="button" class="osk-key osk-${k.length > 1 ? k : "char"}" data-key="${attr(k)}">${attr(LABELS[k] ?? k)}</button>`,
		).join("")}</div>`,
	).join("");
}

function build() {
	el = document.createElement("div");
	el.id = "osk";
	setLayout("text");
	el.addEventListener("pointerdown", (e) => {
		const key = e.target.closest(".osk-key");
		e.preventDefault(); // keep focus and caret in the input
		lastKeyAt = Date.now();
		if (key && input) press(key.dataset.key);
	});
	// With a finger, WebKit (cog on the Pi) still moves the focus when the tap
	// completes; cancelling the touch and mouse defaults prevents that.
	el.addEventListener("touchstart", (e) => e.preventDefault(), { passive: false });
	el.addEventListener("mousedown", (e) => e.preventDefault());
	window.addEventListener("pointerup", stopRepeat);
	window.addEventListener("pointercancel", stopRepeat);
	document.body.appendChild(el);
}

function show(target) {
	if (!el) build();
	if (input !== target) shiftToggled = false; // refocus keeps the ⇧ state
	input = target;
	if (isRaw() ? layout === "text" : layout !== "text") setLayout(isRaw() ? "raw" : "text");
	document.body.classList.add("osk-open");
	refreshCase();
	// caret moves via taps in the input; keep the case hint in step
	input.addEventListener("click", refreshCase);
}

function hide() {
	stopRepeat();
	document.body.classList.remove("osk-open");
	if (input) input.removeEventListener("click", refreshCase);
	input = null;
}

/** Closes the keyboard, e.g. when its dialog closes: an input that is
 * hidden with its dialog loses its focus without a blur event. */
export function hideOnScreenKeyboard() {
	if (!input) return;
	lastKeyAt = 0;
	const i = input;
	hide();
	i.blur();
}

/** Attach the keyboard to these text inputs. */
export function initOnScreenKeyboard(inputs) {
	for (const i of inputs) {
		if (!i) continue;
		i.setAttribute("inputmode", "none"); // never ask for a system keyboard
		i.addEventListener("focus", () => show(i));
		i.addEventListener("blur", () => {
			// Safety net: a blur right after a key press (focus moved by the
			// tap anyway) refocuses the input instead of closing the keyboard.
			if (Date.now() - lastKeyAt < 400 && document.body.classList.contains("osk-open")) {
				const s = i.selectionStart, e = i.selectionEnd;
				setTimeout(() => {
					i.focus();
					i.setSelectionRange(s, e);
				}, 0);
				return;
			}
			// A tap elsewhere (a patch in the browser's results): close the
			// keyboard only once the tap is through, or the layout moves under
			// the finger and the tap misses what it was meant for.
			if (pointerDown) {
				window.addEventListener("pointerup", () => setTimeout(() => {
					if (input === i && document.activeElement !== i) hide();
				}, 0), { once: true, capture: true });
				return;
			}
			hide();
		});
	}
}

// a finger or button is down (the tap that blurs an input)
let pointerDown = false;
window.addEventListener("pointerdown", () => (pointerDown = true), true);
window.addEventListener("pointerup", () => (pointerDown = false), true);
window.addEventListener("pointercancel", () => (pointerDown = false), true);
