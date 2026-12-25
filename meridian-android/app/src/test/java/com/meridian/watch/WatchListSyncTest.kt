package com.meridian.watch

import com.meridian.watch.ble.WatchListSync
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WatchListSyncTest {
    private var list = 0
    private val started = mutableListOf<Int>()
    private val finished = mutableListOf<Int>()

    private suspend fun slowSend(): Result<Unit> {
        val sent = list
        started += sent
        delay(5_000)
        finished += sent
        return Result.success(Unit)
    }

    @Test
    fun rapidEditsAreSentOnce() = runTest {
        val sync = WatchListSync(backgroundScope, { true }, ::slowSend)
        repeat(5) {
            list++
            sync.requestSend {}
            delay(WatchListSync.QUIET_MS / 2)
        }
        delay(10_000)
        assertEquals(listOf(5), finished)
    }

    @Test
    fun editDuringSendIsSentAfterwardsWithoutInterruptingIt() = runTest {
        val sync = WatchListSync(backgroundScope, { true }, ::slowSend)
        list = 1
        sync.requestSend {}
        delay(2_000)
        list = 2
        sync.requestSend {}
        delay(1_000)
        assertEquals(listOf(1), started)
        delay(20_000)
        assertEquals(listOf(1, 2), finished)
    }

    @Test
    fun manualSendWaitsForAutomaticOne() = runTest {
        val sync = WatchListSync(backgroundScope, { true }, ::slowSend)
        list = 1
        sync.requestSend {}
        delay(1_000)
        list = 2
        val manual = launch { sync.sendNow() }
        advanceTimeBy(1_000)
        assertEquals(listOf(1), started)
        manual.join()
        advanceUntilIdle()
        assertEquals(listOf(1, 2), finished)
    }

    @Test
    fun nothingIsSentWhileDisconnected() = runTest {
        var connected = false
        val sync = WatchListSync(backgroundScope, { connected }, ::slowSend)
        sync.requestSend {}
        delay(10_000)
        assertEquals(emptyList<Int>(), started)
        connected = true
        sync.requestSend {}
        delay(10_000)
        assertEquals(1, finished.size)
    }

    @Test
    fun failureIsReportedAndLaterEditsStillSync() = runTest {
        val errors = mutableListOf<String?>()
        var attempts = 0
        val sync = WatchListSync(backgroundScope, { true }) {
            if (++attempts == 1) Result.failure(IOException("busy")) else Result.success(Unit)
        }
        sync.requestSend { errors += it.message }
        delay(2_000)
        sync.requestSend { errors += it.message }
        delay(2_000)
        assertEquals(listOf<String?>("busy"), errors)
        assertEquals(2, attempts)
    }
}
