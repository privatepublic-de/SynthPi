# "Go wild" pilot (Claude, 2026-12-04), built by tools/ai_patches.py --set wild.
#
# Twelve patches, three per territory: Space, Dirt, Motion, Strange. Written
# against the drafts' lesson (too tame): extreme ranges on purpose, effects as
# part of the sound, modulation you can hear, and the wheel always pushes the
# patch further rather than adding polite vibrato.
#
# Same helpers as recipes.py (base, blep, wt, add, strings, filter1, amp, env1,
# env2, fx, P, ...) and the unit helpers of tools/ai_patches.py.

def lfo1(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/1/rate": lfo_hz(rate), "/mod/1/type": lfo_shape(shape), "/mod/1/amount": amount,
            "/mod/1/reset": on(reset)}


def lfo2(rate, shape="sine", amount=1.0, reset=False):
    return {"/mod/2/rate": lfo_hz(rate), "/mod/2/type": lfo_shape(shape), "/mod/2/amount": amount,
            "/mod/2/reset": on(reset)}


def plus_hz(f):
    """LFO rate modulation: linear, +500 Hz at full depth"""
    return xc(f / 500.0)


PATCHES = [
    # ------------------------------------------------------------- SPACE
    P("Cathedral Ghost", ["Voice", "Pad", "Airy", "Evolving"],
      "hold chords for long; the wheel lets the ghosts breathe faster",
      "additive formants a fifth apart drifting against each other, huge digital space", "add",
      add(1, bright=0.55, oddeven=-0.2, formant=0.45, focus=0.65, wavedest="formant", pwdest="focus"),
      add(2, bright=0.5, formant=0.6, focus=0.6, wavedest="formant"),
      {"/osc/mix": 0.45, "/osc/2/tuning": semis(7), "/osc/2/tuning/fine": cents(8),
       "/osc/add/shimmer": 0.5, "/osc/noiselevel": x(0.015)},
      lfo2(0.09, "sine"), {"/mod/2/depth/wave/1": xc(0.25), "/mod/2/depth/wave/2": xc(-0.25)},
      wheel_vibrato(0.15, 4.8),
      {"/mod/wheel/depth/lfo2rate": plus_hz(2.5), "/mod/wheel/depth/noise": xc(0.06)},
      filter1("lp12", 5500, 0.1),
      amp(1800, 3000, -3, 6000, vel=False),
      fx(chorus=0.3, reverb=0.9, delay=0.35, feedback=0.6, time=750, time_r=1125, digital=True)),

    P("Frozen Lake", ["FX", "Pad", "Airy", "Evolving"],
      "single plucked notes, let them ring into each other; the wheel bends the echoes",
      "exciter strings that never stop ringing, tape echo with wow, a wall of reverb", "exc",
      strings(excite1=0.9, damping1=0.15, position1=0.11,
              excite2=0.7, damping2=0.25, mix=0.45, semi=12, fine=7),
      lfo1(0.25, "sine"), {"/mod/1/depth/delaytime": xc(0.15)},
      {"/mod/wheel/depth/delaytime": xc(0.7)},
      filter1("lp12", 3500, 0.15, vel=True, env=3000, d=600),
      lfo2(0.07, "tri"), {"/mod/2/depth/filter/1": xc(0.4)},
      amp(2, 3000, 0, 7000),
      fx(chorus=0.4, reverb=0.95, delay=0.5, feedback=0.78, time=900)),

    P("Event Horizon", ["Pad", "Bass", "Dark", "Slow"],
      "low notes and fifths, held; the wheel opens the abyss",
      "double saw (Shape) phasing under an LFO, a resonant ladder swept over a minute", "blep",
      blep("saw", "saw", mix=0.5, semi=-12, fine=14, sub=0.3),
      lfo1(0.15, "tri"), {"/mod/1/depth/pw/1": xc(0.35), "/mod/1/depth/pw/2": xc(-0.35)},
      filter1("lp24", 600, 0.72, drive=0.5, key=0.5),
      lfo2(0.05, "sine"), {"/mod/2/depth/filter/1": xc(0.85)},
      {"/mod/wheel/depth/filter/1": fenv(2500)},
      amp(2500, 4000, 0, 9000, vel=False),
      fx(reverb=1.0, delay=0.3, feedback=0.85, time=1333, time_r=2000, digital=True, bass=0.4, drive=0.2)),

    # -------------------------------------------------------------- DIRT
    P("Rust Engine", ["Bass", "Lead", "Dirty", "Metallic"],
      "mono riffs low down, dig in with velocity; the wheel sweeps the ring modulator",
      "ring mod at a non-integer ratio, overdriven ladder, octave zap", "blep",
      blep("pulse", "saw", mix=0.5, pw1=0.18, pw2=0.8),
      {"/osc/2/am": ring(1.41), "/osc/mono": on(), "/osc/gliderate": x(0.05)},
      env1(0, 90, 0, 90), {"/mod/env/depth/pitch": xc(0.6)},
      filter1("lp24", 1100, 0.65, env=3000, d=220, s=0.3, r=120, vel=True, drive=0.85),
      lfo2(0.7, "tri"), {"/mod/2/depth/ring": xc(0.12)},
      {"/mod/wheel/depth/ring": xc(0.5)},
      amp(1, 500, -6, 120),
      fx(drive=0.65, bass=0.3, delay=0.12, feedback=0.3, time=250, reverb=0.1)),

    P("Broken Speaker", ["Keys", "Perc", "Dirty", "Metallic"],
      "stabs and short chords, velocity = how hard it breaks; the wheel detunes the damage",
      "LFO 1 at audio rate as FM, its depth from a velocity envelope; band-pass and drive", "wt",
      wt("fm", 0.7, "metal", 0.3, mix=0.35),
      lfo1(233, "sine", amount=0.0), {"/mod/1/depth/pitch": xc(0.35)},
      env1(1, 400, 0.05, 300, vel=True), {"/mod/env/depth/lfoamt": xc(1.0)},
      {"/mod/wheel/depth/lforate": plus_hz(200)},
      filter1("bp", 1800, 0.55, env=2500, d=300, vel=True),
      amp(1, 900, None, 400),
      fx(drive=0.75, bass=0.2, delay=0.2, feedback=0.4, time=180, time_r=270, digital=True, reverb=0.2)),

    P("Grinder", ["Lead", "Dirty", "Bright", "Expressive"],
      "mono lead, hold notes and let it chew; the wheel pushes the sync higher",
      "hard sync swept by a looping envelope, S&H on the double saw, drive into overdrive", "blep",
      blep("saw", "saw", mix=0.85, semi=12),
      {"/osc/2/sync": on(), "/osc/mono": on(), "/osc/gliderate": x(0.04), "/osc/noiselevel": x(0.06)},
      env2(5, 180, 0, 100, loop=True), {"/mod/env/2/depth/pitch/2": xc(1.0)},
      lfo2(7, "sh"), {"/mod/2/depth/pw/2": xc(0.3)},
      {"/mod/wheel/depth/pitch/2": xc(1.0)},
      filter1("lp24", 5000, 0.4, drive=0.6, env=3000, d=300, vel=True),
      amp(2, 400, -2, 200),
      fx(drive=0.8, delay=0.25, feedback=0.45, time=333, reverb=0.25)),

    # ------------------------------------------------------------ MOTION
    P("Clockwork Bugs", ["FX", "Perc", "Metallic", "Evolving"],
      "hold a few notes and listen; the wheel makes them chatter",
      "looping amp envelope as a clock, S&H on pitch 2 and a screaming band-pass, skewed triangle", "blep",
      blep("pulse", "tri", mix=0.4, pw1=0.12, pw2=0.2, semi=19),
      lfo1(11, "sh"), {"/mod/1/depth/pitch/2": xc(0.8), "/mod/1/depth/filter/1": xc(0.7)},
      lfo2(0.2, "sine"), {"/mod/2/depth/lforate": plus_hz(5)},
      {"/mod/wheel/depth/lforate": plus_hz(15)},
      filter1("bp", 2500, 0.88, key=0.7),
      amp(1, 260, None, 300), {"/amp/env/loop": on()},
      fx(delay=0.3, feedback=0.5, time=210, time_r=315, digital=True, reverb=0.35)),

    P("Pulse Garden", ["Synth", "Pad", "Evolving", "Airy"],
      "hold chords; two loops at different speeds make the rhythm; the wheel speeds up the vowels",
      "looping amp and filter envelopes out of step, LFO 2 morphing the vowel tables", "wt",
      wt("vowels", 0.2, "keys", 0.6, mix=0.4, semi=12, fine=6),
      amp(4, 520, None, 1500), {"/amp/env/loop": on()},
      filter1("lp24", 500, 0.55, env=4000, d=800, r=800), {"/filter/1/env/loop": on()},
      lfo2(0.11, "tri"), {"/mod/2/depth/wave/1": xc(0.6), "/mod/2/depth/wave/2": xc(-0.5)},
      {"/mod/wheel/depth/lfo2rate": plus_hz(5), "/mod/wheel/depth/filter/1": fenv(2000)},
      fx(chorus=0.3, reverb=0.6, delay=0.4, feedback=0.55, time=375, time_r=562, digital=True)),

    P("Seasick", ["Pad", "Keys", "Warm", "Evolving"],
      "chords, held; every voice drifts on its own; the wheel bends the overtones",
      "free-running per-voice LFO 2 on pitch, LFO 1 warping the partial stretch, tape wow", "add",
      add(1, bright=0.5, oddeven=-0.3, wavedest="stretch"),  # OSC 2 off: stretch modulation costs the Pi
      {"/osc/mix": 0.0, "/osc/sub/volume": 0.0},
      lfo2(0.23, "sine"), {"/mod/2/depth/pitch": vib(0.6)},
      lfo1(0.4, "sine"), {"/mod/1/depth/wave/1": xc(0.25), "/mod/1/depth/delaytime": xc(0.2)},
      {"/mod/wheel/depth/wave/1": xc(0.4), "/mod/press/depth/wave/1": xc(0.3)},
      amp(400, 2000, -4, 2500, vel=False),
      fx(chorus=0.8, delay=0.35, feedback=0.5, time=480, reverb=0.45)),

    # ----------------------------------------------------------- STRANGE
    P("Glass Lung", ["Bell", "FX", "Metallic", "Airy"],
      "slow single notes; it breathes while held; the wheel moves the glass",
      "stretched and compressed partials, a looping envelope breathing through the comb", "add",
      add(1, bright=0.75, oddeven=-0.5, stretch=1.0, wavedest="comb", pwdest="formant"),
      add(2, bright=0.7, formant=0.7, focus=0.8, stretch=-0.7, wavedest="formant"),
      {"/osc/mix": 0.45, "/osc/add/decay": 0.3, "/osc/add/shimmer": 0.6},
      env1(900, 1600, 0, 500, loop=True), {"/mod/env/depth/wave": xc(0.8)},
      env2(2, 250, 0, 100), {"/mod/env/2/depth/noise": xc(0.05)},
      {"/mod/wheel/depth/pw/1": xc(0.6)},
      amp(10, 4000, -10, 3000),
      fx(reverb=0.7, delay=0.3, feedback=0.5, time=600, time_r=900, digital=True)),

    P("Wrong Piano", ["Keys", "Pluck", "Metallic", "Dirty"],
      "play it like a piano; every note comes out different; the wheel brings in the clang",
      "two exciter strings a detuned tritone apart, ring mod, S&H excitation per note", "exc",
      strings(excite1=0.6, damping1=0.35, decay1=3.0, position1=0.07,
              excite2=0.95, damping2=0.2, decay2=1.5, position2=0.23, mix=0.4, semi=6, fine=23),
      {"/osc/2/am": ring(2.76)},
      lfo1(3, "sh"), {"/mod/1/depth/wave/1": xc(0.4)},
      {"/mod/wheel/depth/osc2vol": xc(0.6)},
      filter1("lp12", 4000, 0.2, env=3000, d=400, vel=True),
      amp(1, 4000, None, 600),
      fx(drive=0.3, reverb=0.35)),

    P("Robot Babble", ["Voice", "Lead", "Expressive", "Dirty"],
      "mono phrases; it talks by itself; the wheel makes it talk faster",
      "S&H on the vowel tables and a band-pass, glide, pitch scoop", "wt",
      wt("vowels", 0.5, "vowels", 0.5, mix=0.5, fine=-12),
      lfo2(7, "sh"), {"/mod/2/depth/wave/1": xc(0.7), "/mod/2/depth/wave/2": xc(0.7),
                      "/mod/2/depth/filter/1": xc(0.5)},
      wheel_vibrato(0.4, 6),
      {"/mod/wheel/depth/lfo2rate": plus_hz(10), "/mod/press/depth/lfo2rate": plus_hz(6)},
      {"/osc/mono": on(), "/osc/gliderate": x(0.08)},
      env1(1, 120, 0, 100), {"/mod/env/depth/pitch": xc(-0.15)},
      filter1("bp", 1200, 0.5, key=0.7),
      amp(3, 600, -3, 250),
      fx(drive=0.35, delay=0.3, feedback=0.4, time=250, time_r=375, digital=True, reverb=0.3)),
]
