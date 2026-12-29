// ZAVIS Relay · 2026-12-29 · modified from WatchRelay · AGPL-3.0
import SwiftUI
import WatchKit

@main
struct WatchRelayApp: App {
    @WKApplicationDelegateAdaptor(WatchAppDelegate.self) private var appDelegate
    @StateObject private var model = WatchLinkModel.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ContentView()
                .environmentObject(model)
                .onAppear {
                    model.requestNotificationPermission()
                    model.userDidOpenApp()
                }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active { model.userDidOpenApp() }
                }
        }
        .backgroundTask(.bluetoothAlert) {
            await MainActor.run { WatchLinkModel.shared.activate() }
        }
    }
}
