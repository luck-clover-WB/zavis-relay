// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
import Foundation
import CryptoKit

// Cross-language protocol check: uses the same vectors as Android's ProtocolTest.kt.
func hex(_ data: Data) -> String {
    data.map { String(format: "%02x", $0) }.joined()
}

func require(_ condition: @autoclosure () -> Bool, _ message: String) {
    if !condition() {
        print("FAIL: \(message)")
        exit(1)
    }
}

// 1. PBKDF2 vector (same as Kotlin Crypto.deriveKey("ABCD2345")).
let key = Pairing.deriveKey("ABCD2345")!
let keyData = key.withUnsafeBytes { Data($0) }
require(hex(keyData) == "4862c3b7a38d400dfd2d35fb6e22f5b67a0e4f0c5686edf14852d328634067ab", "derived key matches Kotlin vector")
require(Pairing.deriveKey("abcd-2345").map { hex($0.withUnsafeBytes { Data($0) }) } == hex(keyData), "pairing normalization")
require(Pairing.deriveKey("SHORT") == nil, "reject short code")

// 2. Sealed vector produced by Android Crypto.seal (fixed nonce, JSON payload).
let sealed = Data(base64Encoded: "AAECAwQFBgcICQoL9P4rdNAImbcNSkkoGDY6kljPM09eo1bw4of064w5uzhdmCYuyUG6QVMsyNJ52jpUmzSA5onV7kx1f2GV7yHERyCOXwGg2Qe6bY860nbr/+srEzUOi0QGgzDYmDv1KCToI7D/PQCzTQKNEQOABTu7B6dje7UNN6He4L6pdg==")!
let payload = RelayProtocol.decode(sealed: sealed, key: key)
require(payload?.id == "test-1", "id decrypts")
require(payload?.app == "WhatsApp", "app decrypts")
require(payload?.title == "WhatsApp", "title decrypts")
require(payload?.text == "Hi from Android", "text decrypts")
require(payload?.ts == 1700000000000, "timestamp decrypts")
require(payload?.pr == 3, "priority decrypts")

// 3. Wrong code must fail authentication (GCM tag).
let wrongKey = Pairing.deriveKey("ZZZZ9999")!
require(RelayProtocol.decode(sealed: sealed, key: wrongKey) == nil, "wrong pairing code rejected")

// 4. Chunk reassembly across several MTU sizes.
for chunkSize in [19, 63, 180, 511] {
    var reassembler = RelayProtocol.Reassembler()
    var offset = 0
    var complete: Data?
    while offset < sealed.count {
        let end = min(offset + chunkSize, sealed.count)
        var chunk = Data([end < sealed.count ? RelayProtocol.flagMore : RelayProtocol.flagLast])
        chunk.append(sealed[offset..<end])
        complete = reassembler.accept(chunk) ?? complete
        offset = end
    }
    require(complete == sealed, "reassembled blob for chunk size \(chunkSize)")
    let decoded = RelayProtocol.decode(sealed: complete!, key: key)
    require(decoded?.text == "Hi from Android", "payload decrypts after chunking at \(chunkSize)")
}

// 5. Formatting helpers.
require(Pairing.format("abcd2345") == "ABCD-2345", "format pairing code")


// Cross-check the real, encrypted Android frames, including Korean text and media responses.
// Pass an output directory containing android.txt. Only synthetic data is used.
let directory = URL(fileURLWithPath: CommandLine.arguments.count > 1 ? CommandLine.arguments[1] : "watchos/Tests/Fixtures")
let lines = try String(contentsOf: directory.appendingPathComponent("android.txt"), encoding: .utf8).split(separator: "\n")
require(lines.count == 2, "both Android fixtures present")
func unpack(_ row: Substring) -> Data {
    var reassembler = RelayProtocol.Reassembler()
    let packets = row.split(separator: ",").compactMap { frame -> Data? in
        guard let data = Data(base64Encoded: String(frame)) else { return nil }
        require(data.count <= 20, "MTU bound")
        return reassembler.accept(data)
    }
    require(packets.count == 1, "one sealed payload")
    return packets[0]
}
let session = "3caec9d2-a568-4572-80dc-4debcc0fb733"
let call = RelayProtocol.decode(sealed: unpack(lines[0]), key: key)
require(call?.kind == "ring" && call?.app == "전화" && call?.title == "수신 전화", "incoming call alert")
require(call?.session == session && call?.text == "테스트 발신자" && call?.id == "sample", "call response fields")
let bytes = RelayProtocol.open(sealed: unpack(lines[1]), key: key)!
let state = try JSONDecoder().decode(MusicState.self, from: bytes)
require(state.playing == true && state.volume == 40 && state.track == "예시 트랙", "Korean track metadata")
require(state.actions == ["next", "pause"] && state.target == "player", "player capabilities")
var link = LinkSession()
var rows: [String] = []
func sendCommand(_ type: String, _ reference: String = "") {
    guard let body = link.command(type, reference: reference) else { fatalError("invalid \(type)") }
    let frames = RelayProtocol.encodeControl(body, key: key, maxChunkSize: 20)
    require(frames.count > 1 && frames.allSatisfy { $0.count <= 20 }, "fragmented command")
    rows.append(frames.map { $0.base64EncodedString() }.joined(separator: ","))
}
require(link.command("play", reference: "player") == nil && !link.begin("invalid"), "no unauthenticated play")
require(link.begin(session) && !link.begin(UUID().uuidString), "one challenge per connection")
sendCommand("ready")
require(link.command("ready") == nil && !link.confirm(UUID().uuidString), "reject duplicate ready and stale session")
require(link.confirm(session) && !link.confirm(session), "one confirmation")
require(link.firstReceipt(call!.id) && !link.firstReceipt(call!.id), "deduplicated receipt")
sendCommand("ack", call!.id)
sendCommand("status")
require(link.command("next", reference: "player") == nil && !link.finish(2), "no concurrent command or stale response")
require(link.finish(state.reply) && link.pending == nil, "status reply accepted")
require(link.command("unknown") == nil && link.command("play") == nil, "unknown and unbound controls rejected")
for action in ["next","pause","play","prev","quieter","louder"] {
    sendCommand(action, state.target!)
    let expected = link.sequence
    require(link.finish(expected), "matched reply for \(action)")
}
var malformed = RelayProtocol.Reassembler()
require(malformed.accept(Data([1,1,2])) == nil && malformed.accept(Data([2,4])) == nil, "malformed frame discarded")
require(malformed.accept(Data([0,3])) == Data([3]), "recovery after malformed flag")
require(malformed.accept(Data(repeating: 0, count: 513)) == nil, "oversized frame discarded")
try rows.joined(separator: "\n").write(to: directory.appendingPathComponent("watch.txt"), atomically: true, encoding: .utf8)
print("PASS: Swift protocol vectors, Android call and music fixtures, \(rows.count) watchOS replies")
