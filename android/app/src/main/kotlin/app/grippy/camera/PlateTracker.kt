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
//  6. A KNOWN WEIGHT STAYS THE WEIGHT ([PlateTracker.lock], [PlateTracker.pin], and what has lifted in a rhythm).
//     The third real session (3 Dec 2026): 44 reps counted, then the plates, tipped on their strap, stopped matching,
//     and the box jumped to a dark bag a third of the picture away, mid-set. The person asked to lock the target from
//     their phone. Locked, nothing else in the room takes over, whatever it does. Known (locked or proven), a weight
//     that stops matching is looked for at once, and only around where its centre has been ([PlateTuning.HOME_BESIDE]);
//     in a set nothing else is marked meanwhile. And the room is remembered: the small picture is kept while the
//     weight is followed ([PlateTuning.PAST_EVERY_SEC]), and a place that now looks as it did while the weight was
//     somewhere else holds nothing new: no candidate is taken there, and a followed weight sitting on such a place
//     (the patch stays behind on the dark strip of a bed's frame the plates pass on their way up, matching
//     perfectly) has gone astray and is looked for afresh.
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
     * What was pointed at is never given up for something else. While it is lost (covered, carried off) its own look
     * is searched for every this many frames, up to [PIN_LOOK_X] of its width to the sides of where it was pointed at
     * and [PIN_LOOK_Y] above and below, and taken again only at a good match ([RECENT_Q]).
     */
    const val PIN_LOOK_EVERY = 10
    const val PIN_LOOK_X = 0.5
    const val PIN_LOOK_Y = 1.0
    /**
     * A weight that is known (locked or pointed at by the person, or proven by lifting in a rhythm) and then lost is
     * looked for again only around where it has been: up to this many of its widths beside the places its centre was
     * at, [HOME_ABOVE] above the highest of them and [HOME_BELOW] below the lowest (it is lifted off the floor and
     * put back down; it does not walk across the room). In the third real session (3 Dec 2026) the plates, tipped on
     * their strap after 44 reps, stopped matching, and the box jumped to a dark bag a third of the picture away,
     * mid-set; the plates then had to prove themselves again and seven seconds of reps went uncounted.
     */
    const val HOME_BESIDE = 0.75
    const val HOME_ABOVE = 1.5
    const val HOME_BELOW = 0.75
    /**
     * …among what is found there that looks at least this much like plates (hanging tipped they scored 0.085, a piece
     * of the hand above them 0.03) and is between [BACK_SMALLER] and [BACK_LARGER] of its width across (flat on the
     * mat they were 152 px wide, hanging 128, tipped 88).
     */
    const val BACK_SCORE = 0.06
    /**
     * A known weight that has matched under [SEEN_Q] for this many frames in a row is looked for like that at once,
     * while it is still followed as well as it can be: waiting until it was given up ([POOR_FRAMES]) left a second
     * without the weight in every such moment, and a rep or two with it.
     */
    const val BACK_AFTER = 6
    const val BACK_SMALLER = 0.5
    const val BACK_LARGER = 2.0
    /**
     * What looks now as it did while the weight was followed somewhere else is not the weight: a second pair of plates
     * a hand's width from where the real ones were lifted, the dark strip of a bed's frame they pass on their way up
     * (the patch stayed behind on it, matching perfectly, while the plates went on). The small picture is kept every
     * [PAST_EVERY_SEC] while the weight is followed well, the last [PAST_KEEP] of them, each with where the weight was;
     * a place the weight was not in then, that differs from then by less than [SAME_GREY] grey levels a cell on
     * average (once a change of the whole place's brightness of up to [SAME_SHIFT] is taken out), held nothing new.
     */
    const val PAST_EVERY_SEC = 0.5
    const val PAST_KEEP = 16
    const val SAME_GREY = 5.0
    const val SAME_SHIFT = 25.0
    /** The followed weight sitting on such a place for this many frames in a row has gone astray: it is looked for afresh. */
    const val ASTRAY_FRAMES = 4
    /** Places it went astray on are remembered as they looked then (this many at most): never again. */
    const val SHUNNED = 12
    /**
     * Between sets a known weight that stays lost this long gives way to the best-looking thing again (it may have
     * been carried off). In a set it never does: nothing is marked until it is back, or something else lifts in a
     * rhythm.
     */
    const val KNOWN_LOST_SEC = 6.0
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

/** The camera frame's brightness (0…255) in the upright picture's pixels: x across, y down. */
abstract class Grey(val width: Int, val height: Int) {
    abstract fun at(x: Int, y: Int): Int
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
        val r = buffer.get(i).toInt() and 0xFF
        val g = buffer.get(i + 1).toInt() and 0xFF
        val b = buffer.get(i + 2).toInt() and 0xFF
        return (r * 77 + g * 150 + b * 29) shr 8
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
    /** Pointed at by the person: never given up; while lost it is looked for around where it was pointed at. */
    internal var sticky = false
    /** Found again in this frame after being lost: its heights before do not compare with those from now. */
    var back = false
        private set
    /** Frames in a row a pointed-at one has not matched well. */
    private var away = 0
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
        if (stray) {
            q = 0.0
            if (++away % PlateTuning.PIN_LOOK_EVERY == 0) {
                val kxw = ceil(PlateTuning.PIN_LOOK_X * unit / sx).toInt()
                val kyw = ceil(PlateTuning.PIN_LOOK_Y * unit / sy).toInt()
                read(grey, kxw, 0, -2 * kyw * sy - sy, 2 * kyw * sy + sy)
                val home = search(grey, patch, memo, 0, 0, kxw, kyw)
                if (home.q >= PlateTuning.RECENT_Q) {
                    dx = home.dx; dy = home.dy; q = home.q
                    stray = false; back = true
                    away = 0; soso = 0; chained = 0; recent = null; bad = 0
                }
            }
            return
        }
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
        else if (++soso >= PlateTuning.WIDE_AFTER && soso % PlateTuning.WIDE_AFTER == 0) {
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
        if (sticky) {
            if (m.q >= PlateTuning.RECENT_Q) away = 0
            else if (++away >= PlateTuning.LOST_FRAMES && away % PlateTuning.PIN_LOOK_EVERY == 0) {
                // The person pointed at it and it is not where it should be: its own look, all around where it was
                // pointed at (see [PlateTuning.PIN_LOOK_EVERY]).
                val kxw = ceil(PlateTuning.PIN_LOOK_X * unit / sx).toInt()
                val kyw = ceil(PlateTuning.PIN_LOOK_Y * unit / sy).toInt()
                read(grey, kxw, 0, -2 * kyw * sy - sy, 2 * kyw * sy + sy)
                memo.clear()
                val home = search(grey, patch, memo, 0, 0, kxw, kyw)
                if (home.q >= PlateTuning.RECENT_Q && home.q > m.q + PlateTuning.CHAIN_BETTER) {
                    m = home
                    jumped = true; back = true
                    away = 0; soso = 0; chained = 0; recent = null; onRecent = false
                }
            }
        }
        q = m.q
        if (m.q >= PlateTuning.LOST_Q) {
            if (jumped) { vx = 0.0; vy = 0.0 } else { vx = 0.5 * vx + 0.5 * (m.dx - dx); vy = 0.5 * vy + 0.5 * (m.dy - dy) }
            dx = m.dx; dy = m.dy
            bad = 0
        } else {
            bad++
            vx = 0.0; vy = 0.0
            if (bad >= PlateTuning.LOST_FRAMES && !sticky) alive = false
        }
    }

    /** Frames in a row it matched under [PlateTuning.SEEN_Q] (the tracker lets it go after [PlateTuning.POOR_FRAMES]). */
    internal var poor = 0

    /** Pointed at and not where it should be: anything else followed would have been given up by now. */
    val gone: Boolean get() = sticky && (stray || bad >= PlateTuning.LOST_FRAMES || poor >= PlateTuning.POOR_FRAMES)

    /** Found to sit on something that was there before it came ([PlateTracker]): it is not followed there any more. */
    internal var stray = false
        private set

    /** Pointed at, and astray: not seen from now on, until its own look is found again around where it was pointed at. */
    internal fun shun() { stray = true; q = 0.0; vx = 0.0; vy = 0.0 }

    /** Let go: it has matched poorly too long. */
    internal fun drop() { alive = false }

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
    /** A known weight is not where it was and is being looked for around there ([PlateTracker.missing]). */
    val missing: Boolean = false,
)

/** Steps 1–4 together. Feed it every frame; [begin] starts a set's count. Not thread-safe. */
class PlateTracker {
    private val tracks = ArrayList<PlateTrack>()
    /** The one taken for the weight. */
    var chosen: PlateTrack? = null
        private set
    private var lost: PlateTrack? = null
    /**
     * What the person locked ([lock]) or pointed at ([pin]): that and nothing else is the weight, whatever else moves,
     * until the camera itself moves or the person unlocks it. Null: nothing locked.
     */
    var pinned: PlateTrack? = null
        private set
    /** The person has locked the weight (and the camera has not moved since). */
    val pinning: Boolean get() = pinned != null
    /**
     * The one the rest of what is known belongs to: [home], where its centre has been matched well (x0, y0, x1, y1,
     * upright pixels; null before it was), with the greatest width it had ([homeUnit]); [past], the small picture as it
     * was while the weight was followed, with the cells the weight was in ([Past]); [shunned], the places it went
     * astray on, as they looked. All start afresh when something else becomes the weight.
     */
    private var mine: PlateTrack? = null
    private var home: DoubleArray? = null
    private var homeUnit = 0.0
    /** [cells]: x0, y0, x1, y1 of the small picture, inclusive. */
    private class Past(val small: FloatArray, val cells: IntArray)
    private val past = ArrayDeque<Past>()
    private val shunned = ArrayDeque<Past>()
    private var pastAt = -1e9
    private var astray = 0
    private var lostAt = 0.0
    /**
     * A known weight (locked, or proven by lifting in a rhythm) is not where it was followed and is being looked for
     * around where it has been; nothing else is taken for it meanwhile.
     */
    var missing = false
        private set
    /** In the last frame the known weight was found again by its place ([back]). For the trace. */
    var returned = false
        private set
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
     * the view is still again; then the finding starts from scratch. The count so far is kept.
     */
    private fun void(reason: String) {
        if (!disturbed) voids++
        tracks.clear(); chosen = null; lost = null; tried.clear()
        pinned = null
        mine = null; home = null; homeUnit = 0.0; past.clear(); shunned.clear(); astray = 0; missing = false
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
     * there, or found there now, or else a box around the point, is the weight from this frame on: nothing takes over
     * from it, every rise of it that makes a rep is counted at once, and when it is lost nothing else is taken for it:
     * only its own look, found again near where it was pointed at. Until the camera moves. False when nothing could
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
        var tr = tracks.filter { away(it.now()) <= reach }.minWithOrNull(compareBy<PlateTrack>({ away(it.now()) }, { area(it.now()) }))
        if (tr == null) {
            val rejected = ArrayList<PlateReject>()
            val found = PlateFinder.find(small, sw, sh, block, rejected)
            val cand = found.filter { away(it.box()) <= reach }.minWithOrNull(compareBy<PlateCandidate>({ away(it.box()) }, { area(it.box()) }))
                // Not kept as a candidate, but there: too high, too small, hollow; never the big things.
                ?: rejected.filter { it.why != "big" && it.why != "wide" && away(doubleArrayOf(it.x0, it.y0, it.x1, it.y1)) <= 0.0 }
                    .minByOrNull { (it.x1 - it.x0) * (it.y1 - it.y0) }
                    ?.let { PlateCandidate(it.x0, it.y0, it.x1, it.y1, 0.0, 0.0, 0.0) }
                ?: run {
                    val w = PlateTuning.PIN_BOX_W * grey.width; val h = PlateTuning.PIN_BOX_H * w
                    val x0 = (x - w / 2).coerceIn(0.0, grey.width - w); val y0 = (y - h / 2).coerceIn(0.0, grey.height - h)
                    PlateCandidate(x0, y0, x0 + w, y0 + h, 0.0, 0.0, 0.0)
                }
            val made = PlateTrack(grey, cand, cand.score)
            if (!made.alive) return false
            made.born = t
            made.base = steady.dy
            // In place of whatever was followed there, and of the least plate-like one when all places are taken.
            tracks.removeAll { overlap(it.now(), made.now()) > 0.2 || nested(it.now(), made.now()) }
            while (tracks.size >= PlateTuning.KEEP) tracks.remove(tracks.minBy { it.score })
            tracks += made
            tr = made
        }
        take(t, tr)
        return true
    }

    /**
     * The person says that what is marked now is the weight ("lock target"): as [pin], without pointing. False when
     * nothing is followed well enough to be locked (nothing marked, or the camera is moving).
     */
    fun lock(t: Double): Boolean {
        val c = chosen ?: return false
        if (disturbed || c.q < PlateTuning.SEEN_Q) return false
        take(t, c)
        return true
    }

    /** The person takes the lock off: the weight is chosen by its look and its lifting again. */
    fun unlock() {
        pinned?.sticky = false
        pinned = null
    }

    private fun take(t: Double, tr: PlateTrack) {
        tr.provenAt = min(tr.provenAt, t)
        pinned?.sticky = false
        tr.sticky = true
        chosen = tr; pinned = tr; lost = null
        own(tr)
    }

    /** [tr] is the weight now. When that is another thing than before, what was known of the last one is void. */
    private fun own(tr: PlateTrack) {
        if (tr === mine) return
        mine = tr; home = null; homeUnit = 0.0; past.clear(); shunned.clear(); astray = 0
    }

    /** Known to be the weight: locked by the person, or it has lifted in a rhythm. */
    private fun known(tr: PlateTrack): Boolean = tr === pinned || tr.provenAt.isFinite()

    /** The cells of the small picture the box [b] (upright pixels) lies in: x0, y0, x1, y1, inclusive. */
    private fun cells(b: DoubleArray, sw: Int, sh: Int, block: Double): IntArray = intArrayOf(
        (b[0] / block).toInt().coerceIn(0, sw - 1), (b[1] / block).toInt().coerceIn(0, sh - 1),
        ((b[2] - 1e-6) / block).toInt().coerceIn(0, sw - 1), ((b[3] - 1e-6) / block).toInt().coerceIn(0, sh - 1),
    )

    private fun apart(a: IntArray, b: IntArray): Boolean = a[2] < b[0] || b[2] < a[0] || a[3] < b[1] || b[3] < a[1]

    /** [small] looks in and just around the cells [c] as [then] did (see [PlateTuning.SAME_GREY]). */
    private fun alike(small: FloatArray, then: FloatArray, c: IntArray, sw: Int, sh: Int): Boolean {
        if (then.size != small.size) return false
        val x0 = max(0, c[0] - 1); val y0 = max(0, c[1] - 1); val x1 = min(sw - 1, c[2] + 1); val y1 = min(sh - 1, c[3] + 1)
        val n = (x1 - x0 + 1) * (y1 - y0 + 1)
        var shift = 0.0
        for (y in y0..y1) for (x in x0..x1) shift += small[y * sw + x] - then[y * sw + x]
        shift /= n
        if (abs(shift) > PlateTuning.SAME_SHIFT) return false
        var off = 0.0
        for (y in y0..y1) for (x in x0..x1) off += abs(small[y * sw + x] - then[y * sw + x] - shift)
        return off / n < PlateTuning.SAME_GREY
    }

    /**
     * What is at [box] now was there before: 2 when the weight went astray on that very place, 1 when the place looks
     * as it did at a time the weight was followed somewhere else, 0 when it holds something new.
     */
    private fun wasThere(box: DoubleArray, small: FloatArray, sw: Int, sh: Int, block: Double): Int {
        val c = cells(box, sw, sh, block)
        if (shunned.any { !apart(it.cells, c) && alike(small, it.small, it.cells, sw, sh) }) return 2
        return if (past.any { apart(it.cells, c) && alike(small, it.small, c, sw, sh) }) 1 else 0
    }

    /** Where a known weight may be found again (x0, y0, x1, y1 for its centre): around where [keeper] has been. */
    private fun zone(keeper: PlateTrack): DoubleArray {
        val b = keeper.now()
        val x = 0.5 * (b[0] + b[2]); val y = 0.5 * (b[1] + b[3])
        val h = home ?: doubleArrayOf(x, y, x, y)
        val u = max(homeUnit, keeper.unit)
        return doubleArrayOf(
            min(h[0], x) - PlateTuning.HOME_BESIDE * u, min(h[1], y) - PlateTuning.HOME_ABOVE * u,
            max(h[2], x) + PlateTuning.HOME_BESIDE * u, max(h[3], y) + PlateTuning.HOME_BELOW * u,
        )
    }

    private fun within(z: DoubleArray, b: DoubleArray): Boolean =
        0.5 * (b[0] + b[2]) in z[0]..z[2] && 0.5 * (b[1] + b[3]) in z[1]..z[3]

    /** The known weight [keeper] is [tr] from now on (found again): [tr] is what is locked and chosen. */
    private fun pass(keeper: PlateTrack, tr: PlateTrack) {
        tr.provenAt = min(tr.provenAt, keeper.provenAt)
        tracks.remove(keeper)
        if (tr !in tracks) {
            while (tracks.size >= PlateTuning.KEEP) tracks.remove(tracks.minBy { it.score })
            tracks += tr
        }
        if (keeper === pinned) { keeper.sticky = false; tr.sticky = true; pinned = tr }
        chosen = tr; lost = null
        mine = tr
    }

    /**
     * The known weight [keeper] is not where it was followed (it tipped on its strap, was covered, was put down): the
     * most plate-like thing found around where it has been ([zone]; what has just moved first, [order]) that is about
     * its size and was not there already while the weight was somewhere else ([wasThere]) is the weight. Its count goes
     * on, the rep it was in starts afresh. False when nothing there will do yet.
     */
    private fun back(t: Double, grey: Grey, keeper: PlateTrack, order: List<PlateCandidate>, small: FloatArray, sw: Int, sh: Int, block: Double): Boolean {
        val z = zone(keeper)
        for (cand in order) {
            val b = cand.box()
            if (!within(z, b)) continue
            if (cand.score < PlateTuning.BACK_SCORE || cand.w / keeper.unit !in PlateTuning.BACK_SMALLER..PlateTuning.BACK_LARGER) continue
            if (wasThere(b, small, sw, sh, block) > 0) continue
            // Followed already as a candidate of its own (it was found there before the weight was missed): that one.
            val held = tracks.firstOrNull { it !== keeper && (overlap(b, it.now()) > 0.2 || nested(b, it.now())) }
            val tr = held ?: PlateTrack(grey, cand, cand.score).takeIf { it.alive }?.also { it.born = t; it.base = steady.dy } ?: continue
            if (tr.q < PlateTuning.SEEN_Q) continue
            tr.counter = keeper.counter.also { it.rearm() }
            tr.practice = keeper.practice.also { it.rearm() }
            pass(keeper, tr)
            return true
        }
        return false
    }

    /** The followed height of [tr] in pixels, up = more, the camera's shake since it was found taken out. */
    private fun up(tr: PlateTrack): Double = -(tr.dy - (steady.dy - tr.base))

    /**
     * One frame: [grey], the upright picture; [small], the same as block means ([sw] × [sh] cells, row-major), each
     * cell [block] pixels.
     */
    fun push(t: Double, grey: Grey, small: FloatArray, sw: Int, sh: Int, block: Double): PlateView {
        frame++
        pictureH = grey.height.toDouble()
        searched = false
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
            if (disturbed) { lastCost = 0; return PlateView(false, null, null, 0.0, emptyList(), count) }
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
                return PlateView(false, null, null, 0.0, emptyList(), count)
            }
        }
        var cost = steady.lastCost.toLong()
        for (tr in tracks) {
            tr.follow(grey); cost += tr.cost.toLong() * tr.samples
            tr.poor = if (tr.q < PlateTuning.SEEN_Q) tr.poor + 1 else 0
            if (tr.poor >= PlateTuning.POOR_FRAMES && !tr.sticky) tr.drop()
            if (tr.back) { tr.counter.rearm(); tr.practice.rearm() }
        }
        lastCost = cost
        chosen?.takeIf { it.alive && !it.stray && it.q >= PlateTuning.LOST_Q && known(it) }.let { c ->
            // The known weight on a place that looks as it did before the weight came: it stayed behind on a look-alike
            // (or the weight was taken away from in front of one). Not followed there; looked for afresh ([back]).
            val was = if (c == null) 0 else wasThere(c.now(), small, sw, sh, block)
            astray = if (was == 1) astray + 1 else 0
            if (c != null && (was == 2 || astray >= PlateTuning.ASTRAY_FRAMES)) {
                astray = 0
                val here = cells(c.now(), sw, sh, block)
                if (was == 1) {
                    shunned.addLast(Past(small.copyOf(), here))
                    while (shunned.size > PlateTuning.SHUNNED) shunned.removeFirst()
                }
                // Pictures taken while it sat there say the weight was there: it was not.
                past.removeAll { !apart(it.cells, here) && alike(small, it.small, here, sw, sh) }
                if (c.sticky) c.shun() else c.drop()
            }
        }
        tracks.removeAll { !it.alive }
        chosen?.let { if (it !in tracks) { lost = it; lostAt = t; chosen = null } }
        if (pinned?.let { it !in tracks } == true) pinned = null
        returned = false
        val c = chosen
        // The known weight is not where it was followed: it has matched poorly for a moment (it tipped, its look is
        // another now), or the one locked sits there unmatched, or one proven by its lifting was given up. It is looked
        // for at once and often, around where it has been ([back]).
        val keeper = when {
            c != null -> c.takeIf { known(it) && (it.poor >= PlateTuning.BACK_AFTER || it.gone) }
            else -> lost?.takeIf { known(it) && (counting || t - lostAt < PlateTuning.KNOWN_LOST_SEC) }
        }
        missing = keeper != null
        val every = when {
            c == null || missing -> PlateTuning.SEARCH_IDLE
            counting -> PlateTuning.SEARCH_COUNTING
            else -> PlateTuning.SEARCH_EVERY
        }
        // Once the weight is lifting in the set, the others are no longer worth following or looking for; when it has
        // made no rep for a while they are again (the wrong thing may have been taken, or the box sits on a look-alike
        // beside the weight, see [choose]). A locked one is settled from its first rep, any other from its third.
        val settled = counting && c != null && !missing && c.counter.reps.let { r ->
            r.isNotEmpty() && t - r.last().t <= PlateTuning.IDLE_SEC && (c === pinned || r.size >= PlateTuning.PROVEN_REPS)
        }
        if (settled) tracks.retainAll { it === c }
        if (!settled && frame - lastSearch >= every) {
            lastSearch = frame
            searched = true
            val rejected = ArrayList<PlateReject>()
            lastFound = PlateFinder.find(small, sw, sh, block, rejected)
            lastRejected = rejected
            // Which to follow first: what has moved lately goes ahead (choosing it still takes reps).
            val moved = steady.moved
            val order = if (moved == null) lastFound else lastFound.sortedByDescending { c ->
                var sum = 0.0; var n = 0
                for (y in c.cells[1]..c.cells[3]) for (x in c.cells[0]..c.cells[2]) { sum += moved[y * sw + x]; n++ }
                c.score * (1 + PlateTuning.MOVED_BOOST * min(1.0, sum / max(1, n) / PlateTuning.MOVED_GREY))
            }
            if (keeper != null) { returned = back(t, grey, keeper, order, small, sw, sh, block); if (returned) missing = false }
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
                tr.born = t
                tr.base = steady.dy
                tracks += tr
                val was = lost
                // (A known weight comes back only by [back], which is choosier about what it takes.)
                if (was != null && keeper == null && chosen == null && pinned == null && tr.near(was)) {
                    // The same plate found again: its count goes on, its rep starts afresh.
                    tr.counter = was.counter.also { it.rearm() }
                    tr.practice = was.practice.also { it.rearm() }
                    tr.provenAt = was.provenAt
                    chosen = tr; lost = null
                    if (mine === was) mine = tr
                }
            }
        }
        if ((steady.count < PlateTuning.ANCHORS && frame % PlateTuning.SEARCH_EVERY == 0) || steady.count == 0) {
            steady.choose(grey, small, sw, sh, block, tracks.map { keepOut(it, grey) })
        }
        for (tr in tracks) {
            if (tr.q < PlateTuning.LOST_Q) continue
            val u = up(tr)
            tr.practice.push(t, u)
            val carry = carried()
            tr.practice.carried = carry; tr.counter.carried = carry
            if (counting) tr.counter.push(t, u)
        }
        choose(t)
        val now = chosen
        if (now != null) {
            prove(now)
            own(now)
            if (now.q >= PlateTuning.SEEN_Q) {
                // Where it has been, for finding it again.
                val b = now.now()
                val x = 0.5 * (b[0] + b[2]); val y = 0.5 * (b[1] + b[3])
                val h = home
                if (h == null) home = doubleArrayOf(x, y, x, y)
                else { h[0] = min(h[0], x); h[1] = min(h[1], y); h[2] = max(h[2], x); h[3] = max(h[3], y) }
                homeUnit = max(homeUnit, now.unit)
                if (t - pastAt >= PlateTuning.PAST_EVERY_SEC) {
                    pastAt = t
                    past.addLast(Past(small.copyOf(), cells(b, sw, sh, block)))
                    while (past.size > PlateTuning.PAST_KEEP) past.removeFirst()
                }
            }
        }
        val fresh = if (counting && now != null) due(now) else emptyList()
        for (r in fresh) {
            usual += r.rise / max(1e-6, now!!.unit)
            lastRepT = max(lastRepT, r.t)
        }
        count += fresh.size
        var height: Double? = null
        if (now != null && now.q >= PlateTuning.LOST_Q) {
            val b = now.now()
            val raw = 1.0 - (0.5 * (b[1] + b[3]) - (steady.dy - now.base)) / grey.height
            // Not smoothed: it is a fraction of a pixel steady already, and a 50 ms average lagged big lifts by 2 px.
            height = raw
        }
        val seen = !disturbed && now != null && now.q >= PlateTuning.SEEN_Q &&
            (now === pinned || now.score >= PlateTuning.SEEN_SCORE || now.practice.reps.isNotEmpty())
        return PlateView(seen, now?.now(), height, now?.q ?: 0.0, fresh, count, pinned != null, missing)
    }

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
     * something that never did is not a rep.
     */
    private fun due(tr: PlateTrack): List<PlateRep> {
        prove(tr)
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
            if (r.t > lastRepT && (run[i] >= PlateTuning.PROVEN_REPS || r.rise >= PlateTuning.SURE_RISE_W * tr.unit || r.t > tr.provenAt)) out += r
        }
        return if (out.size > 1) real(out) else out
    }

    /** Notes when [tr] first lifted in a rhythm since it was found, before the set too: the third of three in a row. */
    private fun prove(tr: PlateTrack) {
        if (!tr.provenAt.isInfinite()) return
        val p = tr.practice.reps
        for (i in 2 until p.size) {
            if (p[i].top - p[i - 1].top <= PlateTuning.RUN_GAP_SEC && p[i - 1].top - p[i - 2].top <= PlateTuning.RUN_GAP_SEC) { tr.provenAt = p[i].t; break }
        }
    }

    /** The quick lifts at the end of [reps] that follow each other (tops at most [PlateTuning.RUN_GAP_SEC] apart). */
    private fun rhythm(reps: List<PlateRep>): List<PlateRep> {
        val q = reps.filter { it.top - it.start <= PlateTuning.PROOF_LIFT_SEC }
        if (q.isEmpty()) return q
        var i = q.size - 1
        while (i > 0 && q[i].top - q[i - 1].top <= PlateTuning.RUN_GAP_SEC) i--
        return q.subList(i, q.size)
    }

    /** The candidate and the space above it (strap, hand, forearm) and beside it: no anchor there. */
    private fun keepOut(tr: PlateTrack, grey: Grey): DoubleArray {
        val b = tr.now(); val w = b[2] - b[0]; val h = b[3] - b[1]
        return doubleArrayOf(max(0.0, b[0] - 0.5 * w), max(0.0, b[1] - 3 * h - w), min(grey.width.toDouble(), b[2] + 0.5 * w), grey.height.toDouble())
    }

    /**
     * Which one is the weight. Before anything lifts: the best-looking. Another takes over only by lifting in a rhythm
     * right now ([PlateTuning.PROVEN_REPS] quick lifts in a row, or two of [PlateTuning.SURE_RISE_W] of its width) while
     * the one taken makes no rep, and only if it also looks somewhat like plates. What is counted follows from the
     * choice ([due]).
     */
    private fun choose(t: Double) {
        if (tracks.isEmpty()) return
        // Moving like a weight counts only for what also looks somewhat like plates (not a leg bobbing along), and not
        // far less so than the best-looking thing followed.
        val least = max(PlateTuning.MOVE_SCORE, PlateTuning.MOVE_LOOK * tracks.maxOf { it.score })
        fun reps(tr: PlateTrack) = if (counting) tr.counter.reps else tr.practice.reps
        fun lifting(tr: PlateTrack): Int {
            if (tr.score < least) return 0
            val r = rhythm(reps(tr))
            if (r.isEmpty() || t - r.last().t > PlateTuning.RUN_GAP_SEC) return 0
            // Two in a row that are lifts by themselves will do.
            val sure = r.size >= 2 && r.takeLast(2).all { it.rise >= PlateTuning.SURE_RISE_W * tr.unit }
            return if (r.size >= PlateTuning.PROVEN_REPS || sure) r.size else 0
        }
        // Not lifting itself: lying there, or the wrong thing.
        fun idle(tr: PlateTrack): Boolean {
            val last = reps(tr).lastOrNull()
            return (last == null || t - last.t > PlateTuning.IDLE_SEC) && !(if (counting) tr.counter else tr.practice).stirring()
        }
        pinned?.let { p ->
            // The person said which: that one, seen or not, and nothing else in the room. Only where it has been
            // itself may it be found again by its lifting: the box sat on a look-alike beside it (the strip of a bed's
            // frame the plates had hung in front of) while the plates went on lifting.
            chosen = p
            if (counting && tracks.size > 1 && idle(p)) {
                val z = zone(p)
                val mover = tracks.filter { it !== p && within(z, it.now()) }.maxByOrNull { lifting(it) }?.takeIf { lifting(it) > 0 }
                if (mover != null) pass(p, mover)
            }
            return
        }
        val c = chosen
        val mover = tracks.filter { it !== c }.maxByOrNull { lifting(it) }?.takeIf { lifting(it) > 0 }
        if (c == null) {
            // A known weight that is being looked for is not replaced by something that merely looks like plates.
            chosen = mover ?: if (missing) null else tracks.maxBy { it.score }
            return
        }
        if (mover != null) {
            if (idle(c)) chosen = mover
        } else if (!counting && c.practice.reps.isEmpty()) {
            // Before anything moved: another one much better-looking.
            val best = tracks.maxBy { it.score }
            if (best.score > PlateTuning.BETTER * c.score) chosen = best
        }
    }
}
