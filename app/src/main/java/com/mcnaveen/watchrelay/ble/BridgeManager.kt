// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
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
        val queue: ArrayDeque<QueuedMessage> = ArrayDeque(),
        val writeReassembler: Wire.Reassembler = Wire.Reassembler(),
        var awaitingConfirm: Boolean = false,
        var generation: Int = 0,
        var timeout: Runnable? = null,
        /** Elapsed-realtime deadline while an unconfirmed indication is outstanding; 0 = responsive. */
        var stalledUntil: Long = 0L,
        /** A multi-frame alert was abandoned, so the watch may hold part of it. */
        var partialOnWatch: Boolean = false,
    ) {
        val authorized: Boolean get() = subscribed && session?.authenticated == true
        val stalled: Boolean get() = SystemClock.elapsedRealtime() < stalledUntil
        val maxChunkSize: Int get() = (mtu - 3).coerceIn(20, 512)
    }

    private class QueuedMessage(
        val record: DeliveryRecord?,
        val frames: List<ByteArray>,
        var index: Int = 0,
    )

    private class DeliveryRecord(val message: RelayMessage)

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

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            mainHandler.post {
                if (!running) return@post
                stateRepository.update { it.copy(advertising = true, error = null) }
            }
        }

        override fun onStartFailure(errorCode: Int) {
            mainHandler.post {
                if (!running) return@post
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

    private fun openGatt() {
        cleanupGatt()
        val adapter = adapter ?: return
        if (!adapter.isEnabled) return
        if (!hasBluetoothPermissions()) {
            stateRepository.update { it.copy(error = "근처 기기 권한이 필요합니다.") }
            return
        }
        try {
            val server = bluetoothManager?.openGattServer(context, serverCallback)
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
            adv.startAdvertising(settings, data, advertiseCallback)
        } catch (e: SecurityException) {
            stateRepository.update { it.copy(advertising = false, error = "근처 기기 권한을 확인하세요.") }
        } catch (e: Exception) {
            stateRepository.update { it.copy(advertising = false, error = e.message ?: "블루투스 광고를 시작하지 못했습니다.") }
        }
    }

    private fun cleanupGatt(keepError: Boolean = false) {
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (_: SecurityException) {
            stateRepository.update { it.copy(error = "근처 기기 권한을 확인하세요.") }
        } catch (_: Exception) {
        }
        advertiser = null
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
        waiting.values.toList().forEach { finish(it, "연결 해제", allowBackup = false) }
        if (!keepError) {
            stateRepository.update {
                it.copy(advertising = false, watchConnected = false, watchName = null, error = null)
            }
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

    private val serverCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            mainHandler.post {
                if (!running) return@post
                if (status == BluetoothGatt.GATT_SUCCESS) {
                    startAdvertising()
                } else {
                    stateRepository.update { it.copy(error = "블루투스 등록 실패 ($status)") }
                }
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            mainHandler.post {
                if (!running) return@post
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
                            cancelTimeout(link)
                            link.awaitingConfirm = false
                            link.queue.clear()
                        }
                        updateConnectionState()
                    }
                }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            mainHandler.post {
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
                if (descriptor.uuid == CCCD_UUID) {
                    val enable = value != null &&
                        (value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE) ||
                            value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE))
                    val link = links[deviceKey(device)] ?: DeviceLink(device, safeDeviceName(device)).also {
                        links[deviceKey(device)] = it
                    }
                    val changed = enable != link.subscribed
                    if (changed) {
                        link.writeReassembler.reset()
                        link.queue.clear()
                        link.session = if (enable) RelaySession() else null
                    }
                    link.subscribed = enable
                    link.stalledUntil = 0L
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
                val link = links[deviceKey(device)] ?: return@post
                if (!link.awaitingConfirm) {
                    // Late answer to an indication that already timed out: the watch is awake again.
                    link.stalledUntil = 0L
                    return@post
                }
                cancelTimeout(link)
                link.awaitingConfirm = false
                val current = link.queue.firstOrNull() ?: return@post
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    abandonQueue(link, "워치 전송 실패 ($status)")
                    return@post
                }
                if (current.index >= current.frames.lastIndex) {
                    link.queue.removeFirst()
                    pump(link)
                } else {
                    current.index++
                    pump(link)
                }
            }
        }
    }

    private fun pump(link: DeviceLink) {
        if (!link.subscribed || link.awaitingConfirm) return
        while (link.queue.firstOrNull()?.let { it.index == 0 && it.record != null &&
                waiting[it.record.message.id] !== it.record } == true) link.queue.removeFirst()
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
            abandonQueue(link, "블루투스 전송 실패 · 워치와의 거리를 확인하세요.")
            return
        }
        val timeout = Runnable {
            if (link.awaitingConfirm && link.generation == gen) {
                link.awaitingConfirm = false
                // Until the watch answers or drops, new alerts skip this link. Sending now would
                // also let the late answer be mistaken for the next alert's confirmation.
                link.stalledUntil = SystemClock.elapsedRealtime() + STALL_MS
                abandonQueue(link, "워치 응답 시간이 초과됐습니다.")
            }
        }
        link.timeout = timeout
        mainHandler.postDelayed(timeout, INDICATION_TIMEOUT_MS)
    }

    /** Gives up on everything queued for [link] and moves it to the fallback route. */
    private fun abandonQueue(link: DeviceLink, reason: String) {
        if (link.queue.firstOrNull()?.let { it.frames.size > 1 } == true) link.partialOnWatch = true
        val records = link.queue.mapNotNull { it.record }
        link.queue.clear()
        records.forEach { record ->
            if (links.values.none { other -> other.queue.any { it.record === record } }) finish(record, reason)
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

    private fun updateConnectionState() {
        val active = links.values.filter { it.authorized }
        val primary = active.lastOrNull()
        stateRepository.update {
            it.copy(watchConnected = active.isNotEmpty(), watchName = primary?.name)
        }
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
        val prefix = if (link.partialOnWatch) listOf(Wire.flushFrame()) else emptyList()
        link.partialOnWatch = false
        link.queue.addLast(QueuedMessage(null, prefix + frames))
        pump(link)
    }

    private fun handleWatchWrite(link: DeviceLink, chunk: ByteArray) {
        if (!running || !link.subscribed) return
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
                updateConnectionState()
                control(link, "ready")
            }
            "ack" -> {
                val record = waiting.remove(command.reference) ?: return
                log(record.message, true, "워치 앱 수신 확인")
            }
            else -> {
                // Music has no network fallback. Never queue a command for a future player.
                val response = music.handle(command, settings.music)
                control(link, "music", response)
            }
        }
    }

    fun send(message: RelayMessage, logFailureOnNoWatch: Boolean = true): SendResult {
        if (!running || !settingsRepository.settings.value.bridgeEnabled) {
            if (logFailureOnNoWatch) log(message, false, "먼저 연결을 켜세요.")
            return SendResult(false, "연결 꺼짐")
        }
        mainHandler.post {
            if (!running || !settingsRepository.settings.value.bridgeEnabled) return@post
            val record = DeliveryRecord(message)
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
        val targets = links.values.filter { it.authorized && !it.stalled && it.queue.size < MAX_QUEUE_PER_WATCH }
        if (targets.isEmpty()) {
            finish(record, "워치 연결 대기 중")
            return
        }
        val key = keyFor(settingsRepository.settings.value)
        if (key == null) {
            finish(record, "연결 코드 확인", allowBackup = false)
            return
        }
        for (link in targets) {
            val session = link.session ?: continue
            val sealed = Crypto.seal(Wire.encodeMessage(message, session.challenge), key)
            val prefix = if (link.partialOnWatch) listOf(Wire.flushFrame()) else emptyList()
            link.partialOnWatch = false
            link.queue.addLast(QueuedMessage(record, prefix + Wire.frame(sealed, link.maxChunkSize)))
        }
        targets.forEach { pump(it) }
        // GATT confirmation alone doesn't prove the watch app ran or decrypted anything.
        mainHandler.postDelayed({ finish(record, "워치 수신 확인 없음") },
            if (message.kind == "ring") 2600L else 5500L)
    }

    private fun finish(record: DeliveryRecord, reason: String, allowBackup: Boolean = true) {
        val message = record.message
        if (waiting.remove(message.id) !== record) return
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

        /** Just over the 30 s ATT transaction timeout, after which the stack drops a silent peer. */
        const val STALL_MS = 35_000L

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
