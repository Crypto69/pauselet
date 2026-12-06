import Foundation

/// A release version as its numbers: "v1.3.0" is [1, 3, 0].
///
/// Compared number by number, never as text, so 1.10.0 is newer than 1.9.0.
/// Anything after the numbers is ignored ("1.4.0-rc1" reads as 1.4.0); the
/// feed never offers a prerelease anyway, because GitHub's "latest" leaves
/// them out.
public struct AppVersion: Comparable, CustomStringConvertible, Sendable {
    public let numbers: [Int]

    public init?(_ text: String) {
        var rest = Substring(text.trimmingCharacters(in: .whitespacesAndNewlines))
        if rest.first == "v" || rest.first == "V" { rest = rest.dropFirst() }
        var numbers: [Int] = []
        while true {
            let digits = rest.prefix(while: Self.isDigit)
            guard !digits.isEmpty, let number = Int(digits) else { break }
            numbers.append(number)
            rest = rest.dropFirst(digits.count)
            // Go on only past a dot that has another number after it.
            guard rest.first == ".", let next = rest.dropFirst().first, Self.isDigit(next) else {
                break
            }
            rest = rest.dropFirst()
        }
        guard !numbers.isEmpty else { return nil }
        self.numbers = numbers
    }

    private static func isDigit(_ character: Character) -> Bool {
        character.isASCII && character.isNumber
    }

    public var description: String {
        numbers.map(String.init).joined(separator: ".")
    }

    /// Missing trailing numbers count as zero, so 1.3 and 1.3.0 are equal.
    private static func padded(_ a: AppVersion, _ b: AppVersion) -> ([Int], [Int]) {
        let count = max(a.numbers.count, b.numbers.count)
        return (
            a.numbers + Array(repeating: 0, count: count - a.numbers.count),
            b.numbers + Array(repeating: 0, count: count - b.numbers.count)
        )
    }

    public static func == (a: AppVersion, b: AppVersion) -> Bool {
        let (x, y) = padded(a, b)
        return x == y
    }

    public static func < (a: AppVersion, b: AppVersion) -> Bool {
        let (x, y) = padded(a, b)
        return x.lexicographicallyPrecedes(y)
    }
}

/// The release file this computer would download.
public struct UpdateAsset: Equatable, Sendable {
    public let name: String
    public let url: URL
    /// Bytes, as the feed states them; 0 when it does not say.
    public let size: Int64
    /// Lowercase hex SHA-256, from GitHub's `digest` field.
    public let sha256: String

    public init(name: String, url: URL, size: Int64, sha256: String) {
        self.name = name
        self.url = url
        self.size = size
        self.sha256 = sha256
    }
}

/// A newer release, ready to show and download.
public struct UpdateOffer: Equatable, Sendable {
    /// The tag without its "v": "1.4.0".
    public let version: String
    /// The "What's new" part of the release text, as Markdown.
    public let notes: String
    /// Where to send someone who wants to fetch the file by hand.
    public let releasePage: URL
    public let asset: UpdateAsset

    public init(version: String, notes: String, releasePage: URL, asset: UpdateAsset) {
        self.version = version
        self.notes = notes
        self.releasePage = releasePage
        self.asset = asset
    }
}

/// What one reading of the feed says.
public enum FeedReading: Equatable, Sendable {
    /// This copy is the newest (or the feed offers nothing usable).
    case upToDate(latest: String)
    /// A newer release exists but has no file for this computer yet: it is
    /// still uploading, or it lacks a checksum. Tried again at the next check.
    case noFileYet(version: String)
    case available(UpdateOffer)

    public var offer: UpdateOffer? {
        if case .available(let offer) = self { return offer }
        return nil
    }
}

public enum UpdateError: LocalizedError, Equatable {
    case badReply(status: Int)
    case unreadableFeed
    case unexpectedAddress(String)
    case insecureRedirect
    case incomplete
    case checksumMismatch
    case notEnoughSpace(neededMB: Int, freeMB: Int)

    public var errorDescription: String? {
        switch self {
        case .badReply(let status) where status == 403 || status == 429:
            return "GitHub is limiting requests from this network for now. Try again in an hour."
        case .badReply(let status):
            return "GitHub answered with an error (HTTP \(status))."
        case .unreadableFeed:
            return "GitHub's answer could not be read."
        case .unexpectedAddress:
            return "The release points at an unexpected address, so Pauselet did not download it."
        case .insecureRedirect:
            return "The download was redirected to an address that is not secure, so it was stopped."
        case .incomplete:
            return "The download stopped before the whole file arrived."
        case .checksumMismatch:
            return "The download did not match the checksum GitHub published, so it was deleted."
        case .notEnoughSpace(let needed, let free):
            return "There is not enough free disk space for the update (\(needed) MB needed, \(free) MB free)."
        }
    }
}

/// Reads GitHub's release feed for Pauselet.
///
/// The feed is one public URL, with no token and no server of our own:
/// GitHub's `releases/latest`, which already leaves out drafts and
/// prereleases. A release is found by its tag (the version) and by the exact
/// name of the file for each system, which every release has carried since
/// the website started linking to them: `Pauselet-macOS.zip` and
/// `Pauselet-Windows-x64.zip`. Those names are a contract with every copy
/// already installed, so they must never change.
public enum UpdateFeed {
    public static let gitHubFeed =
        URL(string: "https://api.github.com/repos/Crypto69/pauselet/releases/latest")!
    public static let latestReleasePage =
        URL(string: "https://github.com/Crypto69/pauselet/releases/latest")!
    /// Every real release file lives under here; the real feed is refused if
    /// it points anywhere else.
    static let downloadPrefix = "https://github.com/Crypto69/pauselet/releases/download/"

    public static let macAssetName = "Pauselet-macOS.zip"

    /// How long after launch the first check runs, and how often after that.
    public static let firstCheckDelay: TimeInterval = 10
    public static let checkInterval: TimeInterval = 12 * 60 * 60

    /// Turns a feed reply into what to offer.
    ///
    /// `strict` is the real feed: the file must come from this repository's
    /// releases over https. A test feed (see `PAUSELET_UPDATE_FEED`) may point
    /// at a local file instead; it still has to pass the same checksum.
    public static func read(
        _ data: Data, assetName: String, currentVersion: String, strict: Bool
    ) throws -> FeedReading {
        let release: Release
        do {
            let decoder = JSONDecoder()
            decoder.keyDecodingStrategy = .convertFromSnakeCase
            release = try decoder.decode(Release.self, from: data)
        } catch {
            throw UpdateError.unreadableFeed
        }

        let tag = release.tagName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let version = tag.hasPrefix("v") || tag.hasPrefix("V") ? String(tag.dropFirst()) : tag
        guard release.draft != true, release.prerelease != true,
              let latest = AppVersion(version), let current = AppVersion(currentVersion),
              latest > current
        else {
            return .upToDate(latest: version)
        }

        guard let file = release.assets?.first(where: { $0.name == assetName }),
              let address = file.browserDownloadUrl, let url = URL(string: address),
              let digest = file.digest, digest.lowercased().hasPrefix("sha256:")
        else {
            return .noFileYet(version: version)
        }
        let sha256 = String(digest.dropFirst("sha256:".count)).lowercased()
        guard sha256.count == 64, sha256.allSatisfy(\.isHexDigit) else {
            return .noFileYet(version: version)
        }
        if strict, !address.hasPrefix(downloadPrefix) {
            throw UpdateError.unexpectedAddress(address)
        }

        let page = release.htmlUrl.flatMap(URL.init(string:)) ?? latestReleasePage
        return .available(UpdateOffer(
            version: version,
            notes: releaseNotes(release.body ?? ""),
            releasePage: page,
            asset: UpdateAsset(name: assetName, url: url, size: file.size ?? 0, sha256: sha256)
        ))
    }

    /// The only fields of GitHub's reply the app uses.
    private struct Release: Decodable {
        let tagName: String?
        let draft: Bool?
        let prerelease: Bool?
        let htmlUrl: String?
        let body: String?
        let assets: [Asset]?

        struct Asset: Decodable {
            let name: String?
            let size: Int64?
            let digest: String?
            let browserDownloadUrl: String?
        }
    }

    // MARK: - Release notes

    /// The part of the release text that says what changed: the section
    /// under a "What's new…" (or "New in…") heading, up to the next heading of
    /// the same level. Without one, the whole text.
    ///
    /// Pauselet's releases put the hand-written notes first, then "## Install"
    /// and GitHub's generated list of pull requests: neither belongs in the app.
    public static func releaseNotes(_ body: String) -> String {
        let lines = body.replacingOccurrences(of: "\r\n", with: "\n")
            .components(separatedBy: "\n")
        guard let start = lines.firstIndex(where: { isWhatsNewHeading($0) }) else {
            return body.replacingOccurrences(of: "\r\n", with: "\n")
                .trimmingCharacters(in: .whitespacesAndNewlines)
        }
        let level = headingLevel(lines[start]) ?? 2
        var section: [String] = []
        for line in lines[(start + 1)...] {
            if let other = headingLevel(line), other <= level { break }
            section.append(line)
        }
        return section.joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isWhatsNewHeading(_ line: String) -> Bool {
        guard headingLevel(line) != nil else { return false }
        let title = line.drop(while: { $0 == "#" })
            .trimmingCharacters(in: .whitespaces)
            .lowercased()
            .replacingOccurrences(of: "\u{2019}", with: "'")
        return title.hasPrefix("what's new") || title.hasPrefix("new in")
    }

    /// The number of `#` in a Markdown heading line, or nil for any other line.
    private static func headingLevel(_ line: String) -> Int? {
        let hashes = line.prefix(while: { $0 == "#" }).count
        guard (1...6).contains(hashes) else { return nil }
        let after = line.dropFirst(hashes)
        return after.first == " " ? hashes : nil
    }

    /// Release notes rewrapped for a narrow window: the hard line breaks
    /// inside a paragraph are joined, list items become "•" lines and headings
    /// become bold lines. What is left is inline Markdown (bold, italics,
    /// code, links), which both platforms render.
    public static func readable(_ notes: String) -> String {
        enum Kind { case paragraph, item, heading }
        var blocks: [(kind: Kind, text: String)] = []
        var open = false  // whether the last block takes continuation lines

        for raw in notes.replacingOccurrences(of: "\r\n", with: "\n").components(separatedBy: "\n") {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty {
                open = false
                continue
            }
            if headingLevel(line) != nil {
                let title = line.drop(while: { $0 == "#" }).trimmingCharacters(in: .whitespaces)
                blocks.append((.heading, "**\(title)**"))
                open = false
            } else if let item = listItem(line) {
                blocks.append((.item, "•  " + item))
                open = true
            } else if open, let last = blocks.last {
                blocks[blocks.count - 1].text = last.text + " " + line
            } else {
                blocks.append((.paragraph, line))
                open = true
            }
        }

        var out = ""
        for (index, block) in blocks.enumerated() {
            if index > 0 {
                let tight = block.kind == .item && blocks[index - 1].kind == .item
                    || blocks[index - 1].kind == .heading
                out += tight ? "\n" : "\n\n"
            }
            out += block.text
        }
        return out
    }

    /// The text of a "- ", "* ", "+ " or "1. " list item, or nil.
    private static func listItem(_ line: String) -> String? {
        for marker in ["- ", "* ", "+ "] where line.hasPrefix(marker) {
            return String(line.dropFirst(marker.count)).trimmingCharacters(in: .whitespaces)
        }
        let digits = line.prefix(while: { $0.isASCII && $0.isNumber })
        if !digits.isEmpty, line.dropFirst(digits.count).hasPrefix(". ") {
            return String(line.dropFirst(digits.count + 2)).trimmingCharacters(in: .whitespaces)
        }
        return nil
    }
}
