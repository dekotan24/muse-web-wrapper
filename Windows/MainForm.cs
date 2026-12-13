using System.Diagnostics;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace MuseWrapper;

/// <summary>
/// One tab per AI web service (Muse / ChatGPT / Claude).
/// Each tab owns its own WebView2 and its own persistent profile folder,
/// so logins survive restarts and the services stay separate.
/// The Muse tab keeps using the profile folder of the previous
/// single-service version, so its existing sign-in is not lost.
/// Tabs are created up front but each WebView2 is initialised (and its
/// home page loaded) only when the tab is first selected.
/// </summary>
public sealed class MainForm : Form
{
    private sealed record ServiceTab(string Title, string HomeUrl, string ProfileFolderName);

    private static readonly ServiceTab[] Services =
    {
        // ProfileFolderName "" = the legacy root folder used by v1.0 for Muse.
        new("Muse", "https://muse.ai/", ""),
        new("ChatGPT", "https://chatgpt.com/", "ChatGPT"),
        new("Claude", "https://claude.ai/", "Claude"),
    };

    private readonly TabControl _tabs = new() { Dock = DockStyle.Fill };
    private readonly Dictionary<TabPage, (ServiceTab Service, WebView2 View, bool Started, bool HandlersAttached)> _pages = new();

    public MainForm()
    {
        Text = "AI Wrapper";
        Width = 1280;
        Height = 860;
        StartPosition = FormStartPosition.CenterScreen;

        foreach (var service in Services)
        {
            var page = new TabPage(service.Title);
            var view = new WebView2 { Dock = DockStyle.Fill };
            page.Controls.Add(view);
            _pages[page] = (service, view, false, false);
            _tabs.TabPages.Add(page);
        }

        Controls.Add(_tabs);
        _tabs.SelectedIndexChanged += async (_, _) => await StartSelectedTabAsync();
        Load += async (_, _) => await StartSelectedTabAsync();
    }

    private async Task StartSelectedTabAsync()
    {
        if (_tabs.SelectedTab is not { } page || !_pages.TryGetValue(page, out var entry))
            return;
        if (entry.Started)
        {
            // Already running: just refresh the window caption for this tab.
            if (entry.View.CoreWebView2 is { } running)
                Text = running.DocumentTitle ?? "AI Wrapper";
            return;
        }
        _pages[page] = (entry.Service, entry.View, true, entry.HandlersAttached);

        try
        {
            string baseFolder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "MuseWrapper", "WebView2");
            string userDataFolder = entry.Service.ProfileFolderName.Length == 0
                ? baseFolder
                : Path.Combine(baseFolder, entry.Service.ProfileFolderName);
            Directory.CreateDirectory(userDataFolder);

            var env = await CoreWebView2Environment.CreateAsync(null, userDataFolder);
            if (IsDisposed || entry.View.IsDisposed)
                return;
            await entry.View.EnsureCoreWebView2Async(env);
            if (IsDisposed || entry.View.IsDisposed)
                return;

            var core = entry.View.CoreWebView2;
            core.Settings.AreDevToolsEnabled = true;
            core.Settings.IsStatusBarEnabled = false;

            if (!entry.HandlersAttached)
            {
                _pages[page] = (entry.Service, entry.View, true, true);
                core.NavigationStarting += OnNavigationStarting;
                core.NewWindowRequested += (sender, e) => OnNewWindowRequested(entry.View, e);
                core.DocumentTitleChanged += (_, _) =>
                {
                    if (!IsDisposed && _tabs.SelectedTab == page)
                        Text = core.DocumentTitle ?? "AI Wrapper";
                };
            }

            core.Navigate(entry.Service.HomeUrl);
        }
        catch (Exception ex)
        {
            // Allow a retry on the next selection change. HandlersAttached
            // is preserved so a retry never registers a handler twice.
            var current = _pages[page];
            _pages[page] = (current.Service, current.View, false, current.HandlersAttached);
            if (!IsDisposed)
            {
                MessageBox.Show(
                    "WebView2 could not be started.\r\n" + ex.Message,
                    entry.Service.Title, MessageBoxButtons.OK, MessageBoxIcon.Error);
            }
        }
    }

    private void OnNavigationStarting(object? sender, CoreWebView2NavigationStartingEventArgs e)
    {
        // Non-web schemes (mailto:, tel:, ...) go to the OS handler.
        if (!IsWebUri(e.Uri))
        {
            e.Cancel = true;
            OpenExternal(e.Uri);
        }
    }

    private static void OnNewWindowRequested(WebView2 view, CoreWebView2NewWindowRequestedEventArgs e)
    {
        // Keep target=_blank links inside the same tab; non-web schemes go outside.
        e.Handled = true;
        if (IsWebUri(e.Uri))
        {
            view.CoreWebView2.Navigate(e.Uri);
        }
        else
        {
            OpenExternal(e.Uri);
        }
    }

    private static bool IsWebUri(string uri) =>
        Uri.TryCreate(uri, UriKind.Absolute, out var u) &&
        (u.Scheme == Uri.UriSchemeHttp || u.Scheme == Uri.UriSchemeHttps);

    private static void OpenExternal(string uri)
    {
        try
        {
            Process.Start(new ProcessStartInfo(uri) { UseShellExecute = true });
        }
        catch
        {
            // Nothing sensible to do if the OS has no handler; stay silent.
        }
    }
}
