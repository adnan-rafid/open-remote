import CryptoKit
import Foundation
import Network
import Security

/// Android TV and Google TV through Google's own remote protocol (version 2). The TV shows a code
/// once; nothing has to be switched on in developer options.
final class AndroidTvWire: Wire, @unchecked Sendable {
    private static let short = 3, startLong = 1, endLong = 2
    private static let features = 1 | 2 | 4 | 32 | 64 | 512   // ping, key, typing, power, volume, app links

    private struct State { var link: Link?, muted: Bool?, ime = 0, fieldCount = 0, field = "", active = AndroidTvWire.features }

    private let host: String, port: Int, pairPort: Int, secrets: Secrets
    private let lock = NSLock()
    private var state = State()
    private func with<T>(_ f: (inout State) -> T) -> T { lock.lock(); defer { lock.unlock() }; return f(&state) }

    init(host: String, port: Int, pairPort: Int, secrets: Secrets) {
        self.host = host
        self.port = port
        self.pairPort = pairPort
        self.secrets = secrets
    }

    // ---- pairing

    func pair(_ ask: @escaping Ask) async throws {
        let l = Link(host: host, port: pairPort, tls: CertCheck(pinned: nil), identity: try PhoneKey.identity())
        try await l.connect(timeout: 8)
        defer { l.close() }
        let enc = Proto.msg((1, 3), (2, 6))   // hexadecimal, 6 characters
        try await Self.step(l, 10, Proto.msg((1, "atvremote"), (2, "Open Remote")), 11)
        try await Self.step(l, 20, Proto.msg((1, enc), (3, 1)), 20)
        try await Self.step(l, 30, Proto.msg((1, enc), (2, 1)), 31)
        guard let code = await ask("Type the 6-character code shown on the TV") else { throw WireError.needsPairing("Pairing was cancelled") }
        guard let c = l.check?.peer, let theirs = SecCertificateCopyKey(c) else { throw WireError.failed("The TV showed no certificate") }
        let secret = try Self.secret(client: PhoneKey.numbers(PhoneKey.key("androidtv")), server: PhoneKey.numbers(theirs),
                                     code: code.trimmingCharacters(in: .whitespacesAndNewlines))
        try await Self.step(l, 40, Proto.msg((1, secret)), 41)
        secrets["paired"] = "yes"
    }

    private static func step(_ l: Link, _ field: Int, _ body: Data, _ answer: Int) async throws {
        try await l.send(Proto.framed(Proto.msg((1, 2), (2, 200), (field, body))))
        let m = try await Proto.read(l, timeout: 10)
        guard m.num(2, 200) == 200, m.has(answer) else { throw WireError.needsPairing("The TV refused pairing. Try again.") }
    }

    static func secret(client: (n: Data, e: Data), server: (n: Data, e: Data), code: String) throws -> Data {
        guard code.count == 6, let c = Int(code, radix: 16), c >= 0 else {
            throw WireError.needsPairing("The code has 6 characters, 0-9 and A-F")
        }
        let d = Data(SHA256.hash(data: client.n + client.e + server.n + server.e + Data([UInt8(c >> 8 & 255), UInt8(c & 255)])))
        guard Int(d[0]) == c >> 16 else { throw WireError.needsPairing("That code is not right. Check it on the TV and try again.") }
        return d
    }

    // ---- session

    func open() async throws {
        close()
        guard secrets["paired"] != nil else { throw WireError.needsPairing("This TV is not paired yet") }
        let l = Link(host: host, port: port, tls: CertCheck(pinned: nil), identity: try PhoneKey.identity())
        do { try await l.connect(timeout: 8) } catch {
            // Only a refusal means "pair again"; a TV that is starting up just hangs up.
            if Self.refused(error) { throw WireError.needsPairing("The TV forgot this phone. Pair again.") }
            throw error
        }
        with { $0 = State(link: l) }
        let ready = Once<Void>()
        Task.detached { [weak self] in
            do {
                while let self { if try await self.handle(Proto.read(l, timeout: 20), l) { ready.finish(.success(())) } }   // the TV pings every few seconds
            } catch {
                l.close()
                ready.finish(.failure(error))
            }
        }
        Task.detached {
            await pause(ms: 8000)
            ready.finish(.failure(WireError.timedOut))
        }
        do { try await ready.value() } catch WireError.timedOut {
            close()
            throw WireError.timedOut
        } catch {   // it took the connection, then hung up on this phone
            close()
            throw WireError.needsPairing("The TV did not accept this phone. Pair again.")
        }
    }

    /// TLS alerts that the other side sent (errSSLPeerUnexpectedMsg and the ones after it).
    private static func refused(_ e: Error) -> Bool {
        if case .tls(let s)? = e as? NWError { return (-9849 ... -9820).contains(s) }
        return false
    }

    /// True when the TV says the session is ready.
    private func handle(_ m: Proto, _ l: Link) async throws -> Bool {
        if m.has(1) {
            let theirs = try m.sub(1).num(1, Self.features)
            let on = with { s -> Int in s.active = Self.features & theirs; return s.active }
            let me = Proto.msg((3, 1), (4, "1"), (5, "atvremote"), (6, "1.0.0"))
            try await l.send(Proto.framed(Proto.msg((1, Proto.msg((1, on), (2, me))))))
        } else if m.has(2) {
            try await l.send(Proto.framed(Proto.msg((2, Proto.msg((1, with { $0.active }))))))
        } else if m.has(8) {
            try await l.send(Proto.framed(Proto.msg((9, Proto.msg((1, try m.sub(8).num(1)))))))
        } else if m.has(40) {
            return true
        } else if m.has(50) {
            let v = try m.sub(50).num(8) != 0
            with { $0.muted = v }
        } else if m.has(21) {
            let i = try m.sub(21)
            with { $0.ime = i.num(1); $0.fieldCount = i.num(2) }
        } else if m.has(22) {
            let t = try m.sub(22).sub(2).str(2)
            with { $0.field = t }
        }
        return false
    }

    private func send(_ m: Data) async throws {
        guard let l = with({ $0.link }), l.isOpen else { throw Link.closed }
        try await l.send(Proto.framed(m))
    }

    var isOpen: Bool { with { $0.link }?.isOpen ?? false }
    func close() { with { s -> Link? in defer { s = State() }; return s.link }?.close() }
    func has(_ key: String) -> Bool { Keys.android[key] != nil }
    func key(_ key: String, holdMs: Int) async throws { try await code(Keys.android[key] ?? 0, holdMs) }

    private func code(_ c: Int, _ holdMs: Int) async throws {
        if holdMs <= 0 { try await send(Proto.msg((10, Proto.msg((1, c), (2, Self.short))))); return }
        try await send(Proto.msg((10, Proto.msg((1, c), (2, Self.startLong)))))
        await pause(ms: holdMs)
        try await send(Proto.msg((10, Proto.msg((1, c), (2, Self.endLong)))))
    }

    var canType: Bool { true }

    /// Sends the whole field: the TV replaces its content with it.
    func type(_ text: String) async throws {
        let s = with { $0 }
        let all = s.field + text, n = all.utf16.count
        try await send(Proto.msg((21, Proto.msg((1, s.ime), (2, s.fieldCount), (3, Proto.msg((1, 1), (2, Proto.msg((1, n), (2, n), (3, all)))))))))
        with { $0.field = all }
    }

    func delete() async throws {
        with { $0.field = String($0.field.dropLast()) }
        try await code(67, 0)
    }

    func enter() async throws {
        try await code(66, 0)
        with { $0.field = "" }
    }

    func muted() async throws -> Bool? { with { $0.muted } }
    var canLaunch: Bool { true }
    /// open: a link, for example https://www.youtube.com
    func launch(_ open: String) async throws { try await send(Proto.msg((90, Proto.msg((1, open))))) }
}
