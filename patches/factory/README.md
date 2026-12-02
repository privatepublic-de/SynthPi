# Factory bank source

One JSON file per factory patch: the normal patch JSON plus metadata the synth
ignores (`slot`, `status`, `hint`, `showcases`, `origin`). Edit the sounds on
the synth and bring them in with `tools/patches.py pull`; the synth's
`src/main/resources/factory-patches.json` is generated from these files by
`tools/patches.py build --release`. See `../PLAN.md` section 4.
