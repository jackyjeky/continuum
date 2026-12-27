import AppIntents
import Foundation
import UIKit

public enum PCQuickAction: String, AppEnum {
    case playPause
    case next
    case previous
    case volumeUp
    case volumeDown
    case mute
    case lock
    case sleep

    public static var typeDisplayRepresentation = TypeDisplayRepresentation(name: "PC Action")

    public static var caseDisplayRepresentations: [PCQuickAction: DisplayRepresentation] = [
        .playPause: "Play / Pause",
        .next: "Next Track",
        .previous: "Previous Track",
        .volumeUp: "Volume Up",
        .volumeDown: "Volume Down",
        .mute: "Mute Audio",
        .lock: "Lock Windows PC",
        .sleep: "Sleep Windows PC",
    ]
}

public struct OpenURLOnWindowsIntent: AppIntent {
    public static var title: LocalizedStringResource = "Open URL on Windows"
    public static var description = IntentDescription("Opens a web link in the default browser on your paired Windows PC over local Wi-Fi.")
    public static var openAppWhenRun: Bool = false

    @Parameter(title: "URL")
    public var url: URL

    public init() {}

    public func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let pc = SharedStore.shared.pairedPC else {
            return .result(dialog: "Pair your iPhone with Continuum on Windows first.")
        }
        try await ContinuumHTTPClient.shared.openURLOnWindows(url, to: pc)
        return .result(dialog: "Opened \(url.host ?? "link") on \(pc.pcName).")
    }
}

public struct SendClipboardToWindowsIntent: AppIntent {
    public static var title: LocalizedStringResource = "Send Clipboard to Windows"
    public static var description = IntentDescription("Sends your current iPhone clipboard (text or image) straight to your Windows PC.")
    public static var openAppWhenRun: Bool = false

    public init() {}

    public func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let pc = SharedStore.shared.pairedPC else {
            return .result(dialog: "Pair your iPhone with Continuum on Windows first.")
        }
        let pb = UIPasteboard.general
        let payload: ClipboardPayload
        if let text = pb.string, !text.isEmpty {
            payload = ClipboardPayload(
                kind: "text",
                text: text,
                mimeType: "text/plain",
                sourceDevice: SharedStore.shared.deviceDisplayName
            )
        } else if let img = pb.image, let png = img.pngData() {
            payload = ClipboardPayload(
                kind: "image",
                imageBase64: png.base64EncodedString(),
                mimeType: "image/png",
                sourceDevice: SharedStore.shared.deviceDisplayName
            )
        } else {
            return .result(dialog: "Your iPhone clipboard is empty.")
        }

        try await ContinuumHTTPClient.shared.pushClipboard(payload, to: pc)
        return .result(dialog: "Clipboard synced to \(pc.pcName).")
    }
}

public struct TriggerPCActionIntent: AppIntent {
    public static var title: LocalizedStringResource = "Control Windows PC"
    public static var description = IntentDescription("Triggers playback, volume, lock, or sleep on your paired Windows PC.")
    public static var openAppWhenRun: Bool = false

    @Parameter(title: "Action")
    public var action: PCQuickAction

    public init() {}

    public func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let pc = SharedStore.shared.pairedPC else {
            return .result(dialog: "Pair your iPhone with Continuum on Windows first.")
        }
        try await ContinuumHTTPClient.shared.sendRemoteAction(action.rawValue, to: pc)
        return .result(dialog: "Sent \(action.rawValue) to \(pc.pcName).")
    }
}

public struct ContinuumShortcutsProvider: AppShortcutsProvider {
    public static var appShortcuts: [AppShortcut] {
        AppShortcut(
            intent: OpenURLOnWindowsIntent(),
            phrases: [
                "Open URL on Windows with \(.applicationName)",
                "Hand off link using \(.applicationName)",
            ],
            shortTitle: "Open on Windows",
            systemImageName: "arrow.up.forward.app"
        )
        AppShortcut(
            intent: SendClipboardToWindowsIntent(),
            phrases: [
                "Send clipboard to Windows with \(.applicationName)",
                "Sync clipboard using \(.applicationName)",
            ],
            shortTitle: "Send Clipboard",
            systemImageName: "doc.on.clipboard"
        )
        AppShortcut(
            intent: TriggerPCActionIntent(),
            phrases: [
                "Control my PC with \(.applicationName)",
            ],
            shortTitle: "Control PC",
            systemImageName: "playpause.fill"
        )
    }
}
