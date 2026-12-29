import Foundation
import Security
import CryptoKit
import AppKit
import Darwin

umask(0o077)
func fail(_ reason: String) -> Never {
    FileHandle.standardError.write(Data(("Emocio Admin: " + reason + "\n").utf8))
    exit(1)
}
func urlSafe(_ bytes:Data) -> String {
    bytes.base64EncodedString().replacingOccurrences(of:"+",with:"-")
        .replacingOccurrences(of:"/",with:"_").replacingOccurrences(of:"=",with:"")
}
func key(_ create:Bool) -> P256.Signing.PrivateKey {
    var q:[String:Any] = [
        kSecClass as String:kSecClassGenericPassword,
        kSecAttrAccount as String:"operator",
        kSecAttrService as String:"dev.emocio.admin.v1"
    ]
    if create {
        var entry=q
        entry[kSecAttrLabel as String]="Emocio Admin operator"
        entry[kSecAttrSynchronizable as String]=false
        entry[kSecValueData as String]=P256.Signing.PrivateKey().rawRepresentation
        guard SecItemAdd(entry as CFDictionary,nil)==errSecSuccess else {fail("cannot add key or key already exists")}
    }
    q[kSecReturnData as String]=true
    var value:CFTypeRef?
    guard SecItemCopyMatching(q as CFDictionary,&value)==errSecSuccess,
          let raw=value as? Data, let secret=try? P256.Signing.PrivateKey(rawRepresentation:raw)
          else {fail("unlock the operator Keychain")}
    return secret
}
let action=CommandLine.arguments.dropFirst().first ?? "open"
guard ["create","public","open","ticket","self-test"].contains(action) else {fail("unknown action")}
let identity=action=="self-test" ? P256.Signing.PrivateKey() : key(action=="create")
if action=="create" || action=="public" {
    print(identity.publicKey.derRepresentation.base64EncodedString())
    exit(0)
}
var nonce=[UInt8](repeating:0,count:24)
guard SecRandomCopyBytes(kSecRandomDefault,nonce.count,&nonce)==errSecSuccess else {fail("random source")}
let claims=String(Int64(Date().timeIntervalSince1970*1000))+"."+urlSafe(Data(nonce))
let message=Data(("Emocio/admin/v1\nhttps://relay.emocio.dev\n"+claims).utf8)
let signature=try identity.signature(for:message)
let ticket=claims+"."+urlSafe(signature.derRepresentation)
if action=="self-test" {
    guard identity.publicKey.isValidSignature(signature,for:message) else {fail("signature")}
    print("Operator self-test passed")
} else if action=="open" {
    guard let url=URL(string:"https://relay.emocio.dev/admin#login="+ticket),
          NSWorkspace.shared.open(url) else {fail("browser unavailable")}
} else {
    var info=stat()
    guard fstat(STDOUT_FILENO,&info)==0 && (info.st_mode & S_IFMT)==S_IFIFO else {fail("ticket requires a private pipe")}
    print(ticket)
}
