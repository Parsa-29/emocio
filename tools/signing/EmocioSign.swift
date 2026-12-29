import Foundation
import Security
import CryptoKit

// Local operator tool. Keep this binary alongside the encrypted keys, outside Git.
umask(0o077)
let root = FileManager.default.homeDirectoryForCurrentUser
    .appendingPathComponent("Library/Application Support/Emocio/Signing/v1")
let store = root.appendingPathComponent("android.p12").path
let catalog = root.appendingPathComponent("catalog.pem").path
let openssl = "/opt/homebrew/opt/openssl@3/bin/openssl"
let tool = "/usr/bin/keytool"
let apkTool = NSHomeDirectory() + "/Library/Android/sdk/build-tools/36.0.0/apksigner"
func refuse(_ reason: String) -> Never {
    FileHandle.standardError.write(Data(("Refused " + reason + "\n").utf8))
    exit(2)
}

func password(_ account: String, create: Bool = false) -> Data {
    var q: [String:Any] = [kSecClass as String:kSecClassGenericPassword,
        kSecAttrAccount as String:account, kSecAttrService as String:"dev.emocio.distribution.v1"]
    if create {
        var bytes = [UInt8](repeating:0,count:32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { refuse("randomness") }
        var add = q
        add[kSecValueData as String] = Data(bytes).base64EncodedData()
        add[kSecAttrLabel as String] = "Emocio distribution v1 " + account
        let result = SecItemAdd(add as CFDictionary, nil)
        guard result == errSecSuccess else { refuse("Keychain creation \(result)") }
    }
    q[kSecReturnData as String] = true
    var out: CFTypeRef?
    let status = SecItemCopyMatching(q as CFDictionary, &out)
    guard status == errSecSuccess, let secret = out as? Data, secret.count == 44 else {
        refuse("Keychain access \(status)")
    }
    return secret
}

@discardableResult func run(_ exe: String, _ args: [String], _ input:Data) throws -> Data {
    let p = Process(), source = Pipe(), sink = Pipe()
    p.executableURL = URL(fileURLWithPath:exe)
    p.arguments = args
    p.environment = ["HOME":NSHomeDirectory(),"PATH":"/usr/bin:/bin:/usr/sbin:/sbin","LANG":"en_US.UTF-8"]
    p.standardInput = source
    p.standardOutput = sink
    try p.run()
    source.fileHandleForWriting.write(input + Data([10]))
    source.fileHandleForWriting.closeFile()
    let result = sink.fileHandleForReading.readDataToEndOfFile()
    p.waitUntilExit()
    guard p.terminationStatus == 0 else { refuse("child process " + exe) }
    return result
}
func digest(_ bytes:Data) -> String {
    SHA256.hash(data:bytes).map { String(format:"%02x",$0) }.joined()
}
let a = CommandLine.arguments
guard a.count >= 2 else { refuse("operation") }
if a[1] == "initialize", a.count == 2 {
    let lock = root.appendingPathComponent("initialized")
    guard !FileManager.default.fileExists(atPath:store), !FileManager.default.fileExists(atPath:catalog),
          !FileManager.default.fileExists(atPath:lock.path) else { refuse("existing identity") }
    try Data("v1".utf8).write(to:lock,options:.withoutOverwriting)
    let android = password("android",create:true)
    let runtime = password("catalog",create:true)
    try run(tool,["-genkeypair","-alias","emocio","-keyalg","RSA","-keysize","4096",
        "-validity","12000","-storetype","PKCS12","-keystore",store,"-dname","CN=Emocio Android Release, O=Emocio"],
        android + Data([10]) + android + Data([10]))
    try run(openssl,["genpkey","-algorithm","EC","-pkeyopt","ec_paramgen_curve:P-256",
        "-aes-256-cbc","-pass","stdin","-out",catalog],runtime)
    let cert = try run(tool,["-exportcert","-alias","emocio","-keystore",store],android)
    let key = try run(openssl,["pkey","-in",catalog,"-passin","stdin","-pubout","-outform","DER"],runtime)
    guard cert.count > 512, key.count == 91 else { refuse("public metadata") }
    try key.base64EncodedData().write(to:root.appendingPathComponent("catalog.spki"),options:.withoutOverwriting)
    try Data(digest(cert).utf8).write(to:root.appendingPathComponent("certificate.sha256"),options:.withoutOverwriting)
    print("Initialized two encrypted identities")
} else {
    guard a.count == 5, ["apk","catalog"].contains(a[1]), a[4].count == 64,
          !FileManager.default.fileExists(atPath:a[3]) else { refuse("arguments or existing output") }
    let bytes = try Data(contentsOf:URL(fileURLWithPath:a[2]))
    guard digest(bytes) == a[4] else { refuse("unreviewed bytes") }
    let dir = root.appendingPathComponent(UUID().uuidString)
    try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:false)
    defer { try? FileManager.default.removeItem(at:dir) }
    let input = dir.appendingPathComponent("input")
    try bytes.write(to:input,options:.withoutOverwriting)
    let output = URL(fileURLWithPath:a[3])
    if a[1] == "catalog" {
        guard bytes.starts(with:Data("emocio-1 ".utf8)),bytes.last == 10,bytes.count < 3900,
              bytes.filter({$0==10}).count == 6 else { refuse("catalog format") }
        let signature = try run(openssl,["dgst","-sha256","-sign",catalog,"-passin","stdin",input.path],password("catalog"))
        try (signature.base64EncodedData()+Data([10])).write(to:output,options:.withoutOverwriting)
    } else {
        guard bytes.starts(with:[80,75,3,4]) else { refuse("APK format") }
        let result = dir.appendingPathComponent("release.apk")
        try run(apkTool,["sign","--ks",store,"--ks-key-alias","emocio","--ks-pass","stdin",
            "--v1-signing-enabled","false","--v2-signing-enabled","true","--v3-signing-enabled","true",
            "--v4-signing-enabled","false","--out",result.path,input.path],password("android"))
        try Data(contentsOf:result).write(to:output,options:.withoutOverwriting)
    }
    print("Signed " + a[1])
}
