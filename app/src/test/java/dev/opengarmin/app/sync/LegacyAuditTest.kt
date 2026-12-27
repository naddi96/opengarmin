package dev.opengarmin.app.sync

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.opengarmin.protocol.Crc16
import dev.opengarmin.protocol.GarminSession
import dev.opengarmin.protocol.Gfdi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration

/** Plays a Forerunner 245: an audit must not download files or change their flags. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class LegacyAuditTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val logs = ArrayList<String>()
    private val events = ArrayList<String>()
    private var importSucceeds = true

    @Before
    fun clear() {
        logs.clear()
        events.clear()
    }

    @Test
    fun `audit of a directory only lists it`() {
        val sync = start(audit = true)
        sync.sendDirectory(entry(1), entry(2))

        assertEquals(listOf("finished"), events)
        assertEquals(2, logs.count { "entry index=" in it })
        assertReadOnly()
    }

    @Test
    fun `audit does not queue files announced by the watch`() {
        val sync = start(audit = true)
        sync.onFrame(Gfdi.Frame(LegacySync.MT_FILE_AVAILABLE, 0, entry(1)))
        idle(1_000)
        sync.onFrame(Gfdi.Frame(LegacySync.MT_FILE_AVAILABLE, 0, entry(2)))
        idle(60_000)

        assertEquals(listOf("finished"), events)
        assertEquals(2, logs.count { "entry index=" in it })
        assertReadOnly()
    }

    @Test
    fun `normal sync archives an imported file`() {
        start(audit = false).sendDirectoryAndFile()

        assertEquals(listOf("activity", "finished"), events)
        assertTrue(logs.any { "SetFileFlags archive index=1" in it })
    }

    @Test
    fun `normal sync leaves a file on the watch when its import fails`() {
        importSucceeds = false
        start(audit = false).sendDirectoryAndFile()

        assertEquals(listOf("activity", "finished"), events)
        assertTrue(logs.none { "SetFileFlags" in it })
    }

    private fun assertReadOnly() =
        assertTrue(logs.none { "DownloadRequest file=" in it || "SetFileFlags" in it })

    private fun start(audit: Boolean): LegacySync {
        val sync = LegacySync(
            session = GarminSession(sink = {}),
            filesDir = folder.root,
            handler = Handler(Looper.getMainLooper()),
            log = { logs += it },
            requestSyncSession = {},
            isActivityKnown = { false },
            isWellnessKnown = { false },
            onActivityFile = { _, _, _, onResult ->
                events += "activity"
                onResult(importSucceeds)
            },
            onWellnessFile = { _, _, _, onResult ->
                events += "wellness"
                onResult(importSucceeds)
            },
            onProgress = {},
            onFinished = { events += "finished" },
            onError = { events += "error: $it" },
            fullScan = audit,
        )
        sync.start()
        sync.onFrame(Gfdi.Frame(LegacySync.MT_SYNCHRONIZATION, 0, byteArrayOf(0, 0)))
        sync.respond(LegacySync.MT_DIRECTORY_FILTER)
        sync.respond(LegacySync.MT_SUPPORTED_FILE_TYPES)
        return sync
    }

    private fun LegacySync.sendDirectoryAndFile() {
        sendDirectory(entry(1))
        send(ByteArray(FILE_SIZE) { it.toByte() })
    }

    private fun LegacySync.sendDirectory(vararg entries: ByteArray) =
        send(ByteArray(16) + entries.reduce(ByteArray::plus))

    /** Accepts the pending download request and sends [bytes] in one chunk. */
    private fun LegacySync.send(bytes: ByteArray) {
        respond(LegacySync.MT_DOWNLOAD_REQUEST, byteArrayOf(0) + le(4).putInt(bytes.size).array())
        val chunk = byteArrayOf(0) + le(6).putShort(Crc16.compute(bytes).toShort()).putInt(0).array() + bytes
        onFrame(Gfdi.Frame(LegacySync.MT_FILE_TRANSFER_DATA, 0, chunk))
        idle(1_000)
    }

    private fun LegacySync.respond(type: Int, data: ByteArray = ByteArray(0)) {
        onFrame(Gfdi.Frame(Gfdi.MessageType.RESPONSE.id, 0, le(3).putShort(type.toShort()).array() + data))
        idle(0)
    }

    private fun entry(index: Int): ByteArray = le(16)
        .putShort(index.toShort()).put(128.toByte()).put(4)
        .putShort(index.toShort()).put(0).put(0x80.toByte())
        .putInt(FILE_SIZE).putInt(100_000_000)
        .array()

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private companion object {
        const val FILE_SIZE = 64
    }
}
