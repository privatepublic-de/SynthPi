# Factory bank source

One JSON file per factory patch: the normal patch JSON plus metadata the synth
ignores (`slot`, `status`, `hint`, `showcases`, `origin`). Edit them with the bank
editor, `tools/patches.py editor`; every change there regenerates the synth's
`src/main/resources/factory-patches.json` (or `tools/patches.py build --release`).
The slot plan and the house rules for sounds are in `../BRIEF.md`.
