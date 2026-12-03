// SPDX-License-Identifier: MPL-2.0
// Grippy: what the two phones say to each other when one is the camera. Not part of upstream.

package app.grippy.camera

import app.grippy.measure.Hand
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID

/** The Bluetooth service the camera phone offers, and the two things in it. */
object CamLink {
    val SERVICE: UUID = UUID.fromString("7e5f0001-6c1d-4b8e-9a37-677269707079")
    /** The main phone writes commands here. */
    val COMMAND: UUID = UUID.fromString("7e5f0002-6c1d-4b8e-9a37-677269707079")
    /** The camera phone notifies events here. */
    val EVENT: UUID = UUID.fromString("7e5f0003-6c1d-4b8e-9a37-677269707079")
    val CLIENT_CONFIG: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
    /**
     * 2: adds [CamCommand.Tv] and [CamCommand.Info]; every message of 1 is unchanged.
     * 3: no message changed. It only marks the camera phone's app as the one that follows the plates alone and
     * sends its sets for tuning, so the main phone can say when the camera phone still runs an older Grippy (on
     * 2 Dec 2026 a whole session went to an old camera app, counting nothing, with no hint why).
     * 4: adds [CamCommand.Pick].
     * 5: adds [CamCommand.Lock] and [CamEvent.Weight].
     */
    const val PROTOCOL = 5
    /** Bytes of one hand in a [CamEvent.Frame]: 21 points, x and y, one byte each. */
    const val HAND_BYTES = 42
}

enum class CamState { Idle, Starting, Framing, Counting, Failed }

/** What the camera is following: a hand it recognises, plain movement, the weight going up and down, or nothing yet. */
enum class Tracking { None, Hand, Motion, Weight }

/** Main phone → camera phone. */
sealed interface CamCommand {
    /** "Are you there, and what are you doing?" Answered with a [CamEvent.Status]. */
    data object Hello : CamCommand
    /** Wake the screen and open the camera, ready to count. */
    data class Wake(val frontCamera: Boolean, val exercise: String) : CamCommand
    /** Start counting a set for this hand; the clock starts now. */
    data class Begin(val hand: Hand) : CamCommand
    /** The set is over: answered with a [CamEvent.Summary]. The camera stays open. */
    data object End : CamCommand
    /** Close the camera and let the screen sleep. */
    data object Sleep : CamCommand
    /**
     * The person's Fitboard (their TV dashboard): where the camera phone shows the set live. Only the main phone
     * has the link (Settings → TV dashboard); it crosses only this Bluetooth link. An empty [url]: no TV.
     */
    data class Tv(val url: String, val key: String) : CamCommand
    /**
     * What the set is, for the TV: sent before each countdown ([countdownMs] > 0: counting begins in that many ms)
     * and, with [countdownMs] 0, for what comes next while resting. An empty [exercise]: nothing comes next.
     */
    data class Info(
        val exercise: String, val kg: Double?, val hand: Hand?,
        /** 1-based place of the set in the session, and how many there are (0: not known). */
        val index: Int, val of: Int,
        val countdownMs: Int = 0,
    ) : CamCommand
    /**
     * "The weight is here": the person tapped it in the camera's small picture ([CamEvent.View]). ([u], [v]): 0…1 from
     * the left and the top of the upright picture as the camera has it (not mirrored). From then on only that is
     * followed and counted, until the camera is moved. Protocol 4.
     */
    data class Pick(val u: Float, val v: Float) : CamCommand
    /**
     * "What you have marked is my weight: stay on it" ([on]), or the lock taken off again. Locked, the camera follows
     * and counts only that, finds it again only where it has been, and takes nothing else in the room for it, until
     * the camera is moved. Answered with a [CamEvent.Weight]. Protocol 5.
     */
    data class Lock(val on: Boolean) : CamCommand
}

/** Camera phone → main phone. */
sealed interface CamEvent {
    data class Status(
        val state: CamState, val tracking: Tracking, val fps: Int, val battery: Int,
        val protocol: Int = CamLink.PROTOCOL, val note: String = "",
    ) : CamEvent

    /**
     * A few times a second while the camera is open: where the hand is (for the little preview) and
     * the movement signal (−100…100 around the middle of the motion) the reps are counted from.
     */
    class Frame(
        val tMs: Int, val count: Int, val signal: Int, val tracking: Tracking,
        /** Image width ÷ height × 100, so the preview keeps its shape. */
        val aspect: Int,
        /** [CamLink.HAND_BYTES] bytes when a hand is followed, else empty. */
        val points: ByteArray,
    ) : CamEvent

    data class Rep(val count: Int, val mark: RepMark) : CamEvent

    /**
     * About once a second while the camera is open: what it sees, very small, so the framing can be checked
     * from the main phone (the camera phone's own screen faces away when its back camera is used), and where
     * the movement it follows is.
     */
    class View(
        /** Quarter turns clockwise that make [luma] upright (0…3). */
        val quarters: Int,
        /** Shown mirrored (the front camera). */
        val mirror: Boolean,
        /** [WeightTuning.FLOW_DIM] brightness bytes, row-major, as the camera buffer has them. */
        val luma: ByteArray,
        /** [WeightTuning.TILES] bytes, 0…255: how much each tile belongs to the followed movement; empty if none. */
        val tiles: ByteArray,
    ) : CamEvent

    data class Summary(val durationMs: Int, val tracking: Tracking, val reps: List<RepMark>) : CamEvent

    /**
     * A few times a second while the camera is open, and at once when it changes: whether the weight is seen, whether
     * the person has locked it ([CamCommand.Lock], [CamCommand.Pick]), and where it is. Protocol 5.
     */
    class Weight(
        val seen: Boolean, val locked: Boolean,
        /** Its box: left, top, right, bottom, 0…1 of the upright picture as the camera has it (not mirrored); null when not seen. */
        val box: FloatArray?,
    ) : CamEvent
}

/** Bytes on the wire: the first byte says what it is. Little-endian. */
object CamCodec {
    private const val HELLO = 0x01
    private const val WAKE = 0x02
    private const val BEGIN = 0x03
    private const val END = 0x04
    private const val SLEEP = 0x05
    private const val TV = 0x06
    private const val INFO = 0x07
    private const val PICK = 0x08
    private const val LOCK = 0x09
    private const val MAX_LINK = 240
    private const val STATUS = 0x81
    private const val FRAME = 0x82
    private const val REP = 0x83
    private const val SUMMARY = 0x84
    private const val VIEW = 0x85
    private const val WEIGHT = 0x86
    private const val MAX_TEXT = 80

    fun encode(command: CamCommand): ByteArray = when (command) {
        CamCommand.Hello -> byteArrayOf(HELLO.toByte(), CamLink.PROTOCOL.toByte())
        is CamCommand.Wake -> {
            val name = text(command.exercise)
            buffer(3 + name.size).put(WAKE.toByte()).put(if (command.frontCamera) 1 else 0).put(name.size.toByte()).put(name).array()
        }
        is CamCommand.Begin -> byteArrayOf(BEGIN.toByte(), command.hand.ordinal.toByte())
        CamCommand.End -> byteArrayOf(END.toByte())
        CamCommand.Sleep -> byteArrayOf(SLEEP.toByte())
        is CamCommand.Tv -> {
            val url = text(command.url, MAX_LINK)
            val key = text(command.key, MAX_LINK)
            buffer(3 + url.size + key.size).put(TV.toByte()).put(url.size.toByte()).put(url).put(key.size.toByte()).put(key).array()
        }
        is CamCommand.Info -> {
            val name = text(command.exercise)
            buffer(15 + name.size).put(INFO.toByte()).put(name.size.toByte()).put(name)
                .putInt(command.kg?.let { (it * 1000).toInt().coerceAtLeast(0) } ?: -1)
                .put((command.hand?.ordinal ?: 255).toByte())
                .putShort(command.index.coerceIn(0, 65_535).toShort()).putShort(command.of.coerceIn(0, 65_535).toShort())
                .putInt(command.countdownMs.coerceAtLeast(0)).array()
        }
        is CamCommand.Pick -> buffer(5).put(PICK.toByte())
            .putShort((command.u.coerceIn(0f, 1f) * 65_535).toInt().toShort()).putShort((command.v.coerceIn(0f, 1f) * 65_535).toInt().toShort()).array()
        is CamCommand.Lock -> byteArrayOf(LOCK.toByte(), if (command.on) 1 else 0)
    }

    fun decodeCommand(bytes: ByteArray): CamCommand? = runCatching {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        when (b.get().toInt() and 0xFF) {
            HELLO -> CamCommand.Hello
            WAKE -> {
                val front = b.get().toInt() != 0
                val name = ByteArray(b.get().toInt() and 0xFF).also { b.get(it) }
                CamCommand.Wake(front, String(name, Charsets.UTF_8))
            }
            BEGIN -> CamCommand.Begin(Hand.entries[(b.get().toInt() and 0xFF).coerceAtMost(Hand.entries.lastIndex)])
            END -> CamCommand.End
            SLEEP -> CamCommand.Sleep
            TV -> {
                val url = ByteArray(b.get().toInt() and 0xFF).also { b.get(it) }
                val key = ByteArray(b.get().toInt() and 0xFF).also { b.get(it) }
                CamCommand.Tv(String(url, Charsets.UTF_8), String(key, Charsets.UTF_8))
            }
            INFO -> {
                val name = ByteArray(b.get().toInt() and 0xFF).also { b.get(it) }
                val grams = b.getInt()
                val hand = (b.get().toInt() and 0xFF).let { if (it < Hand.entries.size) Hand.entries[it] else null }
                val index = b.getShort().toInt() and 0xFFFF
                val of = b.getShort().toInt() and 0xFFFF
                CamCommand.Info(String(name, Charsets.UTF_8), if (grams < 0) null else grams / 1000.0, hand, index, of, b.getInt())
            }
            PICK -> CamCommand.Pick((b.getShort().toInt() and 0xFFFF) / 65_535f, (b.getShort().toInt() and 0xFFFF) / 65_535f)
            LOCK -> CamCommand.Lock(b.get().toInt() != 0)
            else -> null
        }
    }.getOrNull()

    fun encode(event: CamEvent): ByteArray = when (event) {
        is CamEvent.Status -> {
            val note = text(event.note)
            buffer(7 + note.size).put(STATUS.toByte()).put(event.state.ordinal.toByte()).put(event.tracking.ordinal.toByte())
                .put(event.fps.coerceIn(0, 255).toByte()).put(event.battery.coerceIn(0, 100).toByte())
                .put(event.protocol.toByte()).put(note.size.toByte()).put(note).array()
        }
        is CamEvent.Frame -> buffer(10 + event.points.size).put(FRAME.toByte()).putInt(event.tMs).putShort(event.count.toShort())
            .put(event.signal.coerceIn(-100, 100).toByte()).put(event.tracking.ordinal.toByte())
            .put(event.aspect.coerceIn(1, 255).toByte()).put(event.points).array()
        is CamEvent.Rep -> buffer(3 + MARK_BYTES).put(REP.toByte()).putShort(event.count.toShort()).putMark(event.mark).array()
        is CamEvent.View -> buffer(5 + event.luma.size + event.tiles.size).put(VIEW.toByte())
            .put((event.quarters and 3).toByte()).put(if (event.mirror) 1 else 0)
            .putShort(event.luma.size.toShort()).put(event.luma).put(event.tiles).array()
        is CamEvent.Summary -> {
            val b = buffer(8 + event.reps.size * MARK_BYTES).put(SUMMARY.toByte()).putInt(event.durationMs)
                .put(event.tracking.ordinal.toByte()).putShort(event.reps.size.toShort())
            event.reps.forEach { b.putMark(it) }
            b.array()
        }
        is CamEvent.Weight -> {
            val box = event.box?.takeIf { it.size >= 4 }
            val b = buffer(if (box != null) 10 else 2).put(WEIGHT.toByte())
                .put(((if (event.seen) 1 else 0) or (if (event.locked) 2 else 0) or (if (box != null) 4 else 0)).toByte())
            if (box != null) for (i in 0 until 4) b.putShort((box[i].coerceIn(0f, 1f) * 65_535).toInt().toShort())
            b.array()
        }
    }

    fun decodeEvent(bytes: ByteArray): CamEvent? = runCatching {
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        when (b.get().toInt() and 0xFF) {
            STATUS -> {
                val state = CamState.entries[b.get().toInt().coerceIn(0, CamState.entries.lastIndex)]
                val tracking = tracking(b.get())
                val fps = b.get().toInt() and 0xFF
                val battery = b.get().toInt() and 0xFF
                val protocol = b.get().toInt() and 0xFF
                val note = ByteArray(b.get().toInt() and 0xFF).also { b.get(it) }
                CamEvent.Status(state, tracking, fps, battery, protocol, String(note, Charsets.UTF_8))
            }
            FRAME -> {
                val t = b.getInt()
                val count = b.getShort().toInt() and 0xFFFF
                val signal = b.get().toInt()
                val tracking = tracking(b.get())
                val aspect = b.get().toInt() and 0xFF
                CamEvent.Frame(t, count, signal, tracking, aspect, ByteArray(b.remaining()).also { b.get(it) })
            }
            REP -> CamEvent.Rep(b.getShort().toInt() and 0xFFFF, b.readMark())
            VIEW -> {
                val quarters = b.get().toInt() and 3
                val mirror = b.get().toInt() != 0
                val luma = ByteArray(b.getShort().toInt() and 0xFFFF).also { b.get(it) }
                CamEvent.View(quarters, mirror, luma, ByteArray(b.remaining()).also { b.get(it) })
            }
            SUMMARY -> {
                val duration = b.getInt()
                val tracking = tracking(b.get())
                val n = b.getShort().toInt() and 0xFFFF
                CamEvent.Summary(duration, tracking, List(n) { b.readMark() })
            }
            WEIGHT -> {
                val flags = b.get().toInt()
                val box = if (flags and 4 != 0) FloatArray(4) { (b.getShort().toInt() and 0xFFFF) / 65_535f } else null
                CamEvent.Weight(flags and 1 != 0, flags and 2 != 0, box)
            }
            else -> null
        }
    }.getOrNull()

    /** A hand's 21 points (x0, y0, x1, y1 … each 0…1 of the image) squeezed into one byte each. */
    fun packHand(points: FloatArray): ByteArray =
        ByteArray(CamLink.HAND_BYTES) { i -> (points.getOrElse(i) { 0f }.coerceIn(0f, 1f) * 255f + .5f).toInt().toByte() }

    fun unpackHand(bytes: ByteArray): FloatArray? =
        if (bytes.size < CamLink.HAND_BYTES) null else FloatArray(CamLink.HAND_BYTES) { i -> (bytes[i].toInt() and 0xFF) / 255f }

    private const val MARK_BYTES = 7

    private fun ByteBuffer.putMark(m: RepMark): ByteBuffer =
        putInt(m.tMs).putShort(m.durationMs.coerceIn(0, 65_535).toShort()).put(m.amplitude.coerceIn(0, 255).toByte())

    private fun ByteBuffer.readMark(): RepMark =
        RepMark(getInt(), getShort().toInt() and 0xFFFF, get().toInt() and 0xFF)

    private fun tracking(b: Byte): Tracking = Tracking.entries[b.toInt().coerceIn(0, Tracking.entries.lastIndex)]

    private fun buffer(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    /** UTF-8, cut at a character boundary so it never exceeds [max] bytes. */
    private fun text(s: String, max: Int = MAX_TEXT): ByteArray {
        var cut = s
        while (cut.toByteArray(Charsets.UTF_8).size > max) cut = cut.dropLast(1)
        return cut.toByteArray(Charsets.UTF_8)
    }
}

/**
 * A message can be longer than one Bluetooth packet, so every packet starts with one byte:
 * 1 = more of this message follows, 0 = this packet ends it.
 */
object CamPackets {
    fun split(message: ByteArray, packetSize: Int): List<ByteArray> {
        val room = (packetSize - 1).coerceAtLeast(1)
        if (message.isEmpty()) return listOf(byteArrayOf(0))
        return (message.indices step room).map { from ->
            val to = minOf(from + room, message.size)
            ByteArray(to - from + 1).also {
                it[0] = if (to < message.size) 1 else 0
                message.copyInto(it, 1, from, to)
            }
        }
    }

    /** Puts packets back together; one per sender. */
    class Assembler {
        private var pending = ByteArray(0)

        /** The whole message once its last packet arrives, else null. */
        fun accept(packet: ByteArray): ByteArray? {
            if (packet.isEmpty()) return null
            pending += packet.copyOfRange(1, packet.size)
            if (packet[0].toInt() != 0) {
                if (pending.size > 64_000) pending = ByteArray(0) // a runaway sender: drop it
                return null
            }
            return pending.also { pending = ByteArray(0) }
        }

        fun reset() { pending = ByteArray(0) }
    }
}
