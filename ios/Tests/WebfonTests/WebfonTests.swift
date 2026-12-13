import CryptoKit
import XCTest
@testable import Webfon

final class IdentityTests: XCTestCase {
    // A P-256 public key and what the widget's dpop.js computes for it (its own thumbprint and uidFromJkt, run in Node).
    let jwk = ["crv": "P-256", "kty": "EC", "x": "8jgs8zdvZ47-Pi_TOSkenUBpzQkL36x9nKihG6hWqbk", "y": "kXW5ix4BFFB4cI2vO_zxH6DKfKzV4kNj8Q6T0hb3c_U"]

    func testThumbprintAndUidMatchDpopJs() {
        let jkt = Identity.thumbprint(jwk)
        XCTAssertEqual(jkt, "NmNj9MqKFheDZfpdfK5XVHA_UosCzRwuSrFzUd4dZ2U")
        XCTAssertEqual(Identity.uidFromJkt(jkt), "92580a41-33f2-49bc-985c-c705d06831cc")
    }

    func testJwkOfAKeyRoundTrips() throws {
        let key = P256.Signing.PrivateKey()
        let jwk = Identity.jwk(of: key.publicKey)
        let x = try XCTUnwrap(Data(base64Encoded: base64(jwk["x"]!)))
        let y = try XCTUnwrap(Data(base64Encoded: base64(jwk["y"]!)))
        XCTAssertEqual(Data([4]) + x + y, key.publicKey.x963Representation)
    }

    func testProofIsAnES256JwsBoundToTheToken() throws {
        let key = P256.Signing.PrivateKey()
        let signer = Key(publicKey: key.publicKey, sign: { try key.signature(for: $0).rawRepresentation })
        let proof = try Identity.proof(token: "abc", iat: 1_700_000_000, key: signer)
        let parts = proof.split(separator: ".").map(String.init)
        XCTAssertEqual(parts.count, 3)

        let header = try json(parts[0])
        XCTAssertEqual(header["typ"] as? String, "dpop+jwt")
        XCTAssertEqual(header["alg"] as? String, "ES256")
        XCTAssertEqual(header["jwk"] as? [String: String], Identity.jwk(of: key.publicKey))
        let payload = try json(parts[1])
        XCTAssertEqual(payload["iat"] as? Int, 1_700_000_000)
        XCTAssertEqual(payload["ath"] as? String, "ungWv48Bz-pBQUDeXa4iI7ADYaOWF3qctBD_YfIAFa0")   // dpop.js b64u(sha256('abc'))
        XCTAssertEqual(Set(payload.keys), ["iat", "ath"])

        // JWS ES256 is raw r||s (64 bytes), not DER, and verifies over "header.payload".
        let signature = try XCTUnwrap(Data(base64Encoded: base64(parts[2])))
        XCTAssertEqual(signature.count, 64)
        let ecdsa = try P256.Signing.ECDSASignature(rawRepresentation: signature)
        XCTAssertTrue(key.publicKey.isValidSignature(ecdsa, for: Data((parts[0] + "." + parts[1]).utf8)))
    }

    func testBridgeSignIsRawRS() throws {
        let key = P256.Signing.PrivateKey()
        let signer = Key(publicKey: key.publicKey, sign: { try key.signature(for: $0).rawRepresentation })
        let signature = try XCTUnwrap(Data(base64Encoded: base64(Identity.sign("a.b", with: signer))))
        XCTAssertEqual(signature.count, 64)
        XCTAssertTrue(key.publicKey.isValidSignature(try P256.Signing.ECDSASignature(rawRepresentation: signature), for: Data("a.b".utf8)))
    }

    private func base64(_ b64url: String) -> String {
        let s = b64url.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        return s + String(repeating: "=", count: (4 - s.count % 4) % 4)
    }

    private func json(_ part: String) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(Data(base64Encoded: base64(part)))) as? [String: Any])
    }
}

@MainActor
final class SocketTests: XCTestCase {
    func testUrl() {
        let expected = "wss://socket.webfon.dev/ws?token=a.b-c_d&dpop=e.f.g&app=ios"
        XCTAssertEqual(Socket.url(socketUri: "socket.webfon.dev/ws", token: "a.b-c_d", proof: "e.f.g")?.absoluteString, expected)
        XCTAssertEqual(Socket.url(socketUri: "https://socket.webfon.dev/ws", token: "a.b-c_d", proof: "e.f.g")?.absoluteString, expected)
        XCTAssertEqual(Socket.url(socketUri: "WSS://socket.webfon.dev/ws", token: "a.b-c_d", proof: "e.f.g")?.absoluteString, expected)
        XCTAssertEqual(Socket.url(socketUri: "socket.webfon.dev/ws", token: "a+b=", proof: "x")?.absoluteString,
                       "wss://socket.webfon.dev/ws?token=a%2Bb%3D&dpop=x&app=ios")
    }

    func testBackoffBounds() {
        var delay = Socket.firstDelay
        for expected in [3.0, 6, 12, 24, 30, 30] {
            XCTAssertEqual(delay, expected)
            for _ in 0..<200 {
                let (wait, next) = Socket.backoff(delay)
                XCTAssertGreaterThanOrEqual(wait, delay / 2)
                XCTAssertLessThanOrEqual(wait, delay)
                XCTAssertEqual(next, min(delay * 2, 30))
            }
            delay = Socket.backoff(delay).next
        }
    }

    func testClaims() {
        // {"type":"user","exp":1700000000}
        let token = "e30." + Identity.b64url(Data(#"{"type":"user","exp":1700000000}"#.utf8)) + ".sig"
        XCTAssertEqual(Webfon.claims(token)?["type"] as? String, "user")
        XCTAssertEqual(Webfon.claims(token)?["exp"] as? Int, 1_700_000_000)
        XCTAssertNil(Webfon.claims("not-a-jwt"))
    }
}

final class RingCardTests: XCTestCase {
    func testTexts() {
        XCTAssertEqual(RingTexts.of("tr-TR").decline, "Reddet")
        XCTAssertEqual(RingTexts.of("xx").answer, RingTexts.of("en-US").answer)
        XCTAssertTrue(RingTexts.all.values.allSatisfy { $0.count == 3 })
    }
}
