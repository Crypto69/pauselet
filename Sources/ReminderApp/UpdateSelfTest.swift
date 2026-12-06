import AppKit
import ReminderUpdate

/// `Pauselet --update-selftest <folder>` runs the update path once, without
/// the menu bar or the reminder engine, prints what happened, and exits:
/// 0 when a newer version was downloaded and passed every check, 1 when it
/// was refused, 2 when there was nothing to offer, 3 when this build has no
/// update check. Files go to `<folder>`, never to the real Updates folder.
///
/// Used by scripts/update_check.sh. Run it inside a signed build, so the
/// signature check runs for real; `PAUSELET_UPDATE_FEED` points it at a test
/// feed, and without it the real GitHub feed is read.
@MainActor
enum UpdateSelfTest {
    static func runIfRequested() -> Bool {
        let arguments = CommandLine.arguments
        guard let flag = arguments.firstIndex(of: "--update-selftest") else { return false }
        let folder = arguments.indices.contains(flag + 1)
            ? URL(fileURLWithPath: arguments[flag + 1], isDirectory: true)
            : FileManager.default.temporaryDirectory.appendingPathComponent("pauselet-update-selftest")

        var environment = ProcessInfo.processInfo.environment
        environment["PAUSELET_UPDATE_OPEN"] = "0"
        guard let updates = UpdateController.makeIfEnabled(environment: environment, folder: folder) else {
            print("selftest: this build has no update check")
            exit(3)
        }
        print("selftest: this is \(updates.currentVersion), team \(CodeSignature.ownTeamID() ?? "none (checksum only)")")

        Task { @MainActor in
            await updates.check()
            guard let offer = updates.offer else {
                print("selftest: nothing newer on offer")
                exit(2)
            }
            print("selftest: offered \(offer.version), \(offer.asset.name), \(offer.asset.size) bytes")
            print("selftest: menu item \"\(updates.menuTitle ?? "none")\"")
            print("selftest: notes begin \"\(offer.notes.prefix(60))…\"")
            updates.download()
            while true {
                try? await Task.sleep(nanoseconds: 100_000_000)
                switch updates.phase {
                case .ready(let app):
                    print("selftest: ready \(app.path)")
                    exit(0)
                case .failed(let reason):
                    print("selftest: refused: \(reason)")
                    let left = (try? FileManager.default.contentsOfDirectory(
                        atPath: folder.appendingPathComponent(offer.version).path
                    )) ?? []
                    print("selftest: files left behind: \(left.count)")
                    exit(1)
                default:
                    continue
                }
            }
        }
        return true
    }
}
