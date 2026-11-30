// SPDX-License-Identifier: MPL-2.0
// Grippy: reading the Fitboard link pasted in Settings. Not part of upstream.

package app.grippy.fitboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FitboardTests {
    @Test
    fun thePhoneLinkGivesTheAddressAndTheKey() {
        assertEquals(Fitboard.Link("https://fitboard.me.workers.dev", "abc123"), Fitboard.parse(" https://fitboard.me.workers.dev/#w=abc123 "))
        assertEquals(Fitboard.Link("https://fitboard.me.workers.dev", "abc"), Fitboard.parse("https://fitboard.me.workers.dev/connect?w=abc"))
        assertEquals(Fitboard.Link("http://192.168.1.5:8797", "k1"), Fitboard.parse("http://192.168.1.5:8797/?k=k1"))
    }

    @Test
    fun anythingElseIsNotALink() {
        assertNull(Fitboard.parse("https://fitboard.me.workers.dev/"))
        assertNull(Fitboard.parse("abc123"))
        assertNull(Fitboard.parse("ftp://x/#w=1"))
    }
}
