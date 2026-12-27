package dev.opengarmin.app.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PendingImportsTest {
    @Test
    fun `runs immediately when nothing is pending`() = runTest {
        var ran = false
        PendingImports(this).whenIdle { ran = true }
        assertTrue(ran)
    }

    @Test
    fun `waits for every import, including one added while waiting`() = runTest {
        val imports = PendingImports(this)
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        var ran = false
        imports.track(launch { first.await() })
        imports.whenIdle { ran = true }
        runCurrent()
        imports.track(launch { second.await() })

        first.complete(Unit)
        runCurrent()
        assertFalse(ran)

        second.complete(Unit)
        runCurrent()
        assertTrue(ran)
    }
}
