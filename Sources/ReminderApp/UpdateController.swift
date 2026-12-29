import AppKit
import os
import ReminderUpdate

/// Finds a newer Pauselet on GitHub, downloads it, checks it, and shows it in
/// Finder for the person to drag into Applications.
///
/// The app never replaces itself: no helper process, no privileges, nothing to
/// go wrong halfway. It only exists in the direct-download build. The App
/// Store build is updated by the store, whose rules forbid an app fetching
/// its own updates; it has no `PauseletUpdateFeed` key in its Info.plist
/// (only `build_app.sh` writes one), so `makeIfEnabled` returns nil there and
/// the menu item, the window and every request go with it.
@MainActor
final class UpdateController: ObservableObject {
    enum Phase: Equatable {
        /// Nothing on offer, or not checked yet.
        case idle
        /// A newer release is known; nothing has been downloaded.
        case available
        case downloading(received: Int64, total: Int64)
        /// Unzipping and checking the signature.
        case verifying
        /// The checked copy is waiting in Finder.
        case ready(app: URL)
        /// One sentence saying what went wrong.
        case failed(String)
    }

    @Published private(set) var offer: UpdateOffer?
    @Published private(set) var phase: Phase = .idle

    let currentVersion: String
    private let feed: URL
    /// The real feed. A test feed may serve local files; it still has to pass
    /// the checksum and the signature check.
    private let strict: Bool
    /// `PAUSELET_UPDATE_OPEN=0` does everything except open Finder, for tests.
    private let opensResult: Bool
    /// `~/Library/Application Support/Pauselet/Updates`. Not ~/Downloads:
    /// writing there makes macOS ask the person for permission first.
    let folder: URL
    private var timers: [Timer] = []
    private var checking = false
    private var downloadTask: Task<Void, Never>?
    private let log = Logger(subsystem: "com.pauselet.pauselet", category: "update")

    /// Opens the update window; set by the status bar controller.
    var showWindow: (() -> Void)?

    init(currentVersion: String, feed: URL, strict: Bool, opensResult: Bool, folder: URL) {
        self.currentVersion = currentVersion
        self.feed = feed
        self.strict = strict
        self.opensResult = opensResult
        self.folder = folder
    }

    /// Whether this build has the update check at all (the direct-download
    /// build does; the App Store build does not), whether or not it is
    /// turned off.
    static var isOfferedInThisBuild: Bool {
        Bundle.main.object(forInfoDictionaryKey: "PauseletUpdateFeed") is String
    }

    /// The controller for this build, or nil when updates come from elsewhere
    /// or the person turned the check off.
    ///
    /// Off switches: `defaults write com.pauselet.pauselet CheckForUpdates -bool false`,
    /// or the environment variable `PAUSELET_UPDATE_FEED=off`. That variable
    /// can also name a feed file or URL to read instead of GitHub's, for testing.
    static func makeIfEnabled(
        bundle: Bundle = .main,
        environment: [String: String] = ProcessInfo.processInfo.environment,
        defaults: UserDefaults = .standard,
        folder: URL? = nil
    ) -> UpdateController? {
        guard let feedText = bundle.object(forInfoDictionaryKey: "PauseletUpdateFeed") as? String,
              let realFeed = URL(string: feedText),
              environment["APP_SANDBOX_CONTAINER_ID"] == nil,
              defaults.object(forKey: "CheckForUpdates") as? Bool != false,
              let version = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
              AppVersion(version) != nil,
              let base = try? FileManager.default.url(
                  for: .applicationSupportDirectory, in: .userDomainMask,
                  appropriateFor: nil, create: true
              )
        else { return nil }

        var feed = realFeed
        var strict = true
        if let override = environment["PAUSELET_UPDATE_FEED"]?
            .trimmingCharacters(in: .whitespaces), !override.isEmpty {
            if override.lowercased() == "off" { return nil }
            feed = override.contains("://")
                ? URL(string: override) ?? realFeed
                : URL(fileURLWithPath: override)
            strict = false
        }
        return UpdateController(
            currentVersion: version,
            feed: feed,
            strict: strict,
            opensResult: environment["PAUSELET_UPDATE_OPEN"] != "0",
            folder: folder ?? base.appendingPathComponent("Pauselet/Updates", isDirectory: true)
        )
    }

    /// A controller frozen in one state, for the snapshot harness.
    static func previewing(offer: UpdateOffer?, phase: Phase) -> UpdateController {
        let controller = UpdateController(
            currentVersion: "1.3.0", feed: UpdateFeed.gitHubFeed, strict: true,
            opensResult: false, folder: FileManager.default.temporaryDirectory
        )
        controller.offer = offer
        controller.phase = phase
        return controller
    }

    private var userAgent: String { "Pauselet/\(currentVersion) (macOS)" }

    // MARK: - Checking

    /// Checks a few seconds after launch and every 12 hours after that.
    func start() {
        let first = Timer(timeInterval: UpdateFeed.firstCheckDelay, repeats: false) { [weak self] _ in
            Task { @MainActor [weak self] in await self?.check() }
        }
        let repeating = Timer(timeInterval: UpdateFeed.checkInterval, repeats: true) { [weak self] _ in
            Task { @MainActor [weak self] in await self?.check() }
        }
        for timer in [first, repeating] {
            timer.tolerance = 5
            RunLoop.main.add(timer, forMode: .common)
        }
        timers = [first, repeating]
    }

    /// Asks the feed once. A failure is logged and otherwise silent: no
    /// connection is normal, and the next check is only hours away.
    func check() async {
        guard !checking, !isBusy else { return }
        checking = true
        defer { checking = false }

        let reading: FeedReading
        do {
            let data = try await UpdateNetwork.fetchFeed(feed, userAgent: userAgent)
            reading = try UpdateFeed.read(
                data, assetName: UpdateFeed.macAssetName,
                currentVersion: currentVersion, strict: strict
            )
        } catch {
            log.notice("update check failed: \(error.localizedDescription, privacy: .public)")
            return
        }
        guard !isBusy else { return }

        switch reading {
        case .available(let newer):
            log.notice("update available: \(self.currentVersion, privacy: .public) -> \(newer.version, privacy: .public)")
            if newer != offer {
                offer = newer
                phase = .available
            } else if case .ready(let app) = phase,
                      !FileManager.default.fileExists(atPath: app.path) {
                // Dragged away without being installed over this copy, or
                // removed: offer it again rather than pointing at nothing.
                phase = .available
            }
        case .upToDate(let latest):
            log.info("up to date: this is \(self.currentVersion, privacy: .public), latest is \(latest, privacy: .public)")
            offer = nil
            phase = .idle
        case .noFileYet(let version):
            log.notice("release \(version, privacy: .public) has no Mac file yet")
            offer = nil
            phase = .idle
        }
        tidy()
    }

    private var isBusy: Bool {
        switch phase {
        case .downloading, .verifying: return true
        default: return false
        }
    }

    /// Removes what older checks left behind: every version folder except the
    /// one on offer. After the person has updated, the old copy is useless.
    private func tidy() {
        let keep = offer?.version
        let entries = (try? FileManager.default.contentsOfDirectory(
            at: folder, includingPropertiesForKeys: nil
        )) ?? []
        for entry in entries where entry.lastPathComponent != keep {
            try? FileManager.default.removeItem(at: entry)
        }
    }

    // MARK: - The menu item

    /// The quick menu's line, or nil when there is nothing to offer.
    var menuTitle: String? {
        guard let offer else { return nil }
        switch phase {
        case .downloading(let received, let total):
            guard total > 0 else { return "Downloading Update…" }
            return "Downloading Update… \(Int(Double(received) / Double(total) * 100))%"
        case .verifying:
            return "Checking Update…"
        default:
            return "Update to \(offer.version)…"
        }
    }

    /// The menu item: open the window and get on with it. A copy already
    /// downloaded and checked is shown again rather than fetched twice.
    func beginFromMenu() {
        showWindow?()
        switch phase {
        case .ready(let app) where FileManager.default.fileExists(atPath: app.path):
            reveal(app)
        case .available, .failed:
            download()
        case .ready:
            download()
        case .idle, .downloading, .verifying:
            break
        }
    }

    // MARK: - Downloading

    func download() {
        guard let offer, !isBusy else { return }
        phase = .downloading(received: 0, total: offer.asset.size)
        downloadTask = Task { [weak self] in
            await self?.run(offer)
        }
    }

    func cancelDownload() {
        downloadTask?.cancel()
    }

    private func run(_ offer: UpdateOffer) async {
        let fileManager = FileManager.default
        let directory = folder.appendingPathComponent(offer.version, isDirectory: true)
        do {
            try? fileManager.removeItem(at: directory)
            try fileManager.createDirectory(at: directory, withIntermediateDirectories: true)
            try checkFreeSpace(for: offer.asset.size, in: directory)

            let zip = directory.appendingPathComponent(offer.asset.name)
            try await UpdateNetwork.download(
                offer.asset, to: zip, strict: strict, userAgent: userAgent
            ) { received, total in
                Task { @MainActor [weak self] in
                    guard let self, case .downloading = self.phase else { return }
                    self.phase = .downloading(received: received, total: total)
                }
            }
            try Task.checkCancellation()

            phase = .verifying
            let app = try await Self.unpackAndVerify(
                zip: zip, into: directory, version: offer.version
            )
            log.notice("update \(offer.version, privacy: .public) downloaded and verified")
            phase = .ready(app: app)
            reveal(app)
        } catch where Task.isCancelled {
            // By the person, whatever the download threw because of it:
            // URLSession has an error of its own for this.
            try? fileManager.removeItem(at: directory)
            phase = .available
        } catch {
            // A file that failed a check must never be offered again.
            try? fileManager.removeItem(at: directory)
            log.error("update failed: \(error.localizedDescription, privacy: .public)")
            phase = .failed(error.localizedDescription)
        }
    }

    private func checkFreeSpace(for size: Int64, in directory: URL) throws {
        let values = try? directory.resourceValues(
            forKeys: [.volumeAvailableCapacityForImportantUsageKey]
        )
        guard let free = values?.volumeAvailableCapacityForImportantUsage else { return }
        // The zip, the unpacked app (about twice the zip), and some room.
        let needed = size * 3 + 50 * 1024 * 1024
        if free < needed {
            throw UpdateError.notEnoughSpace(
                neededMB: Int(needed / 1_000_000), freeMB: Int(free / 1_000_000)
            )
        }
    }

    /// Unzips the download and checks the app inside it is a Pauselet of the
    /// offered version, signed by the same team as this copy. Returns the app.
    nonisolated private static func unpackAndVerify(
        zip: URL, into directory: URL, version: String
    ) async throws -> URL {
        try await Task.detached(priority: .userInitiated) {
            try runTool("/usr/bin/ditto", ["-x", "-k", zip.path, directory.path])
            try FileManager.default.removeItem(at: zip)

            let app = directory.appendingPathComponent("Pauselet.app", isDirectory: true)
            guard let bundle = Bundle(url: app),
                  bundle.bundleIdentifier == Bundle.main.bundleIdentifier,
                  let found = bundle.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String,
                  AppVersion(found) == AppVersion(version)
            else {
                throw VerifyError.notTheOfferedApp
            }

            // A development build has no team, and then relies on the checksum
            // alone. A signed copy demands its own team of the download.
            if let team = CodeSignature.ownTeamID(),
               !CodeSignature.isDeveloperIDSigned(app, team: team) {
                throw VerifyError.wrongSigner
            }
            return app
        }.value
    }

    nonisolated private static func runTool(_ tool: String, _ arguments: [String]) throws {
        let process = Process()
        process.executableURL = URL(fileURLWithPath: tool)
        process.arguments = arguments
        process.standardOutput = FileHandle.nullDevice
        process.standardError = FileHandle.nullDevice
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { throw VerifyError.unzipFailed }
    }

    enum VerifyError: LocalizedError {
        case unzipFailed, notTheOfferedApp, wrongSigner

        var errorDescription: String? {
            switch self {
            case .unzipFailed:
                return "The download could not be unzipped, so it was deleted."
            case .notTheOfferedApp:
                return "The download did not contain the expected version of Pauselet, so it was deleted."
            case .wrongSigner:
                return "The download is not signed by Pauselet's developer, so it was deleted and not opened."
            }
        }
    }

    // MARK: - After the download

    /// Shows the checked copy selected in a Finder window, which stays open
    /// after Pauselet quits: the person drags it from there to Applications.
    func reveal(_ app: URL) {
        guard opensResult else { return }
        NSWorkspace.shared.activateFileViewerSelecting([app])
    }

    /// Where the new copy should go, for the instructions: the folder the
    /// running copy is in, which is almost always Applications. A copy that
    /// was opened without being moved out of Downloads runs from a random
    /// read-only "translocated" path, whose name means nothing; Applications
    /// is the right answer there too.
    var installedFolderName: String {
        let folder = Bundle.main.bundleURL.deletingLastPathComponent()
        if folder.lastPathComponent == "Applications" || folder.path.contains("/AppTranslocation/") {
            return "Applications"
        }
        return FileManager.default.displayName(atPath: folder.path)
    }
}
