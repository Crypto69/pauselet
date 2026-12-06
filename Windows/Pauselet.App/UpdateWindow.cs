using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using Pauselet.Core;

namespace Pauselet.App;

/// <summary>
/// The "Update available" window: what is new, the download's progress, and
/// what to do once the zip is ready. Closing it does not stop the download;
/// the tray menu item shows the percentage meanwhile. (Mirrors
/// UpdateWindow.swift.)
/// </summary>
internal sealed class UpdateWindow : Window
{
    private readonly Updater _updater;
    private readonly StackPanel _body = new();
    /// <summary>The parts that follow the download; the rest is built once per offer.</summary>
    private readonly ContentControl _status = new() { Margin = new Thickness(0, 14, 0, 0) };
    private readonly StackPanel _buttons = new() { Orientation = Orientation.Horizontal };
    private UpdateOffer? _shownOffer;
    private UpdatePhase? _shownPhase;
    private ProgressBar? _progress;
    private TextBlock? _progressText;

    public UpdateWindow(Updater updater)
    {
        _updater = updater;
        Title = "Pauselet Update";
        Width = 480;
        SizeToContent = SizeToContent.Height;
        ResizeMode = ResizeMode.NoResize;
        WindowStartupLocation = WindowStartupLocation.CenterScreen;
        Background = Theme.Brush(Theme.Current.WindowBackground);
        Ui.ApplyThemeChrome(this);

        _body.Margin = new Thickness(20);
        Content = _body;
        Refresh();
        _updater.Changed += Refresh;
        Closed += (_, _) => _updater.Changed -= Refresh;
    }

    /// <summary>
    /// Follows the updater. Progress only moves the bar, so the notes keep
    /// their scroll position and the buttons their focus while downloading.
    /// </summary>
    private void Refresh()
    {
        if (_shownPhase is null || _updater.Offer != _shownOffer)
        {
            Build();
        }
        else if (_updater.Phase == _shownPhase && _progress is not null && _progressText is not null)
        {
            ShowProgress();
            return;
        }
        _shownPhase = _updater.Phase;
        var palette = Theme.Current;
        if (_updater.Offer is { } offer)
        {
            _status.Content = Status(palette, offer);
            _status.Visibility = _status.Content is null ? Visibility.Collapsed : Visibility.Visible;
            _buttons.Children.Clear();
            foreach (var button in Buttons())
            {
                button.Margin = new Thickness(8, 0, 0, 0);
                _buttons.Children.Add(button);
            }
        }
    }

    private void ShowProgress()
    {
        _progress!.Maximum = Math.Max(1, _updater.Total);
        _progress.Value = _updater.Received;
        _progress.IsIndeterminate = _updater.Total <= 0;
        _progressText!.Text = _updater.Total > 0
            ? $"Downloading… {Megabytes(_updater.Received)} of {Megabytes(_updater.Total)}"
            : $"Downloading… {Megabytes(_updater.Received)}";
    }

    private void Build()
    {
        var palette = Theme.Current;
        _body.Children.Clear();
        // The buttons row outlives the footer it sat in; WPF refuses to give
        // an element a second parent.
        (_buttons.Parent as Panel)?.Children.Remove(_buttons);
        _shownOffer = _updater.Offer;

        if (_updater.Offer is not { } offer)
        {
            _body.Children.Add(Header(palette, null, $"Pauselet {_updater.CurrentVersion} is the newest version."));
            var close = Button("Close", isDefault: true);
            close.Click += (_, _) => Close();
            close.HorizontalAlignment = HorizontalAlignment.Right;
            close.Margin = new Thickness(0, 14, 0, 0);
            _body.Children.Add(close);
            return;
        }

        _body.Children.Add(Header(
            palette, "Update available",
            $"Pauselet {offer.Version} is available. You have {_updater.CurrentVersion}."
        ));

        if (offer.Notes.Length > 0)
        {
            _body.Children.Add(new TextBlock
            {
                Text = "What's new",
                FontSize = 12,
                FontWeight = FontWeights.SemiBold,
                Foreground = Theme.Brush(palette.Foreground),
                Margin = new Thickness(0, 14, 0, 6),
            });
            var notes = new TextBlock
            {
                FontSize = 12,
                TextWrapping = TextWrapping.Wrap,
                Foreground = Theme.Brush(palette.Foreground),
                Margin = new Thickness(10),
            };
            AddMarkdown(notes.Inlines, UpdateFeed.Readable(offer.Notes), palette);
            _body.Children.Add(new Border
            {
                Background = Theme.Brush(palette.CardBackground),
                BorderBrush = Theme.Brush(palette.Divider),
                BorderThickness = new Thickness(1),
                CornerRadius = new CornerRadius(6),
                Height = 200,
                Child = new ScrollViewer
                {
                    VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
                    Content = notes,
                },
            });
        }

        _body.Children.Add(_status);

        var footer = new DockPanel { Margin = new Thickness(0, 16, 0, 0), LastChildFill = false };
        // The accent, not WPF's default link blue, which barely reads on the
        // dark window.
        var page = new Hyperlink(new Run("Release page"))
        {
            NavigateUri = offer.ReleasePage,
            Foreground = Theme.Brush(palette.Accent),
        };
        page.RequestNavigate += (_, e) => Open(e.Uri);
        var pageText = new TextBlock(page) { FontSize = 12, VerticalAlignment = VerticalAlignment.Center };
        pageText.ToolTip = offer.ReleasePage.AbsoluteUri;
        DockPanel.SetDock(pageText, Dock.Left);
        footer.Children.Add(pageText);
        DockPanel.SetDock(_buttons, Dock.Right);
        footer.Children.Add(_buttons);
        _body.Children.Add(footer);
    }

    private static FrameworkElement Header(Theme.Palette palette, string? title, string line)
    {
        var header = new DockPanel();
        if (SettingsWindow.LoadAppIcon() is { } icon)
        {
            var image = new Image { Source = icon, Width = 56, Height = 56, Margin = new Thickness(0, 0, 14, 0) };
            DockPanel.SetDock(image, Dock.Left);
            header.Children.Add(image);
        }
        var text = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        if (title is not null)
        {
            text.Children.Add(new TextBlock
            {
                Text = title,
                FontSize = 15,
                FontWeight = FontWeights.SemiBold,
                Foreground = Theme.Brush(palette.Foreground),
            });
        }
        text.Children.Add(new TextBlock
        {
            Text = line,
            FontSize = title is null ? 13 : 12,
            TextWrapping = TextWrapping.Wrap,
            Margin = new Thickness(0, title is null ? 0 : 3, 0, 0),
            Foreground = Theme.Brush(title is null ? palette.Foreground : palette.SecondaryForeground),
        });
        header.Children.Add(text);
        return header;
    }

    private FrameworkElement? Status(Theme.Palette palette, UpdateOffer offer)
    {
        _progress = null;
        _progressText = null;
        switch (_updater.Phase)
        {
            case UpdatePhase.Idle or UpdatePhase.Available:
                return offer.Asset.Size > 0
                    ? Secondary($"The download is {Megabytes(offer.Asset.Size)}.", palette)
                    : null;
            case UpdatePhase.Downloading:
                var stack = new StackPanel();
                _progress = new ProgressBar
                {
                    Height = 6,
                    Minimum = 0,
                    Foreground = Theme.Brush(palette.Accent),
                };
                stack.Children.Add(_progress);
                _progressText = Secondary("", palette);
                _progressText.Margin = new Thickness(0, 6, 0, 0);
                stack.Children.Add(_progressText);
                ShowProgress();
                return stack;
            case UpdatePhase.Ready:
                return Message(
                    "✔", Color.FromRgb(0x2E, 0xA0, 0x43),
                    "Downloaded and checked. It is selected in the Explorer window. "
                    + "Quit Pauselet, extract the zip (right-click it, Extract All), and run "
                    + "Pauselet.exe from the new folder. Your reminders stay as they are: they "
                    + $"are kept in your profile, not beside the app. The old copy is in {Updater.InstalledFolder}; "
                    + "delete it once the new one is running.",
                    palette
                );
            case UpdatePhase.Failed:
                return Message(
                    "⚠", Color.FromRgb(0xE0, 0x8A, 0x00),
                    (_updater.Error ?? "The download failed.") + " You can also download it from the release page.",
                    palette
                );
            default:
                return null;
        }
    }

    private IEnumerable<Button> Buttons()
    {
        switch (_updater.Phase)
        {
            case UpdatePhase.Idle or UpdatePhase.Available:
            {
                var close = Button("Close", isCancel: true);
                close.Click += (_, _) => Close();
                var download = Button("Download Update", isDefault: true);
                download.Click += async (_, _) => await _updater.DownloadAsync();
                return [close, download];
            }
            case UpdatePhase.Downloading:
            {
                var close = Button("Close");
                close.Click += (_, _) => Close();
                var cancel = Button("Cancel Download", isCancel: true);
                cancel.Click += (_, _) => _updater.CancelDownload();
                return [close, cancel];
            }
            case UpdatePhase.Ready:
            {
                var show = Button("Show in Explorer");
                show.Click += (_, _) => _updater.ShowInExplorer();
                var quit = Button("Quit Pauselet", isDefault: true);
                quit.Click += (_, _) => Application.Current.Shutdown();
                return [show, quit];
            }
            default:
            {
                var close = Button("Close", isCancel: true);
                close.Click += (_, _) => Close();
                var retry = Button("Try Again", isDefault: true);
                retry.Click += async (_, _) => await _updater.DownloadAsync();
                return [close, retry];
            }
        }
    }

    private static Button Button(string text, bool isDefault = false, bool isCancel = false) => new()
    {
        Content = text,
        Padding = new Thickness(14, 6, 14, 6),
        IsDefault = isDefault,
        IsCancel = isCancel,
    };

    private static TextBlock Secondary(string text, Theme.Palette palette) => new()
    {
        Text = text,
        FontSize = 12,
        TextWrapping = TextWrapping.Wrap,
        Foreground = Theme.Brush(palette.SecondaryForeground),
    };

    private static FrameworkElement Message(string glyph, Color color, string text, Theme.Palette palette)
    {
        var row = new DockPanel();
        var mark = new TextBlock
        {
            Text = glyph,
            FontSize = 13,
            Foreground = new SolidColorBrush(color),
            Margin = new Thickness(0, 0, 8, 0),
        };
        DockPanel.SetDock(mark, Dock.Left);
        row.Children.Add(mark);
        row.Children.Add(new TextBlock
        {
            Text = text,
            FontSize = 12,
            TextWrapping = TextWrapping.Wrap,
            Foreground = Theme.Brush(palette.Foreground),
        });
        return row;
    }

    private static string Megabytes(long bytes) => $"{bytes / 1_000_000.0:0.0} MB";

    private static void Open(Uri uri)
    {
        if (uri.Scheme != Uri.UriSchemeHttps) return;
        try
        {
            Process.Start(new ProcessStartInfo(uri.AbsoluteUri) { UseShellExecute = true });
        }
        catch (Exception exception)
        {
            Log.Error("could not open the release page", exception);
        }
    }

    // MARK: - Release notes

    /// <summary>
    /// Renders the inline Markdown that <see cref="UpdateFeed.Readable"/>
    /// leaves: **bold**, *italics*, `code` and [links](https://…). The notes
    /// are treated as text: nothing else in them is interpreted, and a link
    /// only opens if it is https.
    /// </summary>
    internal static void AddMarkdown(InlineCollection inlines, string text, Theme.Palette palette)
    {
        var lines = text.Split('\n');
        for (var l = 0; l < lines.Length; l++)
        {
            if (l > 0) inlines.Add(new LineBreak());
            var line = lines[l];
            var plain = new System.Text.StringBuilder();
            void Flush()
            {
                if (plain.Length == 0) return;
                inlines.Add(new Run(plain.ToString()));
                plain.Clear();
            }

            var i = 0;
            while (i < line.Length)
            {
                if (line.AsSpan(i).StartsWith("**") && line.IndexOf("**", i + 2, StringComparison.Ordinal) is var endBold and > 0)
                {
                    Flush();
                    inlines.Add(new Bold(new Run(line[(i + 2)..endBold])));
                    i = endBold + 2;
                }
                else if (line[i] == '*' && i + 1 < line.Length && line[i + 1] != ' '
                         && line.IndexOf('*', i + 1) is var endItalic and > 0)
                {
                    Flush();
                    inlines.Add(new Italic(new Run(line[(i + 1)..endItalic])));
                    i = endItalic + 1;
                }
                else if (line[i] == '`' && line.IndexOf('`', i + 1) is var endCode and > 0)
                {
                    Flush();
                    inlines.Add(new Run(line[(i + 1)..endCode]) { FontFamily = new FontFamily("Consolas") });
                    i = endCode + 1;
                }
                else if (line[i] == '[' && line.IndexOf("](", i, StringComparison.Ordinal) is var mid and > 0
                         && line.IndexOf(')', mid) is var endLink and > 0
                         && Uri.TryCreate(line[(mid + 2)..endLink], UriKind.Absolute, out var uri)
                         && uri.Scheme == Uri.UriSchemeHttps)
                {
                    Flush();
                    var link = new Hyperlink(new Run(line[(i + 1)..mid]))
                    {
                        NavigateUri = uri,
                        Foreground = Theme.Brush(palette.Accent),
                    };
                    link.RequestNavigate += (_, e) => Open(e.Uri);
                    inlines.Add(link);
                    i = endLink + 1;
                }
                else
                {
                    plain.Append(line[i]);
                    i++;
                }
            }
            Flush();
        }
    }
}
