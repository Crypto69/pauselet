import ReminderUpdate
import XCTest
@testable import ReminderApp

@MainActor
final class UpdateControllerTests: XCTestCase {

    /// Cancel Download goes back to the offer; it is not a failure. The
    /// "server" is a socket on this Mac that never answers.
    func testCancellingADownloadIsNotAnError() async throws {
        let server = socket(AF_INET, SOCK_STREAM, 0)
        defer { close(server) }
        var address = sockaddr_in()
        address.sin_family = sa_family_t(AF_INET)
        address.sin_addr.s_addr = inet_addr("127.0.0.1")
        var length = socklen_t(MemoryLayout<sockaddr_in>.size)
        try withUnsafeMutablePointer(to: &address) { pointer in
            try pointer.withMemoryRebound(to: sockaddr.self, capacity: 1) {
                try XCTSkipUnless(
                    Darwin.bind(server, $0, length) == 0 && listen(server, 1) == 0
                        && getsockname(server, $0, &length) == 0,
                    "No loopback socket"
                )
            }
        }
        let port = UInt16(bigEndian: address.sin_port)

        let updates = UpdateController.previewing(
            offer: UpdateOffer(
                version: "test-\(UUID().uuidString)", notes: "",
                releasePage: UpdateFeed.gitHubFeed,
                asset: UpdateAsset(
                    name: "Pauselet.zip",
                    url: try XCTUnwrap(URL(string: "http://127.0.0.1:\(port)/Pauselet.zip")),
                    size: 1000, sha256: ""
                )
            ),
            phase: .available
        )
        updates.download()
        XCTAssertEqual(updates.phase, .downloading(received: 0, total: 1000))

        // Cancelled once the request is under way, not before it starts.
        var waiting = pollfd(fd: server, events: Int16(POLLIN), revents: 0)
        let deadline = Date().addingTimeInterval(20)
        while poll(&waiting, 1, 0) == 0, Date() < deadline {
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        updates.cancelDownload()
        while case .downloading = updates.phase, Date() < deadline {
            try await Task.sleep(nanoseconds: 20_000_000)
        }
        XCTAssertEqual(updates.phase, .available)
    }
}
