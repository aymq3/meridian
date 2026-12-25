package com.meridian.watch.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A Bluetooth operation failed, timed out, or was interrupted by a disconnect. */
class GattException(message: String, val status: Int? = null) : IOException(message)

enum class GattLinkState { DISCONNECTED, CONNECTING, READY }

/**
 * One GATT connection whose operations run strictly one at a time, which Android requires.
 *
 * An operation that times out closes the connection: Android still considers it pending and would
 * reject everything that follows. Callers must hold BLUETOOTH_CONNECT on API 31+; without it the
 * methods throw [SecurityException].
 */
@SuppressLint("MissingPermission")
class GattQueue(
    context: Context,
    private val operationTimeoutMs: Long = DEFAULT_TIMEOUT_MS,
) {
    private val appContext = context.applicationContext
    private val operationMutex = Mutex()
    private val connectMutex = Mutex()
    private val lock = Any()

    // Guarded by lock. A callback belonging to an older connection is ignored.
    private var gatt: BluetoothGatt? = null
    private var activeCallback: Callback? = null
    private var pending: PendingOperation? = null

    private val _linkState = MutableStateFlow(GattLinkState.DISCONNECTED)
    val linkState: StateFlow<GattLinkState> = _linkState.asStateFlow()

    private val _notifications = MutableSharedFlow<Pair<UUID, ByteArray>>(extraBufferCapacity = NOTIFICATION_BUFFER)

    /** Incoming notifications as (characteristic UUID, value), in arrival order. */
    val notifications: SharedFlow<Pair<UUID, ByteArray>> = _notifications.asSharedFlow()

    /** ATT MTU currently in effect; a single write carries at most this minus 3 bytes. */
    @Volatile
    var mtu: Int = DEFAULT_MTU
        private set

    private enum class Operation { DISCOVER, MTU, WRITE_CHARACTERISTIC, WRITE_DESCRIPTOR }

    private class PendingOperation(val operation: Operation, val target: UUID?) {
        val status = CompletableDeferred<Int>()
    }

    /** Connects and discovers services. Any previous connection is closed first. */
    suspend fun connect(device: BluetoothDevice, timeoutMs: Long = CONNECT_TIMEOUT_MS) = connectMutex.withLock {
        close()
        val callback = Callback()
        _linkState.value = GattLinkState.CONNECTING
        try {
            synchronized(lock) {
                activeCallback = callback
                gatt = device.connectGatt(appContext, false, callback, BluetoothDevice.TRANSPORT_LE)
                    ?: throw GattException("Bluetooth is unavailable")
            }
            withTimeoutOrNull(timeoutMs) { callback.connected.await() }
                ?: throw GattException("Connection timed out")
            execute(Operation.DISCOVER, null, DISCOVERY_TIMEOUT_MS) { it.discoverServices() }
            _linkState.value = GattLinkState.READY
            // A disconnect may have been reported just before the line above overwrote it.
            if (synchronized(lock) { activeCallback !== callback }) {
                _linkState.value = GattLinkState.DISCONNECTED
                throw GattException("Disconnected while connecting")
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Asks for a larger MTU and returns the one in effect. Some devices grant less than requested. */
    suspend fun requestMtu(requested: Int = PREFERRED_MTU, timeoutMs: Long = operationTimeoutMs): Int {
        execute(Operation.MTU, null, timeoutMs) { it.requestMtu(requested) }
        return mtu
    }

    /**
     * Writes [value] to a characteristic. It must fit in one packet, see [mtu].
     *
     * @param withResponse null picks an acknowledged write when the characteristic supports it
     */
    suspend fun writeCharacteristic(
        service: UUID,
        characteristic: UUID,
        value: ByteArray,
        withResponse: Boolean? = null,
        timeoutMs: Long = operationTimeoutMs,
    ) {
        if (value.size > mtu - ATT_HEADER_SIZE) {
            throw GattException("Packet of ${value.size} bytes exceeds the MTU of $mtu")
        }
        execute(Operation.WRITE_CHARACTERISTIC, characteristic, timeoutMs) { gatt ->
            val target = gatt.requireCharacteristic(service, characteristic)
            val acknowledged = withResponse
                ?: (target.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0)
            val writeType = if (acknowledged) {
                BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            } else {
                BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
            }
            writeCompat(gatt, target, value, writeType)
        }
    }

    suspend fun enableNotifications(service: UUID, characteristic: UUID, timeoutMs: Long = operationTimeoutMs) {
        execute(Operation.WRITE_DESCRIPTOR, CCCD, timeoutMs) { gatt ->
            val source = gatt.requireCharacteristic(service, characteristic)
            if (!gatt.setCharacteristicNotification(source, true)) {
                throw GattException("Cannot listen to $characteristic")
            }
            val descriptor = source.getDescriptor(CCCD)
                ?: throw GattException("$characteristic does not support notifications")
            val canNotify = source.properties and BluetoothGattCharacteristic.PROPERTY_NOTIFY != 0
            val value = if (canNotify) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            }
            writeCompat(gatt, descriptor, value)
        }
    }

    fun hasCharacteristic(service: UUID, characteristic: UUID): Boolean =
        currentGatt()?.getService(service)?.getCharacteristic(characteristic) != null

    /** Shorter connection intervals speed up file transfers at the cost of battery. */
    fun setHighPriority(enabled: Boolean) {
        val priority = if (enabled) {
            BluetoothGatt.CONNECTION_PRIORITY_HIGH
        } else {
            BluetoothGatt.CONNECTION_PRIORITY_BALANCED
        }
        currentGatt()?.requestConnectionPriority(priority)
    }

    suspend fun awaitDisconnect() {
        linkState.first { it == GattLinkState.DISCONNECTED }
    }

    /** Closes the connection. Waiting operations fail with [GattException]. Safe to call repeatedly. */
    fun close() = tearDown(expected = null, reason = "Connection closed", status = null)

    private fun currentGatt(): BluetoothGatt? = synchronized(lock) { gatt }

    private fun tearDown(expected: Callback?, reason: String, status: Int?) {
        val oldGatt: BluetoothGatt?
        val oldCallback: Callback?
        val oldPending: PendingOperation?
        synchronized(lock) {
            if (expected != null && expected !== activeCallback) return
            oldGatt = gatt
            oldCallback = activeCallback
            oldPending = pending
            gatt = null
            activeCallback = null
            pending = null
            mtu = DEFAULT_MTU
            _linkState.value = GattLinkState.DISCONNECTED
        }
        val error = GattException(reason, status)
        oldCallback?.connected?.completeExceptionally(error)
        oldPending?.status?.completeExceptionally(error)
        try {
            oldGatt?.disconnect()
            oldGatt?.close()
        } catch (e: SecurityException) {
            Log.w(TAG, "Bluetooth permission was revoked while closing", e)
        }
    }

    /**
     * Runs one operation and waits for its callback. The wait cannot be cancelled, because the next
     * operation must not start before Android has finished this one.
     */
    private suspend fun execute(
        operation: Operation,
        target: UUID?,
        timeoutMs: Long,
        start: (BluetoothGatt) -> Boolean,
    ) = operationMutex.withLock {
        withContext(NonCancellable) {
            val request = PendingOperation(operation, target)
            val (gatt, callback) = synchronized(lock) {
                val current = gatt ?: throw GattException("Watch is not connected")
                pending = request
                current to activeCallback
            }
            try {
                var attempt = 1
                while (!start(gatt)) {
                    if (attempt++ == START_ATTEMPTS) throw GattException("Bluetooth is busy ($operation)")
                    delay(START_RETRY_DELAY_MS)
                }
                val status = withTimeoutOrNull(timeoutMs) { request.status.await() }
                if (status == null) {
                    tearDown(callback, "$operation timed out", null)
                    throw GattException("$operation timed out")
                }
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    throw GattException("$operation failed with status $status", status)
                }
            } finally {
                synchronized(lock) { if (pending === request) pending = null }
            }
        }
    }

    private fun BluetoothGatt.requireCharacteristic(service: UUID, characteristic: UUID): BluetoothGattCharacteristic =
        getService(service)?.getCharacteristic(characteristic)
            ?: throw GattException("Watch does not offer characteristic $characteristic")

    @Suppress("DEPRECATION")
    private fun writeCompat(
        gatt: BluetoothGatt,
        characteristic: BluetoothGattCharacteristic,
        value: ByteArray,
        writeType: Int,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return gatt.writeCharacteristic(characteristic, value, writeType) == BluetoothStatusCodes.SUCCESS
        }
        characteristic.writeType = writeType
        characteristic.value = value
        return gatt.writeCharacteristic(characteristic)
    }

    @Suppress("DEPRECATION")
    private fun writeCompat(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, value: ByteArray): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return gatt.writeDescriptor(descriptor, value) == BluetoothStatusCodes.SUCCESS
        }
        descriptor.value = value
        return gatt.writeDescriptor(descriptor)
    }

    private inner class Callback : BluetoothGattCallback() {
        val connected = CompletableDeferred<Unit>()

        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(Unit)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                tearDown(this, "Watch disconnected (status $status)", status)
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) =
            finish(Operation.DISCOVER, null, status)

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            synchronized(lock) {
                if (activeCallback === this && status == BluetoothGatt.GATT_SUCCESS) this@GattQueue.mtu = mtu
            }
            finish(Operation.MTU, null, status)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int,
        ) = finish(Operation.WRITE_CHARACTERISTIC, characteristic.uuid, status)

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) =
            finish(Operation.WRITE_DESCRIPTOR, descriptor.uuid, status)

        // API 33+ calls only this overload.
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
        ) = publish(characteristic.uuid, value)

        // API 29-32 calls only this overload and reuses the value array, so it has to be copied.
        @Deprecated("Deprecated in Java")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            characteristic.value?.let { publish(characteristic.uuid, it.copyOf()) }
        }

        private fun publish(uuid: UUID, value: ByteArray) {
            if (synchronized(lock) { activeCallback !== this }) return
            if (!_notifications.tryEmit(uuid to value)) Log.w(TAG, "Dropped a notification from $uuid")
        }

        private fun finish(operation: Operation, target: UUID?, status: Int) {
            val request = synchronized(lock) { if (activeCallback === this) pending else null } ?: return
            if (request.operation == operation && request.target == target) request.status.complete(status)
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 5_000L
        const val PREFERRED_MTU = 247
        const val DEFAULT_MTU = 23
        const val ATT_HEADER_SIZE = 3

        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        private const val TAG = "GattQueue"
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val DISCOVERY_TIMEOUT_MS = 15_000L
        private const val NOTIFICATION_BUFFER = 1024
        private const val START_ATTEMPTS = 20
        private const val START_RETRY_DELAY_MS = 25L
    }
}
