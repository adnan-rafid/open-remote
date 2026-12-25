import SwiftUI
import UIKit

/// Everything the screens show and send. One job at a time goes to the TV, in order.
@MainActor
final class Remote: ObservableObject {
    enum State { case off, connecting, ready, failed, unpaired }

    @Published private(set) var tvs: [TV] = []
    @Published private(set) var tv: TV?
    @Published private(set) var state = State.off
    @Published private(set) var message = ""
    @Published private(set) var muted = false
    /// Counts presses that went out, so the status dot can pulse.
    @Published private(set) var sent = 0

    private(set) var wire: Wire?
    private var jobs: AsyncStream<() async -> Void>.Continuation?
    private var waiting = 0
    private var move = (x: 0, y: 0, wheel: 0), moveQueued = false
    private var tries: Task<Void, Never>?

    init() {
        tvs = TVStore.all()
        let id = UserDefaults.standard.string(forKey: "device")
        select(tvs.first { $0.id == id } ?? tvs.first)
    }

    // ---- TVs

    func select(_ t: TV?) {
        jobs?.finish()
        tries?.cancel()
        if let old = wire { Task.detached { old.close() } }
        tv = t
        wire = t.map(Wires.make)
        state = .off
        message = ""
        muted = false
        waiting = 0
        move = (0, 0, 0)
        moveQueued = false
        guard let t else { jobs = nil; return }
        UserDefaults.standard.set(t.id, forKey: "device")
        let (stream, c) = AsyncStream.makeStream(of: (() async -> Void).self)
        jobs = c
        Task.detached { for await j in stream { await j() } }
        connect()
    }

    func add(_ t: TV) throws {
        try TVStore.save(t)
        tvs = TVStore.all()
        select(t)
    }

    func remove(_ t: TV) {
        TVStore.remove(t)
        tvs = TVStore.all()
        select(tvs.first)
    }

    /// Tries now, and again every few seconds while the app is on screen and the TV does not answer.
    func connect() {
        tries?.cancel()
        guard wire != nil else { return }
        tries = Task { [weak self] in
            while !Task.isCancelled {
                guard let self, self.state != .unpaired else { return }
                if self.waiting == 0, self.state != .ready { self.run(quiet: true) { _ in } }
                try? await Task.sleep(nanoseconds: 5_000_000_000)
            }
        }
    }

    /// Off screen: let go of the TV, so the battery is spared and other phones can use it.
    func rest() {
        tries?.cancel()
        let w = wire
        jobs?.yield { w?.close() }
        if state != .unpaired { state = .off }
    }

    func paired() { state = .off; connect() }

    // ---- sending

    func can(_ key: String) -> Bool { wire?.has(key) ?? false }

    /// Queues one job. A dead connection is opened again once.
    private func run(quiet: Bool = false, after: (() -> Void)? = nil, _ job: @escaping (Wire) async throws -> Void) {
        guard let w = wire, let jobs else { return }
        waiting += 1
        if state == .off { state = .connecting }
        jobs.yield { [weak self] in
            var problem: Error?
            for attempt in 0...1 {
                do {
                    if !w.isOpen { try await w.open() }
                    try await job(w)
                    problem = nil
                    break
                } catch {
                    problem = error
                    if case WireError.needsPairing = error { break }
                    if w.isOpen || attempt == 1 { break }   // still connected: the TV said no, trying again will not help
                }
            }
            let open = w.isOpen
            await self?.finished(w, open, problem, quiet)
            if let after { await MainActor.run(body: after) }
        }
    }

    private func finished(_ w: Wire, _ open: Bool, _ problem: Error?, _ quiet: Bool) {
        guard w === wire else { return }   // another TV was chosen meanwhile
        waiting = max(0, waiting - 1)
        if let p = problem {
            message = (p as? WireError)?.errorDescription ?? "TV not reachable"
            if case WireError.needsPairing? = p as? WireError { state = .unpaired } else { state = open ? .ready : .failed }
            if !quiet { UINotificationFeedbackGenerator().notificationOccurred(.warning) }
        } else {
            let first = state != .ready
            state = .ready
            message = ""
            if first { askMuted() }
        }
    }

    /// repeating: dropped while the one before is still on its way.
    func press(_ key: String, hold: Int = 0, repeating: Bool = false) {
        if repeating && waiting > 0 { return }
        sent += 1
        run { try await $0.key(key, holdMs: hold) }
        if ["mute", "volume_up", "volume_down"].contains(key), !repeating { askMuted(after: 700) }
    }

    /// Power, long: the TV's own power menu.
    func powerMenu() { press("power", hold: 900) }

    /// Movements that arrive while one is on its way are added up.
    func mouse(_ dx: Int, _ dy: Int, wheel: Int = 0, click: Click = .none) {
        if click != .none {
            sent += 1
            let m = takeMove()
            run { try await $0.mouse(m.x, m.y, wheel: m.wheel, click: .none); try await $0.mouse(0, 0, wheel: 0, click: click) }
            return
        }
        move.x += dx
        move.y += dy
        move.wheel += wheel
        if moveQueued { return }
        moveQueued = true
        run { [weak self] w in
            guard let m = await self?.takeMove() else { return }
            try await w.mouse(m.x, m.y, wheel: m.wheel, click: .none)
        }
    }

    private func takeMove() -> (x: Int, y: Int, wheel: Int) {
        defer { move = (0, 0, 0); moveQueued = false }
        return move
    }

    func type(_ s: String) { run { try await $0.type(s) } }
    func delete() { run { try await $0.delete() } }
    func enter() { run { try await $0.enter() } }
    func launch(_ a: TVApp) { sent += 1; run { try await $0.launch(a.open) } }

    private func askMuted(after ms: Int = 0) {
        Task {
            await pause(ms: ms)
            run(quiet: true) { [weak self] w in
                guard let m = try? await w.muted() else { return }
                await self?.set(muted: m)
            }
        }
    }
    private func set(muted m: Bool) { muted = m }

    func apps() async throws -> [TVApp] {
        let once = Once<[TVApp]>()
        run(after: { once.finish(.failure(WireError.failed(self.message.isEmpty ? "No apps found" : self.message))) }) { w in
            once.finish(.success(try await w.apps()))
        }
        return try await once.value()
    }
}
