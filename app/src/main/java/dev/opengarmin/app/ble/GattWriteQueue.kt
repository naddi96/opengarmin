package dev.opengarmin.app.ble

/**
 * Sends BLE writes one at a time, in order. Android accepts a single write at
 * a time and rejects the others, so a rejected packet is retried until
 * [MAX_REJECTIONS] in a row.
 */
internal class GattWriteQueue(
    private val isReady: () -> Boolean,
    /** Hands one packet to Android; true when it was accepted. */
    private val send: (ByteArray) -> Boolean,
    private val postDelayed: (delayMs: Long, action: () -> Unit) -> Unit,
    /** Android kept rejecting the same packet; the link is unusable. */
    private val onStuck: () -> Unit,
) {
    private val lock = Any()
    private val queue = ArrayDeque<ByteArray>()
    private var inFlight = false
    private var rejections = 0

    /** Changes with every send, callback and clear, so an older timer does nothing. */
    private var generation = 0

    /** Changes with every [clear]: packets of a closed connection must not return. */
    private var connection = 0

    fun write(bytes: ByteArray) {
        synchronized(lock) { queue.addLast(bytes) }
        drain()
    }

    /** Android reported the end of the current write. */
    fun onWritten() = release { true }

    fun clear() = synchronized(lock) {
        queue.clear()
        inFlight = false
        rejections = 0
        generation++
        connection++
        Unit
    }

    private fun release(isCurrent: () -> Boolean) {
        synchronized(lock) {
            if (!isCurrent()) return
            generation++
            inFlight = false
        }
        drain()
    }

    private fun drain() {
        if (!isReady()) return
        val next: ByteArray
        val sent: Int
        val sentOn: Int
        synchronized(lock) {
            if (inFlight) return
            next = queue.removeFirstOrNull() ?: return
            inFlight = true
            sent = ++generation
            sentOn = connection
        }
        val accepted = send(next)
        val stuck = synchronized(lock) {
            if (accepted) {
                rejections = 0
                false
            } else {
                if (sentOn != connection) return
                queue.addFirst(next)
                ++rejections >= MAX_REJECTIONS
            }
        }
        if (stuck) {
            clear()
            onStuck()
            return
        }
        // After a rejection, retry shortly. After a success, some stacks do not
        // deliver onCharacteristicWrite for no-response writes, so move on even
        // without a callback.
        postDelayed(if (accepted) PACE_MS else RETRY_MS) {
            release { sent == generation || (!inFlight && sentOn == connection) }
        }
    }

    internal companion object {
        const val PACE_MS = 40L
        const val RETRY_MS = 25L

        /** About ten seconds of consecutive rejections. */
        const val MAX_REJECTIONS = 400
    }
}
