import SwiftUI

@main
struct ContinuumApp: App {
    @StateObject private var session = ContinuumSessionManager()
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            RootTabView()
                .environmentObject(session)
                .tint(ContinuumTheme.systemBlue)
                .onChange(of: scenePhase) { newPhase in
                    session.handleScenePhase(newPhase)
                }
        }
    }
}
