import Foundation

/// The native socket (Engage only): one URLSessionWebSocketTask with the widget's liveness and reconnect rules
/// (useSocket.js): pong to the server's ping, closed after 60 s of silence, reconnected after 3–30 s, jittered.
@MainActor
final class Socket {
    static let firstDelay: TimeInterval = 3
    static let maxDelay: TimeInterval = 30
    static let stale: TimeInterval = 60

    /// The upgrade URL with a fresh token and proof, for every attempt; `fresh`: the last attempt got no frame (its
    /// token was likely refused), so mint a new one. nil: nothing could be minted, the backoff tries again.
    var url: @MainActor (_ fresh: Bool) async -> URL? = { _ in nil }
    var onFrame: @MainActor ([String: Any]) -> Void = { _ in }
    var onPing: @MainActor () -> Void = {}
    /// A frame came on this connection (`auth:success` is always first): it is open and authenticated.
    private(set) var connected = false

    private var loop: Task<Void, Never>?
    private var task: URLSessionWebSocketTask?
    private var lastInbound = Date()

    /// The upgrade URL: the config's `socket_uri` (a host and path) over wss, `app=ios` for the socket's app columns.
    static func url(socketUri: String, token: String, proof: String) -> URL? {
        let host = socketUri.replacingOccurrences(of: "^(https?|wss?)://", with: "", options: [.regularExpression, .caseInsensitive])
        let query = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-._~"))
        let enc = { (s: String) in s.addingPercentEncoding(withAllowedCharacters: query) ?? "" }
        return URL(string: "wss://\(host)?token=\(enc(token))&dpop=\(enc(proof))&app=ios")
    }

    /// The wait before the next attempt (50–100 % of the delay: a socket deploy drops every app at once) and the
    /// delay after it (doubled, 30 s at most).
    static func backoff(_ delay: TimeInterval) -> (wait: TimeInterval, next: TimeInterval) {
        (delay * Double.random(in: 0.5...1), min(delay * 2, maxDelay))
    }

    func open() {
        guard loop == nil else { return }
        loop = Task { await run() }
    }

    func close() {
        loop?.cancel()
        loop = nil
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        connected = false
    }

    /// The identity changed: a new connection at once, with the new identity's token.
    func reconnect() {
        guard loop != nil else { return }
        close()
        open()
    }

    func send(_ frame: [String: Any]) {
        guard connected, let task, let data = try? JSONSerialization.data(withJSONObject: frame) else { return }
        task.send(.string(String(decoding: data, as: UTF8.self))) { _ in }
    }

    private func run() async {
        var delay = Socket.firstDelay
        var fresh = false
        while !Task.isCancelled {
            if let url = await url(fresh), !Task.isCancelled {
                let task = URLSession.shared.webSocketTask(with: url)
                self.task = task
                task.resume()
                let opened = await receive(task)
                guard !Task.isCancelled else { return }
                self.task = nil
                connected = false
                if opened { delay = Socket.firstDelay }
                fresh = !opened
            }
            let (wait, next) = Socket.backoff(delay)
            delay = next
            try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
        }
    }

    /// Reads frames until the connection ends; whether any came.
    private func receive(_ task: URLSessionWebSocketTask) async -> Bool {
        lastInbound = Date()
        // Behind Cloudflare a dead tunnel never reports a close: silence past the server's liveness timeout ends it.
        let watchdog = Task {
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 10_000_000_000)
                if Date().timeIntervalSince(lastInbound) > Socket.stale { task.cancel(with: .goingAway, reason: nil) }
            }
        }
        defer { watchdog.cancel() }
        var opened = false
        while let message = try? await task.receive(), self.task === task {
            lastInbound = Date()
            opened = true
            connected = true
            guard case .string(let text) = message,
                  let frame = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any] else { continue }
            if frame["type"] as? String == "ping" {
                task.send(.string(#"{"action":"pong"}"#)) { _ in }
                onPing()
                continue
            }
            onFrame(frame)
        }
        return opened
    }
}
