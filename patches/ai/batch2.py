# Bank batch 2 (Claude, 2026-12-04), built by tools/ai_patches.py --set batch2.
#
# patches/BRIEF.md: the new Space and Strange ideas for the three engines that
# are short of their 8 (Wavetable, Additive, Exciter). The BLEP and seed ideas
# of those territories follow with Dirt and Motion in batch 3.
#
# House rules from the reviews so far: the wheel audibly takes a patch further;
# dirt a notch below the extreme; motion drifts rather than loops fast;
# effects never swamp a playable lead; an instrument name keeps its promise.
#
# Same helpers as recipes.py / wild.py / batch1.py. New patches go at the END.

def lfo1(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/1/rate": lfo_hz(rate), "/mod/1/type": lfo_shape(shape), "/mod/1/amount": amount,
            "/mod/1/reset": on(reset)}


def lfo2(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/2/rate": lfo_hz(rate), "/mod/2/type": lfo_shape(shape), "/mod/2/amount": amount,
            "/mod/2/reset": on(reset)}


def plus_hz(f):
    """LFO rate modulation: linear, +500 Hz at full depth"""
    return xc(f / 500.0)


KEYS_EP1, KEYS_EP2, KEYS_EP3 = 1 / 9, 3 / 9, 4 / 9   # e-piano frames of the keys set (organ at 0 and 1, clavinets between)


PATCHES = [
    # ------------------------------------------------------------- SPACE
    P("Ice Cave", ["Pad", "Airy", "Evolving", "Slow"],
      "hold chords and let the cave answer; the wheel makes the ice glint, faster and brighter",
      "the hollow set scanned slowly in opposite directions, ping-pong delay into a cold reverb", "wt",
      wt("hollow", 0.2, "hollow", 0.7, mix=0.4, semi=12, fine=5),
      lfo2(0.06, "tri"), {"/mod/2/depth/wave/1": xc(0.5), "/mod/2/depth/wave/2": xc(-0.4)},
      {"/mod/wheel/depth/lfo2rate": plus_hz(4), "/mod/wheel/depth/filter/1": fenv(5000)},
      filter1("lp12", 6000, 0.1),
      amp(900, 3000, -3, 5000, vel=False),
      fx(chorus=0.2, reverb=0.85, delay=0.4, feedback=0.55, time=500, time_r=750, digital=True)),

    P("Starfield", ["Bell", "Pluck", "Airy", "Bright"],
      "high single notes and sparse chords; the wheel turns it to the twelfth and thins it to dust",
      "noise-excited strings plucked at the very end, each note excited differently (S&H), a twelfth above, a huge tail", "exc",
      strings(excite1=1.0, damping1=0.05, decay1=6.0, position1=0.03,
              excite2=0.95, damping2=0.08, decay2=8.0, position2=0.05, mix=0.3, semi=19),
      lfo1(6, "sh"), {"/mod/1/depth/wave/1": xc(0.3)},
      {"/mod/wheel/depth/osc2vol": xc(0.65), "/mod/wheel/depth/filter/1": fenv(3500)},
      filter1("hp", 400, 0.1, vel=True),
      amp(1, 8000, None, 4000),
      fx(reverb=0.95, delay=0.45, feedback=0.65, time=333, time_r=500, digital=True)),

    P("Whale Song", ["Voice", "FX", "Airy", "Slow"],
      "slow mono phrases with big leaps; the wheel makes it drift further, pressure opens the mouth",
      "a mono additive formant voice gliding slowly, rising into each note and closing as it is held, drifting, in an ocean of reverb", "add",
      add(1, bright=0.45, formant=0.35, focus=0.7, wavedest="formant"),
      {"/osc/mix": 0.0, "/osc/mono": on(), "/osc/gliderate": x(0.2), "/osc/noiselevel": x(0.01)},
      env1(400, 1500, 0, 400), {"/mod/env/depth/pitch": xc(-0.1)},
      lfo2(0.12, "sine", amount=0.15), {"/mod/2/depth/pitch": vib(1.5), "/mod/2/depth/wave/1": xc(0.5)},
      {"/mod/wheel/depth/lfo2amt": xc(0.85), "/mod/wheel/depth/lfo2rate": plus_hz(0.3),
       "/mod/press/depth/wave/1": xc(0.3)},
      filter1("lp12", 900, 0.1, env=3500, a=400, d=2500, s=0.15),
      amp(600, 3000, -2, 4000, vel=False),
      fx(chorus=0.3, reverb=1.0, delay=0.3, feedback=0.6, time=600)),

    P("Tape Memory", ["Keys", "Evolving", "Warm"],
      "slow chords with space between them; the wheel bends the echoes, doubles the wow and wears the tape dull",
      "e-piano frames into a tape echo near the edge, its time wandering at two rates", "wt",
      wt("keys", KEYS_EP1, "keys", KEYS_EP3, mix=0.3, fine=4),
      lfo1(0.3, "sine", amount=0.5), {"/mod/1/depth/delaytime": xc(0.3), "/mod/1/depth/pitch": vib(0.12)},
      lfo2(0.07, "sine"), {"/mod/2/depth/delaytime": xc(0.1)},
      {"/mod/wheel/depth/delaytime": xc(0.6), "/mod/wheel/depth/lfoamt": xc(0.5),
       "/mod/wheel/depth/filter/1": fenv(-1800)},
      filter1("lp12", 3000, 0.0, env=1500, d=600, s=0.3, vel=True),
      amp(2, 3000, -18, 800),
      fx(reverb=0.3, delay=0.28, feedback=0.72, time=420)),

    P("Bowed Glass", ["Strings", "Pad", "Airy", "Slow"],
      "long chords; the wheel brightens the glass and lifts the octave",
      "exciter strings that never decay under a slow swell, so no pluck is heard; a slow filter drift and chorus", "exc",
      strings(excite1=0.95, damping1=0.2, position1=0.3,
              excite2=0.9, damping2=0.1, position2=0.41, mix=0.5, semi=12, fine=6),
      lfo2(0.15, "sine"), {"/mod/2/depth/filter/1": xc(0.3)},
      {"/mod/wheel/depth/filter/1": fenv(9000), "/mod/wheel/depth/osc2vol": xc(0.4)},
      filter1("lp12", 4000, 0.15),
      amp(1500, 3000, -2, 4000, vel=False),
      fx(chorus=0.5, reverb=0.8, delay=0.25, feedback=0.5, time=700, time_r=1050, digital=True)),

    P("Aurora", ["Pad", "Bright", "Airy", "Evolving"],
      "wide chords, held; it dawns slowly; the wheel speeds up the curtains, hollows and brightens them",
      "two bright shimmering additive oscillators, combs sweeping in opposite directions, spread wide", "add",
      add(1, bright=0.8, comb=0.3, stretch=0.1, wavedest="comb"),
      add(2, bright=0.75, oddeven=0.4, comb=0.5, wavedest="comb"),
      {"/osc/mix": 0.45, "/osc/2/tuning": semis(12), "/osc/2/tuning/fine": cents(7), "/osc/add/shimmer": 0.9},
      lfo2(0.05, "sine"), {"/mod/2/depth/wave/1": xc(0.6), "/mod/2/depth/wave/2": xc(-0.6)},
      {"/mod/wheel/depth/lfo2rate": plus_hz(3), "/mod/wheel/depth/pw/1": xc(-0.5),
       "/mod/wheel/depth/filter/1": fenv(5000)},
      filter1("lp12", 2500, 0.0, env=5500, a=2500, s=1.0, r=5000),
      amp(1200, 3000, -2, 5000, vel=False),
      fx(chorus=0.4, reverb=0.75, delay=0.3, feedback=0.5, time=450, time_r=675, digital=True, spread=0.6)),

    # ----------------------------------------------------------- STRANGE
    P("Ghost Harmonium", ["Organ", "Hollow", "Evolving"],
      "slow chords; the wheel makes the reeds beat and the bellows pump faster",
      "hollow reeds a hair apart beating slowly, a bellows that pumps unevenly, a nasal band-pass", "wt",
      wt("hollow", 0.45, mix=0.5, fine=4),
      {"/osc/noiselevel": x(0.02)},
      lfo2(0.4, "sine"), {"/mod/2/depth/vol": xc(0.15)},
      lfo1(0.07, "sine"), {"/mod/1/depth/lfo2rate": plus_hz(0.3)},
      {"/mod/wheel/depth/pitch/2": xc(0.02), "/mod/wheel/depth/lfo2rate": plus_hz(2.5)},
      filter1("bp", 900, 0.3, key=0.6), filter2("hp", 250, 0.0),
      amp(80, 300, -1, 300, vel=False),
      fx(chorus=0.15, reverb=0.45)),

    P("Prepared Harp", ["Pluck", "Perc", "Metallic"],
      "arpeggios and rhythms; every note comes out a little different; the wheel brings in the bright buzz",
      "a muted string plucked at the very end against an open one in the middle a semitone off, random excitation", "exc",
      strings(excite1=0.6, damping1=0.8, decay1=1.0, position1=0.04,
              excite2=0.3, damping2=0.1, decay2=3.0, position2=0.49, mix=0.45, semi=-1, fine=30),
      lfo1(5, "sh"), {"/mod/1/depth/wave/1": xc(0.5)},
      {"/mod/wheel/depth/osc2vol": xc(0.55), "/mod/wheel/depth/filter/1": fenv(4500),
       "/mod/wheel/depth/vol": xc(-0.45)},
      filter1("lp12", 3000, 0.35, env=2500, d=150, vel=True),
      amp(1, 1500, None, 200),
      fx(drive=0.5, reverb=0.25, delay=0.07, feedback=0.2, time=250)),

    P("Underwater Piano", ["Keys", "Dark", "Evolving"],
      "chords and slow melodies; the wheel brings it up to the surface",
      "e-piano frames under a slowly sweeping resonant low-pass, every voice wobbling on its own, deep chorus", "wt",
      wt("keys", KEYS_EP2, "keys", KEYS_EP3, mix=0.4, fine=9),
      filter1("lp24", 600, 0.35),
      lfo2(0.09, "sine"), {"/mod/2/depth/filter/1": xc(0.6)},
      lfo1(0.7, "sine"), {"/mod/1/depth/pitch": vib(0.15)},
      {"/mod/wheel/depth/filter/1": fenv(4000), "/mod/wheel/depth/vol": xc(-0.35)},
      amp(3, 4000, -14, 1200),
      fx(chorus=0.8, reverb=0.55, delay=0.25, feedback=0.45, time=500)),

    P("Singing Saw", ["Lead", "Expressive"],
      "slow mono melodies, legato; the vibrato grows by itself, pressure deepens it, the wheel makes it sing harder",
      "an almost pure additive sine, mono with a slow glide, vibrato fading in (additive, not exciter: legato re-plucks the exciter's string)", "add",
      add(1, bright=0.15, wavedest="bright"),
      {"/osc/mix": 0.0, "/osc/mono": on(), "/osc/gliderate": x(0.12)},
      lfo1(5.5, "sine", amount=0.0), {"/mod/1/depth/pitch": vib(0.35)},
      env1(900, 10, 1.0, 300), {"/mod/env/depth/lfoamt": xc(0.7), "/mod/press/depth/lfoamt": xc(0.5)},
      {"/mod/wheel/depth/wave/1": xc(0.35), "/mod/wheel/depth/lfoamt": xc(0.6)},
      amp(300, 3000, -3, 1200),
      fx(reverb=0.6, delay=0.2, feedback=0.4, time=450)),

    P("Alien Brass", ["Brass", "Metallic", "Expressive"],
      "stabs and swells, velocity for the blat; the wheel adds vibrato, brightens and bends the partials further",
      "an additive brass envelope on brightness, the partials stretching on the attack and settling, a pitch scoop", "add",
      add(1, bright=0.5, stretch=0.3, wavedest="bright", pwdest="stretch"),
      {"/osc/mix": 0.0},
      env1(60, 500, 0.4, 300, vel=True), {"/mod/env/depth/wave": xc(0.4), "/mod/env/depth/pitch": xc(-0.05)},
      env2(30, 700, 0, 300), {"/mod/env/2/depth/pw/1": c(0.4)},
      wheel_vibrato(0.6, 6), {"/mod/wheel/depth/pw/1": xc(0.35), "/mod/wheel/depth/wave/1": xc(0.25),
                             "/mod/wheel/depth/vol": xc(0.6)},
      filter1("lp24", 3000, 0.1, env=2000, d=400, s=0.4, vel=True),
      amp(80, 600, -2, 300),
      fx(drive=0.15, chorus=0.2, reverb=0.35)),

    P("Sunken Bells", ["Bell", "Dark", "Slow"],
      "single notes, far apart; they sink as they ring; the wheel sinks them a whole tone deeper and darker",
      "bright struck strings a fifth apart whose pitch sinks over seconds, under a dark tape echo", "exc",
      strings(excite1=0.6, damping1=0.1, decay1=6.0, position1=0.07,
              excite2=0.55, damping2=0.12, decay2=5.0, position2=0.09, mix=0.4, semi=7),
      env2(0, 6000, 0, 3000), {"/mod/env/2/depth/pitch": xc(0.08)},
      {"/mod/wheel/depth/filter/1": fenv(-2000), "/mod/wheel/depth/pitch": vib(-2),
       "/mod/wheel/depth/delaytime": xc(0.4)},
      filter1("lp12", 2800, 0.1),
      amp(1, 9000, None, 3000),
      fx(reverb=0.6, delay=0.3, feedback=0.55, time=800)),
]
