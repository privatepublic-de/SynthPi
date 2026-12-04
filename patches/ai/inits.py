# The four init patches (Claude, 2026-12-04), built by tools/ai_patches.py --set inits.
#
# patches/BRIEF.md: neutral starting points, one per engine, tagged Template,
# levelled against the bank. One oscillator (OSC 2 at mix 0, so it is paused
# and costs nothing), filter 1 on but open with no envelope, a plain envelope,
# velocity on, no effects. The wheel is a gentle vibrato, the only polite
# wheel in the bank (house rules: the wheel does something).

PATCHES = [
    P("Init VA", ["Template"], "a plain saw to start from; the wheel is a gentle vibrato",
      "one band-limited saw, an open filter, no effects", "blep",
      blep("saw", "saw", mix=0.0),
      filter1("lp24", 12000, 0.0),
      wheel_vibrato(0.25, 5.5),
      amp(3, 400, 0, 250)),

    P("Init Table", ["Template"], "the gap-saw set at its middle frame; the wheel is a gentle vibrato",
      "one wavetable oscillator, an open filter, no effects", "wt",
      wt("gapsaw", 0.5, mix=0.0),
      filter1("lp24", 12000, 0.0),
      wheel_vibrato(0.25, 5.5),
      amp(3, 400, 0, 250)),

    P("Init Additive", ["Template"], "a hollow additive spectrum to start from; the wheel is a gentle vibrato",
      "one additive oscillator, rounder than a saw, odd partials favoured, a touch of shimmer, an open filter, no effects", "add",
      add(1, bright=0.45, oddeven=-0.5),
      {"/osc/mix": 0.0, "/osc/add/shimmer": 0.25},
      filter1("lp24", 12000, 0.0),
      wheel_vibrato(0.25, 5.5),
      amp(3, 400, 0, 250)),

    P("Init Exciter", ["Template"], "a plain plucked string to start from; the wheel is a gentle vibrato",
      "one string excited by a soft sine/saw burst, plucked a fifth of the way along, a three-second decay, an open filter, no effects", "exc",
      strings(excite1=0.25, damping1=0.35, decay1=3.0, position1=0.2),
      {"/osc/mix": 0.0},
      filter1("lp24", 12000, 0.0),
      wheel_vibrato(0.25, 5.5),
      amp(1, 400, 0, 250)),
]
