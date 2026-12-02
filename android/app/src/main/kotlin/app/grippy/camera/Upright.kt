// SPDX-License-Identifier: MPL-2.0
// Grippy: which way is up in the camera's picture, by gravity. Pure maths, no Android. Not part of upstream.

package app.grippy.camera

import kotlin.math.max

/**
 * Which way is up in the camera buffer. [rotation]: clockwise degrees that turn the buffer upright (0, 90, 180 or
 * 270), the same meaning as CameraX's rotationDegrees, but from gravity (see [Upright.rotation]).
 */
class Upright(val rotation: Int) {
    /** The buffer's x axis is the upright picture's vertical. */
    val verticalIsX: Boolean get() = rotation % 180 != 0
    /** Along the buffer's vertical axis, larger coordinates are lower in the upright picture. */
    val downIsPlus: Boolean get() = rotation == 0 || rotation == 90

    /** Height (0 bottom … 1 top) of buffer coordinate [along] (cells along the vertical axis), of [size] cells. */
    fun height(along: Double, size: Int): Double = if (downIsPlus) 1.0 - along / size else along / size

    companion object {
        /**
         * The buffer's upright turn by gravity rather than by the screen: on a stand the screen may be locked in
         * portrait while the phone stands sideways. [cameraRotation]: CameraX's rotationDegrees for the screen's
         * rotation [displayDegrees]; gravity as the phone feels it (x across the screen, y along it). Lying flat
         * or with gravity unknown, the camera's own answer stands. The front camera's buffer turns the other way.
         */
        fun rotation(cameraRotation: Int, displayDegrees: Int, front: Boolean, gx: Float, gy: Float, gz: Float): Int {
            val ax = kotlin.math.abs(gx); val ay = kotlin.math.abs(gy); val az = kotlin.math.abs(gz)
            if (max(ax, ay) < 3f || az > 2f * max(ax, ay)) return norm(cameraRotation)
            // The screen rotation that would be upright: gravity (as measured, pointing up) along the device's +y
            // is the natural portrait; along +x the phone is turned a quarter anticlockwise (ROTATION_90).
            val gravityDegrees = if (ay >= ax) (if (gy >= 0) 0 else 180) else (if (gx >= 0) 90 else 270)
            return if (front) norm(cameraRotation - displayDegrees + gravityDegrees) else norm(cameraRotation + displayDegrees - gravityDegrees)
        }

        private fun norm(d: Int): Int = ((d % 360) + 360) % 360 / 90 * 90
    }
}
