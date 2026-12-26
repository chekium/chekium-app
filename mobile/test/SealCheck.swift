import CryptoKit
import Foundation

// Runs what leaves the phone on a Mac, for mobile/test/seal.test.mjs: sealing a card to the
// key of one payment, and answering a request for a login's key. The same ChekiumCrypto the
// iOS app uses. Only throwaway keys and made-up values pass through here.

func b64(_ value: String) -> Data { Data(base64Encoded: value) ?? Data() }

let args = CommandLine.arguments
switch args[1] {
case "seal":
    if let sealed = try? ChekiumCrypto.seal(to: b64(args[2]), aad: args[3], plaintext: b64(args[4])) {
        print(sealed)
    } else {
        print("refused")
    }
case "answer":
    if let key = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: b64(args[2])),
       let sealed = try? ChekiumCrypto.answer(privateKey: key, bound: args[3], aad: args[4], wrapped: args[5], serverKey: args[6]) {
        print(sealed)
    } else {
        print("refused")
    }
default:
    exit(2)
}
