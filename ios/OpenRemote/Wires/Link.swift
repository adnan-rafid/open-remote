import CryptoKit
import Foundation
import Network
import Security

/// Time limits run apart from the connections, so that a connection that is stuck cannot hold up its own limit.
private let timer = DispatchQueue(label: "timer")

/// One result, delivered once, from whichever callback comes first.
final class Once<T>: @unchecked Sendable {
    private let lock = NSLock()
    private var result: Result<T, Error>?
    private var waiting: CheckedContinuation<T, Error>?

    func finish(_ r: Result<T, Error>) {
        lock.lock()
        guard result == nil else { lock.unlock(); return }
        result = r
        let w = waiting
        waiting = nil
        lock.unlock()
        w?.resume(with: r)
    }

    func value() async throws -> T {
        try await withCheckedThrowingContinuation { k in
            lock.lock()
            if let r = result { lock.unlock(); k.resume(with: r); return }
            waiting = k
            lock.unlock()
        }
    }
}

/// Which certificate a TV may show. TVs sign their own, so no authority can vouch for them: the first
/// one, seen while pairing, is remembered, and a saved token later goes only to the TV that has it.
final class CertCheck: @unchecked Sendable {
    private(set) var peer: SecCertificate?
    private(set) var mismatch = false
    private let pinned: String?

    /// pinned nil = accept and look at `peer` afterwards
    init(pinned: String?) { self.pinned = pinned }

    static func hash(_ c: SecCertificate) -> String {
        SHA256.hash(data: SecCertificateCopyData(c) as Data).map { String(format: "%02x", $0) }.joined()
    }

    fileprivate func accept(_ c: SecCertificate) -> Bool {
        peer = c
        if let p = pinned, p != Self.hash(c) { mismatch = true; return false }
        return true
    }

    func options(identity: SecIdentity?, queue: DispatchQueue) -> NWProtocolTLS.Options {
        let o = NWProtocolTLS.Options()
        let s = o.securityProtocolOptions
        sec_protocol_options_set_min_tls_protocol_version(s, .TLSv12)
        if let i = identity, let id = sec_identity_create(i) {
            sec_protocol_options_set_local_identity(s, id)
            sec_protocol_options_set_challenge_block(s, { _, done in done(id) }, queue)
        }
        sec_protocol_options_set_verify_block(s, { [self] meta, trust, done in
            // The certificate as it came. Asking the trust object for it makes iOS judge it first, which can take long.
            var first: SecCertificate?
            sec_protocol_metadata_access_peer_certificate_chain(meta) { c in
                if first == nil { first = sec_certificate_copy_ref(c).takeRetainedValue() }
            }
            if first == nil {
                first = (SecTrustCopyCertificateChain(sec_trust_copy_ref(trust).takeRetainedValue()) as? [SecCertificate])?.first
            }
            done(first.map(accept) ?? false)
        }, queue)
        return o
    }
}

/// A TCP or TLS connection that is read in exact pieces.
final class Link: @unchecked Sendable {
    static let closed = WireError.failed("The TV closed the connection")

    private let c: NWConnection
    private let q = DispatchQueue(label: "link")
    private let lock = NSLock()
    private var up = false
    let check: CertCheck?

    init(host: String, port: Int, tls check: CertCheck? = nil, identity: SecIdentity? = nil) {
        self.check = check
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = 5
        let p = NWParameters(tls: check?.options(identity: identity, queue: q), tcp: tcp)
        c = NWConnection(host: NWEndpoint.Host(host), port: NWEndpoint.Port(rawValue: UInt16(clamping: port)) ?? 1, using: p)
    }

    var isOpen: Bool { lock.lock(); defer { lock.unlock() }; return up }
    private func set(_ v: Bool) { lock.lock(); up = v; lock.unlock() }

    func connect(timeout: Double = 4) async throws {
        try await Self.start(c, q, timeout) { [weak self] in self?.set($0) }
    }

    /// Starts any connection and waits until it is ready.
    static func start(_ c: NWConnection, _ q: DispatchQueue, _ timeout: Double, _ state: @escaping (Bool) -> Void) async throws {
        let once = Once<Void>()
        c.stateUpdateHandler = { s in
            switch s {
            case .ready: state(true); once.finish(.success(()))
            case .failed(let e): state(false); once.finish(.failure(e)); c.cancel()
            case .waiting(let e): once.finish(.failure(e)); c.cancel()   // refused or no route: do not keep trying
            case .cancelled: state(false); once.finish(.failure(closed))
            default: break
            }
        }
        c.start(queue: q)
        timer.asyncAfter(deadline: .now() + timeout) { once.finish(.failure(WireError.timedOut)) }
        do { try await once.value() } catch { c.cancel(); throw error }
    }

    func close() { set(false); c.cancel() }

    func send(_ d: Data) async throws {
        try await withCheckedThrowingContinuation { (k: CheckedContinuation<Void, Error>) in
            c.send(content: d, completion: .contentProcessed { e in
                if let e { k.resume(throwing: e) } else { k.resume() }
            })
        }
    }

    /// Exactly n bytes. After a timeout the connection is closed: a late answer must not be taken for the next one.
    func read(_ n: Int, timeout: Double? = nil) async throws -> Data {
        if n == 0 { return Data() }
        let once = Once<Data>()
        c.receive(minimumIncompleteLength: n, maximumLength: n) { d, _, _, e in
            if let d, d.count == n { once.finish(.success(d)) } else { once.finish(.failure(e ?? Self.closed)) }
        }
        if let t = timeout { timer.asyncAfter(deadline: .now() + t) { once.finish(.failure(WireError.timedOut)) } }
        do { return try await once.value() } catch { close(); throw error }
    }
}

/// Text messages over a web socket. Messages are collected as they come, so a wait can time out safely.
final class Ws: @unchecked Sendable {
    private let c: NWConnection
    private let q = DispatchQueue(label: "ws")
    private let lock = NSLock()
    private var up = false, inbox: [String] = [], waiting: Once<String>?
    private let check: CertCheck, secrets: Secrets, tls: Bool

    /// - Parameter pairing: accept the TV's certificate and remember it
    init(_ url: String, _ secrets: Secrets, pairing: Bool) throws {
        guard let u = URL(string: url), let scheme = u.scheme else { throw WireError.failed("Not an address: \(url)") }
        self.secrets = secrets
        tls = scheme == "wss"
        check = CertCheck(pinned: pairing ? nil : secrets["cert"] ?? "")
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let p = NWParameters(tls: tls ? check.options(identity: nil, queue: q) : nil, tcp: tcp)
        let w = NWProtocolWebSocket.Options()
        w.autoReplyPing = true
        w.maximumMessageSize = 4 << 20
        p.defaultProtocolStack.applicationProtocols.insert(w, at: 0)
        c = NWConnection(to: .url(u), using: p)
        self.pairing = pairing
    }
    private let pairing: Bool

    var isOpen: Bool { lock.lock(); defer { lock.unlock() }; return up }

    func connect() async throws {
        do {
            try await Link.start(c, q, 5) { [weak self] in self?.set($0) }
        } catch {
            if check.mismatch {
                throw WireError.needsPairing(secrets["cert"] == nil ? "This TV is not paired yet"
                    : "This is not the TV this phone was paired with. Pair again if you changed or reset the TV.")
            }
            throw error
        }
        if tls, pairing, let p = check.peer { secrets["cert"] = CertCheck.hash(p) }
        listen()
    }

    private func set(_ v: Bool) {
        lock.lock()
        up = v
        let w = v ? nil : waiting
        if !v { waiting = nil }
        lock.unlock()
        w?.finish(.failure(Link.closed))
    }

    private func listen() {
        c.receiveMessage { [weak self] d, ctx, _, e in
            guard let self else { return }
            let m = ctx?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
            if e != nil || m == nil || m?.opcode == .close { self.close(); return }
            if let d, m?.opcode == .text || m?.opcode == .binary { self.put(text(d)) }
            self.listen()
        }
    }

    private func put(_ s: String) {
        lock.lock()
        let w = waiting
        waiting = nil
        if w == nil { inbox.append(s); if inbox.count > 200 { inbox.removeFirst() } }
        lock.unlock()
        w?.finish(.success(s))
    }

    func close() { set(false); c.cancel() }

    /// Forgets messages nobody waited for.
    func clear() { lock.lock(); inbox = []; lock.unlock() }

    func send(_ s: String) async throws {
        let ctx = NWConnection.ContentContext(identifier: "text", metadata: [NWProtocolWebSocket.Metadata(opcode: .text)])
        try await withCheckedThrowingContinuation { (k: CheckedContinuation<Void, Error>) in
            c.send(content: Data(s.utf8), contentContext: ctx, isComplete: true, completion: .contentProcessed { e in
                if let e { k.resume(throwing: e) } else { k.resume() }
            })
        }
    }

    /// The oldest message, or nil: then the next one goes to `once`.
    private func next(or once: Once<String>) throws -> String? {
        lock.lock()
        defer { lock.unlock() }
        if !inbox.isEmpty { return inbox.removeFirst() }
        if !up { throw Link.closed }
        waiting = once
        return nil
    }

    func receive(until end: Date) async throws -> String {
        let once = Once<String>()
        if let s = try next(or: once) { return s }
        timer.asyncAfter(deadline: .now() + max(0, end.timeIntervalSinceNow)) { [weak self] in
            guard let self else { return }
            self.lock.lock()
            if self.waiting === once { self.waiting = nil }
            self.lock.unlock()
            once.finish(.failure(WireError.timedOut))
        }
        return try await once.value()
    }
}
