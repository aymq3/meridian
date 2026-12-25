package com.meridian.watch.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Keeps the watch's copy of one list up to date. [send] must read the list itself, so that it always
 * sends the latest one. Replacing a list takes several requests, so a send is never cancelled halfway
 * by a newer change; the newer list follows once it is done.
 */
class WatchListSync(
    scope: CoroutineScope,
    private val isConnected: () -> Boolean,
    private val send: suspend () -> Result<Unit>,
) {
    private val mutex = Mutex()
    private val requests = Channel<(Throwable) -> Unit>(Channel.CONFLATED)

    private val _isSending = MutableStateFlow(false)
    val isSending: StateFlow<Boolean> = _isSending.asStateFlow()

    init {
        scope.launch {
            for (request in requests) {
                var onFailure = request
                while (true) {
                    delay(QUIET_MS)
                    onFailure = requests.tryReceive().getOrNull() ?: break
                }
                if (isConnected()) sendNow().onFailure(onFailure)
            }
        }
    }

    /** Sends the list once it has stopped changing. Does nothing if the watch is not connected then. */
    fun requestSend(onFailure: (Throwable) -> Unit) {
        requests.trySend(onFailure)
    }

    suspend fun sendNow(): Result<Unit> = withoutSending {
        _isSending.value = true
        try {
            send()
        } finally {
            _isSending.value = false
        }
    }

    /** Runs [block] while nothing is being sent, for reading the list back from the watch. */
    suspend fun <T> withoutSending(block: suspend () -> T): T = mutex.withLock { block() }

    companion object {
        /** Groups rapid edits into one transfer. */
        const val QUIET_MS = 800L
    }
}
