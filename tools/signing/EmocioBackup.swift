import Foundation
import Security
import CryptoKit

umask(0o077)
let fm = FileManager.default
#if BACKUP_TEST
let base = URL(fileURLWithPath: ProcessInfo.processInfo.environment["EMOCIO_SYNTHETIC_ROOT"]!)
#else
let base = fm.homeDirectoryForCurrentUser.appendingPathComponent("Library/Application Support/Emocio")
#endif
let vault = base.appendingPathComponent("Signing/v1")
let backups = base.appendingPathComponent("Backups")
let archive = backups.appendingPathComponent("signing-v1.emociobackup")
let header = Data("Emocio/signing-backup/v1\n".utf8)
enum Failure: Error { case permissions, existing, keychain, malformed, proof, usage }
struct BundleV1: Codable, Equatable {
    let android, catalog, androidPass, catalogPass, certificate, spki: Data
    func writeEncryptedFiles(_ dir: URL) throws {
        for (name, data) in [("android.p12", android), ("catalog.pem", catalog),
                             ("certificate.sha256", certificate), ("catalog.spki", spki)] {
            try data.write(to:dir.appendingPathComponent(name), options:.withoutOverwriting)
        }
    }
}

func privatePath(_ url: URL, folder: Bool = false) throws {
    let attrs = try fm.attributesOfItem(atPath:url.path)
    guard attrs[.type] as? FileAttributeType == (folder ? .typeDirectory : .typeRegular),
          attrs[.ownerAccountID] as? UInt32 == getuid(),
          let mode = attrs[.posixPermissions] as? Int, mode & 0o077 == 0 else { throw Failure.permissions }
}
func read(_ url: URL) throws -> Data {
    try privatePath(url)
    let value = try Data(contentsOf:url)
    guard !value.isEmpty, value.count <= 65536 else { throw Failure.malformed }
    return value
}

func item(_ account:String, add:Data? = nil) throws -> Data {
    #if BACKUP_TEST
    let path = base.appendingPathComponent(account)
    if let bytes = add { try bytes.write(to:path,options:.withoutOverwriting) }
    let result = try read(path)
    #else
    var q:[String:Any] = [kSecClass as String:kSecClassGenericPassword,
        kSecAttrAccount as String:account, kSecAttrService as String:"dev.emocio.distribution.v1"]
    if let bytes = add {
        var entry = q
        entry[kSecAttrLabel as String] = "Emocio distribution v1 " + account
        entry[kSecValueData as String] = bytes
        guard SecItemAdd(entry as CFDictionary,nil) == errSecSuccess else { throw Failure.keychain }
    }
    q[kSecReturnData as String] = true
    var raw: CFTypeRef?
    guard SecItemCopyMatching(q as CFDictionary,&raw) == errSecSuccess,
          let result = raw as? Data else { throw Failure.keychain }
    #endif
    guard result.count == 44, Data(base64Encoded:result)?.count == 32 else { throw Failure.malformed }
    return result
}

func exists(_ account:String) throws -> Bool {
    #if BACKUP_TEST
    return fm.fileExists(atPath:base.appendingPathComponent(account).path)
    #else
    let query:[String:Any] = [kSecClass as String:kSecClassGenericPassword,
        kSecAttrAccount as String:account, kSecAttrService as String:"dev.emocio.distribution.v1",
        kSecReturnAttributes as String:true]
    var result: CFTypeRef?
    switch SecItemCopyMatching(query as CFDictionary,&result) {
    case errSecItemNotFound: return false
    case errSecSuccess: return true
    default: throw Failure.keychain
    }
    #endif
}
func recovery() throws -> SymmetricKey {
    guard let bytes = Data(base64Encoded:try item("recovery")) else { throw Failure.malformed }
    return SymmetricKey(data:bytes)
}
func checkpoint(_ name:String) throws {
    #if BACKUP_TEST
    if ProcessInfo.processInfo.environment["EMOCIO_FAIL_AT"] == name { throw Failure.proof }
    #endif
}
func publish(_ src:URL,_ dest:URL) throws {
    guard renamex_np(src.path,dest.path,UInt32(RENAME_EXCL)) == 0 else { throw Failure.existing }
}

// All prompts use pipes. Only public certificate data and signatures may reach stdout of a child.
@discardableResult func run(_ executable:String,_ args:[String],_ password:Data? = nil) throws -> Data {
    let child = Process(), input = Pipe(), output = Pipe()
    child.executableURL = URL(fileURLWithPath:executable)
    child.arguments = args
    child.environment = ["HOME":NSHomeDirectory(),"PATH":"/usr/bin:/bin:/usr/sbin:/sbin","LANG":"en_US.UTF-8"]
    child.standardInput = input
    child.standardOutput = output
    child.standardError = FileHandle.nullDevice
    try child.run()
    if let password = password { input.fileHandleForWriting.write(password + Data([10])) }
    input.fileHandleForWriting.closeFile()
    let bytes = output.fileHandleForReading.readDataToEndOfFile()
    child.waitUntilExit()
    guard child.terminationStatus == 0 else { throw Failure.proof }
    return bytes
}

func verify(_ bundle:BundleV1) throws {
    let temp = backups.appendingPathComponent(UUID().uuidString)
    try fm.createDirectory(at:temp,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
    defer { try? fm.removeItem(at:temp) }
    try bundle.writeEncryptedFiles(temp)
    func path(_ name:String) -> String { temp.appendingPathComponent(name).path }
    let ssl = "/opt/homebrew/opt/openssl@3/bin/openssl"
    let store = ["-alias","emocio","-keystore",path("android.p12"),"-storetype","PKCS12"]
    // A disposable CSR proves possession of the Android private key without signing an APK.
    let cert = try run("/usr/bin/keytool",["-exportcert"] + store,bundle.androidPass)
    let fingerprint = SHA256.hash(data:cert).map { String(format:"%02x",$0) }.joined()
    guard Data(fingerprint.utf8) == bundle.certificate else { throw Failure.proof }
    try cert.write(to:temp.appendingPathComponent("cert.der"))
    try run("/usr/bin/keytool",["-certreq","-file",path("check.csr"),"-dname","CN=Emocio Backup Check"] + store,bundle.androidPass)
    try run(ssl,["req","-in",path("check.csr"),"-verify","-noout"])
    let csrKey = try run(ssl,["req","-in",path("check.csr"),"-pubkey","-noout"])
    let certKey = try run(ssl,["x509","-in",path("cert.der"),"-inform","DER","-pubkey","-noout"])
    guard !csrKey.isEmpty, csrKey == certKey else { throw Failure.proof }
    let message = header + Data(UUID().uuidString.utf8)
    try message.write(to:temp.appendingPathComponent("check"))
    let sig = try run(ssl,["dgst","-sha256","-sign",path("catalog.pem"),"-passin","stdin",path("check")],bundle.catalogPass)
    guard let der = Data(base64Encoded:bundle.spki) else { throw Failure.malformed }
    let publicKey = try P256.Signing.PublicKey(derRepresentation:der)
    guard publicKey.isValidSignature(try P256.Signing.ECDSASignature(derRepresentation:sig),for:message) else { throw Failure.proof }
}

func unpack(_ url:URL = archive) throws -> BundleV1 {
    let bytes = try read(url)
    guard bytes.starts(with:header) else { throw Failure.malformed }
    let box = try AES.GCM.SealedBox(combined:bytes.dropFirst(header.count))
    let data = try AES.GCM.open(box,using:recovery(),authenticating:header)
    let bundle = try JSONDecoder().decode(BundleV1.self,from:data)
    try verify(bundle)
    return bundle
}
func matchesPins(_ bundle:BundleV1) throws {
    guard try read(vault.appendingPathComponent("certificate.sha256")) == bundle.certificate,
          try read(vault.appendingPathComponent("catalog.spki")) == bundle.spki else { throw Failure.proof }
}
func main() throws {
    guard CommandLine.arguments.count == 2 else { throw Failure.usage }
    let action = CommandLine.arguments[1]
    try privatePath(base,folder:true)
    if action == "backup" && !fm.fileExists(atPath:backups.path) {
        try fm.createDirectory(at:backups,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
    }
    try privatePath(backups,folder:true)
    switch action {
    case "backup":
        guard !fm.fileExists(atPath:archive.path) else { throw Failure.existing }
        try privatePath(vault,folder:true)
        func source(_ name:String) throws -> Data { try read(vault.appendingPathComponent(name)) }
        let bundle = try BundleV1(android:source("android.p12"),catalog:source("catalog.pem"),
            androidPass:item("android"),catalogPass:item("catalog"),certificate:source("certificate.sha256"),spki:source("catalog.spki"))
        try verify(bundle)
        // Persist ciphertext before adding the item. Its filename lets a retry find
        // exactly the pending archive paired with this recovery key.
        let resume = try exists("recovery")
        let key = try resume ? recovery() : SymmetricKey(size:.bits256)
        let encoded = key.withUnsafeBytes { Data($0).base64EncodedData() }
        let tag = SHA256.hash(data:encoded).map { String(format:"%02x",$0) }.joined()
        let pending = backups.appendingPathComponent(".pending-" + tag)
        if !resume {
            let sealed = try AES.GCM.seal(JSONEncoder().encode(bundle),using:key,authenticating:header)
            guard let bytes = sealed.combined else { throw Failure.malformed }
            try (header + bytes).write(to:pending,options:.withoutOverwriting)
            _ = try item("recovery",add:encoded)
        }
        guard try unpack(pending) == bundle else { throw Failure.proof }
        try checkpoint("beforePublish")
        try publish(pending,archive)
        try matchesPins(unpack())
    case "verify":
        try matchesPins(unpack())
    case "restore":
        // Recovery only on a fresh machine with its recovery item already imported.
        guard !fm.fileExists(atPath:vault.path) else { throw Failure.existing }
        let bundle = try unpack()
        let parent = vault.deletingLastPathComponent()
        if !fm.fileExists(atPath:parent.path) {
            try fm.createDirectory(at:parent,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
        }
        try privatePath(parent,folder:true)
        let pending = parent.appendingPathComponent(".restoring-v1")
        if !fm.fileExists(atPath:pending.path) {
            guard try !exists("android"), try !exists("catalog") else { throw Failure.existing }
            let stage = parent.appendingPathComponent(UUID().uuidString)
            try fm.createDirectory(at:stage,withIntermediateDirectories:false,attributes:[.posixPermissions:0o700])
            defer { try? fm.removeItem(at:stage) }
            try bundle.writeEncryptedFiles(stage)
            try Data("v1".utf8).write(to:stage.appendingPathComponent("initialized"),options:.withoutOverwriting)
            try publish(stage,pending)
        }
        try privatePath(pending,folder:true)
        let files = ["android.p12":bundle.android,"catalog.pem":bundle.catalog,
                     "certificate.sha256":bundle.certificate,"catalog.spki":bundle.spki,"initialized":Data("v1".utf8)]
        guard Set(try fm.contentsOfDirectory(atPath:pending.path)) == Set(files.keys) else { throw Failure.existing }
        for (name,value) in files {
            guard try read(pending.appendingPathComponent(name)) == value else { throw Failure.existing }
        }
        for (name,value) in [("android",bundle.androidPass),("catalog",bundle.catalogPass)] {
            let present = try exists(name)
            guard try item(name,add:present ? nil : value) == value else { throw Failure.existing }
            if name == "android" { try checkpoint("afterAndroid") }
        }
        try publish(pending,vault)
    default: throw Failure.usage
    }
    print("PASS \(action) Android CSR and catalog signature verified")
}
do { try main() }
catch { print("Refused: \((error as? Failure).map { String(describing:$0) } ?? "archive, file or authentication failure")"); exit(1) }
