package dev.opengarmin.app.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GattWriteQueueTest {
    private val sent = ArrayList<Int>()
    private val timers = ArrayDeque<() -> Unit>()
    private var accept: (Int) -> Boolean = { true }
    private var duringSend: () -> Unit = {}
    private var stuck = 0
    private val queue = GattWriteQueue(
        isReady = { true },
        send = { bytes ->
            sent += bytes[0].toInt()
            duringSend()
            accept(sent.size)
        },
        postDelayed = { _, action -> timers.addLast(action) },
        onStuck = { stuck++ },
    )

    @Test
    fun `sends every accepted packet once, in order`() {
        write(1, 2, 3)
        assertEquals(listOf(1), sent)
        queue.onWritten()
        queue.onWritten()
        queue.onWritten()
        runTimers()

        assertEquals(listOf(1, 2, 3), sent)
    }

    @Test
    fun `moves on when the write callback never arrives`() {
        write(1, 2, 3)
        runTimers()

        assertEquals(listOf(1, 2, 3), sent)
    }

    @Test
    fun `retries a rejected packet before the next one`() {
        accept = { attempt -> attempt > 2 }
        write(1, 2)
        runTimers()

        assertEquals(listOf(1, 1, 1, 2), sent)
        assertEquals(0, stuck)
    }

    @Test
    fun `gives up when every write is rejected`() {
        accept = { false }
        write(1, 2)
        runTimers()

        assertEquals(GattWriteQueue.MAX_REJECTIONS, sent.size)
        assertTrue(sent.all { it == 1 })
        assertEquals(1, stuck)
    }

    @Test
    fun `a late callback does not lose a rejected packet`() {
        accept = { attempt -> attempt > 1 }
        duringSend = {
            duringSend = {}
            queue.onWritten()
        }
        write(1)
        runTimers()

        assertEquals(listOf(1, 1), sent)
    }

    @Test
    fun `nothing from a closed connection is sent again`() {
        accept = { false }
        write(1, 2)
        queue.clear()
        runTimers()

        assertEquals(listOf(1), sent)
    }

    private fun write(vararg ids: Int) = ids.forEach { queue.write(byteArrayOf(it.toByte())) }

    private fun runTimers() {
        while (true) (timers.removeFirstOrNull() ?: return)()
    }
}
