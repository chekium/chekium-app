import Foundation

// Runs what the app's card form does to typed text on a computer, for
// mobile/test/cardform.test.mjs: the same ChekiumCardCheck the iOS app uses.
// Every answer starts with "=" so that an empty one is still a line.
let args = CommandLine.arguments
switch args[1] {
case "groups":
    print("=" + ChekiumCardCheck.groups(args[2]))
case "expiry":
    print("=" + ChekiumCardCheck.expiryText(args[2], deleting: false))
case "type":
    // Keys one by one, as the form sees them; "<" is backspace.
    var text = ""
    for key in args[2] {
        let deleting = key == "<"
        if deleting { text = String(text.dropLast()) } else { text.append(key) }
        text = ChekiumCardCheck.expiryText(text, deleting: deleting)
    }
    print("=" + text)
case "check":
    do {
        let card = try ChekiumCardCheck.check(number: args[2], expiry: args[3], cvc: args[4], name: args[5], nowYear: 2026, nowMonth: 12)
        print("=ok \(card.month) \(card.year) \(card.last4)")
    } catch let invalid as ChekiumCardCheck.Invalid {
        print("=" + invalid.field)
    } catch {
        print("=?")
    }
default:
    fatalError(args[1])
}
