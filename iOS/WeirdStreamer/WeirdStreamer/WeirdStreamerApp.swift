import SwiftUI
import SwiftData

/// Hands the background download session's events back to it when iOS wakes the app for them.
final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        Task { @MainActor in
            if identifier == MusicDownloads.sessionIdentifier { MusicDownloads.shared.backgroundCompletion = completionHandler }
            else { DownloadManager.shared.backgroundCompletion = completionHandler }
        }
    }
}

@main
struct WeirdStreamerApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    private let container: ModelContainer
    @State private var model: AppModel
    @Environment(\.scenePhase) private var scenePhase
    @State private var wasInBackground = false

    init() {
        HLSRelay.sweep() // transcode relays a closed (or killed) player left behind
        let container = LocalStore.makeContainer()
        self.container = container
        _model = State(initialValue: AppModel(context: container.mainContext))
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(model)
        }
        // Back from the background (not only Control Center or a call's banner): refresh what's shown.
        .onChange(of: scenePhase, initial: true) { _, phase in
            if phase == .active { Screensaver.shared.run(model) } else { Screensaver.shared.end() }
            if phase == .background { wasInBackground = true }
            else if phase == .active, wasInBackground {
                wasInBackground = false
                model.returnedFromBackground()
            }
        }
        .modelContainer(container)
    }
}
