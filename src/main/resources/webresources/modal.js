// Tiny shared modal manager. Feature modules call open(modalEl) to show
// their dialog; the dimmer overlay + every .modal-close button auto-close
// every registered modal. Means each feature module doesn't have to wire
// the close affordances itself, and a click outside one modal dismisses
// any other modal that happens to be open too.

const registered = new Set();
let dimmer = null;
let setupDone = false;

function ensureSetup() {
	if (setupDone) return;
	setupDone = true;
	dimmer = document.getElementById("dimmer");
	if (dimmer) dimmer.addEventListener("click", closeAll);
	document.querySelectorAll(".modal-close").forEach((btn) => {
		btn.addEventListener("click", closeAll);
	});
}

export function open(modalEl) {
	ensureSetup();
	registered.add(modalEl);
	if (dimmer) dimmer.classList.add("shown");
	modalEl.classList.add("shown");
}

export function closeAll() {
	if (dimmer) dimmer.classList.remove("shown");
	registered.forEach((m) => m.classList.remove("shown"));
}

// Escape closes the topmost layer: an open confirm (as Cancel), else the
// dialogs. Option sheets above them handle Escape first (selectsheet.js).
document.addEventListener("keydown", (e) => {
	if (e.key !== "Escape") return;
	if (askEl?.classList.contains("shown")) {
		askEl.querySelector(".ask-cancel").click();
		e.preventDefault();
		return;
	}
	if ([...registered].some((m) => m.classList.contains("shown"))) {
		closeAll();
		e.preventDefault();
	}
});

// In-page replacement for window.confirm(): cog (WPE WebKit, the Pi kiosk
// browser) has no dialog UI, so confirm() there returns false at once.
// Resolves true for the OK button, false for Cancel or a tap outside.
let askEl = null;
export function ask(message, okLabel = "OK") {
	if (!askEl) {
		askEl = document.createElement("div");
		askEl.className = "ask";
		askEl.innerHTML = `
			<div class="ask-box" role="alertdialog" aria-modal="true">
				<div class="ask-message"></div>
				<div class="ask-buttons">
					<button type="button" class="ask-cancel">Cancel</button>
					<button type="button" class="ask-ok"></button>
				</div>
			</div>`;
		document.body.appendChild(askEl);
	}
	askEl.querySelector(".ask-message").textContent = message;
	askEl.querySelector(".ask-ok").textContent = okLabel;
	askEl.classList.add("shown");
	return new Promise((resolve) => {
		const onClick = (e) => {
			let result;
			if (e.target.closest(".ask-ok")) result = true;
			else if (e.target.closest(".ask-cancel") || e.target === askEl) result = false;
			else return; // tap on the message box itself
			askEl.classList.remove("shown");
			askEl.removeEventListener("click", onClick);
			resolve(result);
		};
		askEl.addEventListener("click", onClick);
	});
}
