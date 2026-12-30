// ZAVIS Relay · 2026-12-30 · modified from WatchRelay · AGPL-3.0
package com.mcnaveen.watchrelay.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.mcnaveen.watchrelay.data.AppSettings
import com.mcnaveen.watchrelay.data.BridgeStateRepository
import com.mcnaveen.watchrelay.data.LinkIssue
import com.mcnaveen.watchrelay.data.LogEntry
import com.mcnaveen.watchrelay.data.LogRepository
import com.mcnaveen.watchrelay.data.RelayMessage
import com.mcnaveen.watchrelay.data.SettingsRepository
import com.mcnaveen.watchrelay.delivery.BackupRelay
import com.mcnaveen.watchrelay.delivery.RelaySession
import com.mcnaveen.watchrelay.service.MusicRemote
import com.mcnaveen.watchrelay.delivery.Crypto
import com.mcnaveen.watchrelay.delivery.Pairing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import com.mcnaveen.watchrelay.delivery.Wire
import java.util.UUID

data class SendResult(val ok: Boolean, val detail: String)

/**
 * Owns the BLE peripheral side of the bridge. Android advertises a GATT service;
 * the WatchRelay watchOS app connects as BLE central and subscribes to indications
 * on [TX_UUID]. Notifications are encrypted (AES-GCM) and chunked across indications.
 *
 * All GATT state is mutated on the main thread. [send] may be called from any thread.
 */
class BridgeManager(
    private val context: Context,
    private val settingsRepository: SettingsRepository,
    private val logRepository: LogRepository,
    private val stateRepository: BridgeStateRepository,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val adapter: BluetoothAdapter? get() = bluetoothManager?.adapter

    private var gattServer: BluetoothGattServer? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var receiverRegistered = false
    private var serverGeneration = 0L
    private var advertiseCallback: AdvertiseCallback? = null
    private var recovery: LinkIssue? = null
    private val recoveryGate = RecoveryGate()
    private var recovering = false

    @Volatile
    private var running = false


    private val links = LinkedHashMap<String, DeviceLink>()
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager

    /** Keeps the CPU awake long enough for the indication timeout to fire while the phone is locked. */
    private val bleWakeLock = powerManager
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchRelay:ble")
        ?.apply { setReferenceCounted(false) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val keyLock = Any()
    private var cachedCode: String? = null
    private var cachedKey: ByteArray? = null

    private class DeviceLink(
        val device: BluetoothDevice,
        val name: String,
        var mtu: Int = DEFAULT_MTU,
        var subscribed: Boolean = false,
        var session: RelaySession? = null,
        var proof: Long = 0,
        var problem: LinkIssue? = null,
        val queue: ArrayDeque<QueuedMessage> = ArrayDeque(),
        val writeReassembler: Wire.Reassembler = Wire.Reassembler(),
        var awaitingConfirm: Boolean = false,
        var generation: Int = 0,
        var timeout: Runnable? = null,
        // A late indication callback carries no message ID. Never reuse a timed-out channel.
        var stalled: Boolean = false,
    ) {
        val authorized: Boolean get() = subscribed && session?.authenticated == true
        val maxChunkSize: Int get() = (mtu - 3).coerceIn(20, 512)
    }

    private class QueuedMessage(
        val record: DeliveryRecord?,
        val frames: List<ByteArray>,
        var index: Int = 0,
    )

    private class DeliveryRecord(val message: RelayMessage, settings: AppSettings) {
        val policy = DeliveryPolicy(message, settings, SystemClock.elapsedRealtime())
        var timer: Runnable? = null
        var sentCompletely = false
        var graceGiven = false
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            mainHandler.post {
                if (!running) return@post
                when (state) {
                    BluetoothAdapter.STATE_ON -> {
                        stateRepository.update { it.copy(bluetoothEnabled = true, error = null) }
                        openGatt()
                    }
                    BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                        cleanupGatt()
                        stateRepository.update {
                            it.copy(
                                bluetoothEnabled = false,
                                advertising = false,
                                watchConnected = false,
                                watchName = null,
                                error = "블루투스를 켜세요.",
                            )
                        }
                    }
                }
            }
        }
    }

    private inner class Advertising(private val epoch: Long) : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                stateRepository.update { it.copy(advertising = true, error = null) }
            }
        }

        override fun onStartFailure(errorCode: Int) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                val message = when (errorCode) {
                    ADVERTISE_FAILED_DATA_TOO_LARGE -> "블루투스 연결 정보를 줄여야 합니다."
                    ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "다른 블루투스 연결을 종료한 후 다시 시도하세요."
                    ADVERTISE_FAILED_ALREADY_STARTED -> null
                    ADVERTISE_FAILED_INTERNAL_ERROR -> "블루투스를 껐다 켜고 다시 시도하세요."
                    ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "이 휴대전화는 BLE 광고를 지원하지 않습니다."
                    else -> "블루투스 광고 실패 ($errorCode)"
                }
                if (message != null) {
                    stateRepository.update { it.copy(advertising = false, error = message) }
                } else {
                    stateRepository.update { it.copy(advertising = true) }
                }
            }
        }
    }

    // ---------------------------------------------------------------- lifecycle

    fun start() {
        mainHandler.post {
            if (running) return@post
            if (!hasBluetoothPermissions()) {
                stateRepository.update {
                    it.copy(
                        running = false,
                        error = "근처 기기 권한이 필요합니다.",
                    )
                }
                return@post
            }
            val adapter = adapter
            if (adapter == null) {
                stateRepository.update {
                    it.copy(running = false, error = "블루투스 어댑터가 없습니다.")
                }
                return@post
            }
            running = true
            registerBtReceiver()
            stateRepository.update {
                it.copy(
                    running = true,
                    bluetoothEnabled = adapter.isEnabled,
                    advertising = false,
                    watchConnected = false,
                    watchName = null,
                    error = null,
                )
            }
            if (adapter.isEnabled) {
                openGatt()
            } else {
                stateRepository.update {
                    it.copy(error = "블루투스를 켜세요.")
                }
            }
        }
    }

    fun stop() {
        mainHandler.post {
            if (!running && gattServer == null && !receiverRegistered) {
                stateRepository.update { BridgeStateSnapshot.initial(bluetoothEnabled = adapter?.isEnabled == true) }
                return@post
            }
            running = false
            cleanupGatt()
            unregisterBtReceiver()
            stateRepository.update { BridgeStateSnapshot.initial(bluetoothEnabled = adapter?.isEnabled == true) }
        }
    }

    /** Restarts advertising/GATT without changing the "running" flag (used after permission grant). */
    fun refresh() {
        mainHandler.post {
            if (!running) return@post
            cleanupGatt()
            if (adapter?.isEnabled == true) openGatt()
        }
    }

    // ---------------------------------------------------------------- GATT setup

    private fun openGatt(afterReset: Boolean = false) {
        if (!afterReset) cleanupGatt()
        val adapter = adapter ?: return
        if (!adapter.isEnabled) return
        if (!hasBluetoothPermissions()) {
            stateRepository.update { it.copy(error = "근처 기기 권한이 필요합니다.") }
            return
        }
        try {
            val server = bluetoothManager?.openGattServer(context, ServerEvents(serverGeneration))
            if (server == null) {
                stateRepository.update { it.copy(error = "블루투스 GATT 서버를 열 수 없습니다.") }
                return
            }
            gattServer = server
            val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
            val tx = BluetoothGattCharacteristic(
                TX_UUID,
                BluetoothGattCharacteristic.PROPERTY_INDICATE,
                BluetoothGattCharacteristic.PERMISSION_READ,
            )
            tx.addDescriptor(
                BluetoothGattDescriptor(
                    CCCD_UUID,
                    BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE,
                ),
            )
            service.addCharacteristic(tx)
            val rx = BluetoothGattCharacteristic(
                RX_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE,
            )
            service.addCharacteristic(rx)
            txCharacteristic = tx
            if (!server.addService(service)) {
                stateRepository.update { it.copy(error = "블루투스 서비스를 등록하지 못했습니다.") }
                cleanupGatt(keepError = true)
                return
            }
            stateRepository.update { it.copy(bluetoothEnabled = true, error = null) }
        } catch (e: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (e: Exception) {
            stateRepository.update { it.copy(error = e.message ?: "블루투스 연결을 준비하지 못했습니다.") }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertising() {
        val adapter = adapter ?: return
        if (!hasBluetoothPermissions() || !adapter.isEnabled) return
        if (!adapter.isMultipleAdvertisementSupported) {
            stateRepository.update { it.copy(advertising = false, error = "이 휴대전화는 BLE 광고를 지원하지 않습니다.") }
            return
        }
        val adv = adapter.bluetoothLeAdvertiser
        if (adv == null) {
            stateRepository.update { it.copy(advertising = false, error = "블루투스 광고를 시작할 수 없습니다.") }
            return
        }
        advertiser = adv
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        try {
            val callback = Advertising(serverGeneration)
            advertiseCallback = callback
            adv.startAdvertising(settings, data, callback)
        } catch (e: SecurityException) {
            stateRepository.update { it.copy(advertising = false, error = "근처 기기 권한을 확인하세요.") }
        } catch (e: Exception) {
            stateRepository.update { it.copy(advertising = false, error = e.message ?: "블루투스 광고를 시작하지 못했습니다.") }
        }
    }

    private fun cleanupGatt(keepError: Boolean = false, preserveUnsent: Boolean = false) {
        ++serverGeneration
        recovering = preserveUnsent
        recovery = if (preserveUnsent) LinkIssue.RECOVERING else null
        try {
            advertiseCallback?.let { advertiser?.stopAdvertising(it) }
        } catch (_: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (_: Exception) {
        }
        advertiser = null
        advertiseCallback = null
        // A key change must close the old subscription even if the radio stays on.
        links.values.forEach { link ->
            try {
                gattServer?.cancelConnection(link.device)
            } catch (_: SecurityException) {
                stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
            } catch (_: IllegalStateException) {
                // Bluetooth was already shut off. Continue clearing local session state.
            }
        }
        try {
            gattServer?.clearServices()
        } catch (_: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (_: Exception) {
        }
        try {
            gattServer?.close()
        } catch (_: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (_: Exception) {
        }
        gattServer = null
        txCharacteristic = null
        links.values.forEach { link ->
            cancelTimeout(link)
            link.queue.clear()
        }
        links.clear()
        val settings = settingsRepository.settings.value
        waiting.values.toList().forEach { record ->
            if (!preserveUnsent || !record.policy.hold(settings, SystemClock.elapsedRealtime())) {
                finish(record, "연결 해제", allowBackup = preserveUnsent)
            }
        }
        stateRepository.update {
            it.copy(advertising = false, watchConnected = false, watchName = null,
                error = if (keepError) it.error else null, issue = recovery,
                heldAlerts = heldCount(), lastReceiptAt = if (preserveUnsent) it.lastReceiptAt else null)
        }
    }

    private fun registerBtReceiver() {
        if (receiverRegistered) return
        try {
            ContextCompat.registerReceiver(
                context,
                btStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        } catch (_: Exception) {
        }
    }

    private fun unregisterBtReceiver() {
        if (!receiverRegistered) return
        try {
            context.unregisterReceiver(btStateReceiver)
        } catch (_: Exception) {
        }
        receiverRegistered = false
    }

    // ---------------------------------------------------------------- GATT callbacks

    private inner class ServerEvents(private val epoch: Long) : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    startAdvertising()
                } else {
                    stateRepository.update { it.copy(error = "블루투스 등록 실패 ($status)") }
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                val key = deviceKey(device)
                when (newState) {
                    BluetoothGatt.STATE_CONNECTED -> {
                        if (links[key] == null) {
                            links[key] = DeviceLink(device, safeDeviceName(device))
                        }
                        updateConnectionState()
                    }
                    BluetoothGatt.STATE_DISCONNECTED -> {
                        links.remove(key)?.let { link ->
                            if (link.authorized) recovery = LinkIssue.LOST
                            cancelTimeout(link)
                            link.awaitingConfirm = false
                            abandonQueue(link, "전송 중 연결 끊김")
                        }
                        updateConnectionState()
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                links[deviceKey(device)]?.mtu = mtu
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                if (descriptor.uuid == CCCD_UUID) {
                    val enable = value != null &&
                        (value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE) ||
                            value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE))
                    val link = links[deviceKey(device)] ?: DeviceLink(device, safeDeviceName(device)).also {
                        links[deviceKey(device)] = it
                    }
                    val changed = enable != link.subscribed
                    if (changed) {
                        if (link.authorized) recovery = LinkIssue.LOST
                        cancelTimeout(link)
                        link.awaitingConfirm = false
                        link.writeReassembler.reset()
                        abandonQueue(link, "전송 중 연결 끊김")
                        link.session = if (enable) RelaySession() else null
                        link.problem = null
                        link.stalled = false
                        link.proof++
                    }
                    link.subscribed = enable
                    if (responseNeeded) {
                        safeSendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset)
                    }
                    if (!enable) {
                        cancelTimeout(link)
                        link.awaitingConfirm = false
                    }
                    updateConnectionState()
                    if (enable && changed) control(link, "hello")
                } else if (responseNeeded) {
                    safeSendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset)
                }
            }
        }

        override fun onDescriptorReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor,
        ) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                val enabled = links[deviceKey(device)]?.subscribed == true
                val value = if (enabled) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE else BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
                safeSendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic,
        ) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                if (characteristic.uuid == TX_UUID) {
                    safeSendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, ByteArray(0))
                } else {
                    safeSendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?,
        ) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                if (characteristic.uuid != RX_UUID) {
                    if (responseNeeded) {
                        safeSendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset)
                    }
                    return@post
                }
                val link = links[deviceKey(device)] ?: DeviceLink(device, safeDeviceName(device)).also {
                    links[deviceKey(device)] = it
                }
                if (preparedWrite) {
                    if (responseNeeded) safeSendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset)
                    return@post
                }
                val chunk = value
                if (chunk == null) {
                    if (responseNeeded) safeSendResponse(device, requestId, BluetoothGatt.GATT_INVALID_ATTRIBUTE_LENGTH, offset)
                    return@post
                }
                if (offset == 0) {
                    // Each write is one framed chunk; a long message starts on offset 0.
                    if (responseNeeded) safeSendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset)
                    handleWatchWrite(link, chunk)
                } else if (responseNeeded) {
                    safeSendResponse(device, requestId, BluetoothGatt.GATT_REQUEST_NOT_SUPPORTED, offset)
                }
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            mainHandler.post {
                if (!running || epoch != serverGeneration) return@post
                val link = links[deviceKey(device)] ?: return@post
                if (!link.awaitingConfirm || link.stalled) return@post
                cancelTimeout(link)
                link.awaitingConfirm = false
                val current = link.queue.firstOrNull() ?: return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    failedTransport(link, "워치 전송 실패 ($status)")
                    return@post
                }
                if (current.index >= current.frames.lastIndex) {
                    link.queue.removeFirst()
                    current.record?.let { sentToBluetooth(it) }
                    pump(link)
                    if (link.queue.isEmpty() && link.authorized && link.problem == null) resumeHeld()
                } else {
                    current.index++
                    pump(link)
                }
            }
        }
    }

    private fun pump(link: DeviceLink) {
        if (!link.subscribed || link.awaitingConfirm || link.stalled) return
        while (link.queue.isNotEmpty()) {
            val next = link.queue.first()
            val record = next.record ?: break
            if (waiting[record.message.id] === record) {
                if (record.policy.allowed(settingsRepository.settings.value, SystemClock.elapsedRealtime())) break
                finish(record, "전송 기한 만료 또는 설정 변경", allowBackup = false)
            }
            link.queue.removeFirst()
            if (next.index != 0) {
                // Drop an expired or disallowed remainder without corrupting the next message.
                link.queue.addFirst(QueuedMessage(null, listOf(Wire.flushFrame())))
                break
            }
        }
        val current = link.queue.firstOrNull() ?: return
        val tx = txCharacteristic ?: return
        val server = gattServer ?: return
        val frame = current.frames[current.index]
        val gen = ++link.generation
        link.awaitingConfirm = true
        bleWakeLock?.acquire(INDICATION_TIMEOUT_MS + 1000L)
        val sent: Boolean = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                server.notifyCharacteristicChanged(link.device, tx, true, frame) == android.bluetooth.BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    tx.value = frame
                    server.notifyCharacteristicChanged(link.device, tx, true)
                }
            }
        } catch (_: SecurityException) {
            false
        } catch (_: Exception) {
            false
        }
        if (!sent) {
            link.awaitingConfirm = false
            failedTransport(link, "블루투스 전송 실패 · 워치와의 거리를 확인하세요.")
            return
        }
        if (current.index == 0) {
            link.session?.let { current.record?.policy?.sent(it, link.proof) }
        }
        val timeout = Runnable {
            if (link.awaitingConfirm && link.generation == gen) {
                link.awaitingConfirm = false
                failedTransport(link, "블루투스 전송 시간 초과")
            }
        }
        link.timeout = timeout
        mainHandler.postDelayed(timeout, INDICATION_TIMEOUT_MS)
    }

    private fun failedTransport(link: DeviceLink, reason: String) {
        // A failed indication may leave an incomplete frame on the watch. Don't send behind it.
        link.stalled = true
        abandonQueue(link, reason)
        if (link.authorized) markSilent(link)
    }

    /** Only unsent, non-call notifications may be resumed in another session. */
    private fun abandonQueue(link: DeviceLink, reason: String) {
        val records = link.queue.mapNotNull { it.record }
        link.queue.clear()
        records.forEach { record ->
            if (waiting[record.message.id] === record &&
                links.values.none { other -> other.queue.any { it.record === record } } &&
                !record.policy.hold(settingsRepository.settings.value, SystemClock.elapsedRealtime())) {
                finish(record, reason)
            }
        }
    }

    private fun cancelTimeout(link: DeviceLink) {
        link.timeout?.let { mainHandler.removeCallbacks(it) }
        link.timeout = null
    }

    private fun safeSendResponse(
        device: BluetoothDevice,
        requestId: Int,
        status: Int,
        offset: Int,
        value: ByteArray? = null,
    ) {
        try {
            gattServer?.sendResponse(device, requestId, status, offset, value)
        } catch (_: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (_: Exception) {
        }
    }

    private fun heldCount() = waiting.values.count { it.policy.held }

    private fun updateConnectionState() {
        val primary = links.values.firstOrNull { it.authorized && !it.stalled && it.problem == null }
        val issue = if (primary != null) null else
            links.values.firstNotNullOfOrNull { it.problem } ?: recovery
        if (primary != null) recovery = null
        stateRepository.update {
            it.copy(watchConnected = primary != null, watchName = primary?.name,
                issue = issue, heldAlerts = heldCount())
        }
    }

    private fun watchResponded(link: DeviceLink) {
        if (link.stalled) return
        link.proof++
        link.problem = null
        recovering = false
        recovery = null
        updateConnectionState()
    }

    /** Keep the key, enabled flag and foreground service. Do not toggle the system Bluetooth radio. */
    fun reconnect() {
        mainHandler.post { resetLink(manual = true) }
    }

    @SuppressLint("MissingPermission")
    private fun resetLink(manual: Boolean) {
        if (!running || !settingsRepository.settings.value.bridgeEnabled || recovering ||
            !hasBluetoothPermissions() || adapter?.isEnabled != true) return
        if (!recoveryGate.allow(SystemClock.elapsedRealtime(), manual)) return
        cleanupGatt(preserveUnsent = true)
        val epoch = serverGeneration
        mainHandler.postDelayed({
            if (running && epoch == serverGeneration && settingsRepository.settings.value.bridgeEnabled) {
                openGatt(afterReset = true)
            }
        }, 700L)
        mainHandler.postDelayed({
            if (epoch == serverGeneration && recovering) {
                recovering = false
                recovery = LinkIssue.LOST
                updateConnectionState()
            }
        }, 15_000L)
    }

    private fun markSilent(link: DeviceLink) {
        link.problem = LinkIssue.SILENT
        updateConnectionState()
        val proof = link.proof
        val key = deviceKey(link.device)
        // Don't tear down another session or interrupt a newer transmission for an old timeout.
        val check = object : Runnable {
            override fun run() {
                if (links[key] !== link || link.proof != proof || link.problem != LinkIssue.SILENT ||
                    links.values.any { it !== link && it.authorized && it.problem == null }) return
                val delay = recoveryGate.remaining(SystemClock.elapsedRealtime())
                if (delay > 0 || link.queue.isNotEmpty()) {
                    mainHandler.postDelayed(this, maxOf(delay, 1_500L))
                } else {
                    resetLink(manual = false)
                }
            }
        }
        mainHandler.postDelayed(check, 1_500L)
    }

    @SuppressLint("MissingPermission")
    private fun safeDeviceName(device: BluetoothDevice): String = try {
        val name = device.name
        if (!name.isNullOrBlank()) name else "Apple Watch"
    } catch (_: SecurityException) {
        "Apple Watch"
    }

    private fun deviceKey(device: BluetoothDevice): String = try {
        device.address ?: device.toString()
    } catch (_: SecurityException) {
        device.toString()
    }

    // Android authorizes a link only when the watch echoes the per-connection challenge.
    private val music = MusicRemote(context)
    private val waiting = LinkedHashMap<String, DeliveryRecord>()

    private fun control(link: DeviceLink, kind: String, data: JSONObject = JSONObject()) {
        val session = link.session ?: return
        if (link.stalled || link.queue.size >= MAX_QUEUE_PER_WATCH) return
        val key = keyFor(settingsRepository.settings.value) ?: return
        data.put("kind", kind).put("session", session.challenge)
        val bytes = Crypto.seal(data.toString().toByteArray(Charsets.UTF_8), key)
        val frames = Wire.frame(bytes, link.maxChunkSize)
        link.queue.addLast(QueuedMessage(null, frames))
        pump(link)
    }

    private fun handleWatchWrite(link: DeviceLink, chunk: ByteArray) {
        if (!running || !link.subscribed || link.stalled) return
        val session = link.session ?: return
        val complete = link.writeReassembler.accept(chunk) ?: return
        val settings = settingsRepository.settings.value
        if (!settings.bridgeEnabled) return
        val key = keyFor(settings) ?: return
        val plain = Crypto.open(complete, key) ?: return
        val json = runCatching { JSONObject(String(plain, Charsets.UTF_8)) }.getOrNull() ?: return
        val command = session.accept(json) ?: return
        when (command.name) {
            "ready" -> {
                watchResponded(link)
                control(link, "ready")
                resumeHeld()
            }
            "ack" -> {
                val record = waiting[command.reference]
                if (record != null && record.policy.accepts(session)) {
                    waiting.remove(command.reference)
                    record.timer?.let { mainHandler.removeCallbacks(it) }
                    stateRepository.update { it.copy(lastReceiptAt = System.currentTimeMillis()) }
                    val detail = when {
                        record.policy.retried -> "재시도 후 워치 앱 수신 확인"
                        record.policy.resumed -> "재연결 후 워치 앱 수신 확인"
                        else -> "워치 앱 수신 확인"
                    }
                    log(record.message, true, detail)
                }
                watchResponded(link)
                resumeHeld()
            }
            else -> {
                watchResponded(link)
                resumeHeld()
                // Music has no network fallback. Never queue a command for a future player.
                val response = music.handle(command, settings.music)
                control(link, "music", response)
            }
        }
    }

    fun send(
        message: RelayMessage,
        logFailureOnNoWatch: Boolean = true,
        captured: AppSettings = settingsRepository.settings.value,
    ): SendResult {
        if (!running || !captured.bridgeEnabled) {
            if (logFailureOnNoWatch) log(message, false, "먼저 연결을 켜세요.")
            return SendResult(false, "연결 꺼짐")
        }
        val record = DeliveryRecord(message, captured)
        mainHandler.post {
            if (!running || !settingsRepository.settings.value.bridgeEnabled) return@post
            if (waiting.size >= MAX_QUEUE_PER_WATCH) {
                finish(waiting.values.first(), "대기열 가득 참", allowBackup = false)
            }
            waiting[message.id] = record
            enqueue(record)
        }
        return SendResult(true, "전송 대기")
    }

    private fun enqueue(record: DeliveryRecord) {
        val message = record.message
        val policy = record.policy
        val now = SystemClock.elapsedRealtime()
        val settings = settingsRepository.settings.value
        if (!policy.allowed(settings, now)) {
            finish(record, "전송 기한 만료 또는 설정 변경", allowBackup = false)
            return
        }
        val targets = links.values.filter {
            it.authorized && !it.stalled && it.problem != LinkIssue.SILENT && it.queue.size < MAX_QUEUE_PER_WATCH
        }
        if (targets.isEmpty()) {
            if (stateRepository.state.value.bluetoothEnabled && policy.hold(settings, now)) {
                scheduleCheck(record, policy.expires)
                updateConnectionState()
            } else {
                finish(record, if (links.values.any { it.authorized }) "워치 전송 불가" else "워치 미연결")
            }
            return
        }
        val key = keyFor(settings)
        if (key == null) {
            finish(record, "연결 코드 확인", allowBackup = false)
            return
        }
        policy.queued()
        scheduleCheck(record, policy.expires)
        for (link in targets) queueOnLink(record, link, key)
        targets.forEach { pump(it) }
        if (policy.resumed) updateConnectionState()
    }

    private fun queueOnLink(record: DeliveryRecord, link: DeviceLink, key: ByteArray) {
        val session = link.session ?: return
        val sealed = Crypto.seal(Wire.encodeMessage(record.message, session.challenge), key)
        // A lost final fragment could leave ciphertext buffered on the watch. End it first.
        val prefix = if (record.policy.retried) listOf(Wire.flushFrame()) else emptyList()
        link.queue.addLast(QueuedMessage(record, prefix + Wire.frame(sealed, link.maxChunkSize)))
    }

    private fun resumeHeld() {
        waiting.values.filter { it.policy.held }.forEach { record ->
            if (waiting[record.message.id] === record) enqueue(record)
        }
    }

    private fun scheduleCheck(record: DeliveryRecord, at: Long) {
        record.timer?.let { mainHandler.removeCallbacks(it) }
        val whenDue = minOf(at, record.policy.expires)
        val task = Runnable {
            if (waiting[record.message.id] === record) onReceiptDeadline(record)
        }
        record.timer = task
        mainHandler.postDelayed(task, (whenDue - SystemClock.elapsedRealtime()).coerceAtLeast(0L))
    }

    // Start the app-response timer AFTER the last GATT indication, not while another
    // notification's fragments are in front of this one. The absolute bound stays in force.
    private fun sentToBluetooth(record: DeliveryRecord) {
        if (waiting[record.message.id] !== record || record.sentCompletely) return
        record.sentCompletely = true
        val delay = record.policy.firstCheck
        if (delay != Long.MAX_VALUE) scheduleCheck(record, SystemClock.elapsedRealtime() + delay)
    }

    private fun onReceiptDeadline(record: DeliveryRecord) {
        val policy = record.policy
        val silent = links.values.firstOrNull { it.authorized && policy.unanswered(it.session, it.proof) }
        val now = SystemClock.elapsedRealtime()
        val settings = settingsRepository.settings.value
        if (silent != null && record.sentCompletely && !silent.stalled && silent.problem == null &&
            silent.queue.isEmpty() && policy.retry(silent.session, silent.proof, settings, now)) {
            // Same ID and same authenticated session only. The existing Watch app acknowledges
            // duplicates without displaying them again. Never replay after a disconnect.
            val key = keyFor(settings)
            if (key != null) {
                silent.problem = LinkIssue.RETRYING
                updateConnectionState()
                queueOnLink(record, silent, key)
                scheduleCheck(record, now + 5_500L)
                pump(silent)
                return
            }
        }
        // A busy queue, another receipt or music traffic can make an early retry inappropriate.
        // Still give the original response the normal 5.5 s window before reporting a failure.
        if (!record.graceGiven && record.sentCompletely && !policy.retried &&
            policy.firstCheck != Long.MAX_VALUE && now < policy.expires) {
            record.graceGiven = true
            scheduleCheck(record, now + 2_500L)
            return
        }
        val reason = when {
            policy.held -> "워치 미연결 · 15초 대기 만료"
            !policy.started -> "블루투스 전송 대기 시간 초과"
            !record.sentCompletely -> "블루투스 전송 미완료"
            policy.retried -> "재시도 후 워치 앱 응답 없음"
            else -> "워치 앱 수신 확인 없음"
        }
        finish(record, reason)
        if (silent != null && record.sentCompletely && silent.problem == null) markSilent(silent)
    }

    private fun finish(record: DeliveryRecord, reason: String, allowBackup: Boolean = true) {
        val message = record.message
        if (waiting[message.id] !== record) return
        waiting.remove(message.id)
        record.timer?.let { mainHandler.removeCallbacks(it) }
        if (record.policy.held) updateConnectionState()
        if (record.policy.retried) {
            links.values.filter { it.problem == LinkIssue.RETRYING && record.policy.unanswered(it.session, it.proof) }
                .forEach { markSilent(it) }
        }
        val current = settingsRepository.settings.value
        if (!allowBackup || !current.relayEnabled || !current.bridgeEnabled || !running) {
            log(message, false, reason)
            return
        }
        val wakeLock = powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WatchRelay:backup")
        wakeLock?.acquire(8500L)
        scope.launch {
            try {
                val live = settingsRepository.settings.value
                if (running && live.bridgeEnabled && live.relayEnabled && live.relayTopic == current.relayTopic) {
                    val result = BackupRelay.send(live, if (message.source == "test") "test" else message.kind)
                    log(message, false, result)
                }
            } finally {
                runCatching { wakeLock?.release() }
            }
        }
    }

    private fun log(message: RelayMessage, ok: Boolean, detail: String) {
        val type = when {
            message.source == "test" -> "테스트"
            message.kind == "ring" -> "수신 전화"
            message.kind == "missed" -> "부재중 전화"
            else -> "앱 알림"
        }
        logRepository.add(LogEntry(title = type, message = if (ok) detail else "",
            appLabel = null, ok = ok, detail = detail))
    }

    private fun keyFor(settings: AppSettings): ByteArray? {
        val normalized = Pairing.normalize(settings.pairingCode)
        if (normalized.length != Pairing.CODE_LENGTH) return null
        synchronized(keyLock) {
            val cached = cachedKey
            if (cachedCode == normalized && cached != null) return cached
            return try {
                Crypto.deriveKey(normalized).also {
                    cachedCode = normalized
                    cachedKey = it
                }
            } catch (_: Exception) {
                null
            }
        }
    }

    // ---------------------------------------------------------------- permissions

    private fun hasBluetoothPermissions(): Boolean {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            listOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)
        }
        return required.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
    }

    companion object {
        /** 128-bit UUIDs derived from ASCII "watchrelay". */
        val SERVICE_UUID: UUID = UUID.fromString("77617463-6872-656c-6179-000000005A01")
        val TX_UUID: UUID = UUID.fromString("77617463-6872-656c-6179-000000000002")
        val RX_UUID: UUID = UUID.fromString("77617463-6872-656c-6179-000000000003")
        val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        const val DEFAULT_MTU = 23
        const val MAX_QUEUE_PER_WATCH = 24
        const val INDICATION_TIMEOUT_MS = 4000L


        fun requiredRuntimePermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }

        fun hasAllRuntimePermissions(context: Context): Boolean =
            requiredRuntimePermissions().all {
                ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
            }
    }
}

/** Small helper to build the initial/stopped bridge state. */
object BridgeStateSnapshot {
    fun initial(bluetoothEnabled: Boolean) = com.mcnaveen.watchrelay.data.BridgeState(
        running = false,
        bluetoothEnabled = bluetoothEnabled,
        advertising = false,
        watchConnected = false,
        watchName = null,
        error = null,
    )
}
