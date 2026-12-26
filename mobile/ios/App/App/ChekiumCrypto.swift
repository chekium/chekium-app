import CryptoKit
import Foundation

// The same sealing as app/src/userkey.ts on the server and the bridge on a computer:
// X25519, HKDF-SHA256 and AES-256-GCM. Sealed bytes are the sender's one-time public
// key (32), the nonce (12), the tag (16) and the ciphertext, in base64.
enum ChekiumCrypto {
    enum Failure: Error { case malformed }

    static func derive(shared: SharedSecret, ephemeral: Data, recipient: Data, aad: String) -> SymmetricKey {
        shared.hkdfDerivedSymmetricKey(using: SHA256.self, salt: ephemeral + recipient, sharedInfo: Data("chekium:v1:ecies:\(aad)".utf8), outputByteCount: 32)
    }

    /// Seals to a public key: only the holder of the private half can open.
    static func seal(to publicKey: Data, aad: String, plaintext: Data) throws -> String {
        let recipient = try Curve25519.KeyAgreement.PublicKey(rawRepresentation: publicKey)
        let ephemeral = Curve25519.KeyAgreement.PrivateKey()
        let ephemeralRaw = ephemeral.publicKey.rawRepresentation
        let key = derive(shared: try ephemeral.sharedSecretFromKeyAgreement(with: recipient), ephemeral: ephemeralRaw, recipient: publicKey, aad: aad)
        let box = try AES.GCM.seal(plaintext, using: key, nonce: AES.GCM.Nonce(), authenticating: Data(aad.utf8))
        return (ephemeralRaw + Data(box.nonce) + box.tag + box.ciphertext).base64EncodedString()
    }

    static func open(with privateKey: Curve25519.KeyAgreement.PrivateKey, aad: String, sealed: String) throws -> Data {
        guard let raw = Data(base64Encoded: sealed), raw.count >= 60 else { throw Failure.malformed }
        let ephemeralRaw = raw.subdata(in: 0..<32)
        let shared = try privateKey.sharedSecretFromKeyAgreement(with: Curve25519.KeyAgreement.PublicKey(rawRepresentation: ephemeralRaw))
        let key = derive(shared: shared, ephemeral: ephemeralRaw, recipient: privateKey.publicKey.rawRepresentation, aad: aad)
        let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: raw.subdata(in: 32..<44)), ciphertext: raw.subdata(in: 60..<raw.count), tag: raw.subdata(in: 44..<60))
        return try AES.GCM.open(box, using: key, authenticating: Data(aad.utf8))
    }

    /// What a person compares between the dashboard and the phone: sixteen hex digits in groups.
    static func fingerprint(_ publicKey: Data) -> String {
        let hex = SHA256.hash(data: publicKey).prefix(8).map { String(format: "%02x", $0) }.joined()
        return stride(from: 0, to: 16, by: 4).map { i in String(hex.dropFirst(i).prefix(4)) }.joined(separator: " ")
    }

    /// The answer to a key request: the record's data key, opened with the user's key and
    /// sealed to the key the server made for this one request. `bound` is what the answer is
    /// bound to: the request and the term the person agreed to (ChekiumRequest.answerAad).
    static func answer(privateKey: Curve25519.KeyAgreement.PrivateKey, bound: String, aad: String, wrapped: String, serverKey: String) throws -> String {
        guard let server = Data(base64Encoded: serverKey), server.count == 32 else { throw Failure.malformed }
        let dataKey = try open(with: privateKey, aad: aad, sealed: wrapped)
        guard dataKey.count == 32 else { throw Failure.malformed }
        return try seal(to: server, aad: bound, plaintext: dataKey)
    }

    // --- bringing the key from a computer (app/src/keytransfer.ts on the server, the bridge's "transfer")

    static func random32() -> Data {
        Data(SymmetricKey(size: .bits256).withUnsafeBytes { Array($0) })
    }

    /// What this phone is bound to before the computer picks its random value.
    static func transferCommitment(publicKey: Data, nonce: Data) -> Data {
        Data(SHA256.hash(data: Data("chekium:v1:transfer-commit".utf8) + publicKey + nonce))
    }

    /// The code both sides show: six digits from this phone's one-time key and both random values.
    static func transferCode(publicKey: Data, nonce: Data, computerNonce: Data) -> String {
        let hash = Array(SHA256.hash(data: Data("chekium:v1:transfer-code".utf8) + publicKey + nonce + computerNonce))
        let n = (UInt32(hash[0]) << 24 | UInt32(hash[1]) << 16 | UInt32(hash[2]) << 8 | UInt32(hash[3])) % 1_000_000
        let digits = String(format: "%06u", n)
        return "\(digits.prefix(3)) \(digits.suffix(3))"
    }

    /// The key a computer sealed to this phone's one-time key. Only the key with the
    /// fingerprint the account uses is accepted; anything else throws.
    static func openTransfer(oneTime: Curve25519.KeyAgreement.PrivateKey, id: String, accountFingerprint: String, sealed: String) throws -> Curve25519.KeyAgreement.PrivateKey {
        let raw = try open(with: oneTime, aad: "transfer:\(id):\(accountFingerprint)", sealed: sealed)
        guard raw.count == 32 else { throw Failure.malformed }
        let key = try Curve25519.KeyAgreement.PrivateKey(rawRepresentation: raw)
        guard fingerprint(key.publicKey.rawRepresentation) == accountFingerprint else { throw Failure.malformed }
        return key
    }

    /// A recovery code is the private key in base64url, as the bridge prints it.
    static func privateKey(fromRecoveryCode code: String) -> Curve25519.KeyAgreement.PrivateKey? {
        var b64 = code.trimmingCharacters(in: .whitespacesAndNewlines).replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        while b64.count % 4 != 0 { b64 += "=" }
        guard let raw = Data(base64Encoded: b64), raw.count == 32 else { return nil }
        return try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: raw)
    }

    static func recoveryCode(_ key: Curve25519.KeyAgreement.PrivateKey) -> String {
        key.rawRepresentation.base64EncodedString().replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: "=", with: "")
    }
}
