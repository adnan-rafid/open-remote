#if DEBUG
import Foundation
import Security

/// Drives one wire from the lines of a test on this Mac (tools/tests/test_ios.py), in the simulator:
/// launch arguments -wire <driver> -tvport <port> -pairport <port> -harness <port>.
/// Answers "ok ...", "pair ..." or "err ...".
enum Harness {
    private final class Kept: Secrets {
        var d: [String: String] = [:]
        subscript(name: String) -> String? { get { d[name] } set { d[name] = newValue } }
    }

    private static func line(_ l: Link) async throws -> String {
        var d = Data()
        while true {
            let b = try await l.read(1)
            if b[0] == 10 { return text(d) }
            d += b
        }
    }

    static func runIfAsked() async {
        let u = UserDefaults.standard
        guard let driver = u.string(forKey: "wire") else { return }
        let port = u.integer(forKey: "tvport"), s = Kept(), host = "127.0.0.1"
        let w: Wire
        switch driver {
        case "samsung", "samsung-tls": w = SamsungWire(host: host, port: port, tls: driver.hasSuffix("tls"), secrets: s)
        case "lg": w = LgWire(host: host, port: port, tls: false, secrets: s)
        case "sony": w = SonyWire(host: host, port: port, secrets: s)
        case "adb": w = AdbWire(host: host, wifi: ["port": port, "key_input": "/dev/input/event0", "pointer_input": "Mouse", "scancodes": ["ok": 28]])
        default: w = AndroidTvWire(host: host, port: port, pairPort: u.integer(forKey: "pairport"), secrets: s)
        }
        let l = Link(host: host, port: u.integer(forKey: "harness"))
        func say(_ t: String) async throws { try await l.send(Data((t + "\n").utf8)) }
        do {
            try await l.connect()
            while true {
                let c = try await line(l).components(separatedBy: " ")
                var r = ""
                do {
                    switch c[0] {
                    case "pair": try await w.pair { _ in
                        do { try await say("ask"); return try await line(l) } catch { return nil }
                    }
                    case "open": try await w.open()
                    case "close": w.close()
                    case "key": try await w.key(c[1], holdMs: Int(c[2])!)
                    case "mouse": try await w.mouse(Int(c[1])!, Int(c[2])!, wheel: 0, click: Click(rawValue: Int(c[3])!)!)
                    case "type": try await w.type(c[1])
                    case "delete": try await w.delete()
                    case "launch": try await w.launch(c[1])
                    case "muted": r = try await w.muted().map { "\($0)" } ?? "null"
                    case "apps": r = try await w.apps().map { "\($0.open)=\($0.name);" }.joined()
                    case "forget": s[c[1]] = nil
                    case "cert":
                        var c: SecCertificate?
                        SecIdentityCopyCertificate(try PhoneKey.identity(), &c)
                        r = c.map { (SecCertificateCopyData($0) as Data).base64EncodedString() } ?? "null"
                    case "secret": r = s[c[1]] ?? "null"
                    default: r = "unknown \(c[0])"
                    }
                    try await say(r.isEmpty ? "ok" : "ok \(r)")
                } catch WireError.needsPairing(let t) {
                    try await say("pair \(t)")
                } catch {
                    try await say("err \(error)".replacingOccurrences(of: "\n", with: " "))
                }
            }
        } catch {}
    }
}
#endif
