import Foundation
import Security

/// Android boxes and TVs with network debugging on: one adb connection with long-lived streams.
/// Raw input events written through `cat` cost one round trip per press; `input keyevent`, used for
/// keys without a scancode, starts a program on the TV each time and takes about a second.
final class AdbWire: Wire {
    private static let cnxn: UInt32 = 0x4e584e43, open_: UInt32 = 0x4e45504f, okay: UInt32 = 0x59414b4f
    private static let wrte: UInt32 = 0x45545257, clse: UInt32 = 0x45534c43, auth: UInt32 = 0x48545541

    private struct Message { let cmd, arg0, arg1: UInt32, data: Data }
    private struct Stream { let local, remote: UInt32 }

    private let host: String, port: Int, keyInput: String?, pointerInput: String?, scancodes: [String: Int]
    private var link: Link?
    private var next: UInt32 = 1
    private var sh: Stream?, keyStream: Stream?, mouseStream: Stream?
    private var wide = false   // 64-bit TV: an input event is 24 bytes, not 16

    init(host: String, wifi: [String: Any]) {
        self.host = host
        port = wifi["port"] as? Int ?? 5555
        keyInput = wifi["key_input"] as? String
        pointerInput = wifi["pointer_input"] as? String
        scancodes = wifi["scancodes"] as? [String: Int] ?? [:]
    }

    // ---- adb messages

    private static func le(_ v: UInt32) -> Data { withUnsafeBytes(of: v.littleEndian) { Data($0) } }

    private func write(_ cmd: UInt32, _ a0: UInt32, _ a1: UInt32, _ d: Data = Data()) async throws {
        guard let l = link else { throw Link.closed }
        let sum = d.reduce(UInt32(0)) { $0 &+ UInt32($1) }
        let head: [UInt32] = [cmd, a0, a1, UInt32(d.count), sum, ~cmd]
        var out = Data()
        for v in head { out.append(Self.le(v)) }
        out.append(d)
        try await l.send(out)
    }

    private func read(timeout: Double) async throws -> Message {
        guard let l = link else { throw Link.closed }
        let h = [UInt8](try await l.read(24, timeout: timeout))
        var w: [UInt32] = []
        for i in stride(from: 0, to: 16, by: 4) {
            let low = UInt32(h[i]) | UInt32(h[i + 1]) << 8
            let high = UInt32(h[i + 2]) | UInt32(h[i + 3]) << 8
            w.append(low | high << 16)
        }
        guard w[3] <= 1 << 20 else { throw WireError.failed("Unexpected data from the TV") }
        return Message(cmd: w[0], arg0: w[1], arg1: w[2], data: try await l.read(Int(w[3]), timeout: timeout))
    }

    private func connect() async throws {
        let l = Link(host: host, port: port)
        try await l.connect(timeout: 3)
        link = l
        try await write(Self.cnxn, 0x01000001, 256 * 1024, Data("host::\0".utf8))
        var signed = false, offered = false
        while true {
            let m: Message
            // Some TVs serve one network client at a time; a second one gets no reply at all.
            do { m = try await read(timeout: offered ? 60 : signed ? 5 : 2) } catch WireError.timedOut {
                throw offered ? WireError.needsPairing("Allow debugging on the TV: tick Always allow, then OK")
                    : WireError.failed("No reply (another phone or computer may be connected to the TV)")
            }
            if m.cmd == Self.cnxn { return }
            guard m.cmd == Self.auth, m.arg0 == 1, !offered else { throw WireError.failed("Unexpected data from the TV") }
            if !signed {
                try await write(Self.auth, 2, 0, AdbKey.sign(m.data))
                signed = true
            } else {   // key not known yet: offer it; the TV asks the person
                try await write(Self.auth, 3, 0, AdbKey.offer())
                offered = true
            }
        }
    }

    /// Waits for the answer to a stream of ours. Output of any stream is confirmed; this one's is collected.
    private func wait(_ local: UInt32, _ out: inout Data, timeout: Double = 5) async throws -> Message {
        while true {
            let m = try await read(timeout: timeout)
            if m.cmd == Self.wrte {
                try await write(Self.okay, m.arg1, m.arg0)
                if m.arg1 == local { out += m.data }
            } else if m.arg1 == local, m.cmd == Self.okay || m.cmd == Self.clse { return m }
        }
    }

    private func start(_ service: String) async throws -> Stream {
        let local = next
        next += 1
        try await write(Self.open_, local, 0, Data((service + "\0").utf8))
        var none = Data()
        let m = try await wait(local, &none)
        guard m.cmd == Self.okay else { throw WireError.failed("The TV refused: \(service)") }
        return Stream(local: local, remote: m.arg0)
    }

    private func send(_ s: Stream, _ d: Data) async throws {
        try await write(Self.wrte, s.local, s.remote, d)
        var none = Data()
        guard try await wait(s.local, &none).cmd == Self.okay else { close(); throw Link.closed }
    }

    private func shell(_ command: String) async throws -> String {
        let s = try await start("exec:" + command)
        var out = Data()
        while try await wait(s.local, &out).cmd != Self.clse {}
        try await write(Self.clse, s.local, s.remote)
        return text(out)
    }

    private func background(_ command: String) async throws {
        guard let s = sh else { throw Link.closed }
        try await send(s, Data((command + " >/dev/null 2>&1 &\n").utf8))
    }

    // ---- session

    func pair(_ ask: @escaping Ask) async throws {
        try await open()
        close()
    }

    func open() async throws {
        close()
        do {
            try await connect()
            var mouse: String?
            if let p = pointerInput { mouse = Self.findMouse(try await shell("cat /proc/bus/input/devices"), p) }
            if keyInput != nil || mouse != nil { wide = try await shell("getprop ro.product.cpu.abi").contains("64") }
            sh = try await start("exec:sh")
            if let k = keyInput { keyStream = try await start("exec:cat > \(k)") }
            if let m = mouse { mouseStream = try await start("exec:cat > \(m)") }
        } catch {
            close()
            throw error
        }
    }

    /// First input node whose name contains `name` and that has relative X and Y.
    static func findMouse(_ devices: String, _ name: String) -> String? {
        for block in devices.components(separatedBy: "\n\n") where block.contains("Name=") {
            let lines = block.split(separator: "\n").map(String.init)
            guard lines.first(where: { $0.hasPrefix("N: ") })?.contains(name) == true,
                  let rel = lines.first(where: { $0.hasPrefix("B: REL=") })?.dropFirst(7).split(separator: " ").last,
                  let bits = UInt64(rel, radix: 16), bits & 3 == 3,
                  let ev = lines.first(where: { $0.hasPrefix("H: Handlers=") })?.dropFirst(12).split(separator: " ")
                    .first(where: { $0.hasPrefix("event") && Int($0.dropFirst(5)) != nil }) else { continue }
            return "/dev/input/\(ev)"
        }
        return nil
    }

    var isOpen: Bool { link?.isOpen ?? false && sh != nil }
    func close() {
        link?.close()
        link = nil
        sh = nil
        keyStream = nil
        mouseStream = nil
    }

    /// type, code, value as Linux input events; the time stays zero, the TV fills it in.
    private func events(_ l: [(Int, Int, Int)]) -> Data {
        var d = Data()
        for (t, c, v) in l {
            d += Data(count: wide ? 16 : 8) + Data([UInt8(t), 0, UInt8(c & 255), UInt8(c >> 8)]) + Self.le(UInt32(bitPattern: Int32(v)))
        }
        return d
    }

    func has(_ key: String) -> Bool { Keys.android[key] != nil }

    func key(_ key: String, holdMs: Int) async throws {
        guard let sc = scancodes[key], let s = keyStream else {
            try await background("input keyevent \(holdMs > 0 ? "--longpress " : "")\(Keys.android[key] ?? 0)")
            return
        }
        if holdMs <= 0 { try await send(s, events([(1, sc, 1), (0, 0, 0), (1, sc, 0), (0, 0, 0)])); return }
        try await send(s, events([(1, sc, 1), (0, 0, 0)]))
        await pause(ms: holdMs)
        try await send(s, events([(1, sc, 0), (0, 0, 0)]))
    }

    var hasPointer: Bool { pointerInput != nil }

    func mouse(_ dx: Int, _ dy: Int, wheel: Int, click: Click) async throws {
        guard let s = mouseStream else { throw WireError.failed("This TV has no mouse input called \(pointerInput ?? "")") }
        var l: [(Int, Int, Int)] = []
        if click == .down || click == .downUp { l += [(1, 0x110, 1), (0, 0, 0)] }
        if dx != 0 { l.append((2, 0, dx)) }
        if dy != 0 { l.append((2, 1, dy)) }
        if wheel != 0 { l.append((2, 8, wheel)) }
        if dx != 0 || dy != 0 || wheel != 0 { l.append((0, 0, 0)) }
        if click == .up || click == .downUp { l += [(1, 0x110, 0), (0, 0, 0)] }
        if click == .left || click == .right {
            let b = click == .right ? 0x111 : 0x110
            l += [(1, b, 1), (0, 0, 0), (1, b, 0), (0, 0, 0)]
        }
        if !l.isEmpty { try await send(s, events(l)) }
    }

    var canType: Bool { true }

    func type(_ text: String) async throws {
        let t = text.replacingOccurrences(of: "%", with: "").replacingOccurrences(of: "\n", with: " ")
            .replacingOccurrences(of: " ", with: "%s").replacingOccurrences(of: "'", with: "'\\''")
        if !t.isEmpty { try await background("input text '\(t)'") }
    }

    func delete() async throws { try await background("input keyevent 67") }
    func enter() async throws { try await background("input keyevent 66") }

    func muted() async throws -> Bool? {
        let o = try await shell("dumpsys audio | grep -A4 'STREAM_MUSIC:' | grep -m1 Muted")
        return o.contains("true") ? true : o.contains("false") ? false : nil
    }

    var canLaunch: Bool { true }

    /// open: package/activity. Checked, because it comes from a TV file and ends up in a shell line.
    func launch(_ open: String) async throws {
        guard open.range(of: "^[A-Za-z0-9_.]+/[A-Za-z0-9_.$]+$", options: .regularExpression) != nil else {
            throw WireError.failed("Not an app name: \(open)")
        }
        try await background("am start -n '\(open)'")
    }
}

/// The key a device with network debugging knows this phone by.
enum AdbKey {
    static func sign(_ token: Data) throws -> Data {
        var e: Unmanaged<CFError>?
        guard let s = SecKeyCreateSignature(try PhoneKey.key("adb"), .rsaSignatureDigestPKCS1v15SHA1, token as CFData, &e) as Data? else {
            throw WireError.failed("This phone could not sign: \(e?.takeRetainedValue().localizedDescription ?? "")")
        }
        return s
    }

    static func offer() throws -> Data {
        let k = try PhoneKey.numbers(PhoneKey.key("adb"))
        return Data((mincrypt(n: k.n, e: k.e).base64EncodedString() + " openremote@phone\0").utf8)
    }

    /// Android's own layout of an RSA public key: word count, -1/n mod 2^32, n, 2^4096 mod n, e. Little-endian.
    static func mincrypt(n: Data, e: Data) -> Data {
        let b = [UInt8](n.reversed())
        let w = stride(from: 0, to: b.count, by: 4).map { i in (0..<4).reduce(UInt32(0)) { $0 | UInt32(b[i + $1]) << UInt32($1 * 8) } }
        var inv = w[0]
        for _ in 0..<5 { inv = inv &* (2 &- w[0] &* inv) }

        func minus(_ a: [UInt32]) -> [UInt32] {   // a - n, dropping a final borrow
            var r = a, borrow: UInt64 = 0
            for i in 0..<w.count {
                let d = UInt64(a[i]) &- UInt64(w[i]) &- borrow
                r[i] = UInt32(truncatingIfNeeded: d)
                borrow = d >> 63
            }
            return r
        }
        func small(_ a: [UInt32]) -> Bool {   // a < n
            for i in stride(from: w.count - 1, through: 0, by: -1) where a[i] != w[i] { return a[i] < w[i] }
            return false
        }
        // n has its top bit set, so 2^2048 mod n is 2^2048 - n; doubling it 2048 times gives 2^4096 mod n.
        var r = minus([UInt32](repeating: 0, count: w.count))
        for _ in 0..<(w.count * 32) {
            var carry: UInt32 = 0
            for i in 0..<w.count { let c = r[i] >> 31; r[i] = r[i] << 1 | carry; carry = c }
            if carry == 1 || !small(r) { r = minus(r) }
        }
        let exp = e.reduce(UInt32(0)) { $0 << 8 | UInt32($1) }
        return ([UInt32(w.count), 0 &- inv] + w + r + [exp]).reduce(into: Data()) { d, v in
            withUnsafeBytes(of: v.littleEndian) { d.append(contentsOf: $0) }
        }
    }
}
