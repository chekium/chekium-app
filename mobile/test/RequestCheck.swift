import Foundation

// Runs the app's own check of a server request on a Mac, for mobile/test/request.test.mjs.
// The same ChekiumRequest the iOS app uses. The keys that sign here are made by the test
// and thrown away.

let args = CommandLine.arguments
do {
    switch args[1] {
    case "pinned":
        ChekiumRequest.keys.forEach { print($0) }
    case "card":
        let r = try ChekiumRequest.open(args[2], args[3], now: Int64(args[4]) ?? 0, keys: [args[5]])
        guard r.isCard else { throw ChekiumRequest.Refused(message: "not a card") }
        print(try r.cardWords(label: args[6]))
        print(r.cardAad)
        print(try r.text("card"))
    case "key":
        let r = try ChekiumRequest.open(args[2], args[3], now: Int64(args[4]) ?? 0, keys: [args[5]])
        guard r.kind == "key" else { throw ChekiumRequest.Refused(message: "not a key request") }
        print(try r.keyWords(grant: args[6]))
        print(r.answerAad(grant: args[6]))
        print(try r.text("key"))
    case "answered":
        print(ChekiumRequest.answered(args[2]))
        ChekiumRequest.markAnswered(args[2])
        print(ChekiumRequest.answered(args[2]))
    default:
        exit(2)
    }
} catch let refused as ChekiumRequest.Refused {
    print("refused: \(refused.message)")
} catch {
    print("refused: \(error)")
}
