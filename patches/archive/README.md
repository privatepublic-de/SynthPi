# Patch archive

Read-only snapshots taken on 2026-12-02, before the factory bank rebuild (see [../PLAN.md](../PLAN.md) and [../inventory.md](../inventory.md)). Don't edit these files. New work goes to `patches/factory/`.

| File | Patches | Source |
|---|---|---|
| `factory-2026-12-02.json` | 61 | `src/main/resources/factory-patches.json` at `d5d07dc`: the bank as it shipped, format v1 (2016–17). Since commit `7d8ebdb`, 32 of its wavetable patches play Gap Saw instead of the removed "Basic analog" set |
| `factory-2016-09c7ed0.json` | 55 | The factory bank at `09c7ed0`. It is the only place that still has "EP: Another Rhodes" and "EP: Enother" |
| `mac-user-2026-12-02.json` | 18 | `~/synthpi/user-patches.json` on the Mac, format v1/v3 |
| `pi-user-2026-12-02.json` | 36 | `~/synthpi/user-patches.json` on the Pi: 35 MK2 patches converted to BLEP with the Pi-side drive fix, plus one test patch |
| `pi-recent-2026-12-02.json` | 1 | `~/synthpi/recent.json` on the Pi (last state, "Deep Sky", v4) |
| `mk2-factory.json` | 66 | `git show MK2:src/main/resources/factory-patches.json`. This is the MK2 format (`"p": [[index, value]]`), not converted; convert it with `raspi/tools/convert_mk2_patches.py` |

Already in the repo and not copied again:

- `raspi/legacy-backup/home-synthpi/mk2-user-patches.json` is the MK2 source of the Pi set.
- `raspi/legacy-backup/converted-user-patches.json` is the same set before the drive fix. The Pi's `~/synthpi/user-patches.json.before-drive-fix` is identical to it.
