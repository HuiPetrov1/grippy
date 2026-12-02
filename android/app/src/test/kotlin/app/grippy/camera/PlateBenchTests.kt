// SPDX-License-Identifier: MPL-2.0
// Grippy: the Kotlin weight follower against the bench's reference (.lab/plate/plate.py) on the same frames. Not
// part of upstream.

package app.grippy.camera

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.DataInputStream
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The bench's clips (made-up sets of the real scene, and a lab clip of a plate on a strap) through [PlateTracker], frame
 * for frame against what plate.py made of them. Set GRIPPY_PLATELAB to `.lab/plate/fixtures` (made by export.py);
 * without it this does nothing. It also says what a frame costs on this computer's JVM.
 */
class PlateBenchTests {
    @Test
    fun thePortFollowsAndCountsLikeTheBench() {
        val dir = System.getenv("GRIPPY_PLATELAB")?.let { File(it) }?.takeIf { it.isDirectory } ?: return
        val problems = ArrayList<String>()
        val table = StringBuilder()
        for (file in dir.listFiles { f -> f.name.endsWith(".grey.gz") }!!.sortedBy { it.name }) {
            val name = file.name.removeSuffix(".grey.gz")
            val expect = File(dir, "$name.expect.txt").readLines().filter { it.isNotBlank() }.map { it.split(" ") }
            val input = DataInputStream(GZIPInputStream(file.inputStream(), 1 shl 16).buffered(1 shl 16))
            val magic = ByteArray(4); input.readFully(magic)
            check(String(magic) == "GREY")
            val w = input.readInt(); val h = input.readInt(); val n = input.readInt(); val begin = input.readDouble()
            val block = maxOf(1, w / PlateTuning.SMALL_W)
            val tracker = PlateTracker()
            var began = false
            val pixels = ByteArray(w * h)
            var nanos = 0L
            val diffs = ArrayList<Double>()
            var countOff = 0; var seenOff = 0
            var firstOff = -1
            var count = 0
            for (i in 0 until n) {
                val t = input.readDouble()
                input.readFully(pixels)
                val grey = ArrayGrey(w, h, pixels)
                val start = System.nanoTime()
                if (!began && t >= begin) { tracker.begin(); began = true }
                // The bench's small picture is OpenCV's, in whole grey levels (halves to even): the same here, so a close
                // call goes the same way (rounding halves up, a striped floor tipped which anchor was taken).
                val small = smallOf(grey, block).also { a -> for (k in a.indices) a[k] = Math.rint(a[k].toDouble()).toFloat() }
                val v = tracker.push(t, grey, small, w / block, h / block, block.toDouble())
                nanos += System.nanoTime() - start
                count = v.count
                val e = expect[i]
                if (e[1].toInt() != v.count) countOff++
                if ((e[2] == "1") != v.seen) seenOff++
                val ey = e[3].toDoubleOrNull()
                val ky = v.height?.let { (1 - it) * h }
                if (ey != null && !ey.isNaN() && ky != null) diffs += ky - ey
                if (firstOff < 0 && (e[1].toInt() != v.count || (ey != null && ky != null && !ey.isNaN() && abs(ky - ey) > 0.5) || (ey?.isNaN() == false) != (ky != null))) {
                    firstOff = i
                    table.append("  $name first differs at frame $i t=${"%.3f".format(t)}: bench ${e.joinToString(" ")}, port count ${v.count} seen ${v.seen} y $ky score ${tracker.chosen?.score} anchors ${tracker.steady.count} shake ${tracker.steady.dy}\n")
                }
            }
            input.close()
            val want = expect.last()[1].toInt()
            val rms = if (diffs.isEmpty()) Double.NaN else sqrt(diffs.sumOf { it * it } / diffs.size)
            val worst = diffs.maxOfOrNull { abs(it) } ?: Double.NaN
            table.append(String.format(java.util.Locale.US, "%-10s %4dx%-4d %4d frames  count %3d (bench %3d)  frames with another count %3d, seen differently %3d  height vs bench rms %.3f px, worst %.2f px  %.2f ms/frame%n",
                name, w, h, n, count, want, countOff, seenOff, rms, worst, nanos / 1e6 / n))
            if (count != want) problems += "$name: counted $count, the bench $want"
            // Counted on the same frame, give or take a frame or two around each rep.
            if (countOff > 3 * maxOf(1, want)) problems += "$name: $countOff frames with a different count"
            if (!(rms < 0.1)) problems += "$name: heights differ from the bench by $rms px"
        }
        println("Port against the bench:\n$table")
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }
}
