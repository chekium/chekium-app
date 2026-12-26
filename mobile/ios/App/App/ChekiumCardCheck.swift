import Foundation

// What the app's own form for a card checks before the card is stored, and the shape the
// card leaves the phone in (sealed) for one payment. The same rules as normalizeCard in
// app/src/vault.ts. No UI and no keychain here, so that it runs in a test on a computer.
struct ChekiumCard {
    let number: String
    let month: String
    let year: String
    let cvc: String
    let name: String

    var last4: String { String(number.suffix(4)) }

    /// The card as the server's typing path takes it.
    func json() throws -> Data {
        try JSONSerialization.data(withJSONObject: ["number": number, "exp_month": month, "exp_year": year, "cvc": cvc, "name": name])
    }
}

enum ChekiumCardCheck {
    /// Carries what to tell the person about the form, and the field it is about: number, expiry, cvc or name.
    struct Invalid: Error {
        let field: String
        let message: String
    }

    private static func digits(_ s: String) -> String { s.filter { $0.isASCII && $0.isNumber } }

    /// The card number as the form shows it while it is typed: digits only, in groups of four.
    static func groups(_ raw: String) -> String {
        var out = ""
        for (i, ch) in digits(raw).prefix(19).enumerated() {
            if i > 0 && i % 4 == 0 { out.append(" ") }
            out.append(ch)
        }
        return out
    }

    /// The expiry as the form shows it while it is typed: MM/YY, the slash put in by the form.
    /// A date that arrives whole (pasted, or filled in by the phone) may be MM/YYYY, MMYY,
    /// MMYYYY or YYYY-MM. `deleting`: the last change removed a character, so no slash is added back.
    static func expiryText(_ typed: String, deleting: Bool) -> String {
        var raw = typed
        let trimmed = raw.trimmingCharacters(in: .whitespaces)
        let iso = trimmed.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        if iso.count == 2, allDigits(iso[0], 4...4), allDigits(iso[1], 1...2) { raw = "\(iso[1])/\(iso[0])" }
        var month: String
        var year: String
        var slash: Bool
        let whole = raw.trimmingCharacters(in: .whitespaces).split(whereSeparator: { "/.- ".contains($0) }).map(String.init)
        if whole.count == 2, allDigits(whole[0], 1...2), whole[1].count == 2 || whole[1].count == 4, allDigits(whole[1], 2...4),
           !raw.contains(where: { !($0.isASCII && $0.isNumber) && !"/.- ".contains($0) }) {
            month = whole[0]
            year = whole[1].count == 4 ? String(whole[1].suffix(2)) : whole[1]
            slash = true
        } else if let cut = raw.firstIndex(where: { !($0.isASCII && $0.isNumber) }) {
            month = String(digits(String(raw[..<cut])).prefix(2))
            year = digits(String(raw[cut...]))
            if month.isEmpty { return "" }
            slash = true
        } else {
            var d = raw
            // A first digit above 1 can only be a month of one digit.
            if let first = d.first, first > "1" { d = "0" + d }
            if d.count >= 6 { d = String(d.prefix(2)) + String(d.dropFirst(4).prefix(2)) }
            month = String(d.prefix(2))
            year = String(d.dropFirst(2))
            slash = d.count > 2 || (d.count == 2 && !deleting)
        }
        if slash && month.count == 1 { month = "0" + month }
        year = String(year.prefix(2))
        return slash ? "\(month)/\(year)" : month
    }

    static func luhn(_ digits: String) -> Bool {
        var sum = 0
        var twice = false
        for ch in digits.reversed() {
            guard var d = ch.wholeNumberValue else { return false }
            if twice {
                d *= 2
                if d > 9 { d -= 9 }
            }
            sum += d
            twice.toggle()
        }
        return sum % 10 == 0
    }

    private static func allDigits(_ s: String, _ range: ClosedRange<Int>) -> Bool {
        range.contains(s.count) && s.allSatisfy { $0.isASCII && $0.isNumber }
    }

    /// `expiry` is MM/YY or MM/YYYY.
    static func check(number: String, expiry: String, cvc: String, name: String, nowYear: Int, nowMonth: Int) throws -> ChekiumCard {
        let digits = number.filter { !$0.isWhitespace && $0 != "-" }
        guard allDigits(digits, 12...19), luhn(digits) else { throw Invalid(field: "number", message: "Check the card number.") }
        let parts = expiry.trimmingCharacters(in: .whitespaces).split(whereSeparator: { "/.- ".contains($0) }).map(String.init)
        guard parts.count == 2, allDigits(parts[0], 1...2), parts[1].count == 2 || parts[1].count == 4, allDigits(parts[1], 2...4), let month = Int(parts[0]), var year = Int(parts[1]) else {
            throw Invalid(field: "expiry", message: "Enter the expiry date as MM/YY.")
        }
        if year < 100 { year += 2000 }
        guard (1...12).contains(month) else { throw Invalid(field: "expiry", message: "Expiry month should be 1 to 12.") }
        guard year <= nowYear + 25, year > nowYear || (year == nowYear && month >= nowMonth) else { throw Invalid(field: "expiry", message: "This card has expired, or the expiry date is wrong.") }
        let code = cvc.trimmingCharacters(in: .whitespaces)
        guard allDigits(code, 3...4) else { throw Invalid(field: "cvc", message: "The security code is 3 or 4 digits.") }
        let holder = name.trimmingCharacters(in: .whitespaces)
        guard !holder.isEmpty, holder.count <= 100 else { throw Invalid(field: "name", message: "Enter the name on the card.") }
        return ChekiumCard(number: digits, month: String(format: "%02d", month), year: String(year), cvc: code, name: holder)
    }

    /// A label as the account shows it: printable, short, and never something that reads as a card number.
    static func cleanLabel(_ raw: String, last4: String) -> String {
        let banned = Set("<>\"'&`\\")
        let kept = String(raw.unicodeScalars.filter { $0.value >= 0x20 && $0.value <= 0x7e }.map(Character.init).filter { !banned.contains($0) })
        let label = String(kept.split(separator: " ", omittingEmptySubsequences: true).joined(separator: " ").prefix(40)).trimmingCharacters(in: .whitespaces)
        // Seven digits in a row, spaces and dashes between them aside, read as a card number.
        var run = 0
        var longest = 0
        for ch in label {
            if ch.isNumber {
                run += 1
                longest = max(longest, run)
            } else if ch != " " && ch != "-" {
                run = 0
            }
        }
        return label.isEmpty || longest >= 7 ? "Card \(last4)" : label
    }
}
