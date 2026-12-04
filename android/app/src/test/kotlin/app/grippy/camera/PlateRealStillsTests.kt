// SPDX-License-Identifier: MPL-2.0
// Grippy: what the finder makes of the person's real pictures. Needs GRIPPY_LAB (see RealStills.kt). Not part of
// upstream.

package app.grippy.camera

import org.junit.Test

class PlateRealStillsTests {
    private fun describe(c: PlateCandidate, w: Int, h: Int) =
        "(%.3f,%.3f) %3.0fx%-3.0f score %.3f dark %.2f fill %.2f low %.2f size %.2f%s%s".format(
            0.5 * (c.x0 + c.x1) / w, 0.5 * (c.y0 + c.y1) / h, c.w, c.h, c.score, c.dark, c.fill, c.low, c.size,
            if (c.part) " part" else "", if (c.side) " side" else "",
        )

    /** Prints, for every still of the real sets, the finder's best candidates in brightness and in blackness. */
    @Test
    fun whatTheFinderSeesInTheRealStills() {
        RealStill.lab() ?: return
        for (set in listOf("20261203-162039", "20261203-131642", "20261202-230341", "20261202-233634", "20261202-233835")) {
            for (still in RealStill.of(set)) {
                println("== ${still.name}")
                for (black in listOf(false, true)) {
                    val g = still.grey(black)
                    val (small, block) = searchPicture(g)
                    val found = PlateFinder.find(small, g.width / block, g.height / block, block.toDouble())
                    println("   ${if (black) "black " else "bright"}: " + found.take(6).joinToString("\n           ") { describe(it, still.w, still.h) })
                }
            }
        }
    }

    /** Everything the finder found or threw out near a place of one still: `GRIPPY_STILL=set/file,u,v,reach`. */
    @Test
    fun whatIsAtOnePlaceOfOneStill() {
        val lab = RealStill.lab() ?: return
        val ask = System.getenv("GRIPPY_STILL")?.split(",") ?: return
        val still = RealStill.load(java.io.File(lab, "real-sets/" + ask[0]))
        val u = ask[1].toDouble(); val v = ask[2].toDouble(); val reach = ask[3].toDouble()
        for (black in listOf(false, true)) {
            val g = still.grey(black)
            val (small, block) = searchPicture(g)
            val why = ArrayList<PlateReject>()
            val found = PlateFinder.find(small, g.width / block, g.height / block, block.toDouble(), why)
            println("== ${still.name} ${if (black) "black" else "bright"} near ($u, $v)")
            for (c in found) {
                val cx = 0.5 * (c.x0 + c.x1) / still.w; val cy = 0.5 * (c.y0 + c.y1) / still.h
                if (kotlin.math.abs(cx - u) <= reach && kotlin.math.abs(cy - v) <= reach) println("   kept " + describe(c, still.w, still.h))
            }
            for (r in why) {
                val cx = 0.5 * (r.x0 + r.x1) / still.w; val cy = 0.5 * (r.y0 + r.y1) / still.h
                if (kotlin.math.abs(cx - u) <= reach && kotlin.math.abs(cy - v) <= reach)
                    println("   out  (%.3f,%.3f) %3.0fx%-3.0f level %.2f %s".format(cx, cy, r.x1 - r.x0, r.y1 - r.y0, r.level, r.why))
            }
            // The picture's own numbers there: the mean of the search picture in a box of 5 x 5 cells around the place.
            val sw = g.width / block
            val cxc = (u * still.w / block).toInt(); val cyc = (v * still.h / block).toInt()
            var sum = 0.0; var n = 0
            for (y in cyc - 2..cyc + 2) for (x in cxc - 2..cxc + 2) { sum += small[y * sw + x]; n++ }
            println("   mean there %.0f".format(sum / n))
        }
    }

    /**
     * The lock's first question, on the real pictures of the fourth session: with the weight locked where it lay in one
     * still, does its home patch say "lying here" in the stills where it lay there, and "not here" in those where it
     * was in the air? (The camera stood in one place for the whole set, give or take two pixels.)
     */
    @Test
    fun theHomePatchOnTheRealStills() {
        RealStill.lab() ?: return
        val stills = RealStill.of("20261203-162039")
        // Hand-located on the stills: the plates' box where they lie on the pad (stills 7, 8, 11, 12 of 12), pixels.
        val lying = mapOf(7 to doubleArrayOf(696.0, 692.0, 842.0, 720.0), 8 to doubleArrayOf(696.0, 692.0, 840.0, 718.0), 11 to doubleArrayOf(702.0, 692.0, 834.0, 720.0), 12 to doubleArrayOf(730.0, 692.0, 874.0, 722.0))
        val inTheAir = setOf(9, 10)
        for (from in listOf(7, 8, 12)) {
            val g0 = stills[from - 1].grey()
            val b = lying.getValue(from)
            val home = PlateTrack(g0, PlateCandidate(b[0], b[1], b[2], b[3], 0.5, 0.0, 0.0), 0.5)
            org.junit.Assert.assertTrue(home.alive)
            val line = StringBuilder("locked in still $from:")
            for ((i, still) in stills.withIndex()) {
                val n = i + 1
                val q = home.peek(still.grey(), PlateTuning.HOME_X, PlateTuning.HOME_Y)
                line.append("  %d:%.2f%s".format(n, q, if (n in lying) "L" else if (n in inTheAir) "A" else ""))
                if (n in inTheAir) org.junit.Assert.assertTrue("still $n (in the air) from $from: $q", q < PlateTuning.HOME_Q)
                if (n in lying) org.junit.Assert.assertTrue("still $n (lying there) from $from: $q", q >= PlateTuning.HOME_Q)
            }
            println(line)
        }
    }

    /** In blackness the plates lying free on their pad are the finder's first choice, and the floor at the picture's edge never is. */
    @Test
    fun thePlatesLyingFreeAreTheFirstChoice() {
        RealStill.lab() ?: return
        val stills = RealStill.of("20261203-162039")
        val lying = mapOf(2 to doubleArrayOf(682.0, 690.0, 822.0, 722.0), 4 to doubleArrayOf(690.0, 690.0, 845.0, 736.0), 7 to doubleArrayOf(696.0, 692.0, 842.0, 720.0), 8 to doubleArrayOf(696.0, 692.0, 840.0, 718.0), 11 to doubleArrayOf(702.0, 692.0, 834.0, 720.0), 12 to doubleArrayOf(730.0, 692.0, 874.0, 722.0))
        for ((i, still) in stills.withIndex()) {
            val g = still.grey()
            val (small, block) = searchPicture(g)
            val best = PlateFinder.find(small, g.width / block, g.height / block, block.toDouble()).firstOrNull() ?: continue
            val cx = 0.5 * (best.x0 + best.x1); val cy = 0.5 * (best.y0 + best.y1)
            org.junit.Assert.assertTrue("still ${i + 1}: the floor at the bottom edge is the first choice", cy < 0.93 * still.h)
            lying[i + 1]?.let { b -> org.junit.Assert.assertTrue("still ${i + 1}: first choice at ($cx, $cy), plates at ${b.toList()}", cx in b[0]..b[2] && cy in b[1] - 16..b[3] + 16) }
        }
    }

    /**
     * "Plates have ends, a strip has none", on the real pictures: the patch moved a quarter of its width sideways
     * still matches where the follower really stayed behind (the strip of the bed's frame, the floor's edge, the rug's
     * front edge) and no longer matches the plates, lying or hanging.
     */
    @Test
    fun aStripCanSlideThePlatesCannotOnTheRealStills() {
        RealStill.lab() ?: return
        val stills = RealStill.of("20261203-162039")
        fun slid(still: Int, b: DoubleArray): Pair<Double, Double> {
            val g = stills[still - 1].grey()
            val tr = PlateTrack(g, PlateCandidate(b[0], b[1], b[2], b[3], 0.5, 0.0, 0.0), 0.5)
            org.junit.Assert.assertTrue("something to follow in still $still at ${b.toList()}", tr.alive)
            tr.follow(g)
            return tr.q to tr.slides(g, PlateTuning.SLIDE)
        }
        // Hand-located boxes (pixels of the 1280 x 960 still).
        val plates = listOf(7 to doubleArrayOf(696.0, 692.0, 842.0, 720.0), 8 to doubleArrayOf(696.0, 692.0, 840.0, 718.0), 11 to doubleArrayOf(702.0, 692.0, 834.0, 720.0),
            12 to doubleArrayOf(730.0, 692.0, 874.0, 722.0), 9 to doubleArrayOf(752.0, 472.0, 878.0, 544.0), 10 to doubleArrayOf(762.0, 462.0, 888.0, 558.0))
        val strips = listOf(9 to doubleArrayOf(709.0, 645.0, 853.0, 669.0), 10 to doubleArrayOf(709.0, 645.0, 853.0, 669.0), 6 to doubleArrayOf(600.0, 638.0, 744.0, 662.0),
            1 to doubleArrayOf(798.0, 920.0, 958.0, 960.0), 12 to doubleArrayOf(707.0, 872.0, 851.0, 896.0))
        for ((n, b) in plates) {
            val (q, s) = slid(n, b)
            println("plates in still %d: in place %.2f, slid %.2f".format(n, q, s))
            org.junit.Assert.assertTrue("the plates of still $n cannot slide: $q, slid $s", s < PlateTuning.SLIDE_SHARE)
        }
        for ((n, b) in strips) {
            val (q, s) = slid(n, b)
            println("strip or edge in still %d at (%.0f, %.0f): in place %.2f, slid %.2f".format(n, b[0], b[1], q, s))
            org.junit.Assert.assertTrue("the strip or edge of still $n can slide: $q, slid $s", s >= PlateTuning.SLIDE_SHARE)
        }
    }
}
