using NodaTime;
using Pauselet.Core;
using Xunit;

namespace Pauselet.Core.Tests;

/// <summary>
/// When the app may ask for a store rating: only of someone who has really
/// used it, once per version, and months apart.
/// (Mirrors Tests/ReminderCoreTests/RatingPromptTests.swift.)
/// </summary>
public class RatingPromptTests : IDisposable
{
    private static readonly Instant Now = Instant.FromUnixTimeSeconds(1_770_000_000);
    private static readonly DateTimeZone Utc = DateTimeZone.Utc;
    private static readonly Guid ReminderId = Guid.NewGuid();

    private readonly string _folder =
        Path.Combine(Path.GetTempPath(), "pauselet-rating-tests-" + Guid.NewGuid());

    public void Dispose()
    {
        try { Directory.Delete(_folder, recursive: true); } catch { }
    }

    private string FilePath => Path.Combine(_folder, RatingPrompter.FileName);

    private static ReminderEvent Event(ReminderEvent.Outcome outcome, double daysAgo) => new()
    {
        ReminderId = ReminderId,
        ReminderTitle = "Tilt Back",
        Date = Now - Duration.FromSeconds(daysAgo * 86_400),
        EventOutcome = outcome,
    };

    /// <summary><paramref name="count"/> completions spread evenly over the last <paramref name="days"/> days.</summary>
    private static List<ReminderEvent> Completions(int count, int days) =>
        Enumerable.Range(0, count)
            .Select(i => Event(ReminderEvent.Outcome.Completed, i % days + 0.25))
            .ToList();

    private static bool ShouldAsk(
        IReadOnlyList<ReminderEvent> events,
        RatingPrompt.Record? record = null,
        string version = "1.5.0") =>
        RatingPrompt.ShouldAsk(record ?? new RatingPrompt.Record(), version, events, Now, Utc);

    // MARK: - Earning it

    [Fact]
    public void AsksOnceTheAppHasBeenUsedEnough()
    {
        Assert.True(ShouldAsk(Completions(20, days: 5)));
    }

    [Fact]
    public void ANewInstallIsNotAsked()
    {
        Assert.False(ShouldAsk([]));
    }

    [Fact]
    public void NineteenCompletionsAreNotEnough()
    {
        Assert.False(ShouldAsk(Completions(19, days: 7)));
    }

    /// <summary>Twenty ticks in one afternoon is a trial, not a habit.</summary>
    [Fact]
    public void CompletionsMustFallOnFiveDifferentDays()
    {
        Assert.False(ShouldAsk(Completions(40, days: 4)));
        Assert.True(ShouldAsk(Completions(40, days: 5)));
    }

    [Fact]
    public void OnlyCompletionsCount()
    {
        var events = Completions(19, days: 6);
        foreach (var outcome in new[]
        {
            ReminderEvent.Outcome.Fired, ReminderEvent.Outcome.Snoozed,
            ReminderEvent.Outcome.Dismissed, ReminderEvent.Outcome.Missed,
        })
        {
            events.AddRange(Enumerable.Range(0, 10).Select(i => Event(outcome, i)));
        }
        Assert.False(ShouldAsk(events));
        events.Add(Event(ReminderEvent.Outcome.Completed, 0.1));
        Assert.True(ShouldAsk(events));
    }

    /// <summary>History stamped after "now" (the clock was moved back) proves nothing.</summary>
    [Fact]
    public void CompletionsInTheFutureAreIgnored()
    {
        var future = Enumerable.Range(0, 30)
            .Select(i => Event(ReminderEvent.Outcome.Completed, -(i + 1)))
            .ToList();
        Assert.False(ShouldAsk(future));
    }

    // MARK: - Not nagging

    [Fact]
    public void AVersionAsksOnlyOnce()
    {
        var record = new RatingPrompt.Record
        {
            LastAskedVersion = "1.5.0", LastAskedAt = Now - Duration.FromDays(400),
        };
        Assert.False(ShouldAsk(Completions(60, days: 30), record, version: "1.5.0"));
        Assert.True(ShouldAsk(Completions(60, days: 30), record, version: "1.5.1"));
    }

    [Fact]
    public void ANewVersionStillWaitsOutTheGap()
    {
        var events = Completions(60, days: 30);
        var recent = new RatingPrompt.Record
        {
            LastAskedVersion = "1.4.0", LastAskedAt = Now - Duration.FromDays(119),
        };
        Assert.False(ShouldAsk(events, recent));
        var longAgo = new RatingPrompt.Record
        {
            LastAskedVersion = "1.4.0", LastAskedAt = Now - Duration.FromDays(120),
        };
        Assert.True(ShouldAsk(events, longAgo));
    }

    [Fact]
    public void AnAskStampedInTheFutureCountsAsJustAsked()
    {
        var record = new RatingPrompt.Record
        {
            LastAskedVersion = "1.4.0", LastAskedAt = Now + Duration.FromDays(10),
        };
        Assert.False(ShouldAsk(Completions(60, days: 30), record));
    }

    /// <summary>Windows only: the Store says when a rating was submitted.</summary>
    [Fact]
    public void SomeoneWhoHasRatedIsNeverAskedAgain()
    {
        var record = new RatingPrompt.Record
        {
            LastAskedVersion = "1.4.0", LastAskedAt = Now - Duration.FromDays(400), HasRated = true,
        };
        Assert.False(ShouldAsk(Completions(60, days: 30), record));
    }

    // MARK: - The prompter

    [Fact]
    public void RecordingAnAskUsesUpTheVersionsTurnAndSurvivesARestart()
    {
        var clock = Now;
        var events = Completions(30, days: 10);
        var prompter = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.5.0", FilePath, () => clock, Utc);
        Assert.True(prompter.ShouldAsk(events));

        prompter.RecordAsked();
        Assert.Equal(
            new RatingPrompt.Record { LastAskedVersion = "1.5.0", LastAskedAt = Now },
            prompter.Record);
        Assert.False(prompter.ShouldAsk(events));

        // The next version reads the same file, and waits out the gap.
        var next = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.6.0", FilePath, () => clock, Utc);
        Assert.Equal(prompter.Record, next.Record);
        Assert.False(next.ShouldAsk(events));
        clock = Now + Duration.FromDays(121);
        Assert.True(next.ShouldAsk([.. events, .. Completions(5, days: 5)]));
    }

    [Fact]
    public void ARatingIsRememberedAcrossARestart()
    {
        var first = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.5.0", FilePath, () => Now, Utc);
        first.RecordAsked();
        first.RecordRated();

        var later = new RatingPrompter(
            RatingPromptMode.WhenEarned, "2.0.0", FilePath,
            () => Now + Duration.FromDays(1000), Utc);
        Assert.True(later.Record.HasRated);
        Assert.Equal("1.5.0", later.Record.LastAskedVersion);
        Assert.False(later.ShouldAsk(Completions(60, days: 30)));
    }

    /// <summary>
    /// The Store could not show the dialog (offline, an error): this version
    /// does not try again, but the next one is not held to the 120 days.
    /// </summary>
    [Fact]
    public void AnAttemptTheStoreCouldNotShowSpendsOnlyThisVersion()
    {
        var events = Completions(30, days: 10);
        var earlier = Now - Duration.FromDays(400);
        Directory.CreateDirectory(_folder);
        var first = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.5.0", FilePath, () => earlier, Utc);
        first.RecordAsked();

        var prompter = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.6.0", FilePath, () => Now, Utc);
        Assert.True(prompter.ShouldAsk(events));
        prompter.RecordAttempt();
        Assert.Equal("1.6.0", prompter.Record.LastAskedVersion);
        Assert.Equal(earlier, prompter.Record.LastAskedAt);
        Assert.False(prompter.ShouldAsk(events));

        var next = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.6.1", FilePath, () => Now + Duration.FromDays(7), Utc);
        Assert.True(next.ShouldAsk(events));
    }

    [Fact]
    public void AnUnreadableFileCountsAsNothingAskedYet()
    {
        Directory.CreateDirectory(_folder);
        File.WriteAllText(FilePath, "{ not json");
        var prompter = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.5.0", FilePath, () => Now, Utc);
        Assert.Equal(new RatingPrompt.Record(), prompter.Record);

        // And the next ask replaces it with a good one.
        prompter.RecordAsked();
        var reread = new RatingPrompter(
            RatingPromptMode.WhenEarned, "1.5.0", FilePath, () => Now, Utc);
        Assert.Equal("1.5.0", reread.Record.LastAskedVersion);
    }

    [Fact]
    public void OffNeverAsksAndAlwaysAlwaysDoes()
    {
        var events = Completions(30, days: 10);
        var off = new RatingPrompter(RatingPromptMode.Off, "1.5.0", FilePath, () => Now, Utc);
        Assert.False(off.ShouldAsk(events));

        var always = new RatingPrompter(RatingPromptMode.Always, "1.5.0", FilePath, () => Now, Utc);
        Assert.True(always.ShouldAsk([]));
        always.RecordAsked();
        Assert.True(always.ShouldAsk([]));
    }

    [Fact]
    public void OnlyAStoreBuildAsksUnlessTheEnvironmentSaysOtherwise()
    {
        Assert.Equal(RatingPromptMode.WhenEarned, RatingPrompter.ModeFor(true, null));
        Assert.Equal(RatingPromptMode.Off, RatingPrompter.ModeFor(false, null));
        Assert.Equal(RatingPromptMode.Off, RatingPrompter.ModeFor(true, "off"));
        Assert.Equal(RatingPromptMode.Always, RatingPrompter.ModeFor(false, " Always "));
        Assert.Equal(RatingPromptMode.Off, RatingPrompter.ModeFor(false, "yes"));
    }
}
