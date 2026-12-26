package com.meridian.watch.ble

import android.util.Log
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipInputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class TransferStage { VALIDATING, STARTING, SENDING, FINISHING, DONE }

data class TransferProgress(
    val stage: TransferStage,
    val currentFile: String?,
    val bytesSent: Long,
    val totalBytes: Long,
    val percent: Int,
)

class SifliPushException(message: String) : IOException(message)

/** CRC-32/MPEG-2: polynomial 04C11DB7, initial value FFFFFFFF, not reflected, no final XOR. */
object Crc32Mpeg2 {
    private val TABLE = IntArray(256) { index ->
        var crc = index shl 24
        repeat(8) { crc = if (crc < 0) (crc shl 1) xor 0x04C11DB7 else crc shl 1 }
        crc
    }

    fun compute(data: ByteArray, length: Int = data.size): Long {
        var crc = -1
        for (i in 0 until length) crc = (crc shl 8) xor TABLE[(crc ushr 24) xor data.u8(i)]
        return crc.toLong() and 0xFFFFFFFFL
    }
}

class PushFile(
    /** Path inside the ZIP with a leading slash, which is also its path on the watch. */
    val name: String,
    val data: ByteArray,
)

data class ValidationResult(val errors: List<String>, val files: List<PushFile>) {
    val isValid: Boolean get() = errors.isEmpty()
    val totalBytes: Long get() = files.sumOf { it.data.size.toLong() }
}

/** Checks a watchface archive completely before anything is sent to the watch. */
object PreflightValidator {
    private const val PREFIX = "dyn/dynamic_app/"
    private const val MAIN_SUFFIX = "_main.js"
    private const val MAX_TOTAL_BYTES = 32 * 1024 * 1024
    private const val MAX_FILES = 1000
    private const val END_RECORD_SIZE = 22
    private const val MAX_COMMENT_SIZE = 0xFFFF

    fun validateZip(bytes: ByteArray): ValidationResult {
        if (!hasEndRecord(bytes)) return failure("Not a complete ZIP archive")
        val files = try {
            readFiles(bytes)
        } catch (e: IOException) {
            return failure("Unreadable ZIP archive: ${e.message}")
        } catch (e: IllegalArgumentException) {
            // ZipInputStream reports undecodable entry names this way.
            return failure("Unreadable ZIP archive: ${e.message}")
        }
        if (files.isEmpty()) return failure("Archive contains no files")

        val errors = mutableListOf<String>()
        files.groupBy { it.name }.filterValues { it.size > 1 }.keys.forEach { errors += "Duplicate file: $it" }
        files.forEach { errors += checkFile(it) }
        if (files.none { isEntryPoint(it.name) }) {
            errors += "Missing <NAME>/<NAME>$MAIN_SUFFIX entry point"
        }
        return ValidationResult(errors, files)
    }

    private fun checkFile(file: PushFile): List<String> = buildList {
        val path = file.name.removePrefix("/")
        val segments = path.split('/')
        if (!path.startsWith(PREFIX)) add("Unexpected location: $path")
        if ('\\' in path || segments.any { it.isEmpty() || it == "." || it == ".." }) add("Unsafe path: $path")
        val size = file.data.size
        when {
            size < 8 -> add("File is empty or has no checksum: $path")
            size % 4 != 0 -> add("File is not 4-byte aligned: $path")
            file.data.u32(size - 4) != Crc32Mpeg2.compute(file.data, size - 4) -> add("Checksum mismatch: $path")
        }
    }

    /** The firmware loads `<NAME>/<NAME>_main.js`, so the file name has to match its folder. */
    private fun isEntryPoint(name: String): Boolean {
        val file = name.substringAfterLast('/')
        val folder = name.substringBeforeLast('/').substringAfterLast('/')
        return folder.isNotEmpty() && file == folder + MAIN_SUFFIX
    }

    private fun readFiles(archive: ByteArray): List<PushFile> = ZipInputStream(ByteArrayInputStream(archive)).use { zip ->
        val files = mutableListOf<PushFile>()
        var remaining = MAX_TOTAL_BYTES
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            if (files.size == MAX_FILES) throw IOException("too many files")
            val data = bytes {
                val buffer = ByteArray(8192)
                while (true) {
                    val count = zip.read(buffer)
                    if (count < 0) break
                    remaining -= count
                    if (remaining < 0) throw IOException("contents are too large")
                    write(buffer, 0, count)
                }
            }
            files += PushFile("/${entry.name}", data)
        }
        files
    }

    /** A truncated download still has readable entries at the start but lacks this final record. */
    private fun hasEndRecord(bytes: ByteArray): Boolean {
        val last = bytes.size - END_RECORD_SIZE
        for (offset in last downTo maxOf(0, last - MAX_COMMENT_SIZE)) {
            if (bytes.u32(offset) == 0x06054B50L) return true
        }
        return false
    }

    private fun failure(message: String) = ValidationResult(listOf(message), emptyList())
}

/** Transport fragment. Only [FLAG_SINGLE] and [FLAG_FIRST] carry the length of the whole message. */
class SFSerialTransportPack(val categoryId: Int, val flag: Int, val messageLength: Int, val payload: ByteArray) {

    fun marshal(): ByteArray = bytes {
        u8(categoryId)
        u8(flag)
        if (flag == FLAG_SINGLE || flag == FLAG_FIRST) u16(messageLength)
        write(payload)
    }

    companion object {
        const val CATEGORY_WATCHFACE = 4
        const val FLAG_SINGLE = 0
        const val FLAG_FIRST = 1
        const val FLAG_MIDDLE = 2
        const val FLAG_LAST = 3
        private const val MAX_MTU = 247

        /** Splits [message] the way the vendor SDK does: mtu - 7 bytes first, then mtu - 5. */
        fun fragment(message: ByteArray, mtu: Int): List<SFSerialTransportPack> {
            val effectiveMtu = minOf(mtu, MAX_MTU)
            val firstSize = effectiveMtu - 7
            val nextSize = effectiveMtu - 5
            require(firstSize > 0) { "MTU is too small" }
            if (message.size <= firstSize) {
                return listOf(SFSerialTransportPack(CATEGORY_WATCHFACE, FLAG_SINGLE, message.size, message))
            }
            val result = mutableListOf(
                SFSerialTransportPack(CATEGORY_WATCHFACE, FLAG_FIRST, message.size, message.copyOf(firstSize)),
            )
            for (offset in firstSize until message.size step nextSize) {
                val end = minOf(offset + nextSize, message.size)
                val flag = if (end == message.size) FLAG_LAST else FLAG_MIDDLE
                result += SFSerialTransportPack(CATEGORY_WATCHFACE, flag, message.size, message.copyOfRange(offset, end))
            }
            return result
        }

        /** Notifications always have the 4-byte header and are never fragmented. */
        fun parse(notification: ByteArray): SFSerialTransportPack? {
            if (notification.size < 4) return null
            return SFSerialTransportPack(
                notification.u8(0), notification.u8(1), notification.u16(2), notification.copyOfRange(4, notification.size),
            )
        }
    }
}

object SFWatchfaceCommandType {
    const val ENTIRE_START_REQ = 0
    const val ENTIRE_START_RSP = 1
    const val FILE_START_REQ = 2
    const val FILE_START_RSP = 3
    const val FILE_DATA_REQ = 4
    const val FILE_DATA_RSP = 5
    const val FILE_END_REQ = 6
    const val FILE_END_RSP = 7
    const val ENTIRE_END_REQ = 8
    const val ENTIRE_END_RSP = 9
    const val LOSE_CHECK = 10
    const val LOSE_CHECK_RSP = 11
    const val TERMINATE_REQ = 12
    const val SPACE_REQ = 13
    const val SPACE_RSP = 14
}

/** A message from the watch. Fields it left out are 0, except [expectIndex], which is -1. */
data class SifliResponse(
    val command: Int,
    val result: Int,
    val maxDataLength: Int = 0,
    val version: Int = 0,
    val blockLength: Int = 0,
    val expectIndex: Long = -1,
)

object SifliMessages {
    /** Files that are stored as they are, such as album photos. */
    const val TYPE_CUSTOM = 3
    const val TYPE_JAVA_SCRIPT = 5
    const val RESULT_OK = 0
    const val RESULT_TRANSPORT_ERROR = 2
    const val RESULT_INDEX_ERROR = 4
    const val RESULT_DOWNLOAD_NOT_GOING = 7
    const val RESULT_DEVICE_ABORT = 8
    private const val PHONE_ANDROID = 2
    private const val TERMINATE_REASON = 10

    fun entireStart(
        totalBytes: Long,
        type: Int = TYPE_JAVA_SCRIPT,
    ): ByteArray = message(SFWatchfaceCommandType.ENTIRE_START_REQ, bytes {
        u16(type)
        u8(PHONE_ANDROID)
        u32(totalBytes)
    })

    fun fileSpace(blocks: Long): ByteArray = message(SFWatchfaceCommandType.SPACE_REQ, bytes { u32(blocks) })

    fun fileStart(name: String, length: Long): ByteArray {
        val encoded = name.toByteArray(Charsets.UTF_8)
        return message(SFWatchfaceCommandType.FILE_START_REQ, bytes {
            u32(length)
            u16(encoded.size)
            write(encoded)
        })
    }

    /** [index] is the 1-based slice number. */
    fun fileData(index: Int, slice: ByteArray): ByteArray = message(SFWatchfaceCommandType.FILE_DATA_REQ, bytes {
        u32(index.toLong())
        write(slice)
    })

    fun fileEnd(): ByteArray = message(SFWatchfaceCommandType.FILE_END_REQ)
    fun entireEnd(): ByteArray = message(SFWatchfaceCommandType.ENTIRE_END_REQ)
    fun loseCheckResponse(): ByteArray = message(SFWatchfaceCommandType.LOSE_CHECK_RSP)
    fun terminate(): ByteArray =
        message(SFWatchfaceCommandType.TERMINATE_REQ, byteArrayOf(TERMINATE_REASON.toByte()))

    private fun message(command: Int, body: ByteArray = ByteArray(0)): ByteArray = bytes {
        u16(command)
        u16(body.size)
        write(body)
    }

    /** Unlike requests, messages from the watch have no length field: the result starts at offset 2. */
    fun parse(message: ByteArray): SifliResponse? {
        if (message.size < 4) return null
        val command = message.u8(0)
        val result = message.u16(2)
        return when (command) {
            SFWatchfaceCommandType.ENTIRE_START_RSP -> SifliResponse(
                command = command,
                result = result,
                maxDataLength = if (message.size >= 6) message.u16(4) else 0,
                version = if (message.size >= 8) message.u16(6) else 0,
                blockLength = if (message.size >= 10) message.u16(8) else 0,
            )
            SFWatchfaceCommandType.FILE_DATA_RSP ->
                SifliResponse(command, result, expectIndex = if (message.size >= 8) message.u32(4) else -1)
            SFWatchfaceCommandType.LOSE_CHECK ->
                if (message.size < 8) null else SifliResponse(command, result, expectIndex = message.u32(4))
            else -> SifliResponse(command, result)
        }
    }
}

/** What to do after the watch answered a slice or reported lost data. */
sealed interface SliceStep {
    /** Send the slice with this 1-based index next. */
    data class Send(val index: Int) : SliceStep

    /** Acknowledge the LoseCheck, pause, then continue from this 1-based index. */
    data class Recover(val index: Int) : SliceStep
    data object KeepWaiting : SliceStep
    data class Fail(val reason: String) : SliceStep
}

/** Slice bookkeeping for one file. An index above [sliceCount] means that all slices are done. */
class SliceTracker(val sliceCount: Int) {
    var current = 1
        private set
    private var transportErrors = 0
    private var rewinds = 0

    val isComplete: Boolean get() = current > sliceCount

    fun onResponse(response: SifliResponse): SliceStep = when (response.command) {
        SFWatchfaceCommandType.FILE_DATA_RSP -> onDataResponse(response)
        SFWatchfaceCommandType.LOSE_CHECK -> onLoseCheck(response)
        else -> SliceStep.KeepWaiting
    }

    private fun onDataResponse(response: SifliResponse): SliceStep = when (response.result) {
        SifliMessages.RESULT_OK -> SliceStep.Send(++current)
        SifliMessages.RESULT_INDEX_ERROR ->
            if (response.expectIndex < 1) {
                SliceStep.Fail("Watch asked for an invalid position")
            } else {
                moveTo(response.expectIndex) { SliceStep.Send(it) }
            }
        else -> SliceStep.Fail("Watch rejected the data (code ${response.result})")
    }

    private fun onLoseCheck(response: SifliResponse): SliceStep {
        when (response.result) {
            SifliMessages.RESULT_DEVICE_ABORT -> return SliceStep.Fail("Transfer was cancelled on the watch")
            SifliMessages.RESULT_TRANSPORT_ERROR ->
                if (++transportErrors >= MAX_TRANSPORT_ERRORS) return SliceStep.Fail("Too many transmission errors")
            SifliMessages.RESULT_DOWNLOAD_NOT_GOING -> Unit
            else -> return SliceStep.KeepWaiting
        }
        if (response.expectIndex < 1) return SliceStep.KeepWaiting
        return moveTo(response.expectIndex) { SliceStep.Recover(it) }
    }

    private fun moveTo(index: Long, step: (Int) -> SliceStep): SliceStep {
        // The vendor SDK would resend forever if the watch kept asking for the same data.
        if (++rewinds > MAX_REWINDS) return SliceStep.Fail("Watch keeps losing data")
        current = minOf(index, sliceCount + 1L).toInt()
        return step(current)
    }

    private companion object {
        const val MAX_TRANSPORT_ERRORS = 3
        const val MAX_REWINDS = 50
    }
}

/** Uploads QuickJS watchfaces and album photos over the SiFli file-push service. */
class SifliPushDriver(private val queue: GattQueue, scope: CoroutineScope) {
    private val pushMutex = Mutex()
    private val inbox = Channel<SifliResponse>(Channel.UNLIMITED)

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            queue.notifications.collect { (uuid, value) ->
                if (uuid != DATA_UUID) return@collect
                val pack = SFSerialTransportPack.parse(value) ?: return@collect
                if (pack.categoryId != SFSerialTransportPack.CATEGORY_WATCHFACE) return@collect
                SifliMessages.parse(pack.payload)?.let { inbox.trySend(it) }
            }
        }
    }

    /** Validates [zip] and uploads it. Throws [IOException] on failure; nothing is sent if it is invalid. */
    suspend fun push(zip: ByteArray, onProgress: (TransferProgress) -> Unit = {}) = pushMutex.withLock {
        onProgress(TransferProgress(TransferStage.VALIDATING, null, 0, 0, 0))
        val validation = PreflightValidator.validateZip(zip)
        if (!validation.isValid) throw SifliPushException(validation.errors.joinToString("\n"))
        transfer(SifliMessages.TYPE_JAVA_SCRIPT, validation.files, onProgress)
    }

    /**
     * Stores [photo] in the watch's album as [id], replacing a photo that already has this ID. Throws
     * [IOException] on failure.
     */
    suspend fun pushAlbumPhoto(id: Int, photo: EncodedPhoto, onProgress: (TransferProgress) -> Unit = {}) =
        pushMutex.withLock {
            transfer(SifliMessages.TYPE_CUSTOM, AlbumPhotos.files(id, photo.photo, photo.preview), onProgress)
        }

    /**
     * Deletes a dynamic QuickJS watchface (`JW_*`) and its matching `AOD_*` companion.
     *
     * KW333_MI firmware rejects `0x11` action `0x01` unconditionally, but the SiFli file-push
     * `FILE_START` handler deletes any existing `/dyn/dynamic_app/qjs_wf/<name>` folder, list entry,
     * and `AOD_` companion before writing new data; aborting immediately with `TERMINATE` then
     * removes the empty partial folder without installing a broken face.
     */
    suspend fun deleteWatchface(name: String) = pushMutex.withLock {
        require(isDeletableWatchfaceName(name)) {
            "Only custom JW_* watchfaces can be deleted remotely (got \"$name\")"
        }
        queue.enableNotifications(SERVICE_UUID, DATA_UUID)
        drainInbox()
        val targetPath = "/dyn/dynamic_app/qjs_wf/$name/${name}_main.js"
        try {
            queue.setHighPriority(true)
            Log.i(TAG, "Deleting watchface via push-abort: $name")
            val start = request(
                SifliMessages.entireStart(DELETE_PROBE_BYTES, SifliMessages.TYPE_JAVA_SCRIPT),
                SFWatchfaceCommandType.ENTIRE_START_RSP,
                COMMAND_TIMEOUT_MS,
            )
            if (start.maxDataLength == 0) throw SifliPushException("Watch is not ready to delete watchfaces")
            if (start.version > 0) {
                if (start.blockLength == 0) throw SifliPushException("Watch reported an invalid block size")
                val blocks = (DELETE_PROBE_BYTES + start.blockLength - 1L) / start.blockLength
                request(SifliMessages.fileSpace(blocks), SFWatchfaceCommandType.SPACE_RSP, COMMAND_TIMEOUT_MS)
            }
            request(
                SifliMessages.fileStart(targetPath, DELETE_PROBE_BYTES),
                SFWatchfaceCommandType.FILE_START_RSP,
                FILE_TIMEOUT_MS,
            )
            Log.i(TAG, "FILE_START accepted for $name; sending TERMINATE to complete removal")
        } finally {
            withContext(NonCancellable) {
                terminate()
                delay(DELETE_SETTLE_MS)
                queue.setHighPriority(false)
            }
        }
    }

    private suspend fun transfer(type: Int, files: List<PushFile>, onProgress: (TransferProgress) -> Unit) {
        queue.enableNotifications(SERVICE_UUID, DATA_UUID)
        drainInbox()
        var finished = false
        try {
            queue.setHighPriority(true)
            Transfer(type, uploadOrder(files), onProgress).run()
            finished = true
        } finally {
            withContext(NonCancellable) {
                if (!finished) terminate()
                queue.setHighPriority(false)
            }
        }
    }

    private inner class Transfer(
        private val type: Int,
        private val files: List<PushFile>,
        private val onProgress: (TransferProgress) -> Unit,
    ) {
        private val totalBytes = files.sumOf { it.data.size.toLong() }
        private var completedBytes = 0L

        suspend fun run() {
            Log.i(TAG, "Starting push: ${files.size} file(s), $totalBytes bytes")
            report(TransferStage.STARTING, null)
            val start = request(
                SifliMessages.entireStart(totalBytes, type), SFWatchfaceCommandType.ENTIRE_START_RSP, COMMAND_TIMEOUT_MS,
            )
            Log.i(TAG, "ENTIRE_START_RSP: result=${start.result}, maxData=${start.maxDataLength}, ver=${start.version}, block=${start.blockLength}")
            if (start.maxDataLength == 0) throw SifliPushException("Watch is not ready to receive files")
            if (start.version > 0) {
                if (start.blockLength == 0) throw SifliPushException("Watch reported an invalid block size")
                val blocks = files.sumOf { (it.data.size + start.blockLength - 1L) / start.blockLength }
                Log.i(TAG, "Requesting space: $blocks blocks")
                request(SifliMessages.fileSpace(blocks), SFWatchfaceCommandType.SPACE_RSP, COMMAND_TIMEOUT_MS)
            }
            val sliceSize = minOf(MAX_SLICE_SIZE, start.maxDataLength)
            files.forEach { sendFile(it, sliceSize) }
            report(TransferStage.FINISHING, null)
            Log.i(TAG, "Sending ENTIRE_END_REQ")
            request(SifliMessages.entireEnd(), SFWatchfaceCommandType.ENTIRE_END_RSP, COMMAND_TIMEOUT_MS)
            Log.i(TAG, "Push completed cleanly")
            report(TransferStage.DONE, null)
        }

        private suspend fun sendFile(file: PushFile, sliceSize: Int) {
            Log.i(TAG, "FILE_START: ${file.name} (${file.data.size} bytes, sliceSize=$sliceSize)")
            report(TransferStage.SENDING, file)
            request(
                SifliMessages.fileStart(file.name, file.data.size.toLong()),
                SFWatchfaceCommandType.FILE_START_RSP,
                FILE_TIMEOUT_MS,
            )
            val tracker = SliceTracker((file.data.size + sliceSize - 1) / sliceSize)
            while (!tracker.isComplete) {
                val offset = (tracker.current - 1) * sliceSize
                val slice = file.data.copyOfRange(offset, minOf(offset + sliceSize, file.data.size))
                send(SifliMessages.fileData(tracker.current, slice))
                awaitNextSlice(tracker)
                val sent = minOf((tracker.current - 1L) * sliceSize, file.data.size.toLong())
                report(TransferStage.SENDING, file, sent)
            }
            Log.i(TAG, "FILE_END: ${file.name}")
            request(SifliMessages.fileEnd(), SFWatchfaceCommandType.FILE_END_RSP, FILE_TIMEOUT_MS)
            completedBytes += file.data.size
        }

        private fun report(stage: TransferStage, file: PushFile?, fileBytes: Long = 0) {
            val sent = completedBytes + fileBytes
            val percent = if (totalBytes == 0L) 0 else (sent * 100 / totalBytes).toInt()
            onProgress(TransferProgress(stage, file?.name?.substringAfterLast('/'), sent, totalBytes, percent))
        }
    }

    private suspend fun awaitNextSlice(tracker: SliceTracker) {
        while (true) {
            when (val step = tracker.onResponse(receive(DATA_TIMEOUT_MS))) {
                is SliceStep.Send -> return
                is SliceStep.Recover -> {
                    send(SifliMessages.loseCheckResponse())
                    delay(RECOVERY_DELAY_MS)
                    // Anything that arrived meanwhile refers to slices sent before the recovery.
                    if (drainInbox().any { it.isAbort() }) throw SifliPushException(ABORTED)
                    return
                }
                SliceStep.KeepWaiting -> Unit
                is SliceStep.Fail -> throw SifliPushException(step.reason)
            }
        }
    }

    private suspend fun request(message: ByteArray, replyCommand: Int, timeoutMs: Long): SifliResponse {
        send(message)
        val reply = withTimeoutOrNull(timeoutMs) {
            var response = inbox.receive()
            while (response.command != replyCommand) {
                if (response.isAbort()) throw SifliPushException(ABORTED)
                response = inbox.receive()
            }
            response
        } ?: throw SifliPushException("Watch stopped responding")
        if (reply.result != SifliMessages.RESULT_OK) {
            throw SifliPushException("Watch rejected the transfer (code ${reply.result})")
        }
        return reply
    }

    private suspend fun receive(timeoutMs: Long): SifliResponse =
        withTimeoutOrNull(timeoutMs) { inbox.receive() } ?: throw SifliPushException("Watch stopped responding")

    private suspend fun send(message: ByteArray) {
        for (pack in SFSerialTransportPack.fragment(message, queue.mtu)) {
            queue.writeCharacteristic(SERVICE_UUID, DATA_UUID, pack.marshal(), withResponse = false)
        }
    }

    private suspend fun terminate() {
        try {
            send(SifliMessages.terminate())
        } catch (_: IOException) {
            // The connection is gone, so the watch ends the transfer by itself.
        }
    }

    private fun drainInbox(): List<SifliResponse> = generateSequence { inbox.tryReceive().getOrNull() }.toList()

    private fun SifliResponse.isAbort() =
        command == SFWatchfaceCommandType.LOSE_CHECK && result == SifliMessages.RESULT_DEVICE_ABORT

    companion object {
        private const val TAG = "SifliPush"
        val SERVICE_UUID: UUID = UUID.fromString("00000000-0000-0000-6473-5f696c666973")
        val DATA_UUID: UUID = UUID.fromString("00000000-0000-0200-6473-5f696c666973")

        private const val ABORTED = "Transfer was cancelled on the watch"
        private const val MAX_SLICE_SIZE = 4096
        private const val COMMAND_TIMEOUT_MS = 20_000L
        private const val FILE_TIMEOUT_MS = 120_000L
        private const val DATA_TIMEOUT_MS = 60_000L
        private const val RECOVERY_DELAY_MS = 1_000L
        private const val DELETE_PROBE_BYTES = 8L
        private const val DELETE_SETTLE_MS = 600L

        /** Only `JW_<suffix>` dynamic QuickJS watchfaces are safe to delete via push-abort. */
        fun isDeletableWatchfaceName(name: String): Boolean =
            name.startsWith("JW_") &&
                name.length > 3 &&
                name.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '_' || it == '-' }

        /** Largest files first and GIFs last, as the vendor app does. */
        fun uploadOrder(files: List<PushFile>): List<PushFile> = files.sortedWith(
            compareBy<PushFile> { it.name.endsWith(".gif", ignoreCase = true) }.thenByDescending { it.data.size },
        )
    }
}
