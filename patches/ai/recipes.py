# AI-designed patch drafts (Claude, 2026-12-02), built by tools/ai_patches.py.
#
# Each patch is a dict of parameter path -> raw value, written through the
# unit helpers of tools/ai_patches.py (hz, ms, sec, lfo_hz, semis, cents, xc,
# c, vib, fenv, ring, level_db, wave, waveset, ftype, lfo_shape, routing,
# exc_decay, exc_position, ...), which are injected into this module.
# Everything not set here keeps the synth's default (PatchMigrate fills them).
# The master volume is set afterwards by the levelling pass.
#
# Designed from the engine code (the scales are in the helpers), not by ear:
# a starting point to audition. House rules (patches/PLAN.md §2): the mod
# wheel does something musical everywhere, velocity matters on everything
# but pads.

NEUTRAL = 0.5  # every matrix depth is neutral at exactly 0.5 (ring: any other value switches ring mode)


def base(engine):
    """A clean start: no stray LFO depths, no detune, a gentle amp envelope."""
    return {
        "/osc/mode": mode(engine),
        "/play/mod/wheel": 0.0,
        "/osc/2/tuning/fine": cents(0),
        "/mod/1/depth/pitch": NEUTRAL,      # defaults are live once LFO 1 has an amount
        "/mod/1/depth/filter/1": NEUTRAL,
        "/mod/1/rate": lfo_hz(5.5),
        "/mod/1/type": lfo_shape("sine"),
        "/mod/2/rate": lfo_hz(0.3),
        "/amp/env/1": ms(3),
        "/amp/env/2": ms(400),
        "/amp/env/3": 1.0,
        "/amp/env/4": ms(250),
        "/amp/velocity": on(),
        "/filter/1/kbdtracking": 0.5,
        "/filter/2/kbdtracking": 0.5,
        "/fx/delay/rate": delay_ms(375),
        "/fx/delay/rateright": delay_ms(500),
    }


def wheel_vibrato(semitones=0.25, rate=5.5):
    """LFO 1 sine vibrato whose amount is the mod wheel"""
    return {"/mod/1/rate": lfo_hz(rate), "/mod/1/type": lfo_shape("sine"), "/mod/1/amount": 0.0,
            "/mod/wheel/depth/lfoamt": 1.0, "/mod/1/depth/pitch": vib(semitones)}


def wheel_tremolo(depth=0.35, rate=4.5):
    return {"/mod/1/rate": lfo_hz(rate), "/mod/1/type": lfo_shape("sine"), "/mod/1/amount": 0.0,
            "/mod/wheel/depth/lfoamt": 1.0, "/mod/1/depth/vol": xc(depth)}


def filter1(kind, cutoff, res=0.0, env=0.0, a=2, d=300, s=0.0, r=300, vel=False, key=0.5, drive=0.0):
    """filter 1 on; env = Hz added at the envelope's peak, s = share of it held"""
    return {"/filter/1/enable": on(), "/filter/1/type": ftype(kind), "/filter/1/freq": hz(cutoff),
            "/filter/1/res": res, "/filter/1/env/amount": fenv(env) if env else NEUTRAL,
            "/filter/1/env/1": ms(a), "/filter/1/env/2": ms(d), "/filter/1/env/3": x(s), "/filter/1/env/4": ms(r),
            "/filter/1/velocity": on(vel), "/filter/1/kbdtracking": key, "/filter/1/overload": drive}


def filter2(kind, cutoff, res=0.0, env=0.0, a=2, d=300, s=0.0, r=300, vel=False, key=0.5, drive=0.0):
    return {"/filter/2/enable": on(), "/filter/2/type": ftype(kind), "/filter/2/freq": hz(cutoff),
            "/filter/2/res": res, "/filter/2/env/amount": fenv(env) if env else NEUTRAL,
            "/filter/2/env/1": ms(a), "/filter/2/env/2": ms(d), "/filter/2/env/3": x(s), "/filter/2/env/4": ms(r),
            "/filter/2/velocity": on(vel), "/filter/2/kbdtracking": key, "/filter/2/overload": drive}


def amp(a=3, d=400, s_db=0.0, r=250, vel=True):
    return {"/amp/env/1": ms(a), "/amp/env/2": ms(d), "/amp/env/3": 0.0 if s_db is None else level_db(s_db),
            "/amp/env/4": ms(r), "/amp/velocity": on(vel)}


def env1(a=2, d=300, s=0.0, r=300, loop=False, vel=False):
    return {"/mod/env/1": ms(a), "/mod/env/2": ms(d), "/mod/env/3": x(s), "/mod/env/4": ms(r),
            "/mod/env/loop": on(loop), "/mod/env/velsens": on(vel)}


def env2(a=2, d=300, s=0.0, r=300, loop=False, vel=False):
    return {"/mod/env/2/1": ms(a), "/mod/env/2/2": ms(d), "/mod/env/2/3": x(s), "/mod/env/2/4": ms(r),
            "/mod/env/2/loop": on(loop), "/mod/env/2/velsens": on(vel)}


def fx(chorus=0.0, reverb=0.0, delay=0.0, feedback=0.3, time=375, time_r=None, digital=False,
       drive=0.0, bass=0.0, spread=0.0):
    out = {"/fx/chorus/drywet": chorus, "/fx/reverb/oneknob": reverb, "/fx/delay/wet": delay,
           "/fx/delay/feedback": feedback, "/fx/delay/rate": delay_ms(time), "/fx/delay/type": on(digital),
           "/fx/overdrive": drive, "/amp/bassboost": bass, "/fx/spread": spread}
    if time_r:
        out["/fx/delay/rateright"] = delay_ms(time_r)
    return out


def blep(w1="saw", w2="saw", mix=0.0, pw1=0.5, pw2=0.5, semi=0, fine=0.0, sub=0.0, sub_low=False, sub_square=True):
    return {"/osc/1/wave": wave(w1), "/osc/2/wave": wave(w2), "/osc/mix": mix, "/osc/1/pw": pw1,
            "/osc/2/pw": pw2, "/osc/2/tuning": semis(semi), "/osc/2/tuning/fine": cents(fine),
            "/osc/sub/volume": sub, "/osc/sub/low": on(sub_low), "/osc/sub/square": on(sub_square)}


def wt(set1, pos1, set2=None, pos2=None, mix=0.0, semi=0, fine=0.0):
    return {"/osc/1/waveset": waveset(set1), "/osc/1/wave": pos1,
            "/osc/2/waveset": waveset(set2 or set1), "/osc/2/wave": pos1 if pos2 is None else pos2,
            "/osc/mix": mix, "/osc/2/tuning": semis(semi), "/osc/2/tuning/fine": cents(fine)}


ADD_DEST = {"bright": 0.0, "oddeven": 0.2, "formant": 0.4, "focus": 0.6, "stretch": 0.8, "comb": 1.0}


def add(n, bright=0.592, oddeven=0.0, comb=0.0, formant=0.5, focus=0.0, stretch=0.0,
        wavedest="bright", pwdest="oddeven"):
    """one additive oscillator; oddeven -1 (odd only) .. +1 (evens only), stretch -1..1"""
    return {f"/osc/{n}/wave": bright, f"/osc/{n}/pw": c(oddeven), f"/osc/{n}/add/comb": comb,
            f"/osc/{n}/add/formant": formant, f"/osc/{n}/add/focus": focus,
            f"/osc/{n}/add/stretch": 0.5 + stretch / 2,
            f"/osc/{n}/add/wavedest": ADD_DEST[wavedest], f"/osc/{n}/add/pwdest": ADD_DEST[pwdest]}


def strings(excite1=0.5, damping1=0.3, decay1=None, position1=0.0,
            excite2=None, damping2=None, decay2=None, position2=None, mix=0.0, semi=0, fine=0.0):
    """exciter: excite 0 sine .. .5 saw .. 1 noise; damping 0 bright .. .97 dull;
    decay in seconds (None = rings on); position = pluck point 0..0.5 of the string"""
    d1 = 1.0 if decay1 is None else exc_decay(decay1)
    return {"/osc/1/wave": excite1, "/osc/2/wave": damping1, "/osc/1/exc/decay": d1,
            "/osc/1/exc/position": exc_position(position1),
            "/osc/2/exc/excite": excite1 if excite2 is None else excite2,
            "/osc/2/exc/damping": damping1 if damping2 is None else damping2,
            "/osc/2/exc/decay": d1 if decay2 is None else exc_decay(decay2),
            "/osc/2/exc/position": exc_position(position1 if position2 is None else position2),
            "/osc/mix": mix, "/osc/2/tuning": semis(semi), "/osc/2/tuning/fine": cents(fine)}


def P(name, tags, hint, shows, engine, *parts):
    params = base(engine)
    for p in parts:
        params.update(p)
    return {"name": name, "tags": tags, "hint": hint, "showcases": shows, "params": params}


PATCHES = [
    # ---------------------------------------------------------------- BLEP
    P("Init BLEP", ["Template", "Clean"], "a plain saw: start here",
      "neutral VA starting point", "blep",
      blep("saw"), amp(3, 400, 0, 200), wheel_vibrato()),

    P("Fat Saw Stack", ["Synth", "Bright", "Warm"], "chords; the wheel opens the filter",
      "OSC 2 fine detune, chorus", "blep",
      blep("saw", "saw", mix=0.5, fine=9), filter1("lp24", 2600, 0.12, env=3500, d=700, s=0.35, vel=True),
      amp(5, 600, -3, 450), {"/mod/wheel/depth/filter/1": fenv(6000)}, fx(chorus=0.35, reverb=0.15)),

    P("PWM Strings", ["Strings", "Pad", "Warm", "Slow"], "slow chords; the wheel brightens",
      "LFO 1 -> PW 1 and LFO 2 -> PW 2 at different rates", "blep",
      blep("pulse", "pulse", mix=0.5, fine=6),
      {"/mod/1/amount": 1.0, "/mod/1/rate": lfo_hz(0.55), "/mod/1/type": lfo_shape("tri"), "/mod/1/depth/pw/1": xc(0.3),
       "/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.8), "/mod/2/type": lfo_shape("sine"), "/mod/2/depth/pw/2": xc(0.3)},
      filter1("lp24", 3200, 0.1), amp(450, 1200, -2, 1200, vel=False),
      {"/mod/wheel/depth/filter/1": fenv(5000)}, fx(chorus=0.35, reverb=0.3)),

    P("Sync Scream", ["Lead", "Bright", "Expressive"], "mono lead; the wheel pushes the sync",
      "hard sync, env 2 -> pitch 2", "blep",
      blep("saw", "saw", mix=0.75, semi=7), {"/osc/2/sync": on(), "/osc/mono": on(), "/osc/gliderate": x(0.06)},
      env2(2, 700, 0.15, 300), {"/mod/env/2/depth/pitch/2": xc(0.9)},
      {"/mod/wheel/depth/pitch/2": xc(1.0)},
      filter1("lp24", 6000, 0.15, env=4000, d=400, s=0.3, vel=True), amp(3, 300, -2, 220),
      fx(drive=0.25, delay=0.2, feedback=0.35, time=330)),

    P("Acid Line", ["Bass", "Dirty", "Punchy"], "mono line, accent with velocity, wheel = cutoff",
      "mono + glide, LP24 resonance, filter env with velocity, drive", "blep",
      blep("saw"), {"/osc/mono": on(), "/osc/gliderate": x(0.07)},
      filter1("lp24", 280, 0.8, env=3800, d=260, s=0.0, r=120, vel=True, key=0.4, drive=0.45),
      amp(2, 300, 0, 90), {"/mod/wheel/depth/filter/1": fenv(3500)}, fx(drive=0.22, delay=0.15, time=375, feedback=0.35)),

    P("Deep Sub", ["Bass", "Dark", "Warm"], "low notes; the wheel adds growl",
      "sub oscillator, bass booster", "blep",
      blep("saw", "pulse", mix=0.35, semi=-12, sub=0.7), {"/osc/mono": on()},
      filter1("lp24", 380, 0.15, env=900, d=300, s=0.2, vel=True, key=0.3),
      amp(3, 500, -1, 140), {"/mod/wheel/depth/filter/1": fenv(1800)}, fx(bass=0.3)),

    P("Pluck Bass", ["Bass", "Pluck", "Punchy"], "staccato lines; the wheel lengthens the pluck",
      "short filter env, keytracking", "blep",
      blep("saw", "pulse", mix=0.4, pw2=0.3, semi=-12),
      filter1("lp24", 220, 0.35, env=5200, d=190, s=0.0, r=150, vel=True, key=0.7),
      amp(2, 700, -30, 140), {"/mod/wheel/depth/filter/1": fenv(1600)}),

    P("Big Brass", ["Brass", "Bright", "Expressive"], "chords, play harder for more bite; wheel = vibrato",
      "filter env with velocity, swell", "blep",
      blep("saw", "saw", mix=0.5, fine=8), filter1("lp24", 800, 0.1, env=4800, a=70, d=800, s=0.55, r=300, vel=True),
      env1(2, 120), {"/mod/env/depth/pitch": vib(-0.6)},
      amp(45, 900, -2, 300), wheel_vibrato(0.3, 5.2), fx(chorus=0.2, reverb=0.15)),

    P("Poly Keys", ["Keys", "Warm"], "chords and comping; wheel = vibrato",
      "classic poly keys: pulse, slow PWM, chorus", "blep",
      blep("pulse", "saw", mix=0.3, pw1=0.42, fine=5),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.6), "/mod/2/depth/pw/1": xc(0.25)},
      filter1("lp24", 1500, 0.1, env=2600, d=900, s=0.15, vel=True, key=0.6),
      amp(3, 2600, -22, 420), wheel_vibrato(0.2, 5.5), fx(chorus=0.45, reverb=0.12)),

    P("Mellow EP", ["Keys", "Warm", "Clean"], "soft playing; the wheel adds tremolo",
      "env 1 -> OSC mix for the tine, velocity -> filter, tape delay", "blep",
      blep("tri", "sine", mix=0.1, semi=24), env1(2, 350, vel=True), {"/mod/env/depth/osc2vol": xc(0.75)},
      filter1("lp12", 1600, 0.0, vel=False, key=0.6), {"/mod/vel/depth/filter/1": fenv(3500)},
      amp(2, 3200, -30, 450), wheel_tremolo(0.4, 4.8), fx(delay=0.18, feedback=0.3, time=375, reverb=0.12)),

    P("Two Filters Sing", ["Voice", "Airy"], "held notes; the wheel shifts the vowel",
      "parallel BP + BP, filter 1-2 mix", "blep",
      blep("saw", "saw", mix=0.5, fine=5), {"/filter/parallel": routing("parallel"), "/filter/parallelmix": 0.5},
      filter1("bp", 650, 0.8, key=0.3), filter2("bp", 1100, 0.8, key=0.3),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.25), "/mod/2/depth/filter/2": xc(0.25)},
      {"/mod/wheel/depth/filter/1": fenv(500), "/mod/wheel/depth/filter/2": fenv(1500)},
      amp(150, 600, 0, 700), fx(reverb=0.3, chorus=0.2, spread=0.4)),

    P("Two-Way Split", ["Synth", "Bright"], "chords; the wheel moves toward OSC 2",
      "per-oscillator filter routing: OSC 1 -> LP, OSC 2 -> HP, spread", "blep",
      blep("saw", "pulse", mix=0.5, pw2=0.35, semi=12), {"/filter/parallel": routing("perosc"), "/filter/parallelmix": 0.5},
      filter1("lp24", 500, 0.3, env=2500, d=450, s=0.2, vel=True), filter2("hp", 1800, 0.25),
      {"/mod/wheel/depth/osc2vol": xc(0.45)}, amp(3, 700, -4, 350), fx(spread=0.6, chorus=0.2, reverb=0.15)),

    P("Ring Bell", ["Bell", "Metallic"], "single notes and slow chords; wheel = vibrato",
      "ring modulation at a non-integer ratio", "blep",
      blep("sine", "sine", mix=0.6), {"/osc/2/am": ring(2.41)},
      filter1("lp12", 6000, 0.0, vel=False, key=0.5), {"/mod/vel/depth/filter/1": fenv(4000)},
      amp(2, 3500, None, 2200), wheel_vibrato(0.15, 5.0), fx(reverb=0.3)),

    P("Noise Snare", ["Perc", "Bright", "Punchy"], "play around C3; the wheel brightens",
      "noise, HP filter, short amp env, velocity", "blep",
      blep("tri"), {"/osc/noiselevel": x(0.25)}, env1(2, 60), {"/mod/env/depth/pitch": vib(7)},
      filter1("hp", 350, 0.0, env=2500, d=120, vel=True, key=0.3), {"/mod/wheel/depth/filter/1": fenv(3000)},
      amp(1, 260, None, 160), fx(reverb=0.12)),

    P("Zap Kick", ["Perc", "Punchy"], "low notes (C1-C2); the wheel adds a click",
      "pitch sweep from two mod envelopes, fast decay", "blep",
      blep("sine"), env1(2, 70, vel=True), env2(2, 30), {"/mod/env/depth/pitch": 1.0, "/mod/env/2/depth/pitch": 1.0},
      {"/mod/wheel/depth/noise": xc(0.25)}, amp(1, 600, None, 200), fx(drive=0.2)),

    P("Loop Gate", ["FX", "Synth", "Evolving"], "hold chords; the gate repeats, the wheel opens the filter",
      "amp envelope loop as a rhythmic gate, digital delay", "blep",
      blep("saw", "saw", mix=0.5, fine=7), {"/amp/env/loop": on()},
      filter1("lp24", 1400, 0.3, env=2500, d=200, s=0.0, vel=True), {"/filter/1/env/loop": on()},
      amp(2, 450, 0, 300), {"/mod/wheel/depth/filter/1": fenv(4500)},
      fx(delay=0.25, feedback=0.4, time=330, time_r=495, digital=True, reverb=0.1)),

    P("S&H Bleeps", ["FX", "Evolving"], "hold a note; the wheel speeds up the steps",
      "S&H LFO -> filter, LFO 2 -> LFO 1 rate", "blep",
      blep("pulse", pw1=0.3),
      {"/mod/1/amount": 1.0, "/mod/1/type": lfo_shape("sh"), "/mod/1/rate": lfo_hz(7), "/mod/1/depth/filter/1": xc(0.85),
       "/mod/2/amount": 1.0, "/mod/2/type": lfo_shape("tri"), "/mod/2/rate": lfo_hz(0.1), "/mod/2/depth/lforate": xc(3 / 500)},
      filter1("lp12", 1400, 0.7, vel=True), {"/mod/vel/depth/filter/1": fenv(1500)},
      {"/mod/wheel/depth/lforate": xc(8 / 500)}, amp(3, 400, 0, 300),
      fx(delay=0.3, feedback=0.45, time=250, time_r=375, digital=True)),

    P("Theremin", ["Lead", "Expressive", "Airy"], "slow melodies; wheel = vibrato, pressure opens it",
      "glide, wheel vibrato, pressure -> filter", "blep",
      blep("sine", "tri", mix=0.15), {"/osc/mono": on(), "/osc/gliderate": x(0.25)}, wheel_vibrato(0.4, 5.8),
      filter1("lp12", 1800, 0.1, vel=True), {"/mod/press/depth/filter": fenv(3000)},
      amp(60, 400, 0, 350), fx(reverb=0.3, delay=0.18, feedback=0.3, time=420)),

    P("Tape Echo Lead", ["Lead", "Warm"], "phrases with space; wheel = vibrato",
      "tape delay with LFO 2 wobbling its time", "blep",
      blep("saw", "pulse", mix=0.4, pw2=0.4, fine=6), filter1("lp24", 2200, 0.15, env=2200, d=500, s=0.3, vel=True),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.35), "/mod/2/depth/delaytime": xc(0.12)},
      amp(5, 600, -2, 300), wheel_vibrato(0.3, 5.5), fx(delay=0.35, feedback=0.55, time=430)),

    P("Pressure Pad", ["Pad", "Expressive", "Slow"], "hold chords, press into the keys (or use the wheel)",
      "aftertouch -> filter and LFO, slow LFO 2 drift", "blep",
      blep("saw", "saw", mix=0.5, fine=-7), filter1("lp24", 800, 0.2, key=0.4),
      {"/mod/press/depth/filter": fenv(3500), "/mod/wheel/depth/filter/1": fenv(3500)},
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.07), "/mod/2/depth/pitch": vib(0.06)},
      {"/mod/1/rate": lfo_hz(5), "/mod/1/depth/pitch": vib(0.15), "/mod/press/depth/lfoamt": 1.0},
      amp(800, 1500, 0, 1500, vel=False), fx(reverb=0.3, chorus=0.3)),

    P("Satin Pad", ["Pad", "Warm", "Airy"], "long chords; the wheel brightens",
      "long release, big reverb", "blep",
      blep("tri", "saw", mix=0.45, fine=7), filter1("lp12", 2000, 0.05, key=0.4),
      {"/mod/wheel/depth/filter/1": fenv(4500)}, amp(1200, 2000, 0, 3000, vel=False),
      fx(reverb=0.45, chorus=0.4)),

    P("Hollow Sweep", ["Pad", "Hollow", "Evolving"], "hold chords; the sweep loops, the wheel adds depth",
      "looping mod env 1 sweeping the filter", "blep",
      blep("pulse", "pulse", mix=0.5, pw1=0.3, pw2=0.25, semi=7, fine=4),
      env1(3000, 4000, loop=True), {"/mod/env/depth/filter/1": fenv(3000), "/mod/wheel/depth/filter/1": fenv(2500)},
      filter1("lp24", 380, 0.5, key=0.4), amp(900, 1500, 0, 2000, vel=False), fx(reverb=0.35, chorus=0.25)),

    # ---------------------------------------------------------------- Wavetable
    P("Init Wavetable", ["Template", "Clean"], "one oscillator, Gap Saw: start here",
      "neutral wavetable starting point", "wt",
      wt("gapsaw", 0.5), amp(3, 400, 0, 200), wheel_vibrato()),

    P("Gap Saw Drift", ["Pad", "Evolving"], "hold chords; the wheel moves the wave",
      "Gap Saw positions drifting with LFO 2", "wt",
      wt("gapsaw", 0.3, pos2=0.6, mix=0.5, fine=6),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.08), "/mod/2/type": lfo_shape("tri"),
       "/mod/2/depth/wave/1": xc(0.3), "/mod/2/depth/wave/2": xc(-0.3)},
      {"/mod/wheel/depth/wave/1": xc(0.4), "/mod/wheel/depth/wave/2": xc(0.4)},
      filter1("lp24", 3000, 0.1), amp(600, 1500, 0, 1500, vel=False), fx(chorus=0.3, reverb=0.3)),

    P("Hollow Clarinet", ["Lead", "Hollow", "Expressive"], "melodies; breath via pressure or wheel",
      "Hollow set (odd harmonics), pressure -> filter", "wt",
      wt("hollow", 0.4), {"/osc/noiselevel": x(0.012)},
      filter1("lp12", 1200, 0.1, key=0.8, vel=True), {"/mod/vel/depth/filter/1": fenv(1200)},
      {"/mod/press/depth/filter": fenv(2500), "/mod/wheel/depth/filter/1": fenv(2500)},
      {"/mod/2/amount": 0.3, "/mod/2/rate": lfo_hz(5), "/mod/2/depth/pitch": vib(0.08)},
      amp(40, 300, -1, 160), fx(reverb=0.2)),

    P("Metal Mallets", ["Perc", "Bell", "Metallic"], "short notes; the wheel brightens the strike",
      "Metal set, mod env -> wave (bright strike, dark tail)", "wt",
      wt("metal", 0.15), env1(2, 450, vel=True), {"/mod/env/depth/wave": xc(0.6)},
      {"/mod/vel/depth/wave/1": xc(0.25), "/mod/wheel/depth/wave/1": xc(0.4)},
      filter1("lp12", 8000), amp(2, 1600, None, 900), fx(reverb=0.22)),

    P("Octave Organ", ["Organ", "Clean"], "chords; the wheel pulls the drawbars",
      "Octave set, wave on the mod wheel like drawbars", "wt",
      wt("octave", 0.25), {"/mod/wheel/depth/wave/1": xc(0.6)},
      {"/mod/2/amount": 0.0, "/mod/2/rate": lfo_hz(6.5), "/mod/2/depth/vol": xc(0.12), "/mod/wheel/depth/lfo2amt": 1.0},
      filter1("lp12", 5000, 0.0, key=0.5), {"/mod/vel/depth/filter/1": fenv(1500)},
      amp(5, 300, 0, 70, vel=False), fx(reverb=0.15, chorus=0.15)),

    P("FM Tine Piano", ["Keys", "Bright"], "play harder for more bark; wheel = tremolo",
      "FM set, velocity -> wave", "wt",
      wt("fm", 0.15), env1(2, 600, vel=True), {"/mod/env/depth/wave": xc(0.35), "/mod/vel/depth/wave/1": xc(0.35)},
      filter1("lp12", 6000, 0.0, key=0.5), amp(2, 3200, -36, 420), wheel_tremolo(0.35, 4.5),
      fx(chorus=0.2, reverb=0.12)),

    P("Talking Vowels", ["Voice", "Evolving"], "hold notes: each one walks u-o-a-e-i; wheel = vibrato",
      "Vowels set, mod env 2 -> wave", "wt",
      wt("vowels", 0.0, pos2=0.0, mix=0.5, fine=8), env2(1600, 800, 1.0, 600),
      {"/mod/env/2/depth/wave/1": xc(1.0), "/mod/env/2/depth/wave/2": xc(0.85)},
      filter1("lp12", 4500), amp(80, 400, 0, 500), wheel_vibrato(0.25, 5.2), fx(reverb=0.25, chorus=0.2)),

    P("Clavi Funk", ["Keys", "Bright", "Punchy"], "staccato riffs; the wheel is a wah",
      "Keys set, short env, BP filter, LFO wah on the wheel", "wt",
      wt("keys", 0.7), filter1("bp", 1100, 0.45, env=3000, d=200, s=0.0, vel=True, key=0.8),
      {"/mod/1/amount": 0.0, "/mod/wheel/depth/lfoamt": 1.0, "/mod/1/rate": lfo_hz(3.5), "/mod/1/type": lfo_shape("tri"),
       "/mod/1/depth/filter/1": xc(0.5)},
      amp(2, 1300, -18, 80), fx(drive=0.15)),

    P("Vowel x Metal", ["FX", "Metallic"], "held notes; the wheel shifts the ring ratio",
      "cross-set: OSC 1 Vowels, OSC 2 Metal, ring modulation, S&H on the wave", "wt",
      wt("vowels", 0.5, "metal", 0.4, mix=0.5), {"/osc/2/am": ring(1.5)},
      {"/mod/1/amount": 1.0, "/mod/1/type": lfo_shape("sh"), "/mod/1/rate": lfo_hz(3), "/mod/1/depth/wave/1": xc(0.5)},
      {"/mod/wheel/depth/ring": xc(0.25)}, amp(50, 500, 0, 600),
      fx(delay=0.3, feedback=0.45, time=330, time_r=440, digital=True, reverb=0.2)),

    P("Wave Sequencer", ["Synth", "Evolving"], "hold chords: the timbre steps; the wheel opens the filter",
      "looping mod envs -> wave position (rhythmic timbre)", "wt",
      wt("gapsaw", 0.1, "fm", 0.1, mix=0.4, fine=5),
      env1(2, 250, loop=True), env2(2, 375, loop=True),
      {"/mod/env/depth/wave": xc(0.8), "/mod/env/2/depth/wave/2": xc(0.7)},
      filter1("lp24", 2800, 0.3, vel=True), {"/mod/wheel/depth/filter/1": fenv(4000)},
      amp(3, 500, -1, 400), fx(delay=0.25, feedback=0.4, time=375, time_r=250, digital=True)),

    P("Octave Bass", ["Bass", "Punchy"], "low lines; the wheel brightens the wave",
      "Octave set: punch on small speakers", "wt",
      wt("octave", 0.3), {"/osc/mono": on()},
      filter1("lp24", 1800, 0.15, env=2500, d=220, s=0.1, vel=True, key=0.5),
      {"/mod/wheel/depth/wave/1": xc(0.45)}, amp(2, 500, -3, 120)),

    P("FM Bass", ["Bass", "Bright", "Punchy"], "funky lines; the wheel adds bite",
      "FM set with a short env -> wave", "wt",
      wt("fm", 0.25), {"/osc/mono": on(), "/osc/gliderate": x(0.03)}, env1(2, 160, vel=True),
      {"/mod/env/depth/wave": xc(0.5), "/mod/wheel/depth/wave/1": xc(0.4)},
      filter1("lp24", 2500, 0.1, env=2500, d=200, vel=True), amp(2, 450, -4, 110)),

    P("Alien Radio", ["Voice", "FX"], "hold a note; the wheel speeds up the chatter",
      "FM + Vowels, S&H on the waves, BP filter", "wt",
      wt("fm", 0.4, "vowels", 0.5, mix=0.5, fine=-12), {"/osc/noiselevel": x(0.03)},
      {"/mod/1/amount": 1.0, "/mod/1/type": lfo_shape("sh"), "/mod/1/rate": lfo_hz(6),
       "/mod/1/depth/wave/1": xc(0.6), "/mod/1/depth/wave/2": xc(0.7),
       "/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.2), "/mod/2/depth/filter/1": xc(0.4)},
      filter1("bp", 1400, 0.5, vel=True), {"/mod/vel/depth/filter/1": fenv(800)},
      {"/mod/wheel/depth/lforate": xc(10 / 500)}, amp(20, 500, 0, 500), fx(reverb=0.25, delay=0.2, time=290)),

    P("Metal Pad", ["Pad", "Metallic", "Slow"], "slow chords; the wheel morphs",
      "Metal set, LFO 2 moving both waves", "wt",
      wt("metal", 0.55, pos2=0.35, mix=0.45, semi=12, fine=5),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.12), "/mod/2/depth/wave/1": xc(0.25), "/mod/2/depth/wave/2": xc(0.25)},
      {"/mod/wheel/depth/wave/1": xc(0.4)}, filter1("lp24", 3500, 0.1),
      amp(1400, 2000, 0, 2500, vel=False), fx(reverb=0.4, chorus=0.3)),

    # ---------------------------------------------------------------- Additive
    P("Init Additive", ["Template", "Clean"], "one saw-like spectrum: start here",
      "neutral additive starting point", "add",
      add(1), amp(3, 400, 0, 200), wheel_vibrato()),

    P("Drawbar Organ", ["Organ", "Clean"], "chords; the wheel speeds up the rotary",
      "Odd/Even + Bright as drawbars, LFO 2 as rotary", "add",
      add(1, bright=0.45, oddeven=-0.4), env1(1, 25), {"/mod/env/depth/noise": xc(0.08)},
      {"/mod/2/amount": 0.35, "/mod/2/rate": lfo_hz(0.8), "/mod/2/depth/vol": xc(0.15),
       "/mod/2/depth/pitch": vib(0.04), "/mod/wheel/depth/lfo2rate": xc(6 / 500)},
      {"/mod/vel/depth/wave/1": xc(0.15)}, amp(4, 300, 0, 80, vel=False), fx(reverb=0.15, chorus=0.15)),

    P("Gamelan", ["Perc", "Bell", "Metallic"], "single notes; the wheel stretches the partials",
      "Stretch (inharmonic), spectral decay", "add",
      add(1, bright=0.66, stretch=0.6, pwdest="stretch"), add(2, bright=0.6, stretch=0.5),
      {"/osc/mix": 0.3, "/osc/2/tuning": semis(12), "/osc/add/decay": 0.3, "/osc/add/shimmer": 0.15},
      {"/mod/vel/depth/wave/1": xc(0.3), "/mod/wheel/depth/pw/1": xc(0.3)},
      amp(2, 4000, None, 2000), fx(reverb=0.3)),

    P("Choir Formant", ["Voice", "Airy"], "slow chords; the wheel moves the vowel",
      "Formant + Focus, shimmer", "add",
      add(1, bright=0.7, formant=0.45, focus=0.6, wavedest="formant"),
      add(2, bright=0.7, formant=0.5, focus=0.55, wavedest="formant"),
      {"/osc/mix": 0.5, "/osc/2/tuning/fine": cents(8), "/osc/add/shimmer": 0.4},
      {"/mod/wheel/depth/wave/1": xc(0.3), "/mod/wheel/depth/wave/2": xc(0.3)},
      {"/mod/1/amount": 1.0, "/mod/1/rate": lfo_hz(4.8), "/mod/1/depth/pitch": vib(0.08)},
      amp(300, 1000, 0, 1100), fx(reverb=0.4, chorus=0.3)),

    P("Comb Phaser Pad", ["Pad", "Evolving"], "hold chords; the wheel speeds up the sweep",
      "LFO -> Comb (moving notches)", "add",
      add(1, bright=0.65, comb=0.4, pwdest="comb"), add(2, bright=0.65, comb=0.4, pwdest="comb"),
      {"/osc/mix": 0.5, "/osc/2/tuning/fine": cents(7)},
      {"/mod/1/amount": 1.0, "/mod/1/type": lfo_shape("tri"), "/mod/1/rate": lfo_hz(0.15),
       "/mod/1/depth/pw/1": xc(0.35), "/mod/1/depth/pw/2": xc(-0.35)},
      {"/mod/wheel/depth/lforate": xc(1 / 500)}, amp(800, 1500, 0, 2000, vel=False), fx(reverb=0.35)),

    P("Glass Shimmer", ["Pad", "Bell", "Airy"], "chords; the wheel stretches the glass",
      "Shimmer + spectral decay", "add",
      add(1, bright=0.55, stretch=0.25, pwdest="stretch"), add(2, bright=0.5, stretch=0.25),
      {"/osc/mix": 0.4, "/osc/2/tuning": semis(12), "/osc/add/shimmer": 0.6, "/osc/add/decay": 0.15},
      {"/mod/wheel/depth/pw/1": xc(0.25)}, amp(200, 4000, -12, 3000, vel=False), fx(reverb=0.5, chorus=0.2)),

    P("Spectral Pluck", ["Pluck", "Bright"], "arpeggios; play harder for brighter",
      "fast spectral decay: a pluck without a filter", "add",
      add(1, bright=0.8), {"/osc/add/decay": 0.45, "/mod/vel/depth/wave/1": xc(0.3), "/mod/wheel/depth/wave/1": xc(-0.3)},
      amp(2, 1500, -26, 400), fx(reverb=0.18, delay=0.15, time=375)),

    P("Additive Flute", ["Lead", "Airy", "Expressive"], "melodies; pressure brightens, wheel = vibrato",
      "odd-heavy spectrum, breath noise, pressure -> Bright", "add",
      add(1, bright=0.35, oddeven=-0.6), {"/osc/noiselevel": x(0.012)},
      {"/mod/press/depth/wave/1": xc(0.3), "/mod/vel/depth/wave/1": xc(0.15)},
      amp(60, 300, -1, 220), wheel_vibrato(0.25, 5.0), fx(reverb=0.25)),

    P("Stretched Piano", ["Keys"], "play it like a piano; wheel = tremolo",
      "slight stretch, spectral decay, velocity -> Bright", "add",
      add(1, bright=0.6, stretch=0.12), add(2, bright=0.55, stretch=0.12),
      {"/osc/mix": 0.4, "/osc/2/tuning/fine": cents(3), "/osc/add/decay": 0.3, "/mod/vel/depth/wave/1": xc(0.3)},
      amp(2, 4000, -40, 450), wheel_tremolo(0.3, 4.5), fx(reverb=0.15)),

    P("Bell Tower", ["Bell", "Metallic"], "slow single notes; the wheel moves the comb",
      "Stretch + Comb, long reverb", "add",
      add(1, bright=0.6, stretch=0.9, comb=0.3, pwdest="comb"), add(2, bright=0.55, stretch=0.8),
      {"/osc/mix": 0.35, "/osc/2/tuning": semis(7), "/osc/add/decay": 0.2},
      {"/mod/wheel/depth/pw/1": xc(0.3), "/mod/vel/depth/wave/1": xc(0.2)},
      amp(2, 6000, None, 4000), fx(reverb=0.55)),

    P("Formant Bass", ["Bass", "Punchy"], "low lines; the wheel opens the formant",
      "low formant, key and env -> formant", "add",
      add(1, bright=0.65, formant=0.3, focus=0.7, wavedest="formant"), {"/osc/mono": on()},
      env1(2, 220, vel=True), {"/mod/env/depth/wave": xc(0.3), "/mod/key/depth/wave/1": xc(0.2),
                               "/mod/wheel/depth/wave/1": xc(0.3)},
      amp(2, 500, -3, 120)),

    P("Spectrum Sweep", ["FX", "Evolving"], "hold a chord and listen; the wheel speeds it up",
      "every spectrum control on the matrix: Bright, Formant, Stretch, Comb", "add",
      add(1, bright=0.6, formant=0.5, focus=0.5, wavedest="bright", pwdest="formant"),
      add(2, bright=0.6, comb=0.3, wavedest="stretch", pwdest="comb"),
      {"/osc/mix": 0.5, "/osc/2/tuning": semis(7)},
      {"/mod/1/amount": 1.0, "/mod/1/type": lfo_shape("tri"), "/mod/1/rate": lfo_hz(0.2),
       "/mod/1/depth/wave/1": xc(0.3), "/mod/1/depth/wave/2": xc(0.3),
       "/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.13), "/mod/2/depth/pw/1": xc(0.35), "/mod/2/depth/pw/2": xc(0.4)},
      {"/mod/wheel/depth/lforate": xc(1.5 / 500), "/mod/wheel/depth/lfo2rate": xc(1 / 500)},
      amp(300, 1000, 0, 1500, vel=False), fx(reverb=0.35, delay=0.2, time=500)),

    # ---------------------------------------------------------------- Exciter
    P("Init Exciter", ["Template", "Clean"], "a plain plucked string: start here",
      "neutral exciter starting point", "exc",
      strings(0.5, 0.3, 4.0), amp(2, 400, 0, 400), wheel_vibrato()),

    P("Nylon Guitar", ["Pluck", "Warm"], "fingerpicking; wheel = vibrato",
      "Damping, Position mid", "exc",
      strings(0.35, 0.45, 3.0, 0.18, mix=0.3, fine=3), filter1("lp12", 3000, 0.0, key=0.5),
      {"/mod/vel/depth/filter/1": fenv(3000)}, amp(2, 400, 0, 300), wheel_vibrato(0.2, 5.0), fx(reverb=0.15)),

    P("Twelve String", ["Pluck", "Bright"], "strummed chords; wheel = vibrato",
      "String 2 an octave up with its own Excite and Damping", "exc",
      strings(0.55, 0.35, 4.0, 0.2, excite2=0.8, damping2=0.2, decay2=3.0, mix=0.45, semi=12, fine=4),
      filter1("lp12", 5000, 0.0), {"/mod/vel/depth/filter/1": fenv(4000)},
      amp(2, 400, 0, 350), wheel_vibrato(0.15, 5.0), fx(chorus=0.3, reverb=0.15)),

    P("Harp", ["Pluck", "Airy"], "arpeggios and glissandi; wheel = vibrato",
      "long decay, soft excite, reverb", "exc",
      strings(0.2, 0.35, 7.0, 0.25), filter1("lp12", 4500, 0.0), {"/mod/vel/depth/filter/1": fenv(3000)},
      amp(2, 400, 0, 2500), wheel_vibrato(0.12, 5.0), fx(reverb=0.45)),

    P("Koto", ["Pluck", "Bright"], "pentatonic lines; the wheel bends up",
      "pluck near the bridge, slight pitch env", "exc",
      strings(0.65, 0.25, 2.5, 0.1), env1(2, 120), {"/mod/env/depth/pitch": vib(0.3)},
      {"/mod/wheel/depth/pitch": vib(2)}, filter1("lp12", 7000, 0.0), {"/mod/vel/depth/filter/1": fenv(3000)},
      amp(2, 400, 0, 400), fx(reverb=0.2)),

    P("Muted Bass", ["Bass", "Dark", "Punchy"], "bass lines; the wheel opens it",
      "high damping, short decay", "exc",
      strings(0.5, 0.45, 0.9, 0.12), filter1("lp24", 1800, 0.1, key=0.5), {"/mod/vel/depth/filter/1": fenv(1500),
                                                                   "/mod/wheel/depth/filter/1": fenv(2000)},
      amp(2, 400, 0, 180), fx(bass=0.25)),

    P("Power Chord", ["Pluck", "Dirty"], "single notes become fifths; the wheel opens the filter",
      "String 2 a fifth up, overdrive", "exc",
      strings(0.6, 0.3, 5.0, 0.15, mix=0.45, semi=7), filter1("lp24", 3000, 0.2),
      {"/mod/vel/depth/filter/1": fenv(1500), "/mod/wheel/depth/filter/1": fenv(4000)},
      amp(2, 400, 0, 300), fx(drive=0.55, reverb=0.12)),

    P("Wah Guitar", ["Pluck", "Expressive", "Dirty"], "riffs; the wheel (or pressure) is the wah pedal",
      "mod wheel -> BP filter", "exc",
      strings(0.6, 0.25, 4.0, 0.2), filter1("bp", 600, 0.7, key=0.3),
      {"/mod/wheel/depth/filter/1": fenv(2500), "/mod/press/depth/filter": fenv(2500),
       "/mod/vel/depth/filter/1": fenv(500)},
      amp(2, 400, 0, 300), fx(drive=0.4)),

    P("Kalimba", ["Perc", "Warm"], "melodies in the middle; wheel = tremolo",
      "high damping, short decay, Position", "exc",
      strings(0.15, 0.4, 1.2, 0.15), filter1("lp12", 5000, 0.0), {"/mod/vel/depth/filter/1": fenv(3000)},
      amp(2, 400, 0, 400), wheel_tremolo(0.35, 6.0), fx(reverb=0.2)),

    P("Bowed Cello", ["Strings", "Expressive"], "slow legato lines; wheel = vibrato",
      "a long-ringing string under a slow amp swell", "exc",
      strings(0.55, 0.4, None, 0.12, mix=0.3, fine=-4), filter1("lp12", 2400, 0.1, key=0.6),
      {"/mod/vel/depth/filter/1": fenv(1200)}, amp(250, 400, 0, 600), wheel_vibrato(0.25, 5.2), fx(reverb=0.3)),

    P("Resonant String", ["FX", "Metallic"], "single notes; the wheel moves the resonance",
      "SVF resonance on a string", "exc",
      strings(0.9, 0.1, 6.0), filter1("bp", 1500, 0.9, key=0.6),
      {"/mod/2/amount": 1.0, "/mod/2/rate": lfo_hz(0.1), "/mod/2/depth/filter/1": xc(0.3),
       "/mod/wheel/depth/filter/1": fenv(3000), "/mod/vel/depth/filter/1": fenv(800)},
      amp(2, 400, 0, 1200), fx(reverb=0.4)),

    P("Sitar Buzz", ["Pluck", "Bright", "Metallic"], "drones and melodies; the wheel bends up",
      "Position near the end + filter drive + sympathetic string", "exc",
      strings(0.7, 0.15, 6.0, 0.03, excite2=0.9, damping2=0.1, mix=0.25, semi=12),
      filter1("bp", 1800, 0.45, key=0.7, drive=0.6), {"/mod/wheel/depth/pitch": vib(1),
                                                       "/mod/vel/depth/filter/1": fenv(1500)},
      amp(2, 400, 0, 900), fx(reverb=0.2)),
]
