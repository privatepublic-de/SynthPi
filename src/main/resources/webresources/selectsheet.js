// Touch replacement for native <select> pop-ups in the fader UI.
//
// cog (WPE WebKit) has no system pop-up menu and draws <select> lists blank,
// and native lists are tiny on the 800×480 screen anyway. Every <select> inside
// a dialog gets a button next to it; tapping it opens an in-page option sheet.
// The <select> stays in the DOM (hidden) and keeps the value, so code that
// reads or fills it (settings.js, patches.js) works unchanged.

const ENHANCED = new WeakMap(); // select -> button

let sheet = null;

function ensureSheet() {
	if (sheet) return sheet;
	sheet = document.createElement("div");
	sheet.className = "select-sheet";
	sheet.innerHTML = '<div class="select-sheet-list"></div>';
	sheet.addEventListener("click", (e) => {
		if (e.target === sheet) close();
	});
	document.body.appendChild(sheet);
	return sheet;
}

function close() {
	if (sheet) sheet.classList.remove("shown");
}

function labelOf(select) {
	const opt = select.options[select.selectedIndex];
	return opt ? opt.textContent : "";
}

function sync(select) {
	const btn = ENHANCED.get(select);
	if (!btn) return;
	const el = btn.querySelector(".select-btn-label");
	const text = labelOf(select);
	// only on change: this runs from a MutationObserver on the dialog
	if (el.textContent !== text) el.textContent = text;
}

function openFor(select) {
	const s = ensureSheet();
	const list = s.querySelector(".select-sheet-list");
	list.innerHTML = "";
	[...select.options].forEach((opt, i) => {
		const b = document.createElement("button");
		b.type = "button";
		b.textContent = opt.textContent;
		if (i === select.selectedIndex) b.classList.add("on");
		b.addEventListener("click", () => {
			if (select.selectedIndex !== i) {
				select.selectedIndex = i;
				select.dispatchEvent(new Event("input", { bubbles: true }));
				select.dispatchEvent(new Event("change", { bubbles: true }));
			}
			sync(select);
			close();
		});
		list.appendChild(b);
	});
	s.classList.add("shown");
	const on = list.querySelector(".on");
	if (on) on.scrollIntoView({ block: "center" });
}

function enhance(select) {
	if (ENHANCED.has(select)) return;
	const btn = document.createElement("button");
	btn.type = "button";
	btn.className = "select-btn";
	btn.innerHTML = '<span class="select-btn-label"></span><span class="caret">▾</span>';
	btn.addEventListener("click", (e) => {
		e.preventDefault(); // inside a <label>: don't re-dispatch to the select
		sync(select);
		openFor(select);
	});
	select.classList.add("select-native");
	select.after(btn);
	ENHANCED.set(select, btn);
	select.addEventListener("change", () => sync(select));
	// options are often filled after the select is created (patch categories)
	new MutationObserver(() => sync(select)).observe(select, { childList: true, subtree: true });
	sync(select);
}

/** Enhance all selects in the dialogs now and whenever new ones are rendered. */
export function initSelectSheets(root = document.body) {
	root.querySelectorAll(".modal").forEach((m) => {
		const scan = () => m.querySelectorAll("select").forEach((sel) => {
			enhance(sel);
			sync(sel); // values set from code fire no events
		});
		scan();
		// dialogs re-render their content, and opening one toggles its class
		new MutationObserver(scan).observe(m, {
			childList: true, subtree: true, attributes: true, attributeFilter: ["class"],
		});
	});
	// capture phase: the sheet sits above the dialogs, so Escape closes only
	// the sheet, not the dialog it was opened from (modal.js)
	document.addEventListener("keydown", (e) => {
		if (e.key === "Escape" && sheet?.classList.contains("shown")) {
			close();
			e.stopImmediatePropagation();
			e.preventDefault();
		}
	}, true);
}
