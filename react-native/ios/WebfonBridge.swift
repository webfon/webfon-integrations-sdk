import Foundation

/// The SDK to bridge/RCTWebfon.mm, which writes this interface down again by hand. On the main thread, the module's queue.
@MainActor @objc(WebfonBridge) public final class WebfonBridge: NSObject {
    @objc public var onToken: ((Int, String) -> Void)?
    @objc public var onWidget: ((String, String?) -> Void)?
    /// The `getToken`s the app's JavaScript has not answered yet; nil once that JavaScript is gone.
    private var asked: [Int: CheckedContinuation<String?, Error>]? = [:]
    private var last = 0

    @objc public func start(_ providerId: String, domain: String, login: Bool) {
        Webfon.domain = domain
        Webfon.onEvent { [weak self] name, payload in
            let json = payload.flatMap { try? JSONSerialization.data(withJSONObject: $0) }
            self?.onWidget?(name, json.map { String(decoding: $0, as: UTF8.self) })
        }
        Webfon.start(providerId: providerId, getToken: login ? { [weak self] jkt in
            guard let self else { throw CancellationError() }
            return try await self.ask(jkt)
        } : nil)
    }

    private func ask(_ jkt: String) async throws -> String? {
        guard asked != nil else { throw CancellationError() }
        last += 1
        let id = last
        return try await withCheckedThrowingContinuation {
            asked?[id] = $0
            onToken?(id, jkt)
        }
    }

    @objc public func token(_ id: Int, token: String?, failed: Bool) {
        let answer = asked?.removeValue(forKey: id)
        if failed { answer?.resume(throwing: CancellationError()) } else { answer?.resume(returning: token) }
    }

    @objc public func setScreen(_ title: String, url: String?) { Webfon.setScreen(title: title, url: url.flatMap(URL.init(string:))) }
    @objc public func open() { Webfon.open() }
    @objc public func logout() { Webfon.logout() }

    /// The app's JavaScript is gone, on a reload: what waits for it fails, so the member stays as they were.
    @objc public func invalidate() {
        asked?.values.forEach { $0.resume(throwing: CancellationError()) }
        asked = nil
        onWidget = nil
    }
}

#if !SWIFT_PACKAGE
/// Swift Package Manager makes one for the SDK's files; CocoaPods none.
extension Bundle {
    static let module = Bundle(url: Bundle(for: WebfonBridge.self).url(forResource: "WebfonReactNative", withExtension: "bundle")!)!
}
#endif
