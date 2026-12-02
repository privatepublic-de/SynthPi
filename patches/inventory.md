# Patch inventory (2026-12-02)

Generated from the files on the Mac, the Pi and in git. Mode is what the current loader picks after migration (checked through PresetHandler for the factory bank). "Also in" lists other sources with a patch of the same name.

| Source | Patches | Format version | Modes |
|---|---|---|---|
| factory | 61 | {1: 61} | {'EXC': 10, 'WT': 48, 'ADD': 3} |
| mac-user | 18 | {3: 13, 1: 5} | {'BLEP': 8, 'WT': 8, 'ADD': 1, 'EXC': 1} |
| pi-user | 36 | {3: 36} | {'BLEP': 35, 'EXC': 1} |
| pi-user-before-drive | 35 | {3: 35} | {'BLEP': 35} |
| legacy-converted | 35 | {3: 35} | {'BLEP': 35} |
| mk2-factory | 66 | {'mk2': 66} | {'?': 66} |
| mk2-user | 35 | {'mk2': 35} | {'?': 35} |

Redundant copies: pi-user-before-drive is identical to raspi/legacy-backup/converted-user-patches.json (35 of 35 same params); pi-user is that set after the Pi-side drive fix, plus one test patch. mk2-user is the MK2 source of both.

## Repo factory bank — src/main/resources/factory-patches.json

| Category | Mode | Ver | Date | Name | WT sets now | Also in |
|---|---|---|---|---|---|---|
| BASS | EXC | 1 | 2016-03-12 | Bass Guitar |  |  |
| BASS | WT | 1 | 2016-04-10 | Moogy Drone | Gap Saw/Gap Saw |  |
| BASS | WT | 1 | 2016-03-05 | That Bass | Gap Saw/Gap Saw |  |
| EFFECTS | WT | 1 | 2016-03-08 | Alien Sirens | Hollow/Gap Saw |  |
| EFFECTS | WT | 1 | 2016-02-21 | Engine Calibration | Gap Saw/Gap Saw |  |
| EFFECTS | WT | 1 | 2016-03-06 | Mayhem | Gap Saw/Gap Saw |  |
| EFFECTS | WT | 1 | 2016-04-10 | Space Moped | Gap Saw/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | EP: Electric Grand | FM/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | EP: Electric Piano | Gap Saw/Gap Saw |  |
| KEYS | WT | 1 | 2017-03-24 | EP: Lectric | Hollow/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | EP: Plastic Piano | Gap Saw/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | EP: Steel Pan Electric | Gap Saw/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | EP: Vacation Needed | Gap Saw/Gap Saw |  |
| KEYS | WT | 1 | 2016-03-12 | OR: Cheap | Gap Saw/FM |  |
| KEYS | WT | 1 | 2016-03-12 | OR: Church | Gap Saw/Gap Saw |  |
| KEYS | ADD | 1 | 2016-03-12 | OR: Little Jimmy |  | mac-user |
| KEYS | ADD | 1 | 2016-03-12 | OR: Rocky Organum |  |  |
| LEAD | WT | 1 | 2016-03-12 | Classic Sync | Gap Saw/Gap Saw |  |
| LEAD | WT | 1 | 2016-04-10 | HippyHoppy | Gap Saw/Gap Saw |  |
| LEAD | WT | 1 | 2016-03-12 | Soft Ana Lead | Gap Saw/Gap Saw |  |
| LEAD | WT | 1 | 2016-03-12 | Tender Lead | Gap Saw/Gap Saw |  |
| LEAD | WT | 1 | 2016-04-10 | Wah Lead | Gap Saw/Hollow |  |
| PAD | WT | 1 | 2016-03-12 | Brassy Pad | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-12 | Funny Flutter | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-08 | Greek | Gap Saw/Gap Saw | mac-user |
| PAD | WT | 1 | 2016-03-12 | Highpass Harmonics | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-06 | Icy Plain | Hollow/Vowels | mac-user |
| PAD | WT | 1 | 2016-03-12 | New Territory | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-12 | Nice Pad | FM/Vowels |  |
| PAD | WT | 1 | 2016-03-08 | Orch Swell | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-12 | Phase Pad | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-12 | Plucked Pad | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-12 | Ringmod Tremolo | Gap Saw/Gap Saw |  |
| PAD | ADD | 1 | 2016-03-12 | Scary Organ Pad |  |  |
| PAD | WT | 1 | 2016-03-13 | Spooky Hollow | Hollow/Gap Saw |  |
| PAD | WT | 1 | 2016-04-10 | String Machine | Gap Saw/Metal |  |
| PAD | WT | 1 | 2016-03-12 | Sweet and Hot | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-13 | Tremolonely | Metal/Gap Saw |  |
| PAD | WT | 1 | 2017-03-24 | Uncertain | Gap Saw/Gap Saw |  |
| PAD | WT | 1 | 2016-03-25 | Unstable Drops | Gap Saw/Gap Saw |  |
| PLUCKED | EXC | 1 | 2016-03-12 | Distorted |  |  |
| PLUCKED | EXC | 1 | 2017-03-24 | Distorted |  |  |
| PLUCKED | EXC | 1 | 2016-03-02 | Distorted 5th Guitar |  |  |
| PLUCKED | EXC | 1 | 2016-03-02 | Pluck It |  |  |
| PLUCKED | WT | 1 | 2016-03-12 | Pluck succinct | Hollow/FM |  |
| PLUCKED | EXC | 1 | 2016-03-12 | Resonant String |  |  |
| PLUCKED | EXC | 1 | 2016-03-12 | Steely Strings |  |  |
| PLUCKED | EXC | 1 | 2016-03-12 | Twirly Strings |  |  |
| PLUCKED | EXC | 1 | 2016-03-12 | Wah Guitar Dist |  |  |
| POLY | WT | 1 | 2016-03-12 | Analog Brass Section | Gap Saw/Gap Saw |  |
| POLY | WT | 1 | 2016-03-12 | Bella | Gap Saw/Gap Saw |  |
| POLY | WT | 1 | 2016-03-13 | Chip Tune (play arp) | Gap Saw/Gap Saw |  |
| POLY | WT | 1 | 2016-02-28 | Flutely | Gap Saw/Hollow | mk2-factory |
| POLY | WT | 1 | 2016-03-12 | Rhythmic Performance | Gap Saw/Gap Saw |  |
| POLY | WT | 1 | 2016-03-12 | Spacy Fours | Vowels/Keys | mac-user |
| POLY | EXC | 1 | 2016-03-11 | Synthetic Cello |  |  |
| POLY | WT | 1 | 2017-03-24 | Weird Octaver | Gap Saw/Gap Saw |  |
| VOX | WT | 1 | 2016-03-06 | Alien Radio Show | Gap Saw/Gap Saw |  |
| VOX | WT | 1 | 2016-03-12 | Low Aah | Vowels/Vowels |  |
| VOX | WT | 1 | 2016-03-26 | SciFi Voices | Gap Saw/Metal |  |
| VOX | WT | 1 | 2016-03-12 | Vocal Pad | Vowels/Vowels |  |

## Mac user patches — ~/synthpi/user-patches.json

| Category | Mode | Ver | Date | Name | WT sets now | Also in |
|---|---|---|---|---|---|---|
| BASS | BLEP | 3 | 2026-04-30 | Pluck Synth Bass |  |  |
| EFFECTS | BLEP | 3 | 2026-05-06 | Drops |  |  |
| KEYS | WT | 1 | 2025-01-11 | Disturbed |  |  |
| KEYS | WT | 3 | 2026-05-02 | EP Strong |  |  |
| KEYS | ADD | 3 | 2026-05-02 | OR: Little Jimmy |  | factory |
| PAD | BLEP | 3 | 2026-05-05 | Greek |  | factory |
| PAD | WT | 3 | 2026-05-05 | Icy Plain |  | factory |
| PERC | BLEP | 3 | 2026-05-05 | FM Bells |  |  |
| PERC | EXC | 1 | 2024-11-28 | scary strange noise |  |  |
| POLY | WT | 3 | 2026-05-08 | Movin OSCs |  |  |
| POLY | BLEP | 3 | 2026-05-05 | Simple Ana |  |  |
| POLY | WT | 1 | 2025-01-10 | Spacy Fours |  | factory |
| POLY | BLEP | 3 | 2026-04-30 | Two Filters Sing |  |  |
| POLY | BLEP | 3 | 2026-04-30 | scary strange noisex |  |  |
| VOX | BLEP | 3 | 2026-04-30 | Two BP |  |  |
| VOX | WT | 3 | 2026-05-02 | Vox Organ |  |  |
| WHATEVER | WT | 1 | 2024-11-28 | Delay Sync |  |  |
| WHATEVER | WT | 1 | 2025-01-11 | Interesting |  |  |

## Pi user patches — pi@synthpi.local:~/synthpi/user-patches.json

| Category | Mode | Ver | Date | Name | WT sets now | Also in |
|---|---|---|---|---|---|---|
| BASS | BLEP | 3 | 2023-01-07 | Deeper |  | legacy-converted, mk2-user, pi-user-before-drive |
| EFFECTS | BLEP | 3 | 2017-12-27 | Electric Mayhem |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | Broken Cable |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | Decent Piano |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | Distinct EP |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | E-Pianesque |  | legacy-converted, mk2-factory, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2018-12-01 | JuneKeys |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | Last Order |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2023-01-08 | Mellow EP |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2018-03-24 | Simple Keys |  | legacy-converted, mk2-factory, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2018-04-11 | Squared Keys |  | legacy-converted, mk2-user, pi-user-before-drive |
| KEYS | BLEP | 3 | 2018-01-17 | Synced Organ |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-08 | Deep Sky |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2018-02-07 | Dunno Where |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2017-12-20 | Espere |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2019-08-11 | Fat PWM |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-09 | Lost Land |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2018-02-17 | Majestic Waste |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2018-03-24 | Pluck Carpet |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-09 | Prophecy |  | legacy-converted, mk2-factory, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2017-11-17 | Satin |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-08 | Shimmer |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-09 | Sizzle Triangle |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-07 | Spooky |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2019-08-11 | String Pad Again |  | legacy-converted, mk2-user, pi-user-before-drive |
| PAD | BLEP | 3 | 2023-01-07 | Subtle FM |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2019-12-08 | Belle Bell |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2023-01-08 | Big Brass |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2018-03-24 | Brass Wow |  | legacy-converted, mk2-factory, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2018-01-18 | Melodic Delay |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2017-11-27 | Mighty Square |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2018-02-16 | Otherworldly |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2018-02-17 | Passing By |  | legacy-converted, mk2-user, pi-user-before-drive |
| POLY | BLEP | 3 | 2019-08-14 | Sonorous Bell |  | legacy-converted, mk2-user, pi-user-before-drive |
| WHATEVER | BLEP | 3 | 2017-10-31 | Hollow Sweep |  | legacy-converted, mk2-user, pi-user-before-drive |
| WHATEVER | EXC | 3 | 2026-11-28 | strange scary pad test Save |  |  |

## MK2 branch factory bank — git show MK2:src/main/resources/factory-patches.json (not converted)

| Category | Mode | Ver | Date | Name | WT sets now | Also in |
|---|---|---|---|---|---|---|
| BASS | ? | mk2 | 2017-06-04 | Breadnbutter |  |  |
| FX | ? | mk2 | 2017-06-11 | Insectoids Talking |  |  |
| FX | ? | mk2 | 2017-10-29 | Into Da Vortex |  |  |
| FX | ? | mk2 | 2017-10-29 | Sieverts |  |  |
| FX | ? | mk2 | 2017-10-28 | Sizzle |  |  |
| KEYS | ? | mk2 | 2017-09-13 | Chiesa |  |  |
| KEYS | ? | mk2 | 2017-06-03 | E-Keys |  |  |
| KEYS | ? | mk2 | 2017-06-03 | E-Pianesque |  | legacy-converted, mk2-user, pi-user, pi-user-before-drive |
| KEYS | ? | mk2 | 2017-06-03 | Echo Organ |  |  |
| KEYS | ? | mk2 | 2017-07-03 | Funkeys |  |  |
| KEYS | ? | mk2 | 2017-06-11 | Harmtremo |  |  |
| KEYS | ? | mk2 | 2017-06-03 | Organ Low |  |  |
| KEYS | ? | mk2 | 2017-06-03 | Organy |  |  |
| KEYS | ? | mk2 | 2017-06-03 | Piane |  |  |
| KEYS | ? | mk2 | 2017-06-03 | Simple Keys |  | legacy-converted, mk2-user, pi-user, pi-user-before-drive |
| KEYS | ? | mk2 | 2017-09-16 | SinE |  |  |
| KEYS | ? | mk2 | 2017-09-27 | Talky Fuzz |  |  |
| KEYS | ? | mk2 | 2017-06-11 | Windy Piano |  |  |
| LEAD | ? | mk2 | 2017-10-29 | DTMF |  |  |
| LEAD | ? | mk2 | 2017-07-11 | Flutely |  | factory |
| LEAD | ? | mk2 | 2017-09-28 | MMGSLW |  |  |
| LEAD | ? | mk2 | 2017-06-03 | Sole Saw |  |  |
| LEAD | ? | mk2 | 2017-06-03 | Sync Scream |  |  |
| LEAD | ? | mk2 | 2017-06-03 | Theremin Again |  |  |
| MISC | ? | mk2 | 2017-10-29 | Much Reso |  |  |
| PAD | ? | mk2 | 2017-06-03 | Bellpad |  |  |
| PAD | ? | mk2 | 2017-06-03 | Broad |  |  |
| PAD | ? | mk2 | 2017-06-03 | Harmoshifting |  |  |
| PAD | ? | mk2 | 2017-06-03 | Heavy |  |  |
| PAD | ? | mk2 | 2017-10-09 | Holdring |  |  |
| PAD | ? | mk2 | 2017-06-03 | Hollow |  |  |
| PAD | ? | mk2 | 2017-06-03 | Just Pulsewdth |  |  |
| PAD | ? | mk2 | 2017-06-08 | Mysterious |  |  |
| PAD | ? | mk2 | 2017-10-12 | Octaver |  |  |
| PAD | ? | mk2 | 2017-09-19 | Pass It Higher |  |  |
| PAD | ? | mk2 | 2017-06-03 | Phalanx |  |  |
| PAD | ? | mk2 | 2017-10-09 | Prophecy |  | legacy-converted, mk2-user, pi-user, pi-user-before-drive |
| PAD | ? | mk2 | 2017-06-03 | Skinny |  |  |
| PAD | ? | mk2 | 2017-06-03 | Slam Brakes |  |  |
| PAD | ? | mk2 | 2017-06-03 | Sobby |  |  |
| PAD | ? | mk2 | 2017-06-11 | String Phase |  |  |
| PAD | ? | mk2 | 2017-06-16 | Synced Pad |  |  |
| PAD | ? | mk2 | 2017-06-03 | Tremopad |  |  |
| PAD | ? | mk2 | 2017-06-03 | Unstable |  |  |
| POLY | ? | mk2 | 2017-06-03 | Aftermath |  |  |
| POLY | ? | mk2 | 2017-06-05 | Astral Belly |  |  |
| POLY | ? | mk2 | 2017-06-11 | Brass Wow |  | legacy-converted, mk2-user, pi-user, pi-user-before-drive |
| POLY | ? | mk2 | 2017-06-03 | Classy Brassy |  |  |
| POLY | ? | mk2 | 2017-06-17 | Curious Spheres |  |  |
| POLY | ? | mk2 | 2017-10-15 | Dented Bell |  |  |
| POLY | ? | mk2 | 2017-10-18 | Dirty Resonance |  |  |
| POLY | ? | mk2 | 2017-06-11 | Drifting Background |  |  |
| POLY | ? | mk2 | 2017-08-20 | Falling 2nd |  |  |
| POLY | ? | mk2 | 2017-06-03 | Followed |  |  |
| POLY | ? | mk2 | 2017-06-03 | Hardpop |  |  |
| POLY | ? | mk2 | 2017-06-03 | June |  |  |
| POLY | ? | mk2 | 2017-06-03 | Mellow Pluck |  |  |
| POLY | ? | mk2 | 2017-06-11 | Pingeling |  |  |
| POLY | ? | mk2 | 2017-09-28 | Pure Pulse |  |  |
| POLY | ? | mk2 | 2017-06-11 | Release Me |  |  |
| POLY | ? | mk2 | 2017-10-09 | Short String |  |  |
| POLY | ? | mk2 | 2017-08-24 | Sining |  |  |
| POLY | ? | mk2 | 2017-10-29 | Something Broken |  |  |
| POLY | ? | mk2 | 2017-06-03 | Spook |  |  |
| POLY | ? | mk2 | 2017-10-07 | Squelchy Bubbles |  |  |
| POLY | ? | mk2 | 2017-06-11 | Voltage |  |  |

