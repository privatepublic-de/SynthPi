# Bank batch 3 (Claude, 2026-12-04), built by tools/ai_patches.py --set batch3.
#
# patches/BRIEF.md: the rest of Space and Strange (the BLEP ideas and their
# seeds, Spectral Ghost) and the first six of Dirt. The seeds (pi-12, pi-31,
# pi-27, mk2-54, mk2-18) are mined for their idea, not ported.
#
# House rules from the reviews so far: the wheel audibly takes a patch further
# (batch 2: "in almost all cases the wheel is too subtle", so two or three
# targets each); dirt a notch below the extreme; motion drifts rather than
# loops fast; echoes modest, never swamping a playable patch; an instrument
# name keeps its promise.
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


PATCHES = [
    # ------------------------------------------------------------- SPACE
    P("Deep Sky", ["Pad", "Dark", "Slow"],
      "low chords, held long; the wheel speeds up the shimmer and opens the sky",
      "pulses an octave apart, their width shimmering at 40 Hz, a low sub, a slow drifting filter, an endless tail", "blep",
      blep("pulse", "pulse", mix=0.45, pw1=0.35, pw2=0.62, semi=-12, fine=8, sub=0.3, sub_low=False, sub_square=False),
      lfo1(40, "sine"), {"/mod/1/depth/pw/1": xc(0.12), "/mod/1/depth/pw/2": xc(-0.12)},
      lfo2(0.04, "sine"), {"/mod/2/depth/filter/1": xc(0.25)},
      {"/mod/wheel/depth/lforate": plus_hz(50), "/mod/wheel/depth/filter/1": fenv(2500),
       "/mod/wheel/depth/pw/1": xc(0.2), "/mod/wheel/depth/vol": xc(-0.6)},
      filter1("lp12", 1400, 0.15, key=0.4),
      amp(1500, 3000, -2, 9000, vel=False),
      fx(chorus=0.4, reverb=0.9, delay=0.2, feedback=0.5, time=600, time_r=900, digital=True, bass=0.2)),

    P("Otherworldly", ["Synth", "Metallic", "Evolving"],
      "slow notes and fifths; velocity opens it; the wheel bends the ring into metal and opens the ladder",
      "sine fifths ring-modulated through a ladder at the edge of self-oscillation, a slow tremolo, a deep echo", "blep",
      blep("sine", "sine", mix=0.4, semi=7),
      {"/osc/2/am": ring(1.5), "/osc/noiselevel": x(0.02)},
      lfo1(0.25, "sine", amount=0.6), {"/mod/1/depth/vol": xc(0.35)},
      lfo2(0.07, "tri"), {"/mod/2/depth/filter/1": xc(0.2)},
      {"/mod/wheel/depth/ring": xc(0.45), "/mod/wheel/depth/filter/1": fenv(3000),
       "/mod/wheel/depth/vol": xc(0.5)},
      filter1("lp24", 700, 0.88, env=1500, d=800, s=0.3, vel=True),
      amp(400, 3000, -4, 3000),
      fx(chorus=0.3, reverb=0.6, delay=0.3, feedback=0.65, time=700, time_r=1050, digital=True)),

    P("Distant Horns", ["Brass", "Pad", "Slow"],
      "slow chords, swelling; the wheel brings the horns closer, brighter and rasping",
      "slow detuned saw brass far away in the hall: soft swells, a dark filter, lots of room", "blep",
      blep("saw", "saw", mix=0.45, fine=9),
      env1(500, 1500, 0, 800), {"/mod/env/depth/pitch": xc(-0.015)},
      lfo2(0.18, "sine", amount=0.5), {"/mod/2/depth/pitch": vib(0.08)},
      {"/mod/wheel/depth/filter/1": fenv(3500), "/mod/wheel/depth/pw/1": xc(0.3), "/mod/wheel/depth/pw/2": xc(-0.3)},
      filter1("lp24", 800, 0.1, env=1400, a=600, d=1500, s=0.5, r=1200, vel=True),
      filter2("hp", 180, 0.0),
      amp(500, 2000, -3, 2500),
      fx(chorus=0.2, reverb=0.9, delay=0.15, feedback=0.4, time=450)),

    # ----------------------------------------------------------- STRANGE
    P("DTMF", ["Lead", "FX", "Metallic"],
      "short melodies, staccato; the wheel sweeps the ringing band and speeds up the warble",
      "a sine ring-modulated by a triangle at unison through a ringing band-pass that warbles", "blep",
      blep("sine", "tri", mix=0.4, semi=24),
      {"/osc/2/am": ring(1.0), "/osc/2/keytrack": on(False)},
      lfo1(6, "sine", amount=0.3), {"/mod/1/depth/filter/1": xc(0.25)},
      {"/mod/wheel/depth/filter/1": fenv(1800), "/mod/wheel/depth/lforate": plus_hz(8),
       "/mod/wheel/depth/lfoamt": xc(0.6), "/mod/wheel/depth/vol": xc(0.55)},
      filter1("bp", 1400, 0.85, vel=True, key=0.7),
      amp(2, 300, -4, 120),
      fx(drive=0.12, reverb=0.25, delay=0.12, feedback=0.3, time=300)),

    P("Something Broken", ["Synth", "FX", "Metallic"],
      "hold notes and let them stutter; the wheel breaks it further",
      "a sine ring-modulated at an odd ratio, the ratio jumping by S&H, a looping envelope throwing in the second oscillator and noise", "blep",
      blep("sine", "tri", mix=0.0),
      {"/osc/2/am": ring(2.3), "/osc/sub/volume": 0.05},
      lfo1(5, "sh", amount=0.6), {"/mod/1/depth/pitch/2": xc(0.25), "/mod/1/depth/pitch": vib(0.15)},
      env2(700, 900, 0.3, 600, loop=True), {"/mod/env/2/depth/osc2vol": xc(0.4), "/mod/env/2/depth/noise": xc(0.15)},
      {"/mod/wheel/depth/lforate": plus_hz(9), "/mod/wheel/depth/lfoamt": xc(0.6), "/mod/wheel/depth/noise": xc(0.25)},
      filter1("lp12", 3500, 0.2, vel=True),
      amp(150, 1000, -2, 600),
      fx(drive=0.2, chorus=0.5, reverb=0.3, delay=0.12, feedback=0.35)),

    P("Spectral Ghost", ["FX", "Airy", "Evolving"],
      "hold chords and let them whisper; the wheel scatters the partials and brings up a little breath",
      "bright additive partials scattered by full shimmer, each dying at its own rate, a formant drifting through them, breath noise", "add",
      add(1, bright=0.8, formant=0.5, focus=0.5, stretch=0.15, wavedest="formant", pwdest="stretch"),
      {"/osc/mix": 0.0, "/osc/add/shimmer": 1.0, "/osc/add/decay": 0.18, "/osc/noiselevel": x(0.005)},
      lfo2(0.08, "sine"), {"/mod/2/depth/wave/1": xc(0.5)},
      lfo1(0.3, "sh", amount=0.4), {"/mod/1/depth/pw/1": xc(0.3)},
      {"/mod/wheel/depth/pw/1": xc(0.5), "/mod/wheel/depth/noise": xc(0.12), "/mod/wheel/depth/lfoamt": xc(0.6),
       "/mod/wheel/depth/vol": xc(-0.3)},
      filter1("lp12", 7000, 0.0),
      amp(300, 4000, -6, 5000),
      fx(chorus=0.3, reverb=0.85, delay=0.25, feedback=0.5, time=500, time_r=750, digital=True)),

    # -------------------------------------------------------------- DIRT
    P("Fuzz Organ", ["Organ", "Dirty", "Warm"],
      "chords and riffs; the wheel spins the rotor up and pushes the fuzz",
      "odd-heavy additive drawbars into the overdrive, a slow rotor that the wheel speeds up", "add",
      add(1, bright=0.48, oddeven=-0.75),
      {"/osc/mix": 0.0},
      lfo1(0.8, "sine", amount=0.4), {"/mod/1/depth/vol": xc(0.25), "/mod/1/depth/pitch": vib(0.06)},
      {"/mod/wheel/depth/lforate": plus_hz(5.5), "/mod/wheel/depth/lfoamt": xc(0.6),
       "/mod/wheel/depth/filter/1": fenv(5000)},
      filter1("lp12", 3500, 0.1),
      amp(5, 300, 0, 80, vel=False),
      fx(drive=0.4, chorus=0.3, reverb=0.25)),

    P("Ring Bass", ["Bass", "Dirty", "Metallic"],
      "mono bass lines; hit hard for the ring; the wheel moves up the FM frames and opens it",
      "a low frame of the FM set, ring-modulated by velocity, a driven ladder", "wt",
      wt("fm", 0.25, "fm", 0.4, mix=0.35),
      {"/osc/mono": on(), "/osc/gliderate": x(0.03), "/osc/2/am": ring(0.5), "/mod/vel/depth/ring": xc(0.35)},
      {"/mod/wheel/depth/wave/1": xc(0.45), "/mod/wheel/depth/filter/1": fenv(2000)},
      filter1("lp24", 500, 0.3, env=1800, d=220, s=0.2, r=120, vel=True, key=0.4, drive=0.3),
      amp(2, 600, -6, 120),
      fx(drive=0.3, bass=0.2)),

    P("Fuzz Guitar", ["Pluck", "Lead", "Dirty"],
      "power chords (one key does the fifth) and riffs; the wheel is the wah",
      "two strings a fifth apart into the overdrive, a resonant filter the wheel sweeps like a wah", "exc",
      strings(excite1=0.65, damping1=0.3, decay1=3.0, position1=0.14,
              excite2=0.65, damping2=0.35, decay2=2.5, position2=0.17, mix=0.42, semi=7),
      {"/mod/wheel/depth/filter/1": fenv(3500)},
      filter1("lp12", 900, 0.55, env=800, d=300, vel=True),
      amp(1, 3000, -12, 250),
      fx(drive=0.5, bass=0.15, reverb=0.2, delay=0.1, feedback=0.25, time=350)),

    P("Squelch", ["Bass", "Lead", "Dirty", "Punchy"],
      "mono lines with slides; velocity bites; the wheel opens and fattens the squelch",
      "saw and pulse into a driven resonant ladder whose envelope loops, its depth drifting slowly", "blep",
      blep("saw", "pulse", mix=0.4, pw2=0.4, semi=-12, fine=5),
      {"/osc/mono": on(), "/osc/gliderate": x(0.05), "/filter/1/env/loop": on()},
      lfo2(0.13, "sine"), {"/mod/2/depth/filter/1": xc(0.2)},
      {"/mod/wheel/depth/filter/1": fenv(2500), "/mod/wheel/depth/pw/1": xc(0.3), "/mod/wheel/depth/pw/2": xc(0.3)},
      filter1("lp24", 380, 0.72, env=2200, a=5, d=220, s=0.0, r=150, vel=True, key=0.4, drive=0.35),
      amp(2, 800, -3, 120),
      fx(drive=0.25, delay=0.1, feedback=0.3, time=375)),

    P("Gritty Brass", ["Brass", "Dirty", "Punchy"],
      "stabs and riffs, velocity for the grit; the wheel brightens and tears it",
      "gap-saw brass with a scoop, audio-rate pitch modulation on velocity, a driven filter envelope", "wt",
      wt("gapsaw", 0.6, "gapsaw", 0.7, mix=0.45, fine=8),
      env1(2, 150, 0, 150), {"/mod/env/depth/pitch": xc(-0.03)},
      lfo1(180, "sine", amount=0.0), {"/mod/1/depth/pitch": vib(0.6), "/mod/vel/depth/lfoamt": xc(0.45)},
      {"/mod/wheel/depth/filter/1": fenv(3000), "/mod/wheel/depth/wave/1": xc(0.3),
       "/mod/wheel/depth/lfoamt": xc(0.4)},
      filter1("lp24", 1100, 0.15, env=2500, a=40, d=400, s=0.4, r=200, vel=True, drive=0.25),
      amp(30, 500, -3, 200),
      fx(drive=0.3, chorus=0.15, reverb=0.25)),

    P("Junk Drums", ["Perc", "Metallic", "Dirty"],
      "a scrap-metal kit across the keys, rhythms; every hit a little different; the wheel brings in more metal",
      "noise-excited short damped strings a detuned tritone apart, S&H excitation, driven; the low keys thud, the high ones clank", "exc",
      strings(excite1=1.0, damping1=0.6, decay1=0.7, position1=0.3,
              excite2=0.9, damping2=0.3, decay2=0.5, position2=0.21, mix=0.4, semi=6, fine=40),
      lfo1(7, "sh"), {"/mod/1/depth/wave/1": xc(0.3)},
      {"/mod/wheel/depth/osc2vol": xc(0.5), "/mod/wheel/depth/filter/1": fenv(3000),
       "/mod/wheel/depth/pitch/2": xc(0.2), "/mod/wheel/depth/vol": xc(-0.26)},
      filter1("hp", 120, 0.2, vel=True, key=0.8),
      amp(1, 900, None, 300),
      fx(drive=0.55, reverb=0.2)),
]
