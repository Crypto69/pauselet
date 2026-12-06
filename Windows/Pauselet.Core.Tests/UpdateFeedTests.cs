using System.Text.Json;
using Pauselet.Core;
using Xunit;

namespace Pauselet.Core.Tests;

/// <summary>
/// The update check: reading GitHub's release feed, deciding whether there is
/// anything to offer, and downloading it only when its checksum matches.
/// (Mirrors Tests/ReminderUpdateTests/UpdateFeedTests.swift.)
/// </summary>
public class UpdateFeedTests
{
    // MARK: - Versions

    private static AppVersion V(string text) => AppVersion.Parse(text)!;

    [Fact]
    public void VersionsCompareNumberByNumberNotAsText()
    {
        Assert.True(V("1.10.0") > V("1.9.0"));
        Assert.True(V("v1.3.1") > V("1.3.0"));
        Assert.True(V("2") > V("1.99.99"));
        Assert.True(V("1.2.9") < V("1.3"));
    }

    [Fact]
    public void MissingTrailingNumbersCountAsZero()
    {
        Assert.Equal(V("1.3"), V("1.3.0"));
        Assert.Equal(V("1.3").GetHashCode(), V("1.3.0").GetHashCode());
        Assert.False(V("1.3") < V("1.3.0"));
        Assert.False(V("1.3.0") < V("1.3"));
    }

    [Fact]
    public void AnythingAfterTheNumbersIsIgnored()
    {
        Assert.Equal([1, 4, 0], V("1.4.0-rc1").Numbers);
        Assert.Equal([2, 0], V(" V2.0. ").Numbers);
        Assert.Equal("1.4.0", V("1.4.0").ToString());
    }

    [Fact]
    public void TextWithoutAVersionIsNotOne()
    {
        Assert.Null(AppVersion.Parse(""));
        Assert.Null(AppVersion.Parse(null));
        Assert.Null(AppVersion.Parse("latest"));
        Assert.Null(AppVersion.Parse("v"));
        Assert.Null(AppVersion.Parse(".1"));
    }

    // MARK: - Reading the feed

    private static readonly string Digest = string.Concat(Enumerable.Repeat("ab", 32));

    private static Dictionary<string, object> File(
        string name = UpdateFeed.WindowsAssetName,
        string? digest = null,
        string url = "https://github.com/Crypto69/pauselet/releases/download/v1.4.0/Pauselet-Windows-x64.zip")
    {
        var file = new Dictionary<string, object>
        {
            ["name"] = name, ["size"] = 70_000_000, ["browser_download_url"] = url,
        };
        if (digest is not null) file["digest"] = digest;
        return file;
    }

    private static string Feed(
        string tag = "v1.4.0",
        bool draft = false,
        bool prerelease = false,
        object[]? assets = null,
        string body = "## What's new in 1.4.0\n\nBetter.\n\n## Install\n\nUnzip it.")
    {
        assets ??=
        [
            File("Pauselet-1.4.0-windows-x64.zip", "sha256:" + string.Concat(Enumerable.Repeat("cd", 32))),
            File(digest: "sha256:" + Digest.ToUpperInvariant()),
        ];
        return JsonSerializer.Serialize(new Dictionary<string, object>
        {
            ["tag_name"] = tag, ["draft"] = draft, ["prerelease"] = prerelease,
            ["html_url"] = $"https://github.com/Crypto69/pauselet/releases/tag/{tag}",
            ["body"] = body, ["assets"] = assets,
        });
    }

    private static FeedReading Read(string json, string current = "1.3.0", bool strict = true) =>
        UpdateFeed.Read(json, UpdateFeed.WindowsAssetName, current, strict);

    [Fact]
    public void ANewerReleaseOffersTheFixedNameFile()
    {
        var offer = Assert.IsType<FeedReading.Available>(Read(Feed())).Offer;
        Assert.Equal("1.4.0", offer.Version);
        Assert.Equal("Pauselet-Windows-x64.zip", offer.Asset.Name);
        Assert.Equal(70_000_000, offer.Asset.Size);
        Assert.Equal(Digest, offer.Asset.Sha256);
        Assert.Equal("https://github.com/Crypto69/pauselet/releases/tag/v1.4.0", offer.ReleasePage.AbsoluteUri);
        Assert.Equal("Better.", offer.Notes);
    }

    [Fact]
    public void TheSameOrAnOlderReleaseIsNothingNew()
    {
        Assert.Equal(new FeedReading.UpToDate("1.4.0"), Read(Feed(), current: "1.4.0"));
        Assert.Equal(new FeedReading.UpToDate("1.4.0"), Read(Feed(), current: "1.4"));
        Assert.Equal(new FeedReading.UpToDate("1.4.0"), Read(Feed(), current: "1.10.0"));
    }

    [Fact]
    public void DraftsAndPrereleasesAreNeverOffered()
    {
        Assert.IsType<FeedReading.UpToDate>(Read(Feed(draft: true)));
        Assert.IsType<FeedReading.UpToDate>(Read(Feed(prerelease: true)));
    }

    /// <summary>
    /// The minute between a release appearing and its files finishing
    /// uploading: wait for the next check rather than fail.
    /// </summary>
    [Fact]
    public void AReleaseWithoutTheFileYetIsTriedAgainLater()
    {
        Assert.Equal(new FeedReading.NoFileYet("1.4.0"), Read(Feed(assets: [])));
        Assert.Equal(
            new FeedReading.NoFileYet("1.4.0"),
            Read(Feed(assets: [File("Pauselet-macOS.zip", "sha256:" + Digest)]))
        );
    }

    /// <summary>Without a checksum there is nothing to check the download against.</summary>
    [Fact]
    public void AFileWithoutAChecksumIsNotOffered()
    {
        Assert.Equal(new FeedReading.NoFileYet("1.4.0"), Read(Feed(assets: [File()])));
        Assert.Equal(new FeedReading.NoFileYet("1.4.0"), Read(Feed(assets: [File(digest: "sha512:" + Digest)])));
        Assert.Equal(new FeedReading.NoFileYet("1.4.0"), Read(Feed(assets: [File(digest: "sha256:abc")])));
    }

    [Fact]
    public void TheRealFeedRefusesFilesFromAnywhereElse()
    {
        var elsewhere = Feed(assets: [File(digest: "sha256:" + Digest, url: "https://example.com/Pauselet-Windows-x64.zip")]);
        Assert.Throws<UpdateException>(() => Read(elsewhere));
        // A test feed may point anywhere: the checksum still has to match.
        Assert.IsType<FeedReading.Available>(Read(elsewhere, strict: false));
    }

    [Fact]
    public void AnAnswerThatIsNotAReleaseIsUnreadable()
    {
        Assert.Throws<UpdateException>(() => Read("<html>"));
        Assert.Equal(new FeedReading.UpToDate(""), Read("""{"message":"Not Found"}"""));
    }

    // MARK: - Release notes

    [Fact]
    public void NotesAreTheWhatsNewSectionOnly()
    {
        const string body = "## What’s new in 1.3.0\n\nFour things.\n\n### A reminder can be silent\nMore.\n\n"
            + "## Install\n\n**macOS 13 or later**\n\n## What's Changed\n* PR by someone";
        Assert.Equal("Four things.\n\n### A reminder can be silent\nMore.", UpdateFeed.ReleaseNotes(body));
    }

    [Fact]
    public void NotesFallBackToTheWholeText()
    {
        Assert.Equal("Just text.", UpdateFeed.ReleaseNotes("\r\nJust text.\r\n"));
        Assert.Equal("- one\n- two", UpdateFeed.ReleaseNotes("## New in 2.0\n- one\n- two"));
    }

    [Fact]
    public void ReadableNotesJoinHardWrappedLines()
    {
        const string notes = "**A reminder can be silent.** The Sound list\nnow has a **None** row.\n\n"
            + "- first item\n  wraps here\n- second\n### Heading\nAfter.";
        Assert.Equal(
            "**A reminder can be silent.** The Sound list now has a **None** row.\n\n"
                + "•  first item wraps here\n•  second\n\n**Heading**\nAfter.",
            UpdateFeed.Readable(notes)
        );
    }

    // MARK: - Downloading

    private static string TemporaryDirectory()
    {
        var path = Path.Combine(Path.GetTempPath(), "update-tests-" + Guid.NewGuid());
        Directory.CreateDirectory(path);
        return path;
    }

    [Fact]
    public async Task ADownloadThatMatchesItsChecksumIsKept()
    {
        var directory = TemporaryDirectory();
        try
        {
            var source = Path.Combine(directory, "source.zip");
            var bytes = Enumerable.Range(0, 700_000).Select(i => (byte)(i % 251)).ToArray();
            await System.IO.File.WriteAllBytesAsync(source, bytes);
            var asset = new UpdateAsset("Pauselet-Windows-x64.zip", new Uri(source), bytes.Length, UpdateFeed.Sha256Of(source));
            var destination = Path.Combine(directory, "Pauselet-1.4.0-windows-x64.zip");
            var reports = 0;

            await UpdateFeed.DownloadAsync(
                asset, destination, strict: false, "test", new SyncProgress(_ => reports++), CancellationToken.None
            );

            Assert.Equal(bytes, await System.IO.File.ReadAllBytesAsync(destination));
            Assert.False(System.IO.File.Exists(destination + ".part"));
            Assert.True(reports > 0);
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public async Task ADownloadWithTheWrongChecksumLeavesNothingBehind()
    {
        var directory = TemporaryDirectory();
        try
        {
            var source = Path.Combine(directory, "source.zip");
            await System.IO.File.WriteAllTextAsync(source, "not the release");
            var asset = new UpdateAsset("Pauselet-Windows-x64.zip", new Uri(source), 15, Digest);
            var destination = Path.Combine(directory, "out.zip");

            var error = await Assert.ThrowsAsync<UpdateException>(() => UpdateFeed.DownloadAsync(
                asset, destination, strict: false, "test", null, CancellationToken.None
            ));
            Assert.Equal(UpdateException.ChecksumMismatch().Message, error.Message);
            Assert.False(System.IO.File.Exists(destination));
            Assert.False(System.IO.File.Exists(destination + ".part"));
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public async Task ADownloadShorterThanTheFeedSaysIsIncomplete()
    {
        var directory = TemporaryDirectory();
        try
        {
            var source = Path.Combine(directory, "source.zip");
            await System.IO.File.WriteAllTextAsync(source, "short");
            var asset = new UpdateAsset("Pauselet-Windows-x64.zip", new Uri(source), 999, UpdateFeed.Sha256Of(source));
            var error = await Assert.ThrowsAsync<UpdateException>(() => UpdateFeed.DownloadAsync(
                asset, Path.Combine(directory, "out.zip"), strict: false, "test", null, CancellationToken.None
            ));
            Assert.Equal(UpdateException.Incomplete().Message, error.Message);
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    [Fact]
    public async Task ACancelledDownloadLeavesNothingBehind()
    {
        var directory = TemporaryDirectory();
        try
        {
            var source = Path.Combine(directory, "source.zip");
            await System.IO.File.WriteAllBytesAsync(source, new byte[500_000]);
            var asset = new UpdateAsset("Pauselet-Windows-x64.zip", new Uri(source), 500_000, UpdateFeed.Sha256Of(source));
            var destination = Path.Combine(directory, "out.zip");
            using var cancel = new CancellationTokenSource();

            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => UpdateFeed.DownloadAsync(
                asset, destination, strict: false, "test", new SyncProgress(_ => cancel.Cancel()), cancel.Token
            ));
            Assert.False(System.IO.File.Exists(destination));
            Assert.False(System.IO.File.Exists(destination + ".part"));
        }
        finally
        {
            Directory.Delete(directory, recursive: true);
        }
    }

    /// <summary>
    /// Reports on the calling thread. <see cref="Progress{T}"/> posts to a
    /// thread-pool context in tests, so its callbacks could arrive after the
    /// assertions.
    /// </summary>
    private sealed class SyncProgress(Action<(long, long)> report) : IProgress<(long Received, long Total)>
    {
        public void Report((long Received, long Total) value) => report(value);
    }
}
