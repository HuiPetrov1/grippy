# Rep counting from a stationary phone camera — FINAL REPORT

## Run 6 (2026-12-02): the plates, and nothing else

**Why.** The first real set (wrist extension with a strap, 4 kg): small black plates on a light floor at the very
bottom of a portrait picture, partly cut off, lifted about 1.5 % of the picture's height per rep (less than one cell
of the 64x48 picture), while the forearm, hand and body moved far more. The tile counter (run 5) followed what moved
most, the old counters followed movement in general: "47 reps" in 25 s, the hand followed, reps late and in bursts.

**Change** (`camera/PlateTracker.kt`, reference `.lab/plate/plate.py`; the old counters are no longer used):
- Find, on a ~120-cell-wide small picture (made in the same pass as the other small pictures): blobs darker than
  their surroundings at three levels, a strap cut off first (opening across), kept when compact, plate-sized and
  low in the picture; pieces of a bigger non-plate blob (trouser legs) marked down. On the real set's resting frame
  the plates score 0.41 (first), a dark block 0.36, a gripper handle 0.25; before this scoring they were 6th.
- Follow at the camera's resolution (1280x960 always now): a reference patch with room above the plate (its top
  edge pins the height; the bottom may be cut off), normalised cross-correlation, coarse then pixel steps, parabola:
  a fraction of a pixel. Never updated while it moves: no drift. If the plate changes its look (tips, is covered),
  its look of a moment ago takes over until the reference matches again.
- The phone's shake from still, edged patches of the room (median of at least two agreeing; chosen after a second
  of watching what moves) and taken out.
- Count at the turn: a rise of at least max(3.5 % of the plate's width, 2.5 px, 7 x the height's noise, 35 % of the
  usual rise), counted when it has come back down 30 % of it; the next rep needs 60 % of the way down first.
- Up to 4 candidates followed until one lifts; one that lifts like a weight and looks somewhat like plates is the
  weight; otherwise the best-looking one. Nothing else is ever counted: without the plates, the hint "Can't see the
  weight: move the camera so the plates are in the picture" and no count.
- One count: the main phone's reps, the TV's count and the reps measured for the TV (LiveSet) are the same reps.

**Bench** (`.lab/plate/bench.py`, made-up sets of the real scene at 960x1280, 30 fps, 25 reps unless said; noise,
exposure flicker and a wandering shake of about 1-2 px in all; "late" = counted after the true top (middle of the
hold), median / worst; height = rms error of the drawn height against the plate's true height after one offset):

| set | true | counted | late (s) | height (px) |
|---|---|---|---|---|
| base: lift 1.5 % (19 px), plate 0.19 of the width, cut off at the edge | 25 | 25 | 0.31 / 0.37 | 0.18 |
| tiny: lift 1 % (13 px), smaller plate, noise 6 | 25 | 25 | 0.27 / 0.34 | 0.22 |
| big: lift 3 % | 25 | 25 | 0.27 / 0.36 | 0.26 |
| edge: plate more than half cut off | 25 | 25 | 0.29 / 0.37 | 0.19 |
| shake: 3 px wandering shake, rotation, flicker 8 % | 25 | 25 | 0.29 / 0.37 | 0.51 |
| fast: 40 reps of 0.5-0.7 s | 40 | 40 | 0.14 / 0.18 | 0.23 |
| slow: 10 grinding reps, holds of 0.3-1 s | 10 | 10 | 0.81 / 0.83 (the hold) | 0.24 |
| far: everything half the size (lift 10 px) | 25 | 25 | 0.30 / 0.38 | 0.29 |
| far and 1 % (6 px lifts), noise 6 | 25 | 25 | 0.30 / 0.38 | 0.23 |
| swing: the plate swings 25 px sideways | 25 | 25 | 0.29 / 0.36 | 0.22 |
| big body: sway 70 px, hand 5x the lift | 25 | 25 | 0.30 / 0.38 | 0.20 |
| dim: a third of the light, noise 7 | 25 | 25 | 0.30 / 0.37 | 0.31 |
| tilted phone (4 degrees) | 25 | 25 | 0.30 / 0.39 | 2.26 |
| tip: a single plate tips up as it is lifted | 25 | 25 | 0.39 / 0.46 | 6.2 (reads its top edge) |
| no plates in view, the arm "lifting" | 0 | 0 | - | - |
| plates still, arm and body moving | 0 | 0 | - | - |

No rep was counted twice and none came in a burst (each is counted on its own frame, 0.14-0.4 s after its top).

**Lab clips** (internet videos; plates hanging at mid-height from a strap, mostly in front of dark clothes): these
are not the scene this is for, and it does not do well on them: plateA 1 of 6, plateB 3 of 14, redP (a red plate)
7 of 10, plateC 5 where 0 or 2 is right, pronDrop 0 of 3. The hanging plate is part of the dark-clothes blob and
ranks low; legs and sleeves bobbing with the reps were taken for the weight until `MOVE_SCORE` stopped it (a run
without it "counted" plateB's 14 from the man's legs). Following movement in general would count them, and that is
exactly what the person does not want.

**Parity.** `PlateBenchTests` replays three clips (two made-up, plateB) frame by frame through the Kotlin port
against plate.py: the same count on every frame, heights identical (0.000 px rms) on two, 0.08 px rms on the shaking
one. Cost: 0.4 ms a frame for the tracker at 960x1280 on this PC's JVM (about 335 000 patch samples compared a
frame while 4 candidates and 4 anchors are followed; once the weight has two reps in a set only it is followed);
estimated 2-4 ms on a mid-range phone, plus the existing small-picture pass.

**Not verified.** No real footage of the scene moving: the recorder got only the other agent's simulator and test
pictures. The real resting frame is the only real picture the finder was checked on. Unknown: whether the real
plates tip when lifted, whether the strap and a foot cover them, the real noise, the phone's real shake, the real
frame rate with 1280x960 analysis always on. The v6 trace (`eval.py --plate`) shows all of it after the next set.

Status: final (run 3, 2026-11-23). Everything below was measured with the files in this folder; what could not be
verified is listed at the end.

## Run 5 (2026-11-29): follow the weight

**Why.** On the user's real sets (strap over the knuckles, weight hanging from it; wrist extension,
pronation, supination, "rising") the count was wrong most of the time, a supination set counted 0, and
arm movement after the weight was put down was counted. Every screenshot from the phones says "Following
the movement" with an empty camera view: the hand model never found the hand there, so everything hung on
the whole-picture counters. Those follow any change of brightness anywhere, do not know which way the
movement goes, and need it to be a real share of the whole picture's contrast (`PICTURE_MIN_RANGE`).

**Change.** A seventh counter, used in preference to the others once it has found its movement in a set
(`FlowField`, `Zig`, `WeightCounter`; the count is then its count alone):
- The frame at 64x48 (buffer orientation), blurred once (1 2 1). Per frame, for 165 overlapping 8x8-cell
  tiles, how far the tile's contents moved (Lucas-Kanade, a second pass at half size for more than 0.7
  cells a frame); only the component along the real vertical is kept (the phone's gravity sensor says
  which buffer axis that is).
- The direction of greatest movement among the tile speeds of the last 6 s picks the tiles that move
  together; their weighted mean speed, summed over time, is the followed position in cells.
- Those tiles must move the same way (|sum of weights| / sum of |weights| >= 0.7). A lifted weight:
  0.74-1.0 everywhere. A weight that only swings sideways leaks into the vertical measure at its two ends
  with opposite signs (0.0-0.45): without the blur and this rule, 20 s of pure swinging counted 16.
- A rep is a rise of 0.3 x the usual swing above the lowest point since the last rep and a return of 0.5
  of it (`Zig`): the level does not matter, so drift (the summed speed drifts) and slow sway do not
  either. 3 alike reps to start, then each is counted as it comes back down.
- A rep must be 0.4-2.5 x the usual size, 0.4-3 x the usual time, and the followed tiles must carry at
  least half their usual share of all vertical movement in the picture.
- The position leaves the reps' band by 2.5 usual swings: the weight was put down. Counting stops and
  resumes only for 5 alike reps in the same place, at the same size and pace. A rep after a break of
  3 usual rep-to-rep times is held until a second one follows.

**Data** (private testing only, not redistributed; sources in `weightlab/clips.json`): three clips of a
plate hanging from a strap, lifted by the hand or wrist (truth for the main one from the height of the dark
plate against a white wall, independent of the flow), one of a heavy pronation off a table that ends with
the weight put down and the lifter walking about, each also sped up 2x and 3x, at 15 and 10 frames a
second, with every 4th frame lost, with the phone upright and lying, and with noise. Made-up sets
(`weightlab/synth.py`): a real frame as the room, a flat-lying plate on a strap moving 4-40 pixels of a
480x640 picture, with a pendulum swing, a swaying body, exposure flicker, a slow bob of the whole arm, a
rest, the weight put down and an arm waved about afterwards.

"old" = the counters before this run with no hand found, as on the user's phone.

| set | true | old | new |
|---|---|---|---|
| plate on a strap, main clip (27 s) | 14 | 8 | **14** |
| same, 2x / 3x faster, 15 / 10 fps, every 4th frame lost; each also with noise | 14 | - | 14 each |
| same, upright crop (the plate large in the picture) / and 3x faster (10 cells in 0.4 s) | 14 | - | 13 / 12 |
| plate on a strap, second clip (12 s, small swing) | 6-7 | 6 | 6 |
| red plate, pronation/rise, upright (27 s); also 2x, 3x, 15 fps, lying | 10 | 10 | 10 each |
| heavy pronation, then put down and walking about | 3-4 | 0 | 3, none after the put-down |
| two slow heavy reps, then put down | 2 | 0 | 0 (under 3 reps) |
| made-up: 40 reps of 4 px (0.4 cell), also in a dim picture | 40 | 0 | **40 / 40** |
| made-up: 30 twitchy reps of 6 px at 0.8 s | 30 | 0 | **30** |
| made-up: 40 reps on a slow bob twice their size | 40 | 6 | 39 |
| made-up: 30 reps, weight swinging sideways 1.5x its lift, body swaying | 30 | 32 | 30 |
| made-up: 30 reps with the weight swinging 3.5x / 6x its lift | 30 | - | 30 / 30 |
| made-up: no reps, the weight only swings sideways for 20 s | 0 | 17 | weight counter 0 (*) |
| made-up: 30 / 40 / 50 reps of 30 / 8 / 12 px at 1.0 / 1.0 / 0.5 s | 30 / 40 / 50 | 30 / 40 / 50 | 30 / 40 / 50 |
| made-up: 8 slow reps (4 s each) | 8 | 8 | 8 |
| made-up: 30 reps with an 8 s rest in the middle | 30 | 30 | 30 |
| made-up: 25 reps, weight put down, arm waved over the same spot / beside it / shaken | 25 | 25-27 | **25 each** |
| made-up: nothing moves | 0 | 0 | 0 |

(*) With no weight found the old counters take over, as before this run, and they count the swinging
(17). The phones then show "No weight seen: following any movement" instead of "Following the weight".

**Known failures.**
- Reps riding a bob of the arm 2.5 times their own size: 3 of 40 (the old counters: 0).
- An arm waved up and down 9 times with no weight anywhere: counted as 9 (it is a thing going up and
  down). Before a set this cannot be told from reps.
- Fewer than 3 reps are never counted; big fast movements near the camera lose reps (12 of 14 above).
- The weight has to be in the picture. If it is not, the old counters do the counting as before.

**Not verified.** Nothing here ran on the user's phones or sets: the gravity-based choice of the vertical
axis, the real frame rate with the extra work per frame, and the user's own framing are untested. The
phone now keeps v4 traces (the 64x48 picture too), so a real set replays exactly with `eval.py --bin3`.

## Run 4 (2026-11-24): quick, small reps

**Why.** The first real set on the phone (wrist extensions with a strap, ~1 rep a second, a few degrees)
counted 5 in 106 s. The live signal showed ~10 s swings with the quick reps riding on top: the counter
followed a slower, bigger movement. Two phone-side faults made it worse: the 32x24 grid was made by
sampling ~4 pixels per cell (`createScaledBitmap`), not averaging the block like the lab's `INTER_AREA`
(noise ~8x higher, small movements alias into flicker), and the picture ran only as fast as the hand
model (one thread).

**Changes.**
- Phone: the grid averages every pixel of its block; the picture is counted on every camera frame (asked
  for at a steady 30/s) and the hand model runs on its own thread on the newest free frame
  (`push_picture` / `push_hands`). Traces are v3 (`--bin3` replays exactly what the phone counted).
- Counter: a second, "fast" counter per signal on the features minus their straight-line trend over the
  last 1.0 s, counting only reps whose away part lasts 0.15-1.0 s (smoothing 0.06 s, band 0.10). Removing
  the trend splits slow reps into bumps (1.6-2.3x the true count), so a fast counter may lead only with
  >= 8 reps, >= 3x the best slow count and an even rhythm (gap spread <= 0.3 of the mean; split slow reps of
  a gripper set: 0.37+). At the end of a set the reps kept are the leader's own.

**Data** (private testing only, not redistributed): a 46 s wrist-curl burnout of ~83 partial reps at
2 per second where the fist moves ~1 pixel at 360p (truth from optical flow on the fist: 83 cycles), a
14.5 s reverse-curl set of 10 reps at 1.4 s, the 21 scored clips sped up 2x and 3x, and synthetic sets
(40-66 quick reps under a slow sway 0-5x their size; a whole-picture scene swaying +-2 cells with a block
bobbing 0.6 cell at 1/s).

| | before | after |
|---|---|---|
| burnout, ~83 reps (hands seen every 2nd frame) | 13 | **64** |
| reverse curls, 10 reps | 9 | 9 (slow counter) |
| synthetic picture sway + 45 quick reps | 0 | **43** |
| synthetic 40 reps under a sway 1.7x / 5x their size | 0 / 0 | **41 / 40** |
| 21 clips x base, q320, drop5, ramp, pause, pause4x | as section 3 | **identical** |
| 21 clips sped up 2x / 3x (exact of 21) | 19 / 16 | 19 / 16 |

Rejected along the way: subtracting the plain 1.5 s mean (0 of 40 under a sway; burnout 36), a 1.5 s or
2.0 s trend window (burnout 47 / 58, big sway 26 / 3 of 40), fast counters without the lead rule (split
slow reps: 13 of 21 exact).

**Still open.** The burnout stays ~20 reps short: its fist moves about one pixel and many partials are
smaller than the band. Nothing here was measured on the user's own sets yet; the phone keeps v3 traces
for that.

## 1. Bottom line

- **Recommended method** (reference: `repcounter.py`): three counters run side by side — one on the whole picture
  (32x24 brightness grid), one on each of up to two hand tracks (MediaPipe landmarks, wrist-relative). Each counter
  learns the main movement direction, **holds back until 3 alike reps** have happened (then counts them at once),
  then counts every return to the home side live. The set's count is the **highest of the three counts**; the
  on-screen signal and the reps reported follow whichever counter leads.
- **Accuracy, base variant (15 fps), 21 scored clips (17 with reps + 4 negatives):**
  - Tune clips (10): **9 exact, 1 within 1** (gripper set 17 vs 14-16 accepted), 0 worse.
  - Held-out clips (11): **10 exact**, 0 within 1, **1 worse** (the adversarial ball-massage negative: 7 counted, 0 true).
  - Stress variants q320 / drop5 / ramp: 20 of 21 exact each (only the ball massage fails).
  - Your draft (ported, with your new seed and moving-hand pick): 11 of 21 exact (tune 6/10, held-out 5/11).
- **Timing:** reps after the first three are reported on the frame the movement comes home: median 0.04 s,
  90th percentile 0.24 s after the labelled finish (max 1.0 s, a gripper rep after a 6 s hold). The first 3 reps of a
  set are reported together, at most 0.4 s after the 3rd one finishes (so the 1st rep is reported ~2 rep-times late).
- **Known failures:** a repeating non-exercise movement (rolling a ball along the forearm) is counted; a set of
  fewer than 3 reps is never counted; a pause longer than ~10 s before the 3rd rep loses the reps before it.

## 2. Data

- 26 clips (YouTube/Pexels, private offline testing), trimmed, analysed at 15 fps: 17 scored (8 tune, 9 held-out),
  4 negatives (2 tune, 2 held-out), 1 ambiguous (hammer_rot_medium: 3 or 6 accepted, reported but not scored),
  4 dropped (cannot be labelled). Ground truth in `videos/labels.json` (rep finish times read off contact sheets;
  `accepted_counts` lists every defensible count). Notes in `tools/labels_notes.md`.
- Variants (built by `tools/extract.py`, all clips): **base**; **q320** (frame shrunk to 320 wide before the hand
  detector); **drop5** (every 5th frame dropped, ~12 fps with gaps); **ramp** (brightness 1.0 -> 0.55 -> 1.30 like
  auto-exposure). Built in `eval.py`: **pause** (the set frozen for 15 s right after the middle rep, with sensor noise
  measured on still moments of the real clips: grid sigma 0.4 grey levels, landmarks sigma 0.005 hand lengths) and
  **pause4x** (same, 4x noise).
- Tune vs held-out: values were chosen on tune clips only. The one-at-a-time sweep (section 7) shows results are flat
  around nearly every value, so the held-out numbers are not the product of tuning.

## 3. Accuracy

Counts per clip. "(±1)" = within 1 of an accepted count, "✗" = worse. The draft port is replayed with `begin(0)`
before the first frame. "picture only" = the reference's picture counter alone (= the run-2 "reworked counter").

| clip | split | true (accepted) | draft port | picture only | **reference** | q320 | drop5 | ramp | pause | reference base: missed / extra rep finishes (s) |
|---|---|---|---|---|---|---|---|---|---|---|
| rwc_close_db  | tune | 4 (4) | 4 | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| rwc_eccentric_helper  | heldout | 2 (2,3) | 3 | 3 | **3** via picture | 3 | 3 | 3 | 0 ✗ | [] / [8.1] |
| wc_palmsdown_close  | heldout | 3 (3) | 3 | 3 | **3** via picture | 3 | 3 | 3 | 0 ✗ | [] / [] |
| wext_close_db  | tune | 4 (4) | 0 ✗ | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| ruldev_db_top  | heldout | 4 (4) | 0 ✗ | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| raddev_plate  | heldout | 6 (5,6) | 5 | 4 (±1) | **6** via hand A | 6 | 6 | 6 | 6 | [] / [] |
| wflex_db_close  | tune | 7 (7) | 2 ✗ | 7 | **7** via picture | 7 | 7 | 7 | 7 | [] / [] |
| wfe_noobj_close  | tune | 4 (4) | 3 (±1) | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| wfe_noobj_medium  | heldout | 8 (8) | 0 ✗ | 8 | **8** via picture | 8 | 8 | 8 | 8 | [] / [] |
| raddev_hammer_close  | tune | 5 (5) | 5 | 5 | **5** via picture | 5 | 5 | 5 | 5 | [] / [] |
| hammer_rot_medium (ambig.) | heldout | 6 (3,6) | 4 (±1) | 4 (±1) | **4 (±1)** via picture | 4 (±1) | 5 (±1) | 4 (±1) | 0 ✗ | [] / [14.5, 21.9, 26.3, 37.2] |
| wext_medium_db  | heldout | 4 (4) | 3 (±1) | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| wc_both_medium  | tune | 4 (4) | 4 | 4 | **4** via picture | 4 | 4 | 4 | 4 | [] / [] |
| wext_side_medium  | heldout | 9 (9) | 8 (±1) | 9 | **9** via picture | 9 | 9 | 9 | 9 | [] / [] |
| wc_seated_wide  | heldout | 6 (6) | 0 ✗ | 6 | **6** via picture | 6 | 6 | 6 | 6 | [] / [] |
| gripper_side_set  | tune | 15 (14,15,16) | 13 (±1) | 16 | **17 (±1)** via hand B | 16 | 16 | 16 | 17 (±1) | [17.2, 22.6] / [8.2, 15.3, 21.1, 45.2] |
| neg_hammer_gesture (neg) | tune | 0 (0) | 0 | 0 | **0** via picture | 0 | 0 | 0 | 0 | [] / [] |
| neg_sit_down_setup (neg) | tune | 0 (0) | 0 | 0 | **0** via picture | 0 | 0 | 0 | 0 | [] / [] |
| neg_px_banana (neg) | heldout | 0 (0) | 0 | 0 | **0** via picture | 0 | 0 | 0 | 0 | [] / [] |
| neg_px_ball_massage (neg) | heldout | 0 (0) | 2 ✗ | 7 ✗ | **7 ✗** via picture | 7 ✗ | 7 ✗ | 7 ✗ | 8 ✗ | [] / [2.9, 4.0, 5.4, 6.5, 7.3, 11.0, 13.5] |
| prosup_hammer_front  | tune | 3 (3) | 3 | 0 ✗ | **3** via hand A | 3 | 3 | 3 | 0 ✗ | [] / [] |
| prosup_hammer_side  | heldout | 3 (2,3) | 3 | 0 ✗ | **3** via hand A | 3 | 3 | 3 | 0 ✗ | [] / [] |

Totals (exact / within 1 / worse; ambiguous clip not scored):

| method | variant | tune (10) | held-out (11) |
|---|---|---|---|
| draft port (RepSession.kt + RepCounter.kt, new seed, moving-hand pick) | base | 6 / 2 / 2 | 5 / 2 / 4 |
| draft port | q320 | 6 / 1 / 3 | 7 / 1 / 3 |
| draft port | drop5 | 6 / 0 / 4 | 5 / 2 / 4 |
| draft port | ramp | 6 / 2 / 2 | 5 / 1 / 5 |
| picture only (reference picture counter) | base | 9 / 0 / 1 | 8 / 1 / 2 |
| **reference (picture + 2 hand tracks, highest count)** | **base** | **9 / 1 / 0** | **10 / 0 / 1** |
| reference | q320 | 10 / 0 / 0 | 10 / 0 / 1 |
| reference | drop5 | 10 / 0 / 0 | 10 / 0 / 1 |
| reference | ramp | 10 / 0 / 0 | 10 / 0 / 1 |
| reference | pause (15 s, realistic noise) | 8 / 1 / 1 | 7 / 0 / 4 |
| reference | pause4x (15 s, 4x noise) | 8 / 1 / 1 | 7 / 0 / 4 |

Where reps were missed or added (reference, base; times in s):
- gripper_side_set (17 vs 14-16): this clip is a whole session (walk in, sit, wipe hands, pick up the gripper). The
  picture counter (16) takes one setup movement as a rep (8.2 s) and finishes its reps at the squeeze, not the
  release. The hand-B counter (17, leads at the end) gets the phase right (13 of 15 labelled finishes within 0.5 s)
  but adds 2 short partial squeezes (20.1 s, 45.2 s). The lead switched picture -> B (31 s) -> picture (36 s) -> B
  (45 s), and reported reps are never rewritten, so the reported list mixes both: "missed 17.2, 22.6 / extra 8.2,
  15.3, 21.1" are the picture counter's first 3 reps, "extra 45.2" is hand B's partial squeeze.
- hammer_rot_medium (ambiguous, 4): counts 4 of 6 excursions (or 4 of 3 L/R cycles); the label itself is ambiguous.
- neg_px_ball_massage (7 vs 0): the picture counter counts the rolling ball. The hand counters do not (the hand's
  shape does not change) but the session takes the highest count.
- pause variant: every new failure is a set where the pause comes **before the 3rd rep** (rwc_eccentric_helper,
  wc_palmsdown_close, both prosup clips, hammer_rot_medium): the 3-rep train is broken and the reps before the pause
  are lost; the sets that had locked before the pause all survived the 15 s pause (count unchanged).

Rep timing (reference, base, `exp_timing.py`, matched within 1.5 s): |finish time error| median 0.22 s, 90th pct
0.97 s. Live reps (n=53) reported median 0.04 s / p90 0.24 s / max 1.00 s after the labelled finish. Retroactive
reps (the first 2 of each set, n=36) reported median 4.2 s, max 10.6 s after their finish (slow 5 s reps).
Consistent offsets: wflex_db_close and prosup_hammer_side are reported ~1 s before the labelled finish (the counter's
"home" is reached as the band is crossed, earlier than the label's "fully back at rest").

## 4. Hand detection rate per clip

Share of frames where HandLandmarker (num_hands=2, confidences 0.5) returned at least one hand / two detections
(two detections include the same hand detected twice, see DUPLICATE_HAND).

| clip | frames | any hand base | two hands base | any hand q320 | drop5 | ramp |
|---|---|---|---|---|---|---|
| rwc_close_db | 128 | 9% | 0% | 20% | 6% | 1% |
| rwc_eccentric_helper | 132 | 62% | 2% | 70% | 56% | 55% |
| wc_palmsdown_close | 134 | 100% | 91% | 100% | 100% | 100% |
| wext_close_db | 152 | 100% | 100% | 100% | 100% | 100% |
| ruldev_db_top | 207 | 100% | 22% | 99% | 99% | 100% |
| raddev_plate | 200 | 100% | 46% | 100% | 100% | 100% |
| prosup_hammer_close (dropped) | 195 | 99% | 5% | 97% | 98% | 99% |
| gripper_close_top (dropped) | 572 | 94% | 4% | 94% | 94% | 95% |
| wflex_db_close | 396 | 100% | 100% | 100% | 100% | 100% |
| wfe_noobj_close | 335 | 100% | 2% | 100% | 100% | 100% |
| wfe_noobj_medium | 425 | 100% | 99% | 100% | 100% | 100% |
| raddev_hammer_close | 364 | 99% | 0% | 98% | 99% | 99% |
| hammer_rot_medium | 597 | 91% | 11% | 83% | 95% | 93% |
| wext_medium_db | 263 | 99% | 1% | 98% | 100% | 99% |
| wc_both_medium | 225 | 100% | 47% | 100% | 100% | 100% |
| prosup_club_medium (dropped) | 165 | 100% | 0% | 100% | 100% | 100% |
| wext_side_medium | 447 | 98% | 0% | 71% | 97% | 84% |
| wc_seated_wide | 239 | 28% | 0% | 40% | 29% | 24% |
| gripper_side_set | 1539 | 96% | 34% | 96% | 96% | 97% |
| px_gripper_handheld (dropped) | 225 | 95% | 78% | 98% | 98% | 95% |
| neg_hammer_gesture | 293 | 100% | 60% | 99% | 100% | 100% |
| neg_sit_down_setup | 144 | 66% | 23% | 65% | 66% | 66% |
| neg_px_banana | 228 | 95% | 0% | 93% | 95% | 95% |
| neg_px_ball_massage | 222 | 100% | 99% | 100% | 100% | 100% |
| prosup_hammer_front | 171 | 100% | 0% | 100% | 100% | 100% |
| prosup_hammer_side | 159 | 100% | 14% | 100% | 100% | 100% |


Hands are found in >= 91% of frames on 22 of 26 clips. They fail on a side-on dumbbell close-up where the weight
hides the hand (rwc_close_db 9%), a wide shot with a small hand (wc_seated_wide 28%), the setup clip (66%) and
when the other hand reaches in (rwc_eccentric_helper 62%). In all of those the picture counter still counts right,
which is why landmarks cannot be the only signal.

## 5. What fails and why

1. **Repeating movements that are not reps** (neg_px_ball_massage): any back-and-forth that repeats 3 times alike is
   counted by the picture counter. A veto ("the hand moves but its shape does not") is plausible but would be tuned
   on this single held-out clip, so it was not added.
2. **Fewer than 3 reps**: nothing is counted (by design: CONFIRM_REPS=3; with 2, a negative clip counted 2).
3. **Pause before the 3rd rep** longer than MAX_GAP_SEC (10 s): the reps before it are lost. After the lock, pauses of
   15 s (and holds of 6 s in the gripper set) are survived because range, middle and axis are HELD.
4. **Setup movements in a long recording** (gripper_side_set): one setup movement can be counted if it looks like the
   first reps. Starting the set (begin()) right before the first rep avoids this.
5. **Rep phase**: when the movement has no obvious rest side, the counter may finish reps at the other end (the
   picture counter did this on the gripper set: reps reported at the squeeze, 1-6 s before the release). The count is
   unaffected; per-rep durations/finish times are shifted.
6. **Draft (for comparison)**: follows the first hand seen when the set starts and never switches while counting
   (wext_close_db, ruldev_db_top, wfe_noobj_medium: the still helper hand -> 0); a followed hand lost for > 1.5 s is
   forgotten and never followed again in that set; hand minRange 0.06 on hand-length-scaled features starts on jitter
   (wfe_noobj_close counted half a cycle late); range decays during holds; 2 alike swings confirm.

## 6. Recommended method — parameters

All constants are in `repcounter.py` with what they do and how they were chosen. Values:

| constant | value | | constant | value |
|---|---|---|---|---|
| GRID 32x24, HAND_DIM | 768, 40 | | MAX_GAP_SEC | 10.0 |
| BUFFER_SEC | 20.0 | | HOLD_SHARE | 0.5 |
| WINDOW_SEC | 6.0 | | AXIS_KEEP_COS | 0.7 |
| AXIS_EVERY_SEC | 0.4 | | RELEARN_AFTER_SEC | 12.0 |
| MIN_FRAMES | 12 | | RELEARN_CONFIRM_SEC | 6.0 |
| POWER_ITERATIONS | 6 | | MIN_REL_AMP / MAX_REL_AMP | 0.4 / 2.5 |
| LOW_SHARE / HIGH_SHARE | 0.08 / 0.92 | | MIN_REL_DUR | 0.4 |
| SMOOTH_SEC | 0.12 | | TYPICAL_OF_LAST | 5 |
| RESMOOTH_FRAMES | 8 | | ACTIVE_TO_WHOLE | 1.55 |
| SWING | 0.22 | | PARK_FACTOR | 1.0 |
| MIN_REP_SEC / MAX_REP_SEC | 0.35 / 12.0 | | PICTURE_MIN_RANGE | 0.05 |
| CONFIRM_REPS | 3 | | HAND_MIN_RANGE | 0.15 (hand lengths) |
| ALIKE_DUR / ALIKE_AMP | 2.0 / 2.0 | | DUPLICATE_HAND | 1.0 (hand lengths) |
| GRID_SD_FLOOR | 4.0 | | LEAD_MARGIN | 1 |

Sensitivity (`exp_sweep.py`, logs/sweep_final_*.log, one constant at a time on base/drop5/ramp/pause): no change
at all for MAX_GAP 6-15, HOLD 0.7, AXIS_KEEP 0.5-0.85, MIN_REL_AMP 0.25-0.55, PICTURE_MIN_RANGE 0.03-0.08,
HAND_MIN_RANGE 0.06-0.25, RELEARN_AFTER 6-20, BUFFER 30, MIN_REL_DUR 0.5. Changes that hurt: CONFIRM 2 (a negative
counts 2) or 4 (all 2-3-rep sets lost), WINDOW 4 or 8, SMOOTH 0.06 or 0.2, BUFFER 12, HOLD 0 (6 clips break in the
pause variant), RELEARN_CONFIRM 0 (2 pause clips lose a rep), MIN_REL_DUR 0.3 (gripper drop5 18), DUPLICATE_HAND
0 (ramp loses a rep), LEAD_MARGIN 2 (ramp: 2 clips one short).

Method changes made in this run (each measured): (a) duplicate-hand merge (one hand detected twice split its frames
over two tracks; fixed wfe_noobj_close on ramp); (b) the relearn rule now also needs the locked movement to be absent
and the condition to hold for 6 s (without it the window right after a 15 s pause unlocked the counter and lost the
next rep on 2 clips); (c) MIN_REL_DUR 0.3 -> 0.4 (re-grips on the gripper set, drop5). Your new seed (furthest frame
from the mean, one reseed) gives identical counts to the old one on all clips and is used.

## 7. What to change in the Kotlin draft

`RepCounter.kt` — replace the counting core with a port of `repcounter.Counter` (line for line; only dot products,
means, sorts):
1. Keep a **20 s buffer** of (t, features, unit) instead of the 6 s window; learn from its last 6 s.
2. **Not locked**: every 0.4 s, if the window range >= minRange x median(unit), re-read the buffer since the last
   counted rep along the new axis (`_series`), cut it into reps for both possible home sides (`_cycles`, with the
   neutral-start rule), take the longest run of mutually alike reps (`_alike_run`: durations and sizes within 2x, rests
   <= 10 s); if >= 3 and the last ended <= 10 s ago, LOCK: store axis/mean/mid/range/home and report the run's reps at
   once; replay the frames after the run through the live state machine.
3. **Locked**: per frame project on the locked axis, smooth, and run the `Sides` hysteresis; a rep counts on return
   home if active >= max(0.35 s, 0.4 x usual) and <= 12 s and its swing is 0.4..2.5x the usual (median of last 5).
4. Every 0.4 s while locked: follow the new axis/mean/mid/range only if |cos| >= 0.7 AND window range >= 0.5 x usual
   swing; otherwise HOLD everything. **Remove rangeDecayPerSec** and the `mid += 0.2*(...)` drift.
5. Relearn: unlock only if no rep for 12 s, a different movement (|cos| < 0.7) with a real range, the range along the
   locked axis < 0.5 x usual, all continuously for 6 s. Keep the count.
6. Remove `pending`/`confirmAfter=2`/`alikeRatio=2.5`; add `finish(t)` (the park rule) and call it from `end()`.
7. Signal = -home x (smooth - mid) / (range/2), clamped: -1 home, +1 far side. Before lock: preview on the last
   learned axis (display only).
8. `seedAxis()`/reseed as you have it now is fine. If the power iteration collapses twice, skip that learning step
   (the reference returns no axis) rather than keeping an unnormalised vector.

`RepFeatures.hand` — 40 numbers: landmarks 1..20 minus the wrist, x times aspect, times 1/sqrt(20); **no wrist position
(out[40], out[41]) and no division by hand length**. Pass the hand length (wrist to landmark 9, picture heights) to the
counter as the per-frame unit; HAND_MIN_RANGE = 0.15 is in those units. `RepFeatures.grid` is unchanged.

`RepSession.kt` — replace `pick()`, `usingHand`, `carried`, `coverage()` and the give-up logic with:
1. `HandTracks`: up to 2 tracks by nearest wrist (|dx| x aspect + |dy|); a second track only opens when two hands are
   seen at once; **merge duplicates** (two detections whose wrists are < 1 hand length apart -> keep the larger);
   tracks are never forgotten.
2. Three counters (picture, track A, track B), fed every frame they have data for — while counting, never "choose"
   a hand up front.
3. Count = max of the three counts; the leader changes only when another counter has more reps; reps beyond the
   reported count are taken from the leader (`_report`) and are never rewritten. Signal and `Tracking` from the leader.
4. `begin(t)`: new counters and tracks, times relative to t. `end()`: `finish()` on every counter, then `_report`.
5. For drawing, show the leader's latest hand if the leader is a hand track, else the most recent hand.

`SetTrace.kt` — write **all hands** (v2: float64 t, uint8 n_hands, 2x42 float32, 768 bytes) so phone traces replay
exactly through the reference (`eval.py --bin2`); v1 (`--bin`, one followed hand) still replays but loses the second
track. Store the picture aspect in the json.

`HandTracker.kt` — the phone uses confidences 0.4, the lab 0.5; keep num_hands = 2. (0.4 was not measured.)

Checking the port: `expected/<clip>.json` holds the reference's output for every base trace: `count`, `source`,
`reps` (finish_ms, duration_ms, amplitude_pct), `reported_at_s` (frame time each rep was reported), `per_signal_counts`
and per-frame `signal` (6 decimals) and `frame_source`. Feed `traces/<clip>.npz` frame by frame (times as stored;
`begin()` before the first frame) and compare. With float32 arithmetic expect tiny signal differences (suggest
tolerance 1e-3) and identical counts/reps; a rep at a different frame means a logic difference.

## 8. Trace layout (`traces/<clip>.npz`, stress in `traces/stress/<clip>@<variant>.npz`)

Exactly the reference's inputs, per frame (made by `tools/make_traces.py` from `feat/`):
- `t` float64[N] — seconds from the start of the clip (15 fps; drop5 has gaps)
- `n_hands` uint8[N] — hands returned by HandLandmarker (0..2)
- `hands` float32[N,2,42] — x0,y0..x20,y20 of each returned hand, 0..1 of the picture, detector order; rows >= n_hands
  are zeros
- `grid` uint8[N,768] — whole picture area-averaged to 32 columns x 24 rows of brightness, row-major
- `aspect` float32 — picture width / height of the clip (the phone's upright picture is 0.75; the clips are mostly
  16:9 = 1.78, ruldev_db_top is portrait pillar-boxed in 16:9)

Feed: `rc = RepCounter(aspect); rc.begin(); for i: rc.push(t[i], [hands[i,k] for k < n_hands[i]], grid[i]); rc.end()`.

## 9. Camera placement / framing for the user (from what worked and failed)

- Phone **on a stand**, not handheld (the handheld clip could not even be labelled). Start the set just before the
  first rep, so walking in / sitting down / picking up the weight is not recorded.
- Frame the **working forearm and hand large**: roughly the forearm across a third to half of the picture, the whole
  movement inside the frame. Wide shots with a small hand (hand ~5% of the picture height) are not counted by the
  picture alone and rely on the hand being recognised (prosup clips: picture 0, hand 3).
- View so that **the hand is visible, not hidden behind the weight**: from the side for curls/extensions with the
  palm/back of the hand toward the camera, or from above. A side-on close-up where the dumbbell covers the hand drops
  hand detection to 9% (the picture still counted, but without backup).
- Keep the **background still** (nobody walking behind) and the **other hand still** (holding the forearm is fine; a
  helper hand reaching in each rep cost 38% of hand detection).
- Steady light helps but is not critical (the brightness ramp variant counted the same).
- Do at least **3 reps without stopping more than ~10 s**; the count appears after the 3rd rep (the first 3 arrive
  together). Rests later in the set are fine.

## 10. Speed

Reference in Python+numpy on the desktop: push() median 0.03 ms per frame, p99 1.1 ms, max 3-7 ms (the 0.4 s learning
steps). Work per frame in a port: grid normalisation (~2.3k ops) + one 768-long and up to two 40-long dot products.
Per learning step (every 0.4 s, per counter): picture: power iteration 6 x 2 x ~90 frames x 768 = ~0.83 M multiply-adds,
plus while not locked one pass over the <= 300 buffered frames (~0.23 M); hand counters ~5% of that. About 3 M
multiply-adds per second in total, a few ms per learning step expected on a phone (estimate, not measured). Memory:
20 s x 15 fps x 768 floats = 0.9 MB (float32) for the picture buffer; at 30 fps 1.8 MB.

## 11. What could not be verified

- No phone: neither the Kotlin draft nor a Kotlin port was run; the draft was measured through a Python port
  (`draft_port.py`, updated to the evening version incl. pick()). No real phone traces (.bin) were available; the .bin
  readers were checked on traces written from the lab data.
- Frame rate 15 fps (and ~12 fps with gaps) only; 30 fps not tested (all constants are in seconds except
  MIN_FRAMES and RESMOOTH_FRAMES).
- Detection confidence 0.4 (phone) vs 0.5 (lab); front-camera mirroring; the phone's own exposure/noise; the
  phone's upright 3:4 picture (the clips are 16:9 frames squeezed into 32x24).
- The clips are internet videos (mostly medium/close side views of other people), 21 scored, one adversarial
  negative; labels were read by eye (several "medium" confidence); finish times are +-0.3 s at best.
- Whether the amplitude % is meaningful to the user (it is relative to the set's own median swing).
- Relearning when the user switches exercise without begin(): implemented, never triggered by any clip.
- The pause test is synthetic (frozen frame + measured noise), not a real resting person.

## Run 7 — after the first real session (2 Dec 2026, evening)

The plate tracker's first real session was recorded as the TV got it (pictures and messages; private, in
`.lab/tv-recordings/`). What it showed, and what was changed for it (`camera/PlateTracker.kt`, `RepSession.kt`,
`LiveSet.kt`, `LiveCrop.kt`; reference `.lab/plate/plate.py`):

- **The real exercise:** the plates hang from the strap at shin height and bob about 7 % of the picture's height,
  a rep every 0.53–0.6 s (a lift 0.30–0.37 s). Two runs of real reps (9 and 12) were counted right, one per lift.
- **False reps:** the hanging plates jiggling (0.6–0.9 % of the picture, lifts of 0.10–0.14 s), one-frame jumps,
  the phone being picked up and put down. Now a rep must be a plausible lift: at least 0.17 s, at least 0.3 % of
  the picture, the middle of its rise quick; a rise lasting over 3 s moves the bottom up (picking the plates up is
  not a rep); nothing is counted while the camera itself moves (`ViewWatch`), and what was found is dropped then.
- **The reference** was taken from jiggles (0.7 % of the picture), so real reps showed a range of 9–12×. It now
  comes from real reps and is taken again when the last five are more than 2× off it.
- **Not found at a new place:** with the phone lying on the floor the plates stood mid-picture (bottom at 0.70 of the
  height) and the score demanded the bottom edge: above the bar in 0 % of the pictures. The score now only prefers
  lowness, goes by area, and marks down pieces of taller things. On the recorded pictures: plates the best candidate
  in 84 % (old-app stretch, was 2 %) and 81 % (last place, was 53 %); above the bar in 77–82 % (was 0 %).

**Bench after the change** (made-up sets, 960×1280): every rep counted once in the 13 earlier sets and in the new
`hang`, `moved`, `last` and `farsmall`; nothing counted in `noplate` and `still`. **Still missing reps:** `far`
15 of 25 (a print on the made-up shirt bobs like the far plates and proves itself first), `slow` 7 of 10 (lifts up to
2.6 s), `hangpick` 23 of 24, `lastpick` 10 of 15 and `lastmove` 8 of 16 (plates lost and found again in mid-set; one
rep counted where nothing was lifted in `lastmove`).

**Not proven:** the recorded pictures are small JPEGs at 5–10 a second, cut at unknown places while counting, so they
cannot show exact heights, rep timing or the camera-movement watch at 30 frames a second. At the last place the
follower can still take the person's knee before the plates prove themselves. From this version on the camera phone
sends each set's trace (version 7: what was chosen and why, every search with each candidate's reason) and up to 12
full-size stills to the person's own Fitboard (`camera/TraceUpload.kt`, `Stills.kt`; pulled with Fitboard's
`scripts/trace-pull.mjs`): the next tuning is to be done on those.

## Run 8 — after the second real session (2 Dec 2026, night)

The first set the camera phone sent home (trace version 7; private, `.lab/real-sets/`; its first 21 s, the rest was
still on the phone). The phone lay on its side across the room; the plates rested on a rug in plain view, 152 × 40 px
of 1280 × 960, right under the dark gap of the bed. What it showed, and what was changed (`camera/PlateTracker.kt`,
`LivePicture.kt`, `TvStream.kt`; tests `PlateSecondSessionTests`, `LivePictureTests`):

- **"Can't see the weight" with the box on the plates.** The plates were the best-looking thing in view and chosen,
  with a score of 0.24; "found" needed 0.25 (set on the first session's view, where they scored 0.29). In this view
  everything plausible scored 0.13–0.2. How plate-like the plates look depends on where the phone stands, so an
  absolute mark cannot say "found": `SEEN_SCORE` is 0.12 now, and what is marked is the best-looking thing; the
  person sees on the TV whether the box is on the plates.
- **A knee was taken for the weight.** The person shifted a knee twice, 7 and 9 px (0.07 and 0.09 of its box's width,
  lifted in 0.2–0.3 s), four seconds apart. A rep needed 3.6 px and two "reps" made a candidate the weight: the knee
  took the box from the plates, two reps were counted that nobody did, and since the weight had "proven itself" the
  plates were never looked at again. Now: another candidate takes over only by lifting in a rhythm right now, three
  quick lifts in a row (tops at most 4 s apart) or two of at least 0.2 of its width, and only while the one taken
  makes no rep. A rise under 0.2 of the weight's width is a rep only as one of three in a row (the first ones are
  counted together when the third comes), or after the same thing has lifted in such a rhythm before (then at once,
  in later sets too). When the weight has made no rep for 4 s in a set, the others are looked for and followed again,
  so a wrong choice is undone by the plates lifting.
- **Plates lifted in front of the bed's gap** (found on the made-up copy of this room, not in the trace: nothing was
  lifted in its 21 s). Black on black they cannot be told from the gap; the patch stayed on the gap, matching 0.7, and
  the plates came down out of its reach. Now a so-so match (under 0.75) for 3 frames looks a plate's width up and down
  for a clearly better one.
- **The TV's pictures were 96 × 128** from half a minute into every set. Not the TV, not the relay (it asked for
  9,000 bytes and more): the phone's own "network" limit. It made the pictures smaller whenever a quarter of the 12 a
  second it wanted were held back; the server answers each picture after a round trip, so 9–11 a second is all that
  ever goes, whatever their size. Now it goes down only when fewer than 5 a second get out (the TV shows 5–7.5), never
  under 9,000 bytes, and up again at 7 a second.

- **Pointing at the weight.** Later in that session the person lay down and a head of dark hair was "the weight",
  its nods the reps; after the update, from another place, the box sat on a dark thing beside the foot while the
  plates lay in front of the bed's gap, where the finder cannot part them from it. Nothing in the picture tells a
  head nodding in a rhythm from plates lifted in one (`withoutATapANoddingHeadCanStillBeTaken`), so the person can
  say which: a tap on the main phone's camera picture (`CamCommand.Pick`, protocol 4) pins what is there
  (`PlateTracker.pin`: the followed thing or the candidate at that point, else a blob the finder did not keep, else a
  box around the point). The pinned one is never given up for another; it is counted from its first lift; lost, its
  own look is searched for around where it was tapped. Void when the camera moves.

- **The first guess, on the real pictures.** Three sets came home with 18 full-size stills. The plates are two thin
  black discs on a white mat, 130–200 × 20–35 px from the floor: by the square root of their area "small" (size
  mark 0.4), and the best-looking thing was the black turned leg of a table, a knee in shadow or the person's hair in
  all but two stills. Size now goes by width, and a blob as tall as wide or taller scores 0.4 for its shape (full
  marks from 1.5 times as wide as tall; `.lab/plate/plate.py`'s finder the same). On the stills the plates are then
  the best-looking thing in 11 of the 15 that show them; in the others a piece of the bed's black frame between the
  shins (the same size and shape, at the height the plates hang at), or nothing when the plates are tipped in the
  air. Measuring "black" as the largest of red, green and blue, so that blue jeans are not dark, changed one still.
- **The delay to the TV.** From the home network: 20 ms to Cloudflare's nearest door (Sofia), 60 ms there and back
  to the relay object (it runs in Frankfurt; a hint for Eastern Europe put a new one in Frankfurt too). The phone's
  sockets now send at once (TCP_NODELAY: the tail of every picture waited for an acknowledgement) and it offers 15
  pictures a second instead of 12 (the TV took all 9–10 a second of 480 × 640 it was sent). Not measured end to end.

**Not proven:** no real lift has been seen from this place (the person never started: the app said it could not see
the weight). How big the real lifts are there, whether the hanging plates part from the jeans behind them, and
whether the patch holds through the pick-up are open until a set with lifts arrives. `.lab/plate/plate.py` has not
been given these rules yet: `PlateBenchTests` (Kotlin against Python) does not hold until it has. With the phone on
its side the TV shows the middle 3:4 of the view, not all of it.

## Run 9 — after the third real session (3 Dec 2026)

The first set with real lifts from the floor camera (trace version 7; private, `.lab/real-sets/20261203-131642`):
118 s, daylight, the phone on its side, the plates on a white pad between the feet, a second pair of plates in a
bundle a hand's width to their left, a dark bag at the picture's left edge. 63 reps were counted from 43 s on, and
the person called the measurements great. What went wrong, and what was changed (`camera/PlateTracker.kt`,
`RepSession.kt`, `CamProtocol.kt`, `measure/RepRunScreen.kt`; tests `PlateThirdSessionTests`):

- **40 s before anything was right.** While the person arranged things the box sat on the strap in the hand, then
  on the strap's end on the rug, then on something moving up the legs. Once the plates lay free on the pad they
  scored 0.55–0.57 against 0.45–0.49 for the second pair and had the box (30–39 s). Looks cannot tell two pairs of
  plates apart: the person can, so the main phone now shows the picture with the ring between sets and has a
  **Lock target** button, and a tap on the picture locks what was tapped.
- **The box jumped to the bag mid-set (81.3 s).** After 44 reps the plates, tipped on their strap, stopped matching;
  that search offered them as a fragment scoring 0.03, the follower gave up, and the chooser fell back to the
  best-looking thing still followed: the bag, a third of the picture away. A second later the plates were found
  again (0.28), but as a new candidate that had to lift three times in a rhythm before it was the weight: the reps
  from 81 to 88 s were never counted. Now a weight that is **known** (locked, or proven by lifting in a rhythm) is
  never replaced by something that only looks like plates while a set goes on: it is looked for ten times a second
  around where its centre has been (0.75 of its width beside, 1.5 above, 0.75 below), and what is found there takes
  on its count at once. It is looked for as soon as it has matched poorly for 0.2 s, not only once it is given up
  a second later.
- **The picture as it was.** In the made-up room the lock followed the plates off the pad and then stayed behind on
  the dark strip of the bed's frame, matching perfectly, while the plates hung above it (the weak spot Run 8 named).
  A box memory of "other things" did not hold (blobs come out differently each time, and it poisoned itself while
  the box sat on the wrong thing). What does: the small picture is kept twice a second while the weight is followed
  well, with the cells the weight was in. A place that now looks as it did at a time the weight was somewhere else
  holds nothing new: a candidate there is not taken, and the followed weight found sitting on such a place for four
  frames has gone astray (the place is remembered, the pictures taken while it sat there are thrown out) and is
  looked for afresh.
- **The main phone's picture lay on its side.** The camera phone sent its small picture turned as its screen is
  locked, not as gravity says; with the phone on its side a tap landed a quarter turn away from what was meant.
  It is sent upright now.
- **The trace** (version 8) marks in each frame whether the weight is locked, being looked for, and found again.

On the made-up third room (`PlateThirdSessionTests`): tipping mid-set, the plates are found again in 0.3 s and all
22 reps count at their turn, never a box on the bag or the second pair; locked on the pad, they are followed up into
the air past the strip; carried off for four seconds mid-set, nothing is marked until they are back.

**Not proven:** none of this has run on the phone. The made-up room is not the real one: how the real plates look
to the finder at every tilt is known from one set. The first forty seconds' guessing is not better than before; it
is the person's lock that settles it. `.lab/plate/plate.py` still has none of the rules since Run 8.

## Run 10 — after the fourth real session (3 Dec 2026, evening)

The first set with the lock of Run 9 (trace version 8; private, `.lab/real-sets/20261203-162039`: 338 s, 12 stills).
The person: "I lock it after 19 minutes of it not even recognising the weight … and it again keeps on changing and
moving the dot to other objects", and: "it locks it in a square room where within that square it can still jump to
other points and not keep staying on the weight itself". The trace, second by second:

- **0–41 s, not locked:** the box sat on the dark wooden floor along the picture's bottom edge (score 0.42, the best
  in the room in brightness), slid sideways along it, and three "reps" were counted for that.
- **56 s, locked on the plates** (with the strap lying on them). **65 s:** lifted past the black strip of the bed's
  frame to knee height, and the patch stayed behind on the strip, matching 0.99–1.00, for five seconds.
- **72–78 s:** `back()` put the lock on the hand, the strap and the top of the tipped plates in front of the body;
  nine real lifts were counted (hand and plates move together). **78–83 s:** the plates went back on the pad, the
  box stayed with the hand.
- **83–125 s:** `back()` passed the lock to a 320 × 128 track on the lap (a small candidate "nested" in an existing
  track: the size check was on the candidate, not on what was taken), then to the thigh, then twice to the real
  plates on the pad, each time thrown out 0.2 s later (the picture memory had filled while the lock sat on the
  thigh, so the plates were "already there"), then to the bed's strip, then to the hand holding the strap.
- **125–338 s:** the locked dot sat on that hand while the plates lay on the pad.

What was changed (`camera/PlateTracker.kt` rebuilt from the tracker before Run 9; `RepSession.kt`,
`CameraActivity.kt`, `measure/RepRunScreen.kt`; tests `PlateThirdSessionTests`, `PlateRealStillsTests`,
`PlateLockAttackTests`, `screenshots/WeightLockShots`):

- **The lock is a place and a column, not a zone to search.** Locked, the weight lies at home (the patch taken at
  the lock, looked for there every third frame: on that set's own stills it matches 0.69–0.97 in those where the
  plates lie on the pad and 0.04–0.46 in those where they are in the air; and the place must still be as dark as it
  was; or the finder sees something plate-like right there, which is then home, with a new patch), or hangs above
  home: followed from there without a break (no step over 0.35 of its width a frame, no wide look), inside a
  column 1.5 widths to either side. Once lost, the weight is the thing in the column that has just come up from
  home (for 1.5 s), or that is lifted in a rhythm (lifts of 0.12 of its width at least); the finder's blobs thrown
  out as hollow, high or tall are candidates there too (tipped at knee height the plates are a clean black shape of
  128 × 96 px and were "hollow"). Put down beside home, or lower than home (locked while it hung), something
  plate-like seen lying there twice half a second apart is home from then on. Otherwise nothing is marked.
- **Plates have ends; a strip has none.** A follower standing still away from home whose patch still matches when
  moved a quarter of its width sideways sits on a strip or an edge and is given up; such things are not followed at
  all, locked or not. On the set's stills the strip of the bed's frame, the floor's edge and the rug's edge keep
  0.74–0.98 of their match when slid, the plates, lying and hanging, 0.12–0.61 (`PlateRealStillsTests`). (A first
  version compared the place with how it looked while the weight lay at home: an independent review measured that
  on the real stills the strap and the shins change that place by 35–40 grey levels and it would never have fired.)
- **Someone walking through the picture** is not the camera being moved: the lock is set aside and is back when
  the room looks as it did (70 % of the small picture within 12 grey levels), void after 12 s otherwise.
- **Black, not dark.** The search picture and the follower's pixels are the largest of red, green and blue. On the
  set's twelve stills the floor's edge is the finder's first choice in three in brightness and in none in blackness;
  the plates lying free are first in all six where they do.
- **Counting.** A rise under 0.2 of the width that starts with the locked weight lying at home counts only as one of
  a rhythm (the shift on the pad at 62 s was 0.14; the real lifts of both sets that day were 0.18–1.3, half the
  width on average).
- **One tap.** Between sets the main phone shows the picture large and says "Tap your weight in the picture"; every
  state was rendered and looked at (`WeightLockShots`).

On the made-up fourth session (`theFourthSessionsSetWithTheLock`): locked on the pad, picked up fast past the strip,
nine lifts, put down with the hand still holding the strap up: nine reps, the dot on the plates or nowhere (a few
frames trailing during the put-down), back at home at once.

An independent review (`PlateLockAttackTests`, 13 made-up attacks and the real stills) found eleven defects in the
first drafts of this lock, all fixed: among them four dark things on the person filling every place in the column
so the weight was never followed again; a list of "other things at the lock" that hid the height the weight later
hung at; a lock made while the weight hung losing it for good once it was put down; the darkness check at home
thrown off by a fraction of a pixel.

**Not proven:** none of it has run on the phone, and no real video exists to replay it on: only stills ten seconds
apart. Known limits: held still in front of something as black as itself the weight is not marked; plates as dark
as their background cannot be seen at all; three small tugs at the strap in a rhythm while it lies at home count;
something of the plates' size making three real lifts in the column while the plates are held still in the air
takes the dot until the plates lie at home or lift again. `.lab/plate/plate.py` has none of the rules since Run 8.

## 12. Files

- `repcounter.py` — the reference (features, counter, hand tracks, session). `eval.py` — replay all traces/variants,
  `--expected` rewrites `expected/`, `--bin`/`--bin2` replay a phone trace.
- `expected/<clip>.json` — reference output per base trace (section 7). `traces/` — inputs (section 8).
- `draft_port.py` + `exp_draft.py` — the draft and its scores. `exp_ref.py`, `exp_timing.py`, `exp_sweep.py`,
  `sweep.sh` — experiments behind the numbers; logs in `logs/` (`eval_final.log`, `timing_base.log`, `draft_*.log`,
  `sweep_final_*.log`, `report_tables.md`).
- `lab_core.py`, `lab_run.py`, `lab_sess.py`, `lab_roi.py`, `harness.py` — run-2 work bench (superseded; `harness.py`
  is still used by the exp_* scripts). `tools/` — extraction and labelling. `cache/`, `feat/` — intermediate data.
