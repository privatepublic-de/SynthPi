// Wi-Fi in Settings (settings.js): the network the SynthPi is on, and on the
// Pi's own screen a view to pick or enter one and its WPA password
// (comm/web/WifiHttp.java, run by raspi/files/synthpi-wifi as root). Other
// browsers only see the network: the server takes changes from this machine
// alone. On a machine without the helper (the Mac) the section is absent.
//
// The view replaces the settings form inside the dialog (#settingswindow
// .wifi-open) with: the networks in reach (strongest first, a tap opens the
// join form), Other Network for a hidden one, and the saved ones with Forget.
// Joining takes up to ~45 s; a network that doesn't come up is taken back
// and the Pi returns to the one it had.

import * as modal from "./modal.js";
import { isKiosk } from "./kiosk.js";
import { initOnScreenKeyboard, hideOnScreenKeyboard } from "./osk.js";

const HDR = { "X-SynthPi": "1" };

async function getJSON(url, opts) {
	const r = await fetch(url, opts);
	return r.json();
}

export class Wifi {
	constructor(modalEl) {
		this.modalEl = modalEl;
		this.status = null;
		this.networks = null;
		this.busy = false;
		this.view = document.createElement("div");
		// .settings-form: the rows and switches look like the settings'
		this.view.className = "wifi-view settings-form";
		this.view.innerHTML = `
			<div class="wifi-bar">
				<button type="button" class="wifi-back">‹ Settings</button>
				<span class="wifi-now"></span>
				<button type="button" class="wifi-rescan">Scan</button>
			</div>
			<div class="wifi-list"></div>
			<form class="wifi-join" hidden autocomplete="off">
				<div class="wifi-join-title"></div>
				<label class="setting-row wifi-ssid-row"><span>Network Name</span>
					<input type="text" name="wifi-ssid" data-osk="raw" maxlength="32" spellcheck="false" autocapitalize="off"></label>
				<label class="setting-row wifi-psk-row"><span>Password<small class="wifi-open-hint">empty for an open network</small></span>
					<input type="password" name="wifi-psk" data-osk="raw" maxlength="64" spellcheck="false" autocapitalize="off"></label>
				<label class="setting-row wifi-show-row"><span>Show Password</span>
					<input type="checkbox" class="sw-input" name="wifi-show"><span class="sw-track" aria-hidden="true"></span></label>
				<div class="wifi-msg" role="status"></div>
				<div class="wifi-join-buttons">
					<button type="button" class="wifi-cancel">Cancel</button>
					<button type="submit" class="wifi-connect">Connect</button>
				</div>
			</form>`;
		modalEl.appendChild(this.view);
		this.ssidEl = this.view.querySelector('[name="wifi-ssid"]');
		this.pskEl = this.view.querySelector('[name="wifi-psk"]');
		if (isKiosk) initOnScreenKeyboard([this.ssidEl, this.pskEl]);

		this.view.querySelector(".wifi-back").addEventListener("click", () => this.close());
		this.view.querySelector(".wifi-rescan").addEventListener("click", () => this.scan());
		this.view.querySelector(".wifi-cancel").addEventListener("click", () => this._showList());
		this.view.querySelector('[name="wifi-show"]').addEventListener("change", (e) => {
			this.pskEl.type = e.target.checked ? "text" : "password";
		});
		this.view.querySelector(".wifi-join").addEventListener("submit", (e) => {
			e.preventDefault();
			this._connect();
		});
		this.view.querySelector(".wifi-list").addEventListener("click", (e) => this._listClick(e));
		// the dialog closes: the keyboard goes with it
		new MutationObserver(() => {
			if (!modalEl.classList.contains("shown") && isKiosk) hideOnScreenKeyboard();
		}).observe(modalEl, { attributes: true, attributeFilter: ["class"] });
	}

	/** Settings opens: on its form, or on this view while a join is under way. */
	reset() {
		this.modalEl.classList.toggle("wifi-open", this.busy);
		this.modalEl.querySelector(".modal-header > span").textContent = this.busy ? "Wi-Fi" : "Settings";
	}

	/** Asks the server for the network now; then fills the settings row. */
	async refresh() {
		try {
			this.status = await getJSON("/wifi/status");
		} catch {
			this.status = null;
		}
		this.fillRow();
		if (this.modalEl.classList.contains("wifi-open")) this._renderList();
	}

	/** The section in the settings form (settings.js puts a .wifi-section there). */
	fillRow() {
		const sec = this.modalEl.querySelector(".settings-content .wifi-section");
		if (!sec) return;
		const s = this.status;
		if (!s || !s.available) {
			sec.innerHTML = "";
			this.onRow?.();
			return;
		}
		const now = s.ssid
			? `${esc(s.ssid)}<small>${s.signal} %${s.ip ? " · " + esc(s.ip) : ""}${s.local ? "" : " · Change it on the SynthPi's own screen"}</small>`
			: `Not Connected${s.local ? "" : "<small>Change it on the SynthPi's own screen</small>"}`;
		sec.innerHTML = `
			<section class="set-group">
				<h3 class="settings-section-label">Wi-Fi</h3>
				<div class="setting-row system-row wifi-row">
					<span class="set-name">${now}</span>
					${s.local ? `<span class="system-buttons"><button type="button" class="wifi-open-btn">Change …</button></span>` : ""}
				</div>
			</section>`;
		sec.querySelector(".wifi-open-btn")?.addEventListener("click", () => this.open());
		this.onRow?.();
	}

	open() {
		this.modalEl.classList.add("wifi-open");
		this.modalEl.querySelector(".modal-header > span").textContent = "Wi-Fi";
		this._showList();
		this.scan();
	}

	close() {
		if (this.busy) return;
		document.activeElement?.blur?.();
		this.modalEl.classList.remove("wifi-open");
		this.modalEl.querySelector(".modal-header > span").textContent = "Settings";
		this.refresh();
	}

	async scan() {
		if (this.scanning || this.busy) return;
		this.scanning = true;
		this.view.classList.add("scanning");
		this._renderList();
		try {
			const r = await getJSON("/wifi/scan");
			this.networks = r.ok ? r.networks : [];
			this.scanError = r.ok ? "" : r.reason;
		} catch (e) {
			this.networks = [];
			this.scanError = String(e);
		}
		this.scanning = false;
		this.view.classList.remove("scanning");
		await this.refresh(); // saved networks and the one in use, after the scan
	}

	_renderList() {
		const s = this.status || {};
		this.view.querySelector(".wifi-now").textContent = s.ssid ? `On ${s.ssid}` : "Not connected";
		const saved = s.saved || [];
		const savedSsids = new Set(saved.map((c) => c.ssid));
		const nets = this.networks;
		let html = "";
		if (nets === null || (this.scanning && !nets.length)) {
			html += `<div class="wifi-empty">Looking for networks …</div>`;
		} else if (!nets.length) {
			html += `<div class="wifi-empty">${this.scanError ? esc(this.scanError) : "No networks in reach."}</div>`;
		}
		for (const n of nets || []) {
			const secured = n.security && n.security !== "--";
			html += `
				<button type="button" class="wifi-net${n.inuse ? " inuse" : ""}" data-ssid="${esc(n.ssid)}" data-security="${esc(n.security || "")}">
					<span class="wifi-name">${esc(n.ssid)}</span>
					<small>${n.inuse ? "connected · " : savedSsids.has(n.ssid) ? "saved · " : ""}${secured ? esc(n.security) : "open"}</small>
					<span class="wifi-signal">${n.signal} %</span>
				</button>`;
		}
		html += `<button type="button" class="wifi-net wifi-other"><span class="wifi-name">Other Network …</span><small>a hidden network, by name</small></button>`;
		if (saved.length) {
			html += `<div class="settings-section-label">Saved Networks</div>`;
			for (const c of saved) {
				html += `
					<div class="setting-row system-row wifi-saved">
						<span>${esc(c.ssid || c.name)}${c.active ? " <small>connected</small>" : ""}</span>
						<span class="system-buttons"><button type="button" class="wifi-forget" data-uuid="${esc(c.uuid)}" data-ssid="${esc(c.ssid || c.name)}" data-active="${c.active ? 1 : 0}">Forget</button></span>
					</div>`;
			}
		}
		this.view.querySelector(".wifi-list").innerHTML = html;
	}

	async _listClick(e) {
		if (this.busy) return;
		const forget = e.target.closest(".wifi-forget");
		if (forget) {
			const active = forget.dataset.active === "1";
			const msg = `Forget ${forget.dataset.ssid}?` + (active
				? "\nThe SynthPi is on it now and leaves it; other devices then can't reach it over this network."
				: "\nIts password is deleted from the SynthPi.");
			if (!(await modal.ask(msg, "Forget"))) return;
			this.busy = true;
			try {
				const r = await getJSON(`/wifi/forget?uuid=${encodeURIComponent(forget.dataset.uuid)}`, { method: "POST", headers: HDR });
				if (!r.ok) await modal.ask(`Could not forget it: ${r.reason}`, "OK");
			} finally {
				this.busy = false;
			}
			this.scan();
			return;
		}
		const net = e.target.closest(".wifi-net");
		if (!net) return;
		if (net.classList.contains("wifi-other")) {
			this._showJoin(null, "");
		} else {
			this._showJoin(net.dataset.ssid, net.dataset.security);
		}
	}

	/** The join form, for a network from the list (ssid) or a hidden one (null). */
	_showJoin(ssid, security) {
		this.join = { ssid, security, hidden: ssid === null };
		const form = this.view.querySelector(".wifi-join");
		const open = ssid !== null && (!security || security === "--");
		form.querySelector(".wifi-join-title").textContent = ssid === null ? "Other Network" : ssid;
		form.querySelector(".wifi-ssid-row").hidden = ssid !== null;
		form.querySelector(".wifi-psk-row").hidden = open;
		form.querySelector(".wifi-show-row").hidden = open;
		form.querySelector(".wifi-open-hint").hidden = ssid !== null;
		this.ssidEl.value = ssid ?? "";
		this.pskEl.value = "";
		this.pskEl.type = "password";
		form.querySelector('[name="wifi-show"]').checked = false;
		this._msg("");
		form.hidden = false;
		this.view.querySelector(".wifi-list").hidden = true;
		this.view.querySelector(".wifi-bar").hidden = true;
		// the desktop types at once; the kiosk waits for a tap (the keyboard would cover the form)
		if (!isKiosk) (ssid === null ? this.ssidEl : this.pskEl).focus();
	}

	_showList() {
		if (this.busy) return;
		document.activeElement?.blur?.();
		this.view.querySelector(".wifi-join").hidden = true;
		this.view.querySelector(".wifi-list").hidden = false;
		this.view.querySelector(".wifi-bar").hidden = false;
		this._renderList();
	}

	_msg(text, kind = "") {
		const m = this.view.querySelector(".wifi-msg");
		m.textContent = text;
		m.className = `wifi-msg ${kind}`;
	}

	async _connect() {
		if (this.busy) return;
		const ssid = this.join.ssid ?? this.ssidEl.value.trim();
		const psk = this.pskEl.closest(".setting-row").hidden ? "" : this.pskEl.value;
		if (!ssid) return this._msg("Enter the network's name.", "error");
		if (psk && (psk.length < 8 || psk.length > 63) && !/^[0-9a-fA-F]{64}$/.test(psk)) {
			return this._msg("A WPA password has 8 to 63 characters.", "error");
		}
		document.activeElement?.blur?.();
		this.busy = true;
		this.view.classList.add("busy");
		this._msg(`Connecting to ${ssid} … this can take up to 45 seconds.`);
		let r;
		try {
			r = await getJSON("/wifi/connect", {
				method: "POST",
				headers: { ...HDR, "Content-Type": "application/json" },
				body: JSON.stringify({ ssid, psk, hidden: this.join.hidden, security: this.join.security || (psk ? "WPA2" : "") }),
			});
		} catch (e) {
			r = { ok: false, reason: String(e) };
		}
		this.busy = false;
		this.view.classList.remove("busy");
		if (r.ok) {
			this.pskEl.value = "";
			this._showList();
			this.scan();
		} else {
			this._msg(`Not connected: ${r.reason}. The SynthPi stays on the network it had.`, "error");
		}
	}
}

function esc(str) {
	return String(str)
		.replace(/&/g, "&amp;")
		.replace(/"/g, "&quot;")
		.replace(/</g, "&lt;")
		.replace(/>/g, "&gt;");
}
