// SPDX-License-Identifier: MPL-2.0
// Grippy: the person's own pictures (the full-size stills each set sends home) through the finder, on this computer.
// The pictures are private and not in the repository: without GRIPPY_LAB (the folder `.lab`) this does nothing.
// Not part of upstream.

package app.grippy.camera

import java.io.File
import javax.imageio.ImageIO

/** One still of a real set as the phone's camera gave it: red, green and blue of every pixel. */
internal class RealStill(val name: String, val w: Int, val h: Int, private val rgb: IntArray) {
    /** The picture the tracker works on: [Blackness] of each pixel ([black] true), or the brightness it used before. */
    fun grey(black: Boolean = true): ArrayGrey {
        val out = ByteArray(w * h)
        for (i in 0 until w * h) {
            val p = rgb[i]; val r = (p shr 16) and 0xFF; val g = (p shr 8) and 0xFF; val b = p and 0xFF
            out[i] = (if (black) Blackness.of(r, g, b) else (r * 77 + g * 150 + b * 29) shr 8).toByte()
        }
        return ArrayGrey(w, h, out)
    }

    companion object {
        /** The private lab folder, or null when this computer has none. */
        fun lab(): File? = System.getenv("GRIPPY_LAB")?.let { File(it) }?.takeIf { it.isDirectory }

        fun load(file: File): RealStill {
            val image = ImageIO.read(file)
            val w = image.width; val h = image.height
            return RealStill(file.parentFile.name + "/" + file.name, w, h, image.getRGB(0, 0, w, h, null, 0, w))
        }

        /** Every still of the set [set] (a folder of `.lab/real-sets`), in order. */
        fun of(set: String): List<RealStill> =
            (lab()?.let { File(it, "real-sets/$set") }?.listFiles { f -> f.name.startsWith("still-") && f.name.endsWith(".jpg") } ?: emptyArray())
                .sortedBy { it.name }.map { load(it) }
    }
}

/** The phone's search picture of [g]: 160 cells across ([block] pixels each), as `CameraActivity.shrink` makes it. */
internal fun searchPicture(g: ArrayGrey): Pair<FloatArray, Int> {
    val block = g.width / 160
    return smallOf(g, block) to block
}
