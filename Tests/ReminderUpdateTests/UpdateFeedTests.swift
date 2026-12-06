import XCTest
@testable import ReminderUpdate

/// The update check: reading GitHub's release feed, deciding whether there is
/// anything to offer, and downloading it only when its checksum matches.
final class UpdateFeedTests: XCTestCase {

    // MARK: - Versions

    func testVersionsCompareNumberByNumberNotAsText() {
        XCTAssertGreaterThan(AppVersion("1.10.0")!, AppVersion("1.9.0")!)
        XCTAssertGreaterThan(AppVersion("v1.3.1")!, AppVersion("1.3.0")!)
        XCTAssertGreaterThan(AppVersion("2")!, AppVersion("1.99.99")!)
        XCTAssertLessThan(AppVersion("1.2.9")!, AppVersion("1.3")!)
    }

    func testMissingTrailingNumbersCountAsZero() {
        XCTAssertEqual(AppVersion("1.3")!, AppVersion("1.3.0")!)
        XCTAssertFalse(AppVersion("1.3")! < AppVersion("1.3.0")!)
        XCTAssertFalse(AppVersion("1.3.0")! < AppVersion("1.3")!)
    }

    func testAnythingAfterTheNumbersIsIgnored() {
        XCTAssertEqual(AppVersion("1.4.0-rc1")?.numbers, [1, 4, 0])
        XCTAssertEqual(AppVersion(" V2.0. ")?.numbers, [2, 0])
        XCTAssertEqual(AppVersion("1.4.0")?.description, "1.4.0")
    }

    func testTextWithoutAVersionIsNotOne() {
        XCTAssertNil(AppVersion(""))
        XCTAssertNil(AppVersion("latest"))
        XCTAssertNil(AppVersion("v"))
        XCTAssertNil(AppVersion(".1"))
    }

    // MARK: - Reading the feed

    private let digest = String(repeating: "ab", count: 32)

    private func feed(
        tag: String = "v1.4.0",
        draft: Bool = false,
        prerelease: Bool = false,
        assets: [[String: Any]]? = nil,
        body: String = "## What's new in 1.4.0\n\nBetter.\n\n## Install\n\nUnzip it."
    ) -> Data {
        let files = assets ?? [
            [
                "name": "Pauselet-1.4.0.zip", "size": 4_000_000,
                "digest": "sha256:" + String(repeating: "cd", count: 32),
                "browser_download_url":
                    "https://github.com/Crypto69/pauselet/releases/download/v1.4.0/Pauselet-1.4.0.zip",
            ],
            [
                "name": "Pauselet-macOS.zip", "size": 4_000_000,
                "digest": "sha256:" + digest.uppercased(),
                "browser_download_url":
                    "https://github.com/Crypto69/pauselet/releases/download/v1.4.0/Pauselet-macOS.zip",
            ],
        ]
        let json: [String: Any] = [
            "tag_name": tag, "draft": draft, "prerelease": prerelease,
            "html_url": "https://github.com/Crypto69/pauselet/releases/tag/\(tag)",
            "body": body, "assets": files,
        ]
        return try! JSONSerialization.data(withJSONObject: json)
    }

    private func read(_ data: Data, current: String = "1.3.0", strict: Bool = true) throws -> FeedReading {
        try UpdateFeed.read(data, assetName: "Pauselet-macOS.zip", currentVersion: current, strict: strict)
    }

    func testANewerReleaseOffersTheFixedNameFile() throws {
        let offer = try XCTUnwrap(read(feed()).offer)
        XCTAssertEqual(offer.version, "1.4.0")
        XCTAssertEqual(offer.asset.name, "Pauselet-macOS.zip")
        XCTAssertEqual(offer.asset.size, 4_000_000)
        XCTAssertEqual(offer.asset.sha256, digest, "Lowercased, without the sha256: prefix")
        XCTAssertEqual(
            offer.releasePage.absoluteString,
            "https://github.com/Crypto69/pauselet/releases/tag/v1.4.0"
        )
        XCTAssertEqual(offer.notes, "Better.")
    }

    func testTheSameOrAnOlderReleaseIsNothingNew() throws {
        XCTAssertEqual(try read(feed(), current: "1.4.0"), .upToDate(latest: "1.4.0"))
        XCTAssertEqual(try read(feed(), current: "1.4"), .upToDate(latest: "1.4.0"))
        XCTAssertEqual(try read(feed(), current: "1.10.0"), .upToDate(latest: "1.4.0"))
    }

    func testDraftsAndPrereleasesAreNeverOffered() throws {
        XCTAssertNil(try read(feed(draft: true)).offer)
        XCTAssertNil(try read(feed(prerelease: true)).offer)
    }

    /// The minute between a release appearing and its files finishing
    /// uploading: wait for the next check rather than fail.
    func testAReleaseWithoutTheFileYetIsTriedAgainLater() throws {
        XCTAssertEqual(try read(feed(assets: [])), .noFileYet(version: "1.4.0"))
        let otherFile: [String: Any] = [
            "name": "Pauselet-Windows-x64.zip", "size": 1, "digest": "sha256:" + digest,
            "browser_download_url": "https://github.com/Crypto69/pauselet/releases/download/v1.4.0/x.zip",
        ]
        XCTAssertEqual(try read(feed(assets: [otherFile])), .noFileYet(version: "1.4.0"))
    }

    /// Without a checksum there is nothing to check the download against.
    func testAFileWithoutAChecksumIsNotOffered() throws {
        var file: [String: Any] = [
            "name": "Pauselet-macOS.zip", "size": 1,
            "browser_download_url": "https://github.com/Crypto69/pauselet/releases/download/v1.4.0/Pauselet-macOS.zip",
        ]
        XCTAssertEqual(try read(feed(assets: [file])), .noFileYet(version: "1.4.0"))
        file["digest"] = "sha512:" + digest
        XCTAssertEqual(try read(feed(assets: [file])), .noFileYet(version: "1.4.0"))
        file["digest"] = "sha256:abc"
        XCTAssertEqual(try read(feed(assets: [file])), .noFileYet(version: "1.4.0"))
    }

    func testTheRealFeedRefusesFilesFromAnywhereElse() {
        let elsewhere: [String: Any] = [
            "name": "Pauselet-macOS.zip", "size": 1, "digest": "sha256:" + digest,
            "browser_download_url": "https://example.com/Pauselet-macOS.zip",
        ]
        XCTAssertThrowsError(try read(feed(assets: [elsewhere]))) { error in
            XCTAssertEqual(
                error as? UpdateError, .unexpectedAddress("https://example.com/Pauselet-macOS.zip")
            )
        }
        // A test feed may point anywhere: the checksum still has to match.
        XCTAssertNotNil(try read(feed(assets: [elsewhere]), strict: false).offer)
    }

    func testAnAnswerThatIsNotAReleaseIsUnreadable() {
        XCTAssertThrowsError(try read(Data("<html>".utf8)))
        XCTAssertEqual(
            try read(Data(#"{"message":"Not Found"}"#.utf8)), .upToDate(latest: "")
        )
    }

    // MARK: - Release notes

    func testNotesAreTheWhatsNewSectionOnly() {
        let body = """
        ## What’s new in 1.3.0

        Four things.

        ### A reminder can be silent
        More.

        ## Install

        **macOS 13 or later**

        ## What's Changed
        * PR by someone
        """
        XCTAssertEqual(
            UpdateFeed.releaseNotes(body),
            "Four things.\n\n### A reminder can be silent\nMore."
        )
    }

    func testNotesFallBackToTheWholeText() {
        XCTAssertEqual(UpdateFeed.releaseNotes("\r\nJust text.\r\n"), "Just text.")
        XCTAssertEqual(UpdateFeed.releaseNotes("## New in 2.0\n- one\n- two"), "- one\n- two")
    }

    func testReadableNotesJoinHardWrappedLines() {
        let notes = """
        **A reminder can be silent.** The Sound list
        now has a **None** row.

        - first item
          wraps here
        - second
        ### Heading
        After.
        """
        XCTAssertEqual(
            UpdateFeed.readable(notes),
            "**A reminder can be silent.** The Sound list now has a **None** row.\n\n"
                + "•  first item wraps here\n•  second\n\n**Heading**\nAfter."
        )
    }

    // MARK: - Downloading

    private func temporaryDirectory() throws -> URL {
        let url = FileManager.default.temporaryDirectory
            .appendingPathComponent("update-tests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true)
        addTeardownBlock { try? FileManager.default.removeItem(at: url) }
        return url
    }

    func testADownloadThatMatchesItsChecksumIsKept() async throws {
        let directory = try temporaryDirectory()
        let source = directory.appendingPathComponent("source.zip")
        let bytes = Data((0..<700_000).map { UInt8($0 % 251) })
        try bytes.write(to: source)
        let asset = UpdateAsset(
            name: "Pauselet-macOS.zip", url: source, size: Int64(bytes.count),
            sha256: try UpdateNetwork.sha256(of: source)
        )
        let destination = directory.appendingPathComponent("Pauselet-macOS.zip")

        try await UpdateNetwork.download(
            asset, to: destination, strict: false, userAgent: "test"
        ) { _, _ in }

        XCTAssertEqual(try Data(contentsOf: destination), bytes)
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path + ".part"))
    }

    func testADownloadWithTheWrongChecksumLeavesNothingBehind() async throws {
        let directory = try temporaryDirectory()
        let source = directory.appendingPathComponent("source.zip")
        try Data("not the release".utf8).write(to: source)
        let asset = UpdateAsset(
            name: "Pauselet-macOS.zip", url: source, size: 15, sha256: digest
        )
        let destination = directory.appendingPathComponent("Pauselet-macOS.zip")

        do {
            try await UpdateNetwork.download(
                asset, to: destination, strict: false, userAgent: "test"
            ) { _, _ in }
            XCTFail("A wrong checksum must fail")
        } catch {
            XCTAssertEqual(error as? UpdateError, .checksumMismatch)
        }
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: destination.path + ".part"))
    }

    func testADownloadShorterThanTheFeedSaysIsIncomplete() async throws {
        let directory = try temporaryDirectory()
        let source = directory.appendingPathComponent("source.zip")
        try Data("short".utf8).write(to: source)
        let asset = UpdateAsset(
            name: "Pauselet-macOS.zip", url: source, size: 999,
            sha256: try UpdateNetwork.sha256(of: source)
        )
        do {
            try await UpdateNetwork.download(
                asset, to: directory.appendingPathComponent("out.zip"),
                strict: false, userAgent: "test"
            ) { _, _ in }
            XCTFail("A short download must fail")
        } catch {
            XCTAssertEqual(error as? UpdateError, .incomplete)
        }
    }
}
