// ZAVIS Relay · 2026-12-29 · new file for the WatchRelay fork · AGPL-3.0
import Foundation

struct MusicState: Decodable {
    let reply: Int
    let track: String?
    let artist: String?
    let player: String?
    let playing: Bool?
    let volume: Int?
    let actions: [String]?
    let target: String?
    let error: String?
}

/// Pure state machine for per-connection control traffic. All calls are serialized on main.
struct LinkSession {
    private(set) var id = ""
    private(set) var ready = false
    private(set) var sequence = 0
    private(set) var pending: Int?
    private var recent: [String] = []

    mutating func begin(_ challenge: String) -> Bool {
        guard id.isEmpty, UUID(uuidString: challenge) != nil else { return false }
        id = challenge
        return true
    }

    mutating func confirm(_ challenge: String) -> Bool {
        guard !id.isEmpty, id == challenge, !ready else { return false }
        ready = true
        return true
    }

    mutating func firstReceipt(_ messageId: String) -> Bool {
        guard ready, !messageId.isEmpty, !recent.contains(messageId) else { return false }
        recent.append(messageId)
        if recent.count > 128 { recent.removeFirst() }
        return true
    }

    mutating func command(_ type: String, reference: String = "") -> [String: Any]? {
        guard !id.isEmpty else { return nil }
        switch type {
        case "ready": guard !ready, sequence == 0 else { return nil }
        case "ack": guard ready, !reference.isEmpty else { return nil }
        case "status", "play", "pause", "next", "prev", "louder", "quieter":
            guard ready, pending == nil, type == "status" || !reference.isEmpty else { return nil }
            pending = sequence + 1
        default: return nil
        }
        sequence += 1
        return ["session": id, "type": type, "seq": sequence, "ref": reference]
    }

    mutating func finish(_ reply: Int) -> Bool {
        guard pending == reply else { return false }
        pending = nil
        return true
    }
}
