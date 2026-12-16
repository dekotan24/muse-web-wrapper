package work.fanet.aiwrapper;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.DownloadListener;
import android.webkit.PermissionRequest;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * AI Wrapper for Android: one tab per AI web service
 * (Muse / ChatGPT / Claude / Gemini) plus a Settings tab where the
 * user can show/hide services and change the tab order.
 *
 * Each service gets its own WebView, created lazily on first
 * selection and kept alive afterwards, so switching tabs does not
 * reload the page or lose the login session. Settings persist in
 * SharedPreferences and apply immediately; hiding or reordering
 * never destroys a loaded WebView.
 *
 * Pinch zoom is enabled only while an image is being viewed: the
 * injected script relaxes the page viewport only for image
 * documents and lightbox-style overlays, and restores the site's
 * own viewport otherwise (same logic as the iOS version).
 */
public class MainActivity extends Activity {

    private static final class Service {
        final String id;
        final String title;
        final String homeUrl;

        Service(String id, String title, String homeUrl) {
            this.id = id;
            this.title = title;
            this.homeUrl = homeUrl;
        }
    }

    private static final Service[] ALL_SERVICES = {
            new Service("muse", "Muse", "https://muse.ai/"),
            new Service("chatgpt", "ChatGPT", "https://chatgpt.com/"),
            new Service("claude", "Claude", "https://claude.ai/"),
            new Service("gemini", "Gemini", "https://gemini.google.com/app"),
    };

    private static final String SETTINGS_ID = "__settings";
    private static final String PREFS = "aiwrapper";
    private static final String KEY_ORDER = "serviceOrder";
    private static final String KEY_HIDDEN = "hiddenServices";
    private static final int FILE_CHOOSER_REQUEST = 1001;
    private static final String CHROME_UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    /** Same zoom-gating logic as the iOS wrapper's user script. */
    private static final String ZOOM_SCRIPT = """
            (function() {
              if (window.__aiwrapperZoom) return;
              window.__aiwrapperZoom = true;
              var ORIG = '__aiwrapper_orig';
              var LAST = '__aiwrapper_last';
              var CREATED = '__aiwrapper_created';
              var RELAXED_CONTENT = 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes';
              function relaxed(content) {
                var parts = [];
                (content || '').split(',').forEach(function(p) {
                  var key = (p.split('=')[0] || '').trim().toLowerCase();
                  if (!key) return;
                  if (key === 'user-scalable' || key === 'maximum-scale' || key === 'minimum-scale') return;
                  parts.push(p.trim());
                });
                parts.push('maximum-scale=5.0');
                parts.push('user-scalable=yes');
                return parts.join(', ');
              }
              function isVisible(el) {
                if (!el.getClientRects || el.getClientRects().length === 0) return false;
                var style = window.getComputedStyle(el);
                return style && style.display !== 'none' && style.visibility !== 'hidden'
                  && parseFloat(style.opacity || '1') > 0.05;
              }
              function overlayCoversViewport(el, vw, vh) {
                var node = el.parentElement;
                while (node && node !== document.body && node !== document.documentElement) {
                  if (node.tagName === 'DIALOG') {
                    return node.open === true && isVisible(node);
                  }
                  if (node.getAttribute && node.getAttribute('role') === 'dialog') {
                    if (isVisible(node)) return true;
                  }
                  var style = window.getComputedStyle(node);
                  if (style && (style.position === 'fixed' || style.position === 'absolute')) {
                    var rect = node.getBoundingClientRect();
                    if (rect.width >= vw * 0.8 && rect.height >= vh * 0.8 && isVisible(node)) {
                      return true;
                    }
                  }
                  node = node.parentElement;
                }
                return false;
              }
              function isImageViewing() {
                if (document.contentType && document.contentType.indexOf('image/') === 0) {
                  return true;
                }
                var vw = window.innerWidth, vh = window.innerHeight;
                if (!vw || !vh) return false;
                var imgs = document.querySelectorAll('img, canvas');
                for (var i = 0; i < imgs.length; i++) {
                  var img = imgs[i];
                  if (!isVisible(img)) continue;
                  var rect = img.getBoundingClientRect();
                  if (rect.width < vw * 0.85 || rect.height < vh * 0.25) continue;
                  if (rect.bottom <= 0 || rect.top >= vh || rect.right <= 0 || rect.left >= vw) continue;
                  if (overlayCoversViewport(img, vw, vh)) return true;
                }
                return false;
              }
              function applyViewport() {
                var zoom = isImageViewing();
                var metas = Array.prototype.slice.call(
                  document.querySelectorAll('meta[name="viewport"]'));
                var siteMetas = metas.filter(function(m) { return !m[CREATED]; });
                var hasCreated = false;
                metas.forEach(function(meta) {
                  if (!meta[CREATED]) return;
                  if (siteMetas.length > 0) { meta.remove(); return; }
                  var current = meta.getAttribute('content');
                  if (current !== RELAXED_CONTENT) {
                    delete meta[CREATED];
                    siteMetas.push(meta);
                    return;
                  }
                  if (!zoom) { meta.remove(); return; }
                  hasCreated = true;
                });
                if (siteMetas.length === 0) {
                  if (zoom && !hasCreated && document.head) {
                    var created = document.createElement('meta');
                    created.setAttribute('name', 'viewport');
                    created.setAttribute('content', RELAXED_CONTENT);
                    created[CREATED] = true;
                    document.head.appendChild(created);
                  }
                  return;
                }
                siteMetas.forEach(function(meta) {
                  var current = meta.getAttribute('content');
                  if (meta[LAST] === undefined || current !== meta[LAST]) {
                    meta[ORIG] = current;
                    delete meta[LAST];
                  }
                  if (zoom) {
                    var next = relaxed(meta[ORIG] || '');
                    if (current !== next) {
                      meta[LAST] = next;
                      meta.setAttribute('content', next);
                    } else {
                      meta[LAST] = current;
                    }
                  } else if (meta[LAST] !== undefined) {
                    if (current !== meta[ORIG]) {
                      meta.setAttribute('content', meta[ORIG]);
                    }
                    delete meta[LAST];
                  }
                });
              }
              var scheduled = false;
              function scheduleApply() {
                if (scheduled) return;
                scheduled = true;
                setTimeout(function() {
                  scheduled = false;
                  applyViewport();
                }, 150);
              }
              applyViewport();
              new MutationObserver(scheduleApply).observe(document.documentElement, {
                childList: true, subtree: true, attributes: true,
                attributeFilter: ['content', 'class', 'style', 'open', 'hidden', 'src']
              });
              setInterval(applyViewport, 2000);
            })();
            """;

    private final Map<String, WebView> webViews = new HashMap<>();
    private FrameLayout contentArea;
    private LinearLayout tabBar;
    private ScrollView settingsView;
    private LinearLayout settingsList;
    private String selectedId = null;
    private ValueCallback<Uri[]> filePathCallback;

    // ---------------------------------------------------------------
    // Preferences
    // ---------------------------------------------------------------

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, MODE_PRIVATE);
    }

    private List<Service> orderedServices() {
        String saved = prefs().getString(KEY_ORDER, "");
        List<Service> result = new ArrayList<>();
        if (saved != null && !saved.isEmpty()) {
            for (String id : saved.split(",")) {
                Service s = serviceById(id);
                if (s != null && !result.contains(s)) result.add(s);
            }
        }
        for (Service s : ALL_SERVICES) {
            if (!result.contains(s)) result.add(s);
        }
        return result;
    }

    private Set<String> hiddenIds() {
        String saved = prefs().getString(KEY_HIDDEN, "");
        Set<String> result = new HashSet<>();
        if (saved != null && !saved.isEmpty()) {
            result.addAll(Arrays.asList(saved.split(",")));
        }
        return result;
    }

    /** Hidden set in effect; "everything hidden" is treated as nothing hidden. */
    private Set<String> effectiveHiddenIds() {
        Set<String> hidden = hiddenIds();
        boolean allHidden = true;
        for (Service s : ALL_SERVICES) {
            if (!hidden.contains(s.id)) { allHidden = false; break; }
        }
        return allHidden ? new HashSet<>() : hidden;
    }

    private List<Service> visibleServices() {
        Set<String> hidden = effectiveHiddenIds();
        List<Service> result = new ArrayList<>();
        for (Service s : orderedServices()) {
            if (!hidden.contains(s.id)) result.add(s);
        }
        return result;
    }

    private void savePreferences(List<Service> order, Set<String> hidden) {
        StringBuilder orderCsv = new StringBuilder();
        for (Service s : order) {
            if (orderCsv.length() > 0) orderCsv.append(',');
            orderCsv.append(s.id);
        }
        prefs().edit()
                .putString(KEY_ORDER, orderCsv.toString())
                .putString(KEY_HIDDEN, String.join(",", hidden))
                .apply();
    }

    private static Service serviceById(String id) {
        for (Service s : ALL_SERVICES) {
            if (s.id.equals(id)) return s;
        }
        return null;
    }

    // ---------------------------------------------------------------
    // Lifecycle / layout
    // ---------------------------------------------------------------

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.CAMERA}, 1);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        contentArea = new FrameLayout(this);
        root.addView(contentArea, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        settingsView = buildSettingsView();
        settingsView.setVisibility(View.GONE);
        contentArea.addView(settingsView);

        tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(Color.rgb(245, 245, 245));
        root.addView(tabBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);

        rebuildTabBar();
        List<Service> visible = visibleServices();
        if (!visible.isEmpty()) {
            String restoreId = savedInstanceState != null
                    ? savedInstanceState.getString("selectedId") : null;
            Service restore = restoreId != null ? serviceById(restoreId) : null;
            selectTab(restore != null && visible.contains(restore)
                    ? restore.id : visible.get(0).id);
        }
    }

    private void rebuildTabBar() {
        tabBar.removeAllViews();
        for (Service s : visibleServices()) {
            tabBar.addView(makeTabButton(s.id, s.title));
        }
        tabBar.addView(makeTabButton(SETTINGS_ID, "設定"));
        highlightTabBar();
    }

    private Button makeTabButton(String id, String title) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTag(id);
        button.setOnClickListener(v -> selectTab(id));
        button.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return button;
    }

    private void highlightTabBar() {
        for (int i = 0; i < tabBar.getChildCount(); i++) {
            Button b = (Button) tabBar.getChildAt(i);
            boolean selected = b.getTag().equals(selectedId);
            b.setTextColor(selected ? Color.rgb(21, 101, 192) : Color.DKGRAY);
            b.setBackgroundColor(selected ? Color.rgb(227, 242, 253) : Color.TRANSPARENT);
        }
    }

    private void selectTab(String id) {
        selectedId = id;
        boolean settings = SETTINGS_ID.equals(id);
        settingsView.setVisibility(settings ? View.VISIBLE : View.GONE);
        if (settings) {
            // Settings was added to the container first, so WebViews
            // sit above it: hide every WebView explicitly.
            for (WebView other : webViews.values()) {
                other.setVisibility(View.GONE);
            }
            refreshSettingsList();
        } else {
            WebView webView = webViewFor(serviceById(id));
            for (WebView other : webViews.values()) {
                other.setVisibility(other == webView ? View.VISIBLE : View.GONE);
            }
        }
        highlightTabBar();
    }

    // ---------------------------------------------------------------
    // WebView
    // ---------------------------------------------------------------

    private WebView webViewFor(Service service) {
        WebView existing = webViews.get(service.id);
        if (existing != null) return existing;

        WebView webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUserAgentString(CHROME_UA);
        settings.setSupportZoom(true);
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);

        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                if (url.startsWith("http://") || url.startsWith("https://")
                        || url.startsWith("about:") || url.startsWith("blob:")
                        || url.startsWith("data:")) {
                    return false;
                }
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                } catch (Exception ignored) {
                    // No handler for this scheme; stay put.
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                super.onPageFinished(view, url);
                view.evaluateJavascript(ZOOM_SCRIPT, null);
            }
        });

        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onPermissionRequest(PermissionRequest request) {
                // Grant media capture only to the wrapped services'
                // own origins, and only for resources whose Android
                // runtime permission the user has actually granted.
                String host = request.getOrigin() != null ? request.getOrigin().getHost() : null;
                if (!isServiceHost(host)) {
                    request.deny();
                    return;
                }
                List<String> granted = new ArrayList<>();
                for (String resource : request.getResources()) {
                    if (PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resource)
                            && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                                    == PackageManager.PERMISSION_GRANTED) {
                        granted.add(resource);
                    } else if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(resource)
                            && checkSelfPermission(Manifest.permission.CAMERA)
                                    == PackageManager.PERMISSION_GRANTED) {
                        granted.add(resource);
                    }
                }
                if (granted.isEmpty()) {
                    request.deny();
                } else {
                    request.grant(granted.toArray(new String[0]));
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    // Complete the previous request instead of dropping it.
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, FILE_CHOOSER_REQUEST);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog,
                                          boolean isUserGesture, android.os.Message resultMsg) {
                // New-window links load in the same WebView.
                WebView temp = new WebView(MainActivity.this);
                temp.setWebViewClient(new WebViewClient() {
                    @Override
                    public boolean shouldOverrideUrlLoading(WebView v, String url) {
                        webView.loadUrl(url);
                        return true;
                    }
                });
                WebView.WebViewTransport transport = (WebView.WebViewTransport) resultMsg.obj;
                transport.setWebView(temp);
                resultMsg.sendToTarget();
                return true;
            }
        });

        DownloadListener downloads = (url, userAgent, contentDisposition, mimetype, contentLength) -> {
            if (url == null || url.startsWith("blob:") || url.startsWith("data:")) {
                // blob/data downloads only exist inside the page; an
                // external browser cannot resolve them.
                Toast.makeText(this, "このダウンロードはアプリ内では保存できません", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Exception ignored) {
                Toast.makeText(this, "ダウンロードを開けませんでした", Toast.LENGTH_SHORT).show();
            }
        };
        webView.setDownloadListener(downloads);

        webViews.put(service.id, webView);
        contentArea.addView(webView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        webView.loadUrl(service.homeUrl);
        return webView;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == FILE_CHOOSER_REQUEST && filePathCallback != null) {
            // parseResult handles both single (data) and multiple
            // (ClipData) selections.
            filePathCallback.onReceiveValue(
                    WebChromeClient.FileChooserParams.parseResult(resultCode, data));
            filePathCallback = null;
        }
    }

    private static boolean isServiceHost(String host) {
        if (host == null) return false;
        String[] domains = {"muse.ai", "chatgpt.com", "claude.ai", "gemini.google.com", "accounts.google.com"};
        for (String domain : domains) {
            if (host.equals(domain) || host.endsWith("." + domain)) return true;
        }
        return false;
    }

    @Override
    protected void onPause() {
        super.onPause();
        for (WebView webView : webViews.values()) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        for (WebView webView : webViews.values()) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        if (filePathCallback != null) {
            filePathCallback.onReceiveValue(null);
            filePathCallback = null;
        }
        for (WebView webView : webViews.values()) {
            webView.stopLoading();
            webView.destroy();
        }
        webViews.clear();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("selectedId", selectedId);
    }

    @Override
    public void onBackPressed() {
        if (selectedId != null && !SETTINGS_ID.equals(selectedId)) {
            WebView webView = webViews.get(selectedId);
            if (webView != null && webView.canGoBack()) {
                webView.goBack();
                return;
            }
        }
        super.onBackPressed();
    }

    // ---------------------------------------------------------------
    // Settings UI
    // ---------------------------------------------------------------

    private ScrollView buildSettingsView() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(32, 32, 32, 32);

        TextView heading = new TextView(this);
        heading.setText("タブの表示と並び順");
        heading.setTextSize(18);
        column.addView(heading);

        settingsList = new LinearLayout(this);
        settingsList.setOrientation(LinearLayout.VERTICAL);
        column.addView(settingsList);

        scroll.addView(column);
        return scroll;
    }

    private void refreshSettingsList() {
        settingsList.removeAllViews();
        List<Service> order = orderedServices();
        Set<String> hidden = effectiveHiddenIds();
        for (int i = 0; i < order.size(); i++) {
            Service service = order.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, 12, 0, 12);

            TextView label = new TextView(this);
            label.setText(service.title);
            label.setTextSize(16);
            row.addView(label, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button up = new Button(this);
            up.setText("▲");
            up.setEnabled(i > 0);
            up.setOnClickListener(v -> moveService(service.id, -1));
            row.addView(up);

            Button down = new Button(this);
            down.setText("▼");
            down.setEnabled(i < order.size() - 1);
            down.setOnClickListener(v -> moveService(service.id, 1));
            row.addView(down);

            Switch toggle = new Switch(this);
            toggle.setChecked(!hidden.contains(service.id));
            toggle.setOnCheckedChangeListener((buttonView, isChecked) ->
                    setServiceVisible(service.id, isChecked, toggle));
            row.addView(toggle);

            settingsList.addView(row);
        }
    }

    private void setServiceVisible(String id, boolean visible, Switch toggle) {
        List<Service> order = orderedServices();
        Set<String> hidden = new HashSet<>(effectiveHiddenIds());
        if (visible) {
            hidden.remove(id);
        } else {
            long visibleCount = order.stream().filter(s -> !hidden.contains(s.id)).count();
            if (visibleCount <= 1) {
                toggle.setChecked(true);
                Toast.makeText(this, "タブは最低1つ表示が必要です", Toast.LENGTH_SHORT).show();
                return;
            }
            hidden.add(id);
        }
        savePreferences(order, hidden);
        rebuildTabBar();
        // Settings stays selected after a change.
        selectedId = SETTINGS_ID;
        highlightTabBar();
    }

    private void moveService(String id, int delta) {
        List<Service> order = orderedServices();
        int index = -1;
        for (int i = 0; i < order.size(); i++) {
            if (order.get(i).id.equals(id)) { index = i; break; }
        }
        int target = index + delta;
        if (index < 0 || target < 0 || target >= order.size()) return;
        Service moved = order.remove(index);
        order.add(target, moved);
        savePreferences(order, new HashSet<>(effectiveHiddenIds()));
        rebuildTabBar();
        selectedId = SETTINGS_ID;
        highlightTabBar();
        refreshSettingsList();
    }
}
