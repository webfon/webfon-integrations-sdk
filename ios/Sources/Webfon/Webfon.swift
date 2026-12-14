import UIKit

/// Webfon's widget in an iOS app. While the provider's Engage is on and the app is in the foreground, a native socket
/// lists the visitor, reports the screen and shows a ring card when an agent calls; the widget runs in a web view
/// (assets.<domain>/app) opened on demand, under this device's identity.
@MainActor
public enum Webfon {
    /// Webfon's domain: the widget's page at assets.<domain>, the API at api.<domain>. "webfon.dev" is Webfon's test
    /// environment. Set before `start`.
    public static var domain = "webfon.io"

    /// Starts the SDK for a provider: its widget's ID in the panel. `getToken` is the app's custom login: its backend's
    /// socket token for the signed-in user, signed with the provider's secret key, `cnf.jkt` the given jkt; nil for a
    /// visitor. Throw when the backend cannot answer: the token held stays. Call it again when the app's user signs in
    /// or out: `getToken` runs again.
    public static func start(providerId: String, getToken: ((_ jkt: String) async throws -> String?)? = nil) {
        let id = providerId.lowercased()
        guard UUID(uuidString: id) != nil else { return assertionFailure("Webfon: providerId must be the provider's UUID") }
        if id != pid {
            disconnect()
            closeWidget()
            pid = id
            stored = Keychain.read(storedAccount).map { String(decoding: $0, as: UTF8.self) }
            hostToken = nil
            socketCache = nil
            known = false
        }
        self.getToken = getToken
        turn += 1
        let asked = turn
        if !wired { wire() }
        Task {
            let before = stored ?? hostToken
            if let getToken {
                // A throw (the app's backend or the network failed) is no sign-out: the token held stays.
                do {
                    let token = try await getToken(Identity.jkt)
                    if asked == turn {
                        setHost(token)
                        known = true
                    }
                } catch {}
            } else {
                setHost(nil)
                known = true
            }
            if (stored ?? hostToken) != before { reconnect() }
            await resume()
        }
    }

    /// The screen the visitor is on, for the agents' Engage list: its title and, when it has one, its https address. The same
    /// screen again is no new one.
    public static func setScreen(title: String, url: URL? = nil) {
        let address = url?.absoluteString ?? ""
        guard (title, address) != (screen.title, screen.url) else { return }
        screen = (title, address, Date())
        pageLoad = true
        visit()
    }

    /// Opens the widget. Opened this way it stays open until its close button.
    public static func open() {
        guard !pid.isEmpty else { return }
        if widget != nil { callOpened = nil }
        present(ring: nil)
    }

    /// Signs the member out: the widget's sign-in and the custom login's token are dropped, the visitor stays.
    public static func logout() {
        turn += 1
        setStored(nil)
        setHost(nil)
        reconnect()
        (widget ?? returning)?.post(["type": "logout"])
    }

    /// The widget's events (open, close, login, logout, conversation_started, call_answered, call_ended, message,
    /// as on the web), while it is open or behind its launcher. One handler: a second call replaces it. The app's screens
    /// stay live under the widget and are not told of it: a video there is paused on `open` and resumed on `close`.
    public static func onEvent(_ handler: @escaping (_ name: String, _ payload: [String: Any]?) -> Void) {
        eventHandler = handler
    }

    // MARK: State

    static var pid = ""
    private static var wired = false
    private static var getToken: ((String) async throws -> String?)?
    private static var eventHandler: ((String, [String: Any]?) -> Void)?
    /// A sign-in made in the widget (a code login's setToken, a social login's exchange), kept in the Keychain.
    private static var stored: String?
    /// `getToken`'s token, in memory: asked again at every start and when due for renewal.
    private static var hostToken: String?
    private static var renewAt: Date?
    /// Counts each `start` and `logout`: what a `getToken` asked before the last one answers is the user's before.
    private static var turn = 0
    /// `getToken` answered since the app's launch: before, its signed-in user would read as a visitor.
    private static var known = false
    private static var socketUri = ""
    private static var socketCache: (token: String, member: String?)?
    private static let socket = Socket()
    private static var screen = (title: "", url: "", shownAt: Date())
    private static var pageLoad = true
    static weak var widget: WidgetViewController?
    /// The same, closed by the visitor in a live call or chat: its page runs on behind the launcher until both are over.
    private(set) static var minimized: WidgetViewController?
    /// The next widget's web view, its page loaded and waiting (prepare).
    private static var prepared: WidgetViewController?
    /// The widget of a chat that was live when the app was closed, until the server says the chat goes on (bringBack).
    private(set) static var returning: WidgetViewController?
    private static var ringCard: RingCard?
    /// The call the widget was opened for: it closes with that call.
    private static var callOpened: String?

    private static var storedAccount: String { "member-\(pid)" }
    private static var contactKey: String { "webfon.contact.\(pid)" }
    private static var chatKey: String { "webfon.chat.\(pid)" }

    private static func wire() {
        wired = true
        socket.url = { fresh in
            guard let token = await socketToken(fresh: fresh), let proof = try? Identity.proof(token: token) else { return nil }
            return Socket.url(socketUri: socketUri, token: token, proof: proof)
        }
        socket.onPing = { Task { _ = await memberToken() } }   // renews the custom login's token when due
        socket.onFrame = frame
        let center = NotificationCenter.default
        center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { _ in
            Task { @MainActor in
                disconnect()
                dropReturning()
                stopRinging()   // a minimized widget's too, until the app is back
            }
        }
        center.addObserver(forName: UIApplication.didReceiveMemoryWarningNotification, object: nil, queue: .main) { _ in
            Task { @MainActor in discardPrepared() }
        }
        center.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: .main) { _ in
            Task { @MainActor in
                // Back in front, the screen counts as shown again, from now: the time away is no reading.
                pageLoad = true
                screen.shownAt = Date()
            }
        }
        // Not willEnterForeground: at launch a scene-based app reads as in the background until it is active.
        center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { _ in
            Task { @MainActor in
                stateChanged()   // a call may still ring in the minimized widget
                await resume()
            }
        }
    }

    /// The config, then the socket while Engage is on and the app is active (didBecomeActive runs it again).
    // shortcut: a failed config read is retried at the next foreground or start(), not on a timer; add one if field data shows it.
    private static func resume() async {
        let (_, data) = await api("/v1/public/provider/\(pid)")
        guard let data, UIApplication.shared.applicationState == .active else { return }
        socketUri = data["socket_uri"] as? String ?? ""
        if (data["features"] as? [String: Any])?["engage"] as? Bool == true, !socketUri.isEmpty {
            socket.open()
        } else {
            disconnect()
        }
        bringBack()
    }

    /// No socket: no ring and no page kept ready either. A minimized widget's ring is its page's, not this socket's.
    private static func disconnect() {
        socket.close()
        if minimized == nil { stopRinging() }
        discardPrepared()
    }

    /// Another identity: a call ringing the old one is not its to answer (one still ringing the new one rings again).
    private static func reconnect() {
        stopRinging()
        socket.reconnect()
    }

    // MARK: Tokens

    /// The member token in force: a sign-in made in the widget before the app's own (as the web reads its cache before
    /// getToken), the app's renewed first when due (authStore.js renewIfDue: 5 min before exp, or half its life).
    static func memberToken() async -> String? {
        if let token = stored, !usable(token) { setStored(nil) }
        if stored == nil, let at = renewAt, Date() >= at, let getToken {
            renewAt = nil
            let asked = turn
            do {
                let token = try await getToken(Identity.jkt)
                if asked == turn {
                    setHost(token)
                    if token == nil { reconnect() }   // signed out there: back to a visitor; a renewed token keeps the socket
                }
            } catch {
                // As authStore.js renew(): a throw is no sign-out, the token stays and the next ping asks again.
                if asked == turn, renewAt == nil { renewAt = at }
            }
        }
        return stored ?? hostToken
    }

    /// The widget's setToken: a sign-in made in it, or nil (its sign-out, an account removal, a refused token).
    static func adopt(_ token: String?) {
        guard token != (stored ?? hostToken) else { return }   // our own token echoed back, or nothing to drop
        setStored(token)
        if token == nil { setHost(nil) }
        reconnect()
    }

    /// A social login's return code and its verifier → the identity token, kept as the widget's sign-in.
    static func exchange(code: String, verifier: String) async -> Bool {
        let (_, data) = await api("/v1/public/provider/\(pid)/oauth/exchange", body: ["code": code, "verifier": verifier])
        guard let token = data?["identity_token"] as? String else { return false }
        setStored(token)
        reconnect()
        return true
    }

    private static func setStored(_ token: String?) {
        stored = token
        Keychain.write(storedAccount, token.map { Data($0.utf8) }, accessible: kSecAttrAccessibleWhenUnlockedThisDeviceOnly)
    }

    private static func setHost(_ token: String?) {
        hostToken = token
        renewAt = nil
        guard let claims = token.flatMap(claims), claims["type"] as? String == "user", let exp = claims["exp"] as? Double else { return }
        let left = exp - Date().timeIntervalSince1970
        renewAt = Date().addingTimeInterval(max(left - 300, left / 2))
    }

    /// The socket token (authStore.js fetchToken): the custom login's as it is, else an identity token swapped at
    /// /member/token, else the visitor's; minted ones reused while they last.
    private static func socketToken(fresh: Bool) async -> String? {
        let member = await memberToken()
        if let member, claims(member)?["type"] as? String == "user" { return member }
        if !fresh, let cache = socketCache, cache.member == member, usable(cache.token) { return cache.token }
        if let member {
            let (status, data) = await api("/v1/public/provider/\(pid)/member/token?jkt=\(Identity.jkt)", bearer: member)
            if let token = data?["socket_token"] as? String {
                socketCache = (token, member)
                return token
            }
            guard status == 401 else { return nil }
            // The identity was refused (expired, the provider's key renewed): the visitor's token then.
            if stored == member { setStored(nil) } else { setHost(nil) }
        }
        let (_, data) = await api("/v1/public/provider/\(pid)/token?uid=\(Identity.uid)&jkt=\(Identity.jkt)")
        guard let token = data?["socket_token"] as? String else { return nil }
        socketCache = (token, nil)
        return token
    }

    static func claims(_ token: String) -> [String: Any]? {
        let parts = token.split(separator: ".")
        guard parts.count == 3 else { return nil }
        var part = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        part += String(repeating: "=", count: (4 - part.count % 4) % 4)
        return Data(base64Encoded: part).flatMap { try? JSONSerialization.jsonObject(with: $0) } as? [String: Any]
    }

    /// Not past its exp, 30 s of skew aside (a token without one never expires here).
    private static func usable(_ token: String) -> Bool {
        guard let exp = claims(token)?["exp"] as? Double else { return true }
        return exp > Date().timeIntervalSince1970 + 30
    }

    /// The API, its `data` block: GET, or a JSON POST with `body`.
    private static func api(_ path: String, bearer: String? = nil, body: [String: Any]? = nil) async -> (status: Int, data: [String: Any]?) {
        guard let url = URL(string: "https://api.\(domain)\(path)") else { return (0, nil) }
        var request = URLRequest(url: url)
        if let bearer { request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization") }
        if let body {
            request.httpMethod = "POST"
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try? JSONSerialization.data(withJSONObject: body)
        }
        guard let (bytes, response) = try? await URLSession.shared.data(for: request) else { return (0, nil) }
        let json = (try? JSONSerialization.jsonObject(with: bytes)) as? [String: Any]
        return ((response as? HTTPURLResponse)?.statusCode ?? 0, json?["data"] as? [String: Any])
    }

    // MARK: Socket frames

    private static func frame(_ frame: [String: Any]) {
        let type = frame["type"] as? String
        let data = frame["data"] as? [String: Any]
        let call = data?["call_id"] as? String
        switch type {
        case "auth:success":
            visit()
            prepare()
        case "incoming_call" where widget == nil:   // open, it rings in the widget's own call screen
            if let data, let call { ring(call, data) }
        case "call_ended" where call != nil && call == ringCard?.callId:
            stopRinging()
        case "call_ended" where call != nil && call == callOpened && !["answered_elsewhere", "rejected"].contains(data?["reason"] as? String):
            callOver()   // the agent gave up before the answer went through; `rejected` is the widget's own no, which it explains (the microphone)
        default:
            break
        }
        track(type, data)
    }

    /// Engage's `visit`: the screen and the device. No browser_name, and visible always: the socket closes in the background.
    private static func visit() {
        guard socket.connected else { return }
        var data: [String: Any] = [
            "url": screen.url,
            "title": screen.title,
            "language": Locale.preferredLanguages.first.map { String($0.prefix { $0 != "-" }).lowercased() } ?? "",
            "timezone": TimeZone.current.identifier,
            "platform": UIDevice.current.model,
            "device_type": UIDevice.current.userInterfaceIdiom == .pad ? "tablet" : "mobile",
            "visible": true,
            "page_load": pageLoad,
            "page_ago": max(0, Int(Date().timeIntervalSince(screen.shownAt))),
        ]
        pageLoad = false
        data.merge(contact()) { $1 }
        socket.send(["action": "visit", "data": data])
    }

    /// The visitor's last call and chat with the agents (engage.js), off the native socket's frames, kept on the
    /// device: they ride every visit and go on their own (last_contact) when either changes.
    private static func track(_ type: String?, _ data: [String: Any]?) {
        let now = Date().timeIntervalSince1970
        var kept = UserDefaults.standard.dictionary(forKey: contactKey) ?? [:]
        let call = data?["call_id"] as? String
        let missed = call != nil && kept["call_id"] as? String == call && kept["call_outcome"] as? String == "missed"
        switch (type, data?["reason"] as? String) {
        case ("new_message", _):
            // An agent's messages move it at most once a minute.
            guard ["agent", "ai_agent"].contains(data?["sender_type"] as? String ?? ""), now - (kept["chat_at"] as? Double ?? 0) >= 60 else { return }
            kept["chat_at"] = now
        case ("incoming_call", _) where call != nil && kept["call_id"] as? String != call:
            kept.merge(["call_id": call!, "call_at": now, "call_outcome": "missed"]) { $1 }
        case ("call_ended", "answered_elsewhere") where missed:
            kept["call_outcome"] = "answered"
        case ("call_ended", "rejected") where missed:
            kept["call_outcome"] = "declined"
        default:
            return
        }
        UserDefaults.standard.set(kept, forKey: contactKey)
        socket.send(["action": "last_contact", "data": contact()])
    }

    /// How long ago, never a time: the device's clock may be wrong.
    private static func contact() -> [String: Any] {
        let now = Date().timeIntervalSince1970
        let kept = UserDefaults.standard.dictionary(forKey: contactKey) ?? [:]
        var data: [String: Any] = [:]
        if let id = kept["call_id"] as? String, let at = kept["call_at"] as? Double, let outcome = kept["call_outcome"] as? String {
            data["call_id"] = id
            data["call_ago"] = max(0, Int(now - at))
            data["call_outcome"] = outcome
        }
        if let at = kept["chat_at"] as? Double { data["chat_ago"] = max(0, Int(now - at)) }
        return data
    }

    // MARK: Widget

    /// Both usage descriptions in the app's Info.plist: the file picker's camera would close the app without them.
    static var mediaUpload: Bool {
        ["NSCameraUsageDescription", "NSMicrophoneUsageDescription"].allSatisfy { Bundle.main.object(forInfoDictionaryKey: $0) != nil }
    }

    /// The Screen Capture background mode in the app's Info.plist: without it iOS ends a screen share as it starts.
    static var screenShare: Bool {
        (Bundle.main.object(forInfoDictionaryKey: "UIBackgroundModes") as? [String])?.contains("screen-capture") ?? false
    }

    /// An event from the widget: the ones the SDK acts on, and the app's handler.
    static func event(_ name: String, _ payload: [String: Any]?) {
        if name == "close" { return widget?.live == true ? minimize() : closeWidget() }   // they tell the handler, whatever closed the widget
        if name == "open" { widget?.show() }
        eventHandler?(name, payload)
        if name == "call_ended", callOpened != nil, payload?["call_id"] as? String == callOpened { callOver() }
    }

    /// The call the widget was opened for is over: an open widget closes itself, by the visitor's own way (a live chat
    /// goes on behind the launcher), one still loading is closed.
    private static func callOver() {
        callOpened = nil
        if widget?.opened == true { widget?.post(["type": "close"]) } else if minimized == nil { closeWidget() }
    }

    private static func minimize() {
        guard let widget, let window = appWindow else { return }
        eventHandler?("close", nil)
        widget.opened = false
        minimized = widget
        widget.minimize(over: window) { present(ring: nil) }
    }

    /// A widget's `state`: whether a chat is live is kept for the app's next launch.
    static func told(by page: WidgetViewController) {
        UserDefaults.standard.set(page.chat, forKey: chatKey)
        if minimized === page { return stateChanged() }
        guard returning === page else { return }
        if !page.chat {   // it ended meanwhile
            dropReturning()
            prepare()
        } else if page.ongoing, let window = appWindow {
            returning = nil
            widget = page
            minimized = page
            page.goOn(over: window) { present(ring: nil) }
            stateChanged()
        }
    }

    /// A chat was live when the app was closed: its page loads again and goes on behind the launcher, as a site's widget does in
    /// a new tab. Dropped in the background and when the visitor opens the widget meanwhile, whose own page resumes the chat.
    private static func bringBack() {
        guard known, widget == nil, returning == nil, UserDefaults.standard.bool(forKey: chatKey), let window = appWindow else { return }
        returning = prepared ?? controller()
        prepared = nil
        returning?.run(in: window)
        returning?.start(ring: nil, resume: true)
    }

    static func dropReturning() {
        returning?.webView.removeFromSuperview()
        returning = nil
    }

    /// The minimized widget's call and chat: an agent's call rings on the native card, and once nothing is live it closes.
    static func stateChanged() {
        guard let minimized, let launcher = minimized.launcher, minimized.view.window == nil else { return }   // still shrinking: told again after
        launcher.count = minimized.unread
        if let call = minimized.ringing, let id = call["call_id"] as? String { ring(id, call) } else { stopRinging() }
        launcher.isHidden = ringCard != nil
        if !minimized.live, minimized.ringing == nil { closeWidget() }
    }

    /// Engage (its socket is connected): the next widget's page is loaded ahead and waits, so a call or `open()` shows
    /// the widget at once. No widget runs in it. Dropped in the background and on a memory warning, made again on the
    /// next connection or when the widget closes.
    private static func prepare() {
        guard socket.connected, widget == nil, returning == nil, prepared == nil, let window = appWindow else { return }
        prepared = controller()
        prepared?.wait(in: window)
    }

    static func discardPrepared() {
        prepared?.webView.removeFromSuperview()
        prepared = nil
    }

    /// The app's own window: the key one, or the one the widget's is over.
    private static var appWindow: UIWindow? {
        let key = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).first(where: \.isKeyWindow)
        if let widget = key as? WidgetWindow { return widget.app }
        return key
    }

    private static func controller() -> WidgetViewController? {
        URL(string: "https://assets.\(domain)/app?pid=\(pid)").map(WidgetViewController.init)
    }

    private static func ring(_ id: String, _ call: [String: Any]) {
        if let ringCard, ringCard.callId == id { return ringCard.last(call) }   // the socket reconnected mid-ring
        stopRinging()
        guard let window = appWindow, let scene = window.windowScene else { return }
        ringCard = RingCard(callId: id, call: call, over: window, scene: scene, onDecline: {
            if let minimized { minimized.post(["type": "decline"]) } else { socket.send(["action": "reject_call", "data": ["call_id": id]]) }
            stopRinging()
        }, onAnswer: { present(ring: call) }, onExpire: stopRinging)
    }

    private static func stopRinging() {
        ringCard?.dismiss()
        ringCard = nil
        minimized?.launcher?.isHidden = false
    }

    /// Shows the widget; `ring`: the call the visitor answered on the ring card. Opened by `open()` while one rings,
    /// the call goes on ringing in the widget.
    private static func present(ring: [String: Any]?) {
        stopRinging()
        guard widget == nil || minimized != nil, let window = appWindow else { return }
        if let ring { callOpened = ring["call_id"] as? String }
        if let controller = minimized {
            minimized = nil
            return controller.restore(ring: ring, over: window)
        }
        dropReturning()
        guard let controller = prepared ?? controller() else { return }
        prepared = nil
        widget = controller
        controller.start(ring: ring)
        WidgetWindow.show(controller, over: window)
    }

    static func closeWidget() {
        if widget?.opened == true { eventHandler?("close", nil) }
        if minimized != nil { stopRinging() }
        widget?.close { prepare() }
        dropReturning()
        minimized = nil
        widget = nil
        callOpened = nil
    }
}
