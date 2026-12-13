import CryptoKit
import Foundation
import Security

/// A P-256 signing key: its public half and an ES256 signer giving the raw r||s JWS wants.
struct Key {
    let publicKey: P256.Signing.PublicKey
    let sign: (Data) throws -> Data
}

/// The visitor's DPoP key and what the widget's dpop.js derives from it: the JWK, its RFC 7638 thumbprint (jkt),
/// the uid, the handshake proof. The private key never leaves the device: the widget asks the bridge to sign.
enum Identity {
    static let key = loadKey()
    static let jwk = jwk(of: key.publicKey)
    static let jkt = thumbprint(jwk)
    static let uid = uidFromJkt(jkt)

    static func b64url<D: DataProtocol>(_ data: D) -> String {
        Data(data).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    static func sha256(_ text: String) -> Data {
        Data(SHA256.hash(data: Data(text.utf8)))
    }

    static func jwk(of publicKey: P256.Signing.PublicKey) -> [String: String] {
        let point = publicKey.x963Representation   // 0x04 || x || y
        return ["crv": "P-256", "kty": "EC", "x": b64url(point.dropFirst().prefix(32)), "y": b64url(point.suffix(32))]
    }

    /// dpop.js `thumbprint`: SHA-256 over the canonical member set.
    static func thumbprint(_ jwk: [String: String]) -> String {
        b64url(sha256(#"{"crv":"\#(jwk["crv"]!)","kty":"\#(jwk["kty"]!)","x":"\#(jwk["x"]!)","y":"\#(jwk["y"]!)"}"#))
    }

    /// dpop.js `uidFromJkt` (and the socket's Go derivation): the first 16 bytes of sha256(jkt), shaped as a UUID v4.
    static func uidFromJkt(_ jkt: String) -> String {
        var b = [UInt8](sha256(jkt).prefix(16))
        b[6] = (b[6] & 0x0f) | 0x40
        b[8] = (b[8] & 0x3f) | 0x80
        let hex = b.map { String(format: "%02x", $0) }
        return [hex[0..<4], hex[4..<6], hex[6..<8], hex[8..<10], hex[10..<16]].map { $0.joined() }.joined(separator: "-")
    }

    /// base64url ES256 signature (raw r||s, 64 bytes) of `input`'s UTF-8: the bridge's `sign`.
    static func sign(_ input: String, with key: Key = key) throws -> String {
        b64url(try key.sign(Data(input.utf8)))
    }

    /// dpop.js `createProof`: a compact JWS bound to the socket token, new for every handshake.
    static func proof(token: String, iat: Int = Int(Date().timeIntervalSince1970), key: Key = key) throws -> String {
        let pub = jwk(of: key.publicKey)
        let header = #"{"typ":"dpop+jwt","alg":"ES256","jwk":{"crv":"P-256","kty":"EC","x":"\#(pub["x"]!)","y":"\#(pub["y"]!)"}}"#
        let payload = #"{"iat":\#(iat),"ath":"\#(b64url(sha256(token)))"}"#
        let input = b64url(Data(header.utf8)) + "." + b64url(Data(payload.utf8))
        return input + "." + (try sign(input, with: key))
    }

    /// The Secure Enclave's key on a device, a Keychain software key where there is none (the simulator). CryptoKit's
    /// signature is raw r||s already (`rawRepresentation`): no DER to convert.
    private static func loadKey() -> Key {
        let account = "dpop-key"
        let stored = Keychain.read(account)
        if SecureEnclave.isAvailable, let data = stored, let k = try? SecureEnclave.P256.Signing.PrivateKey(dataRepresentation: data) {
            return Key(publicKey: k.publicKey, sign: { try k.signature(for: $0).rawRepresentation })
        }
        if let data = stored, let k = try? P256.Signing.PrivateKey(rawRepresentation: data) {
            return Key(publicKey: k.publicKey, sign: { try k.signature(for: $0).rawRepresentation })
        }
        // The Secure Enclave key's data is a blob only this device's enclave opens, so the Keychain may keep it.
        if SecureEnclave.isAvailable, let k = try? SecureEnclave.P256.Signing.PrivateKey() {
            Keychain.write(account, k.dataRepresentation, accessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            return Key(publicKey: k.publicKey, sign: { try k.signature(for: $0).rawRepresentation })
        }
        let k = P256.Signing.PrivateKey()
        Keychain.write(account, k.rawRepresentation, accessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        return Key(publicKey: k.publicKey, sign: { try k.signature(for: $0).rawRepresentation })
    }
}

/// The app's Keychain, generic passwords of the SDK's own service.
enum Keychain {
    private static let service = "io.webfon.sdk"

    static func read(_ account: String) -> Data? {
        var out: CFTypeRef?
        let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: account, kSecReturnData: true]
        return SecItemCopyMatching(query as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    /// Replaces the item; nil deletes it.
    static func write(_ account: String, _ data: Data?, accessible: CFString) {
        let query: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service, kSecAttrAccount: account]
        SecItemDelete(query as CFDictionary)
        guard let data else { return }
        var item = query
        item[kSecValueData] = data
        item[kSecAttrAccessible] = accessible
        SecItemAdd(item as CFDictionary, nil)
    }
}
