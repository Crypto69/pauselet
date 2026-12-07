using System.Reflection;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Threading;
using Pauselet.Core;
using Windows.Services.Store;

namespace Pauselet.App;

/// <summary>
/// Asks for a rating in the Microsoft Store, a moment after a takeover ends
/// in Done.
///
/// The dialog is the Store's own: stars, an optional review, and it submits
/// without leaving Pauselet. <see cref="RatingPrompt"/> in the core decides
/// when asking has been earned; nothing in Windows rations the dialog, so
/// that rule is the only restraint.
///
/// Someone who is not signed in to the Microsoft Store is shown Microsoft's
/// sign-in window first; that is the Store's doing and cannot be told in
/// advance (seen in the VM, 2026-12-07).
///
/// It only exists in the Store build (<see cref="PackageInfo.IsPackaged"/>).
/// The zip build has no Store to be rated in, and
/// <see cref="CreateIfEnabled"/> returns null there.
/// </summary>
internal sealed class RatingRequest
{
    private readonly RatingPrompter _prompter;
    private DispatcherTimer? _pending;
    private bool _asking;

    /// <summary>
    /// Whether a reminder is on screen wanting an answer. Set by the overlay
    /// presenter; a request never lands on top of one.
    /// </summary>
    public Func<bool> IsInterrupting { get; set; } = () => false;

    private RatingRequest(RatingPrompter prompter) => _prompter = prompter;

    /// <summary>
    /// The requester for this build, or null when it is not the Store build.
    /// <c>PAUSELET_RATING_PROMPT=always</c> makes a packaged build ask after
    /// every finished takeover, for testing; <c>=off</c> silences it.
    /// </summary>
    public static RatingRequest? CreateIfEnabled()
    {
        // Never outside a package, whatever the environment says: see AskAsync.
        if (!PackageInfo.IsPackaged) return null;
        var mode = RatingPrompter.ModeFor(
            isStoreBuild: true,
            Environment.GetEnvironmentVariable("PAUSELET_RATING_PROMPT"));
        if (mode == RatingPromptMode.Off) return null;
        var version = Assembly.GetExecutingAssembly().GetName().Version?.ToString(3) ?? "";
        return new RatingRequest(new RatingPrompter(mode, version));
    }

    /// <summary>
    /// A takeover was just finished with Done and nothing is queued behind
    /// it. If the rating has been earned, ask once the screen has been handed
    /// back.
    /// </summary>
    public void TakeoverFinished(IReadOnlyList<ReminderEvent> events)
    {
        if (_pending is not null || _asking || !_prompter.ShouldAsk(events)) return;
        var timer = new DispatcherTimer { Interval = RatingPrompt.DelayAfterTakeover };
        timer.Tick += (_, _) =>
        {
            timer.Stop();
            _pending = null;
            // Something else came up in the meantime: leave it for the next
            // finished takeover, with this version's turn unspent.
            if (IsInterrupting()) return;
            _ = AskAsync();
        };
        _pending = timer;
        timer.Start();
    }

    /// <summary>
    /// <c>Pauselet.exe --rating-selftest</c> requests the dialog once,
    /// without the tray or the reminder engine, logs the Store's answer and
    /// exits. It does not touch the real record of what has been asked.
    ///
    /// Only a copy with the Store package's identity can show the dialog. To
    /// try a fresh build against an installed Store copy:
    /// <c>Invoke-CommandInDesktopPackage -PackageFamilyName
    /// ChristianVenter.Pauselet_gwv76hmfms3y2 -AppId Pauselet -Command
    /// path\to\Pauselet.exe -Args --rating-selftest</c>.
    /// </summary>
    public static bool RunSelfTestIfRequested(string[] args)
    {
        if (!args.Contains("--rating-selftest")) return false;
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        app.Startup += async (_, _) =>
        {
            var version = Assembly.GetExecutingAssembly().GetName().Version?.ToString(3) ?? "";
            // Kept out of the real record's way: a test must not use up a turn.
            var scratch = System.IO.Path.Combine(
                System.IO.Path.GetTempPath(), "pauselet-rating-selftest.json");
            Log.Line($"rating selftest: packaged={PackageInfo.IsPackaged}");
            await new RatingRequest(
                new RatingPrompter(RatingPromptMode.Always, version, scratch)
            ).AskAsync();
            app.Shutdown();
        };
        app.Run();
        return true;
    }

    private async Task AskAsync()
    {
        if (_asking) return;
        // Without a package identity the Store call does not fail, it takes
        // the whole process down (an access violation inside
        // Windows.ApplicationModel.Store.dll, seen 2026-12-07), and a dead
        // Pauselet delivers no reminders. So the zip build never gets here.
        if (!PackageInfo.IsPackaged)
        {
            Log.Line("rating: not a Store package, so nothing to ask");
            return;
        }
        _asking = true;
        // Recorded once the Store has answered, by what it says happened:
        // only a dialog that was shown spends the 120 days.
        var shown = false;
        Window? owner = null;
        try
        {
            // A desktop app has to say which window the Store's dialog
            // belongs to, and after a takeover Pauselet has none open. This
            // one is invisible and sits mid-screen so the dialog lands there.
            owner = new Window
            {
                Title = "Pauselet",
                Width = 1,
                Height = 1,
                WindowStyle = WindowStyle.None,
                ResizeMode = ResizeMode.NoResize,
                AllowsTransparency = true,
                Background = Brushes.Transparent,
                ShowInTaskbar = false,
                WindowStartupLocation = WindowStartupLocation.CenterScreen,
            };
            owner.Show();
            owner.Activate();

            var context = StoreContext.GetDefault();
            WinRT.Interop.InitializeWithWindow.Initialize(
                context, new WindowInteropHelper(owner).Handle);
            Log.Line("rating: asking the Store for its rating dialog");
            var result = await context.RequestRateAndReviewAppAsync();
            Log.Line($"rating: the Store answered {result.Status}");
            if (result.ExtendedError is { } error)
            {
                Log.Line($"rating: {error.GetType().Name} 0x{error.HResult:X8} {error.Message}");
            }
            // Succeeded: rated. CanceledByUser: the person saw the dialog,
            // or Microsoft's sign-in in front of it, and closed it. Either
            // way somebody was asked. NetworkError and Error: nobody was.
            shown = result.Status is StoreRateAndReviewStatus.Succeeded
                or StoreRateAndReviewStatus.CanceledByUser;
            if (shown) _prompter.RecordAsked();
            if (result.Status == StoreRateAndReviewStatus.Succeeded) _prompter.RecordRated();
        }
        catch (Exception exception)
        {
            // No Store on this PC, no licence for this copy, no network: the
            // person simply is not asked.
            Log.Error("rating request failed", exception);
        }
        finally
        {
            if (!shown) _prompter.RecordAttempt();
            owner?.Close();
            _asking = false;
        }
    }
}
