// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
import Foundation
import Combine
import CoreBluetooth
import WatchKit
import UserNotifications
import CryptoKit

enum LinkStatus: Equatable {
    case noCode
    case bluetoothOff
    case unauthorized
    case unsupported
    case idle
    case searching
    case connecting
    case connected
    case error(String)

    var label: String {
        switch self {
        case .noCode: return "연결 코드 입력"
        case .bluetoothOff: return "블루투스 꺼짐"
        case .unauthorized: return "블루투스 권한 확인"
        case .unsupported: return "블루투스 미지원"
        case .idle: return "연결 대기"
        case .searching: return "갤럭시 찾는 중…"
        case .connecting: return "코드 확인 중…"
        case .connected: return "갤럭시 연결됨"
        case .error(let message): return message
        }
    }

    var isConnected: Bool {
        if case .connected = self { return true }
        return false
    }
}

/// BLE central side of the native bridge. Scans for the Android phone's GATT
/// service, subscribes to indications on the TX characteristic, reassembles and
/// decrypts each alert, then shows it on the watch with a haptic + notification.
final class WatchLinkModel: NSObject, ObservableObject {
    // Must match BridgeManager.kt on Android.
    static let shared = WatchLinkModel()
    static let serviceUUID = CBUUID(string: "77617463-6872-656c-6179-000000005A01")
    static let txUUID = CBUUID(string: "77617463-6872-656c-6179-000000000002")
    static let rxUUID = CBUUID(string: "77617463-6872-656c-6179-000000000003")

    private static let codeDefaultsKey = "watchrelay.pairing_code"
    private static let maxHistory = 30

    @Published private(set) var status: LinkStatus = .idle
    @Published private(set) var pairingCode: String = ""
    @Published private(set) var items: [RelayPayload] = []
    @Published private(set) var music: MusicState?
    @Published private(set) var musicBusy = false
    @Published private(set) var musicNotice: String?
    @Published private(set) var notificationsOff = false
    @Published private(set) var backgroundNotice: String?
    private var requestedAction: String?
    private var playerVisible = false
    private var link = LinkSession()
    private var writeTimeout: DispatchWorkItem?

    private var central: CBCentralManager?
    private var peripheral: CBPeripheral?
    /// Dropped phone with an open-ended connect request. Core Bluetooth holds this
    /// request without a timer, so it does not depend on the app being on screen.
    private var pendingReconnect: CBPeripheral?
    private var txCharacteristic: CBCharacteristic?
    private var rxCharacteristic: CBCharacteristic?
    private var pendingWrites: [Data] = []
    private var writing = false
    private var reassembler = RelayProtocol.Reassembler()
    private var key: SymmetricKey?
    private var wantsScanning = false
    private var rescanWork: DispatchWorkItem?
    private var connectTimeout: DispatchWorkItem?

    override init() {
        super.init()
        pairingCode = UserDefaults.standard.string(forKey: Self.codeDefaultsKey) ?? ""
        UserDefaults.standard.removeObject(forKey: "watchrelay.history")
        central = CBCentralManager(delegate: self, queue: .main)
    }

    var hasValidCode: Bool {
        Pairing.normalize(pairingCode).count == Pairing.codeLength
    }

    // MARK: - Lifecycle

    /// Called when the app becomes active. Re-derives the key if needed and starts scanning.
    func activate() {
        guard hasValidCode else {
            status = .noCode
            return
        }
        if key == nil { ensureKey() }
        UNUserNotificationCenter.current().getNotificationSettings { [weak self] settings in
            DispatchQueue.main.async { self?.notificationsOff = settings.authorizationStatus == .denied }
        }
        guard let central else { return }
        switch central.state {
        case .poweredOn:
            if peripheral == nil || !status.isConnected {
                startScanning()
            }
        case .poweredOff:
            status = .bluetoothOff
        case .unauthorized:
            status = .unauthorized
        case .unsupported:
            status = .unsupported
        default:
            break
        }
    }

    func userDidOpenApp() {
        // Only actual foreground interaction resets Apple's background alert budget.
        backgroundNotice = nil
        activate()
    }

    func setPlayerVisible(_ visible: Bool) {
        playerVisible = visible
    }

    func requestNotificationPermission() {
        UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound]) { [weak self] granted, _ in
            DispatchQueue.main.async { self?.notificationsOff = !granted }
        }
    }

    /// Saves a new pairing code (normalized), clears the cached key, and reconnects.
    @discardableResult
    func setPairingCode(_ raw: String) -> Bool {
        let normalized = Pairing.normalize(raw)
        guard normalized.count == Pairing.codeLength else { return false }
        if normalized != pairingCode { clearHistory() }
        pairingCode = normalized
        UserDefaults.standard.set(normalized, forKey: Self.codeDefaultsKey)
        key = nil
        ensureKey()
        reconnect()
        return true
    }

    func reconnect() {
        rescanWork?.cancel()
        rescanWork = nil
        connectTimeout?.cancel()
        connectTimeout = nil
        if let central, let peripheral {
            central.cancelPeripheralConnection(peripheral)
        }
        cancelPendingReconnect()
        cleanupConnection()
        if hasValidCode {
            startScanning()
        } else {
            status = .noCode
        }
    }

    func clearHistory() {
        items = []
        UNUserNotificationCenter.current().removeAllDeliveredNotifications()
    }

    // MARK: - Key handling

    private func ensureKey() {
        guard let derived = Pairing.deriveKey(pairingCode) else {
            key = nil
            return
        }
        key = derived
    }

    // MARK: - Scanning / connecting

    private func startScanning() {
        guard let central, central.state == .poweredOn else { return }
        if peripheral != nil { return }
        wantsScanning = true
        rescanWork?.cancel()
        rescanWork = nil
        if !central.isScanning {
            central.scanForPeripherals(
                withServices: [Self.serviceUUID],
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: false]
            )
        }
        status = .searching
        scheduleRescanRetry()
    }

    private func scheduleRescanRetry() {
        rescanWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.wantsScanning, self.peripheral == nil else { return }
            self.startScanning()
        }
        rescanWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + 5, execute: work)
    }

    private func cancelPendingReconnect() {
        guard let pending = pendingReconnect else { return }
        pendingReconnect = nil
        central?.cancelPeripheralConnection(pending)
    }

    /// Core Bluetooth invalidates every peripheral when the radio goes away.
    private func dropInvalidatedPeripherals() {
        connectTimeout?.cancel()
        connectTimeout = nil
        pendingReconnect = nil
        cleanupConnection()
    }

    private func cleanupConnection() {
        if let central {
            central.stopScan()
        }
        peripheral?.delegate = nil
        peripheral = nil
        txCharacteristic = nil
        rxCharacteristic = nil
        pendingWrites = []
        writing = false
        writeTimeout?.cancel()
        writeTimeout = nil
        link = LinkSession()
        music = nil
        musicBusy = false
        musicNotice = nil
        requestedAction = nil
        wantsScanning = false
        reassembler.reset()
        if hasValidCode {
            status = .idle
        }
    }

    private func scheduleReconnect(after delay: TimeInterval = 2) {
        guard hasValidCode else { return }
        rescanWork?.cancel()
        let work = DispatchWorkItem { [weak self] in
            guard let self, self.peripheral == nil else { return }
            self.startScanning()
        }
        rescanWork = work
        DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
    }

    // MARK: - Receiving

    private func handleChunk(_ data: Data) {
        guard let complete = reassembler.accept(data), let key else { return }
        guard let body = RelayProtocol.open(sealed: complete, key: key),
              let header = try? JSONDecoder().decode(Header.self, from: body)
        else {
            if !link.ready && !complete.isEmpty { status = .error("갤럭시와 코드를 맞춰 주세요") }
            return
        }
        switch header.kind {
        case "hello":
            guard link.begin(header.session) else { return }
            send("ready")
        case "ready":
            guard link.confirm(header.session) else { return }
            connectTimeout?.cancel()
            connectTimeout = nil
            status = .connected
        case "music":
            guard link.ready, link.id == header.session,
                  let state = try? JSONDecoder().decode(MusicState.self, from: body),
                  link.finish(state.reply) else { return }
            musicBusy = false
            music = state
            musicNotice = state.error
            let action = requestedAction
            requestedAction = nil
            // MediaSession dispatch can be asynchronous. Read back the updated state once.
            if let action, action != "status", state.error == nil {
                let currentSession = link.id
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.45) { [weak self] in
                    guard let self, self.playerVisible, self.link.id == currentSession,
                          self.requestedAction == nil else { return }
                    self.musicCommand("status")
                }
            }
        case "alert", "ring", "missed":
            guard link.ready, link.id == header.session,
                  let payload = try? JSONDecoder().decode(RelayPayload.self, from: body),
                  payload.v == 1 else { return }
            if link.firstReceipt(payload.id) {
                items.insert(payload, at: 0)
                items = Array(items.prefix(Self.maxHistory))
                postLocalNotification(for: payload)
            }
            send("ack", reference: payload.id)
        default: break
        }
    }

    private struct Header: Decodable {
        let kind: String
        let session: String
    }

    func musicCommand(_ action: String) {
        guard link.ready, !musicBusy else { return }
        if action != "status" {
            guard music?.actions?.contains(action) == true else { return }
        }
        let ref = action == "status" ? "" : music?.target ?? ""
        guard send(action, reference: ref), let seq = link.pending else { return }
        musicBusy = true
        requestedAction = action
        musicNotice = nil
        let session = link.id
        DispatchQueue.main.asyncAfter(deadline: .now() + 4) { [weak self] in
            guard let self, self.link.id == session, self.link.finish(seq) else { return }
            self.musicBusy = false
            self.requestedAction = nil
            self.music = nil
            self.musicNotice = "응답 없음 · 재생 상태를 확인하세요"
        }
    }

    @discardableResult
    private func send(_ type: String, reference: String = "") -> Bool {
        guard let peripheral, let rx = rxCharacteristic,
              rx.properties.contains(.write), let key else { return false }
        if pendingWrites.count >= 96 {
            reconnect()
            return false
        }
        guard let command = link.command(type, reference: reference) else { return false }
        // Keep request writes within one ATT packet. Long prepared writes aren't used.
        let limit = min(180, peripheral.maximumWriteValueLength(for: .withResponse),
                        peripheral.maximumWriteValueLength(for: .withoutResponse))
        guard limit >= 2 else { reconnect(); return false }
        let frames = RelayProtocol.encodeControl(command, key: key, maxChunkSize: limit)
        guard !frames.isEmpty else { reconnect(); return false }
        pendingWrites.append(contentsOf: frames)
        writeNextChunk()
        return true
    }

    private func writeNextChunk() {
        guard !writing, let peripheral, let rx = rxCharacteristic, let data = pendingWrites.first else { return }
        writing = true
        peripheral.writeValue(data, for: rx, type: .withResponse)
        writeTimeout?.cancel()
        let timer = DispatchWorkItem { [weak self] in
            guard let self, self.writing else { return }
            self.reconnect()
        }
        writeTimeout = timer
        DispatchQueue.main.asyncAfter(deadline: .now() + 4, execute: timer)
    }

    private func postLocalNotification(for payload: RelayPayload) {
        let content = UNMutableNotificationContent()
        content.title = payload.title.isEmpty ? payload.app : payload.title
        if !payload.app.isEmpty, payload.app != content.title { content.subtitle = payload.app }
        content.body = payload.text
        content.sound = .default
        let request = UNNotificationRequest(
            identifier: "watchrelay-\(payload.id)", content: content, trigger: nil
        )
        UNUserNotificationCenter.current().add(request) { error in
            if error != nil {
                DispatchQueue.main.async { self.notificationsOff = true }
            }
        }
    }

    func forgetPhone() {
        pairingCode = ""
        UserDefaults.standard.removeObject(forKey: Self.codeDefaultsKey)
        key = nil
        clearHistory()
        reconnect()
    }
}

// MARK: - CBCentralManagerDelegate

extension WatchLinkModel: CBCentralManagerDelegate {
    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { return }
            if central.state != .poweredOn {
                self.dropInvalidatedPeripherals()
            }
            switch central.state {
            case .poweredOn:
                if self.hasValidCode {
                    self.ensureKey()
                    if self.peripheral == nil {
                        self.startScanning()
                    }
                } else {
                    self.status = .noCode
                }
            case .poweredOff:
                self.status = .bluetoothOff
            case .unauthorized:
                self.status = .unauthorized
            case .unsupported:
                self.status = .unsupported
            default:
                self.status = .idle
            }
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard self.peripheral == nil, hasValidCode, wantsScanning else { return }
        central.stopScan()
        if pendingReconnect === peripheral {
            pendingReconnect = nil
        } else {
            // The phone rotated its Bluetooth address, so the old request cannot complete.
            cancelPendingReconnect()
        }
        self.peripheral = peripheral
        peripheral.delegate = self
        status = .connecting
        central.connect(peripheral, options: nil)

        connectTimeout?.cancel()
        let timeout = DispatchWorkItem { [weak self] in
            guard let self, self.peripheral === peripheral, self.status == .connecting else { return }
            central.cancelPeripheralConnection(peripheral)
            self.peripheral = nil
            self.status = .searching
            self.scheduleReconnect(after: 1)
        }
        connectTimeout = timeout
        DispatchQueue.main.asyncAfter(deadline: .now() + 8, execute: timeout)
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        if pendingReconnect === peripheral {
            pendingReconnect = nil
            central.stopScan()
            rescanWork?.cancel()
            rescanWork = nil
            self.peripheral = peripheral
            peripheral.delegate = self
        }
        guard self.peripheral === peripheral else {
            central.cancelPeripheralConnection(peripheral)
            return
        }
        connectTimeout?.cancel()
        let handshake = DispatchWorkItem { [weak self] in
            guard let self, self.peripheral === peripheral, !self.link.ready else { return }
            self.status = .error("코드 확인 후 재연결하세요")
        }
        connectTimeout = handshake
        DispatchQueue.main.asyncAfter(deadline: .now() + 12, execute: handshake)
        status = .connecting
        peripheral.discoverServices([Self.serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        if pendingReconnect === peripheral {
            pendingReconnect = nil
        } else if self.peripheral === peripheral {
            connectTimeout?.cancel()
            connectTimeout = nil
            self.peripheral = nil
        } else {
            return
        }
        status = .searching
        scheduleReconnect(after: 1)
    }

    func centralManager(
        _ central: CBCentralManager,
        didDisconnectPeripheral peripheral: CBPeripheral,
        error: Error?
    ) {
        // Late callback for a connection we already cancelled or replaced.
        guard self.peripheral === peripheral else { return }
        connectTimeout?.cancel()
        connectTimeout = nil
        cleanupConnection()
        if hasValidCode {
            // Ask for the reconnect now, while this callback has runtime. A delayed
            // scan alone never runs if watchOS suspends the app first. The scan still
            // covers a phone that comes back with a new Bluetooth address.
            pendingReconnect = peripheral
            central.connect(peripheral, options: nil)
            startScanning()
        } else {
            status = .noCode
        }
    }
}

// MARK: - CBPeripheralDelegate

extension WatchLinkModel: CBPeripheralDelegate {
    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard self.peripheral === peripheral else { return }
        guard error == nil,
              let service = peripheral.services?.first(where: { $0.uuid == Self.serviceUUID })
        else {
            reconnect()
            return
        }
        peripheral.discoverCharacteristics([Self.txUUID, Self.rxUUID], for: service)
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didDiscoverCharacteristicsFor service: CBService,
        error: Error?
    ) {
        guard self.peripheral === peripheral else { return }
        guard error == nil,
              let tx = service.characteristics?.first(where: { $0.uuid == Self.txUUID }),
              let rx = service.characteristics?.first(where: { $0.uuid == Self.rxUUID }),
              rx.properties.contains(.write)
        else {
            reconnect()
            return
        }
        txCharacteristic = tx
        rxCharacteristic = rx
        reassembler.reset()
        peripheral.setNotifyValue(true, for: tx)
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didUpdateNotificationStateFor characteristic: CBCharacteristic,
        error: Error?
    ) {
        guard self.peripheral === peripheral, characteristic == txCharacteristic else { return }
        if error != nil || !characteristic.isNotifying { reconnect() }
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didUpdateValueFor characteristic: CBCharacteristic,
        error: Error?
    ) {
        guard self.peripheral === peripheral, characteristic == txCharacteristic else { return }
        if let error {
            if let code = (error as? CBError)?.code {
                switch code {
                case .leGattNearBackgroundNotificationLimit:
                    backgroundNotice = "백그라운드 알림이 곧 제한됩니다. 앱을 다시 열어 주세요."
                case .leGattExceededBackgroundNotificationLimit:
                    backgroundNotice = "알림이 제한됐습니다. 앱을 열어 재연결하세요."
                default: break
                }
            }
            // Don't reuse a stale characteristic value if Core Bluetooth supplied an error.
            reassembler.reset()
            return
        }
        if let value = characteristic.value { handleChunk(value) }
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didWriteValueFor characteristic: CBCharacteristic,
        error: Error?
    ) {
        guard self.peripheral === peripheral, characteristic == rxCharacteristic else { return }
        writeTimeout?.cancel()
        writeTimeout = nil
        writing = false
        if error != nil { reconnect(); return }
        if !pendingWrites.isEmpty {
            pendingWrites.removeFirst()
        }
        writeNextChunk()
    }
}
