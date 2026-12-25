package dev.opengarmin.app.sync

import android.app.Application
import android.os.Handler
import android.os.Looper
import dev.opengarmin.protocol.GarminSession
import dev.opengarmin.protocol.Gdi
import dev.opengarmin.protocol.GdiFrame
import dev.opengarmin.protocol.Gfdi
import dev.opengarmin.protocol.Mlr
import dev.opengarmin.protocol.ProtoWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.zip.DeflaterOutputStream

/** Plays the watch's side of a GDI sync and checks when the sync is reported as finished. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SyncCoordinatorTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val session = GarminSession(sink = {})
    private val events = ArrayList<String>()
    private lateinit var coordinator: SyncCoordinator
    private var nextHandle = 10

    @Before
    fun setUp() {
        coordinator = SyncCoordinator(
            session = session,
            filesDir = folder.root,
            handler = Handler(Looper.getMainLooper()),
            log = {},
            isItemKnown = { false },
            onFinished = { _, _, uid -> events += "activity:${uid.takeLast(1)}" },
            onWellnessFile = { _, type, _ -> events += type },
            onUpToDate = { events += "done" },
        )
    }

    @Test
    fun `finishes after the only activity`() {
        sendList(item(1, "FIT_TYPE_4"))
        transferFile()

        assertEquals(listOf("activity:1", "done"), events)
        assertTrue(coordinator.isDone())
        idle(60_000)
        assertEquals(1, events.count { it == "done" })
    }

    @Test
    fun `finishes only after the last queued activity`() {
        sendList(item(1, "FIT_TYPE_4"), item(2, "FIT_TYPE_4"))
        transferFile()
        assertEquals(listOf("activity:1"), events)
        assertFalse(coordinator.isDone())

        transferFile()
        assertEquals(listOf("activity:1", "activity:2", "done"), events)
    }

    @Test
    fun `pulls remaining wellness files before finishing`() {
        sendList(item(1, "FIT_TYPE_4"), item(2, "FIT_TYPE_49"))
        transferFile()
        assertEquals(listOf("activity:1"), events)
        assertFalse(coordinator.isDone())

        transferFile()
        assertEquals(listOf("activity:1", "FIT_TYPE_49", "done"), events)
        assertTrue(coordinator.isDone())
    }

    @Test
    fun `keeps the directory read that follows a fast wellness pull`() {
        // The watch announces a new wellness file and accepts the cut.
        sendSmart(Gdi.wrapSmart(Gdi.SMART_GARMIN_CONNECT, ProtoWriter().bytes(5, byteArrayOf(8, 1)).toByteArray()))
        idle(500)
        val accepted = ProtoWriter().enumAlways(1, 0).toByteArray()
        val cutResponse = Gdi.wrapSmart(Gdi.SMART_GARMIN_CONNECT, ProtoWriter().bytes(4, accepted).toByteArray())
        session.onProtobuf!!.invoke(
            Gfdi.Frame(Gfdi.MessageType.PROTOBUF_RESPONSE.id, 0, GdiFrame.chunks(FIRST_GDI_ID, cutResponse).single()),
        )
        idle(0)
        val added = ProtoWriter().bytes(1, Gdi.encodeItemReference(item(2, "FIT_TYPE_32"))).toByteArray()
        sendFileAccess(12, added)
        transferFile(settleMs = 1_100)
        assertEquals(listOf("FIT_TYPE_32"), events)

        // The directory arrives before the post-cut timer fires.
        sendList(item(1, "FIT_TYPE_4"), settleMs = 1_500)
        repeat(3) { sendList(settleMs = 0) } // empty sleep/HRV probes
        idle(5_000)
        assertFalse(coordinator.isDone())

        transferFile()
        assertEquals(listOf("FIT_TYPE_32", "activity:1", "done"), events)
    }

    private val payload = ByteArray(64) { it.toByte() }

    private fun item(id: Long, type: String) = Gdi.ItemReference(
        uid = Gdi.Uuid(0, id),
        dataType = Gdi.DataTypeInfo(0, type, 0, null, null, 0, null),
        dataSize = payload.size.toLong(),
        requestedFlags = 0,
        transactionId = id.toInt(),
        urgency = 0,
    )

    private fun sendList(vararg items: Gdi.ItemReference, settleMs: Long = 5_000) {
        val list = ProtoWriter()
        items.forEach { list.bytes(4, Gdi.encodeItemReference(it)) }
        sendFileAccess(10, list.toByteArray())
        idle(settleMs)
    }

    /** Accepts the pending pull, streams the file and closes the pipe. */
    private fun transferFile(settleMs: Long = 5_000) {
        val transfer = nextHandle++
        val service = 5
        sendFileAccess(2, ProtoWriter().uint32(3, transfer).toByteArray())
        session.onServiceRegistered!!.invoke(SyncCoordinator.PIPE_SERVICE, service, true)
        val compressed = ByteArrayOutputStream()
            .also { out -> DeflaterOutputStream(out).use { it.write(payload) } }
            .toByteArray()
        // The first fragment answers the configure command.
        val configured = Mlr.fragment(service, 0, 0, byteArrayOf(0, 0, 0), 247)
        val data = Mlr.fragment(service, 1, 0, compressed, 247)
        (configured + data).forEach { (_, frame) -> session.onMlrFrame!!.invoke(frame) }
        session.onServiceClosed!!.invoke(SyncCoordinator.PIPE_SERVICE)
        idle(settleMs)
    }

    private fun sendFileAccess(field: Int, body: ByteArray) {
        sendSmart(Gdi.wrapSmart(Gdi.SMART_FILE_ACCESS, ProtoWriter().bytes(field, body).toByteArray()))
    }

    private fun sendSmart(smart: ByteArray) {
        session.onProtobuf!!.invoke(
            Gfdi.Frame(Gfdi.MessageType.PROTOBUF_NOTIFICATION.id, 0, byteArrayOf(0, 0) + smart),
        )
        idle(0)
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private companion object {
        /** Id of the first request a new GdiClient sends. */
        const val FIRST_GDI_ID = 0x0800
    }
}
