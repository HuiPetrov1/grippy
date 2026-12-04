# Grippy

Grippy is a personal Android fork of [Get a Grip](https://github.com/plumbmybumb/get-a-grip)
by Nuri Bruner, used with a WeiHeng WH-C06(B) Bluetooth crane scale. It is not the official
app and is not endorsed by its maintainers. Get a Grip's source is MPL 2.0, and so are the
changes here.

Only the Android app (`android/`) is built. The iOS sources stay in the tree so upstream
changes merge cleanly.

## What differs from upstream

- App id `app.grippy` and the name Grippy, so it installs beside Get a Grip.
- A built-in updater (`android/app/src/main/kotlin/app/grippy/update/`): on launch the app
  reads `update.json` from the latest release of
  [HuiPetrov1/grippy-releases](https://github.com/HuiPetrov1/grippy-releases) and offers to
  install the new APK. Settings has an Updates card.
- No Google Play rating prompt and no support mail to the upstream maintainer.
- CI runs the Android job only.
- Frez-style tabs: **Home**, **Workout** (the forearm workout as exercise cards; Get a Grip's routines
  open from the bottom of it as "Scale routines"), **Measure**, **History**.
  Settings and Benchmarks open from Home. History is a swipeable month calendar of
  measurements, workouts and scheduled measurements (tap a day for its records, + Record,
  + Schedule), plus Analytics (activity, types, per-exercise trends). Get a Grip's own workout
  history is the "Workout log" inside Analytics. Results open as an interactive page: a
  scrubbable force curve, numbers counting in, left/right balance, and the share card.
- A **Measure** section for any exercise, not just climbing
  (`android/app/src/main/kotlin/app/grippy/measure/`). Pick Peak, Endurance, Critical Force
  (24 × 7 s/3 s) or RFD, then the hands, duration and countdown. Peak has no duration: pull as
  many times as you like, each pull is counted, the best one is kept, and Stop ends it
  (Passive starts the moment you pull; Active counts you in). Pick or create the exercise in the start sheet, or
  afterwards. Exercises live in folders, and each has Summary / Measure / How to tabs, a
  history chart per measurement type (Average / Max / Total Load, kg or % of bodyweight),
  and a shareable result card. The data lives in its own Room database, `grippy-measure.db`,
  so upstream's schema is untouched.
- **Reps · camera**: a second phone counts reps for exercises the scale cannot hang on
  (`android/app/src/main/kotlin/app/grippy/camera/`). See "Camera phone" below.

## Camera phone

Two phones, both with Grippy. One stands still and watches; the other is the one you use.

- **Camera phone:** Settings → Camera phone → "Use this phone as the camera". It then waits
  over Bluetooth (a foreground service, restarted after a reboot). The same page lists what
  Android still needs allowed for the phone to wake by itself; Xiaomi has two extra switches
  of its own that an app cannot read.
- **Main phone:** Measure → "Reps · camera" → hands and "Start after". The camera phone lights
  its screen, opens the camera on top of its lock screen (it is never unlocked), finds the
  weight and counts until you press Stop. The count, time and tempo are saved to the exercise
  like any measurement; the count can be corrected before saving.
- **What crosses between the phones:** the count, each rep's time, the hand as 21 points for
  a small preview, a movement signal, and about once a second a 64×48 brightness thumbnail with the
  followed area marked (the "camera view" on the main phone: with the back camera in use the camera
  phone's own screen faces away, so this is how the framing is checked). The other way: the commands, and
  for the TV the Fitboard link with its write key, each set's exercise, weight, arm and place, when a countdown
  starts and what comes next (Bluetooth protocol 3, `CamProtocol.kt`; 3 changed no message, it marks the app's
  generation so the main phone can say "The camera phone has an older Grippy" when the two differ, and the camera
  phone looks for an update itself each time its camera opens and says so on its screen). The key crosses only this link and is
  kept on the camera phone until the main phone sends another (or none).
- **What leaves the camera phone (the TV):** with a TV link from the main phone (Settings → TV dashboard there)
  and "Show sets live on the TV" on (camera phone, Settings → Camera phone; on by default once a link has
  arrived), the camera phone talks to the person's own Fitboard over a WebSocket while its camera is open
  (`fitboard/FitboardLive.kt`; the protocol is Fitboard's `docs/live-protocol.md`, 1.2): the set's phase and its
  count, the weight's own height 20–30 times a second, each rep the moment it is counted and then its numbers, and
  how close to failure the set is. **While a TV watches, and only then, it also sends pictures**, on a second
  WebSocket of their own so they can never hold up a rep: up to 12 a second (fewer when the network lags: a
  picture is skipped, never queued), 480×640 JPEG under 40 KB at most, and smaller when the Fitboard asks
  (a slow TV takes in small pictures faster: down to 96×128, 3 KB). Before a set (resting, counting down) a picture is
  the camera's whole view, so it can be aimed from the TV; while counting it is a steady zoomed cut of only the hand
  and the weight (from just under the plates to just above the hand holding the strap, found by what moves with the
  plates), with a mark on the weight. They go to that Fitboard and nowhere else; the
  phone keeps none of them. With the switch off, or without a link, nothing goes to the TV at all. The camera
  phone's screen says whether the TV is reached ("TV: live", "TV: no internet on this phone", "TV: key refused", …).
- **What leaves the camera phone (tuning the counting):** with "Keep each set to tune the counting" on (camera
  phone, Settings → Camera phone; on by default) and a TV link from the main phone, after each set the camera phone
  also sends that set to the same Fitboard, in the background (`TraceUpload.kt`): what the camera measured (the
  trace, numbers only, gzipped) and **a few full-size pictures** of what the camera saw (`Stills.kt`): when the
  weight is first found, each time it is found again after being lost, when it has been unseen for 3 s, and every
  10 s while counting, at most 12 a set, 1280×960 upright JPEG (quality 85, about 150–300 KB each), each with its
  moment and what the tracker thought then. Nothing is sent while a set is being counted. The Fitboard keeps the
  newest 40 sets (fewer if they pass 150 MB), behind the write key only (the TV's view key cannot read them), and
  the person's PC fetches them (Fitboard's `scripts/trace-pull.mjs`). They go to that Fitboard and nowhere else; on
  the phone the pictures wait only until they are sent (at most 10 sets wait). No other photos or video leave the
  camera phone. With the switch off nothing is kept or sent, and what still waited is deleted.
- **The TV's numbers** (`PlateTracker.kt`, `LiveSet.kt`, `Fatigue.kt`): the height that is drawn is the
  plates' own height, measured at the camera's resolution to a fraction of a pixel against one reference
  picture of them, so it cannot drift. Per rep: the time up, the time down, its range and lifting speed against
  the first 3 reps (taken again when it is clearly off, and after the camera was moved), and the range in centimetres only when the hand model saw the hand steadily (the palm as a
  ruler, ±10 %; the hand model is asked once a second and is used for nothing else). Closeness to failure
  follows velocity-based training: the lifts' loss of speed (failure taken at half the first reps' speed), a
  shrinking range, longer pauses, and a lift that stalls part way up (reported at once, mid-rep).
- **How it counts: the weight, or nothing** (`PlateTracker.kt`; why and how is in its header). The exercises
  this is used for lift dark plates by a strap. The plates are *found* by what they look like and where they
  are (dark, compact, the biggest such thing in the lower part of the picture: on the floor or hanging, near or
  far) in a small copy of the frame, before anything moves, so the person can aim the camera ("Weight found", a box
  around them). They are *followed* in the full 1280×960
  frame, in a small window around them, and *confirmed* by going up and down like a lifted weight. A rep is
  counted the moment the plates have come 30 % back down from the top of a lift, once, and only when it is a real
  lift (0.17 s or more up, standing out of the noise and of the set's other reps; the plates jiggling on the strap,
  or being picked up, are not reps). When the camera itself is moved (picked up, put down elsewhere) everything
  found is void: nothing is seen or counted ("The camera is moving: …") until it stands still, then the plates are
  found again and the count goes on. There is one count:
  the main phone's, the TV's and the measured reps are the same reps. When the plates cannot be seen nothing
  is counted and the screens say "Can't see the weight: move the camera so the plates are in the picture"; it
  never falls back to the hand or to movement in general (the first real set, 2 Dec 2026, did, and counted the
  hand). Before anything lifts, the best-looking dark compact thing in the lower picture has the box ("Weight
  found": look at the TV whether it is on the plates). Something else takes the box only by lifting in a rhythm
  (three quick lifts in a row, or two big ones) while the boxed thing makes no rep; a lift under a fifth of the
  weight's width counts only as one of three in a row (the first three together), a bigger one at once (second real
  session: a knee shifting twice took the box from the plates lying in plain view and counted two reps). **Lock
  target:** between sets the main phone shows the camera's picture large; a tap on the weight in it locks that
  (`CamCommand.Pick`), and "Lock what's ringed" locks the camera's own guess (`CamCommand.Lock`, protocol 5). The
  ring is white for a guess and green and doubled once locked, on the TV too. A locked weight (`PlateTracker.pin`,
  `lock`, `locked`) is in one of two places and nowhere else: lying where it was locked (its home, looked at
  directly every few frames with the patch taken at the lock, or seen there by the finder when its look has
  changed), or hanging straight above there (followed from home without a break; or, once lost, the thing in that
  column that has just come up from home or is lifted in a rhythm). When neither can be said nothing is marked and
  nothing counted ("Looking for your locked weight", then "Can't see your locked weight: lift it, put it back where
  it lay, or tap it again on your phone"). The first attempt at a lock (3 Dec 2026, version 0.1.484579) kept a
  zone around where the weight had been and took the best-looking thing in it again and again: in the fourth real
  session the dot hopped from the plates to a lap, a hand, the strip of the bed's frame, and threw the real plates
  out twice. Everything is found and followed in blackness (the largest of red, green and blue), not brightness:
  blue jeans, a blue hoodie, skin and brown wood are light in it. Until the camera is moved, or "Unlock". The numbers were set on made-up sets of the real room (`.lab/plate/`, `tools/repcount/REPORT.md`);
  `PlateBenchTests` checks the Kotlin against the Python reference when `GRIPPY_PLATELAB` points at the
  lab's fixtures. The first real session (2 Dec 2026, recorded from the TV) is replayed by `.lab/plate/replay.py`:
  its findings are in `PlateTracker.kt`'s header. Proven there only as far as the TV's small pictures allow. `WeightCounter.kt` and `RepCounter.kt` (the
  tile and hand counters it replaced) are kept but no longer used by the camera.
- **Framing:** phone on a stand; **the weight in the picture** for the whole rep, with the strap and the
  hand if possible; nothing else moving up and down near it. The main phone's camera view shows the
  picture, upright as the camera phone stands or lies, and tints what is being followed green ("Following the
  weight"). Lifts of a fifth of the weight's
  width or more count from the first; smaller ones from the 3rd (all three then). The main phone shows the camera's frame rate; below 20 a
  second, give it more light.
- **The workout (Workout tab):** one big card per exercise: its drawing, the weight at the side with − and +
  (tap the number for bigger steps), the arm with ‹ › arrows (the drawing turns over for the left arm), what
  that arm did today or last time, and **Start**. Start counts that exercise from the arm shown, then the other
  arm, then the cards below it; the first set counts down as soon as the camera is awake, every later one waits
  for Start. **End session** on the rest screen stops whenever. + adds a card; ⋮ has History, Move up/down,
  one arm only, Change exercise and Remove. Weights and arms are kept in the plan behind the cards (prefs
  `grippy-rep-plans`; the workout is the plan whose id is under `workout`). On a phone that had camera plans
  before, the plan with the most forearm exercises becomes the workout by itself: kept as it is when it is all
  forearm work, otherwise copied with only its forearm exercises ("Forearms") and left untouched; forearm work
  is a name with wrist, forearm, pronation, supination, radial, ulnar, rising, grip, finger or pinch in it
  (`isForearm` in `RepPlan.kt`). Measure → "Workout" leads to the same tab.
- **During a session:** the rest screen shows the rest time (counting up; nothing starts by itself), the last set
  with **Resume** for a set finished by accident, and the next set as the same card (weight and arm can change
  there). The weight can also be changed on the countdown (tap it to start at once) and the counting card (tap
  the kg); it carries to the other arm and is kept for next time. Finishing a set goes straight to the rest
  screen; the camera's own tally replaces the live count when it arrives. Each set is saved with its weight
  (correctable in the review), and Save returns to the cards. The exercise drawings
  (`res/drawable-nodpi/exercise_*.webp`) were made for Grippy with an image model; an exercise without one gets
  a plain tile.
- **Camera phone screen:** the back camera by default; with "Screen off after a set" allowed (device
  admin, lock only) the camera phone switches its screen off when the session ends.
- **Tuning data:** with "Keep each set to tune the counting" on, the camera phone writes each set to
  `Android/data/app.grippy/files/traces/` as numbers only (format in `SetTrace.kt`), and sends it with its stills
  to the Fitboard (above); `node scripts/trace-pull.mjs` in Fitboard fetches them into `.lab/real-sets/<set>/`.
  "Send the last sets" (camera phone, Settings → Camera phone) zips the newest 8 for the share sheet;
  or `adb pull` them. Replay one with `tools/repcount/eval.py --bin3` (exactly as the phone counted).
- **Testing without the main phone:** `scripts/grippy-camtest.py` plays the main phone from a
  PC with Bluetooth: `grippy-camtest.py set 30` wakes the camera, counts for 30 s and prints
  the reps.

## Look

Grippy follows Frez's look: near-black (or iOS-grey) surfaces with outlined cards, a
system-blue accent, the bundled Inter typeface (OFL 1.1), and a blue launcher icon. The tokens live in
`android/app/src/main/kotlin/run/nuri/getagrip/ui/theme/` (Tokens, Typography, Materials);
`ContrastTests` keeps every text colour readable.

To see every screen without a phone (light and dark, with demo data):

```sh
scripts/grippy-screenshots.sh            # all screens
scripts/grippy-screenshots.sh workout    # just one
```

PNGs land in `android/app/build/outputs/roborazzi/`.

## Release a new build

```sh
scripts/grippy-release.sh "What changed"
```

It builds the release APK, signs it with this PC's debug key (`~/.android/debug.keystore`,
the same key as Distill), and publishes `grippy.apk` + `update.json` to the releases repo.
Every build must be signed with the same key, so keep that keystore backed up.

## First install on the phone

Download `grippy.apk` from the latest release on the phone and open it. Allow installing
from that source when Android asks. Later updates come through the app itself.

## Pull in upstream changes

```sh
git fetch upstream
git merge upstream/main
```
