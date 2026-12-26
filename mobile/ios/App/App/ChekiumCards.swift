import Capacitor
import Foundation
import LocalAuthentication
import Security
import UIKit

// Payment cards, kept in this phone's keychain only (docs/17-mobile-app.md). A page inside
// the app can list them by name and last four digits, ask for the app's own form to add one,
// remove one, and ask for one to be sealed for a single approved payment. The card itself
// never reaches a page: it is typed into the app's own screen (CardFormController), stored so that reading it needs
// Face ID, Touch ID or the passcode, and leaves only sealed to the key the server made for
// one approval.

enum CardStore {
    private static let service = "dev.chekium.app.cards"
    static let maxCards = 10

    struct Meta: Codable {
        let id: String
        let label: String
        let last4: String
        var view: [String: Any] { ["id": id, "label": label, "last4": last4] }
    }

    private static func query(_ account: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: account]
    }

    /// Names and last digits, readable without asking the person.
    static func index() -> [Meta] {
        var q = query("index")
        q[kSecReturnData as String] = true
        var out: CFTypeRef?
        guard SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess, let raw = out as? Data else { return [] }
        return (try? JSONDecoder().decode([Meta].self, from: raw)) ?? []
    }

    private static func saveIndex(_ all: [Meta]) -> Bool {
        guard let raw = try? JSONEncoder().encode(all) else { return false }
        SecItemDelete(query("index") as CFDictionary)
        var q = query("index")
        q[kSecValueData as String] = raw
        q[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(q as CFDictionary, nil) == errSecSuccess
    }

    static func save(_ card: ChekiumCard, label: String) -> Meta? {
        guard let json = try? card.json() else { return nil }
        let meta = Meta(id: UUID().uuidString.lowercased(), label: label, last4: card.last4)
        var q = query("card:\(meta.id)")
        q[kSecValueData as String] = json
        #if targetEnvironment(simulator)
        // A simulator has no passcode, so the stronger class below is not available there.
        q[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        #else
        // Stays on this device, leaves no backup, and opens only after the person is checked.
        guard let access = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .userPresence, nil) else { return nil }
        q[kSecAttrAccessControl as String] = access
        #endif
        guard SecItemAdd(q as CFDictionary, nil) == errSecSuccess else { return nil }
        guard saveIndex(index() + [meta]) else {
            SecItemDelete(query("card:\(meta.id)") as CFDictionary)
            return nil
        }
        return meta
    }

    static func remove(_ id: String) {
        SecItemDelete(query("card:\(id)") as CFDictionary)
        _ = saveIndex(index().filter { $0.id != id })
    }

    /// The card's JSON, after the person has been checked in `context`.
    static func card(_ id: String, _ context: LAContext) -> Data? {
        var q = query("card:\(id)")
        q[kSecReturnData as String] = true
        q[kSecUseAuthenticationContext as String] = context
        var out: CFTypeRef?
        return SecItemCopyMatching(q as CFDictionary, &out) == errSecSuccess ? out as? Data : nil
    }

    static var canCheck: Bool {
        #if targetEnvironment(simulator)
        return true
        #else
        return LAContext().canEvaluatePolicy(.deviceOwnerAuthentication, error: nil)
        #endif
    }

    /// Asks for Face ID, Touch ID or the passcode with the reason shown to the person.
    static func check(_ reason: String, then: @escaping (LAContext?) -> Void) {
        let context = LAContext()
        guard context.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else {
            #if targetEnvironment(simulator)
            // A simulator with nothing enrolled: let the flow run.
            then(context)
            #else
            then(nil)
            #endif
            return
        }
        context.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: reason) { ok, _ in then(ok ? context : nil) }
    }
}

@objc(ChekiumCardsPlugin)
class ChekiumCardsPlugin: CAPPlugin, CAPBridgedPlugin {
    let identifier = "ChekiumCardsPlugin"
    let jsName = "ChekiumCards"
    let pluginMethods: [CAPPluginMethod] = [
        CAPPluginMethod(name: "list", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "add", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "remove", returnType: CAPPluginReturnPromise),
        CAPPluginMethod(name: "seal", returnType: CAPPluginReturnPromise),
    ]

    /// Names and last digits of the cards on this phone. Nothing secret.
    @objc func list(_ call: CAPPluginCall) {
        call.resolve(["cards": CardStore.index().map { $0.view }])
    }

    /// Shows the app's own form for a new card, checks it, stores the card and answers with its name and last digits.
    @objc func add(_ call: CAPPluginCall) {
        guard CardStore.canCheck else { return call.reject("Set a passcode on this phone first: cards are kept behind it.") }
        guard CardStore.index().count < CardStore.maxCards else { return call.reject("This phone keeps up to \(CardStore.maxCards) cards. Remove one first.") }
        DispatchQueue.main.async {
            guard let host = self.bridge?.viewController else { return call.reject("The card could not be saved on this phone.") }
            let form = CardFormController()
            form.done = { saved in
                if let saved { call.resolve(saved.view) } else { call.reject("Cancelled.") }
            }
            form.modalPresentationStyle = .pageSheet
            host.present(form, animated: true)
        }
    }

    /// Removes a card from this phone, after the person agrees in the app's own dialog: a page cannot do it alone.
    @objc func remove(_ call: CAPPluginCall) {
        guard let id = call.getString("id") else { return call.reject("Not a card.") }
        guard let meta = CardStore.index().first(where: { $0.id == id }) else { return call.resolve() }
        DispatchQueue.main.async {
            guard let host = self.bridge?.viewController else { return call.reject("The card could not be removed from this phone.") }
            let alert = UIAlertController(
                title: "Remove the card?",
                message: "Remove \(meta.label) \u{2022}\u{2022} \(meta.last4) from this phone? To pay with it again you will have to add it again.",
                preferredStyle: .alert)
            alert.addAction(UIAlertAction(title: "Cancel", style: .cancel) { _ in call.reject("Cancelled.") })
            alert.addAction(UIAlertAction(title: "Remove", style: .destructive) { _ in
                CardStore.remove(id)
                call.resolve()
            })
            host.present(alert, animated: true)
        }
    }

    /// Hands one card over for one approved payment. The request comes signed by the server
    /// (ChekiumRequest): this code checks it, tells the person in its own words what they
    /// agree to, and after they agree seals the card to the key that request names
    /// (app/src/phonecards.ts). Only the sealed bytes go back to the page.
    @objc func seal(_ call: CAPPluginCall) {
        let request: ChekiumRequest, id: String, words: String
        do {
            request = try ChekiumRequest.open(call.getString("request"), call.getString("signature"))
            guard request.isCard else { throw ChekiumRequest.Refused(message: "Not a payment request.") }
            guard !ChekiumRequest.answered(request.id) else { throw ChekiumRequest.Refused(message: "This request was answered already.") }
            id = try request.text("card")
            guard let meta = CardStore.index().first(where: { $0.id == id }), meta.last4 == (try request.text("last4")) else {
                throw ChekiumRequest.Refused(message: "This card is not on this phone.")
            }
            words = try request.cardWords(label: meta.label)
        } catch let refused as ChekiumRequest.Refused {
            return call.reject(refused.message)
        } catch {
            return call.reject("Not a payment request.")
        }
        CardStore.check(words) { context in
            guard let context else { return call.reject("Not confirmed.") }
            guard let card = CardStore.card(id, context) else { return call.reject("The card on this phone could not be used. Remove it and add it again.") }
            guard let sealed = try? ChekiumCrypto.seal(to: request.serverKey, aad: request.cardAad, plaintext: card) else { return call.reject("The card could not be prepared for this payment.") }
            ChekiumRequest.markAnswered(request.id)
            call.resolve(["sealed": sealed])
        }
    }
}

// --- the screen for a new card

/// The dashboard's palette (app/static/app.css), dark or light as the phone is.
private enum CardPalette {
    private static func pair(_ light: UInt32, _ dark: UInt32) -> UIColor {
        UIColor { traits in
            let hex = traits.userInterfaceStyle == .dark ? dark : light
            return UIColor(red: CGFloat((hex >> 16) & 0xff) / 255, green: CGFloat((hex >> 8) & 0xff) / 255, blue: CGFloat(hex & 0xff) / 255, alpha: 1)
        }
    }
    static let page = pair(0xf5f4ef, 0x0f1413)
    static let surface = pair(0xffffff, 0x161c1b)
    static let controlBorder = pair(0x8c887e, 0x66716e)
    static let text = pair(0x15181b, 0xecefec)
    static let text2 = pair(0x545a5f, 0xa3ada9)
    static let text3 = pair(0x62676b, 0x85908c)
    static let accent = pair(0x1e6b5c, 0x5cc2a6)
    static let onAccent = pair(0xffffff, 0x0b1412)
    static let danger = pair(0xb3261e, 0xf08a80)
}

/// A text field with room inside its frame.
private final class CardInput: UITextField {
    private let inset = UIEdgeInsets(top: 0, left: 14, bottom: 0, right: 14)
    override func textRect(forBounds bounds: CGRect) -> CGRect { bounds.inset(by: inset) }
    override func editingRect(forBounds bounds: CGRect) -> CGRect { bounds.inset(by: inset) }
    override func placeholderRect(forBounds bounds: CGRect) -> CGRect { bounds.inset(by: inset) }
}

/// One field: its name above, what is wrong with it below.
private final class CardField {
    let box = UIStackView()
    let input = CardInput()
    let error = UILabel()
    var wrong = false

    init(_ name: String, placeholder: String, id: String) {
        box.axis = .vertical
        box.spacing = 6
        let label = UILabel()
        label.text = name
        label.font = .preferredFont(forTextStyle: .footnote)
        label.textColor = CardPalette.text2
        label.adjustsFontForContentSizeCategory = true
        input.attributedPlaceholder = NSAttributedString(string: placeholder, attributes: [.foregroundColor: CardPalette.text3])
        input.accessibilityIdentifier = id
        input.accessibilityLabel = name
        input.font = .preferredFont(forTextStyle: .body)
        input.adjustsFontForContentSizeCategory = true
        input.textColor = CardPalette.text
        input.tintColor = CardPalette.accent
        input.backgroundColor = CardPalette.surface
        input.autocorrectionType = .no
        input.spellCheckingType = .no
        input.layer.cornerRadius = 10
        input.heightAnchor.constraint(greaterThanOrEqualToConstant: 50).isActive = true
        error.font = .preferredFont(forTextStyle: .footnote)
        error.textColor = CardPalette.danger
        error.numberOfLines = 0
        error.isHidden = true
        box.addArrangedSubview(label)
        box.addArrangedSubview(input)
        box.addArrangedSubview(error)
    }

    func say(_ message: String?) {
        wrong = message != nil
        error.text = message
        error.isHidden = message == nil
        frame()
    }

    /// Layer colours do not follow the theme by themselves: called again when it changes.
    func frame(_ traits: UITraitCollection? = nil) {
        let focused = input.isFirstResponder
        input.layer.borderWidth = focused || wrong ? 2 : 1
        input.layer.borderColor = (wrong ? CardPalette.danger : focused ? CardPalette.accent : CardPalette.controlBorder).resolvedColor(with: traits ?? input.traitCollection).cgColor
    }
}

/// The app's own screen for a new card: a sheet in the colours of the dashboard. The number is
/// grouped in fours as it is typed, the expiry gets its slash, and what is wrong is said under
/// the field it concerns. The fields tell the phone what they are, so a saved card can be offered.
final class CardFormController: UIViewController, UITextFieldDelegate, UIAdaptivePresentationControllerDelegate {
    /// Called once: with the stored card's name and digits, or nil when the person closed the form.
    var done: ((CardStore.Meta?) -> Void)?

    private let number = CardField("Card number", placeholder: "1234 5678 9012 3456", id: "card-number")
    private let expiry = CardField("Expiry date", placeholder: "MM/YY", id: "card-expiry")
    private let cvc = CardField("Security code", placeholder: "CVC", id: "card-cvc")
    private let name = CardField("Name on card", placeholder: "As printed on the card", id: "card-name")
    private let label = CardField("A name for yourself", placeholder: "For example, Travel", id: "card-label")
    private var fields: [CardField] { [number, expiry, cvc, name, label] }
    private var expiryLength = 0

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = CardPalette.page
        presentationController?.delegate = self

        let title = UILabel()
        title.text = "Add a card"
        title.font = .systemFont(ofSize: 28, weight: .bold)
        title.textColor = CardPalette.text
        let note = UILabel()
        note.text = "Stored on this phone, behind Face ID, Touch ID or your passcode. Chekium keeps only its name and last four digits. When you approve a payment, the card is sent for it and not kept."
        note.font = .preferredFont(forTextStyle: .subheadline)
        note.textColor = CardPalette.text2
        note.numberOfLines = 0
        let labelNote = UILabel()
        labelNote.text = "Your agent asks for the card by this name."
        labelNote.font = .preferredFont(forTextStyle: .footnote)
        labelNote.textColor = CardPalette.text3
        labelNote.numberOfLines = 0
        label.box.addArrangedSubview(labelNote)

        number.input.keyboardType = .numberPad
        number.input.textContentType = .creditCardNumber
        expiry.input.keyboardType = .numberPad
        cvc.input.keyboardType = .numberPad
        cvc.input.isSecureTextEntry = true
        name.input.autocapitalizationType = .allCharacters
        name.input.textContentType = .name
        label.input.autocapitalizationType = .sentences
        label.input.returnKeyType = .done
        if #available(iOS 17.0, *) {
            expiry.input.textContentType = .creditCardExpiration
            cvc.input.textContentType = .creditCardSecurityCode
            name.input.textContentType = .creditCardName
        }
        for field in fields {
            field.input.delegate = self
            field.input.addTarget(self, action: #selector(edited(_:)), for: .editingChanged)
            field.frame()
        }

        let row = UIStackView(arrangedSubviews: [expiry.box, cvc.box])
        row.axis = .horizontal
        row.spacing = 12
        row.distribution = .fillEqually
        row.alignment = .top

        var saveStyle = UIButton.Configuration.filled()
        saveStyle.title = "Save card"
        saveStyle.baseBackgroundColor = CardPalette.accent
        saveStyle.baseForegroundColor = CardPalette.onAccent
        saveStyle.cornerStyle = .fixed
        saveStyle.background.cornerRadius = 10
        saveStyle.contentInsets = NSDirectionalEdgeInsets(top: 15, leading: 16, bottom: 15, trailing: 16)
        let save = UIButton(configuration: saveStyle, primaryAction: UIAction { [weak self] _ in self?.save() })
        save.accessibilityIdentifier = "card-save"
        var cancelStyle = UIButton.Configuration.plain()
        cancelStyle.title = "Cancel"
        cancelStyle.baseForegroundColor = CardPalette.text2
        let cancel = UIButton(configuration: cancelStyle, primaryAction: UIAction { [weak self] _ in self?.finish(nil) })

        let stack = UIStackView(arrangedSubviews: [title, note, number.box, row, name.box, label.box, save, cancel])
        stack.axis = .vertical
        stack.spacing = 18
        stack.setCustomSpacing(8, after: title)
        stack.setCustomSpacing(24, after: note)
        stack.setCustomSpacing(28, after: label.box)
        stack.setCustomSpacing(8, after: save)
        stack.translatesAutoresizingMaskIntoConstraints = false

        let scroll = UIScrollView()
        scroll.keyboardDismissMode = .interactive
        scroll.alwaysBounceVertical = true
        scroll.translatesAutoresizingMaskIntoConstraints = false
        scroll.addSubview(stack)
        view.addSubview(scroll)
        NSLayoutConstraint.activate([
            scroll.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
            scroll.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            scroll.trailingAnchor.constraint(equalTo: view.trailingAnchor),
            scroll.bottomAnchor.constraint(equalTo: view.keyboardLayoutGuide.topAnchor),
            stack.topAnchor.constraint(equalTo: scroll.contentLayoutGuide.topAnchor, constant: 28),
            stack.bottomAnchor.constraint(equalTo: scroll.contentLayoutGuide.bottomAnchor, constant: -24),
            stack.leadingAnchor.constraint(equalTo: scroll.frameLayoutGuide.leadingAnchor, constant: 20),
            stack.trailingAnchor.constraint(equalTo: scroll.frameLayoutGuide.trailingAnchor, constant: -20),
        ])
    }

    override func viewDidAppear(_ animated: Bool) {
        super.viewDidAppear(animated)
        number.input.becomeFirstResponder()
    }

    override func traitCollectionDidChange(_ previous: UITraitCollection?) {
        super.traitCollectionDidChange(previous)
        fields.forEach { $0.frame(traitCollection) }
    }

    @objc private func edited(_ input: UITextField) {
        guard let field = fields.first(where: { $0.input === input }) else { return }
        let raw = input.text ?? ""
        if field === number {
            let shaped = ChekiumCardCheck.groups(raw)
            if shaped != raw { input.text = shaped }
        } else if field === expiry {
            let shaped = ChekiumCardCheck.expiryText(raw, deleting: raw.count < expiryLength)
            if shaped != raw { input.text = shaped }
            expiryLength = shaped.count
        } else if field === cvc {
            let shaped = String(raw.filter { $0.isASCII && $0.isNumber }.prefix(4))
            if shaped != raw { input.text = shaped }
        }
        // What was wrong is taken back as soon as the field is touched again.
        if field.wrong { field.say(nil) }
    }

    func textFieldDidBeginEditing(_ textField: UITextField) { fields.forEach { $0.frame() } }
    func textFieldDidEndEditing(_ textField: UITextField) { fields.forEach { $0.frame() } }

    func textFieldShouldReturn(_ textField: UITextField) -> Bool {
        if let i = fields.firstIndex(where: { $0.input === textField }), i + 1 < fields.count {
            fields[i + 1].input.becomeFirstResponder()
        } else {
            textField.resignFirstResponder()
        }
        return false
    }

    private func save() {
        fields.forEach { $0.say(nil) }
        let text = { (field: CardField) in field.input.text ?? "" }
        let now = Calendar(identifier: .gregorian).dateComponents(in: TimeZone(identifier: "UTC")!, from: Date())
        do {
            let card = try ChekiumCardCheck.check(number: text(number), expiry: text(expiry), cvc: text(cvc), name: text(name), nowYear: now.year ?? 0, nowMonth: now.month ?? 0)
            guard let saved = CardStore.save(card, label: ChekiumCardCheck.cleanLabel(text(label), last4: card.last4)) else {
                return number.say("The card could not be saved. A passcode must be set on this phone.")
            }
            finish(saved)
        } catch let invalid as ChekiumCardCheck.Invalid {
            let at = invalid.field == "expiry" ? expiry : invalid.field == "cvc" ? cvc : invalid.field == "name" ? name : number
            at.say(invalid.message)
            at.input.becomeFirstResponder()
        } catch {
            number.say("The card could not be saved on this phone.")
        }
    }

    private func finish(_ saved: CardStore.Meta?) {
        number.input.text = ""
        cvc.input.text = ""
        view.endEditing(true)
        let answer = done
        done = nil
        dismiss(animated: true) { answer?(saved) }
    }

    /// The sheet was pulled down: the same as Cancel.
    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) {
        let answer = done
        done = nil
        answer?(nil)
    }
}
