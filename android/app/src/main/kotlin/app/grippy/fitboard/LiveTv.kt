// SPDX-License-Identifier: MPL-2.0
// Grippy, main phone: tells the camera phone what it needs to show a set live on the TV. Not part of upstream.

package app.grippy.fitboard

import app.grippy.camera.CamClient
import app.grippy.camera.CamCommand
import app.grippy.measure.RepSet

/**
 * The camera phone streams the set to the person's Fitboard itself (fitboard/FitboardLive.kt), but only this phone
 * knows the Fitboard link and the session: the link and key (Settings → TV dashboard), each set's exercise,
 * weight, arm and place, when a countdown starts, and what comes next. [RepRun] calls these next to its own
 * commands. A send while the camera is not connected is simply not made ([CamClient.send] says false).
 */
object LiveTv {
    /** The camera is being woken: the TV link (if there is one) and the first set. */
    fun wake(client: CamClient, sets: List<RepSet>, title: (RepSet) -> String) {
        val link = Fitboard.link(client.context)
        client.send(CamCommand.Tv(link?.url ?: "", link?.key ?: ""))
        info(client, sets, 0, title, 0)
    }

    /** Set [i] (0-based) is counted down: counting begins in [ms]. */
    fun countdown(client: CamClient, sets: List<RepSet>, i: Int, title: (RepSet) -> String, ms: Int) =
        info(client, sets, i, title, ms.coerceAtLeast(1))

    /** A set ended; set [i] (0-based) comes next, if there is one. */
    fun next(client: CamClient, sets: List<RepSet>, i: Int, title: (RepSet) -> String) = info(client, sets, i, title, 0)

    private fun info(client: CamClient, sets: List<RepSet>, i: Int, title: (RepSet) -> String, countdownMs: Int) {
        val set = sets.getOrNull(i)
        client.send(
            if (set == null) CamCommand.Info("", null, null, 0, sets.size)
            else CamCommand.Info(title(set), set.weightKg, set.hand, i + 1, sets.size, countdownMs),
        )
    }
}
