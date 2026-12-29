// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
import SwiftUI

struct ContentView: View {
    @EnvironmentObject private var model: WatchLinkModel
    @State private var page = 0

    var body: some View {
        Group {
            if model.hasValidCode {
                TabView(selection: $page) {
                    Inbox().tag(0)
                    Player(selected: page == 1).tag(1)
                    ConnectionSettings().tag(2)
                }
                .tabViewStyle(.page)
            } else {
                PairScreen().onAppear { page = 0 }
            }
        }
        .tint(.mint)
    }
}

private struct PairScreen: View {
    @EnvironmentObject private var model: WatchLinkModel
    @State private var code = ""
    var body: some View {
        ScrollView {
            VStack(spacing: 7) {
                Image(systemName: "applewatch")
                    .font(.title2).foregroundStyle(.mint)
                Text("ZAVIS Relay").font(.headline)
                Text("갤럭시 홈에서 ‘보기’를 누르고 연결 코드 8자리를 입력하세요.")
                    .font(.caption2).foregroundStyle(.secondary)
                TextField("ABCD2345", text: $code)
                    .autocorrectionDisabled()
                    .multilineTextAlignment(.center)
                    .font(.system(.body, design: .monospaced))
                    .onChange(of: code) { _, input in
                        let clean = String(Pairing.normalize(input).prefix(8))
                        if input != clean { code = clean }
                    }
                Button("연결하기") { _ = model.setPairingCode(code) }
                    .buttonStyle(.borderedProminent)
                    .disabled(code.count != Pairing.codeLength)
            }
            .multilineTextAlignment(.center)
        }
    }
}

private struct Inbox: View {
    @EnvironmentObject private var model: WatchLinkModel
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 7) {
                HStack {
                    Circle().fill(model.status.isConnected ? Color.mint : Color.orange)
                        .frame(width: 7, height: 7)
                    Text(model.status.label).font(.caption2.bold())
                }
                if let notice = model.backgroundNotice {
                    Text(notice).font(.caption2).foregroundStyle(.orange)
                }
                if model.notificationsOff {
                    Text("워치 설정에서 알림을 허용하세요.").font(.caption2).foregroundStyle(.orange)
                }
                if !model.status.isConnected {
                    Button("재연결") { model.reconnect() }.font(.caption)
                }
                if model.items.isEmpty {
                    Text("새 알림을 기다려요").font(.headline)
                    Text("왼쪽으로 밀어 음악 제어와 설정을 확인하세요.")
                        .font(.caption2).foregroundStyle(.secondary)
                }
                ForEach(model.items) { item in
                    VStack(alignment: .leading, spacing: 4) {
                        HStack {
                            Image(systemName: item.kind == "ring" ? "phone.fill" :
                                    item.kind == "missed" ? "phone.down.fill" : "bell.fill")
                            Text(item.app).lineLimit(1)
                            Spacer(minLength: 1)
                            Text(Date(timeIntervalSince1970: item.ts / 1000), style: .time)
                        }
                        .font(.caption2).foregroundStyle(item.kind == "missed" ? Color.orange : Color.mint)
                        if item.title != item.app {
                            Text(item.displayTitle).font(.caption.bold()).lineLimit(2)
                        }
                        Text(item.text).font(.caption).fixedSize(horizontal: false, vertical: true)
                    }
                    .padding(9).frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color.white.opacity(0.10), in: RoundedRectangle(cornerRadius: 13))
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 22)
        }
    }
}

private struct Player: View {
    @EnvironmentObject private var model: WatchLinkModel
    @Environment(\.scenePhase) private var scenePhase
    let selected: Bool
    private var visible: Bool { selected && scenePhase == .active && model.status.isConnected }
    private var playing: Bool { model.music?.playing == true }

    var body: some View {
        ScrollView {
            VStack(spacing: 6) {
                Label("갤럭시 음악", systemImage: "music.note")
                    .foregroundStyle(.mint).font(.caption2.bold())
                if !model.status.isConnected {
                    Text("연결 후 사용할 수 있어요.").font(.caption)
                    Button("재연결") { model.reconnect() }
                } else if let state = model.music, state.error == nil {
                    Text(state.track ?? "제목 없음").lineLimit(2).font(.headline)
                    Text([state.artist, state.player].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · "))
                        .font(.caption2).lineLimit(1).foregroundStyle(.secondary)
                    HStack(spacing: 4) {
                        control("prev", "backward.end.fill", "이전 곡")
                        control(playing ? "pause" : "play", playing ? "pause.fill" : "play.fill",
                                playing ? "일시정지" : "재생", primary: true)
                        control("next", "forward.end.fill", "다음 곡")
                    }
                    HStack {
                        control("quieter", "speaker.wave.1.fill", "음량 줄이기")
                        if let volume = state.volume, volume >= 0 {
                            Text("\(volume)%").font(.caption2.monospacedDigit())
                        }
                        control("louder", "speaker.wave.3.fill", "음량 높이기")
                    }
                } else if model.musicNotice == nil {
                    ProgressView()
                }
                if let notice = model.musicNotice {
                    Text(notice).font(.caption2).foregroundStyle(.orange)
                }
                if model.status.isConnected {
                    Button("새로고침") { model.musicCommand("status") }
                        .font(.caption2).disabled(model.musicBusy)
                }
            }.multilineTextAlignment(.center).padding(.bottom, 18)
        }
        // Refresh only while this page is actually in use. No background polling.
        .onChange(of: visible, initial: true) { _, value in model.setPlayerVisible(value) }
        .onDisappear { model.setPlayerVisible(false) }
        .task(id: visible) {
            guard visible else { return }
            while !Task.isCancelled {
                model.musicCommand("status")
                do { try await Task.sleep(nanoseconds: 3_000_000_000) } catch { return }
            }
        }
    }

    private func control(_ name: String, _ symbol: String, _ label: String, primary: Bool = false) -> some View {
        Button {
            model.musicCommand(name)
        } label: {
            Image(systemName: symbol)
                .font(primary ? .title3 : .body)
                .foregroundStyle(primary ? Color.black : Color.white)
                .frame(width: primary ? 48 : 42, height: primary ? 48 : 42)
                .background(primary ? Color.mint : Color.white.opacity(0.16), in: Circle())
        }
        .buttonStyle(.plain).accessibilityLabel(Text(label))
        .disabled(!model.status.isConnected || model.musicBusy || model.music?.actions?.contains(name) != true)
    }
}

private struct ConnectionSettings: View {
    @EnvironmentObject private var model: WatchLinkModel
    @State private var confirming = false
    var body: some View {
        ScrollView {
            VStack(spacing: 8) {
                Text("연결 설정").font(.headline)
                Text("워치 앱을 닫으면 일부 알림이 누락될 수 있어요. 필요하면 갤럭시에서 보조 알림을 켜세요.")
                    .font(.caption2).foregroundStyle(.secondary)
                Button("재연결") { model.reconnect() }
                Button("기록 지우기") { model.clearHistory() }
                Button("코드 다시 입력", role: .destructive) { confirming = true }
            }.font(.caption).padding(.bottom, 16)
        }
        .confirmationDialog("기록과 연결 코드를 지울까요?", isPresented: $confirming, titleVisibility: .visible) {
            Button("코드 지우기", role: .destructive) { model.forgetPhone() }
            Button("취소", role: .cancel) {}
        }
    }
}
