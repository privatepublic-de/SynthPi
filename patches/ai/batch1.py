# Bank batch 1 (Claude, 2026-12-04), built by tools/ai_patches.py --set batch1.
#
# patches/BRIEF.md: the old keepers (seeds) and the standards. Standards are
# common ground: the plain, playable classic plus one twist. Includes the
# three wishes from the brief review: a Mk1-style tine e-piano, an upright
# piano that tries hard and slightly fails, a jazz drawbar organ with a fake
# rotary. The engine is frozen (2026-12-04): no feature creep.
#
# Same helpers as recipes.py / wild.py, plus pool(id) for the seeds.

def lfo1(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/1/rate": lfo_hz(rate), "/mod/1/type": lfo_shape(shape), "/mod/1/amount": amount,
            "/mod/1/reset": on(reset)}


def lfo2(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/2/rate": lfo_hz(rate), "/mod/2/type": lfo_shape(shape), "/mod/2/amount": amount,
            "/mod/2/reset": on(reset)}


def plus_hz(f):
    """LFO rate modulation: linear, +500 Hz at full depth"""
    return xc(f / 500.0)


def seed(cid, *tweaks):
    """a kept candidate as it sounds, with tweaks on top (levelled afterwards)"""
    out = pool(cid)
    for t in tweaks:
        out.update(t)
    return out


def Seed(name, tags, hint, shows, cid, *tweaks):
    return {"name": name, "tags": tags, "hint": hint, "showcases": shows, "params": seed(cid, *tweaks)}


PATCHES = [
    # ------------------------------------------------------------ SEEDS
    # Kept in the first triage. Re-voiced lightly: they keep their sound,
    # they get the bank's level and velocity.
    Seed("Dented Bell", ["Bell", "Synth"], "single notes and slow melodies; the wheel deepens the slow drift",
         "ring-modulated sines two octaves apart, a long digital echo", "mk2-05-dented-bell",
         {"/amp/velocity": on()}),

    Seed("Tremopad", ["Pad", "Warm"], "slow chords; the wheel deepens the tremolo",
         "a ring-modulated triangle under deep chorus, envelope-swept filter", "mk2-39-tremopad"),

    Seed("Insectoids", ["FX", "Metallic"], "hold a note and let it talk; the wheel makes it chatter",
         "hard sync, S&H band-pass and width, a looping envelope on noise and OSC 2", "mk2-61-insectoids-talking",
         {"/amp/velocity": on(), "/mod/wheel/depth/lforate": xc(8 / 500)}),  # its wheel only nudged the LFO amount (.92 -> 1)

    # -------------------------------------------------------- STANDARDS
    P("Low Saw Bass", ["Bass", "Punchy"], "mono bass lines; hit harder to split the saw; the wheel opens it",
      "mono saw + sub on a ladder; velocity pulls the double saw apart (Shape)", "blep",
      blep("saw", "saw", mix=0.3, fine=7, sub=0.35),
      {"/osc/mono": on(), "/osc/gliderate": x(0.03), "/mod/vel/depth/pw/1": xc(0.25)},
      filter1("lp24", 420, 0.3, env=2400, d=260, s=0.15, r=150, vel=True, key=0.4, drive=0.3),
      {"/mod/wheel/depth/filter/1": fenv(1500)},
      amp(2, 600, -4, 150),
      fx(drive=0.1)),

    P("Solo Lead", ["Lead", "Bright", "Expressive"], "mono melodies; pressure adds vibrato, the wheel growls into sync",
      "glide lead; OSC 2 synced at unison, so it only growls when the wheel lifts it", "blep",
      blep("saw", "pulse", mix=0.35, pw2=0.5, fine=7),  # review: a little less gritty (square, less of it)
      {"/osc/2/sync": on(), "/osc/mono": on(), "/osc/gliderate": x(0.05)},
      {"/mod/1/rate": lfo_hz(5.2), "/mod/1/type": lfo_shape("sine"), "/mod/1/amount": 0.0,
       "/mod/1/depth/pitch": vib(0.3), "/mod/press/depth/lfoamt": xc(1.0)},
      {"/mod/wheel/depth/pitch/2": xc(0.6), "/mod/press/depth/pitch/2": xc(0.3)},
      filter1("lp24", 1800, 0.15, env=1800, d=500, s=0.4, vel=True),
      amp(3, 400, -1, 200),
      fx(chorus=0.1, reverb=0.15, delay=0.08, feedback=0.2, time=380)),  # review: too much delay

    P("Brass Section", ["Brass", "Warm", "Punchy"], "chords and stabs, velocity for bite; the wheel growls",
      "two saws, a filter envelope that bites with velocity, a pitch scoop", "blep",
      blep("saw", "saw", mix=0.5, fine=9),
      filter1("lp24", 900, 0.15, env=4200, a=60, d=600, s=0.35, r=250, vel=True),
      env1(0, 60, 0, 60), {"/mod/env/depth/pitch": xc(-0.04)},
      {"/mod/1/rate": lfo_hz(25), "/mod/1/type": lfo_shape("sine"), "/mod/1/amount": 0.0,
       "/mod/1/depth/filter/1": xc(0.3), "/mod/wheel/depth/lfoamt": xc(1.0)},
      amp(40, 500, -2, 250),
      fx(chorus=0.2, reverb=0.25)),

    P("String Machine", ["Strings", "Pad", "Warm"], "slow chords; the wheel brightens",
      "skewed triangles (Shape) phasing slowly against each other under an ensemble chorus", "blep",
      blep("tri", "tri", mix=0.5, pw1=0.3, pw2=0.7, fine=6),
      lfo2(0.25, "sine"), {"/mod/2/depth/pw/1": xc(0.06), "/mod/2/depth/pw/2": xc(-0.06)},  # review: less phasing
      filter1("lp12", 4500, 0.05),
      {"/mod/wheel/depth/filter/1": fenv(4000)},
      amp(350, 1500, -2, 1400, vel=False),
      fx(chorus=0.6, reverb=0.35)),

    # wish: a decent Mk1-style tine e-piano
    P("Stage Tines", ["Keys", "Warm", "Expressive"], "ballads and comping; play hard for the bark; the wheel adds tremolo",
      "a sine whose Shape bends with velocity and decays (the bark), a short tine ping from OSC 2", "blep",
      # review: too plucky and bell-like, more mellow. A gentler bark, the tine
      # ping an octave up and quieter, a darker filter, a softer start
      blep("sine", "sine", mix=0.0, semi=12, fine=3),
      env1(0, 600, 0.15, 400, vel=True), {"/mod/env/depth/pw/1": c(0.25)},  # hard hits bend the sine, it settles
      env2(0, 90, 0, 80, vel=True), {"/mod/env/2/depth/osc2vol": xc(0.2)},   # the tine: OSC 2 an octave up, a blip
      filter1("lp12", 2200, 0.0, env=1000, d=900, s=0.3, vel=True, key=0.6),
      wheel_tremolo(0.4, 4.8),
      amp(5, 6000, None, 450),
      fx(drive=0.1, chorus=0.15, reverb=0.2)),

    # wish: an upright piano that tries hard to sound like one, and slightly fails.
    # review 3: "still sounds more like a guitar, not hammered". A plucked string
    # starts from a shaped displacement; a hammer is a short broadband knock that
    # loses its top fast, and a piano note has two decays (prompt sound and
    # aftersound, from strings that drift apart). Two takes to choose from:
    P("Upright Piano", ["Keys"], "play it like a piano; the wheel is the felt (moderator)",
      "A: a noise hammer, strings with a short and a long decay, a hammer flash on the filter, a knock", "exc",
      strings(excite1=0.8, damping1=0.55, decay1=4.0, position1=0.12,     # the prompt sound
              excite2=0.8, damping2=0.5, decay2=14.0, position2=0.14,     # the aftersound
              mix=0.5, fine=3),
      env2(0, 35, 0, 30, vel=True), {"/mod/env/2/depth/noise": xc(0.04)},  # the knock
      filter1("lp12", 1600, 0.0, env=3500, d=180, s=0.25, vel=True, key=0.6),
      {"/mod/wheel/depth/filter/1": fenv(-1300)},
      amp(1, 16000, None, 450),
      fx(reverb=0.3, bass=0.3, drive=0.2)),  # review 2: bass up and a tiny amount of drive

    # wish: a jazz drawbar organ, mostly the lower drawbars, fake rotary
    P("Jazz Organ", ["Organ", "Warm", "Dirty"], "comping and runs; the wheel speeds up the rotary",
      "drawbars 16' 5 1/3' 8' as sub + two sines, key click, two rotors at different speeds", "blep",
      blep("sine", "sine", mix=0.45, pw1=0.53, semi=7, sub=0.7, sub_square=False),  # 8', 5 1/3', 16'; a hint of tonewheel bend
      env2(0, 5, 0, 5), {"/mod/env/2/depth/noise": xc(0.04)},                         # key click (review: was too present)
      lfo1(0.8, "sine"), {"/mod/1/depth/pitch": vib(0.08), "/mod/1/depth/vol": xc(0.12)},  # horn
      lfo2(0.7, "sine"), {"/mod/2/depth/vol": xc(0.07)},                               # drum, slower
      {"/mod/wheel/depth/lforate": plus_hz(5.9), "/mod/wheel/depth/lfo2rate": plus_hz(5.3)},
      filter1("lp12", 5500, 0.0),
      amp(4, 50, 0, 40, vel=False),
      fx(drive=0.2, chorus=0.35, reverb=0.15)),

    P("Marimba", ["Perc", "Bell", "Warm"], "melodies and fast runs; the wheel stretches it into a gamelan",
      "a soft additive body with fast partial decay and a sine two octaves up; the wheel stretches the partials", "add",
      add(1, bright=0.3, wavedest="stretch", pwdest="bright"), add(2, bright=0.0),
      {"/osc/mix": 0.25, "/osc/2/tuning": semis(24), "/osc/add/decay": 0.4},
      # review: the wheel's stretch was barely audible: at Bright .3 there are hardly any
      # upper partials to stretch. The wheel now also brightens (pw column -> Bright)
      # and stretches up to k^1.35 (bells)
      {"/mod/wheel/depth/wave/1": xc(0.95), "/mod/wheel/depth/pw/1": xc(0.45), "/mod/vel/depth/wave/2": xc(0.3),
       "/mod/wheel/depth/vol": xc(-0.15)},  # the bright, stretched spectrum peaks higher: keep it below the clip
      amp(1, 1200, None, 300),
      fx(reverb=0.2)),

    P("Finger Bass", ["Bass", "Pluck", "Warm"], "bass lines, dig in for the thump; the wheel opens the tone",
      "a plucked exciter string with an octave below for weight, velocity on the filter", "exc",
      # review: too bright, almost a saw bass; fingered is mellow with more fundamental.
      # Sine-ish excitation, duller string plucked nearer the middle, darker filter
      strings(excite1=0.15, damping1=0.75, decay1=2.5, position1=0.25, mix=0.35, semi=-12),
      filter1("lp24", 700, 0.05, env=600, d=250, s=0.1, vel=True, key=0.5),
      {"/mod/wheel/depth/filter/1": fenv(2000)},
      amp(1, 3000, None, 120),
      fx(bass=0.3)),

    P("Steel Guitar", ["Pluck", "Bright"], "strummed chords and picking; the wheel slides up a whole tone",
      "two bright exciter strings an octave apart (12-string), picked near the bridge", "exc",
      # review 1: ring longer; review 3: duller after the pluck (more string damping,
      # a filter that closes after the attack)
      strings(excite1=0.55, damping1=0.3, decay1=9.0, position1=0.08,
              excite2=0.6, damping2=0.3, decay2=9.0, position2=0.1, mix=0.4, semi=12, fine=3),
      {"/mod/wheel/depth/pitch": vib(2)},
      filter1("lp12", 1500, 0.0, env=5000, d=250, s=0.05, vel=True, key=0.5),
      amp(1, 12000, None, 400),
      fx(chorus=0.25, reverb=0.25, delay=0.15, feedback=0.3, time=330)),

    # review 3: the second take on the upright (see Upright Piano); last, so the ids above stay
    P("Upright Piano B", ["Keys"], "play it like a piano; the wheel is the felt (moderator)",
      "B: a felt hammer (saw) on damped strings, darker, a honky-tonk detune, the knock", "exc",
      strings(excite1=0.5, damping1=0.6, decay1=5.0, position1=0.12,
              excite2=0.5, damping2=0.55, decay2=14.0, position2=0.13,
              mix=0.5, fine=7),
      env2(0, 35, 0, 30, vel=True), {"/mod/env/2/depth/noise": xc(0.04)},
      filter1("lp12", 1800, 0.0, env=6000, d=120, s=0.2, vel=True, key=0.6),
      {"/mod/wheel/depth/filter/1": fenv(-1500)},
      amp(1, 16000, None, 450),
      fx(reverb=0.3, bass=0.3, drive=0.2, chorus=0.1)),
]
