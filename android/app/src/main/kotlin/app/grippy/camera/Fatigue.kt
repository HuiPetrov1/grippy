// SPDX-License-Identifier: MPL-2.0
// Grippy: how close a set is to failure, rep by rep and inside a rep. Pure maths, no Android. Not part of upstream.
//
// Velocity-based training measures each rep's lifting speed and treats the loss of speed against the set's first
// reps as the sign of fatigue: speed falls rep after rep, about in a straight line, until the lifter can no longer
// complete a rep; the speed of that last rep (the "minimal velocity threshold") is fairly constant for a person
// and an exercise. For the big lifts the speed lost at failure is roughly 40–60 % of the first rep's
// (Sánchez-Medina & González-Badillo 2011; González-Badillo et al.); nobody has measured it for wrist and forearm
// work with a hanging weight, so [FatigueTuning.FAIL_SPEED] takes the middle of that and is the number to tune
// with real sets. Near failure the range of a rep shrinks too (half reps), the pauses between reps grow (resting
// at the bottom), and a rep can stall half way up: all of these feed in.
//
// - `slow`: 1 − the recent lifting speed ÷ the reference speed (the first good reps).
// - `romLoss`: 1 − the recent range ÷ the reference range.
// - `level`: those three things together, 0 fresh … 1 failure (see [FatigueModel.level]).
// - `repsLeft`: the straight line through the last reps' speeds, followed down to [FatigueTuning.FAIL_SPEED]
//   (and the ranges' line down to [FatigueTuning.FAIL_ROM], whichever comes first). Null until there are enough
//   reps after the reference to draw a line, and while the line says nothing (not slowing, or too noisy).
// - Inside a rep ([FatigueModel.lift]): a lift taking much longer than the last one, or the weight standing still
//   part way up, changes the state at once, without waiting for the rep to end.

package app.grippy.camera

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

object FatigueTuning {
    /** Lifting speed (÷ the reference) at which a rep no longer makes it. See the file's head. */
    const val FAIL_SPEED = 0.5
    /** A range (÷ the reference) this small is a half rep: as good as failed. */
    const val FAIL_ROM = 0.55
    /**
     * "Now" is the median of the newest this many reps: one odd rep does not swing the state (on the lab's real
     * clips single reps scatter by ±30 % around their neighbours).
     */
    const val RECENT = 3
    /** Reps the speed line is drawn through, at most… */
    const val LINE_REPS = 6
    /** …and at least. */
    const val LINE_MIN_REPS = 4
    /** The line must fall at least this much speed per rep to say anything. */
    const val MIN_SLOPE = 0.012
    /** …and the reps must scatter around it by less than this many times its fall per rep. */
    const val MAX_SCATTER = 2.5
    /** Further than this, "how many left" is not worth guessing. */
    const val MAX_LEFT = 15
    /** A pause at the bottom this much longer than the first reps' (seconds) starts to count… */
    const val PAUSE_FROM = 0.6
    /** …and counts fully at this much longer. */
    const val PAUSE_FULL = 4.0
    /** In a rep: a lift taking this many times the last one's time is a grind. */
    const val GRIND_LIFT = 1.8
    /** In a rep: the weight moving at under this share of the reference lifting speed… */
    const val STALL_SPEED = 0.15
    /** …for this long (seconds, and this share of the reference lift time) part way up: it stalled. */
    const val STALL_SEC = 0.35
    const val STALL_SHARE = 0.35
    /** A rep at least this fast and full (÷ the reference) is clean: two of them clear an earlier "failure". */
    const val RECOVERED_REP = 0.85
    /** Zones by level. */
    const val STEADY = 0.12
    const val SLOWING = 0.3
    const val GRINDING = 0.55
    const val FAILING = 0.8
}

enum class Zone(val key: String) { Fresh("fresh"), Steady("steady"), Slowing("slowing"), Grinding("grinding"), Failing("failing") }

/** One finished rep as the fatigue model sees it. [speed], [rom]: ÷ the reference (null before there is one). */
class RepFacts(
    val n: Int, val ms: Int, val upMs: Int, val speed: Double?, val rom: Double?,
    /** Seconds the weight rested at the bottom before this rep's lift. */
    val pause: Double,
    /** The weight stood still part way up during this rep. */
    val stalled: Boolean = false,
)

class FatigueState(
    val ms: Int, val level: Double, val zone: Zone, val repsLeft: Int?,
    val slow: Double, val romLoss: Double, val note: String,
)

class FatigueModel {
    private val reps = ArrayList<RepFacts>()
    private var refPause: Double? = null
    var last: FatigueState? = null
        private set
    /** Something failed in this set: a rep stalled, or a lift went back down without reaching the top. */
    private var failed = false
    private var grinding = false

    /** After every finished rep (a rep that was replaced by a better measurement is passed again with its [RepFacts.n]). */
    fun rep(r: RepFacts): FatigueState {
        val i = reps.indexOfFirst { it.n == r.n }
        if (i >= 0) reps[i] = r else { reps.add(r); reps.sortBy { it.n } }
        if (r.stalled) failed = true
        // Two clean reps after a "failure": it was not one (or the lifter came back): measure on.
        if (failed && !r.stalled && cleanAfterFail(r)) failed = false
        grinding = false
        return state(r.ms, liveNote = null).also { last = it }
    }

    /**
     * During a lift ([ms] into the set): it has taken [liftSec] so far, the last finished lift took [lastLiftSec],
     * the reference lift took [refLiftSec]; [stillSec]: how long the weight has hardly moved part way up. Returns
     * a new state only when the zone changes (mid-rep news for the screen), else null.
     */
    fun lift(ms: Int, liftSec: Double, lastLiftSec: Double?, refLiftSec: Double?, stillSec: Double): FatigueState? {
        val ref = refLiftSec ?: return null
        val stalled = stillSec >= max(FatigueTuning.STALL_SEC, FatigueTuning.STALL_SHARE * ref)
        val usual = lastLiftSec ?: ref
        val slowNow = liftSec >= FatigueTuning.GRIND_LIFT * max(usual, ref)
        if (!stalled && !slowNow) return null
        val note = if (stalled) "Stalled — drive it up!" else "Slow one — keep pushing"
        val zone = if (stalled) Zone.Failing else Zone.Grinding
        val was = last
        if (was != null && was.zone.ordinal >= zone.ordinal) return null
        grinding = !stalled
        val base = was ?: state(ms, null)
        val level = max(base.level, if (stalled) 0.9 else FatigueTuning.GRINDING + 0.05)
        return FatigueState(ms, level, zone, if (stalled) 0 else base.repsLeft?.let { min(it, 1) }, base.slow, base.romLoss, note).also { last = it }
    }

    private var cleanReps = 0

    private fun cleanAfterFail(r: RepFacts): Boolean {
        val clean = (r.speed ?: 0.0) >= FatigueTuning.RECOVERED_REP && (r.rom ?: 0.0) >= FatigueTuning.RECOVERED_REP
        cleanReps = if (clean) cleanReps + 1 else 0
        return cleanReps >= 2
    }

    /** A lift went back down without reaching the top: that was failure. */
    fun missed(ms: Int): FatigueState {
        failed = true
        cleanReps = 0
        val base = last ?: state(ms, null)
        return FatigueState(ms, 1.0, Zone.Failing, 0, base.slow, base.romLoss, "That one didn't make it").also { last = it }
    }

    /** The reference rep speed and range are known: everything is measured against them from now. */
    fun reference(pauseSec: Double) { refPause = pauseSec }

    private fun measured(): List<RepFacts> = reps.filter { it.speed != null && it.rom != null }

    private fun state(ms: Int, liveNote: String?): FatigueState {
        val m = measured()
        val n = reps.lastOrNull()?.n ?: 0
        if (m.size < 2) {
            return FatigueState(ms, 0.0, Zone.Fresh, null, 0.0, 0.0, liveNote ?: if (n == 0) "Ready" else "Warming up")
        }
        val a = m[m.size - 1]
        val recent = m.takeLast(FatigueTuning.RECENT)
        val speed = median(recent.map { it.speed!! })
        val rom = median(recent.map { it.rom!! })
        val slow = (1 - speed).coerceIn(0.0, 1.0)
        val romLoss = (1 - rom).coerceIn(0.0, 1.0)
        val pause = refPause?.let { ((a.pause - it - FatigueTuning.PAUSE_FROM) / (FatigueTuning.PAUSE_FULL - FatigueTuning.PAUSE_FROM)).coerceIn(0.0, 1.0) } ?: 0.0
        var level = level(slow, romLoss, pause)
        if (failed) level = max(level, 0.9)
        val left = repsLeft(m)
        // Few reps left on the line is close to failure whatever the level says: none left reaches "failing",
        // 1–2 "grinding". It only ever raises the level.
        if (left != null && !failed) level = max(level, 1.0 - (left + 1.0) / (left + 5.0))
        level = level.coerceIn(0.0, 1.0)
        val zone = zoneOf(level, m.size)
        return FatigueState(ms, round2(level), zone, if (failed) 0 else left, round2(slow), round2(romLoss),
            liveNote ?: note(zone, slow, romLoss, pause, left, m.size))
    }

    /**
     * 0 fresh … 1 failure. Speed is the main sign (all of it at [FatigueTuning.FAIL_SPEED]); a shrinking range and
     * growing pauses add to it the way independent chances do, so any one of them alone can raise the level and
     * together they reach failure sooner.
     */
    fun level(slow: Double, romLoss: Double, pause: Double): Double {
        val v = (slow / (1 - FatigueTuning.FAIL_SPEED)).coerceIn(0.0, 1.0)
        val r = (romLoss / (1 - FatigueTuning.FAIL_ROM)).coerceIn(0.0, 1.0)
        return 1 - (1 - v) * (1 - 0.8 * r) * (1 - 0.4 * pause)
    }

    /** The lines through the last reps' speeds and ranges, followed to where a rep fails. */
    private fun repsLeft(m: List<RepFacts>): Int? {
        // The reference reps themselves are where the line starts from, but the line needs reps after them.
        if (m.size < FatigueTuning.LINE_MIN_REPS + 1) return null
        val recent = m.takeLast(FatigueTuning.RECENT)
        if (median(recent.map { it.speed!! }) <= FatigueTuning.FAIL_SPEED || median(recent.map { it.rom!! }) <= FatigueTuning.FAIL_ROM) return 0
        val last = m.takeLast(FatigueTuning.LINE_REPS)
        val bySpeed = cross(last.map { it.n.toDouble() }, last.map { it.speed!! }, FatigueTuning.FAIL_SPEED)
        val byRom = cross(last.map { it.n.toDouble() }, last.map { it.rom!! }, FatigueTuning.FAIL_ROM)
        val at = listOfNotNull(bySpeed, byRom).minOrNull() ?: return null
        val n = m.last().n
        // The rep at which the line crosses the failure line is the one that fails: the ones before it are left.
        val left = floor(at - n - 1e-9).toInt().coerceAtLeast(0)
        return if (left > FatigueTuning.MAX_LEFT) null else left
    }

    /** Where the least-squares line through ([xs], [ys]) reaches [target], if it falls clearly enough. */
    private fun cross(xs: List<Double>, ys: List<Double>, target: Double): Double? {
        val n = xs.size
        val mx = xs.average(); val my = ys.average()
        var sxx = 0.0; var sxy = 0.0
        for (i in 0 until n) { sxx += (xs[i] - mx) * (xs[i] - mx); sxy += (xs[i] - mx) * (ys[i] - my) }
        if (sxx <= 0) return null
        val slope = sxy / sxx
        if (slope > -FatigueTuning.MIN_SLOPE) return null
        var ss = 0.0
        for (i in 0 until n) { val e = ys[i] - (my + slope * (xs[i] - mx)); ss += e * e }
        val scatter = sqrt(ss / max(1, n - 2))
        if (scatter > FatigueTuning.MAX_SCATTER * -slope) return null
        // From the newest rep's place on the line.
        val fromY = my + slope * (xs.last() - mx)
        return xs.last() + (target - fromY) / slope
    }

    private fun zoneOf(level: Double, measured: Int): Zone = when {
        level >= FatigueTuning.FAILING -> Zone.Failing
        level >= FatigueTuning.GRINDING -> Zone.Grinding
        level >= FatigueTuning.SLOWING -> Zone.Slowing
        level >= FatigueTuning.STEADY || measured >= 6 -> Zone.Steady
        else -> Zone.Fresh
    }

    private fun note(zone: Zone, slow: Double, romLoss: Double, pause: Double, left: Int?, reps: Int): String {
        val slowPct = (slow * 100).roundToInt()
        val romPct = (romLoss * 100).roundToInt()
        val leftText = when (left) {
            null -> null
            0 -> "last one"
            1 -> "1 more in you"
            else -> "about $left left"
        }
        return when (zone) {
            Zone.Fresh -> if (reps <= 3) "Fresh — smooth reps" else "Fresh — full speed"
            Zone.Steady -> when {
                slowPct <= 5 -> "Holding pace"
                else -> "Steady — $slowPct% slower"
            }
            Zone.Slowing -> when {
                romPct >= 15 && romPct > slowPct -> "Range down $romPct% — reach the top"
                pause >= 0.5 -> "Long pauses — keep it moving"
                leftText != null -> "Reps $slowPct% slower · $leftText"
                else -> "Reps $slowPct% slower"
            }
            Zone.Grinding -> if (leftText != null) "Grinding — $leftText" else "Grinding — dig in"
            Zone.Failing -> when (left) {
                0 -> "Failure is here"
                else -> if (leftText != null) "Nearly there — $leftText" else "Last rep or two"
            }
        }
    }

    /** The set is over: one line about how close it came. */
    fun verdict(): String {
        val s = last
        val m = measured()
        return when {
            failed || (s != null && s.level >= 0.95) -> "Taken to failure"
            s == null || m.size < 4 -> "Too few reps to judge"
            s.repsLeft == 0 -> "Stopped right at failure"
            s.repsLeft == 1 || s.repsLeft == 2 -> "Stopped 1–2 reps short of failure"
            s.repsLeft != null && s.repsLeft <= 4 -> "About ${s.repsLeft} reps left in the tank"
            s.repsLeft != null -> "Plenty left — about ${s.repsLeft} more"
            s.slow < 0.1 && s.romLoss < 0.1 -> "Speed held all set — room for more"
            else -> "Slowed ${(s.slow * 100).roundToInt()}% by the end"
        }
    }

    val anyFailed: Boolean get() = failed

    private fun round2(x: Double) = Math.round(x * 100) / 100.0

    private fun median(v: List<Double>): Double {
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else 0.5 * (s[s.size / 2 - 1] + s[s.size / 2])
    }
}
