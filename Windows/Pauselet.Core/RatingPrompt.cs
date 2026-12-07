using System.Text.Json;
using NodaTime;

namespace Pauselet.Core;

/// <summary>
/// When Pauselet may ask for a rating in the store it was installed from.
/// (Mirrors RatingPrompt in Sources/ReminderCore/RatingPrompt.swift.)
///
/// The question itself is the Microsoft Store's own dialog, which the app
/// requests and which the Store draws. Unlike Apple's, nothing in Windows
/// limits how often it may be shown, so the restraint is all here: rarely,
/// and only to someone the app is evidently working for.
///
/// The moment is chosen by the caller: straight after the person presses
/// Done on a takeover, when an exercise session or a Critical break has just
/// been finished. Not when a takeover finishes by itself, which may be on an
/// empty desk, and never while a reminder is on screen.
/// </summary>
public static class RatingPrompt
{
    /// <summary>Completed reminders in History before the first request.</summary>
    public const int MinimumCompletions = 20;

    /// <summary>
    /// Different days those completions must fall on. Twenty ticks in one
    /// afternoon is someone trying the app; five days is someone using it.
    /// </summary>
    public const int MinimumActiveDays = 5;

    /// <summary>Days between two requests, whatever the version.</summary>
    public const int MinimumDaysBetweenAsks = 120;

    /// <summary>
    /// How long after the takeover closes before the request is made, so the
    /// screen is handed back first and the dialog arrives on its own.
    /// </summary>
    public static readonly TimeSpan DelayAfterTakeover = TimeSpan.FromSeconds(1.5);

    /// <summary>
    /// What has been asked so far. Kept outside <c>data.json</c>: it is not
    /// the user's data.
    /// </summary>
    public sealed record Record
    {
        /// <summary>The app version that last requested a rating.</summary>
        public string? LastAskedVersion { get; init; }
        public Instant? LastAskedAt { get; init; }

        /// <summary>
        /// The Store reported a rating was submitted. Windows only: Apple's
        /// sheet never says. Someone who has rated is not asked again.
        /// </summary>
        public bool HasRated { get; init; }
    }

    /// <summary>
    /// Whether to request a rating now, given History and what was asked
    /// before. All of: not rated already; enough completed reminders, spread
    /// over enough days; this version has not asked yet; and the last
    /// request, by any version, was long enough ago.
    /// </summary>
    public static bool ShouldAsk(
        Record record,
        string version,
        IReadOnlyList<ReminderEvent> events,
        Instant now,
        DateTimeZone zone)
    {
        if (record.HasRated) return false;
        if (record.LastAskedVersion is { } lastVersion && lastVersion == version)
        {
            return false;
        }
        if (record.LastAskedAt is { } lastAsked)
        {
            // A stamp in the future (the clock was moved) counts as "just
            // asked": waiting is the safe side to err on.
            if (now - lastAsked < Duration.FromDays(MinimumDaysBetweenAsks)) return false;
        }

        var completions = 0;
        var days = new HashSet<LocalDate>();
        foreach (var item in events)
        {
            if (item.EventOutcome != ReminderEvent.Outcome.Completed || item.Date > now) continue;
            completions += 1;
            days.Add(item.Date.InZone(zone).Date);
        }
        return completions >= MinimumCompletions && days.Count >= MinimumActiveDays;
    }
}

public enum RatingPromptMode
{
    /// <summary>This build never asks: it did not come from a store.</summary>
    Off,

    /// <summary>Asks when <see cref="RatingPrompt.ShouldAsk"/> says so.</summary>
    WhenEarned,

    /// <summary>Asks after every finished takeover, for testing the dialog.</summary>
    Always,
}

/// <summary>
/// Holds the rule and its record for one running app. The shell asks
/// <see cref="ShouldAsk"/> when a takeover ends in Done, and records the
/// outcome once the Store has answered: <see cref="RecordAsked"/> when the
/// dialog was shown, <see cref="RecordAttempt"/> when the Store could not
/// show it.
///
/// Only a dialog that was really shown spends the 120 days. One the Store
/// could not show (offline, an error) spends this version's turn and nothing
/// more, so the next version may ask again.
///
/// The record lives in <c>rating.json</c> beside <c>data.json</c>. A file
/// that cannot be read counts as nothing asked yet; one that cannot be
/// written still holds for this run.
/// </summary>
public sealed class RatingPrompter
{
    public RatingPromptMode Mode { get; }
    public RatingPrompt.Record Record { get; private set; }

    private readonly string _version;
    private readonly string _filePath;
    private readonly Func<Instant> _now;
    private readonly DateTimeZone _zone;

    public const string FileName = "rating.json";

    public RatingPrompter(
        RatingPromptMode mode,
        string version,
        string? filePath = null,
        Func<Instant>? now = null,
        DateTimeZone? zone = null)
    {
        Mode = mode;
        _version = version;
        _filePath = filePath ?? Path.Combine(DataLocation.Directory, FileName);
        _now = now ?? SystemClock.Instance.GetCurrentInstant;
        _zone = zone ?? SystemZone.Current;
        Record = Load(_filePath);
    }

    /// <summary>
    /// The mode for this launch, from the <c>PAUSELET_RATING_PROMPT</c>
    /// environment variable: <c>off</c> silences a Store build;
    /// <c>always</c> makes any build request the dialog after every finished
    /// takeover, which is how it is tested.
    /// </summary>
    public static RatingPromptMode ModeFor(bool isStoreBuild, string? environmentValue) =>
        environmentValue?.Trim().ToLowerInvariant() switch
        {
            "off" => RatingPromptMode.Off,
            "always" => RatingPromptMode.Always,
            _ => isStoreBuild ? RatingPromptMode.WhenEarned : RatingPromptMode.Off,
        };

    /// <summary>
    /// Whether a takeover that just ended in Done should be followed by a
    /// rating request.
    /// </summary>
    public bool ShouldAsk(IReadOnlyList<ReminderEvent> events) => Mode switch
    {
        RatingPromptMode.Off => false,
        RatingPromptMode.Always => true,
        _ => RatingPrompt.ShouldAsk(Record, _version, events, _now(), _zone),
    };

    /// <summary>The request is being made now: this version has had its turn.</summary>
    public void RecordAsked()
    {
        Record = Record with { LastAskedVersion = _version, LastAskedAt = _now().RoundedToSecond() };
        Save();
    }

    /// <summary>
    /// The Store could not show the dialog. This version does not try again,
    /// which would mean an error after every takeover, but the 120 days are
    /// not spent: nobody was asked.
    /// </summary>
    public void RecordAttempt()
    {
        Record = Record with { LastAskedVersion = _version };
        Save();
    }

    /// <summary>The Store said a rating was submitted: never ask again.</summary>
    public void RecordRated()
    {
        Record = Record with { HasRated = true };
        Save();
    }

    private static RatingPrompt.Record Load(string path)
    {
        try
        {
            if (!File.Exists(path)) return new RatingPrompt.Record();
            using var document = JsonDocument.Parse(File.ReadAllBytes(path));
            var root = document.RootElement;
            return new RatingPrompt.Record
            {
                LastAskedVersion =
                    root.TryGetProperty("lastAskedVersion", out var version)
                    && version.ValueKind == JsonValueKind.String
                        ? version.GetString()
                        : null,
                LastAskedAt =
                    root.TryGetProperty("lastAskedAt", out var date)
                    && date.ValueKind == JsonValueKind.Number
                        ? Instant.FromUnixTimeSeconds((long)Math.Round(date.GetDouble()))
                        : null,
                HasRated =
                    root.TryGetProperty("hasRated", out var rated)
                    && rated.ValueKind == JsonValueKind.True,
            };
        }
        catch
        {
            return new RatingPrompt.Record();
        }
    }

    private void Save()
    {
        try
        {
            using var stream = new MemoryStream();
            using (var writer = new Utf8JsonWriter(stream, new JsonWriterOptions { Indented = true }))
            {
                writer.WriteStartObject();
                writer.WriteBoolean("hasRated", Record.HasRated);
                if (Record.LastAskedAt is { } date)
                {
                    writer.WriteNumber("lastAskedAt", date.ToUnixTimeSeconds());
                }
                if (Record.LastAskedVersion is { } version)
                {
                    writer.WriteString("lastAskedVersion", version);
                }
                writer.WriteEndObject();
            }
            if (Path.GetDirectoryName(_filePath) is { Length: > 0 } directory)
            {
                Directory.CreateDirectory(directory);
            }
            // Written whole or not at all, like data.json.
            var temporary = _filePath + ".tmp";
            File.WriteAllBytes(temporary, stream.ToArray());
            File.Move(temporary, _filePath, overwrite: true);
        }
        catch
        {
            // The record still holds in memory for this run.
        }
    }
}
