import Foundation
import Security

/// This phone's own RSA keys, kept in the keychain: one identifies it to Android TVs (with a
/// certificate it signs itself), one to devices with network debugging.
enum PhoneKey {
    private static func fail(_ what: String, _ s: OSStatus) -> WireError { .failed("This phone could not \(what) (\(s))") }

    static func key(_ name: String) throws -> SecKey {
        let tag = Data("app.openremote.\(name)".utf8)
        let q: [CFString: Any] = [kSecClass: kSecClassKey, kSecAttrApplicationTag: tag, kSecAttrKeyType: kSecAttrKeyTypeRSA,
                                  kSecAttrKeyClass: kSecAttrKeyClassPrivate, kSecReturnRef: true]
        var r: CFTypeRef?
        let s = SecItemCopyMatching(q as CFDictionary, &r)
        if s == errSecSuccess, let r { return r as! SecKey }
        guard s == errSecItemNotFound else { throw fail("read its key", s) }
        let make: [CFString: Any] = [kSecAttrKeyType: kSecAttrKeyTypeRSA, kSecAttrKeySizeInBits: 2048, kSecPrivateKeyAttrs: [
            kSecAttrIsPermanent: true, kSecAttrApplicationTag: tag,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly] as [CFString: Any]]
        var e: Unmanaged<CFError>?
        guard let k = SecKeyCreateRandomKey(make as CFDictionary, &e) else {
            throw WireError.failed("This phone could not make its key: \(e?.takeRetainedValue().localizedDescription ?? "")")
        }
        return k
    }

    /// Modulus and exponent, big-endian without leading zeros.
    static func numbers(_ key: SecKey) throws -> (n: Data, e: Data) {
        let pub = SecKeyCopyPublicKey(key) ?? key
        guard SecKeyGetBlockSize(pub) >= 128, let d = SecKeyCopyExternalRepresentation(pub, nil) as Data? else {
            throw WireError.failed("Unexpected key")
        }
        // PKCS#1: SEQUENCE { INTEGER n, INTEGER e }
        let b = [UInt8](d)
        var i = 0
        func open(_ tag: UInt8) throws -> Int {
            guard i + 1 < b.count, b[i] == tag else { throw WireError.failed("The TV uses a key this app does not know") }
            var len = Int(b[i + 1])
            i += 2
            if len > 127 {
                let k = len & 127
                guard k <= 4, i + k <= b.count else { throw WireError.failed("Unexpected key") }
                len = b[i..<(i + k)].reduce(0) { $0 << 8 | Int($1) }
                i += k
            }
            guard i + len <= b.count else { throw WireError.failed("Unexpected key") }
            return len
        }
        func integer() throws -> Data {
            let len = try open(2)
            defer { i += len }
            return Data(b[i..<(i + len)].drop { $0 == 0 })
        }
        _ = try open(0x30)
        let n = try integer(), e = try integer()
        return (n, e)
    }

    // ---- the certificate

    private static func der(_ tag: UInt8, _ parts: Data...) -> Data {
        let body = parts.reduce(Data(), +)
        var len = Data()
        if body.count < 128 { len = Data([UInt8(body.count)]) } else {
            var n = body.count
            while n > 0 { len.insert(UInt8(n & 255), at: 0); n >>= 8 }
            len.insert(0x80 | UInt8(len.count), at: 0)
        }
        return Data([tag]) + len + body
    }

    private static func certificate(_ key: SecKey) throws -> SecCertificate {
        guard let pub = SecKeyCopyPublicKey(key), let raw = SecKeyCopyExternalRepresentation(pub, nil) as Data? else {
            throw WireError.failed("Unexpected key")
        }
        let rsa = Data([0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01])
        let null = Data([0x05, 0x00])
        let sha256rsa = der(0x30, rsa + Data([0x0b]), null)
        let name = der(0x30, der(0x31, der(0x30, Data([0x06, 0x03, 0x55, 0x04, 0x03]), der(0x0c, Data("Open Remote".utf8)))))
        var serial = Data((0..<8).map { _ in UInt8.random(in: 0...255) })
        serial[0] = serial[0] & 0x3f | 0x40
        let body = der(0x30, der(0xa0, der(0x02, Data([2]))), der(0x02, serial), sha256rsa, name,
                       der(0x30, der(0x17, Data("200101000000Z".utf8)), der(0x17, Data("491231235959Z".utf8))), name,
                       der(0x30, der(0x30, rsa + Data([0x01]), null), der(0x03, Data([0]) + raw)))
        var e: Unmanaged<CFError>?
        guard let sig = SecKeyCreateSignature(key, .rsaSignatureMessagePKCS1v15SHA256, body as CFData, &e) as Data?,
              let c = SecCertificateCreateWithData(nil, der(0x30, body, sha256rsa, der(0x03, Data([0]) + sig)) as CFData) else {
            throw WireError.failed("This phone could not make its certificate")
        }
        return c
    }

    static func identity() throws -> SecIdentity {
        if let i = try find() { return i }
        let c = try certificate(key("androidtv"))
        let s = SecItemAdd([kSecClass: kSecClassCertificate, kSecValueRef: c, kSecAttrLabel: "Open Remote",
                            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly] as [CFString: Any] as CFDictionary, nil)
        guard s == errSecSuccess || s == errSecDuplicateItem else { throw fail("save its certificate", s) }
        guard let i = try find() else { throw WireError.failed("This phone could not use its certificate") }
        return i
    }

    /// An identity is a certificate whose private key is in the keychain too.
    private static func find() throws -> SecIdentity? {
        let mine = try numbers(key("androidtv")).n
        var r: CFTypeRef?
        let s = SecItemCopyMatching([kSecClass: kSecClassIdentity, kSecReturnRef: true, kSecMatchLimit: kSecMatchLimitAll]
                                    as [CFString: Any] as CFDictionary, &r)
        if s == errSecItemNotFound { return nil }
        guard s == errSecSuccess, let all = r as? [SecIdentity] else { throw fail("read its certificate", s) }
        return all.first { i in
            var k: SecKey?
            return SecIdentityCopyPrivateKey(i, &k) == errSecSuccess && k.flatMap { try? numbers($0).n } == mine
        }
    }
}

/// Tokens and keys of one TV, in the keychain.
final class KeychainSecrets: Secrets {
    private let service: String
    init(tv: String) { service = "app.openremote.tv.\(tv)" }

    private func query(_ name: String?) -> [CFString: Any] {
        var q: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: service]
        if let name { q[kSecAttrAccount] = name }
        return q
    }

    subscript(name: String) -> String? {
        get {
            var q = query(name), r: CFTypeRef?
            q[kSecReturnData] = true
            return SecItemCopyMatching(q as CFDictionary, &r) == errSecSuccess ? (r as? Data).map(text) : nil
        }
        set {
            SecItemDelete(query(name) as CFDictionary)
            guard let v = newValue else { return }
            var q = query(name)
            q[kSecValueData] = Data(v.utf8)
            q[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            SecItemAdd(q as CFDictionary, nil)
        }
    }

    func forget() { SecItemDelete(query(nil) as CFDictionary) }
}
