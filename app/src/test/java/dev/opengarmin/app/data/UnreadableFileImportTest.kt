package dev.opengarmin.app.data

import android.app.Application
import androidx.room.Room
import dev.opengarmin.protocol.Fit
import dev.opengarmin.protocol.FitEncoder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream

/** An unreadable file must never be remembered as imported: a legacy watch archives those. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class UnreadableFileImportTest {
    private lateinit var database: AppDatabase
    private lateinit var repository: ActivityRepository
    private val garbage = ByteArray(200) { 0x55 }

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ActivityRepository { database }
    }

    @After
    fun tearDown() = database.close()

    @Test
    fun `unreadable wellness file is retried, then skipped, but never marked imported`() = runBlocking {
        repeat(ActivityRepository.ACTIVITY_FAILURE_LIMIT) {
            assertTrue(repository.skippableWellnessFileIds().isEmpty())
            assertUnreadable { repository.importWatchWellness(garbage, "FIT_TYPE_49", "night") }
        }

        assertEquals(setOf("night"), repository.skippableWellnessFileIds())
        assertTrue(repository.importedWellnessFileIds().isEmpty())
        assertTrue(repository.quarantinedActivityItemUids().isEmpty())
    }

    @Test
    fun `a good read after a failure clears the failure count`() = runBlocking {
        repeat(2) { assertUnreadable { repository.importWatchWellness(garbage, "FIT_TYPE_32", "day") } }
        repository.importWatchWellness(TestFit.withoutSession(), "FIT_TYPE_32", "day")
        repeat(2) { assertUnreadable { repository.importWatchWellness(garbage, "FIT_TYPE_32", "day") } }

        assertTrue(repository.skippableWellnessFileIds().isEmpty())
    }

    @Test
    fun `valid file without health samples counts as imported`() = runBlocking {
        val days = repository.importWatchWellness(TestFit.withoutSession(), "FIT_TYPE_44", "metrics")

        assertTrue(days.isEmpty())
        assertEquals(setOf("metrics"), repository.importedWellnessFileIds())
    }

    @Test
    fun `items that are not health files leave no failure behind`() = runBlocking {
        repeat(3) { assertUnreadable { repository.importWatchWellness(garbage, "unknown", "report") } }

        assertTrue(repository.skippableWellnessFileIds().isEmpty())
    }

    @Test
    fun `activity without a session or start time is unreadable, not already imported`() = runBlocking {
        assertUnreadable { repository.importFit("a.fit", TestFit.withoutSession(), "run") }
        assertUnreadable { repository.importFit("a.fit", TestFit.activity(start = 0xFFFFFFFFL), "run") }

        assertTrue(repository.activityItemUids().isEmpty())
    }

    @Test
    fun `importing the same activity twice still reports it as known`() = runBlocking {
        assertNotNull(repository.importFit("a.fit", TestFit.activity(start = 1_000_000_000), "one"))
        assertNull(repository.importFit("a.fit", TestFit.activity(start = 1_000_000_000), "two"))

        assertTrue(repository.activityItemUids().containsAll(listOf("one", "two")))
    }

    private suspend fun assertUnreadable(block: suspend () -> Unit) {
        val error = runCatching { block() }.exceptionOrNull()
        assertTrue("expected UnreadableFitException, got $error", error is UnreadableFitException)
    }

    private object TestFit : FitEncoder(profileVersion = 21184) {
        fun withoutSession(): ByteArray = bytes { fileId() }

        fun activity(start: Long): ByteArray = bytes {
            fileId()
            definition(1, Fit.SESSION, listOf(FieldDef(2, 4, 0x86), FieldDef(5, 1, 0x00)))
            record(1) {
                repeat(4) { u8((start ushr (8 * it)).toInt()) }
                u8(1)
            }
        }

        private fun bytes(block: ByteArrayOutputStream.() -> Unit): ByteArray =
            file(ByteArrayOutputStream().apply(block).toByteArray())

        private fun ByteArrayOutputStream.fileId() {
            definition(0, Fit.FILE_ID, listOf(FieldDef(0, 1, 0x00)))
            record(0) { u8(4) }
        }
    }
}
