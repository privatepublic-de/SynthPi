# Bank batch 4 (Claude, 2026-12-04), built by tools/ai_patches.py --set batch4.
#
# patches/BRIEF.md: the rest of Dirt (Electric Mayhem, Grind Pad, Voltage)
# and all of Motion. The seeds (pi-01, mk2-21, mk2-62, ai-51, ai-57) are mined
# for their idea, not ported.
#
# House rules from the reviews so far: bold wheels (two or three targets,
# the level kept within a few dB at full); dirt a notch below the extreme;
# motion drifts: every loop gets something slower that varies it; echoes
# modest; an instrument name keeps its promise.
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


def up(semitones):
    """Pitch 2 depth: the LFO is unipolar upward, x1..x(1+d)"""
    return xc(2 ** (semitones / 12) - 1)


PATCHES = [
    # -------------------------------------------------------------- DIRT
    P("Electric Mayhem", ["FX", "Dirty", "Evolving"],
      "hold low notes and let it sputter; the wheel makes it spit faster and hiss",
      "pulses two octaves apart under an S&H band of a driven ladder, a looping envelope throwing in noise and speeding the S&H", "blep",
      blep("pulse", "saw", mix=0.35, pw1=0.2, semi=-24, fine=6),
      lfo1(3, "sh", amount=0.8), {"/mod/1/depth/filter/1": xc(0.45)},
      env2(1200, 2500, 0, 800, loop=True), {"/mod/env/2/depth/lforate": plus_hz(5), "/mod/env/2/depth/noise": xc(0.2)},
      {"/mod/wheel/depth/lforate": plus_hz(10), "/mod/wheel/depth/noise": xc(0.25),
       "/mod/wheel/depth/filter/1": fenv(1500)},
      filter1("lp24", 900, 0.6, vel=True, drive=0.35),
      amp(200, 1500, -2, 900),
      fx(drive=0.45, chorus=0.5, bass=0.3, reverb=0.2, delay=0.15, feedback=0.45, time=400)),

    P("Grind Pad", ["Pad", "Dirty", "Slow"],
      "slow chords; the wheel grinds it harder and brighter",
      "two odd-heavy additive oscillators with combs drifting at different rates, into the overdrive", "add",
      add(1, bright=0.6, oddeven=-0.6, comb=0.35, wavedest="comb"),
      add(2, bright=0.55, oddeven=-0.4, comb=0.5, wavedest="comb"),
      {"/osc/mix": 0.4, "/osc/2/tuning": semis(-12), "/osc/2/tuning/fine": cents(9)},
      lfo1(0.07, "sine"), {"/mod/1/depth/wave/1": xc(0.4)},
      lfo2(0.045, "tri"), {"/mod/2/depth/wave/2": xc(-0.4)},
      {"/mod/wheel/depth/pw/1": xc(-0.5), "/mod/wheel/depth/filter/1": fenv(7000),
       "/mod/wheel/depth/wave/1": xc(0.5), "/mod/wheel/depth/wave/2": xc(0.4)},
      filter1("lp12", 2200, 0.15),
      amp(1500, 3000, -2, 3500, vel=False),
      fx(drive=0.45, chorus=0.3, reverb=0.5, delay=0.15, feedback=0.4, time=600)),

    P("Voltage", ["Bass", "Synth", "Dirty"],
      "bass lines and drones; velocity bites; the wheel throws it into ring-mod buzz",
      "a triangle ring-modulated by a pulse, a square sub two octaves down, all overdriven, an envelope bringing the ring in", "blep",
      blep("tri", "pulse", mix=0.0, pw2=0.3, fine=12, sub=0.6, sub_low=True, sub_square=True),
      {"/osc/2/am": ring(1.0), "/osc/noiselevel": x(0.01)},
      env2(300, 800, 0.5, 500), {"/mod/env/2/depth/osc2vol": xc(0.45), "/mod/env/2/depth/filter": fenv(1200)},
      {"/mod/wheel/depth/osc2vol": xc(0.5), "/mod/wheel/depth/filter/1": fenv(2500),
       "/mod/wheel/depth/pw/2": xc(0.3)},
      filter1("lp24", 700, 0.3, env=1500, d=250, s=0.2, vel=True, key=0.4, drive=0.4),
      amp(2, 900, -4, 250),
      fx(drive=0.45, bass=0.15)),

    # ------------------------------------------------------------ MOTION
    P("Two-Note Box", ["Synth", "Pluck", "Evolving"],
      "hold single keys and chords: each key plays its own little riff; the wheel speeds it up and brightens it",
      "a looping pluck envelope while OSC 2 jumps a fifth on a square LFO whose rate drifts", "wt",
      wt("octave", 0.3, "octave", 0.45, mix=0.5),
      {"/amp/env/loop": on()},
      lfo1(2.4, "square"), {"/mod/1/depth/pitch/2": up(7)},
      lfo2(0.06, "sine"), {"/mod/2/depth/lforate": plus_hz(1.2)},
      {"/mod/wheel/depth/lforate": plus_hz(4), "/mod/wheel/depth/filter/1": fenv(3500),
       "/mod/wheel/depth/wave/1": xc(0.35)},
      filter1("lp12", 1800, 0.25, env=2000, d=180, vel=True),
      amp(2, 280, None, 300),
      fx(drive=0.25, chorus=0.2, reverb=0.35, delay=0.2, feedback=0.4, time=375, time_r=560, digital=True)),

    P("Vortex", ["FX", "Bright", "Evolving"],
      "hold notes and chords; the wheel opens the vortex wider",
      "wide pulses and a sub through a screaming resonant high-pass, a looping envelope sweeping it, a deep echo", "blep",
      blep("pulse", "pulse", mix=0.5, pw1=0.2, pw2=0.8, fine=7, sub=0.5, sub_low=True),
      env2(10, 1800, 0, 1500, loop=True), {"/mod/env/2/depth/filter": fenv(2500)},
      lfo1(0.11, "sine"), {"/mod/1/depth/pw/2": xc(0.25), "/mod/1/depth/filter/1": xc(0.15)},
      {"/mod/wheel/depth/filter/1": fenv(2000), "/mod/wheel/depth/delaytime": xc(0.3),
       "/mod/wheel/depth/pw/1": xc(0.25), "/mod/wheel/depth/vol": xc(0.6)},
      filter1("hp", 1200, 0.85),
      amp(800, 2000, -2, 3000, vel=False),
      fx(chorus=0.35, reverb=0.4, delay=0.35, feedback=0.65, time=500, time_r=750, digital=True)),

    P("Tremolo Harp", ["Pluck", "Bright", "Evolving"],
      "arpeggios and broken chords; the wheel deepens the tremolo and speeds it up",
      "finger-plucked harp strings (soft, sine-like excitation near the middle) with an octave shimmer, a tremolo whose rate wanders, a light ping-pong", "exc",
      strings(excite1=0.12, damping1=0.35, decay1=4.0, position1=0.22,
              excite2=0.1, damping2=0.45, decay2=2.5, position2=0.25, mix=0.2, semi=12),
      lfo2(5, "sine", amount=0.4), {"/mod/2/depth/vol": xc(0.4)},
      lfo1(0.1, "sine"), {"/mod/1/depth/lfo2rate": plus_hz(2)},
      {"/mod/wheel/depth/lfo2amt": xc(0.6), "/mod/wheel/depth/lfo2rate": plus_hz(4),
       "/mod/wheel/depth/filter/1": fenv(6000)},
      filter1("lp12", 2800, 0.1, vel=True),
      amp(8, 4000, None, 1500),
      fx(drive=0.3, chorus=0.15, reverb=0.4, delay=0.18, feedback=0.4, time=300, time_r=450, digital=True)),

    P("Breathing Organ", ["Organ", "Hollow", "Evolving"],
      "long chords; the organ breathes by itself; the wheel makes it breathe faster and brighter",
      "two additive organ voices an octave apart, their odd/even balance morphing at different slow rates", "add",
      add(1, bright=0.48, oddeven=-0.3),
      add(2, bright=0.45, oddeven=0.3),
      {"/osc/mix": 0.45, "/osc/2/tuning": semis(12), "/osc/2/tuning/fine": cents(3)},
      lfo1(0.11, "sine"), {"/mod/1/depth/pw/1": xc(0.6)},
      lfo2(0.17, "tri"), {"/mod/2/depth/pw/2": xc(-0.6)},
      {"/mod/wheel/depth/lforate": plus_hz(2.5), "/mod/wheel/depth/lfo2rate": plus_hz(3.5),
       "/mod/wheel/depth/wave/1": xc(0.3)},
      filter1("lp12", 4500, 0.0),
      amp(20, 300, 0, 200, vel=False),
      fx(chorus=0.25, reverb=0.35)),

    P("Wobble Bass", ["Bass", "Dirty", "Punchy"],
      "mono bass notes held long; the wheel sets the wobble speed and depth",
      "saw and square on a driven ladder, an LFO wobbling the cutoff that restarts with each note, its rate drifting a little", "blep",
      blep("saw", "pulse", mix=0.4, semi=-12, fine=4, sub=0.3),
      {"/osc/mono": on(), "/osc/gliderate": x(0.03)},
      lfo1(1.5, "sine", amount=0.7, reset=True), {"/mod/1/depth/filter/1": xc(0.5)},
      lfo2(0.08, "sine"), {"/mod/2/depth/lforate": plus_hz(0.5)},
      {"/mod/wheel/depth/lforate": plus_hz(6), "/mod/wheel/depth/lfoamt": xc(0.3)},
      filter1("lp24", 280, 0.5, env=600, d=200, s=0.0, vel=True, key=0.3, drive=0.4),
      amp(2, 800, -2, 150),
      fx(drive=0.3, bass=0.15)),

    P("Morse Choir A", ["Voice", "Airy", "Evolving"],
      "hold chords and let the voices signal; the wheel makes them chatter faster and brighter",
      "a shimmering additive source through two fixed formant band-passes (an 'ah'); S&H per voice pushes F1 and F2 apart and together, so the vowel jumps (no S&H on the level: unsmoothed steps click); the S&H rate drifts", "add",
      add(1, bright=0.62),
      {"/osc/mix": 0.0, "/osc/add/shimmer": 0.5, "/osc/noiselevel": x(0.004),
       "/filter/parallel": routing("parallel"), "/filter/parallelmix": 0.45},
      lfo1(3.5, "sh", amount=0.7), {"/mod/1/depth/filter/1": xc(0.28), "/mod/1/depth/filter/2": xc(-0.24)},
      lfo2(0.07, "sine"), {"/mod/2/depth/lforate": plus_hz(2), "/mod/2/depth/pitch": vib(0.08)},
      {"/mod/wheel/depth/lforate": plus_hz(7), "/mod/wheel/depth/lfoamt": xc(0.5),
       "/mod/wheel/depth/wave/1": xc(0.3), "/mod/wheel/depth/vol": xc(0.6)},
      filter1("bp", 700, 0.45, key=0.0), filter2("bp", 1150, 0.45, key=0.0),
      amp(250, 3000, -3, 2500, vel=False),
      fx(chorus=0.5, reverb=0.6, delay=0.2, feedback=0.4, time=450, time_r=675, digital=True)),

    P("Spinning Top", ["FX", "Metallic", "Evolving"],
      "single notes, held: each spins up and slows down; the wheel whips it faster",
      "the metal set's position under a fast LFO that slows over seconds like a top, its rate wobbling", "wt",
      wt("metal", 0.4, "metal", 0.6, mix=0.4, fine=6),
      lfo1(10, "sine"), {"/mod/1/depth/wave/1": xc(0.4), "/mod/1/depth/wave/2": xc(-0.35)},
      env2(0, 9000, 0, 2000), {"/mod/env/2/depth/lforate": plus_hz(20)},
      lfo2(0.6, "sine", amount=0.5), {"/mod/2/depth/lforate": plus_hz(1.5)},
      {"/mod/wheel/depth/lforate": plus_hz(25), "/mod/wheel/depth/filter/1": fenv(4000),
       "/mod/wheel/depth/pitch/2": xc(0.02)},
      filter1("lp12", 4000, 0.2, vel=True),
      amp(10, 5000, -8, 1500),
      fx(chorus=0.2, reverb=0.45, delay=0.15, feedback=0.4, time=330)),

    P("Tidal Strings", ["Strings", "Pad", "Slow"],
      "long chords; the tide swells by itself; the wheel brings faster, higher waves",
      "sustained exciter strings swelling and ebbing on a slow LFO, a filter tide out of step with it", "exc",
      strings(excite1=0.9, damping1=0.35, position1=0.2,
              excite2=0.85, damping2=0.3, position2=0.27, mix=0.5, fine=7),
      lfo2(0.09, "sine"), {"/mod/2/depth/vol": xc(0.4)},
      lfo1(0.13, "sine"), {"/mod/1/depth/filter/1": xc(0.25)},
      {"/mod/wheel/depth/lfo2rate": plus_hz(0.6), "/mod/wheel/depth/filter/1": fenv(4000),
       "/mod/wheel/depth/lforate": plus_hz(0.5)},
      filter1("lp12", 2500, 0.1),
      amp(900, 3000, -2, 3000, vel=False),
      fx(drive=0.3, chorus=0.35, reverb=0.6, delay=0.15, feedback=0.4, time=550)),

    # Morse Choir take B (review 2: the S&H steps click): appended to keep the ids
    P("Morse Choir B", ["Voice", "Airy", "Evolving"],
      "hold chords and let the voices sing vowels; the wheel makes them chatter faster and brighter",
      "a shimmering additive source through two fixed formant band-passes (an 'ah'); a triangle per voice pushes F1 and F2 apart and together, so the vowel glides (no steps, no clicks); its rate drifts", "add",
      add(1, bright=0.62),
      {"/osc/mix": 0.0, "/osc/add/shimmer": 0.5, "/osc/noiselevel": x(0.004),
       "/filter/parallel": routing("parallel"), "/filter/parallelmix": 0.45},
      lfo1(2.6, "tri", amount=0.7), {"/mod/1/depth/filter/1": xc(0.35), "/mod/1/depth/filter/2": xc(-0.3)},
      lfo2(0.07, "sine"), {"/mod/2/depth/lforate": plus_hz(2), "/mod/2/depth/pitch": vib(0.08)},
      {"/mod/wheel/depth/lforate": plus_hz(7), "/mod/wheel/depth/lfoamt": xc(0.5),
       "/mod/wheel/depth/wave/1": xc(0.3), "/mod/wheel/depth/vol": xc(0.6)},
      filter1("bp", 700, 0.45, key=0.0), filter2("bp", 1150, 0.45, key=0.0),
      amp(250, 3000, -3, 2500, vel=False),
      fx(chorus=0.5, reverb=0.6, delay=0.2, feedback=0.4, time=450, time_r=675, digital=True)),

]
