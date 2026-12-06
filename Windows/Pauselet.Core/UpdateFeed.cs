using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Pauselet.Core;

/// <summary>
/// A release version as its numbers: "v1.3.0" is [1, 3, 0]. (Mirrors
/// AppVersion in Sources/ReminderUpdate/UpdateFeed.swift.)
///
/// Compared number by number, never as text, so 1.10.0 is newer than 1.9.0.
/// Anything after the numbers is ignored ("1.4.0-rc1" reads as 1.4.0).
/// Missing trailing numbers count as zero, so 1.3 equals 1.3.0.
/// </summary>
public sealed class AppVersion : IComparable<AppVersion>, IEquatable<AppVersion>
{
    public IReadOnlyList<int> Numbers { get; }

    private AppVersion(List<int> numbers) => Numbers = numbers;

    public static AppVersion? Parse(string? text)
    {
        var rest = (text ?? "").Trim();
        if (rest.StartsWith('v') || rest.StartsWith('V')) rest = rest[1..];
        var numbers = new List<int>();
        var index = 0;
        while (true)
        {
            var start = index;
            while (index < rest.Length && char.IsAsciiDigit(rest[index])) index++;
            if (index == start || !int.TryParse(rest.AsSpan(start, index - start), out var number))
            {
                break;
            }
            numbers.Add(number);
            // Go on only past a dot that has another number after it.
            if (index + 1 < rest.Length && rest[index] == '.' && char.IsAsciiDigit(rest[index + 1]))
            {
                index++;
                continue;
            }
            break;
        }
        return numbers.Count == 0 ? null : new AppVersion(numbers);
    }

    public int CompareTo(AppVersion? other)
    {
        if (other is null) return 1;
        var count = Math.Max(Numbers.Count, other.Numbers.Count);
        for (var i = 0; i < count; i++)
        {
            var a = i < Numbers.Count ? Numbers[i] : 0;
            var b = i < other.Numbers.Count ? other.Numbers[i] : 0;
            if (a != b) return a.CompareTo(b);
        }
        return 0;
    }

    public bool Equals(AppVersion? other) => CompareTo(other) == 0;
    public override bool Equals(object? obj) => obj is AppVersion other && Equals(other);

    public override int GetHashCode()
    {
        var hash = new HashCode();
        var significant = Numbers.Count;
        while (significant > 0 && Numbers[significant - 1] == 0) significant--;
        for (var i = 0; i < significant; i++) hash.Add(Numbers[i]);
        return hash.ToHashCode();
    }

    public static bool operator >(AppVersion a, AppVersion b) => a.CompareTo(b) > 0;
    public static bool operator <(AppVersion a, AppVersion b) => a.CompareTo(b) < 0;

    public override string ToString() => string.Join('.', Numbers);
}

/// <summary>The release file this computer would download.</summary>
/// <param name="Size">Bytes, as the feed states them; 0 when it does not say.</param>
/// <param name="Sha256">Lowercase hex, from GitHub's <c>digest</c> field.</param>
public sealed record UpdateAsset(string Name, Uri Url, long Size, string Sha256);

/// <summary>A newer release, ready to show and download.</summary>
/// <param name="Version">The tag without its "v": "1.4.0".</param>
/// <param name="Notes">The "What's new" part of the release text, as Markdown.</param>
public sealed record UpdateOffer(string Version, string Notes, Uri ReleasePage, UpdateAsset Asset);

/// <summary>What one reading of the feed says.</summary>
public abstract record FeedReading
{
    /// <summary>This copy is the newest (or the feed offers nothing usable).</summary>
    public sealed record UpToDate(string Latest) : FeedReading;

    /// <summary>
    /// A newer release exists but has no file for this computer yet: still
    /// uploading, or without a checksum. Tried again at the next check.
    /// </summary>
    public sealed record NoFileYet(string Version) : FeedReading;

    public sealed record Available(UpdateOffer Offer) : FeedReading;
}

/// <summary>A failed check or download, with one sentence for the window.</summary>
public sealed class UpdateException(string message) : Exception(message)
{
    public static UpdateException BadReply(int status) => new(
        status is 403 or 429
            ? "GitHub is limiting requests from this network for now. Try again in an hour."
            : $"GitHub answered with an error (HTTP {status})."
    );

    public static UpdateException UnreadableFeed() => new("GitHub's answer could not be read.");

    public static UpdateException UnexpectedAddress() => new(
        "The release points at an unexpected address, so Pauselet did not download it."
    );

    public static UpdateException InsecureRedirect() => new(
        "The download was redirected to an address that is not secure, so it was stopped."
    );

    public static UpdateException Incomplete() => new(
        "The download stopped before the whole file arrived."
    );

    public static UpdateException ChecksumMismatch() => new(
        "The download did not match the checksum GitHub published, so it was deleted."
    );

    public static UpdateException NotEnoughSpace(long neededMB, long freeMB) => new(
        $"There is not enough free disk space for the update ({neededMB} MB needed, {freeMB} MB free)."
    );
}

/// <summary>
/// Reads GitHub's release feed for Pauselet and downloads the newer file.
/// (Mirrors UpdateFeed and UpdateNetwork in Sources/ReminderUpdate.)
///
/// The feed is one public URL, with no token and no server of our own:
/// GitHub's <c>releases/latest</c>, which already leaves out drafts and
/// prereleases. A release is found by its tag (the version) and by the exact
/// name of the file for each system, which every release has carried since
/// the website started linking to them: <c>Pauselet-macOS.zip</c> and
/// <c>Pauselet-Windows-x64.zip</c>. Those names are a contract with every
/// copy already installed, so they must never change.
///
/// Neither request sends anything about the person: GitHub sees the address
/// the request comes from, as any web server does, and a User-Agent naming
/// the app and its version (GitHub's API answers 403 without one).
/// </summary>
public static class UpdateFeed
{
    public static readonly Uri GitHubFeed =
        new("https://api.github.com/repos/Crypto69/pauselet/releases/latest");

    public static readonly Uri LatestReleasePage =
        new("https://github.com/Crypto69/pauselet/releases/latest");

    /// <summary>
    /// Every real release file lives under here; the real feed is refused if
    /// it points anywhere else.
    /// </summary>
    internal const string DownloadPrefix = "https://github.com/Crypto69/pauselet/releases/download/";

    public const string WindowsAssetName = "Pauselet-Windows-x64.zip";

    /// <summary>How long after launch the first check runs, and how often after that.</summary>
    public static readonly TimeSpan FirstCheckDelay = TimeSpan.FromSeconds(10);
    public static readonly TimeSpan CheckInterval = TimeSpan.FromHours(12);

    private const int FeedLimit = 4 * 1024 * 1024;

    /// <summary>
    /// One client for the app's lifetime, without cookies. .NET never follows
    /// a redirect from https to http, and the download checks where it ended
    /// up as well.
    /// </summary>
    private static readonly HttpClient Client = new(new SocketsHttpHandler
    {
        UseCookies = false,
        AllowAutoRedirect = true,
        MaxAutomaticRedirections = 5,
    })
    {
        Timeout = Timeout.InfiniteTimeSpan,
    };

    // MARK: - Reading the feed

    /// <summary>
    /// Turns a feed reply into what to offer. <paramref name="strict"/> is the
    /// real feed: the file must come from this repository's releases. A test
    /// feed (see <c>PAUSELET_UPDATE_FEED</c>) may point at a local file
    /// instead; it still has to pass the same checksum.
    /// </summary>
    public static FeedReading Read(string json, string assetName, string currentVersion, bool strict)
    {
        JsonElement root;
        try
        {
            using var document = JsonDocument.Parse(json);
            root = document.RootElement.Clone();
        }
        catch (JsonException)
        {
            throw UpdateException.UnreadableFeed();
        }
        if (root.ValueKind != JsonValueKind.Object) throw UpdateException.UnreadableFeed();

        var tag = (Text(root, "tag_name") ?? "").Trim();
        var version = tag.StartsWith('v') || tag.StartsWith('V') ? tag[1..] : tag;
        if (Bool(root, "draft") || Bool(root, "prerelease")
            || AppVersion.Parse(version) is not { } latest
            || AppVersion.Parse(currentVersion) is not { } current
            || !(latest > current))
        {
            return new FeedReading.UpToDate(version);
        }

        JsonElement? file = null;
        if (root.TryGetProperty("assets", out var assets) && assets.ValueKind == JsonValueKind.Array)
        {
            foreach (var asset in assets.EnumerateArray())
            {
                if (asset.ValueKind == JsonValueKind.Object && Text(asset, "name") == assetName)
                {
                    file = asset;
                    break;
                }
            }
        }
        if (file is not { } found
            || Text(found, "browser_download_url") is not { } address
            || !Uri.TryCreate(address, UriKind.Absolute, out var url)
            || Text(found, "digest") is not { } digest
            || !digest.StartsWith("sha256:", StringComparison.OrdinalIgnoreCase))
        {
            return new FeedReading.NoFileYet(version);
        }
        var sha256 = digest["sha256:".Length..].ToLowerInvariant();
        if (sha256.Length != 64 || !sha256.All(char.IsAsciiHexDigit))
        {
            return new FeedReading.NoFileYet(version);
        }
        if (strict && !address.StartsWith(DownloadPrefix, StringComparison.Ordinal))
        {
            throw UpdateException.UnexpectedAddress();
        }

        var page = Text(root, "html_url") is { } html && Uri.TryCreate(html, UriKind.Absolute, out var pageUrl)
            ? pageUrl
            : LatestReleasePage;
        var size = found.TryGetProperty("size", out var sizeElement)
            && sizeElement.ValueKind == JsonValueKind.Number && sizeElement.TryGetInt64(out var bytes)
            ? bytes
            : 0;
        return new FeedReading.Available(new UpdateOffer(
            version,
            ReleaseNotes(Text(root, "body") ?? ""),
            page,
            new UpdateAsset(assetName, url, size, sha256)
        ));
    }

    private static string? Text(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String
            ? value.GetString()
            : null;

    private static bool Bool(JsonElement element, string name) =>
        element.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.True;

    // MARK: - Release notes

    /// <summary>
    /// The part of the release text that says what changed: the section under
    /// a "What's new…" (or "New in…") heading, up to the next heading of the
    /// same level. Without one, the whole text.
    /// </summary>
    public static string ReleaseNotes(string body)
    {
        var text = body.Replace("\r\n", "\n");
        var lines = text.Split('\n');
        var start = Array.FindIndex(lines, IsWhatsNewHeading);
        if (start < 0) return text.Trim();
        var level = HeadingLevel(lines[start]) ?? 2;
        var section = new List<string>();
        foreach (var line in lines.Skip(start + 1))
        {
            if (HeadingLevel(line) is { } other && other <= level) break;
            section.Add(line);
        }
        return string.Join('\n', section).Trim();
    }

    private static bool IsWhatsNewHeading(string line)
    {
        if (HeadingLevel(line) is null) return false;
        var title = line.TrimStart('#').Trim().ToLowerInvariant().Replace('’', '\'');
        return title.StartsWith("what's new", StringComparison.Ordinal)
            || title.StartsWith("new in", StringComparison.Ordinal);
    }

    /// <summary>The number of <c>#</c> in a Markdown heading line, or null for any other line.</summary>
    private static int? HeadingLevel(string line)
    {
        var hashes = 0;
        while (hashes < line.Length && line[hashes] == '#') hashes++;
        if (hashes is < 1 or > 6) return null;
        return hashes < line.Length && line[hashes] == ' ' ? hashes : null;
    }

    /// <summary>
    /// Release notes rewrapped for a narrow window: the hard line breaks
    /// inside a paragraph are joined, list items become "•" lines and headings
    /// become bold lines. What is left is inline Markdown (bold, italics,
    /// code, links).
    /// </summary>
    public static string Readable(string notes)
    {
        var blocks = new List<(char Kind, string Text)>();  // 'p'aragraph, 'i'tem, 'h'eading
        var open = false;
        foreach (var raw in notes.Replace("\r\n", "\n").Split('\n'))
        {
            var line = raw.Trim();
            if (line.Length == 0)
            {
                open = false;
                continue;
            }
            if (HeadingLevel(line) is not null)
            {
                blocks.Add(('h', $"**{line.TrimStart('#').Trim()}**"));
                open = false;
            }
            else if (ListItem(line) is { } item)
            {
                blocks.Add(('i', "•  " + item));
                open = true;
            }
            else if (open && blocks.Count > 0)
            {
                blocks[^1] = (blocks[^1].Kind, blocks[^1].Text + " " + line);
            }
            else
            {
                blocks.Add(('p', line));
                open = true;
            }
        }

        var output = new StringBuilder();
        for (var i = 0; i < blocks.Count; i++)
        {
            if (i > 0)
            {
                var tight = blocks[i].Kind == 'i' && blocks[i - 1].Kind == 'i' || blocks[i - 1].Kind == 'h';
                output.Append(tight ? "\n" : "\n\n");
            }
            output.Append(blocks[i].Text);
        }
        return output.ToString();
    }

    /// <summary>The text of a "- ", "* ", "+ " or "1. " list item, or null.</summary>
    private static string? ListItem(string line)
    {
        foreach (var marker in new[] { "- ", "* ", "+ " })
        {
            if (line.StartsWith(marker, StringComparison.Ordinal)) return line[marker.Length..].Trim();
        }
        var digits = 0;
        while (digits < line.Length && char.IsAsciiDigit(line[digits])) digits++;
        if (digits > 0 && line.AsSpan(digits).StartsWith(". "))
        {
            return line[(digits + 2)..].Trim();
        }
        return null;
    }

    // MARK: - Network

    /// <summary>Reads the feed. <paramref name="source"/> is GitHub's URL, or for testing a local file.</summary>
    public static async Task<string> FetchFeedAsync(Uri source, string userAgent, CancellationToken cancel)
    {
        if (source.IsFile) return await File.ReadAllTextAsync(source.LocalPath, cancel);

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancel);
        timeout.CancelAfter(TimeSpan.FromSeconds(30));
        using var request = new HttpRequestMessage(HttpMethod.Get, source);
        request.Headers.UserAgent.ParseAdd(userAgent);
        request.Headers.Accept.ParseAdd("application/vnd.github+json");
        using var response = await Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, timeout.Token);
        if (response.StatusCode != HttpStatusCode.OK) throw UpdateException.BadReply((int)response.StatusCode);
        if (response.Content.Headers.ContentLength > FeedLimit) throw UpdateException.UnreadableFeed();
        var bytes = await response.Content.ReadAsByteArrayAsync(timeout.Token);
        if (bytes.Length > FeedLimit) throw UpdateException.UnreadableFeed();
        return Encoding.UTF8.GetString(bytes);
    }

    /// <summary>
    /// Downloads <paramref name="asset"/> to <paramref name="destination"/>,
    /// hashing on the way. The bytes go to <c>destination.part</c> and are
    /// renamed only once the whole file has arrived and its SHA-256 matches the
    /// feed's; on any failure or cancellation nothing is left behind.
    /// </summary>
    public static async Task DownloadAsync(
        UpdateAsset asset,
        string destination,
        bool strict,
        string userAgent,
        IProgress<(long Received, long Total)>? progress,
        CancellationToken cancel)
    {
        var part = destination + ".part";
        File.Delete(part);
        File.Delete(destination);
        CheckFreeSpace(asset.Size, destination);

        try
        {
            using var sha = IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
            long received = 0;
            var total = asset.Size;
            await using (var output = new FileStream(part, FileMode.CreateNew, FileAccess.Write, FileShare.None, 81920, useAsync: true))
            {
                Stream input;
                HttpResponseMessage? response = null;
                if (asset.Url.IsFile)
                {
                    input = File.OpenRead(asset.Url.LocalPath);
                }
                else
                {
                    using var request = new HttpRequestMessage(HttpMethod.Get, asset.Url);
                    request.Headers.UserAgent.ParseAdd(userAgent);
                    using var headers = CancellationTokenSource.CreateLinkedTokenSource(cancel);
                    headers.CancelAfter(TimeSpan.FromSeconds(60));
                    response = await Client.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, headers.Token);
                    if (strict && response.RequestMessage?.RequestUri?.Scheme != Uri.UriSchemeHttps)
                    {
                        response.Dispose();
                        throw UpdateException.InsecureRedirect();
                    }
                    if (response.StatusCode != HttpStatusCode.OK)
                    {
                        var status = (int)response.StatusCode;
                        response.Dispose();
                        throw UpdateException.BadReply(status);
                    }
                    if (total <= 0) total = response.Content.Headers.ContentLength ?? 0;
                    input = await response.Content.ReadAsStreamAsync(cancel);
                }

                using (response)
                await using (input)
                {
                    var buffer = new byte[81920];
                    while (true)
                    {
                        // A connection that stalls for a minute is given up on.
                        using var stall = CancellationTokenSource.CreateLinkedTokenSource(cancel);
                        stall.CancelAfter(TimeSpan.FromSeconds(60));
                        var read = await input.ReadAsync(buffer, stall.Token);
                        if (read == 0) break;
                        sha.AppendData(buffer, 0, read);
                        await output.WriteAsync(buffer.AsMemory(0, read), cancel);
                        received += read;
                        progress?.Report((received, total));
                    }
                }
            }
            cancel.ThrowIfCancellationRequested();

            if (asset.Size > 0 && received != asset.Size) throw UpdateException.Incomplete();
            var digest = Convert.ToHexString(sha.GetHashAndReset()).ToLowerInvariant();
            if (digest != asset.Sha256) throw UpdateException.ChecksumMismatch();
            File.Move(part, destination);
        }
        catch
        {
            File.Delete(part);
            throw;
        }
    }

    private static void CheckFreeSpace(long size, string destination)
    {
        try
        {
            var root = Path.GetPathRoot(Path.GetFullPath(destination));
            if (string.IsNullOrEmpty(root)) return;
            var free = new DriveInfo(root).AvailableFreeSpace;
            var needed = (long)(size * 1.05) + 50L * 1024 * 1024;
            if (free < needed) throw UpdateException.NotEnoughSpace(needed / 1_000_000, free / 1_000_000);
        }
        catch (UpdateException)
        {
            throw;
        }
        catch
        {
            // Unknown free space (a network drive, say): let the write decide.
        }
    }

    /// <summary>The SHA-256 of a file, as lowercase hex.</summary>
    public static string Sha256Of(string path)
    {
        using var stream = File.OpenRead(path);
        return Convert.ToHexString(SHA256.HashData(stream)).ToLowerInvariant();
    }
}
