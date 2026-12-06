import AppKit
import SwiftUI
import ReminderUpdate

/// The "Update available" window: what is new, the download's progress, and
/// what to do once it is ready. Closing it does not stop the download; the
/// quick menu item shows the percentage meanwhile.
struct UpdateView: View {
    @ObservedObject var updates: UpdateController
    var close: () -> Void = {}

    var body: some View {
        Group {
            if let offer = updates.offer {
                content(offer)
            } else {
                newest
            }
        }
        .padding(20)
        .frame(width: 460, alignment: .leading)
    }

    private func content(_ offer: UpdateOffer) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .center, spacing: 14) {
                icon
                VStack(alignment: .leading, spacing: 3) {
                    Text("Update available")
                        .font(.system(size: 15, weight: .semibold))
                    Text("Pauselet \(offer.version) is available. You have \(updates.currentVersion).")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }

            if !offer.notes.isEmpty {
                VStack(alignment: .leading, spacing: 6) {
                    Text("What's new")
                        .font(.system(size: 12, weight: .semibold))
                    ScrollView {
                        Text(Self.notes(offer.notes))
                            .font(.system(size: 12))
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(10)
                    }
                    .frame(height: 190)
                    .background(
                        RoundedRectangle(cornerRadius: 6)
                            .fill(Color(nsColor: .textBackgroundColor))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 6)
                            .strokeBorder(Color(nsColor: .separatorColor))
                    )
                }
            }

            status(offer)

            HStack(spacing: 8) {
                Link("Release page", destination: offer.releasePage)
                    .font(.system(size: 12))
                    .help(offer.releasePage.absoluteString)
                Spacer(minLength: 8)
                buttons
            }
        }
    }

    /// Shown when the window is open but the last check found nothing newer.
    private var newest: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .center, spacing: 14) {
                icon
                Text("Pauselet \(updates.currentVersion) is the newest version.")
                    .font(.system(size: 13))
                    .fixedSize(horizontal: false, vertical: true)
            }
            HStack {
                Spacer()
                Button("Close", action: close)
                    .keyboardShortcut(.defaultAction)
            }
        }
    }

    private var icon: some View {
        Group {
            if let image = NSImage(named: "AppIcon") ?? NSApp.applicationIconImage {
                Image(nsImage: image).resizable().interpolation(.high)
            } else {
                Image(systemName: "arrow.down.circle").resizable()
            }
        }
        .frame(width: 56, height: 56)
        .accessibilityHidden(true)
    }

    @ViewBuilder
    private func status(_ offer: UpdateOffer) -> some View {
        switch updates.phase {
        case .idle, .available:
            if offer.asset.size > 0 {
                Text("The download is \(Self.megabytes(offer.asset.size)).")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
        case .downloading(let received, let total):
            VStack(alignment: .leading, spacing: 6) {
                if total > 0 {
                    ProgressView(value: Double(received), total: Double(total))
                    Text("Downloading… \(Self.megabytes(received)) of \(Self.megabytes(total))")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                } else {
                    ProgressView()
                    Text("Downloading… \(Self.megabytes(received))")
                        .font(.system(size: 12))
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                }
            }
        case .verifying:
            HStack(spacing: 8) {
                ProgressView().controlSize(.small)
                Text("Checking the download…")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
            }
        case .ready:
            message(
                symbol: "checkmark.circle.fill", color: .green,
                text: "Downloaded and checked. It is selected in the Finder window. "
                    + "Quit Pauselet, then drag the new Pauselet to "
                    + "\(updates.installedFolderName), replacing the old copy, "
                    + "and open it again."
            )
        case .failed(let reason):
            message(
                symbol: "exclamationmark.triangle.fill", color: .orange,
                text: reason + " You can also download it from the release page."
            )
        }
    }

    private func message(symbol: String, color: Color, text: String) -> some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Image(systemName: symbol)
                .foregroundStyle(color)
                .accessibilityHidden(true)
            Text(text)
                .font(.system(size: 12))
                .fixedSize(horizontal: false, vertical: true)
        }
    }

    @ViewBuilder
    private var buttons: some View {
        switch updates.phase {
        case .idle, .available:
            Button("Close", action: close)
                .keyboardShortcut(.cancelAction)
            Button("Download Update") { updates.download() }
                .keyboardShortcut(.defaultAction)
        case .downloading:
            Button("Close", action: close)
            Button("Cancel Download") { updates.cancelDownload() }
                .keyboardShortcut(.cancelAction)
        case .verifying:
            Button("Close", action: close)
                .keyboardShortcut(.cancelAction)
        case .ready(let app):
            Button("Show in Finder") { updates.reveal(app) }
            Button("Quit Pauselet") { NSApp.terminate(nil) }
                .keyboardShortcut(.defaultAction)
        case .failed:
            Button("Close", action: close)
                .keyboardShortcut(.cancelAction)
            Button("Try Again") { updates.download() }
                .keyboardShortcut(.defaultAction)
        }
    }

    // MARK: - Formatting

    /// The release notes, rewrapped and with their inline Markdown (bold,
    /// italics, links) rendered. Release text is treated as text: only inline
    /// syntax is interpreted, so nothing in it can become anything but styled
    /// words and links.
    static func notes(_ markdown: String) -> AttributedString {
        let text = UpdateFeed.readable(markdown)
        let options = AttributedString.MarkdownParsingOptions(
            interpretedSyntax: .inlineOnlyPreservingWhitespace
        )
        return (try? AttributedString(markdown: text, options: options)) ?? AttributedString(text)
    }

    static func megabytes(_ bytes: Int64) -> String {
        String(format: "%.1f MB", Double(bytes) / 1_000_000)
    }
}

/// Owns the update window: one at a time, brought forward when asked again.
@MainActor
final class UpdateWindowPresenter {
    private let updates: UpdateController
    private var window: NSWindow?

    init(updates: UpdateController) {
        self.updates = updates
    }

    func show() {
        if let window {
            window.makeKeyAndOrderFront(nil)
            NSApp.activate(ignoringOtherApps: true)
            return
        }
        let window = NSWindow(
            contentRect: NSRect(x: 0, y: 0, width: 460, height: 420),
            styleMask: [.titled, .closable],
            backing: .buffered,
            defer: false
        )
        window.title = "Pauselet Update"
        window.isReleasedWhenClosed = false
        let hosting = NSHostingController(
            rootView: UpdateView(updates: updates) { [weak window] in window?.close() }
        )
        // The window follows the view's height as the state changes.
        hosting.sizingOptions = [.preferredContentSize]
        window.contentViewController = hosting
        window.center()
        self.window = window
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
    }
}
