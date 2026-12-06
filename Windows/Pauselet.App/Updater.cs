using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Windows.Threading;
using Microsoft.Win32;
using Pauselet.Core;

namespace Pauselet.App;

internal enum UpdatePhase
{
    /// <summary>Nothing on offer, or not checked yet.</summary>
    Idle,
    /// <summary>A newer release is known; nothing has been downloaded.</summary>
    Available,
    Downloading,
    /// <summary>The checked zip is in Downloads.</summary>
    Ready,
    Failed,
}

/// <summary>
/// Finds a newer Pauselet on GitHub, downloads its zip to the Downloads
/// folder, checks it against the checksum GitHub published, and shows it in
/// Explorer. (Mirrors UpdateController.swift.)
///
/// The app never replaces itself: the person quits, unzips and runs the new
/// copy. It only exists in the zip build. The Microsoft Store build is
/// updated by the Store, whose rules forbid an app fetching its own updates,
/// so <see cref="CreateIfEnabled"/> returns null there and the menu item, the
/// window and every request go with it.
/// </summary>
internal sealed class Updater
{
    private readonly Uri _feed;
    /// <summary>
    /// The real feed. A test feed may serve local files; they still have to
    /// match their checksum.
    /// </summary>
    private readonly bool _strict;
    /// <summary><c>PAUSELET_UPDATE_OPEN=0</c> does everything except open Explorer, for tests.</summary>
    private readonly bool _opensResult;
    private readonly string _folder;
    private DispatcherTimer? _firstTimer;
    private DispatcherTimer? _repeatTimer;
    private bool _checking;
    private CancellationTokenSource? _download;

    public string CurrentVersion { get; }
    public UpdateOffer? Offer { get; private set; }
    public UpdatePhase Phase { get; private set; } = UpdatePhase.Idle;
    public long Received { get; private set; }
    public long Total { get; private set; }
    /// <summary>The checked zip, once <see cref="Phase"/> is Ready.</summary>
    public string? ReadyFile { get; private set; }
    /// <summary>One sentence, once <see cref="Phase"/> is Failed.</summary>
    public string? Error { get; private set; }

    /// <summary>Raised on the UI thread whenever anything above changes.</summary>
    public event Action? Changed;

    /// <summary>Opens the update window; set by the tray controller.</summary>
    public Action? ShowWindow { get; set; }

    private Updater(string currentVersion, Uri feed, bool strict, bool opensResult, string folder)
    {
        CurrentVersion = currentVersion;
        _feed = feed;
        _strict = strict;
        _opensResult = opensResult;
        _folder = folder;
    }

    /// <summary>
    /// The updater for this build, or null when updates come from the Store
    /// or the person turned the check off: <c>PAUSELET_UPDATE_FEED=off</c>,
    /// or the DWORD <c>HKCU\Software\Pauselet\CheckForUpdates</c> set to 0.
    /// <c>PAUSELET_UPDATE_FEED</c> can also name a feed file or URL to read
    /// instead of GitHub's, and <c>PAUSELET_UPDATE_FOLDER</c> a folder to
    /// download into instead of Downloads, for testing.
    /// </summary>
    public static Updater? CreateIfEnabled()
    {
        if (PackageInfo.IsPackaged || IsTurnedOff()) return null;
        var version = Assembly.GetExecutingAssembly().GetName().Version?.ToString(3);
        if (AppVersion.Parse(version) is null) return null;

        var feed = UpdateFeed.GitHubFeed;
        var strict = true;
        var overrideFeed = Environment.GetEnvironmentVariable("PAUSELET_UPDATE_FEED")?.Trim();
        if (!string.IsNullOrEmpty(overrideFeed))
        {
            if (overrideFeed.Equals("off", StringComparison.OrdinalIgnoreCase)) return null;
            feed = overrideFeed.Contains("://")
                ? new Uri(overrideFeed)
                : new Uri(Path.GetFullPath(overrideFeed));
            strict = false;
        }
        return new Updater(
            version!,
            feed,
            strict,
            opensResult: Environment.GetEnvironmentVariable("PAUSELET_UPDATE_OPEN") != "0",
            Environment.GetEnvironmentVariable("PAUSELET_UPDATE_FOLDER") is { Length: > 0 } folder
                ? Path.GetFullPath(folder)
                : DownloadsFolder()
        );
    }

    private static bool IsTurnedOff()
    {
        try
        {
            using var key = Registry.CurrentUser.OpenSubKey(@"Software\Pauselet");
            return key?.GetValue("CheckForUpdates") is int value && value == 0;
        }
        catch
        {
            return false;
        }
    }

    private string UserAgent => $"Pauselet/{CurrentVersion} (Windows)";

    // MARK: - Checking

    /// <summary>Checks a few seconds after launch and every 12 hours after that.</summary>
    public void Start()
    {
        _firstTimer = new DispatcherTimer { Interval = UpdateFeed.FirstCheckDelay };
        _firstTimer.Tick += async (_, _) =>
        {
            _firstTimer.Stop();
            await CheckAsync();
        };
        _firstTimer.Start();
        _repeatTimer = new DispatcherTimer { Interval = UpdateFeed.CheckInterval };
        _repeatTimer.Tick += async (_, _) => await CheckAsync();
        _repeatTimer.Start();
    }

    /// <summary>
    /// Asks the feed once. A failure is logged and otherwise silent: no
    /// connection is normal, and the next check is only hours away.
    /// </summary>
    public async Task CheckAsync()
    {
        if (_checking || Phase == UpdatePhase.Downloading) return;
        _checking = true;
        try
        {
            FeedReading reading;
            try
            {
                var json = await UpdateFeed.FetchFeedAsync(_feed, UserAgent, CancellationToken.None);
                reading = UpdateFeed.Read(json, UpdateFeed.WindowsAssetName, CurrentVersion, _strict);
            }
            catch (Exception exception)
            {
                Log.Line($"update check failed: {exception.Message}");
                return;
            }
            if (Phase == UpdatePhase.Downloading) return;

            switch (reading)
            {
                case FeedReading.Available { Offer: var offer }:
                    Log.Line($"update available: {CurrentVersion} -> {offer.Version}");
                    if (offer != Offer)
                    {
                        Offer = offer;
                        ReadyFile = null;
                        Phase = UpdatePhase.Available;
                    }
                    else if (Phase == UpdatePhase.Ready && !File.Exists(ReadyFile))
                    {
                        Phase = UpdatePhase.Available;
                    }
                    break;
                case FeedReading.UpToDate { Latest: var latest }:
                    Log.Line($"update check: this is {CurrentVersion}, the latest is {latest}");
                    Offer = null;
                    Phase = UpdatePhase.Idle;
                    break;
                case FeedReading.NoFileYet { Version: var version }:
                    Log.Line($"update check: release {version} has no Windows file yet");
                    Offer = null;
                    Phase = UpdatePhase.Idle;
                    break;
            }
            Changed?.Invoke();
        }
        finally
        {
            _checking = false;
        }
    }

    // MARK: - The menu item

    /// <summary>The quick menu's line, or null when there is nothing to offer.</summary>
    public string? MenuTitle => Offer is null
        ? null
        : Phase == UpdatePhase.Downloading
            ? Total > 0 ? $"Downloading Update… {Received * 100 / Total}%" : "Downloading Update…"
            : $"Update to {Offer.Version}…";

    /// <summary>
    /// The menu item: open the window and get on with it. A zip already
    /// downloaded and checked is shown again rather than fetched twice.
    /// </summary>
    public void BeginFromMenu()
    {
        ShowWindow?.Invoke();
        switch (Phase)
        {
            case UpdatePhase.Ready when ReadyFile is not null && File.Exists(ReadyFile):
                ShowInExplorer();
                break;
            case UpdatePhase.Available or UpdatePhase.Failed or UpdatePhase.Ready:
                _ = DownloadAsync();
                break;
        }
    }

    // MARK: - Downloading

    /// <summary>
    /// The file's name in Downloads carries the version, so the person can
    /// tell it from older ones: Pauselet-1.4.0-windows-x64.zip.
    /// </summary>
    private string DestinationFor(UpdateOffer offer) =>
        Path.Combine(_folder, $"Pauselet-{offer.Version}-windows-x64.zip");

    public async Task DownloadAsync()
    {
        if (Offer is not { } offer || Phase == UpdatePhase.Downloading) return;
        var destination = DestinationFor(offer);

        // Already downloaded earlier (and still intact): no second download.
        if (File.Exists(destination) && SafeSha256(destination) == offer.Asset.Sha256)
        {
            SetReady(destination);
            return;
        }

        _download = new CancellationTokenSource();
        Phase = UpdatePhase.Downloading;
        Received = 0;
        Total = offer.Asset.Size;
        Error = null;
        Changed?.Invoke();

        // Created on the UI thread, so its reports come back here.
        var progress = new Progress<(long Received, long Total)>(value =>
        {
            if (Phase != UpdatePhase.Downloading) return;
            Received = value.Received;
            Total = value.Total;
            Changed?.Invoke();
        });
        try
        {
            Directory.CreateDirectory(_folder);
            await UpdateFeed.DownloadAsync(offer.Asset, destination, _strict, UserAgent, progress, _download.Token);
            Log.Line($"update {offer.Version} downloaded and checked: {destination}");
            SetReady(destination);
        }
        catch (OperationCanceledException) when (_download.IsCancellationRequested)
        {
            Phase = UpdatePhase.Available;
            Changed?.Invoke();
        }
        catch (Exception exception)
        {
            Log.Error("update download failed", exception);
            Error = exception is UpdateException
                ? exception.Message
                : "The download failed. Check the connection and try again.";
            Phase = UpdatePhase.Failed;
            Changed?.Invoke();
        }
        finally
        {
            _download.Dispose();
            _download = null;
        }
    }

    public void CancelDownload() => _download?.Cancel();

    private void SetReady(string file)
    {
        ReadyFile = file;
        Phase = UpdatePhase.Ready;
        Changed?.Invoke();
        ShowInExplorer();
    }

    private static string? SafeSha256(string path)
    {
        try
        {
            return UpdateFeed.Sha256Of(path);
        }
        catch
        {
            return null;
        }
    }

    // MARK: - After the download

    /// <summary>Opens the Downloads folder with the zip selected.</summary>
    public void ShowInExplorer()
    {
        if (!_opensResult || ReadyFile is null) return;
        try
        {
            // One string with the path alone in quotes: Explorer does not
            // understand the quoting an argument list would apply.
            Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{ReadyFile}\"")
            {
                UseShellExecute = true,
            });
        }
        catch (Exception exception)
        {
            Log.Error("could not show the update in Explorer", exception);
        }
    }

    /// <summary>The folder the running copy is in, for the instructions.</summary>
    public static string InstalledFolder => AppContext.BaseDirectory.TrimEnd('\\', '/');

    /// <summary>The user's Downloads folder, wherever they have moved it.</summary>
    private static string DownloadsFolder()
    {
        var downloads = new Guid("374DE290-123F-4565-9164-39C4925E467B");
        try
        {
            if (SHGetKnownFolderPath(downloads, 0, IntPtr.Zero, out var path) == 0 && !string.IsNullOrEmpty(path))
            {
                return path;
            }
        }
        catch
        {
            // Fall through to the usual place.
        }
        return Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.UserProfile), "Downloads");
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHGetKnownFolderPath(
        [MarshalAs(UnmanagedType.LPStruct)] Guid id, uint flags, IntPtr token,
        [MarshalAs(UnmanagedType.LPWStr)] out string path);
}
