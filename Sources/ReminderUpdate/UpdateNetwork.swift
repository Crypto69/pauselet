import Foundation
import CryptoKit

/// The two requests the update check makes: the feed, and the file.
///
/// Neither sends anything about the person. GitHub sees the address the
/// request comes from, as any web server does, and a `User-Agent` naming the
/// app and its version (GitHub's API answers 403 without one).
public enum UpdateNetwork {
    /// The feed's answer is small; anything bigger is not GitHub's.
    private static let feedLimit = 4 * 1024 * 1024

    /// No cookies, no cache, no credentials: each check is a clean request.
    private static let session = URLSession(configuration: .ephemeral)

    /// Reads the feed. `source` is GitHub's URL, or for testing a local file.
    public static func fetchFeed(_ source: URL, userAgent: String) async throws -> Data {
        if source.isFileURL {
            return try Data(contentsOf: source)
        }
        var request = URLRequest(url: source, timeoutInterval: 30)
        request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        let (data, response) = try await session.data(for: request)
        let status = (response as? HTTPURLResponse)?.statusCode ?? 0
        guard status == 200 else { throw UpdateError.badReply(status: status) }
        guard data.count <= feedLimit else { throw UpdateError.unreadableFeed }
        return data
    }

    /// Downloads `asset` to `destination`, hashing on the way.
    ///
    /// The bytes go to `destination` + ".part" and are renamed only once the
    /// whole file has arrived and its SHA-256 matches the feed's; on any
    /// failure, or when the calling task is cancelled, nothing is left behind.
    /// `strict` refuses any redirect that is not https (GitHub sends the
    /// download on to its file host).
    public static func download(
        _ asset: UpdateAsset,
        to destination: URL,
        strict: Bool,
        userAgent: String,
        progress: @escaping @Sendable (_ received: Int64, _ total: Int64) -> Void
    ) async throws {
        let fileManager = FileManager.default
        let part = destination.appendingPathExtension("part")
        try? fileManager.removeItem(at: part)
        try? fileManager.removeItem(at: destination)
        guard fileManager.createFile(atPath: part.path, contents: nil) else {
            throw CocoaError(.fileWriteNoPermission)
        }

        do {
            let handle = try FileHandle(forWritingTo: part)
            defer { try? handle.close() }
            var hasher = SHA256()
            var received: Int64 = 0
            let total = asset.size

            func write(_ chunk: Data) throws {
                try Task.checkCancellation()
                hasher.update(data: chunk)
                try handle.write(contentsOf: chunk)
                received += Int64(chunk.count)
                progress(received, total)
            }

            if asset.url.isFileURL {
                // A test feed's local file: read it in pieces, as a download would arrive.
                let source = try FileHandle(forReadingFrom: asset.url)
                defer { try? source.close() }
                while let chunk = try source.read(upToCount: 256 * 1024), !chunk.isEmpty {
                    try write(chunk)
                }
            } else {
                var request = URLRequest(url: asset.url, timeoutInterval: 60)
                request.setValue(userAgent, forHTTPHeaderField: "User-Agent")
                let guardian = RedirectGuard(strict: strict)
                let (bytes, response) = try await session.bytes(for: request, delegate: guardian)
                if guardian.refused { throw UpdateError.insecureRedirect }
                let status = (response as? HTTPURLResponse)?.statusCode ?? 0
                guard status == 200 else { throw UpdateError.badReply(status: status) }

                var buffer = Data()
                buffer.reserveCapacity(64 * 1024)
                for try await byte in bytes {
                    buffer.append(byte)
                    if buffer.count >= 64 * 1024 {
                        try write(buffer)
                        buffer.removeAll(keepingCapacity: true)
                    }
                }
                if !buffer.isEmpty { try write(buffer) }
            }
            try Task.checkCancellation()

            if total > 0, received != total { throw UpdateError.incomplete }
            let digest = hasher.finalize().map { String(format: "%02x", $0) }.joined()
            guard digest == asset.sha256 else { throw UpdateError.checksumMismatch }
            try handle.close()
            try fileManager.moveItem(at: part, to: destination)
        } catch {
            try? fileManager.removeItem(at: part)
            throw error
        }
    }

    /// The SHA-256 of a file, as lowercase hex.
    public static func sha256(of file: URL) throws -> String {
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        var hasher = SHA256()
        while let chunk = try handle.read(upToCount: 256 * 1024), !chunk.isEmpty {
            hasher.update(data: chunk)
        }
        return hasher.finalize().map { String(format: "%02x", $0) }.joined()
    }
}

/// Lets GitHub send the download on to its file host, but only over https.
private final class RedirectGuard: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
    let strict: Bool
    private(set) var refused = false

    init(strict: Bool) {
        self.strict = strict
    }

    func urlSession(
        _ session: URLSession,
        task: URLSessionTask,
        willPerformHTTPRedirection response: HTTPURLResponse,
        newRequest request: URLRequest,
        completionHandler: @escaping (URLRequest?) -> Void
    ) {
        if strict, request.url?.scheme?.lowercased() != "https" {
            refused = true
            completionHandler(nil)
        } else {
            completionHandler(request)
        }
    }
}
