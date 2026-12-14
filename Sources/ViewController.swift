import UIKit
import WebKit

/// One wrapped web service shown in a tab.
struct WebService {
    let id: String
    let title: String
    let homeURL: URL
    let symbolName: String

    static let all: [WebService] = [
        WebService(id: "muse", title: "Muse",
                   homeURL: URL(string: "https://muse.ai/")!,
                   symbolName: "infinity"),
        WebService(id: "chatgpt", title: "ChatGPT",
                   homeURL: URL(string: "https://chatgpt.com/")!,
                   symbolName: "message.fill"),
        WebService(id: "claude", title: "Claude",
                   homeURL: URL(string: "https://claude.ai/")!,
                   symbolName: "sun.max.fill"),
        WebService(id: "gemini", title: "Gemini",
                   homeURL: URL(string: "https://gemini.google.com/app")!,
                   symbolName: "sparkles"),
    ]

    static func byID(_ id: String) -> WebService? {
        all.first { $0.id == id }
    }
}

/// User's tab customisation: display order + hidden services,
/// persisted in UserDefaults. Edited from the Settings tab.
enum ServicePreferences {
    private static let orderKey = "serviceOrder"
    private static let hiddenKey = "hiddenServices"

    /// All services in the user's order (unknown / missing ids are
    /// normalised against the built-in list, so new services appear
    /// at the end after an app update).
    static func orderedServices() -> [WebService] {
        let saved = UserDefaults.standard.stringArray(forKey: orderKey) ?? []
        var result: [WebService] = []
        for id in saved {
            if let service = WebService.byID(id), !result.contains(where: { $0.id == id }) {
                result.append(service)
            }
        }
        for service in WebService.all where !result.contains(where: { $0.id == service.id }) {
            result.append(service)
        }
        return result
    }

    static func hiddenIDs() -> Set<String> {
        Set(UserDefaults.standard.stringArray(forKey: hiddenKey) ?? [])
    }

    /// The hidden set actually in effect. If the saved state hides
    /// every service (broken / inconsistent), it is treated as
    /// "nothing hidden" everywhere — tab bar and Settings alike —
    /// so the two never disagree.
    static func effectiveHiddenIDs() -> Set<String> {
        let hidden = hiddenIDs()
        let allIDs = Set(WebService.all.map { $0.id })
        return hidden.isSuperset(of: allIDs) ? [] : hidden
    }

    static func visibleServices() -> [WebService] {
        let hidden = effectiveHiddenIDs()
        return orderedServices().filter { !hidden.contains($0.id) }
    }

    static func save(order: [WebService], hidden: Set<String>) {
        UserDefaults.standard.set(order.map { $0.id }, forKey: orderKey)
        UserDefaults.standard.set(Array(hidden), forKey: hiddenKey)
    }
}

/// A minimal full-screen WKWebView wrapper for one web service.
/// - Persistent data store, so the login session survives restarts.
///   The default store is shared between tabs, but WebKit keeps
///   cookies partitioned by domain, so the services stay separate.
/// - Safari user agent, so the site treats it like Mobile Safari
///   (some login flows reject the default WKWebView user agent).
/// - Media capture (mic/camera) is granted for voice input features.
/// - Links that would open a new window open in the default browser.
/// - File downloads are handed to the default browser; blob/data
///   downloads, which only exist inside the page, are downloaded
///   in-app and handed to the share sheet when finished.
/// Instances stay alive in the tab bar, so switching tabs does not
/// reload the page or lose scroll / input state.
class ViewController: UIViewController {

    let service: WebService

    private var webView: WKWebView!
    private var progressView: UIProgressView!
    private var progressObservation: NSKeyValueObservation?
    private var downloadURLs: [ObjectIdentifier: URL] = [:]
    private var didLoadHome = false
    /// A finished download whose share sheet could not be shown yet
    /// (this tab was in the background, or another sheet was up).
    /// Shown when this tab becomes visible again.
    private var pendingShareURL: URL?

    init(service: WebService) {
        self.service = service
        super.init(nibName: nil, bundle: nil)
        title = service.title
        tabBarItem = UITabBarItem(title: service.title,
                                  image: UIImage(systemName: service.symbolName),
                                  selectedImage: UIImage(systemName: service.symbolName))
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground

        let config = WKWebViewConfiguration()
        config.websiteDataStore = .default()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.preferences.javaScriptCanOpenWindowsAutomatically = true

        // Some sites ship a viewport that disables pinch zoom inside app
        // web views. Relax ONLY the zoom restrictions in the page's own
        // viewport (every viewport meta there is), preserving its other
        // settings (width, initial-scale, viewport-fit, ...) so the page
        // layout — header included — stays exactly as the site intends.
        // Keep re-applying if the page rewrites the meta later.
        let zoomScript = WKUserScript(source: """
            (function() {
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
              function fixViewport() {
                var metas = document.querySelectorAll('meta[name="viewport"]');
                if (metas.length === 0) {
                  var meta = document.createElement('meta');
                  meta.setAttribute('name', 'viewport');
                  meta.setAttribute('content', 'width=device-width, initial-scale=1.0, maximum-scale=5.0, user-scalable=yes');
                  document.head.appendChild(meta);
                  return;
                }
                metas.forEach(function(meta) {
                  var next = relaxed(meta.getAttribute('content'));
                  if (meta.getAttribute('content') !== next) {
                    meta.setAttribute('content', next);
                  }
                });
              }
              fixViewport();
              new MutationObserver(fixViewport).observe(document.head, {
                childList: true, subtree: true, attributes: true, attributeFilter: ['content']
              });
            })();
            """, injectionTime: .atDocumentEnd, forMainFrameOnly: true)
        config.userContentController.addUserScript(zoomScript)

        let webView = WKWebView(frame: .zero, configuration: config)
        webView.customUserAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) "
            + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/16.6 Mobile/15E148 Safari/604.1"
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.isOpaque = false
        webView.backgroundColor = .systemBackground
        webView.scrollView.backgroundColor = .systemBackground
        webView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(webView)
        self.webView = webView

        let progressView = UIProgressView(progressViewStyle: .bar)
        progressView.translatesAutoresizingMaskIntoConstraints = false
        progressView.alpha = 0
        view.addSubview(progressView)
        self.progressView = progressView

        // Bottom is the safe area, NOT view.bottomAnchor: inside the tab
        // bar controller the view itself extends under the (translucent)
        // tab bar, so anchoring to the view bottom would let the tab bar
        // cover the page's own bottom UI (chat input box / footer).
        // The safe area bottom inset already includes the tab bar height.
        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            webView.bottomAnchor.constraint(equalTo: view.safeAreaLayoutGuide.bottomAnchor),
            webView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            progressView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            progressView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            progressView.trailingAnchor.constraint(equalTo: view.trailingAnchor)
        ])

        let refresh = UIRefreshControl()
        refresh.addTarget(self, action: #selector(reloadFromRefresh(_:)), for: .valueChanged)
        webView.scrollView.refreshControl = refresh

        progressObservation = webView.observe(\.estimatedProgress, options: [.new]) { [weak self] webView, _ in
            guard let self = self else { return }
            let progress = Float(webView.estimatedProgress)
            self.progressView.progress = progress
            self.progressView.alpha = progress >= 1.0 ? 0 : 1
        }

        loadHomeIfNeeded()
    }

    /// Load the home page once. Tabs other than the first one are only
    /// loaded when first selected (viewDidLoad runs then), so startup
    /// stays as light as the old single-service app.
    func loadHomeIfNeeded() {
        guard !didLoadHome, webView != nil else { return }
        didLoadHome = true
        webView.load(URLRequest(url: service.homeURL))
    }

    @objc private func reloadFromRefresh(_ sender: UIRefreshControl) {
        webView.reload()
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        presentPendingShareIfNeeded()
    }

    private func presentPendingShareIfNeeded() {
        guard let url = pendingShareURL,
              presentedViewController == nil,
              viewIfLoaded?.window != nil,
              tabBarController?.selectedViewController === self else { return }
        pendingShareURL = nil
        let share = UIActivityViewController(activityItems: [url], applicationActivities: nil)
        share.popoverPresentationController?.sourceView = webView
        present(share, animated: true)
    }
}

/// Root tab bar: one persistent tab per visible service, plus the
/// Settings tab (always present, always last).
class RootTabBarController: UITabBarController {
    /// Web view controllers are kept per service id, so hiding,
    /// showing or reordering tabs never destroys a loaded page or
    /// its login session.
    private var serviceControllers: [String: ViewController] = [:]
    private let settingsController = SettingsViewController()

    override func viewDidLoad() {
        super.viewDidLoad()
        // Opaque tab bar: a translucent one lets child views extend
        // underneath it, which hid the pages' bottom UI behind the bar.
        // With an opaque bar the children are laid out above it, and the
        // web views additionally anchor to the safe area (see above).
        tabBar.isTranslucent = false
        if #available(iOS 15.0, *) {
            let appearance = UITabBarAppearance()
            appearance.configureWithOpaqueBackground()
            tabBar.standardAppearance = appearance
            tabBar.scrollEdgeAppearance = appearance
        }
        reloadTabs()
    }

    /// Rebuild the tab list from the saved preferences, reusing the
    /// existing web view controllers. Selection is preserved where
    /// possible (the Settings tab stays selected when called from it).
    func reloadTabs() {
        let wasOnSettings = (selectedViewController === settingsController)
        let selectedServiceID = (selectedViewController as? ViewController)?.service.id

        var controllers: [UIViewController] = []
        for service in ServicePreferences.visibleServices() {
            if let existing = serviceControllers[service.id] {
                controllers.append(existing)
            } else {
                let controller = ViewController(service: service)
                serviceControllers[service.id] = controller
                controllers.append(controller)
            }
        }
        controllers.append(settingsController)
        viewControllers = controllers

        if wasOnSettings {
            selectedViewController = settingsController
        } else if let id = selectedServiceID,
                  let controller = serviceControllers[id],
                  controllers.contains(where: { $0 === controller }) {
            selectedViewController = controller
        } else {
            selectedIndex = 0
        }
    }
}

/// Settings tab: show / hide each service and reorder the tabs.
/// Changes apply immediately and are saved to UserDefaults.
class SettingsViewController: UIViewController, UITableViewDataSource, UITableViewDelegate {

    private let tableView = UITableView(frame: .zero, style: .insetGrouped)
    private var services: [WebService] = ServicePreferences.orderedServices()
    private var hidden: Set<String> = ServicePreferences.effectiveHiddenIDs()

    init() {
        super.init(nibName: nil, bundle: nil)
        title = "設定"
        tabBarItem = UITabBarItem(title: "設定",
                                  image: UIImage(systemName: "gearshape.fill"),
                                  selectedImage: UIImage(systemName: "gearshape.fill"))
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground

        let header = UIView()
        let titleLabel = UILabel()
        titleLabel.text = "タブの表示と並び順"
        titleLabel.font = .preferredFont(forTextStyle: .headline)
        titleLabel.translatesAutoresizingMaskIntoConstraints = false
        header.addSubview(titleLabel)

        let editButton = UIButton(type: .system)
        editButton.setTitle("並び替え", for: .normal)
        editButton.addTarget(self, action: #selector(toggleEditing(_:)), for: .touchUpInside)
        editButton.translatesAutoresizingMaskIntoConstraints = false
        header.addSubview(editButton)

        header.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(header)

        tableView.dataSource = self
        tableView.delegate = self
        tableView.register(UITableViewCell.self, forCellReuseIdentifier: "service")
        tableView.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(tableView)

        NSLayoutConstraint.activate([
            header.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            header.leadingAnchor.constraint(equalTo: view.leadingAnchor, constant: 16),
            header.trailingAnchor.constraint(equalTo: view.trailingAnchor, constant: -16),
            header.heightAnchor.constraint(equalToConstant: 44),
            titleLabel.leadingAnchor.constraint(equalTo: header.leadingAnchor),
            titleLabel.centerYAnchor.constraint(equalTo: header.centerYAnchor),
            editButton.trailingAnchor.constraint(equalTo: header.trailingAnchor),
            editButton.centerYAnchor.constraint(equalTo: header.centerYAnchor),
            tableView.topAnchor.constraint(equalTo: header.bottomAnchor),
            tableView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            tableView.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            tableView.trailingAnchor.constraint(equalTo: view.trailingAnchor)
        ])
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        // Pick up any state normalised since this tab was last shown.
        services = ServicePreferences.orderedServices()
        hidden = ServicePreferences.effectiveHiddenIDs()
        tableView.reloadData()
    }

    @objc private func toggleEditing(_ sender: UIButton) {
        let editing = !tableView.isEditing
        tableView.setEditing(editing, animated: true)
        sender.setTitle(editing ? "完了" : "並び替え", for: .normal)
    }

    private func applyChanges() {
        ServicePreferences.save(order: services, hidden: hidden)
        (tabBarController as? RootTabBarController)?.reloadTabs()
    }

    @objc private func visibilityChanged(_ sender: UISwitch) {
        guard let service = WebService.byID(sender.accessibilityIdentifier ?? "") else { return }
        if sender.isOn {
            hidden.remove(service.id)
        } else {
            let visibleCount = services.filter { !hidden.contains($0.id) }.count
            if visibleCount <= 1 {
                // At least one service tab must stay visible.
                sender.setOn(true, animated: true)
                let alert = UIAlertController(title: nil,
                                              message: "タブは最低1つ表示が必要です",
                                              preferredStyle: .alert)
                alert.addAction(UIAlertAction(title: "OK", style: .default))
                present(alert, animated: true)
                return
            }
            hidden.insert(service.id)
        }
        applyChanges()
    }

    // MARK: UITableViewDataSource

    func tableView(_ tableView: UITableView, numberOfRowsInSection section: Int) -> Int {
        services.count
    }

    func tableView(_ tableView: UITableView, cellForRowAt indexPath: IndexPath) -> UITableViewCell {
        let cell = tableView.dequeueReusableCell(withIdentifier: "service", for: indexPath)
        let service = services[indexPath.row]
        cell.textLabel?.text = service.title
        cell.selectionStyle = .none
        let toggle = UISwitch()
        toggle.isOn = !hidden.contains(service.id)
        toggle.accessibilityIdentifier = service.id
        toggle.addTarget(self, action: #selector(visibilityChanged(_:)), for: .valueChanged)
        cell.accessoryView = toggle
        return cell
    }

    func tableView(_ tableView: UITableView, canMoveRowAt indexPath: IndexPath) -> Bool {
        true
    }

    func tableView(_ tableView: UITableView,
                   moveRowAt sourceIndexPath: IndexPath,
                   to destinationIndexPath: IndexPath) {
        let moved = services.remove(at: sourceIndexPath.row)
        services.insert(moved, at: destinationIndexPath.row)
        applyChanges()
    }

    // Reordering only; rows are not deletable from the edit mode.
    func tableView(_ tableView: UITableView,
                   editingStyleForRowAt indexPath: IndexPath) -> UITableViewCell.EditingStyle {
        .none
    }

    func tableView(_ tableView: UITableView, shouldIndentWhileEditingRowAt indexPath: IndexPath) -> Bool {
        false
    }
}

// MARK: - WKNavigationDelegate

extension ViewController: WKNavigationDelegate {

    func webView(_ webView: WKWebView,
                 decidePolicyFor navigationAction: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = navigationAction.request.url,
              let scheme = url.scheme?.lowercased() else {
            decisionHandler(.allow)
            return
        }
        // Non-web schemes (mailto:, tel:, app deep links) go to the system.
        if !["http", "https", "about", "blob", "data"].contains(scheme) {
            UIApplication.shared.open(url, options: [:], completionHandler: nil)
            decisionHandler(.cancel)
            return
        }
        // Links the site marks as downloads (download attribute etc.) are
        // handed to the default browser. blob/data URLs only exist inside
        // this page, so those stay in-app.
        if navigationAction.shouldPerformDownload {
            if scheme == "http" || scheme == "https" {
                UIApplication.shared.open(url, options: [:], completionHandler: nil)
                decisionHandler(.cancel)
            } else {
                decisionHandler(.download)
            }
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView,
                 navigationAction: WKNavigationAction,
                 didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView,
                 decidePolicyFor navigationResponse: WKNavigationResponse,
                 decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        if !navigationResponse.canShowMIMEType {
            // Undisplayable responses are file downloads: hand http(s) ones
            // to the default browser, keep blob/data ones in-app.
            if let url = navigationResponse.response.url,
               let scheme = url.scheme?.lowercased(),
               scheme == "http" || scheme == "https" {
                UIApplication.shared.open(url, options: [:], completionHandler: nil)
                decisionHandler(.cancel)
                return
            }
            decisionHandler(.download)
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView,
                 navigationResponse: WKNavigationResponse,
                 didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        webView.scrollView.refreshControl?.endRefreshing()
    }

    func webView(_ webView: WKWebView,
                 didFail navigation: WKNavigation!,
                 withError error: Error) {
        webView.scrollView.refreshControl?.endRefreshing()
    }

    func webView(_ webView: WKWebView,
                 didFailProvisionalNavigation navigation: WKNavigation!,
                 withError error: Error) {
        webView.scrollView.refreshControl?.endRefreshing()
    }
}

// MARK: - WKUIDelegate

extension ViewController: WKUIDelegate {

    // New-window links (target="_blank", window.open) open in the
    // default browser instead of being squeezed into this single view.
    func webView(_ webView: WKWebView,
                 createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction,
                 windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = navigationAction.request.url {
            UIApplication.shared.open(url, options: [:], completionHandler: nil)
        }
        return nil
    }

    @available(iOS 15.0, *)
    func webView(_ webView: WKWebView,
                 requestMediaCapturePermissionFor origin: WKSecurityOrigin,
                 initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType,
                 decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(.grant)
    }
}

// MARK: - WKDownloadDelegate

extension ViewController: WKDownloadDelegate {

    func download(_ download: WKDownload,
                  decideDestinationUsing response: URLResponse,
                  suggestedFilename: String,
                  completionHandler: @escaping (URL?) -> Void) {
        let documents = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        var destination = documents.appendingPathComponent(suggestedFilename)
        var counter = 1
        while FileManager.default.fileExists(atPath: destination.path) {
            let ext = (suggestedFilename as NSString).pathExtension
            let base = (suggestedFilename as NSString).deletingPathExtension
            let name = ext.isEmpty ? "\(base)-\(counter)" : "\(base)-\(counter).\(ext)"
            destination = documents.appendingPathComponent(name)
            counter += 1
        }
        downloadURLs[ObjectIdentifier(download)] = destination
        completionHandler(destination)
    }

    func downloadDidFinish(_ download: WKDownload) {
        let url = downloadURLs.removeValue(forKey: ObjectIdentifier(download)) ?? download.progress.fileURL
        guard let url = url else { return }
        // If this tab is in the background (or a sheet is already up),
        // keep the file and offer the share sheet when the tab becomes
        // visible again instead of dropping it silently.
        pendingShareURL = url
        presentPendingShareIfNeeded()
    }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        downloadURLs.removeValue(forKey: ObjectIdentifier(download))
    }
}
