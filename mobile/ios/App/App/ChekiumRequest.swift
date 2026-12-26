import CryptoKit
import Foundation

/// A request of the Chekium server, checked by the app itself.
///
/// The app's screens are pages of chekium.dev, and a page could hand this code anything.
/// So what matters when a card or a login's key is handed over comes signed by the server:
/// whom it is sealed to, which card or login it is, and what the person is told. The page
/// only carries the signed bytes. This type checks the signature against the keys built in
/// below, reads the fields, and builds from them both the words shown next to the Face ID
/// prompt and what the answer is bound to. Nothing here comes from the page unsigned except
/// the term of a login's grant, and that is bound into the answer.
///
/// No UIKit on purpose: the tests in mobile/test compile and run this file as it is.
struct ChekiumRequest {
    /// Public halves of the keys the server signs requests with: the one in use and the
    /// next. The server shows the one in use at
    /// https://chekium.dev/.well-known/chekium-request-keys.json
    static let keys = [
        "lVACZVbZC7R7NdHt3dyJvC3yiE7xStOE+0NpOIgKJ+A=",
        "NOuX7Y3VaCY+uMJ9SzO8x2ItK3GmOSgpJfsBwX5axsE=",
    ]

    /// Goes in front of the signed bytes on both sides.
    private static let domain = "chekium:v1:request:"
    /// A phone's clock may be off by this much either way, in seconds.
    private static let clockSlack: Int64 = 5 * 60
    /// No request lives longer than this, in seconds.
    private static let longest: Int64 = 10 * 60

    /// Why a request is not acted on; the message is fit to show.
    struct Refused: Error {
        let message: String
        static let notOurs = Refused(message: "Not a request of Chekium.")
        static let newer = Refused(message: "This request needs a newer version of the app. Update Chekium.")
    }

    let kind: String
    let id: String
    let user: Int64
    let expires: Int64
    let serverKey: Data
    private let fields: [String: Any]

    /// The request, when the server signed these very bytes and it is still good at `now`.
    static func open(_ request: String?, _ signature: String?, now: Int64 = Int64(Date().timeIntervalSince1970), keys: [String] = ChekiumRequest.keys) throws -> ChekiumRequest {
        guard let request, let signature, request.utf8.count <= 8000, let sig = Data(base64Encoded: signature), sig.count == 64 else {
            throw Refused(message: "Not a request of Chekium. Update the app if this keeps happening.")
        }
        let signed = Data((domain + request).utf8)
        let ours = keys.contains { key in
            guard let raw = Data(base64Encoded: key), raw.count == 32, let pub = try? Curve25519.Signing.PublicKey(rawRepresentation: raw) else { return false }
            return pub.isValidSignature(sig, for: signed)
        }
        guard ours else { throw Refused.notOurs }
        guard let fields = (try? JSONSerialization.jsonObject(with: Data(request.utf8))) as? [String: Any] else { throw Refused.notOurs }
        let out = try ChekiumRequest(fields)
        guard out.expires + clockSlack >= now, out.expires <= now + longest + clockSlack else { throw Refused(message: "This request is out of date. Ask again.") }
        return out
    }

    private init(_ fields: [String: Any]) throws {
        self.fields = fields
        guard try ChekiumRequest.number(fields, "v") == 1 else { throw Refused.newer }
        kind = try ChekiumRequest.text(fields, "kind")
        id = try ChekiumRequest.text(fields, "id")
        user = try ChekiumRequest.number(fields, "user")
        expires = try ChekiumRequest.number(fields, "expires")
        guard ChekiumRequest.isId(id), user > 0, let key = Data(base64Encoded: try ChekiumRequest.text(fields, "server_key")), key.count == 32 else { throw Refused.notOurs }
        serverKey = key
        switch kind {
        case "card", "card-session":
            if kind == "card" {
                _ = try text("amount")
                _ = try text("host")
            }
            let last4 = try text("last4")
            guard ChekiumRequest.isId(try text("card")), last4.count == 4, last4.allSatisfy({ $0.isASCII && $0.isNumber }) else { throw Refused.notOurs }
        case "key":
            for name in ["key", "aad", "wrapped", "name", "host"] { _ = try text(name) }
        default:
            throw Refused.newer
        }
    }

    func text(_ name: String) throws -> String {
        try ChekiumRequest.text(fields, name)
    }

    private static func text(_ fields: [String: Any], _ name: String) throws -> String {
        guard let value = fields[name] as? String else { throw Refused.notOurs }
        return value
    }

    private static func number(_ fields: [String: Any], _ name: String) throws -> Int64 {
        // A JSON true is an NSNumber too: only a whole number counts.
        guard let value = fields[name] as? NSNumber, CFGetTypeID(value) != CFBooleanGetTypeID(), value.doubleValue == Double(value.int64Value) else { throw Refused.notOurs }
        return value.int64Value
    }

    private static func isId(_ value: String) -> Bool {
        (8...64).contains(value.count) && value.allSatisfy { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") }
    }

    // --- a card for a payment

    var isCard: Bool { kind == "card" || kind == "card-session" }

    /// What the sealed card is bound to; the server opens it with the same words (handoffAad in app/src/phonecards.ts).
    var cardAad: String { "chekium:v1:user:\(user):card:\(id)" }

    /// What the person reads before agreeing. `label` is this phone's own name for the card.
    func cardWords(label: String) throws -> String {
        let card = "\(ChekiumRequest.line(label, 40)) \u{2022}\u{2022} \(try text("last4"))"
        if kind == "card-session" { return "Keep \(card) ready for this browser session" }
        let amount = ChekiumRequest.line(try text("amount"), 40), host = ChekiumRequest.line(try text("host"), 80)
        return "Pay" + (amount.isEmpty ? "" : " \(amount)") + (host.isEmpty ? "" : " at \(host)") + " with \(card)"
    }

    // --- the key of a saved login

    /// How long the person lets the login be used: the words for it, or nil for a term this app does not know.
    static func termWords(_ grant: String?) -> String? {
        switch grant {
        case "once": return "for 5 minutes"
        case "day": return "for 24 hours"
        default: return nil
        }
    }

    func keyWords(grant: String?) throws -> String {
        guard let term = ChekiumRequest.termWords(grant) else { throw Refused.notOurs }
        let name = ChekiumRequest.line(try text("name"), 60), host = ChekiumRequest.line(try text("host"), 80)
        return "Let your agent use the login \u{201c}\(name)\u{201d}" + (host.isEmpty ? "" : " on \(host)") + " \(term)"
    }

    /// What the answer is bound to: the request and the term the person agreed to (app/src/userkey.ts).
    func answerAad(grant: String) -> String { "answer:\(id):\(grant)" }

    // --- one answer per request

    private static var answeredIds: [String] = []
    private static let lock = NSLock()

    static func answered(_ id: String) -> Bool {
        lock.lock(); defer { lock.unlock() }
        return answeredIds.contains(id)
    }

    static func markAnswered(_ id: String) {
        lock.lock(); defer { lock.unlock() }
        answeredIds.append(id)
        if answeredIds.count > 50 { answeredIds.removeFirst() }
    }

    /// One printable line, however the text came.
    static func line(_ value: String, _ max: Int) -> String {
        let kept = String(String.UnicodeScalarView(value.unicodeScalars.filter { $0.value >= 0x20 && $0.value <= 0x7e }))
        return String(kept.trimmingCharacters(in: .whitespaces).prefix(max))
    }
}
