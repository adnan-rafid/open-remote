import SwiftUI

@main
struct OpenRemoteApp: App {
    @StateObject private var remote = Remote()
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            RemoteScreen()
                .environmentObject(remote)
                .preferredColorScheme(.dark)
                .onChange(of: phase) { p in
                    if p == .active { remote.connect() } else if p == .background { remote.rest() }
                }
                #if DEBUG
                .task { await Harness.runIfAsked() }
                #endif
        }
    }
}
