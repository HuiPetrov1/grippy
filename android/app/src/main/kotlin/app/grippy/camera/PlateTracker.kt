// SPDX-License-Identifier: MPL-2.0
// Grippy: finding the weight's plates in the camera's picture, following them and counting their lifts. Pure maths,
// no Android, so whole sets replay in tests. Not part of upstream.
//
// Why this replaced the tile method (WeightCounter, WeightHeight). In the first real set (2 Dec 2026) small black
// plates were at the very bottom of the picture, partly cut off, a strap going up from them to the hand; each rep
// moved them a few per cent of the picture's height, a cell or two of the 64×48 picture the tiles worked on, while
// the forearm, the hand and the body moved as much or more. The tiles followed whatever moved
// most (the hand), and when that failed the old counters followed movement in general: 47 "reps" in 25 s. Here the
// weight is found by what it looks like and where it is, confirmed by how it moves, and followed at the camera's
// real resolution in a small window around it; when it cannot be seen, nothing is counted.
//
// The first real session (2 Dec 2026, recorded from the TV: .lab/tv-recordings/2026-12-02-e-real) showed what the
// exercise really is: the person holds the strap and the plates HANG at shin height, going up and down about 7 % of
// the picture every 0.55–0.6 s; between sets they rest on the floor and are picked up; the phone is put down wherever
// is handy and sometimes moved in the middle of a set. What went wrong there, and what this file does about it, is
// noted at each rule below.
//
//  1. FIND, on a small copy of the picture (block means, ~120 cells across, [PlateFinder]): blobs clearly darker
//     than their surroundings (a box a quarter of the picture wide), at three levels of darkness, thin lines (the
//     strap, a cable) cut off first; kept when compact (they fill their box, neither a pole nor a line), the size of a
//     plate, and in the lower part of the picture (their centre below [PlateTuning.LOW_FROM]: on the floor, or
//     hanging anywhere in front of the camera; a seated person's head is higher). Scored by darkness × fill ×
//     lowness × size: lowness is a mild preference ([PlateTuning.LOW_MIN] at [PlateTuning.LOW_FROM], 1 at the bottom;
//     it used to be 0 at 0.45 of the height, so plates hanging mid-picture, as at the session's last place, never
//     reached "found"), size goes by the blob's area (the plates are the biggest compact dark thing near the floor: on
//     the old app's pictures worn grey plates under a lamp were less dark than a wooden block beside them, but twice
//     its size). Pieces of something taller (a trouser leg) and blobs cut off by the picture's side are marked down;
//     a dark band behind the plates (the gap under a bed) is not held against them. "Found" before anything moved
//     needs [PlateTuning.SEEN_SCORE]. Every blob not kept is reported with its reason ([PlateReject], for the trace).
//  2. FOLLOW, at full resolution ([PlateTrack]): a reference patch of the plate is taken when it is found, with room
//     above it (the plate's top edge against the floor is what pins its height down; the bottom is often cut off
//     by the picture's edge). Every frame the patch is looked for around where the plate should be, by normalised
//     cross-correlation (a change of exposure changes nothing), first in steps of its own sampling and then
//     pixel by pixel, and the peak is refined to a fraction of a pixel with a parabola. The patch is never
//     replaced while the set goes on, so the height cannot drift: every frame is measured against the same patch.
//  3. CONFIRM by movement ([PlateTracker]): up to [PlateTuning.KEEP] candidates are followed at once (what has moved
//     lately first; one that has had its chance without moving gives its place to the next, never one moving right
//     now) and each one's height runs through its own rep counter. Before anything lifts, the best-looking one is the
//     weight (and it is marked on the screen, so the person can see it is the right thing). Another takes over only
//     by lifting in a rhythm, [PlateTuning.PROVEN_REPS] quick lifts in a row, while the one taken makes no rep, and
//     only if it also looks like plates (at least [PlateTuning.MOVE_SCORE], and [PlateTuning.MOVE_LOOK] of the
//     best-looking one followed: a leg bobbing along, a print on a swaying shirt is not the weight for moving). In the
//     second real session two shifts of a knee, 7 and 9 px, four seconds apart, took the weight from the plates lying
//     in plain view. The camera's own shake is measured on still patches of the room ([Steady]) and taken out.
//  4. THE CAMERA ITSELF MOVING ([ViewWatch]): when most of the view changes at once, or it shifts as a whole, or the
//     still anchors move up or down, everything found is void: nothing is followed, seen or counted until the view
//     has been still for [PlateTuning.STILL_SEC], then the finding starts from scratch (the count so far is kept).
//     In the session, after the phone was moved the old box stayed on clutter, "seen" flickered for minutes and
//     reps were counted while the phone was carried about.
//  5. COUNT ([PlateCounter]) on the followed height in pixels: a rep is a rise of at least [PlateCounter.need] above
//     the bottom (the rise must stand out of the height's noise, be [PlateTuning.MIN_RISE_H] of the picture, and,
//     once there are reps, a real part of the usual rise, carried over when the plates are found again), counted the
//     moment the plate has come back down [PlateTuning.TURN] of the rise: at once, and only once (the next rep needs
//     the plate to come down [PlateTuning.REARM] of the rise first, so a wobble at the top is not a second rep). A
//     rise under [PlateTuning.SURE_RISE_W] of the weight's width counts only as one of a rhythm of
//     [PlateTuning.PROVEN_REPS] (the first ones together when the last of them comes): a single small rise is a nudge. The
//     lift, from the last moment at the bottom to the top, takes at least [PlateTuning.MIN_LIFT_SEC] (the session
//     counted the plates jiggling on the strap, 0.10–0.14 s, as reps; its real lifts took 0.30–0.37 s); a rise taking
//     longer than [PlateTuning.MAX_LIFT_SEC] is a drift or the plates being picked up, and the bottom moves up to
//     where they have been lowest lately.
//  6. THE LOCK ([PlateTracker.pin], [PlateTracker.lock]): what the person says is the weight. The third and fourth
//     real sessions (3 Dec 2026): the box left the plates for a bag, a lap, a hand, the strip of a bed's frame, in the
//     middle of sets, and a first attempt at a lock (a zone around where the weight had been, in which the best-looking
//     thing was taken again and again) made the dot hop inside that zone ("it locks it in a square room where within
//     that square it can still jump to other points"). A locked weight is in one of two places and nowhere else:
//     lying where it was locked (its home: looked at directly every few frames, with the patch taken at the lock),
//     or hanging straight above there on its strap (followed from home without a break, or, once lost, the thing in
//     that column that is lifted in a rhythm). When neither can be said, nothing is marked and nothing counted.
//  7. BLACK, NOT DARK ([Blackness]): everything here works on the largest of red, green and blue, in which blue
//     jeans, a blue hoodie, skin and brown wood are light and only black things are dark.
// The numbers were set and checked on the bench in `.lab/plate/` (bench.py: made-up sets of the first set's scene and
// of the real exercise, scene_real.py; the lab's clips; replay.py: the finder on the session's own pictures);
// `PlateTrackerTests` and `PlateRealTests` replay made-up sets through this file, `PlateBenchTests` checks it against
// the bench frame for frame.

package app.grippy.camera

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Every number that decides what is taken for the weight and what is counted. */
object PlateTuning {
    /** The small picture for finding the plates is about this many cells across. */
    const val SMALL_W = 120
    /** Half-width of the box the surroundings are averaged over, as a share of the small picture's width. */
    const val BG_SHARE = 0.125
    /** Darker than the surroundings by these shares (three tries: a plate next to dark trousers parts at the strictest). */
    val LEVELS = doubleArrayOf(0.3, 0.45, 0.6)
    /** A plate is at least this share of the picture's width across, at most [MAX_W] across and [MAX_H] tall. */
    const val MIN_W = 0.025
    const val MAX_W = 0.45
    const val MAX_H = 0.3
    /** Share of its box the blob fills. */
    const val MIN_FILL = 0.45
    /** Height ÷ width at most (taller: a leg, a strap)… */
    const val MAX_TALL = 2.0
    /** …width ÷ height at most (wider: an edge or a line). */
    const val MAX_WIDE = 7.0
    /**
     * The blob's centre is below this share of the picture's height (from the top). The phone stands wherever is handy;
     * the plates may be on the floor or hanging, near or far (in the first real session's last place they hung in the
     * middle of the picture, their centre at 0.67: the old rule, bottom below 0.45 and lowness 0…1 from there, halved
     * them). A seated person's head, which sways like slow reps, has its centre higher.
     */
    const val LOW_FROM = 0.45
    /** Lowness: this at [LOW_FROM], 1 at the bottom edge (a mild preference, not a rule). */
    const val LOW_MIN = 0.3
    /** Its mean brightness at most this share of the picture's 75th percentile: dark, not just darker. */
    const val MAX_BRIGHT = 0.62
    /** Candidates followed at once until one has shown itself to be the weight. */
    const val KEEP = 4
    /**
     * When all places are taken, one candidate followed this long (seconds) without moving gives its place to the next
     * one not tried lately, so a plate that looks less like one still gets followed and can show itself by moving…
     */
    const val EXPLORE_SEC = 3.0
    /** …and is not tried again for this long. */
    const val TRIED_SEC = 20.0
    /** What has moved lately is followed first: its score × (1 + this × its change, up to [MOVED_GREY] grey levels). */
    const val MOVED_BOOST = 2.0
    const val MOVED_GREY = 20.0
    /**
     * A blob this share of the picture's width across gets full marks for size; a narrower one (width ÷ this)²: the
     * plates are the widest compact dark thing near the floor (a block, a shoe, a gripper are smaller). By its width,
     * not its area: plates seen from the floor are a thin stack (the real ones 150 × 25 px of 1280 × 960, an area's
     * worth of "small")…
     */
    const val FULL_SIZE = 0.08
    /**
     * Plates seen from the side are wider than tall. A blob at least this many times as wide as tall gets full marks
     * for its shape; one as tall as wide or taller [TALL_SCORE], in between a line. On the second real session's 18
     * stills the best-looking thing was the black table leg, a knee or the person's hair in all but two; with this,
     * the plates in 11 of the 15 that show them (else a piece of the bed's black frame between the shins).
     */
    const val FLAT_FROM = 1.5
    const val TALL_SCORE = 0.4
    /**
     * …and up to this much more for being up to twice that (on the old app's pictures of the real room the worn grey
     * plates were less dark than a wooden block beside them, but twice its size).
     */
    const val BIG = 0.5
    /**
     * A blob inside a blob of the loosest darkness this many times its box, that is no plate's shape and taller than
     * wide, is a piece of something else (on the first real set's frame: the black trousers broke into plate-like
     * pieces). A wide one (the dark gap under a bed) is something plates hang or lie in front of…
     */
    const val PART = 2.0
    /** …and scores this share. */
    const val PART_SCORE = 0.3
    /** A blob cut off by the picture's left or right edge (a bag, the end of a band): its size is unknown. */
    const val SIDE_SCORE = 0.5
    /**
     * Looks enough like plates to be marked on the screen before it has moved. Low on purpose: how plate-like the plates
     * look depends on where the phone stands (0.29 in the first real session, 0.16–0.24 from across the room in the
     * second, lying on a rug, where 0.25 as the rule said "can't see the weight" with the box right on them). What is
     * marked is the best-looking thing in view, and the person sees on the TV whether the box is on the plates.
     */
    const val SEEN_SCORE = 0.12
    /**
     * Looks enough like plates for its movement to make it the weight. On the lab's clips legs and sleeves bobbing
     * with the reps were taken for the weight without this; whatever moves is not the weight just for moving.
     */
    const val MOVE_SCORE = 0.1
    /**
     * …and at least this share of the best-looking one followed (a print on a swaying shirt moves like slow reps; it
     * looks far less like plates than the plates, or a block on the floor).
     */
    const val MOVE_LOOK = 0.45
    /** Overlap (intersection ÷ union) above which two candidates are the same thing. */
    const val SAME = 0.3

    /** The reference patch: at most this many samples across and down. */
    const val PATCH_COLS = 48
    const val PATCH_ROWS = 56
    /** Room in the patch beside the plate (share of its width), above it and below it (shares of its height). */
    const val MARGIN_X = 0.12
    const val ABOVE = 0.6
    const val BELOW = 0.15
    /** Below the patch this share of the plate's height is left free in the picture, so it can be found lower. */
    const val ROOM = 0.35
    /** Pixels looked beyond where the plate should be (plus its speed). */
    const val REACH = 6.0
    /** Match (normalised cross-correlation) at which the plate counts as seen… */
    const val SEEN_Q = 0.55
    /** …below which this frame's answer is not used… */
    const val LOST_Q = 0.45
    /** …and after this many such frames in a row it is lost. */
    const val LOST_FRAMES = 8
    /**
     * Pixels more searched for each frame in a row it matched badly (it moved on meanwhile: at the top of a rep the
     * plates may pass in front of something as dark as they are, the gap under a bed).
     */
    const val LOST_GROW = 8.0
    /** Matching under [SEEN_Q] this many frames in a row: let go, and the plates are looked for afresh. */
    const val POOR_FRAMES = 30
    /** The plate's recent look is kept while the reference matches at least this well… */
    const val RECENT_Q = 0.75
    /** …and used when the reference no longer matches (the plate tips, is partly covered) if it matches this well… */
    const val CHAIN_Q = 0.7
    /** …for at most this many frames in a row (it may drift a little; back at rest the reference takes over). */
    const val CHAIN_FRAMES = 150
    /** …and only when it matches this much better than the reference. */
    const val CHAIN_BETTER = 0.1
    /**
     * Matching only so-so (under [RECENT_Q]) for this many frames in a row: the plate is looked for up to [WIDE_REACH]
     * of its width above and below, and a clearly better match there ([RECENT_Q], and [CHAIN_BETTER] better) is the
     * plate. At the top of a lift the plates pass in front of the dark gap under a bed, black on black; the patch
     * then sat on the gap, matching 0.7, while the plates came down again out of its reach.
     */
    const val WIDE_AFTER = 3
    const val WIDE_REACH = 1.0
    /**
     * The person pointed at the weight ([PlateTracker.pin]): what is found at that point or within this share of the
     * picture's width of it is meant (a finger on a small picture is not exact)…
     */
    const val PIN_REACH = 0.08
    /** …and where nothing is found, a box this share of the picture's width across and [PIN_BOX_H] of that tall. */
    const val PIN_BOX_W = 0.1
    const val PIN_BOX_H = 0.5
    /**
     * A locked weight lying where it was locked ("home") is seen there directly: every [HOME_EVERY] frames the patch
     * taken at the lock is looked for within [HOME_X] of its width to the sides of where it lay and [HOME_Y] up and
     * down, and a match of [HOME_Q] says it lies there, whatever else is followed anywhere. (4th real session: the
     * plates lay back on their pad for four minutes while the dot sat on the hand that had held them. On that
     * session's own stills, a patch taken in one where they lay on the pad matched 0.69 to 0.97 in the others where
     * they lay there, the strap in another place each time, and 0.04 to 0.46 in those where they were in the air:
     * `PlateRealStillsTests`.) Or something
     * plate-like is found by the finder right there: within [HOME_NEAR] of its width of home, sideways and in height,
     * and between [HOME_SMALLER] and [HOME_LARGER] of its width across (its look may have changed since the lock: a
     * strap that lay on it has been picked up).
     */
    const val HOME_EVERY = 3
    /** …and only every this many while it is followed lying there (the look is then only kept up to date; each look costs about as much as following four things). */
    const val HOME_EVERY_THERE = 15
    const val HOME_X = 0.25
    const val HOME_Y = 0.1
    const val HOME_Q = 0.6
    /**
     * …and the place is still about as dark as when it was locked (the mean of the small picture in its box, at most
     * this many grey levels lighter): an empty pad may match a patch of black on white by its edges, but it is white.
     */
    const val HOME_LIGHTER = 40.0
    /**
     * What the finder sees at home counts for less than the weight's own patch there: it does not take the dot from
     * something that finished a lift within this long (the patch does: put down after the last lift, the plates lie
     * at home at once, and the dot stayed on the hand that held the strap).
     */
    const val BUSY_SEC = 1.5
    /** Lost, the thing in the column that is lifted in a rhythm is the weight only if its lifts are this share of the weight's width at least. */
    const val TAKE_RISE_W = 0.12
    /**
     * "The camera moved" is said when most of the view changes at once, and someone walking through the picture does
     * that too (4th real session: the person stood up in front of the phone). A lock is then only set aside: once the
     * view is still, it is back as soon as at least [SAME_VIEW] of the small picture's cells look as they did while
     * the weight last lay at home (within [SAME_VIEW_GREY] grey levels, a change of the whole picture's brightness
     * taken out), and void when that has not come about within [RESUME_SEC] (the camera does stand somewhere else).
     */
    const val SAME_VIEW = 0.7
    const val SAME_VIEW_GREY = 12.0
    const val RESUME_SEC = 12.0
    const val HOME_NEAR = 0.3
    /**
     * Home moves with the weight when it comes to lie somewhere else: put down on the floor beside home (in the column,
     * at home's height, where nothing plate-like was while it lay at home), or come to rest lower than home with the
     * follower still on it (it was locked hanging). Something plate-like seen there twice, this long apart.
     */
    const val REST_SEC = 0.5
    const val HOME_SMALLER = 0.6
    const val HOME_LARGER = 1.5
    /**
     * Off the floor it hangs on its strap from a hand above home: its centre within [COLUMN] of its width to either
     * side of home's. Nothing outside that column is the locked weight, whatever it looks like or does. (No limit
     * below: locked while it hung, it is put down under where it was locked.)
     */
    const val COLUMN = 1.5
    /**
     * In the column a thing may be the weight only between these shares of its width across (the strap wound round the
     * hand is under half the plates' width and lifts with them; tipped towards the camera the plates were 0.58).
     */
    const val COLUMN_SMALLER = 0.55
    const val COLUMN_LARGER = 1.7
    /**
     * Followed, it does not move more than this share of its width between two frames (plus twice what it moved in
     * the last one): a "match" further off is something else that looks like it (the rug's weave, 192 px below).
     */
    const val STEP_MAX = 0.35
    /**
     * For this long after it left home, the thing found in the column above home that has just moved is the weight
     * being picked up: followed at once, without waiting for a rhythm of lifts.
     */
    const val DEPART_SEC = 1.5
    /**
     * Lying at home, only a rise of this share of its width is a lift by itself: a shift on the pad, the strap pulled
     * taut, a foot against the plates are not (4th real session: 20 px of a 144 px wide weight, 0.14, counted as a
     * rep; the real lifts of both sessions that day were 0.18 to 1.3 of the width, half of it on average). Smaller
     * ones count as part of a rhythm, like anything's.
     */
    const val HOME_RISE_W = 0.2
    /**
     * Plates have ends; a strip has none. Lifted off the pad, the plates pass the black strip of a bed's frame, and
     * the patch stayed behind on the strip, matching 0.99, for five seconds (4th real session). What tells them apart
     * in the picture itself: moved [SLIDE] of its width to either side, the patch still matches a strip (at least
     * [SLIDE_SHARE] of its match in place: it can slide along it, and in that session it did, 35 px), and no longer
     * matches plates (their ends are in the wrong place). On that session's stills, patches of the strip, the floor's
     * edge and the rug's edge slid at 0.74 to 0.98 of their match, patches of the plates, lying and hanging, at 0.12
     * to 0.61 (`PlateRealStillsTests`). The follower standing still away from home is tried so
     * every [SLIDE_EVERY] frames; [SLIDES] times in a row: it sits on a strip or an edge, and is given up. (A first
     * version asked whether the place looked as it did while the weight lay at home. On the real stills the strap,
     * running from the plates up across the strip, and the shins beside it made that place differ by 35 to 40 grey
     * levels between "at home" and "lifted", and still parts of the room differed by up to 13 between stills ten
     * seconds apart: it would never have fired.)
     */
    const val SLIDE = 0.25
    const val SLIDE_SHARE = 0.68
    const val SLIDE_EVERY = 2
    const val SLIDES = 3
    /** …standing still: going up or down under this share of its width a frame. */
    const val STAYED_SPEED = 0.015
    /**
     * While the weight is seen lying at home by its own patch, the small picture is kept every [SCENE_EVERY_SEC] (to
     * tell later whether the camera still stands where it stood, [SAME_VIEW]), and what else the finder takes for
     * plates is noted, at most [FIXTURES] places: fixtures of the room, never the weight come to rest ([REST_SEC]).
     */
    const val SCENE_EVERY_SEC = 0.5
    const val FIXTURES = 24
    /** A patch whose brightness varies less than this (grey levels, standard deviation) has nothing to follow. */
    const val MIN_CONTRAST = 2.0
    /** Frames between looks for the plates while none is followed… */
    const val SEARCH_IDLE = 3
    /** …and while one is (new candidates, before the set and between sets). */
    const val SEARCH_EVERY = 15
    /** While counting with the weight followed, only this seldom. */
    const val SEARCH_COUNTING = 30

    /** A rep's rise: at least this share of the plate's width… */
    const val MIN_RISE_W = 0.035
    /** …and this many pixels… */
    const val MIN_RISE_PX = 2.5
    /** …and this many times the height's noise from frame to frame… */
    const val NOISE_K = 7.0
    /** …and, once there are reps, this share of the usual rise (the median of the last 5). */
    const val USUAL_SHARE = 0.35
    /** Counted once the plate has come back down this share of its rise. */
    const val TURN = 0.3
    /** The next rep may begin once it has come down this share of the rise. */
    const val REARM = 0.6
    /** …and this share of the picture's height (at 1280 px 3.8: clutter at the picture's edge wiggled 2–4 px into "reps"). */
    const val MIN_RISE_H = 0.003
    /**
     * A lift (from the last moment at the bottom to the top) shorter than this is a jolt or the plates jiggling on the
     * strap (first real session: jiggles 0.10–0.14 s were counted as reps; real lifts take 0.30–0.37 s)…
     */
    const val MIN_LIFT_SEC = 0.17
    /**
     * …and one longer than this is a drift or the plates being picked up, not a lift (a rep "lifted" over 8.2 s was
     * counted): then the bottom moves up to where they were lowest in the last [LOW_WINDOW] seconds.
     */
    const val MAX_LIFT_SEC = 3.0
    const val LOW_WINDOW = 1.5
    /**
     * The middle of a lift (from 20 % to 80 % of its rise) takes at most this, or at most [STEEP_SHARE] of the whole
     * lift: a lift speeds up and slows down (a smooth lift's middle takes 41 % of it, the real 0.3 s lifts' 0.12 s), a
     * steady drift up does not (60 %).
     */
    const val STEEP_SEC = 0.8
    const val STEEP_SHARE = 0.5
    /** A plate held up this long: start again from where it is. */
    const val MAX_REP_SEC = 10.0
    /**
     * Lifts in a row, a rhythm, that a candidate must make (before the set or in it) to be taken for the weight over
     * the one taken for its look. Two were enough until the second real session: the plates lay on the rug, marked,
     * the person shifted a knee twice, four seconds apart, by 7 and 9 px, and the knee was "the weight" for the rest
     * of the set, with two reps counted that nobody did…
     */
    const val PROVEN_REPS = 3
    /** …each lifted within this (real lifts take 0.3 s; a swaying body "lifts" over a second or more)… */
    const val PROOF_LIFT_SEC = 0.8
    /** …their tops at most this far apart (a set's reps follow each other; a body shifts now and then). */
    const val RUN_GAP_SEC = 4.0
    /**
     * A rise of this share of the weight's own width is a lift by itself and counted at once (the knee's shifts were
     * 0.07 and 0.09 of its width; the real exercise lifts the plates 0.3 and more). A smaller one is counted only as
     * part of a rhythm of [PROVEN_REPS] (the first ones together when the last of them comes), and at once from then
     * on, in this set and the next ones, for as long as the same thing is followed: a single small rise of something
     * that never lifted in a rhythm is a nudge, a foot against the plates, a twitch.
     */
    const val SURE_RISE_W = 0.2
    /**
     * The weight has not made a rep for this long while the set goes on: other things are looked for and followed
     * again, and one that lifts in a rhythm takes over (the wrong thing was taken, or the plates were put down and
     * picked up elsewhere).
     */
    const val IDLE_SEC = 4.0
    /** Before anything moved: another candidate this much better-looking takes over. */
    const val BETTER = 1.3

    /** Anchors for the camera's shake ([Steady]): this many… */
    const val ANCHORS = 4
    /** …each this many cells of the small picture across and down… */
    const val ANCHOR_W = 6
    const val ANCHOR_H = 4
    /** …below this share of the picture's height (nearer the plates: a phone that tips moves the bottom most)… */
    const val ANCHOR_FROM = 0.3
    /** …where no cell changed by more than this many grey levels lately (the running maximum decays by [MOTION_DECAY] a frame)… */
    const val ANCHOR_STILL = 12.0
    const val MOTION_DECAY = 0.99
    /** …with this much edge (mean squared difference of the cells above and below, per cell). */
    const val ANCHOR_EDGE = 60.0
    /** An anchor is used while it matches at least this well… */
    const val ANCHOR_Q = 0.7
    /** …and is dropped after 10 frames further than this from the others' median (pixels). */
    const val ANCHOR_AGREE = 1.5
    /** Frames watched before anchors are chosen: on the first frames nothing has moved yet, the person looks still. */
    const val ANCHOR_WARM = 30
    /** A cell is busy above this many times the picture's 90th percentile of change (a shaking phone moves every edge). */
    const val ANCHOR_BUSY = 2.5
    /** An anchor's patch: at most this many samples across and down… */
    const val ANCHOR_COLS = 24
    const val ANCHOR_ROWS = 32
    /** …looked for this many pixels around where it should be (a phone on the floor shakes slowly). */
    const val ANCHOR_REACH = 3.0

    /** The camera itself moving ([ViewWatch]): the small picture in blocks of this many cells… */
    const val VIEW_CELLS = 2
    /** …a block changed by more than this (grey levels, the frame's mean brightness taken out)… */
    const val CHANGE_GREY = 12.0
    /** …in this share of the picture or more: the view itself changed (the phone picked up, turned, knocked). */
    const val MOVE_SHARE = 0.45
    /** The whole view shifted by up to this many blocks… */
    const val SHIFT_CELLS = 2
    /** …when shifting the last picture explains this one this much better than not shifting it… */
    const val SHIFT_GAIN = 0.6
    /** …and the change is at least this much on average (grey levels). */
    const val SHIFT_GREY = 3.0
    /** The still anchors moved up or down this share of the picture's height: the phone slid or tipped. */
    const val MOVED_H = 0.025
    /** Still again: under this share of blocks changing, and not shifted… */
    const val STILL_SHARE = 0.08
    /** …for this long; then the finding starts afresh. */
    const val STILL_SEC = 0.8
}

/**
 * The camera frame as one number a pixel (0…255) in the upright picture's pixels, x across, y down: how far from black
 * it is ([Blackness]), not how bright.
 */
abstract class Grey(val width: Int, val height: Int) {
    abstract fun at(x: Int, y: Int): Int
}

/**
 * What the plates are found and followed in: the largest of a pixel's red, green and blue. Black plates, a black
 * strap, the gap under a bed are low in all three; blue jeans, a blue hoodie, skin, brown wood are low in brightness
 * but high in one channel. In the first four real sessions (2 and 3 Dec 2026) the person wore jeans and a blue hoodie
 * every time: in brightness the plates lifted in front of the body melted into it ("part of something taller", score
 * 0.06), a knee, a thigh and a lap were taken for the weight, and the dark wooden floor along the picture's bottom
 * edge outscored the plates; in this the clothes and the wood are lighter and the plates stand out.
 */
object Blackness {
    fun of(r: Int, g: Int, b: Int): Int = if (r >= g) (if (r >= b) r else b) else (if (g >= b) g else b)
}

/** A grey picture held in an array (tests, the bench). */
class ArrayGrey(width: Int, height: Int, private val pixels: ByteArray) : Grey(width, height) {
    override fun at(x: Int, y: Int): Int = pixels[y * width + x].toInt() and 0xFF
}

/**
 * A camera buffer of RGBA pixels read as the upright picture. [rotation]: clockwise degrees that make the buffer
 * upright (as [LiveCrop.toBuffer]). Valid only while the camera frame is open.
 */
class BufferGrey(
    private val buffer: java.nio.ByteBuffer, bufferW: Int, bufferH: Int, rowStride: Int, pixelStride: Int, rotation: Int,
) : Grey(if (rotation % 180 == 0) bufferW else bufferH, if (rotation % 180 == 0) bufferH else bufferW) {
    // Upright (x, y) → byte index base + x × ax + y × ay.
    private val base: Int
    private val ax: Int
    private val ay: Int

    init {
        when (rotation) {
            90 -> { base = (bufferH - 1) * rowStride; ax = -rowStride; ay = pixelStride }
            180 -> { base = (bufferH - 1) * rowStride + (bufferW - 1) * pixelStride; ax = -pixelStride; ay = -rowStride }
            270 -> { base = (bufferW - 1) * pixelStride; ax = rowStride; ay = -pixelStride }
            else -> { base = 0; ax = pixelStride; ay = rowStride }
        }
    }

    override fun at(x: Int, y: Int): Int {
        val i = base + x * ax + y * ay
        return Blackness.of(buffer.get(i).toInt() and 0xFF, buffer.get(i + 1).toInt() and 0xFF, buffer.get(i + 2).toInt() and 0xFF)
    }

    companion object {
        /** A grid of [w] × [h] cells in the buffer's orientation turned upright (the same turn as the pixels). */
        fun upright(cells: FloatArray, w: Int, h: Int, rotation: Int): FloatArray {
            if (rotation % 360 == 0) return cells
            val uw = if (rotation % 180 == 0) w else h
            val uh = if (rotation % 180 == 0) h else w
            val out = FloatArray(w * h)
            for (y in 0 until uh) for (x in 0 until uw) {
                val (bx, by) = when (rotation) {
                    90 -> y to h - 1 - x
                    180 -> w - 1 - x to h - 1 - y
                    270 -> w - 1 - y to x
                    else -> x to y
                }
                out[y * uw + x] = cells[by * w + bx]
            }
            return out
        }
    }
}

/** A place found by [PlateFinder]: its box in upright pixels and how plate-like it looks. */
class PlateCandidate(
    val x0: Double, val y0: Double, val x1: Double, val y1: Double, val score: Double, val dark: Double, val fill: Double,
    /** Its box in the small picture's cells (x0, y0, x1, y1, inclusive). */
    val cells: IntArray = IntArray(4),
    /** The score's other parts: how low (0.3…1), how big (0…1.5); a piece of something taller; cut off at a side. */
    val low: Double = 1.0, val size: Double = 1.0, val part: Boolean = false, val side: Boolean = false,
    /** The darkness level it was found at. */
    val level: Double = 0.0,
) {
    val w: Double get() = x1 - x0
    val h: Double get() = y1 - y0
}

private fun overlap(a: DoubleArray, b: DoubleArray): Double {
    val ix = max(0.0, min(a[2], b[2]) - max(a[0], b[0]))
    val iy = max(0.0, min(a[3], b[3]) - max(a[1], b[1]))
    val inter = ix * iy
    val u = (a[2] - a[0]) * (a[3] - a[1]) + (b[2] - b[0]) * (b[3] - b[1]) - inter
    return if (u > 0) inter / u else 0.0
}

/** Either box's centre lies inside the other. */
private fun nested(a: DoubleArray, b: DoubleArray): Boolean {
    val ax = 0.5 * (a[0] + a[2]); val ay = 0.5 * (a[1] + a[3])
    val bx = 0.5 * (b[0] + b[2]); val by = 0.5 * (b[1] + b[3])
    return (ax in b[0]..b[2] && ay in b[1]..b[3]) || (bx in a[0]..a[2] && by in a[1]..a[3])
}

private fun PlateCandidate.box() = doubleArrayOf(x0, y0, x1, y1)

/**
 * A blob the finder did not keep, and why (for the trace): "small", "big", "hollow" (does not fill its box), "tall",
 * "wide", "high" (above the lower two thirds), "bright" (not dark enough), "same" (another candidate in its place
 * scored better). Box in upright pixels.
 */
class PlateReject(val x0: Double, val y0: Double, val x1: Double, val y1: Double, val level: Double, val why: String)

/** Step 1: dark, compact, plate-sized blobs low in the small picture. */
object PlateFinder {
    /**
     * [small]: the upright picture as block means, [w] × [h] cells, row-major; each cell is [block] pixels of the
     * full picture. Best first, at most a few.
     */
    fun find(small: FloatArray, w: Int, h: Int, block: Double, why: MutableList<PlateReject>? = null): List<PlateCandidate> {
        val r = max(2, (PlateTuning.BG_SHARE * w).roundToInt())
        val bg = boxMean(small, w, h, r)
        val rel = FloatArray(w * h) { ((bg[it] - small[it]) / max(bg[it], 16f)) }
        val bright = percentile(small, 0.75)
        val found = ArrayList<PlateCandidate>()
        val label = IntArray(w * h)
        val stack = IntArray(w * h)
        val pix = IntArray(w * h)
        val set = BooleanArray(w * h)
        // The loosest level's blobs: which blob each cell is in, each blob's box area and whether it is plate-shaped.
        val loose = IntArray(w * h) { -1 }
        val looseArea = ArrayList<Int>()
        val looseShaped = ArrayList<Boolean>()
        for ((li, level) in PlateTuning.LEVELS.withIndex()) {
            label.fill(0)
            openAcross(rel, level, w, h, set)
            for (start in 0 until w * h) {
                if (label[start] != 0 || !set[start]) continue
                // One 4-connected blob.
                var sp = 0; var n = 0
                stack[sp++] = start; label[start] = 1
                var bx0 = w; var by0 = h; var bx1 = -1; var by1 = -1
                var sum = 0.0; var dark = 0.0
                while (sp > 0) {
                    val p = stack[--sp]
                    pix[n++] = p
                    val y = p / w; val x = p - y * w
                    if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y
                    sum += small[p]; dark += rel[p]
                    if (x > 0 && label[p - 1] == 0 && set[p - 1]) { label[p - 1] = 1; stack[sp++] = p - 1 }
                    if (x < w - 1 && label[p + 1] == 0 && set[p + 1]) { label[p + 1] = 1; stack[sp++] = p + 1 }
                    if (y > 0 && label[p - w] == 0 && set[p - w]) { label[p - w] = 1; stack[sp++] = p - w }
                    if (y < h - 1 && label[p + w] == 0 && set[p + w]) { label[p + w] = 1; stack[sp++] = p + w }
                }
                val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
                var bad = shapeWhy(n, bw, bh, w, h)
                if (li == 0) {
                    val k = looseArea.size
                    for (i in 0 until n) loose[pix[i]] = k
                    // "No plate" for its pieces only when taller than wide (a trouser leg): plates hang or lie in front
                    // of a wide one (the dark gap under a bed).
                    looseArea += bw * bh; looseShaped += bad == null || by1 - by0 <= bx1 - bx0
                }
                if (bad == null && (by0 + by1 + 1) / 2.0 < PlateTuning.LOW_FROM * h) bad = "high"
                if (bad == null && sum / n > PlateTuning.MAX_BRIGHT * bright) bad = "bright"
                if (bad != null) {
                    if (why != null && n >= 4) why += PlateReject(bx0 * block, by0 * block, (bx1 + 1) * block, (by1 + 1) * block, level, bad)
                    continue
                }
                val fill = n.toDouble() / (bw * bh)
                val darkness = dark / n
                val low = PlateTuning.LOW_MIN + (1 - PlateTuning.LOW_MIN) *
                    (((by1 + 1).toDouble() / h - PlateTuning.LOW_FROM) / (1 - PlateTuning.LOW_FROM)).coerceIn(0.0, 1.0)
                val across = bw / (PlateTuning.FULL_SIZE * w)
                val size = min(1.0, across).let { it * it } * (1 + PlateTuning.BIG * (across - 1).coerceIn(0.0, 1.0))
                val wide = bw.toDouble() / bh
                val shape = PlateTuning.TALL_SCORE + (1 - PlateTuning.TALL_SCORE) * ((wide - 1) / (PlateTuning.FLAT_FROM - 1)).coerceIn(0.0, 1.0)
                // A piece of something bigger and taller that is no plate's shape (a trouser leg, at a looser darkness).
                val k = loose[pix[0]]
                val part = k >= 0 && !looseShaped[k] && looseArea[k] > PlateTuning.PART * bw * bh
                val side = bx0 == 0 || bx1 == w - 1
                val score = darkness * fill * low * size * shape * (if (part) PlateTuning.PART_SCORE else 1.0) * (if (side) PlateTuning.SIDE_SCORE else 1.0)
                found += PlateCandidate(
                    bx0 * block, by0 * block, (bx1 + 1) * block, (by1 + 1) * block, score, darkness, fill, intArrayOf(bx0, by0, bx1, by1),
                    low, size, part, side, level,
                )
            }
        }
        found.sortByDescending { it.score }
        val kept = ArrayList<PlateCandidate>()
        for (c in found) {
            val b = c.box()
            if (kept.all { k -> overlap(b, k.box()) < PlateTuning.SAME && !nested(b, k.box()) }) kept += c
            else why?.add(PlateReject(c.x0, c.y0, c.x1, c.y1, c.level, "same"))
        }
        return kept
    }

    /** Why a blob is not a plate's shape and size (compact: fills its box, neither a pole nor a line; plate-sized), or null. */
    private fun shapeWhy(n: Int, bw: Int, bh: Int, w: Int, h: Int): String? {
        if (n < 4 || bw < max(2.0, PlateTuning.MIN_W * w) || bh < 2) return "small"
        if (bw > PlateTuning.MAX_W * w || bh > PlateTuning.MAX_H * h) return "big"
        val fill = n.toDouble() / (bw * bh)
        if (fill < PlateTuning.MIN_FILL) return "hollow"
        if (bh > PlateTuning.MAX_TALL * bw) return "tall"
        if (bw > PlateTuning.MAX_WIDE * bh) return "wide"
        return null
    }

    /**
     * The cells darker than [level], kept only where three in a row across are, then grown back by one cell each
     * side: a strap or a thin line (one or two cells wide) is cut off the plate it hangs from; a plate keeps its
     * shape. Without this a small plate and its strap make one tall blob that is no plate's shape.
     */
    internal fun openAcross(rel: FloatArray, level: Double, w: Int, h: Int, out: BooleanArray) {
        val core = BooleanArray(w * h)
        for (y in 0 until h) for (x in 1 until w - 1) {
            val i = y * w + x
            core[i] = rel[i - 1] >= level && rel[i] >= level && rel[i + 1] >= level
        }
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            out[i] = core[i] || (x > 0 && core[i - 1]) || (x < w - 1 && core[i + 1])
        }
    }

    /** Mean over a (2r+1)² box, cut at the edges (summed-area table). */
    internal fun boxMean(a: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val ii = DoubleArray((w + 1) * (h + 1))
        for (y in 0 until h) {
            var row = 0.0
            for (x in 0 until w) {
                row += a[y * w + x]
                ii[(y + 1) * (w + 1) + x + 1] = ii[y * (w + 1) + x + 1] + row
            }
        }
        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val ya = max(0, y - r); val yb = min(h, y + r + 1)
            for (x in 0 until w) {
                val xa = max(0, x - r); val xb = min(w, x + r + 1)
                val s = ii[yb * (w + 1) + xb] - ii[ya * (w + 1) + xb] - ii[yb * (w + 1) + xa] + ii[ya * (w + 1) + xa]
                out[y * w + x] = (s / ((yb - ya) * (xb - xa))).toFloat()
            }
        }
        return out
    }

    /** numpy's default (linear) percentile. */
    internal fun percentile(a: DoubleArray, q: Double): Double {
        val s = a.copyOf(); s.sort()
        val pos = q * (s.size - 1)
        val i = pos.toInt()
        return if (i + 1 < s.size) s[i] + (s[i + 1] - s[i]) * (pos - i) else s[i]
    }

    internal fun percentile(a: FloatArray, q: Double): Double {
        val s = a.copyOf(); s.sort()
        val pos = q * (s.size - 1)
        val i = pos.toInt()
        return if (i + 1 < s.size) s[i] + (s[i + 1] - s[i]) * (pos - i) else s[i].toDouble()
    }
}

/** One rep as [PlateCounter] saw it, in its own pixels-up heights. Times in its clock. */
class PlateRep(val t: Double, val top: Double, val start: Double, val rise: Double, val low: Double, val peak: Double)

/**
 * Step 4: reps in one height series (pixels, up = more), each counted at the turn. [unit]: the plate's width, px;
 * [height]: the picture's height, px (a rep rises at least [PlateTuning.MIN_RISE_H] of it).
 */
class PlateCounter(private val unit: Double, height: Double = 0.0) {
    private val floor = PlateTuning.MIN_RISE_H * height
    /**
     * The set's usual rise so far in plate widths, from reps counted before this plate was followed (after the camera
     * moved, or the plates were found again): until it has reps of its own, a rep must be a real part of that.
     */
    var carried = 0.0
    private var armed = true
    private var rising = false
    private var low = Double.NaN
    private var lowT = 0.0
    private var peak = 0.0
    private var peakT = 0.0
    private var prev = Double.NaN
    private var prev2 = Double.NaN
    private val d2 = ArrayList<Double>()
    private class Seen(val t: Double, val y: Double)
    /** The heights of the last [PlateTuning.MAX_LIFT_SEC] + 0.5 seconds. */
    private val hist = ArrayDeque<Seen>()
    val reps = ArrayList<PlateRep>()

    /** How unsteady the height is from frame to frame (pixels, one standard deviation), from its second differences. */
    fun noise(): Double {
        if (d2.size < 10) return 0.5
        val recent = d2.subList(max(0, d2.size - 90), d2.size).map { abs(it) }.sorted()
        val m = recent.size
        val median = if (m % 2 == 1) recent[m / 2] else 0.5 * (recent[m / 2 - 1] + recent[m / 2])
        return median / 0.6745 / sqrt(6.0)
    }

    /** The rise that makes a rep, pixels. */
    fun need(): Double {
        var n = maxOf(maxOf(PlateTuning.MIN_RISE_W * unit, PlateTuning.MIN_RISE_PX), floor, PlateTuning.NOISE_K * noise())
        if (reps.size >= 2) {
            val last = reps.subList(max(0, reps.size - 5), reps.size).map { it.rise }.sorted()
            val m = last.size
            val usual = if (m % 2 == 1) last[m / 2] else 0.5 * (last[m / 2 - 1] + last[m / 2])
            n = max(n, PlateTuning.USUAL_SHARE * usual)
        } else if (carried > 0) {
            n = max(n, PlateTuning.USUAL_SHARE * carried * unit)
        }
        return n
    }

    /** Where the plate rests between reps (the low the next rep starts from), when known. */
    val base: Double? get() = if (low.isNaN()) null else low

    /** Starts again from the next height (after the plate was lost: what came before is not comparable). */
    fun rearm() {
        armed = true; rising = false; low = Double.NaN; prev = Double.NaN; prev2 = Double.NaN
        hist.clear()
    }

    /** The lift in progress went from 20 % to 80 % of [rise] within [PlateTuning.STEEP_SEC]. */
    private fun steep(rise: Double): Boolean {
        var t20 = Double.NaN
        for (p in hist) if (p.t in lowT..peakT && p.y <= low + 0.2 * rise) t20 = p.t
        if (t20.isNaN()) return true
        for (p in hist) if (p.t in t20..peakT && p.y >= low + 0.8 * rise) return p.t - t20 <= PlateTuning.STEEP_SEC || p.t - t20 <= PlateTuning.STEEP_SHARE * (peakT - lowT)
        return true
    }

    /** Moving right now: in a lift, or up and down by a rep's rise within the last [PlateTuning.LOW_WINDOW]. */
    fun stirring(): Boolean {
        if (rising) return true
        if (hist.size < 2) return false
        var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        val now = hist.last().t
        for (p in hist) if (now - p.t <= PlateTuning.LOW_WINDOW) { lo = min(lo, p.y); hi = max(hi, p.y) }
        return hi - lo >= need()
    }

    /** The height [y] at [t]. A rep the moment it is certain, else null. */
    fun push(t: Double, y: Double): PlateRep? {
        if (!prev.isNaN() && !prev2.isNaN()) {
            d2 += y - 2 * prev + prev2
            if (d2.size > 300) d2.subList(0, 100).clear()
        }
        prev2 = prev; prev = y
        hist.addLast(Seen(t, y))
        while (t - hist.first().t > PlateTuning.MAX_LIFT_SEC + 0.5) hist.removeFirst()
        if (low.isNaN()) { low = y; lowT = t; return null }
        if (armed) {
            if (y < low) { low = y; lowT = t }
            // Still at the bottom: the lift starts from the last moment there (not from a low point long before).
            else if (!rising && y <= low + max(0.4 * PlateTuning.MIN_RISE_PX, 2.5 * noise())) lowT = t
            if (t - lowT > PlateTuning.MAX_REP_SEC) { low = y; lowT = t }
            if (!rising && y - low >= need()) { rising = true; peak = y; peakT = t }
            if (rising) {
                if (y > peak) { peak = y; peakT = t }
                var rise = peak - low
                if (t - lowT > PlateTuning.MAX_LIFT_SEC) {
                    // Too slow for a lift (a drift, the plates picked up and now hanging): the bottom is where they have
                    // been lowest lately, the top the highest since.
                    val lo = hist.filter { t - it.t <= PlateTuning.LOW_WINDOW }.minBy { it.y }
                    low = lo.y; lowT = lo.t
                    val hi = hist.filter { it.t >= lowT }.maxBy { it.y }
                    peak = hi.y; peakT = hi.t
                    rise = peak - low
                    if (rise < need()) { rising = false; return null }
                }
                if (peak - y >= max(PlateTuning.TURN * rise, 2.5 * noise()) && peakT - lowT >= PlateTuning.MIN_LIFT_SEC) {
                    if (!steep(rise)) { rising = false; low = y; lowT = t; return null }
                    val rep = PlateRep(t, peakT, lowT, rise, low, peak)
                    reps += rep
                    armed = false; rising = false
                    return rep
                }
                if (t - lowT > PlateTuning.MAX_REP_SEC) { rising = false; low = y; lowT = t }
            }
            return null
        }
        // After a rep: wait for the way down before the next one can start.
        val r = reps.last()
        if (y <= r.peak - PlateTuning.REARM * r.rise || t - r.t > PlateTuning.MAX_REP_SEC) { armed = true; low = y; lowT = t }
        return null
    }
}

/**
 * Step 2: one candidate followed at full resolution. Its place is a shift ([dx], [dy], pixels) of the reference
 * patch taken when it was found.
 */
class PlateTrack(grey: Grey, c: PlateCandidate, val score: Double, private val anchor: Boolean = false) {
    /** The box when found, upright pixels. */
    val box = c.box()
    /** The plate's width (pixels): the scale of everything about it. */
    val unit = c.w
    private val ox: Int
    private val oy: Int
    private val sx: Int
    private val sy: Int
    private val cols: Int
    private val rows: Int
    private val reachPx: Double
    private val patch: FloatArray
    var dx = 0.0
        private set
    var dy = 0.0
        private set
    private var vx = 0.0
    private var vy = 0.0
    /** How well the patch matched in the last frame (−1…1). */
    var q = 1.0
        private set
    private var bad = 0
    var alive: Boolean
        private set
    /** Reps since it was found: whether it moves like a lifted weight. */
    var practice = PlateCounter(unit, grey.height.toDouble())
    /** Reps since the set began: the count, if this is the weight. */
    var counter = PlateCounter(unit, grey.height.toDouble())
    /** Sampled positions looked at in the last frame (the work it cost). */
    var cost = 0
        private set

    /** The camera's shake ([Steady]) when it was found: its own shift is measured from there. */
    var base = 0.0
    /** Frames in a row an anchor disagreed with the others. */
    internal var off = 0
    /** When it was found (the tracker's clock). */
    var born = 0.0
    /** When it first lifted in a rhythm ([PlateTuning.PROVEN_REPS] in a row): small rises after that are reps at once. */
    var provenAt = Double.POSITIVE_INFINITY
    internal var baseX = 0.0

    init {
        val bw = c.w; val bh = c.h
        val tx0: Int; val tx1: Int; val ty0: Int; val ty1: Int
        if (anchor) {
            tx0 = c.x0.toInt(); tx1 = min(grey.width - 2, c.x1.toInt()); ty0 = c.y0.toInt(); ty1 = min(grey.height, c.y1.toInt())
        } else {
            tx0 = max(0, (c.x0 - PlateTuning.MARGIN_X * bw).toInt())
            tx1 = min(grey.width - 2, (c.x1 + PlateTuning.MARGIN_X * bw).toInt())
            val above = max(0, (c.y0 - PlateTuning.ABOVE * bh).toInt())
            val below = min(min(grey.height, (c.y1 + PlateTuning.BELOW * bh).toInt()), (grey.height - max(4.0, PlateTuning.ROOM * bh)).toInt())
            ty1 = below
            ty0 = if (below - above < 8) max(0, below - 8) else above
        }
        sx = max(1, ceilDiv(tx1 - tx0, if (anchor) PlateTuning.ANCHOR_COLS else PlateTuning.PATCH_COLS))
        sy = max(1, ceilDiv(ty1 - ty0, if (anchor) PlateTuning.ANCHOR_ROWS else PlateTuning.PATCH_ROWS))
        reachPx = if (anchor) PlateTuning.ANCHOR_REACH else PlateTuning.REACH
        cols = max(4, (tx1 - tx0) / sx)
        rows = max(4, (ty1 - ty0) / sy)
        ox = tx0; oy = ty0
        val a = FloatArray(cols * rows)
        alive = fits(grey, 0, 0)
        if (alive) sample(grey, ox, oy, a)
        var mean = 0.0
        for (v in a) mean += v
        mean /= a.size
        var norm = 0.0
        for (i in a.indices) { val d = a[i] - mean; a[i] = d.toFloat(); norm += d * d }
        norm = sqrt(norm)
        if (norm < PlateTuning.MIN_CONTRAST * sqrt(a.size.toDouble())) alive = false
        else for (i in a.indices) a[i] = (a[i] / norm).toFloat()
        patch = a
    }

    private fun ceilDiv(a: Int, b: Int) = (a + b - 1) / b

    /** Samples in the patch: one comparison costs this many multiplications. */
    val samples: Int get() = cols * rows

    /** Pixels up from where it was found (the plate's height, before any smoothing). */
    val up: Double get() = -dy

    /** Its box now (upright pixels). */
    fun now(): DoubleArray = doubleArrayOf(box[0] + dx, box[1] + dy, box[2] + dx, box[3] + dy)

    private fun fits(grey: Grey, dx: Int, dy: Int): Boolean {
        val x = ox + dx; val y = oy + dy
        return x >= 0 && y >= 0 && x + (cols - 1) * sx + sx / 2 < grey.width && y + (rows - 1) * sy < grey.height
    }

    /** The patch's samples at pixel ([x0], [y0]): [sx] apart across (each the mean of two pixels), [sy] apart down. */
    private fun sample(grey: Grey, x0: Int, y0: Int, out: FloatArray) {
        val half = sx / 2
        var i = 0
        for (r in 0 until rows) {
            val y = y0 + r * sy
            for (c in 0 until cols) {
                val x = x0 + c * sx
                out[i++] = if (sx > 1) 0.5f * (grey.at(x, y) + grey.at(x + half, y)) else grey.at(x, y).toFloat()
            }
        }
    }

    // The window read once per frame: every pixel row the search can reach, at the patch's columns.
    private var win = FloatArray(0)
    private var winX = 0
    private var winY = 0
    private var winCols = 0
    private var winRows = 0

    private fun read(grey: Grey, kx: Int, cx0: Int, yLo: Int, yHi: Int) {
        // One sample more each side than the search: the parabola looks one step beyond the best.
        winX = ox + cx0 - (kx + 1) * sx
        winY = max(0, oy + yLo)
        val yEnd = min(grey.height - 1, oy + yHi + (rows - 1) * sy)
        winCols = cols + 2 * (kx + 1)
        winRows = max(0, yEnd - winY + 1)
        if (win.size < winCols * winRows) win = FloatArray(winCols * winRows)
        val half = sx / 2
        for (r in 0 until winRows) {
            val y = winY + r
            for (c in 0 until winCols) {
                val x = winX + c * sx
                win[r * winCols + c] = if (x < 0 || x + half >= grey.width) 0f
                else if (sx > 1) 0.5f * (grey.at(x, y) + grey.at(x + half, y)) else grey.at(x, y).toFloat()
            }
        }
    }

    private val memo = HashMap<Long, Double>()
    private val recentMemo = HashMap<Long, Double>()
    /**
     * The plate as it looked a moment ago (taken where it was matched, every frame the reference matched well), for
     * when it changes its look in a rep: a plate on a strap through its hole tips as it is lifted, a foot covers
     * part of it. Then it is followed from frame to frame on this, for at most [PlateTuning.CHAIN_FRAMES] frames,
     * until the reference matches again (back on the floor it looks as it did, and the height is exact again).
     */
    private var recent: FloatArray? = null
    private var chained = 0
    /** Frames in a row the reference matched only so-so. */
    private var soso = 0
    /**
     * The locked weight: it is held to [PlateTuning.STEP_MAX] between frames, and not looked for far off when it
     * matches poorly (what is found far off is something else; a lost locked weight is found again by [PlateTracker]).
     */
    internal var leashed = false
    /** Found again in this frame after being lost: its heights before do not compare with those from now. */
    var back = false
        private set
    /** This frame was followed on the plate's recent look, not on the reference. */
    var onRecent = false
        private set

    /**
     * Normalised cross-correlation of [tpl] with the picture at shift ([dx], [dy]) from where the reference was taken
     * (the window must hold it); −2 where it does not fit.
     */
    private fun score(grey: Grey, tpl: FloatArray, memo: HashMap<Long, Double>, dx: Int, dy: Int): Double {
        val key = (dx.toLong() shl 32) or (dy.toLong() and 0xffffffffL)
        memo[key]?.let { return it }
        val s = if (!fits(grey, dx, dy)) -2.0 else {
            val c0 = (ox + dx - winX) / sx
            val r0 = oy + dy - winY
            if (c0 < 0 || c0 + cols > winCols || r0 < 0 || r0 + (rows - 1) * sy >= winRows) {
                -2.0
            } else {
                var sum = 0.0; var sum2 = 0.0; var dot = 0.0
                var i = 0
                for (r in 0 until rows) {
                    var o = (r0 + r * sy) * winCols + c0
                    for (c in 0 until cols) {
                        val v = win[o++].toDouble()
                        sum += v; sum2 += v * v; dot += tpl[i++] * v
                    }
                }
                val n = (rows * cols).toDouble()
                val varSum = sum2 - sum * sum / n
                // The patch has mean 0, so Σ patch × (v − mean v) = Σ patch × v.
                if (varSum <= 1e-9) 0.0 else dot / sqrt(varSum)
            }
        }
        memo[key] = s
        cost++
        return s
    }

    private fun parabola(a: Double, b: Double, c: Double): Double {
        val den = a - 2 * b + c
        return if (den >= 0) 0.0 else (0.5 * (a - c) / den).coerceIn(-0.5, 0.5)
    }

    private class Match(val q: Double, val dx: Double, val dy: Double)

    /** Where [tpl] matches best around ([cx0], [cy0]): coarse steps, a second look if that was at the edge, pixel steps, a parabola. */
    private fun search(grey: Grey, tpl: FloatArray, memo: HashMap<Long, Double>, cx0: Int, cy: Int, kx: Int, ky: Int): Match {
        var cy0 = cy
        var best = -3.0; var bx = cx0; var by = cy0
        for (attempt in 0 until 2) {
            for (j in -ky..ky) for (i in -kx..kx) {
                val x = cx0 + i * sx; val y = cy0 + j * sy
                val s = score(grey, tpl, memo, x, y)
                if (s > best) { best = s; bx = x; by = y }
            }
            if (abs(by - cy0) < ky * sy - sy / 2 || attempt == 1) break
            cy0 = by
        }
        for (y in by - sy + 1 until by + sy) {
            val s = score(grey, tpl, memo, bx, y)
            if (s > best) { best = s; by = y }
        }
        val fy = parabola(score(grey, tpl, memo, bx, by - 1), best, score(grey, tpl, memo, bx, by + 1))
        val fx = parabola(score(grey, tpl, memo, bx - sx, by), best, score(grey, tpl, memo, bx + sx, by)) * sx
        return Match(best, bx + fx, by + fy)
    }

    /** The plate's look now, at the pixel shift nearest to ([x], [y]), normalised like the reference. */
    private fun keep(grey: Grey, x: Double, y: Double) {
        val ix = x.roundToInt(); val iy = y.roundToInt()
        if (!fits(grey, ix, iy)) { recent = null; return }
        val a = recent ?: FloatArray(cols * rows).also { recent = it }
        sample(grey, ox + ix, oy + iy, a)
        var mean = 0.0
        for (v in a) mean += v
        mean /= a.size
        var norm = 0.0
        for (i in a.indices) { val d = a[i] - mean; a[i] = d.toFloat(); norm += d * d }
        norm = sqrt(norm)
        if (norm < PlateTuning.MIN_CONTRAST * sqrt(a.size.toDouble())) { recent = null; return }
        for (i in a.indices) a[i] = (a[i] / norm).toFloat()
    }

    /** Step 2 for one frame: where the plate is now. */
    fun follow(grey: Grey) {
        memo.clear(); recentMemo.clear(); cost = 0
        onRecent = false
        back = false
        if (!alive) return
        val px = dx + vx; val py = dy + vy
        val reach = reachPx + 1.5 * abs(vy) + (if (anchor) 0.0 else PlateTuning.LOST_GROW * bad)
        val ky = ceil(reach / sy).toInt()
        val kx = 1 + ceil(abs(vx) / sx).toInt()
        val cx0 = px.roundToInt()
        val cy0 = py.roundToInt()
        // Read once: two coarse searches at most (the second around the first's edge), then pixel steps.
        read(grey, kx, cx0, cy0 - 2 * ky * sy - sy, cy0 + 2 * ky * sy + sy)
        var m = search(grey, patch, memo, cx0, cy0, kx, ky)
        // Taken somewhere else than it was heading: its speed says nothing about the next frame.
        var jumped = false
        if (anchor || m.q >= PlateTuning.RECENT_Q) soso = 0
        else if (++soso >= PlateTuning.WIDE_AFTER && soso % PlateTuning.WIDE_AFTER == 0 && !leashed) {
            // So-so where it should be for a while: it may have gone on unseen (see [PlateTuning.WIDE_AFTER]).
            val far = max(ky + 1, ceil(PlateTuning.WIDE_REACH * unit / sy).toInt())
            read(grey, kx, cx0, cy0 - 2 * far * sy - sy, cy0 + 2 * far * sy + sy)
            val wide = search(grey, patch, memo, cx0, cy0, kx, far)
            if (wide.q >= PlateTuning.RECENT_Q && wide.q > m.q + PlateTuning.CHAIN_BETTER) { m = wide; soso = 0; jumped = true }
        }
        val r = recent
        if (m.q >= PlateTuning.RECENT_Q) {
            chained = 0
            if (!anchor) keep(grey, m.dx, m.dy)
        } else if (r != null && chained < PlateTuning.CHAIN_FRAMES) {
            // The reference matches only so-so: the plate looks different now (tipped, partly covered). Its look of a
            // moment ago, if that matches clearly better, says where it is. (A tipped plate still matched its flat
            // reference at 0.6, 25 pixels off: so-so is not good enough when there is something better.)
            val c = search(grey, r, recentMemo, cx0, cy0, kx, ky)
            if (c.q >= PlateTuning.CHAIN_Q && c.q > m.q + PlateTuning.CHAIN_BETTER) {
                m = c
                chained++
                onRecent = true
                keep(grey, c.dx, c.dy)
            } else if (m.q >= PlateTuning.LOST_Q) {
                chained = 0
            }
        }
        if (leashed && m.q >= PlateTuning.LOST_Q) {
            val step = sqrt((m.dx - dx) * (m.dx - dx) + (m.dy - dy) * (m.dy - dy))
            if (step > PlateTuning.STEP_MAX * unit + 2 * sqrt(vx * vx + vy * vy)) m = Match(0.0, dx, dy)
        }
        q = m.q
        if (m.q >= PlateTuning.LOST_Q) {
            if (jumped) { vx = 0.0; vy = 0.0 } else { vx = 0.5 * vx + 0.5 * (m.dx - dx); vy = 0.5 * vy + 0.5 * (m.dy - dy) }
            dx = m.dx; dy = m.dy
            bad = 0
        } else {
            bad++
            vx = 0.0; vy = 0.0
            if (bad >= PlateTuning.LOST_FRAMES) alive = false
        }
    }

    /** Frames in a row it matched under [PlateTuning.SEEN_Q] (the tracker lets it go after [PlateTuning.POOR_FRAMES]). */
    internal var poor = 0

    /** Let go: it has matched poorly too long. */
    internal fun drop() { alive = false }

    /**
     * Pixels to add to [up] for the counters: where this one was put on the weight in place of another that had been
     * following it a little off ([PlateTracker]), the height goes on from that one's without a step.
     */
    internal var lift0 = 0.0

    /** How far it moves up or down from frame to frame now (pixels, steadied over the last few). */
    val climb: Double get() = abs(vy)

    /** Where [peek] matched best: the shift from where the patch was taken (pixels). */
    var peekDx = 0.0
        private set
    var peekDy = 0.0
        private set

    /**
     * How well the reference patch matches now around where it was taken, within [rx] of its width to the sides and
     * [ry] up and down (the best match there; where, in [peekDx] and [peekDy]). Nothing about what is followed changes:
     * this is a look at one place.
     */
    fun peek(grey: Grey, rx: Double, ry: Double): Double {
        val kx = max(1, ceil(rx * unit / sx).toInt()); val ky = max(1, ceil(ry * unit / sy).toInt())
        memo.clear()
        val before = cost
        read(grey, kx, 0, -2 * ky * sy - sy, 2 * ky * sy + sy)
        val m = search(grey, patch, memo, 0, 0, kx, ky)
        memo.clear()
        peekCost = cost - before
        cost = before
        peekDx = m.dx; peekDy = m.dy
        return m.q
    }

    /**
     * How much of its match is left when the patch it is followed by now (the reference, or its recent look when that
     * is what holds it) is moved [share] of its width to the left or to the right, the better of the two, as a share
     * of its match in place: near 1 for a strip or an edge (it can slide along it), far less for a thing with ends.
     */
    fun slides(grey: Grey, share: Double): Double {
        val tpl = recent?.takeIf { onRecent } ?: patch
        val k = max(1, (share * unit / sx).roundToInt())
        val cx = dx.roundToInt(); val cy = dy.roundToInt()
        val scratch = HashMap<Long, Double>()
        val before = cost
        read(grey, k, cx, cy - sy, cy + sy)
        val here = score(grey, tpl, scratch, cx, cy)
        val best = max(score(grey, tpl, scratch, cx - k * sx, cy), score(grey, tpl, scratch, cx + k * sx, cy))
        cost = before
        return if (here <= 0.05) 0.0 else best / here
    }

    /** Positions looked at by the last [peek]. */
    var peekCost = 0
        private set

    /** Close enough to [other] (where a lost plate was) in place and size to be the same plate found again. */
    fun near(other: PlateTrack): Boolean = near(other.now(), other.unit)

    /** The same for a place: the box [b] of something [width] across. */
    fun near(b: DoubleArray, width: Double): Boolean {
        val a = now()
        val ax = 0.5 * (a[0] + a[2]); val ay = 0.5 * (a[1] + a[3])
        val bx = 0.5 * (b[0] + b[2]); val by = 0.5 * (b[1] + b[3])
        return abs(ax - bx) < width && abs(ay - by) < width && unit / width in 0.6..1.6
    }
}

/**
 * The camera's own shake, from a few still patches of the room with edges in them ("anchors"): the median of their
 * shifts. A phone standing on the floor wobbles a pixel or two when the person moves; the plates' rep is 10–20
 * pixels, so without this a wobble is a fifth of a rep, and a still plate seems to move. Anchors are taken where the
 * small picture has horizontal edges, nothing has changed lately (a running maximum of the change between frames,
 * decaying slowly) and away from the candidates and the space above them (the strap, the hand, the forearm). An
 * anchor that matches badly or keeps disagreeing with the others is dropped, and another is chosen.
 */
class Steady {
    private val anchors = ArrayList<PlateTrack>()
    // In doubles, as the bench's: in floats a cell right at the "still" line went the other way, and another anchor was taken.
    private var motion: DoubleArray? = null
    private var prev: FloatArray? = null
    /** The shake now (pixels, upright), from where the anchors were when the first ones were chosen. */
    var dx = 0.0
        private set
    var dy = 0.0
        private set
    /** At least two anchors agree this frame. */
    var valid = false
        private set
    val count: Int get() = anchors.size
    var lastCost = 0
        private set

    private var watched = 0
    /** The running maximum of each small-picture cell's change between frames (grey levels), once there are two frames. */
    val moved: DoubleArray? get() = motion

    /** Every frame, the small picture: what has moved lately. */
    fun watch(small: FloatArray) {
        watched++
        val p = prev
        if (p != null && p.size == small.size) {
            val m = motion?.takeIf { it.size == small.size } ?: DoubleArray(small.size).also { motion = it }
            for (i in small.indices) m[i] = max(m[i] * PlateTuning.MOTION_DECAY, abs(small[i].toDouble() - p[i]))
        }
        prev = small.copyOf()
    }

    /** New anchors, while there are fewer than [PlateTuning.ANCHORS]. [keepOut]: boxes (upright pixels) to stay out of. */
    fun choose(grey: Grey, small: FloatArray, w: Int, h: Int, block: Double, keepOut: List<DoubleArray>) {
        val m = motion ?: return
        if (watched < PlateTuning.ANCHOR_WARM) return
        val g = FloatArray(w * h)
        for (y in 1 until h - 1) for (x in 0 until w) g[y * w + x] = abs(small[(y + 1) * w + x] - small[(y - 1) * w + x])
        val pw = PlateTuning.ANCHOR_W; val ph = PlateTuning.ANCHOR_H
        // "Still" next to the rest: when the whole phone shakes every edge changes, the person changes far more.
        val stillMax = max(PlateTuning.ANCHOR_STILL, PlateTuning.ANCHOR_BUSY * PlateFinder.percentile(m, 0.9))
        val found = ArrayList<Pair<Double, DoubleArray>>()
        var y = (PlateTuning.ANCHOR_FROM * h).toInt()
        while (y < h - ph) {
            var x = 0
            while (x < w - pw) {
                var calm = true; var e = 0.0
                for (yy in y until y + ph) for (xx in x until x + pw) {
                    if (m[yy * w + xx] > stillMax) calm = false
                    val v = g[yy * w + xx].toDouble(); e += v * v
                }
                val box = doubleArrayOf(x * block, y * block, (x + pw) * block, (y + ph) * block)
                if (calm && e >= PlateTuning.ANCHOR_EDGE * pw * ph &&
                    keepOut.none { overlap(box, it) > 0 || nested(box, it) } && anchors.none { overlap(box, it.now()) > 0 }
                ) found += e to box
                x += 2
            }
            y += 2
        }
        found.sortByDescending { it.first }
        for ((e, box) in found) {
            if (anchors.size >= PlateTuning.ANCHORS) break
            if (anchors.any { overlap(box, it.now()) > 0 }) continue
            val a = PlateTrack(grey, PlateCandidate(box[0], box[1], box[2], box[3], e, 0.0, 1.0), e, anchor = true)
            if (!a.alive) continue
            a.base = dy
            a.baseX = dx
            anchors += a
        }
    }

    /** Every frame: where the anchors are, and so the shake. */
    fun follow(grey: Grey) {
        lastCost = 0
        for (a in anchors) { a.follow(grey); lastCost += a.cost * a.samples }
        val good = anchors.filter { it.alive && it.q >= PlateTuning.ANCHOR_Q }
        valid = false
        if (good.size >= 2) {
            val ys = good.map { it.base + it.dy }.sorted()
            val xs = good.map { it.baseX + it.dx }.sorted()
            val my = median(ys); val mx = median(xs)
            var agree = 0
            for (a in good) {
                val far = abs(a.base + a.dy - my) > PlateTuning.ANCHOR_AGREE
                a.off = if (far) a.off + 1 else 0
                if (!far) agree++
            }
            // Believed only when most anchors (and at least two) say the same: an anchor on something that moves (the
            // person, still when it was chosen) must not move everything else. On a lab clip it did: a still box in
            // the corner seemed to lift with the person's every move.
            if (agree >= max(2, good.size / 2 + 1)) { dy = my; dx = mx; valid = true }
        }
        anchors.retainAll { it.alive && it.q >= PlateTuning.ANCHOR_Q && it.off < 10 }
    }

    private fun median(s: List<Double>): Double = if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
}

/**
 * Whether the camera itself moves: the whole view changes (most of it at once, with the frame's mean brightness taken
 * out, so the exposure does not count) or shifts (the picture of a moment ago, shifted by a block or two, explains this
 * one far better than unshifted). A person moving in front changes part of the view, not most of it, and does not shift
 * it.
 */
class ViewWatch {
    private var prev: DoubleArray? = null
    /** The share of blocks that changed in the last frame. */
    var share = 0.0
        private set
    /** The view shifted as a whole in the last frame. */
    var shifted = false
        private set

    /** Every frame, the small picture ([w] × [h] cells). */
    fun watch(small: FloatArray, w: Int, h: Int) {
        val k = PlateTuning.VIEW_CELLS
        val bw = w / k; val bh = h / k
        val c = DoubleArray(bw * bh)
        for (y in 0 until bh * k) for (x in 0 until bw * k) c[(y / k) * bw + x / k] += small[y * w + x].toDouble()
        var mean = 0.0
        for (i in c.indices) { c[i] /= (k * k).toDouble(); mean += c[i] }
        mean /= c.size
        val gain = 128.0 / max(1.0, mean)
        for (i in c.indices) c[i] *= gain
        val p = prev?.takeIf { it.size == c.size }
        prev = c
        share = 0.0; shifted = false
        if (p == null) return
        var changed = 0; var e0 = 0.0
        for (i in c.indices) { val d = abs(c[i] - p[i]); e0 += d; if (d > PlateTuning.CHANGE_GREY) changed++ }
        share = changed.toDouble() / c.size
        e0 /= c.size
        if (e0 <= PlateTuning.SHIFT_GREY) return
        var best = e0
        val r = PlateTuning.SHIFT_CELLS
        for (dy in -r..r) for (dx in -r..r) {
            if (dx == 0 && dy == 0) continue
            var sum = 0.0; var n = 0
            for (y in max(0, dy) until bh + min(0, dy)) for (x in max(0, dx) until bw + min(0, dx)) {
                sum += abs(c[y * bw + x] - p[(y - dy) * bw + (x - dx)]); n++
            }
            if (n > 0) best = min(best, sum / n)
        }
        shifted = best < PlateTuning.SHIFT_GAIN * e0
    }
}

/** What the tracker says after a frame. */
class PlateView(
    /** The weight is followed and matched well right now. */
    val seen: Boolean,
    /** Its box now (upright pixels), when followed. */
    val box: DoubleArray?,
    /** Its height, 0 bottom … 1 top of the picture (its box's centre, the camera's shake taken out). */
    val height: Double?,
    /** How sure: the match of its patch (−1…1), 0 when nothing is followed. */
    val sure: Double,
    /** Reps counted in this frame, oldest first (more than one only when the weight was told apart late). */
    val reps: List<PlateRep>,
    /** The count since [PlateTracker.begin]. */
    val count: Int,
    /** The person has locked the weight ([PlateTracker.lock], [PlateTracker.pin]). */
    val locked: Boolean = false,
    /** Locked, and right now neither lying where it was locked nor followed above there ([PlateTracker.missing]). */
    val missing: Boolean = false,
)

/** Steps 1–4 and 6 together. Feed it every frame; [begin] starts a set's count. Not thread-safe. */
class PlateTracker {
    private val tracks = ArrayList<PlateTrack>()
    /** The one taken for the weight. */
    var chosen: PlateTrack? = null
        private set
    private var lost: PlateTrack? = null

    /**
     * What the person locked ([lock], [pin]): where it lay then ([box], upright pixels; [x], [y] its centre), a patch of
     * it there that is never moved ([home], looked at with [PlateTrack.peek]), how wide it is ([unit]), and how dark
     * that place was with it lying there ([dark]: the mean of the small picture in [box]). (Not: the boxes of what else
     * looked like plates at that moment. The weight later hangs in front of such things, a lap, a knee, and was then
     * never taken again.)
     */
    private class Lock(var home: PlateTrack, var box: DoubleArray, var unit: Double, var dark: Double) {
        val x: Double get() = 0.5 * (box[0] + box[2])
        val y: Double get() = 0.5 * (box[1] + box[3])
        /** How well [home] matched at the last look (in frame [lookedAt]), and whether the weight lay at home then. */
        var q = 1.0
        var lookedAt = -1000
        var there = true
        /** When it was last seen to leave home (the tracker's clock); NaN before it ever did. */
        var leftAt = Double.NaN
        /** The small picture as it last was with the weight seen at home (see [PlateTuning.SCENE_EVERY_SEC]), and when. */
        var scene: FloatArray? = null
        var sceneAt = -1e9
        /** Times in a row the follower, standing still away from home, could slide sideways ([PlateTuning.SLIDE]). */
        var astray = 0
        /** What else the finder took for plates while the weight was seen lying at home (boxes): fixtures of the room. */
        val fixtures = ArrayList<DoubleArray>()
        var fixturesAt = -1e9
        /** Something plate-like seen lying where the weight may have been put down ([PlateTuning.REST_SEC]): its box, and since when. */
        var rest: DoubleArray? = null
        var restAt = 0.0
        /** Set aside because the view changed all at once ([PlateTuning.SAME_VIEW]); since when the view has been still again. */
        var paused = false
        var stillSince = Double.NaN
    }
    private var lock: Lock? = null
    /**
     * The locked weight as it is followed now; null when nothing is locked, and while a locked weight is neither
     * followed nor lying at home ([missing]).
     */
    var pinned: PlateTrack? = null
        private set
    /** The person has locked the weight (and the camera has not moved since). */
    val pinning: Boolean get() = lock != null
    /** Locked, and right now neither lying where it was locked nor followed above there: nothing is marked. */
    var missing = false
        private set
    /** In the last frame the locked weight was taken up again (at home, leaving it, or by its lifting). For the trace. */
    var returned = false
        private set
    /** Where the locked weight lay when it was locked (upright pixels), for the trace and the tests. */
    val home: DoubleArray? get() = lock?.box

    private var frame = 0
    private var lastSearch = -1000
    /** Candidates that had their chance lately (box, when). */
    private val tried = ArrayList<Pair<DoubleArray, Double>>()
    /** The camera's shake; a new one after the camera moved. */
    var steady = Steady()
        private set
    val view = ViewWatch()
    /** The camera itself moves or has just moved: nothing is followed, seen or counted until it stands still. */
    var disturbed = false
        private set
    private var calmSince = Double.NaN
    /** How often everything found was void because the camera moved, and why the last time (for the trace). */
    var voids = 0
        private set
    var why = ""
        private set
    private var anchorsAt = Double.NaN
    private var pictureH = 0.0
    /** The set's counted reps' rises, in plate widths (the usual rise, carried across finding the plates again). */
    private val usual = ArrayList<Double>()
    private var lastRepT = -1e9
    /** The blobs the last search did not keep, and why (for the trace). */
    var lastRejected: List<PlateReject> = emptyList()
        private set
    var counting = false
        private set
    var count = 0
        private set
    /** The candidates of the last search, for the trace (what was found, where, how sure)… */
    var lastFound: List<PlateCandidate> = emptyList()
        private set
    /** …and whether that search was in the last frame. */
    var searched = false
        private set
    /** Work in the last frame: patch samples compared, over the candidates and the anchors. */
    var lastCost = 0L
        private set
    val following: Int get() = tracks.size
    /** The candidates followed now (for the trace). */
    val followed: List<PlateTrack> get() = tracks

    fun begin() {
        counting = true
        count = 0
        usual.clear(); lastRepT = -1e9
        for (tr in tracks) tr.counter = PlateCounter(tr.unit, pictureH)
        // A lost one's count is handed on when it is found again: not the last set's.
        lost?.let { it.counter = PlateCounter(it.unit, pictureH) }
    }

    /**
     * The camera itself moved: whatever was found is somewhere else now, or gone. Nothing is followed or counted until
     * the view is still again; then the finding starts from scratch. The count so far is kept. A lock is set aside
     * until it is clear whether the camera stands where it stood ([PlateTuning.SAME_VIEW]); one that never saw the
     * weight at home has nothing to tell that by and is void.
     */
    private fun void(reason: String) {
        if (!disturbed) voids++
        tracks.clear(); chosen = null; lost = null; tried.clear()
        pinned = null
        val l = lock
        if (l != null && l.scene != null) { l.paused = true; l.stillSince = Double.NaN; l.astray = 0; missing = true } else { lock = null; missing = false }
        steady = Steady(); anchorsAt = Double.NaN
        disturbed = true; calmSince = Double.NaN; why = reason
    }

    private fun carried(): Double {
        if (usual.isEmpty()) return 0.0
        val s = usual.subList(max(0, usual.size - 5), usual.size).sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
    }

    fun end() { counting = false }

    /**
     * The person says the weight is at ([x], [y]) (upright pixels of [grey]; [small] as for [push]). What is followed
     * there, or found there now, or else a box around the point, is locked ([Lock]): from this frame on only that is
     * the weight, lying there or hanging above there, until the camera moves or [unlock]. False when nothing could
     * be followed there (a blank spot, or the camera is moving).
     */
    fun pin(t: Double, x: Double, y: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): Boolean {
        if (disturbed) return false
        val reach = PlateTuning.PIN_REACH * grey.width
        // How far the point is from a box (0 inside); of those within reach the nearest, then the smallest.
        fun away(b: DoubleArray): Double {
            val dx = max(0.0, max(b[0] - x, x - b[2])); val dy = max(0.0, max(b[1] - y, y - b[3]))
            return sqrt(dx * dx + dy * dy)
        }
        fun area(b: DoubleArray) = (b[2] - b[0]) * (b[3] - b[1])
        val rejected = ArrayList<PlateReject>()
        val found = PlateFinder.find(small, sw, sh, block, rejected)
        // What the finder makes of that place now comes first: what is followed there may have been found before the
        // weight was put down as it lies (a strap on it, a hand), and its box is that moment's.
        val cand = found.filter { away(it.box()) <= reach }.minWithOrNull(compareBy<PlateCandidate>({ away(it.box()) }, { area(it.box()) }))
        var tr = if (cand != null) null else
            tracks.filter { away(it.now()) <= reach }.minWithOrNull(compareBy<PlateTrack>({ away(it.now()) }, { area(it.now()) }))
        if (tr == null) {
            val c = cand
                // Not kept as a candidate, but there: too high, too small, hollow; never the big things.
                ?: rejected.filter { it.why != "big" && it.why != "wide" && away(doubleArrayOf(it.x0, it.y0, it.x1, it.y1)) <= 0.0 }
                    .minByOrNull { (it.x1 - it.x0) * (it.y1 - it.y0) }
                    ?.let { PlateCandidate(it.x0, it.y0, it.x1, it.y1, 0.0, 0.0, 0.0) }
                ?: run {
                    val w = PlateTuning.PIN_BOX_W * grey.width; val h = PlateTuning.PIN_BOX_H * w
                    val x0 = (x - w / 2).coerceIn(0.0, grey.width - w); val y0 = (y - h / 2).coerceIn(0.0, grey.height - h)
                    PlateCandidate(x0, y0, x0 + w, y0 + h, 0.0, 0.0, 0.0)
                }
            val made = PlateTrack(grey, c, c.score)
            if (!made.alive) return false
            made.born = t
            made.base = steady.dy
            tr = made
        }
        return fasten(t, tr, grey, small, sw, sh, block)
    }

    /**
     * The person says that what is marked now is the weight ("lock target"): as [pin], without pointing. False when
     * nothing is followed well enough to be locked (nothing marked, or the camera is moving).
     */
    fun lock(t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): Boolean {
        val c = chosen ?: return false
        if (disturbed || c.q < PlateTuning.SEEN_Q) return false
        return fasten(t, c, grey, small, sw, sh, block)
    }

    /** The person takes the lock off: the weight is chosen by its look and its lifting again. */
    fun unlock() {
        // What the lock gave goes with it: every rise counted at once only because the person had said "this is it".
        pinned?.let { it.leashed = false; it.provenAt = Double.POSITIVE_INFINITY }
        if (pinned == null) lost = null
        lock = null; pinned = null; missing = false
    }

    /** [tr] is the locked weight from now on, lying where it is now. */
    private fun fasten(t: Double, tr: PlateTrack, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): Boolean {
        val b = tr.now()
        val home = PlateTrack(grey, PlateCandidate(b[0], b[1], b[2], b[3], tr.score, 0.0, 0.0), tr.score)
        if (!home.alive) return false
        pinned?.leashed = false
        lock = Lock(home, b.copyOf(), b[2] - b[0], darkOf(small, cells(b, sw, sh, block), sw))
        tr.provenAt = min(tr.provenAt, t)
        tr.leashed = true
        // Whatever else was followed is of no interest now.
        tracks.clear(); tracks += tr
        chosen = tr; pinned = tr; lost = null; missing = false
        return true
    }

    /** The followed height of [tr] in pixels, up = more, the camera's shake since it was found taken out. */
    private fun up(tr: PlateTrack): Double = tr.lift0 - (tr.dy - (steady.dy - tr.base))

    /**
     * One frame: [grey], the upright picture; [small], the same as block means ([sw] × [sh] cells, row-major), each
     * cell [block] pixels.
     */
    fun push(t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): PlateView {
        frame++
        pictureH = grey.height.toDouble()
        searched = false
        returned = false
        view.watch(small, sw, sh)
        if (view.share >= PlateTuning.MOVE_SHARE || view.shifted) {
            void(if (view.share >= PlateTuning.MOVE_SHARE) "view changed ${(100 * view.share).roundToInt()}%" else "view shifted")
        }
        if (disturbed) {
            // Wait for the camera to stand still again.
            if (view.share < PlateTuning.STILL_SHARE && !view.shifted) {
                if (calmSince.isNaN()) calmSince = t
                if (t - calmSince >= PlateTuning.STILL_SEC) { disturbed = false; lastSearch = -1000; why = "still again" }
            } else calmSince = Double.NaN
            if (disturbed) { lastCost = 0; return PlateView(false, null, null, 0.0, emptyList(), count, lock != null, lock != null) }
        }
        lock?.takeIf { it.paused }?.let { l ->
            // Still again: does the camera stand where it stood?
            if (l.stillSince.isNaN()) l.stillSince = t
            val scene = l.scene
            if (scene != null && sameView(small, scene)) {
                l.paused = false; l.there = false; l.q = 0.0; l.lookedAt = -1000; l.leftAt = Double.NaN
            } else if (t - l.stillSince >= PlateTuning.RESUME_SEC) {
                lock = null; missing = false
            }
        }
        steady.watch(small)
        steady.follow(grey)
        if (steady.valid) {
            // The still anchors themselves moved up or down: the phone slid or tipped. (Not across: anchors are patches
            // of level edges, which say nothing about a shift along them.)
            if (anchorsAt.isNaN()) anchorsAt = steady.dy
            else if (abs(steady.dy - anchorsAt) > PlateTuning.MOVED_H * grey.height) {
                void("anchors moved")
                lastCost = 0
                return PlateView(false, null, null, 0.0, emptyList(), count, lock != null, lock != null)
            }
        }
        lock?.let { if (it.paused) { lastCost = steady.lastCost.toLong(); return PlateView(false, null, null, 0.0, emptyList(), count, true, true) } }
        lock?.let { return locked(it, t, grey, small, sw, sh, block) }
        var cost = steady.lastCost.toLong()
        for (tr in tracks) {
            tr.follow(grey); cost += tr.cost.toLong() * tr.samples
            tr.poor = if (tr.q < PlateTuning.SEEN_Q) tr.poor + 1 else 0
            if (tr.poor >= PlateTuning.POOR_FRAMES) tr.drop()
            if (tr.back) { tr.counter.rearm(); tr.practice.rearm() }
        }
        lastCost = cost
        tracks.removeAll { !it.alive }
        chosen?.let { if (it !in tracks) { lost = it; chosen = null } }
        val c = chosen
        val every = when {
            c == null -> PlateTuning.SEARCH_IDLE
            counting -> PlateTuning.SEARCH_COUNTING
            else -> PlateTuning.SEARCH_EVERY
        }
        // Once the weight is lifting in the set, the others are no longer worth following or looking for; when it has
        // made no rep for a while they are again (the wrong thing may have been taken, see [choose]).
        val settled = counting && c != null &&
            c.counter.reps.size >= PlateTuning.PROVEN_REPS && t - c.counter.reps.last().t <= PlateTuning.IDLE_SEC
        if (settled) tracks.retainAll { it === c }
        if (!settled && frame - lastSearch >= every) {
            val order = search(t, small, sw, sh, block)
            tried.removeAll { t - it.second >= PlateTuning.TRIED_SEC }
            var swapped = false
            for (cand in order) {
                val b = cand.box()
                if (tracks.any { overlap(b, it.now()) > 0.2 || nested(b, it.now()) }) continue
                if (tracks.size >= PlateTuning.KEEP) {
                    // Full: one candidate that has had its chance and not moved gives its place to the next one not
                    // tried lately, so a plate that looks less like one still gets followed.
                    if (swapped || tried.any { overlap(b, it.first) > 0.2 || nested(b, it.first) }) continue
                    val victim = tracks.filter { it !== chosen && it.practice.reps.isEmpty() && t - it.born >= PlateTuning.EXPLORE_SEC && !it.practice.stirring() }
                        .minByOrNull { it.score } ?: break
                    tried += victim.box to t
                    tracks.remove(victim)
                    swapped = true
                }
                val tr = PlateTrack(grey, cand, cand.score)
                if (!tr.alive) continue
                // Plates have ends ([PlateTuning.SLIDE]): the floor along the picture's bottom edge, which had the box for
                // 41 s of the 4th real session and slid along under it, the strip of a bed's frame, are not followed.
                if (tr.slides(grey, PlateTuning.SLIDE) >= PlateTuning.SLIDE_SHARE) { tried += b to t; continue }
                tr.born = t
                tr.base = steady.dy
                tracks += tr
                val was = lost
                if (was != null && chosen == null && tr.near(was)) {
                    // The same plate found again: its count goes on, its rep starts afresh.
                    tr.counter = was.counter.also { it.rearm() }
                    tr.practice = was.practice.also { it.rearm() }
                    tr.provenAt = was.provenAt
                    chosen = tr; lost = null
                }
            }
        }
        if ((steady.count < PlateTuning.ANCHORS && frame % PlateTuning.SEARCH_EVERY == 0) || steady.count == 0) {
            steady.choose(grey, small, sw, sh, block, tracks.map { keepOut(it, grey) })
        }
        feed(t)
        choose(t)
        val now = chosen
        val fresh = if (counting && now != null) due(now) else emptyList()
        return view(t, grey, now, fresh, now != null && (now.score >= PlateTuning.SEEN_SCORE || now.practice.reps.isNotEmpty()))
    }

    /** The finder on this frame: its candidates, what has moved lately first (see [PlateTuning.MOVED_BOOST]). */
    private fun search(t: Double, small: FloatArray, sw: Int, sh: Int, block: Double): List<PlateCandidate> {
        lastSearch = frame
        searched = true
        val rejected = ArrayList<PlateReject>()
        lastFound = PlateFinder.find(small, sw, sh, block, rejected)
        lastRejected = rejected
        // Which to follow first: what has moved lately goes ahead (choosing it still takes reps).
        val moved = steady.moved ?: return lastFound
        return lastFound.sortedByDescending { c -> c.score * (1 + PlateTuning.MOVED_BOOST * min(1.0, stir(moved, c.cells, sw) / PlateTuning.MOVED_GREY)) }
    }

    /** How much the cells [c] (x0, y0, x1, y1 inclusive) of the small picture have changed lately, on average (grey levels). */
    private fun stir(moved: DoubleArray, c: IntArray, sw: Int): Double {
        var sum = 0.0; var n = 0
        for (y in c[1]..c[3]) for (x in c[0]..c[2]) { sum += moved[y * sw + x]; n++ }
        return sum / max(1, n)
    }

    /** Every followed thing's height goes to its own counters. */
    private fun feed(t: Double) {
        for (tr in tracks) {
            if (tr.q < PlateTuning.LOST_Q) continue
            val u = up(tr)
            tr.practice.push(t, u)
            val carry = carried()
            tr.practice.carried = carry; tr.counter.carried = carry
            if (counting) tr.counter.push(t, u)
        }
    }

    /** This frame's answer: [now] is the weight (or nothing is), [fresh] its reps to count now. */
    private fun view(t: Double, grey: Grey, now: PlateTrack?, fresh: List<PlateRep>, looksIt: Boolean): PlateView {
        for (r in fresh) {
            usual += r.rise / max(1e-6, now!!.unit)
            lastRepT = max(lastRepT, r.t)
        }
        count += fresh.size
        var height: Double? = null
        if (now != null && now.q >= PlateTuning.LOST_Q) {
            val b = now.now()
            // Not smoothed: it is a fraction of a pixel steady already, and a 50 ms average lagged big lifts by 2 px.
            height = 1.0 - (0.5 * (b[1] + b[3]) - (steady.dy - now.base)) / grey.height
        }
        val seen = !disturbed && now != null && now.q >= PlateTuning.SEEN_Q && looksIt
        return PlateView(seen, now?.now(), height, now?.q ?: 0.0, fresh, count, lock != null, missing)
    }

    // ---- The lock ----

    /** The centre of [b] is in the column a weight locked at [l] hangs in. */
    private fun inColumn(l: Lock, b: DoubleArray): Boolean =
        abs(0.5 * (b[0] + b[2]) - l.x) <= PlateTuning.COLUMN * l.unit

    /** [b] is where the weight locked at [l] lay, give or take [PlateTuning.HOME_NEAR]. */
    private fun atHome(l: Lock, b: DoubleArray): Boolean =
        abs(0.5 * (b[0] + b[2]) - l.x) <= PlateTuning.HOME_NEAR * l.unit && abs(0.5 * (b[1] + b[3]) - l.y) <= PlateTuning.HOME_NEAR * l.unit

    /**
     * A new follower on [b] for the locked weight, with the count of [from] (what was followed for it before). Its rep
     * begins afresh, unless [from] was following it until now ([goesOn]): then the height goes on from where that one
     * had it, corrected by how far off it was (lifted a little past something as dark as itself, the follower ran on
     * to that and the rep under way was thrown away with it).
     */
    private fun reseat(t: Double, grey: Grey, b: DoubleArray, score: Double, from: PlateTrack?, goesOn: Boolean = false): PlateTrack? {
        val tr = PlateTrack(grey, PlateCandidate(b[0], b[1], b[2], b[3], score, 0.0, 0.0), score)
        if (!tr.alive) return null
        tr.born = t
        tr.base = steady.dy
        if (from != null && goesOn) {
            val f = from.now()
            tr.lift0 = up(from) + 0.5 * (f[1] + f[3]) - 0.5 * (b[1] + b[3])
            tr.counter = from.counter; tr.practice = from.practice
            tr.provenAt = from.provenAt
        } else if (from != null) {
            tr.counter = from.counter.also { it.rearm() }
            tr.practice = from.practice.also { it.rearm() }
            tr.provenAt = from.provenAt
        }
        tr.provenAt = min(tr.provenAt, t)
        return tr
    }

    /** [tr] is the locked weight from now on (and the only thing followed). */
    private fun take(tr: PlateTrack) {
        pinned?.leashed = false
        tr.leashed = true
        tracks.clear(); tracks += tr
        pinned = tr; chosen = tr; lost = null
        returned = true
    }

    /** The cells of the small picture the box [b] (upright pixels) lies in: x0, y0, x1, y1, inclusive. */
    private fun cells(b: DoubleArray, sw: Int, sh: Int, block: Double): IntArray = intArrayOf(
        (b[0] / block).toInt().coerceIn(0, sw - 1), (b[1] / block).toInt().coerceIn(0, sh - 1),
        ((b[2] - 1e-6) / block).toInt().coerceIn(0, sw - 1), ((b[3] - 1e-6) / block).toInt().coerceIn(0, sh - 1),
    )

    /** Most of the small picture looks as [then] did ([PlateTuning.SAME_VIEW]): the camera stands where it stood. */
    private fun sameView(small: FloatArray, then: FloatArray): Boolean {
        if (then.size != small.size || small.isEmpty()) return false
        // The whole picture's change of brightness: the middle of the differences (a person in the view is not it).
        val d = DoubleArray(small.size) { (small[it] - then[it]).toDouble() }
        val shift = PlateFinder.percentile(d, 0.5)
        var same = 0
        for (v in d) if (abs(v - shift) < PlateTuning.SAME_VIEW_GREY) same++
        return same >= PlateTuning.SAME_VIEW * small.size
    }

    /** The mean of the small picture over the cells [c]. */
    private fun darkOf(small: FloatArray, c: IntArray, sw: Int): Double {
        var sum = 0.0; var n = 0
        for (y in c[1]..c[3]) for (x in c[0]..c[2]) { sum += small[y * sw + x]; n++ }
        return sum / max(1, n)
    }

    /**
     * The reps of the locked weight [tr] to count now: as [due], but a rise under [PlateTuning.TAKE_RISE_W] of its
     * width (a change of grip while it hangs), or under [PlateTuning.HOME_RISE_W] when it starts lying at home (a shift
     * on the pad), is a lift only as one of a rhythm.
     */
    private fun dueLocked(l: Lock, tr: PlateTrack): List<PlateRep> {
        // Where its counter's zero is in the picture (a follower put on in place of another counts on from that one's).
        val floor = 0.5 * (tr.box[1] + tr.box[3]) + tr.lift0
        return due(tr) { r ->
            r.rise < PlateTuning.TAKE_RISE_W * l.unit || (abs(floor - r.low - l.y) <= PlateTuning.HOME_NEAR * l.unit && r.rise < PlateTuning.HOME_RISE_W * l.unit)
        }
    }

    /**
     * One frame with a lock on. The weight is, in this order: lying at home (seen there directly); or what has been
     * followed from there without a break, inside the column and not on a place that was there before; or, when that
     * was lost, the thing in the column that has just come up from home, or that is lifted in a rhythm. Otherwise it is
     * [missing]: nothing is marked, nothing counted, and nothing else in the room is taken for it.
     */
    private fun locked(l: Lock, t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): PlateView {
        var cost = steady.lastCost.toLong()
        for (tr in tracks) {
            tr.follow(grey); cost += tr.cost.toLong() * tr.samples
            tr.poor = if (tr.q < PlateTuning.SEEN_Q) tr.poor + 1 else 0
            if (tr.poor >= PlateTuning.POOR_FRAMES || !inColumn(l, tr.now())) tr.drop()
        }
        tracks.removeAll { !it.alive }
        var p = pinned
        if (p != null && p !in tracks) { lost = p; pinned = null; chosen = null; p = null }

        // Home: does it lie where it was locked? Its own patch says, looked at there.
        val was = l.there
        if (frame - l.lookedAt >= (if (p != null && atHome(l, p.now())) PlateTuning.HOME_EVERY_THERE else PlateTuning.HOME_EVERY)) {
            l.lookedAt = frame
            l.q = l.home.peek(grey, PlateTuning.HOME_X, PlateTuning.HOME_Y)
            cost += l.home.peekCost.toLong() * l.home.samples
        }
        var homeBox: DoubleArray? = null
        if (l.q >= PlateTuning.HOME_Q) {
            // As dark as at the lock: the same cells as then, moved by whole cells (a box moved a fraction of a pixel
            // takes in another row of cells, and a row of white pad made the plates "too light" to be at home).
            val c = cells(l.box, sw, sh, block)
            val mx = (l.home.peekDx / block).roundToInt(); val my = (l.home.peekDy / block).roundToInt()
            val there = intArrayOf((c[0] + mx).coerceIn(0, sw - 1), (c[1] + my).coerceIn(0, sh - 1), (c[2] + mx).coerceIn(0, sw - 1), (c[3] + my).coerceIn(0, sh - 1))
            if (darkOf(small, there, sw) <= l.dark + PlateTuning.HOME_LIGHTER) {
                homeBox = doubleArrayOf(l.box[0] + l.home.peekDx, l.box[1] + l.home.peekDy, l.box[2] + l.home.peekDx, l.box[3] + l.home.peekDy)
            }
        }
        var homeScore = l.home.score
        // Whether home's own patch said so (true) or the finder (false, below).
        var byPatch = homeBox != null
        // Seen lying at home just now (not on an older look: it may have left since): the room as it is with it there.
        if (homeBox != null && l.lookedAt == frame && t - l.sceneAt >= PlateTuning.SCENE_EVERY_SEC) { l.scene = small.copyOf(); l.sceneAt = t }

        // Standing still away from home on something it can slide along: a strip or an edge, not plates. It stayed behind.
        val on = p
        if (on != null && homeBox == null && on.q >= PlateTuning.SEEN_Q && !atHome(l, on.now()) && on.climb <= PlateTuning.STAYED_SPEED * l.unit) {
            if (frame % PlateTuning.SLIDE_EVERY == 0) {
                if (on.slides(grey, PlateTuning.SLIDE) >= PlateTuning.SLIDE_SHARE) l.astray++ else l.astray = 0
                if (l.astray >= PlateTuning.SLIDES) { l.astray = 0; on.drop(); tracks.remove(on); lost = on; pinned = null; chosen = null; p = null }
            }
        } else l.astray = 0

        val idle = p != null && counting && !atHome(l, p.now()) && still(t, p)
        // The finder: when home's own look does not say so and nothing is followed (it may lie there looking otherwise,
        // or be on its way up); when what is followed away from home has not lifted for a while (the box may sit on
        // something beside the weight while the weight goes on lifting); and now and then while what is followed away
        // from home is not being lifted (the weight may lie at home with another look than at the lock).
        var order: List<PlateCandidate> = emptyList()
        val away = p != null && homeBox == null && !atHome(l, p.now()) && !busy(t, p)
        // Lying at home and followed there, but looking less and less like the patch taken at the lock: a new patch.
        val faded = p != null && atHome(l, p.now()) && l.q < PlateTuning.RECENT_Q && p.q >= PlateTuning.SEEN_Q && p.climb <= PlateTuning.STAYED_SPEED * l.unit
        if ((((p == null && homeBox == null) || idle) && frame - lastSearch >= PlateTuning.SEARCH_IDLE) ||
            (away && frame - lastSearch >= PlateTuning.SEARCH_EVERY) || (faded && frame - lastSearch >= 4 * PlateTuning.SEARCH_EVERY)
        ) {
            order = search(t, small, sw, sh, block)
            if (homeBox == null || faded) {
                // Lying at home with another look than at the lock (a strap that lay on it has been picked up, it lies
                // a little turned): what the finder sees right there, about its size. Home is that from now on.
                val sized = order.filter { it.w / l.unit in PlateTuning.HOME_SMALLER..PlateTuning.HOME_LARGER }
                var c = sized.filter { atHome(l, it.box()) }.maxByOrNull { it.score }
                if (c == null && !faded) {
                    // Or it has come to lie somewhere else ([PlateTuning.REST_SEC]): under the follower that came down
                    // with it lower than home; or, with nothing followed or the follower sitting somewhere else without
                    // lifting (on the hand that held the strap), in the column on the floor beside home, or lower than
                    // home (it was locked hanging). Never a fixture of the room.
                    val under = p?.takeIf { it.q >= PlateTuning.SEEN_Q && it.climb <= PlateTuning.STAYED_SPEED * l.unit && 0.5 * (it.now()[1] + it.now()[3]) > l.y + PlateTuning.HOME_NEAR * l.unit }?.now()
                    val lying = sized.filter { k ->
                        val b = k.box()
                        val dy = 0.5 * (b[1] + b[3]) - l.y
                        k.score >= PlateTuning.SEEN_SCORE && l.fixtures.none { overlap(it, b) > 0.4 } &&
                            if (under != null) overlap(b, under) > 0.3 || nested(b, under)
                            else (p == null || away) && inColumn(l, b) && (abs(dy) <= 0.5 * PlateTuning.HOME_NEAR * l.unit || dy > PlateTuning.HOME_NEAR * l.unit)
                    }.maxByOrNull { it.score }
                    val before = l.rest
                    if (lying == null) l.rest = null
                    else if (before == null || overlap(before, lying.box()) < 0.6) { l.rest = lying.box(); l.restAt = t }
                    else if (t - l.restAt >= PlateTuning.REST_SEC) { c = lying; l.rest = null }
                }
                // (The floor's edge, a strip of a bed's frame are not where the weight lies: it has ends.)
                val made = c?.let { PlateTrack(grey, it, it.score) }?.takeIf { it.alive && (atHome(l, c.box()) || it.slides(grey, PlateTuning.SLIDE) < PlateTuning.SLIDE_SHARE) }
                if (c != null && made != null) {
                    if (homeBox == null) byPatch = false
                    homeBox = c.box(); homeScore = c.score
                    l.home = made; l.box = c.box(); l.unit = c.w; l.q = 1.0; l.dark = darkOf(small, cells(c.box(), sw, sh, block), sw)
                    l.fixtures.removeAll { overlap(it, c.box()) > 0.1 || nested(it, c.box()) }
                }
            }
        }
        // The room's fixtures: what else looks like plates while the weight is seen lying at home by its own patch.
        val lies = homeBox
        if (lies != null && byPatch && l.lookedAt == frame && t - l.fixturesAt >= 4 * PlateTuning.SCENE_EVERY_SEC) {
            l.fixturesAt = t
            for (k in (if (order.isNotEmpty()) order else search(t, small, sw, sh, block))) {
                val b = k.box()
                if (atHome(l, b) || overlap(b, lies) > 0.0 || nested(b, lies) || l.fixtures.any { overlap(it, b) > 0.4 }) continue
                l.fixtures += b
                if (l.fixtures.size > PlateTuning.FIXTURES) l.fixtures.removeAt(0)
            }
        }
        l.there = homeBox != null
        if (was && !l.there) l.leftAt = t
        if (homeBox != null) {
            // It lies at home: when nothing is followed, home is it; and what is followed somewhere else is not it
            // (unless only the finder says it lies there and that other thing has just been lifted). The height goes
            // on from what was followed when that was close by (it ran a little ahead of the weight), else afresh.
            val on = p
            if (on == null || (!atHome(l, on.now()) && (byPatch || !busy(t, on)))) {
                val close = on != null && on.q >= PlateTuning.LOST_Q && abs(0.5 * (on.now()[1] + on.now()[3]) - 0.5 * (homeBox[1] + homeBox[3])) <= l.unit
                reseat(t, grey, homeBox, homeScore, on ?: lost, goesOn = close)?.let { take(it); p = it }
            }
        } else if (order.isNotEmpty() && (p == null || idle)) {
            // Not at home. The things in the column, about its size, that were not there with the weight at home:
            // those the finder kept, and those it threw out for hanging high or tipped.
            val all = order + lastRejected.filter { it.why == "hollow" || it.why == "high" || it.why == "tall" }.map { r ->
                val b = doubleArrayOf(r.x0, r.y0, r.x1, r.y1)
                PlateCandidate(r.x0, r.y0, r.x1, r.y1, 0.0, 0.0, 0.0, cells(b, sw, sh, block), level = r.level)
            }
            val from = (p ?: lost)?.now()
            val moved = steady.moved
            tried.removeAll { t - it.second >= PlateTuning.TRIED_SEC }
            var up: PlateTrack? = null
            var upAway = Double.MAX_VALUE
            for (cand in all) {
                val b = cand.box()
                if (!inColumn(l, b) || atHome(l, b) || cand.w / l.unit !in PlateTuning.COLUMN_SMALLER..PlateTuning.COLUMN_LARGER) continue
                if (tracks.any { overlap(b, it.now()) > 0.2 || nested(b, it.now()) }) continue
                if (tried.any { overlap(b, it.first) > 0.2 || nested(b, it.first) }) continue
                if (tracks.size >= PlateTuning.KEEP) {
                    // Full: something that has had its chance and has not stirred (a watch, a fold of a sleeve, a phone
                    // on a knee) gives its place to the next thing, and is left alone for a while. Otherwise four dark
                    // things on the person keep the weight itself from ever being followed again.
                    val victim = tracks.filter { it !== p && it.practice.reps.isEmpty() && it.counter.reps.isEmpty() && t - it.born >= PlateTuning.EXPLORE_SEC && !it.practice.stirring() }
                        .minByOrNull { it.born } ?: break
                    tried += victim.now() to t
                    tracks.remove(victim)
                }
                val tr = PlateTrack(grey, cand, cand.score)
                if (!tr.alive) continue
                // A strip or an edge is not followed for the weight (the one it has just been taken off, above all).
                if (tr.slides(grey, PlateTuning.SLIDE) >= PlateTuning.SLIDE_SHARE) { tried += b to t; continue }
                tr.born = t
                tr.base = steady.dy
                tracks += tr
                // Just up from home: of those above it that have been moving, the nearest to where it was last followed.
                if (p == null && !l.leftAt.isNaN() && t - l.leftAt <= PlateTuning.DEPART_SEC && moved != null &&
                    0.5 * (b[1] + b[3]) < l.y && stir(moved, cand.cells, sw) >= PlateTuning.MOVED_GREY
                ) {
                    val fx = from?.let { 0.5 * (it[0] + it[2]) } ?: l.x; val fy = from?.let { 0.5 * (it[1] + it[3]) } ?: l.y
                    val away = abs(0.5 * (b[0] + b[2]) - fx) + abs(0.5 * (b[1] + b[3]) - fy)
                    if (away < upAway) { upAway = away; up = tr }
                }
            }
            up?.let { tr ->
                lost?.let { tr.counter = it.counter.also { c -> c.rearm() }; tr.practice = it.practice.also { c -> c.rearm() }; tr.provenAt = it.provenAt }
                tr.provenAt = min(tr.provenAt, t)
                take(tr); p = tr
            }
        }
        lastCost = cost
        if ((steady.count < PlateTuning.ANCHORS && frame % PlateTuning.SEARCH_EVERY == 0) || steady.count == 0) {
            steady.choose(grey, small, sw, sh, block, tracks.map { keepOut(it, grey) } + listOf(keepOut(l.box, grey)))
        }
        feed(t)
        // Lost, or sitting still away from home: the thing in the column that is lifted in a rhythm is the weight (from
        // something that is followed, only after [PlateTuning.PROVEN_REPS] lifts: two are enough when nothing is).
        // The lifts must be lifts by the weight's own measure (a watch bobbing 6 px three times is not), and from
        // something that is followed the taker must be about the weight's size.
        if (p == null || idle) {
            val mover = tracks.filter { it !== p }.maxWithOrNull(compareBy<PlateTrack>({ lifting(t, it, 0.0) }, { -abs(it.unit / l.unit - 1) }))?.takeIf { m ->
                val n = lifting(t, m, 0.0)
                val last = rhythm(if (counting) m.counter.reps else m.practice.reps).takeLast(if (p == null) 2 else PlateTuning.PROVEN_REPS)
                n >= (if (p == null) 1 else PlateTuning.PROVEN_REPS) && last.all { it.rise >= PlateTuning.TAKE_RISE_W * l.unit } &&
                    (p == null || m.unit / l.unit in PlateTuning.HOME_SMALLER..PlateTuning.HOME_LARGER)
            }
            if (mover != null) {
                mover.provenAt = min(mover.provenAt, (p ?: lost)?.provenAt ?: t)
                take(mover); p = mover
            }
        }
        // Followed and lifting: nothing else in the column is of interest.
        val only = p
        if (only != null && !idle && tracks.size > 1) { tracks.clear(); tracks += only }
        chosen = p
        missing = p == null
        val now = p
        return view(t, grey, now, if (counting && now != null) dueLocked(l, now) else emptyList(), true)
    }

    /**
     * [tr] is being lifted: it finished a lift within [PlateTuning.BUSY_SEC]. (Not: it is rising now. A follower
     * that ran up onto something dark above the weight is "rising" for as long as it sits there.)
     */
    private fun busy(t: Double, tr: PlateTrack): Boolean {
        val last = (if (counting) tr.counter else tr.practice).reps.lastOrNull()
        return last != null && t - last.t <= PlateTuning.BUSY_SEC
    }

    /** [tr] has made no lift for [PlateTuning.IDLE_SEC] and is not in one. */
    private fun still(t: Double, tr: PlateTrack): Boolean {
        val c = if (counting) tr.counter else tr.practice
        val last = c.reps.lastOrNull()
        return (last == null || t - last.t > PlateTuning.IDLE_SEC) && !c.stirring() && t - tr.born > PlateTuning.IDLE_SEC
    }

    private fun keepOut(b: DoubleArray, grey: Grey): DoubleArray {
        val w = b[2] - b[0]; val h = b[3] - b[1]
        return doubleArrayOf(max(0.0, b[0] - 0.5 * w), max(0.0, b[1] - 3 * h - w), min(grey.width.toDouble(), b[2] + 0.5 * w), grey.height.toDouble())
    }

    // ---- Counting and choosing ----

    /**
     * Reps handed to the count at once (a plate that has just proven itself): not those far smaller than the biggest of
     * them (the plates jiggling on the strap before the first real lift).
     */
    private fun real(reps: List<PlateRep>): List<PlateRep> {
        val top = reps.maxOfOrNull { it.rise } ?: return emptyList()
        return reps.filter { it.rise >= PlateTuning.USUAL_SHARE * top }
    }

    /**
     * The reps of the weight [tr] to count now: those after the last one counted (a plate found again, or another one
     * taken over, may have counted the same) that are a lift by themselves ([PlateTuning.SURE_RISE_W]), or one of a
     * rhythm of [PlateTuning.PROVEN_REPS], or made after it first lifted in such a rhythm: a single small rise of
     * something that never did is not a rep. [small]: says of a rise that it counts only in a rhythm.
     */
    private fun due(tr: PlateTrack, small: ((PlateRep) -> Boolean)? = null): List<PlateRep> {
        if (tr.provenAt.isInfinite()) {
            // Since it was found, before the set too: the third of the first three in a row.
            val p = tr.practice.reps
            for (i in 2 until p.size) {
                if (p[i].top - p[i - 1].top <= PlateTuning.RUN_GAP_SEC && p[i - 1].top - p[i - 2].top <= PlateTuning.RUN_GAP_SEC) { tr.provenAt = p[i].t; break }
            }
        }
        val reps = tr.counter.reps
        val n = reps.size
        if (n == 0 || reps[n - 1].t <= lastRepT) return emptyList()
        // How many reps follow each other where each one stands.
        val run = IntArray(n)
        var a = 0
        for (i in 1..n) {
            if (i == n || reps[i].top - reps[i - 1].top > PlateTuning.RUN_GAP_SEC) { for (k in a until i) run[k] = i - a; a = i }
        }
        val out = ArrayList<PlateRep>()
        for (i in 0 until n) {
            val r = reps[i]
            // [small]: rises that are lifts only as part of a rhythm, whatever else is known (see [dueLocked]).
            val alone = (r.rise >= PlateTuning.SURE_RISE_W * tr.unit || r.t > tr.provenAt) && small?.invoke(r) != true
            if (r.t > lastRepT && (run[i] >= PlateTuning.PROVEN_REPS || alone)) out += r
        }
        return if (out.size > 1) real(out) else out
    }

    /** The quick lifts at the end of [reps] that follow each other (tops at most [PlateTuning.RUN_GAP_SEC] apart). */
    private fun rhythm(reps: List<PlateRep>): List<PlateRep> {
        val q = reps.filter { it.top - it.start <= PlateTuning.PROOF_LIFT_SEC }
        if (q.isEmpty()) return q
        var i = q.size - 1
        while (i > 0 && q[i].top - q[i - 1].top <= PlateTuning.RUN_GAP_SEC) i--
        return q.subList(i, q.size)
    }

    /**
     * How many lifts in a row [tr] is making right now, when that is a rhythm ([PlateTuning.PROVEN_REPS] quick ones, or
     * two that are lifts by themselves), else 0. Only for what scores at least [least] as plates.
     */
    private fun lifting(t: Double, tr: PlateTrack, least: Double): Int {
        if (tr.score < least) return 0
        val r = rhythm(if (counting) tr.counter.reps else tr.practice.reps)
        if (r.isEmpty() || t - r.last().t > PlateTuning.RUN_GAP_SEC) return 0
        // Two in a row that are lifts by themselves will do.
        val sure = r.size >= 2 && r.takeLast(2).all { it.rise >= PlateTuning.SURE_RISE_W * tr.unit }
        return if (r.size >= PlateTuning.PROVEN_REPS || sure) r.size else 0
    }

    /** The candidate and the space above it (strap, hand, forearm) and beside it: no anchor there. */
    private fun keepOut(tr: PlateTrack, grey: Grey): DoubleArray = keepOut(tr.now(), grey)

    /**
     * Which one is the weight when nothing is locked. Before anything lifts: the best-looking. Another takes over only
     * by lifting in a rhythm right now ([lifting]) while the one taken makes no rep, and only if it also looks somewhat
     * like plates. What is counted follows from the choice ([due]).
     */
    private fun choose(t: Double) {
        if (tracks.isEmpty()) return
        // Moving like a weight counts only for what also looks somewhat like plates (not a leg bobbing along), and not
        // far less so than the best-looking thing followed.
        val least = max(PlateTuning.MOVE_SCORE, PlateTuning.MOVE_LOOK * tracks.maxOf { it.score })
        fun reps(tr: PlateTrack) = if (counting) tr.counter.reps else tr.practice.reps
        val c = chosen
        val mover = tracks.filter { it !== c }.maxByOrNull { lifting(t, it, least) }?.takeIf { lifting(t, it, least) > 0 }
        if (c == null) {
            // In a set, a weight that has been counted and is lost is not replaced by something that merely looks like
            // plates (3rd real session: the box went to a bag across the room): by itself found again where it was
            // ([push]), or by something lifting.
            val counted = counting && lost?.counter?.reps?.isNotEmpty() == true
            chosen = mover ?: if (counted) null else tracks.maxBy { it.score }
            return
        }
        if (mover != null) {
            // From a weight that is not lifting itself: lying there, or the wrong thing.
            val last = reps(c).lastOrNull()
            val idle = (last == null || t - last.t > PlateTuning.IDLE_SEC) && !(if (counting) c.counter else c.practice).stirring()
            if (idle) chosen = mover
        } else if (!counting && c.practice.reps.isEmpty()) {
            // Before anything moved: another one much better-looking.
            val best = tracks.maxBy { it.score }
            if (best.score > PlateTuning.BETTER * c.score) chosen = best
        }
    }
}
