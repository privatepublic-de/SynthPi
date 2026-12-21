// Credits: who and what SynthPi builds on. The one list is credits.json, also
// read by the Pi's loading page (raspi/files/splash/splash.html): a group with
// "warmup" shows during the warm-up too, one name at a time; all of them are
// in Settings' Credits tab.

let list = null;

/** The groups of credits.json, fetched once ([] if that fails; tried again next time). */
async function load() {
	if (list) return list;
	try {
		const r = await fetch("/credits.json");
		if (!r.ok) return [];
		return (list = await r.json());
	} catch {
		return [];
	}
}

/** Fills `el` with every credit. Links only on the desktop page: in the Pi's
 * kiosk there is no way back from another site. */
export async function fillCredits(el) {
	const groups = await load();
	const links = document.body.classList.contains("desk");
	el.replaceChildren(...groups.flatMap((g) => [
		make("h3", "", g.title),
		...g.items.map((c) => {
			const row = make("div", "credit");
			const name = make(links && c.url ? "a" : "b", "", c.name);
			if (name.href !== undefined) Object.assign(name, { href: c.url, target: "_blank", rel: "noopener" });
			row.append(name, make("span", "", c.what), make("small", "", c.licence || ""));
			return row;
		}),
	]));
}

/** The warm-up's credits, one at a time from a random one on, so a short
 * warm-up doesn't always show the same names. */
export class CreditTicker {
	/** seconds (calls of tick) a credit stays */
	static STAY = 4;

	constructor(el) {
		this.el = el;
		this.ticks = 0;
		load().then((groups) => {
			this.items = groups.filter((g) => g.warmup).flatMap((g) => g.items);
			this.at = Math.floor(Math.random() * this.items.length);
			this._show();
		});
	}

	/** Once a second, with the progress: no timer and no repaint of its own. */
	tick() {
		if (!this.items?.length || ++this.ticks % CreditTicker.STAY) return;
		this.at = (this.at + 1) % this.items.length;
		this._show();
	}

	_show() {
		const c = this.items[this.at];
		// new elements: the desktop's fade (desk.css) starts over with them
		if (c) this.el.replaceChildren(make("b", "", c.name), make("span", "", c.what));
	}
}

function make(tag, cls, text) {
	const el = document.createElement(tag);
	if (cls) el.className = cls;
	if (text) el.textContent = text;
	return el;
}
