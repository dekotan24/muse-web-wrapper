using System.Diagnostics;
using System.Text.Json;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace MuseWrapper;

/// <summary>
/// One tab per AI web service (Muse / ChatGPT / Claude / Gemini), plus
/// a Settings tab where the user can show/hide services and change
/// the tab order. Settings are saved to settings.json under
/// %LOCALAPPDATA%\MuseWrapper\ and apply immediately; tab pages and
/// their WebView2 instances are cached per service, so changing the
/// settings never loses a loaded page or a sign-in.
///
/// Each service tab owns its own persistent WebView2 profile folder,
/// so logins survive restarts and the services stay separate. The
/// Muse tab keeps using the profile folder of the first
/// single-service version, so its existing sign-in is not lost.
/// A service's WebView2 is initialised (and its home page loaded)
/// only when its tab is first selected.
/// </summary>
public sealed class MainForm : Form
{
    private sealed record ServiceTab(string Id, string Title, string HomeUrl, string ProfileFolderName);

    private static readonly ServiceTab[] AllServices =
    {
        // ProfileFolderName "" = the legacy root folder used by v1.0 for Muse.
        new("muse", "Muse", "https://muse.ai/", ""),
        new("chatgpt", "ChatGPT", "https://chatgpt.com/", "ChatGPT"),
        new("claude", "Claude", "https://claude.ai/", "Claude"),
        new("gemini", "Gemini", "https://gemini.google.com/app", "Gemini"),
    };

    private sealed class TabSettings
    {
        public List<string> Order { get; set; } = new();
        public List<string> Hidden { get; set; } = new();
    }

    private sealed class PageState
    {
        public required ServiceTab Service { get; init; }
        public required TabPage Page { get; init; }
        public required WebView2 View { get; init; }
        public bool Started { get; set; }
        public bool HandlersAttached { get; set; }
    }

    private readonly TabControl _tabs = new() { Dock = DockStyle.Fill };
    private readonly Dictionary<string, PageState> _pages = new();
    private readonly TabPage _settingsPage = new("設定");
    private readonly ListView _settingsList = new()
    {
        CheckBoxes = true,
        FullRowSelect = true,
        MultiSelect = false,
        View = View.Details,
        HeaderStyle = ColumnHeaderStyle.None,
        Dock = DockStyle.Fill,
    };
    private bool _updatingSettingsList;
    private bool _initialized;
    private bool _rebuildingTabs;
    private TabSettings _settings = new();

    public MainForm()
    {
        Text = "AI Wrapper";
        Width = 1280;
        Height = 860;
        StartPosition = FormStartPosition.CenterScreen;

        _settings = LoadSettings();

        foreach (var service in AllServices)
        {
            var page = new TabPage(service.Title);
            var view = new WebView2 { Dock = DockStyle.Fill };
            page.Controls.Add(view);
            _pages[service.Id] = new PageState { Service = service, Page = page, View = view };
        }

        BuildSettingsPage();
        Controls.Add(_tabs);
        RebuildTabs(selectSettings: false);
        _tabs.SelectedIndexChanged += async (_, _) => await StartSelectedTabAsync();
        Load += async (_, _) => await StartSelectedTabAsync();
        _initialized = true;
    }

    // MARK: - Settings persistence

    private static string SettingsFolder =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MuseWrapper");

    private static TabSettings LoadSettings()
    {
        try
        {
            string path = Path.Combine(SettingsFolder, "settings.json");
            if (File.Exists(path))
            {
                var loaded = JsonSerializer.Deserialize<TabSettings>(File.ReadAllText(path));
                if (loaded != null)
                {
                    // {"Order":null} is valid JSON; normalise nulls so the
                    // rest of the code can enumerate the lists safely.
                    loaded.Order ??= new List<string>();
                    loaded.Hidden ??= new List<string>();
                    return loaded;
                }
            }
        }
        catch
        {
            // Broken settings file: fall back to defaults.
        }
        return new TabSettings();
    }

    private void SaveSettings()
    {
        try
        {
            Directory.CreateDirectory(SettingsFolder);
            string path = Path.Combine(SettingsFolder, "settings.json");
            // Write to a temp file and replace atomically, so an
            // interrupted save cannot truncate the previous settings.
            string tempPath = path + ".tmp";
            File.WriteAllText(tempPath, JsonSerializer.Serialize(_settings));
            File.Move(tempPath, path, overwrite: true);
        }
        catch
        {
            // Settings are best-effort; the app keeps working without them.
        }
    }

    /// <summary>
    /// The hidden set actually in effect. If the saved state hides
    /// every service, it is treated as "nothing hidden" everywhere —
    /// tab bar and Settings alike — so the two never disagree.
    /// </summary>
    private HashSet<string> EffectiveHidden()
    {
        var hidden = new HashSet<string>(_settings.Hidden);
        if (AllServices.All(s => hidden.Contains(s.Id)))
            return new HashSet<string>();
        return hidden;
    }

    /// <summary>All services in the user's order; new services are appended.</summary>
    private List<ServiceTab> OrderedServices()
    {
        var result = new List<ServiceTab>();
        foreach (string id in _settings.Order)
        {
            var service = AllServices.FirstOrDefault(s => s.Id == id);
            if (service != null && !result.Contains(service))
                result.Add(service);
        }
        foreach (var service in AllServices)
        {
            if (!result.Contains(service))
                result.Add(service);
        }
        return result;
    }

    private List<ServiceTab> VisibleServices()
    {
        var hidden = EffectiveHidden();
        return OrderedServices().Where(s => !hidden.Contains(s.Id)).ToList();
    }

    // MARK: - Tab construction

    private void RebuildTabs(bool selectSettings)
    {
        var selectedServiceId = (_tabs.SelectedTab is { } current && _pages.Values.FirstOrDefault(p => p.Page == current) is { } state)
            ? state.Service.Id
            : null;
        bool wasSettings = _tabs.SelectedTab == _settingsPage;

        // Removing/adding pages fires SelectedIndexChanged for
        // intermediate selections; suppress WebView2 startup for those
        // and start only the final selection, once, below.
        _rebuildingTabs = true;
        try
        {
            _tabs.TabPages.Clear();
            foreach (var service in VisibleServices())
                _tabs.TabPages.Add(_pages[service.Id].Page);
            _tabs.TabPages.Add(_settingsPage);

            if (selectSettings || wasSettings)
                _tabs.SelectedTab = _settingsPage;
            else if (selectedServiceId != null && _pages.TryGetValue(selectedServiceId, out var selected) && _tabs.TabPages.Contains(selected.Page))
                _tabs.SelectedTab = selected.Page;
        }
        finally
        {
            _rebuildingTabs = false;
        }

        // During construction the Load event performs the first start.
        if (_initialized)
            _ = StartSelectedTabAsync();
    }

    private void BuildSettingsPage()
    {
        var panel = new Panel { Dock = DockStyle.Fill };
        var buttons = new FlowLayoutPanel { Dock = DockStyle.Top, Height = 40, Padding = new Padding(6) };
        var upButton = new Button { Text = "上へ", AutoSize = true };
        var downButton = new Button { Text = "下へ", AutoSize = true };
        upButton.Click += (_, _) => MoveSelected(-1);
        downButton.Click += (_, _) => MoveSelected(1);
        buttons.Controls.Add(upButton);
        buttons.Controls.Add(downButton);
        _settingsList.Columns.Add("", 300);
        panel.Controls.Add(_settingsList);
        panel.Controls.Add(buttons);
        _settingsPage.Controls.Add(panel);
        RefreshSettingsList();
        // Subscribe only after the initial population, so checkbox
        // notifications from native handle creation are not mistaken
        // for user edits (the handler also checks _initialized).
        _settingsList.ItemChecked += OnSettingsItemChecked;
    }

    private void RefreshSettingsList()
    {
        _updatingSettingsList = true;
        try
        {
            _settingsList.Items.Clear();
            var hidden = EffectiveHidden();
            foreach (var service in OrderedServices())
            {
                var item = new ListViewItem(service.Title) { Tag = service.Id, Checked = !hidden.Contains(service.Id) };
                _settingsList.Items.Add(item);
            }
        }
        finally
        {
            _updatingSettingsList = false;
        }
    }

    private void ApplySettingsFromList()
    {
        _settings.Order = _settingsList.Items.Cast<ListViewItem>().Select(i => (string)i.Tag!).ToList();
        _settings.Hidden = _settingsList.Items.Cast<ListViewItem>().Where(i => !i.Checked).Select(i => (string)i.Tag!).ToList();
        SaveSettings();
        RebuildTabs(selectSettings: true);
    }

    private void OnSettingsItemChecked(object? sender, ItemCheckedEventArgs e)
    {
        if (_updatingSettingsList || !_initialized)
            return;
        if (!e.Item.Checked)
        {
            // ItemChecked fires after the change, so the count is the
            // post-change count: only zero means "nothing left visible".
            int checkedCount = _settingsList.Items.Cast<ListViewItem>().Count(i => i.Checked);
            if (checkedCount == 0)
            {
                // At least one service tab must stay visible.
                _updatingSettingsList = true;
                e.Item.Checked = true;
                _updatingSettingsList = false;
                MessageBox.Show("タブは最低1つ表示が必要です", "AI Wrapper", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return;
            }
        }
        ApplySettingsFromList();
    }

    private void MoveSelected(int delta)
    {
        if (_settingsList.SelectedItems.Count == 0)
            return;
        var item = _settingsList.SelectedItems[0];
        int index = item.Index;
        int target = index + delta;
        if (target < 0 || target >= _settingsList.Items.Count)
            return;
        _updatingSettingsList = true;
        _settingsList.Items.RemoveAt(index);
        _settingsList.Items.Insert(target, item);
        item.Selected = true;
        item.Focused = true;
        _updatingSettingsList = false;
        ApplySettingsFromList();
    }

    // MARK: - WebView2 startup

    private async Task StartSelectedTabAsync()
    {
        if (_rebuildingTabs)
            return;
        if (_tabs.SelectedTab is not { } page || page == _settingsPage)
            return;
        var entry = _pages.Values.FirstOrDefault(p => p.Page == page);
        if (entry == null)
            return;
        if (entry.Started)
        {
            // Already running: just refresh the window caption for this tab.
            if (entry.View.CoreWebView2 is { } running)
                Text = running.DocumentTitle ?? "AI Wrapper";
            return;
        }
        entry.Started = true;

        try
        {
            string baseFolder = Path.Combine(SettingsFolder, "WebView2");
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
                entry.HandlersAttached = true;
                core.NavigationStarting += OnNavigationStarting;
                core.NewWindowRequested += (sender, e) => OnNewWindowRequested(entry.View, e);
                core.DocumentTitleChanged += (_, _) =>
                {
                    if (!IsDisposed && _tabs.SelectedTab == entry.Page)
                        Text = core.DocumentTitle ?? "AI Wrapper";
                };
            }

            core.Navigate(entry.Service.HomeUrl);
        }
        catch (Exception ex)
        {
            // Allow a retry on the next selection change. HandlersAttached
            // is preserved so a retry never registers a handler twice.
            entry.Started = false;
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
