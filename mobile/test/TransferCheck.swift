import CryptoKit
import Foundation

// Runs the phone's side of a key transfer on a Mac, for mobile/test/transfer.test.mjs: the
// same ChekiumCrypto the iOS app uses. Only throwaway keys pass through here.

func b64(_ value: String) -> Data { Data(base64Encoded: value)! }

let args = CommandLine.arguments
switch args[1] {
case "vector":
    print(ChekiumCrypto.transferCommitment(publicKey: b64(args[2]), nonce: b64(args[3])).base64EncodedString())
    print(ChekiumCrypto.transferCode(publicKey: b64(args[2]), nonce: b64(args[3]), computerNonce: b64(args[4])))
case "begin":
    let oneTime = Curve25519.KeyAgreement.PrivateKey()
    let nonce = ChekiumCrypto.random32()
    let pub = oneTime.publicKey.rawRepresentation
    print(oneTime.rawRepresentation.base64EncodedString())
    print(pub.base64EncodedString())
    print(nonce.base64EncodedString())
    print(ChekiumCrypto.transferCommitment(publicKey: pub, nonce: nonce).base64EncodedString())
case "finish":
    if let oneTime = try? Curve25519.KeyAgreement.PrivateKey(rawRepresentation: b64(args[2])),
       let key = try? ChekiumCrypto.openTransfer(oneTime: oneTime, id: args[3], accountFingerprint: args[4], sealed: args[5]) {
        print("ok \(ChekiumCrypto.fingerprint(key.publicKey.rawRepresentation))")
    } else {
        print("refused")
    }
default:
    exit(2)
}
