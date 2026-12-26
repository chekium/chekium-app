import Capacitor
import CryptoKit
import LocalAuthentication
import Security
import UIKit

// The user's key, kept in this phone's keychain. Pages inside the app can ask whether a
// key is here and ask it to answer one key request; the private half never reaches them.
// Every use of it asks for Face ID, Touch ID or the passcode, and says what it is for.
// A recovery code is typed into and shown by native dialogs only, never by a page.

class MainViewController: CAPBridgeViewController {
    override open func capacitorDidLoad() {
        bridge?.registerPluginInstance(ChekiumKeyPlugin())
        bridge?.registerPluginInstance(ChekiumScanPlugin())
        bridge?.registerPluginInstance(ChekiumCardsPlugin())
        // The edge swipe goes back from the dashboard to the app's own first screen.
        webView?.allowsBackForwardNavigationGestures = true
    }
}

enum KeyStore {
    private static let service = "dev.chekium.app.userkey"

    private static func query(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    /// The public half is kept beside the private one, readable without asking the person.
    static func publicKey() -> Data? {
        var q = query("public")
        q[kSecReturnData as String] = true
        var out: CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    static func save(_ key: Curve25519.KeyAgreement.PrivateKey) -> Bool {
        remove()
        var priv = query("private")
        priv[kSecValueData as String] = key.rawRepresentation
        #if targetEnvironment(simulator)
        // A simulator has no passcode, so the stronger class below is not available there.
        priv[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        #else
        // Stays on this device, leaves no backup, and opens only after the person is checked.
        guard let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .userPresence, nil) else { return false }
        priv[kSecAttrAccessControl as String] = access
        #endif
        guard SecItemAdd(priv as CFDictionary, nil) == errSecSuccess else { return false }
        var pub = query("public")
        pub[kSecValueData as String] = key.publicKey.rawRepresentation
        pub[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(pub as CFDictionary, nil) == errSecSuccess
    }

    static func remove() {
        SecItemDelete(query("private") as CFDictionary)
        SecItemDelete(query("public") as CFDictionary)
    }

    /// The private key, after the person has been checked in `context`.
    static func privateKey(_ context: LAContext) -> Curve25519.KeyAgreement.PrivateKey? {
        var q = query("private")
        q[kSecReturnData as String] = true
        q[kSecUseAuthenticationContext as String] = context
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let raw = out as? Data else { return nil }
        return try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: raw)
    }

    /// Asks for Face ID, Touch ID or the passcode with the reason shown to the person.
    static func check(_ reason: String, then: @escaping (LAContext?) -> Void) {
        let context = LAContext()
        var error: NSError?
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: &error) else {
            #if targetEnvironment(simulator)
            // A simulator with nothing enrolled: let the concept run.
            then(context)
            #else
            then(nil)
            #endif
            return
        }
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) { ok, _ in then(ok ? context : nil) }
    }

    static var protection: String {
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { return "none" }
        switch context.biometryType {
        case .faceID: return "Face ID"
        case .touchID: return "Touch ID"
        default: return "passcode"
        }
    }
}

@objc(ChekiumKeyPlugin)
class ChekiumKeyPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "ChekiumKeyPlugin"
    let jsName = "ChekiumKey"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "status", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "create", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "recover", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "showRecoveryCode", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "answer", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "remove", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "transferBegin", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "transferPending", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "transferCode", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "transferFinish", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "transferCancel", returnType: CAPPluginReturnPromise),
    ]

    // Bringing the key from the computer that holds it (app/src/keytransfer.ts). The one-time
    // pair lives in this object's memory only. A page can start a transfer and pass public
    // values along, but it never sees the pair's private half or the key that arrives, and
    // the code the person compares is worked out and shown here.
    private struct Transfer {
        let key: Curve25519.KeyAgreement.PrivateKey
        let nonce: Data
        var computerNonce: Data?
        var commitment: Data { ChekiumCrypto.transferCommitment(publicKey: key.publicKey.rawRepresentation, nonce: nonce) }
    }
    private var transfer: Transfer?
    private let transferLock = NSLock()

    private static func decode32(_ value: String?) -> Data? {
        guard let value, let raw = Data(base64Encoded: value), raw.count == 32 else { return nil }
        return raw
    }

    /// Makes the one-time pair and gives out a commitment to it; the public key itself goes out later.
    @objc func transferBegin(_ call: CAPPluginCall) {
        guard KeyStore.publicKey() == nil else { return call.reject("This phone already has a key.") }
        transferLock.lock()
        let fresh = Transfer(key: Curve25519.KeyAgreement.PrivateKey(), nonce: ChekiumCrypto.random32(), computerNonce: nil)
        transfer = fresh
        transferLock.unlock()
        call.resolve(["commitment": fresh.commitment.base64EncodedString()])
    }

    /// Whether a transfer begun on this phone is in progress, and its code once there is one.
    @objc func transferPending(_ call: CAPPluginCall) {
        transferLock.lock()
        let now = transfer
        transferLock.unlock()
        guard let now else { return call.resolve(["pending": false]) }
        var out: [String: Any] = ["pending": true, "commitment": now.commitment.base64EncodedString()]
        if let computerNonce = now.computerNonce {
            out["code"] = ChekiumCrypto.transferCode(publicKey: now.key.publicKey.rawRepresentation, nonce: now.nonce, computerNonce: computerNonce)
        }
        call.resolve(out)
    }

    /// The computer's random value has arrived: shows the code and gives out this phone's
    /// one-time public key. A transfer takes one such value; a second, different one ends it,
    /// or whoever passes the values along could try values until the code suited them.
    @objc func transferCode(_ call: CAPPluginCall) {
        guard let nonce = Self.decode32(call.getString("nonce")) else { return call.reject("Not a transfer.") }
        transferLock.lock()
        guard var now = transfer else {
            transferLock.unlock()
            return call.reject("No transfer in progress.")
        }
        if let had = now.computerNonce, had != nonce {
            transfer = nil
            transferLock.unlock()
            return call.reject("This transfer was interfered with. Start again.")
        }
        now.computerNonce = nonce
        transfer = now
        transferLock.unlock()
        let pub = now.key.publicKey.rawRepresentation
        let code = ChekiumCrypto.transferCode(publicKey: pub, nonce: now.nonce, computerNonce: nonce)
        DispatchQueue.main.async {
            let alert = UIAlertController(
                title: "Code: \(code)",
                message: "Your computer will show a code too. Type yes there only if it shows \(code). If it shows another code, answer no: your master secret would go to somebody else.",
                preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in
                self.wipeTransfer()
                call.reject("Cancelled.")
            })
            alert.addAction(UIAlertAction(title: "Continue", style: .default) { _ in
                call.resolve(["public_key": pub.base64EncodedString(), "nonce": now.nonce.base64EncodedString(), "code": code])
            })
            self.bridge?.viewController?.present(alert, animated: true)
        }
    }

    /// Takes the key the computer sealed to this phone's one-time key and stores it as
    /// `recover` does. Only the key with the account's fingerprint is stored. The one-time
    /// pair is gone afterwards, whatever the outcome.
    @objc func transferFinish(_ call: CAPPluginCall) {
        transferLock.lock()
        let now = transfer
        transfer = nil
        transferLock.unlock()
        guard let now, now.computerNonce != nil else { return call.reject("No transfer in progress.") }
        guard let id = call.getString("id"), let sealed = call.getString("sealed"), let wanted = call.getString("fingerprint") else { return call.reject("Not a transfer.") }
        guard KeyStore.publicKey() == nil else { return call.reject("This phone already has a key.") }
        guard let key = try? ChekiumCrypto.openTransfer(oneTime: now.key, id: id, accountFingerprint: wanted, sealed: sealed) else {
            return call.reject("What arrived is not the master secret of your account. Nothing was stored.")
        }
        guard KeyStore.save(key) else { return call.reject("The key could not be saved. A passcode must be set on this phone.") }
        call.resolve(state())
    }

    @objc func transferCancel(_ call: CAPPluginCall) {
        wipeTransfer()
        call.resolve()
    }

    private func wipeTransfer() {
        transferLock.lock()
        transfer = nil
        transferLock.unlock()
    }

    private func state() -> [String: Any] {
        guard let pub = KeyStore.publicKey() else { return ["exists": false, "protection": KeyStore.protection] }
        return ["exists": true, "public_key": pub.base64EncodedString(), "fingerprint": ChekiumCrypto.fingerprint(pub), "protection": KeyStore.protection]
    }

    @objc func status(_ call: CAPPluginCall) { call.resolve(state()) }

    /// Makes a key on this phone and shows its recovery code once, in a native dialog.
    @objc func create(_ call: CAPPluginCall) {
        guard KeyStore.publicKey() == nil else { return call.reject("This phone already has a key.") }
        let key = Curve25519.KeyAgreement.PrivateKey()
        guard KeyStore.save(key) else { return call.reject("The key could not be saved. A passcode must be set on this phone.") }
        showCode(ChekiumCrypto.recoveryCode(key)) { call.resolve(self.state()) }
    }

    /// Puts an existing key on this phone: the person types its recovery code into a native dialog.
    @objc func recover(_ call: CAPPluginCall) {
        guard KeyStore.publicKey() == nil else { return call.reject("This phone already has a key.") }
        DispatchQueue.main.async {
            let alert = UIAlertController(title: "Recovery code", message: "The code of the key your account already uses. On the computer that has it: npx -y @chekium/mcp recovery", preferredStyle: .alert)
            alert.addTextField { field in
                field.isSecureTextEntry = true
                field.autocorrectionType = .no
                field.autocapitalizationType = .none
                field.accessibilityIdentifier = "recovery-code"
            }
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in call.reject("Cancelled.") })
            alert.addAction(UIAlertAction(title: "Use this key", style: .default) { _ in
                guard let key = ChekiumCrypto.privateKey(fromRecoveryCode: alert.textFields?.first?.text ?? "") else { return call.reject("This is not a recovery code.") }
                guard KeyStore.save(key) else { return call.reject("The key could not be saved. A passcode must be set on this phone.") }
                call.resolve(self.state())
            })
            self.bridge?.viewController?.present(alert, animated: true)
        }
    }

    @objc func showRecoveryCode(_ call: CAPPluginCall) {
        KeyStore.check("Show the recovery code of your Chekium key") { context in
            guard let context, let key = KeyStore.privateKey(context) else { return call.reject("Not confirmed.") }
            self.showCode(ChekiumCrypto.recoveryCode(key)) { call.resolve() }
        }
    }

    /// Answers one key request (see app/src/userkey.ts). The request comes signed by the
    /// server (ChekiumRequest): this code checks it, tells the person in its own words which
    /// login, on which site and for how long, and after they agree seals the data key of that
    /// one login to the one-time key the request names, bound to the term they agreed to.
    @objc func answer(_ call: CAPPluginCall) {
        guard let pub = KeyStore.publicKey() else { return call.reject("This phone has no key.") }
        let request: ChekiumRequest, words: String, grant = call.getString("grant") ?? ""
        do {
            request = try ChekiumRequest.open(call.getString("request"), call.getString("signature"))
            guard request.kind == "key" else { throw ChekiumRequest.Refused(message: "Not a key request.") }
            guard !ChekiumRequest.answered(request.id) else { throw ChekiumRequest.Refused(message: "This request was answered already.") }
            let wanted = try request.text("key")
            guard wanted == ChekiumCrypto.fingerprint(pub) else {
                throw ChekiumRequest.Refused(message: "This login is protected by another key (\(ChekiumRequest.line(wanted, 40))) than the one on this phone.")
            }
            words = try request.keyWords(grant: grant)
        } catch let refused as ChekiumRequest.Refused {
            return call.reject(refused.message)
        } catch {
            return call.reject("Not a key request.")
        }
        KeyStore.check(words) { context in
            guard let context, let key = KeyStore.privateKey(context) else { return call.reject("Not confirmed.") }
            guard let aad = try? request.text("aad"), let wrapped = try? request.text("wrapped"), let serverKey = try? request.text("server_key"),
                  let sealed = try? ChekiumCrypto.answer(privateKey: key, bound: request.answerAad(grant: grant), aad: aad, wrapped: wrapped, serverKey: serverKey) else {
                return call.reject("The key on this phone does not open this login.")
            }
            ChekiumRequest.markAnswered(request.id)
            call.resolve(["id": request.id, "sealed": sealed])
        }
    }

    @objc func remove(_ call: CAPPluginCall) {
        KeyStore.check("Remove the Chekium key from this phone") { context in
            guard context != nil else { return call.reject("Not confirmed.") }
            KeyStore.remove()
            call.resolve(self.state())
        }
    }

    private func showCode(_ code: String, then: @escaping () -> Void) {
        DispatchQueue.main.async {
            let alert = UIAlertController(
                title: "Recovery code",
                message: "\(code)\n\nWrite it down and keep it where you keep other recovery codes. It is the only way to put this key on another device or to get it back.",
                preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "I have saved it", style: .default) { _ in then() })
            self.bridge?.viewController?.present(alert, animated: true)
        }
    }
}
