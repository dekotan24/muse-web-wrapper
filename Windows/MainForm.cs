using System.Diagnostics;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

namespace MuseWrapper;

public sealed class MainForm : Form
{
    private const string HomeUrl = "https://muse.ai/";
    private readonly WebView2 _webView = new() { Dock = DockStyle.Fill };

    public MainForm()
    {
        Text = "Muse";
        Width = 1280;
        Height = 860;
        StartPosition = FormStartPosition.CenterScreen;
        Controls.Add(_webView);
        Load += OnLoad;
    }

    private async void OnLoad(object? sender, EventArgs e)
    {
        try
        {
            // Persistent profile under %LOCALAPPDATA% so the sign-in survives restarts.
            string userDataFolder = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "MuseWrapper", "WebView2");
            Directory.CreateDirectory(userDataFolder);

            var env = await CoreWebView2Environment.CreateAsync(null, userDataFolder);
            await _webView.EnsureCoreWebView2Async(env);

            var core = _webView.CoreWebView2;
            core.Settings.AreDevToolsEnabled = true;
            core.Settings.IsStatusBarEnabled = false;

            core.NavigationStarting += OnNavigationStarting;
            core.NewWindowRequested += OnNewWindowRequested;
            core.DocumentTitleChanged += (_, _) => Text = core.DocumentTitle ?? "Muse";

            core.Navigate(HomeUrl);
        }
        catch (Exception ex)
        {
            MessageBox.Show(
                "WebView2 could not be started.\r\n" + ex.Message,
                "Muse", MessageBoxButtons.OK, MessageBoxIcon.Error);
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

    private void OnNewWindowRequested(object? sender, CoreWebView2NewWindowRequestedEventArgs e)
    {
        // Keep target=_blank links inside the app; non-web schemes go outside.
        e.Handled = true;
        if (IsWebUri(e.Uri))
        {
            _webView.CoreWebView2.Navigate(e.Uri);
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
