// Banks and slots (patches/BANKING.md): how a slot is named, and the bank
// grid the patch browser and the save dialog share.
//
// A bank holds 128 slots; MIDI Bank Select numbers the banks 0-3 for the
// factory banks F1-F4 and 4-11 for the user banks U1-U8 (`midibank` in the
// server's lists). A slot is its program number, 0-127. Shown, slots count
// from 1, unless Settings' Program Numbers From 0 is on: then they are the
// raw program number. PresetHandler.slotName is the server's copy.
//
// The grid shows one page of 32 slots at a time, four columns of eight
// (1-8 down the first column), the same on the Pi and the desktop: a page
// fits the Pi's dialog without scrolling. Only the shown page is built.

import { socket } from "./socket.js";

export const FACTORY_BANKS = 4;
export const USER_BANKS = 8;
export const BANK_SLOTS = 128;
const PAGE = 32;
const PAGES = BANK_SLOTS / PAGE;

/** What a factory bank's pages hold (null: nothing yet), shown on their tabs
 * instead of the slot numbers. In step with GROUPS in tools/patches.py. */
const PAGE_NAMES = [
	["Keys", "Pluck", "Bell · Perc", "Organ · Init"],
	["Bass", "Lead", "Brass · Synth", null],
	["Pad", "Strings", "Voice", null],
	["Motion", "FX", null, null],
];

let fromZero = false;
const listeners = [];

/** Program Numbers From 0 changed (Settings, another browser): relabel. */
export function setFromZero(on) {
	on = !!on;
	if (on === fromZero) return;
	fromZero = on;
	for (const f of listeners) f();
}

export function onNumbering(f) {
	listeners.push(f);
}

socket.onCommand("/config/programfrom0", (_p, value) => setFromZero(value === "1"));

export function isUserBank(bank) {
	return bank >= FACTORY_BANKS && bank < FACTORY_BANKS + USER_BANKS;
}

/** "F1", "U3", or "Bank 13" for a Bank Select number no bank answers to. */
export function bankName(bank) {
	if (bank < FACTORY_BANKS) return `F${bank + 1}`;
	if (isUserBank(bank)) return `U${bank - FACTORY_BANKS + 1}`;
	return `Bank ${bank + 1}`;
}

export function slotNumber(slot) {
	return fromZero ? slot : slot + 1;
}

/** "U1·3" */
export function slotLabel(bank, slot) {
	return `${bankName(bank)}·${slotNumber(slot)}`;
}

/** "U1 3" from the server ("midibank slot"), or null for "-". */
export function parsePlace(value) {
	const m = /^(\d+) (\d+)$/.exec(value || "");
	return m ? { bank: +m[1], slot: +m[2] } : null;
}

/**
 * Bank tabs, page tabs and one page of slots.
 *   banks()               the banks to offer, as Bank Select numbers
 *   cell(btn, patch, at)  fills a slot's button (patch is null when empty);
 *                         `at` is {bank, slot}
 *   onShow()              optional: after a bank or page was drawn
 * show(bank, page) picks what is shown; setPatches(list) takes patches with
 * `midibank` and `slot`; mark(place) highlights one slot.
 */
export class BankGrid {
	constructor({ banks, cell, title, onShow }) {
		this.banks = banks;
		this.cell = cell;
		this.onShow = onShow || null;
		this.bySlot = new Map();
		this.bank = null;
		this.page = 0;
		this.marked = null;
		this.el = document.createElement("div");
		this.el.className = "bankview";
		this.tabs = document.createElement("div");
		this.tabs.className = "bank-tabs";
		this.tabs.setAttribute("role", "tablist");
		this.tabs.setAttribute("aria-label", title || "Banks");
		this.grid = document.createElement("div");
		this.grid.className = "bank-grid";
		this.el.append(this.tabs, this.grid);
		onNumbering(() => this.render());
	}

	setPatches(list) {
		this.bySlot = new Map();
		for (const p of list || []) {
			if (Number.isInteger(p.midibank) && Number.isInteger(p.slot)) {
				this.bySlot.set(p.midibank * BANK_SLOTS + p.slot, p);
			}
		}
		this.render();
	}

	patchAt(bank, slot) {
		return this.bySlot.get(bank * BANK_SLOTS + slot) || null;
	}

	/** Patches of one bank in slot order (previous / next). */
	patchesOf(bank) {
		const out = [];
		for (let s = 0; s < BANK_SLOTS; s++) {
			const p = this.patchAt(bank, s);
			if (p) out.push(p);
		}
		return out;
	}

	show(bank, page) {
		this.bank = bank;
		this.page = Math.max(0, Math.min(PAGES - 1, page));
		this.render();
	}

	/** Shows the page holding a slot. */
	showSlot(bank, slot) {
		this.show(bank, Math.floor(slot / PAGE));
	}

	mark(place) {
		this.marked = place;
		for (const b of this.grid.children) {
			b.classList.toggle("current", !!place && place.bank === this.bank && place.slot === +b.dataset.slot);
		}
	}

	render() {
		const banks = this.banks();
		if (!banks.includes(this.bank)) this.bank = banks[0];
		this.tabs.textContent = "";
		const tab = (text, on, title, onClick, cls) => {
			const b = document.createElement("button");
			b.type = "button";
			b.setAttribute("role", "tab");
			b.className = cls;
			b.textContent = text;
			b.title = title;
			b.classList.toggle("on", on);
			b.setAttribute("aria-selected", on ? "true" : "false");
			b.addEventListener("click", onClick);
			this.tabs.appendChild(b);
		};
		for (const bank of banks) {
			const n = this.patchesOf(bank).length;
			tab(bankName(bank), bank === this.bank,
				`${bank < FACTORY_BANKS ? "Factory" : "User"} bank ${bankName(bank)}: ${n} patch${n === 1 ? "" : "es"} (Bank Select ${bank})`,
				() => this.show(bank, bank === this.bank ? this.page : 0), "bank-tab" + (n === 0 ? " none" : ""));
		}
		for (let pg = 0; pg < PAGES; pg++) {
			const a = slotNumber(pg * PAGE), z = slotNumber(pg * PAGE + PAGE - 1);
			const name = PAGE_NAMES[this.bank]?.[pg];
			tab(name || `${a}–${z}`, pg === this.page, `${name ? `${name}: slots` : "Slots"} ${a} to ${z}`,
				() => this.show(this.bank, pg), "page-tab" + (pg === 0 ? " first" : ""));
		}
		this.grid.textContent = "";
		for (let i = 0; i < PAGE; i++) {
			const slot = this.page * PAGE + i;
			const p = this.patchAt(this.bank, slot);
			const b = document.createElement("button");
			b.type = "button";
			b.className = "slot-cell" + (p ? "" : " empty");
			b.dataset.slot = slot;
			const num = document.createElement("span");
			num.className = "sn";
			num.textContent = slotNumber(slot);
			const name = document.createElement("span");
			name.className = "pname";
			name.textContent = p ? p.name : "";
			b.append(num, name);
			this.cell(b, p, { bank: this.bank, slot });
			this.grid.appendChild(b);
		}
		this.mark(this.marked);
		if (this.onShow) this.onShow();
	}
}
