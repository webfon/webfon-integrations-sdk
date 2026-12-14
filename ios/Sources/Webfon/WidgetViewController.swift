import AuthenticationServices
import UIKit
import WebKit

/// The widget's web view (app.html) over the app, which frosts behind it once the widget is in place. No swipe to
/// dismiss: the widget's close button closes it (its `close` event).
/// The bridge (webfon-app frontend/assets/client/AGENTS.md, Mobile SDK page) answers the page from the assets origin's
/// main frame alone.
final class WidgetViewController: UIViewController, WKUIDelegate, WKNavigationDelegate, UIScrollViewDelegate, ASWebAuthenticationPresentationContextProviding {
    let webView: WKWebView
    private let glass = UIVisualEffectView(effect: nil)
    /// The web view's place: shrunk into the widget's launcher until the widget opens, and when it closes (zoom).
    private let stage = UIView()
    /// A widget that is late (showLoading), and for good if its page never loads: the wait, and the way out of it.
    private let spinner = UIActivityIndicatorView(style: .large)
    private let closeButton = UIButton(type: .close)
    private var late: Task<Void, Never>?
    /// The app's handler heard `open`: it hears `close` too.
    var opened = false
    /// The page's `state`: a call or a chat is live, and the agent's call ringing in it, with what is left of its 30 s. A page
    /// that slept with the app still tells one that is over.
    private(set) var live = false
    /// A chat alone, also one the page only remembers; `ongoing`: the server says it goes on.
    private(set) var chat = false
    var ongoing: Bool { state["open"] as? Bool ?? false }
    var unread: Int { state["unread"] as? Int ?? 0 }
    var ringing: [String: Any]? {
        let left = 30 + toldAt.timeIntervalSinceNow
        return left > 0 ? (state["ring"] as? [String: Any])?.merging(["ring_timeout": left]) { $1 } : nil
    }
    private var state: [String: Any] = [:]
    private var toldAt = Date()
    /// Over the app in the widget's place, its page running on (minimize).
    private(set) var launcher: Launcher?
    private var signIn: ASWebAuthenticationSession?
    private var theme: NSKeyValueObservation?
    /// The page waits at `init`, its files downloaded and no widget running, until it is shown (Webfon.prepare).
    private var held = true
    private var heldInit: Any?
    /// The agent's call the visitor answered on the ring card: the widget opens on its call screen, answering it.
    private var ring: [String: Any]?
    /// The widget opens nothing: it brings a live chat back (Webfon.bringBack).
    private var resume = false
    private lazy var bottom = webView.bottomAnchor.constraint(equalTo: view.bottomAnchor)

    init(url: URL) {
        let bridge = Bridge()
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []   // the ring plays without a tap
        config.userContentController.add(bridge, name: "webfon")
        webView = WebView(frame: .zero, configuration: config)
        webView.isOpaque = false   // the page is see-through: the glass shows around the widget
        super.init(nibName: nil, bundle: nil)
        bridge.target = self
        webView.uiDelegate = self
        webView.navigationDelegate = self
        webView.load(URLRequest(url: url))
    }

    required init?(coder: NSCoder) { nil }

    override func viewDidLoad() {
        super.viewDidLoad()
        webView.isHidden = false
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        webView.scrollView.delegate = self
        closeButton.addAction(UIAction { _ in Webfon.closeWidget() }, for: .touchUpInside)
        closeButton.isHidden = true
        webView.alpha = 0   // until the widget opens
        for layer in [glass, stage] {
            layer.frame = view.bounds
            layer.autoresizingMask = [.flexibleWidth, .flexibleHeight]
            view.addSubview(layer)
        }
        for child in [spinner, closeButton] as [UIView] {
            child.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(child)
        }
        attach()
        let safe = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
            closeButton.topAnchor.constraint(equalTo: safe.topAnchor, constant: 12),
            closeButton.trailingAnchor.constraint(equalTo: safe.trailingAnchor, constant: -12),
        ])
        NotificationCenter.default.addObserver(self, selector: #selector(keyboardMoved), name: UIResponder.keyboardWillChangeFrameNotification, object: nil)
        // The glass and the status bar follow the widget's theme once the page names its color, the phone's until then.
        theme = webView.observe(\.themeColor) { [weak self] webView, _ in
            Task { @MainActor in
                var white: CGFloat = 1
                guard let self, let color = webView.themeColor, color.getWhite(&white, alpha: nil) else { return }
                self.glass.overrideUserInterfaceStyle = white < 0.5 ? .dark : .light
                self.setNeedsStatusBarAppearanceUpdate()
            }
        }
    }

    /// To the screen's edges, the widget keeping its content off the status bar and the home indicator (its safe-area
    /// insets); above the keyboard, and between the sides' insets in landscape.
    private func attach() {
        webView.translatesAutoresizingMaskIntoConstraints = false
        stage.addSubview(webView)
        bottom.constant = 0
        let safe = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            webView.topAnchor.constraint(equalTo: view.topAnchor),
            webView.leadingAnchor.constraint(equalTo: safe.leadingAnchor),
            webView.trailingAnchor.constraint(equalTo: safe.trailingAnchor),
            bottom,
        ])
    }

    override func viewWillAppear(_ animated: Bool) {
        super.viewWillAppear(animated)
        guard webView.alpha == 0 else { return }
        late = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 400_000_000)
            if !Task.isCancelled { self?.showLoading() }
        }
    }

    /// No widget to show yet: the app frosts under a spinner and a close button.
    private func showLoading() {
        frost()
        closeButton.isHidden = false
        spinner.startAnimating()
        for child in [spinner, closeButton] { child.alpha = 1 }   // after a clear()
    }

    /// After the widget, not before it: an app frosted with nothing over it yet reads as frozen.
    private func frost() {
        guard glass.effect == nil, Webfon.widget === self, Webfon.minimized !== self else { return }   // closed meanwhile
        UIView.animate(withDuration: 0.25) { self.glass.effect = UIBlurEffect(style: .systemThinMaterial) }
    }

    /// The widget grows out of the middle of its launcher, or shrinks into it. By the layer above the web view's: a view's
    /// own transform would move the web view's safe area, and the page with it.
    private func zoom(open: Bool, _ done: @escaping () -> Void) {
        let small = small(in: view)
        let zoom = CABasicAnimation(keyPath: "sublayerTransform")
        zoom.fromValue = open ? small : CATransform3DIdentity
        zoom.toValue = open ? CATransform3DIdentity : small
        zoom.duration = 0.35
        zoom.timingFunction = CAMediaTimingFunction(controlPoints: 0.4, 0, 0.2, 1)
        CATransaction.begin()
        CATransaction.setCompletionBlock(done)
        stage.layer.sublayerTransform = open ? CATransform3DIdentity : small
        stage.layer.add(zoom, forKey: nil)
        CATransaction.commit()
    }

    private func small(in host: UIView) -> CATransform3D {
        let spot = Launcher.spot(in: host, position), x = spot.x - host.bounds.midX, y = spot.y - host.bounds.midY
        return CATransform3DTranslate(CATransform3DScale(CATransform3DMakeTranslation(x, y, 0), 0.01, 0.01, 1), -x, -y, 0)
    }

    private var position: String { state["position"] as? String ?? "" }
    private var color: UIColor { UIColor(hex: state["color"] as? String ?? "") }

    /// The widget opened (its `open`): the first time, and after a reload.
    func show() {
        opened = true
        guard webView.alpha == 0 else { return }
        webView.alpha = 1
        webView.becomeFirstResponder()   // the page reads a message as seen only with the focus
        zoom(open: true) { self.frost() }
    }

    func close(_ done: @escaping () -> Void) {
        launcher?.dismiss()
        guard let window = view.window as? WidgetWindow else {   // minimized
            webView.removeFromSuperview()
            return done()
        }
        clear()
        zoom(open: false) {
            window.leave()
            done()
        }
    }

    private func clear() {
        late?.cancel()
        UIView.animate(withDuration: 0.3) {
            self.glass.effect = nil
            for child in [self.spinner, self.closeButton] { child.alpha = 0 }
        }
    }

    /// The visitor closed the widget during a live call or chat: it shrinks into its launcher, now the native one, and the
    /// page runs on.
    func minimize(over host: UIWindow, onTap: @escaping () -> Void) {
        let launcher = Launcher(over: host, position: position, color: color, onTap: onTap)
        self.launcher = launcher
        clear()
        zoom(open: false) { [self] in
            guard self.launcher === launcher, Webfon.minimized === self else { return }   // ended or opened again meanwhile
            let window = view.window as? WidgetWindow
            shrink(into: host)
            window?.leave()
            launcher.settle()
            Webfon.stateChanged()   // what changed meanwhile
        }
    }

    /// The page runs on in the app's window, one point large. Not hidden: WebKit stops the camera of a web view that is
    /// hidden, see-through, clipped or off the screen, and the microphone of one in no window.
    private func shrink(into host: UIWindow) {
        webView.translatesAutoresizingMaskIntoConstraints = true
        webView.accessibilityElementsHidden = true
        host.addSubview(webView)
        webView.frame = CGRect(x: 0, y: 0, width: 1, height: 1)
    }

    /// A page brought back (Webfon.bringBack) runs as a minimized one does, never shown yet.
    func run(in host: UIWindow) {
        loadViewIfNeeded()
        webView.alpha = 1
        shrink(into: host)
    }

    /// Its launcher, once its chat goes on: as if the visitor had closed the widget just now.
    func goOn(over host: UIWindow, onTap: @escaping () -> Void) {
        launcher = Launcher(over: host, position: position, color: color, docked: false, onTap: onTap)
        stage.layer.sublayerTransform = small(in: host)
    }

    /// Opens it again, from its launcher; `ring`: answering the call the visitor took on the ring card.
    func restore(ring: [String: Any]?, over app: UIWindow) {
        if view.window == nil {   // else it is still shrinking, and never left
            webView.accessibilityElementsHidden = false
            attach()
            WidgetWindow.show(self, over: app)
            webView.becomeFirstResponder()
        }
        post(["type": "open", "ring": ring ?? NSNull()])
        let icon = launcher
        launcher = nil
        icon?.leave { self.zoom(open: true) { icon?.dismiss(); self.frost() } }
    }

    /// Waits in the app's window, hidden: outside one iOS runs the page at background priority, and it would stall
    /// for the whole opening animation. viewDidLoad moves it into the widget's own view.
    func wait(in window: UIWindow) {
        webView.isHidden = true
        webView.frame = window.bounds
        window.addSubview(webView)
    }

    /// Not keyboardLayoutGuide: before iOS 17 it ends at the safe area, short of the screen's edge.
    @objc private func keyboardMoved(_ note: Notification) {
        guard let frame = note.userInfo?[UIResponder.keyboardFrameEndUserInfoKey] as? CGRect, let screen = view.window?.screen else { return }
        let height = view.bounds.intersection(view.convert(frame, from: screen.coordinateSpace)).height
        bottom.constant = -height
        UIView.animate(withDuration: note.userInfo?[UIResponder.keyboardAnimationDurationUserInfoKey] as? Double ?? 0) { self.view.layoutIfNeeded() }
        post(["type": "keyboard", "open": height > 0])   // the widget's footer goes while it is up
    }

    /// The page never scrolls, unless zoomed in: WebKit slides it to a field the keyboard covers while the view shrinks
    /// for that, and it would drop by the keyboard's height and come back up.
    func scrollViewDidScroll(_ scrollView: UIScrollView) {
        if scrollView.zoomScale <= 1, scrollView.contentOffset != .zero { scrollView.contentOffset = .zero }
    }

    /// Readable on the widget's own theme, which may not be the phone's.
    override var preferredStatusBarStyle: UIStatusBarStyle {
        switch glass.overrideUserInterfaceStyle {
        case .dark: return .lightContent
        case .light: return .darkContent
        default: return .default
        }
    }

    /// The app's: one that stays upright does so under the widget too.
    override var supportedInterfaceOrientations: UIInterfaceOrientationMask {
        (view.window as? WidgetWindow)?.app?.rootViewController?.supportedInterfaceOrientations ?? super.supportedInterfaceOrientations
    }

    /// The widget starts, on the call `ring` if one was answered: at once on a page that asked, else when it does.
    func start(ring: [String: Any]?, resume: Bool = false) {
        held = false
        self.ring = ring
        self.resume = resume
        if let id = heldInit { answerInit(id) }
        heldInit = nil
    }

    private func answerInit(_ id: Any) {
        var result: [String: Any] = ["app": "ios", "jwk": Identity.jwk, "webviewMediaUpload": Webfon.mediaUpload,
                                     "webviewScreenShare": Webfon.screenShare]
        result["ring"] = ring
        result["resume"] = resume
        ring = nil   // once: a reload opens the home page
        resume = false
        post(["id": id, "result": result])
    }

    /// A message to the page: `webfonReceive(<JSON literal>)`.
    func post(_ message: [String: Any]) {
        guard let json = try? JSONSerialization.data(withJSONObject: message) else { return }
        webView.evaluateJavaScript("webfonReceive(\(String(decoding: json, as: UTF8.self)))")
    }

    fileprivate func receive(_ message: WKScriptMessage) {
        guard message.frameInfo.isMainFrame, Self.isAssets(message.frameInfo.securityOrigin),
              let body = message.body as? [String: Any], let type = body["type"] as? String else { return }
        let id = body["id"] ?? NSNull()
        switch type {
        case "init":
            if held { heldInit = id } else { answerInit(id) }
        case "sign":
            if let input = body["input"] as? String, let signature = try? Identity.sign(input) {
                post(["id": id, "result": signature])
            } else {
                post(["id": id, "error": "sign_failed"])
            }
        case "token":
            Task { post(["id": id, "result": await Webfon.memberToken() ?? NSNull()]) }
        case "state":
            if Self.call(in: body) != Self.call(in: state) { toldAt = Date() }
            state = body
            live = body["live"] as? Bool ?? false
            chat = body["chat"] as? Bool ?? false
            Webfon.told(by: self)
        case "ready":
            late?.cancel()
            closeButton.isHidden = true
            spinner.stopAnimating()
        case "auth":
            Webfon.adopt(body["token"] as? String)
        case "oauth":
            if let link = body["url"] as? String { startSignIn(link) }
        case "link":
            if let link = (body["url"] as? String).flatMap(URL.init(string:)) { UIApplication.shared.open(link) }
        case "event":
            Webfon.event(body["name"] as? String ?? "", body["payload"] as? [String: Any])
        default:
            break
        }
    }

    /// The call ringing in a `state`.
    private static func call(in state: [String: Any]) -> String? { (state["ring"] as? [String: Any])?["call_id"] as? String }

    private static func isAssets(_ origin: WKSecurityOrigin) -> Bool {
        origin.protocol == "https" && origin.host == "assets.\(Webfon.domain)" && origin.port == 0
    }

    private func reload() {
        live = false   // the new page says it again
        webView.alpha = 0
        showLoading()
        webView.reload()
    }

    /// Social login in the system's browser session (Google refuses embedded web views): the API's start address with
    /// a PKCE-like challenge, back at webfon-<pid>://oauth?code=; the code and its verifier, which never leaves the
    /// app, become the identity token, then the page reloads as the member. Cancelled or failed: nothing changes.
    private func startSignIn(_ link: String) {
        guard let start = URL(string: link), start.scheme == "https", start.host == "api.\(Webfon.domain)" else { return }
        let verifier = Identity.b64url((0..<32).map { _ in UInt8.random(in: .min ... .max) })
        let challenge = Identity.b64url(Identity.sha256(verifier))
        guard let url = URL(string: link + (link.contains("?") ? "&" : "?") + "return=app&challenge=\(challenge)") else { return }
        let session = ASWebAuthenticationSession(url: url, callbackURLScheme: "webfon-\(Webfon.pid)") { [weak self] callback, _ in
            let code = callback.flatMap { URLComponents(url: $0, resolvingAgainstBaseURL: false) }?.queryItems?.first { $0.name == "code" }?.value
            Task { @MainActor in
                self?.signIn = nil
                guard let code, await Webfon.exchange(code: code, verifier: verifier) else { return }
                self?.reload()
            }
        }
        session.presentationContextProvider = self
        session.prefersEphemeralWebBrowserSession = false   // the browser's own Google session counts
        signIn = session
        session.start()
    }

    func presentationAnchor(for session: ASWebAuthenticationSession) -> ASPresentationAnchor {
        view.window ?? ASPresentationAnchor()
    }

    /// Calls: the microphone and camera for the widget's own origin, without WebKit asking again (iOS asks once,
    /// by the app's usage descriptions).
    func webView(_ webView: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo,
                 type: WKMediaCaptureType, decisionHandler: @escaping (WKPermissionDecision) -> Void) {
        decisionHandler(Self.isAssets(origin) ? .grant : .deny)
    }

    /// The web content process was killed (memory pressure): a blank page otherwise.
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        if held { Webfon.discardPrepared() }
        else if Webfon.returning === self { Webfon.dropReturning() }
        else if Webfon.minimized === self { Webfon.closeWidget() }
        else { reload() }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        // A page that never came: the next open loads its own, the app's next return a live chat's.
        if held { Webfon.discardPrepared() } else if Webfon.returning === self { Webfon.dropReturning() }
    }
}

/// Over the app's window, not presented on a screen in it: the widget would go when that screen does, and the menu a visitor's
/// tap on "Talk to us" closes would take the widget along. The app's window owns it: an iPad's window that is closed ends both.
final class WidgetWindow: UIWindow {
    private(set) weak var app: UIWindow?
    private static var owned: UInt8 = 0

    static func show(_ widget: WidgetViewController, over app: UIWindow) {
        guard let scene = app.windowScene else { return }
        let window = WidgetWindow(windowScene: scene)
        window.app = app
        window.overrideUserInterfaceStyle = app.overrideUserInterfaceStyle   // the app's theme, where it is not the phone's
        window.accessibilityViewIsModal = true
        window.rootViewController = widget
        objc_setAssociatedObject(app, &owned, window, .OBJC_ASSOCIATION_RETAIN_NONATOMIC)
        window.makeKeyAndVisible()
    }

    func leave() {
        rootViewController?.dismiss(animated: false)   // what the widget has open: a file picker
        if isKeyWindow { app?.makeKey() }
        isHidden = true
        rootViewController = nil
        windowScene = nil   // the scene keeps a hidden window otherwise
    }
}

private extension UIColor {
    /// The panel's brand color: #rgb or #rrggbb.
    convenience init(hex: String) {
        var digits = hex.drop { $0 == "#" }.map(String.init)
        if digits.count == 3 { digits = digits.flatMap { [$0, $0] } }
        let value = Int(digits.joined(), radix: 16) ?? 0
        self.init(red: CGFloat(value >> 16 & 255) / 255, green: CGFloat(value >> 8 & 255) / 255, blue: CGFloat(value & 255) / 255, alpha: 1)
    }
}

/// Without the form bar above the keyboard (arrows and tick): the widget needs its room, and a tap on the page closes the
/// keyboard.
private final class WebView: WKWebView {
    override var inputAccessoryView: UIView? { nil }
}

/// The user content controller keeps its handler: a weak hop, so a dismissed widget and its web view go.
private final class Bridge: NSObject, WKScriptMessageHandler {
    weak var target: WidgetViewController?

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        target?.receive(message)
    }
}
