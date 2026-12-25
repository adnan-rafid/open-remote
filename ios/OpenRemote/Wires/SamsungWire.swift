import Foundation

/// Samsung Tizen TVs, 2016 and later. The TV asks once whether to allow this phone.
final class SamsungWire: Wire {
    private static let keys: [String: String] = {
        var k = ["power": "POWER", "home": "HOME", "back": "RETURN", "menu": "MENU", "settings": "TOOLS", "info": "INFO",
                 "exit": "EXIT", "up": "UP", "down": "DOWN", "left": "LEFT", "right": "RIGHT", "ok": "ENTER",
                 "volume_up": "VOLUP", "volume_down": "VOLDOWN", "mute": "MUTE", "channel_up": "CHUP", "channel_down": "CHDOWN",
                 "input": "SOURCE", "play_pause": "PLAY_BACK", "stop": "STOP", "rewind": "REWIND", "forward": "FF",
                 "captions": "CAPTION", "red": "RED", "green": "GREEN", "yellow": "YELLOW", "blue": "BLUE"]
        for n in 0...9 { k["\(n)"] = "\(n)" }
        return k
    }()

    private let host: String, port: Int, tls: Bool, secrets: Secrets
    private var ws: Ws?
    private var typed = ""   // the TV replaces the whole field with each message

    init(host: String, port: Int, tls: Bool = true, secrets: Secrets) {
        self.host = host
        self.port = port
        self.tls = tls
        self.secrets = secrets
    }

    func pair(_ ask: @escaping Ask) async throws {
        try await connect(wait: 60, pairing: true)
        close()
    }

    func open() async throws { try await connect(wait: 8, pairing: false) }

    private static func query(_ s: String) -> String { s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s }

    private func connect(wait: Double, pairing: Bool) async throws {
        close()
        let name = Data("Open Remote".utf8).base64EncodedString()
        var url = "\(tls ? "wss" : "ws")://\(host):\(port)/api/v2/channels/samsung.remote.control?name=\(Self.query(name))"
        if !pairing, let t = secrets["token"] { url += "&token=\(Self.query(t))" }
        let w = try Ws(url, secrets, pairing: pairing)
        let end = Date(timeIntervalSinceNow: wait)
        do {
            try await w.connect()
            while true {
                let m: [String: Any]
                do { m = try jsonObject(await w.receive(until: end)) } catch WireError.timedOut {
                    throw WireError.needsPairing("Nobody chose Allow on the TV in time")
                }
                switch m["event"] as? String {
                case "ms.channel.connect":
                    let t = (m["data"] as? [String: Any])?["token"]
                    if let t = (t as? String) ?? (t as? NSNumber)?.stringValue, !t.isEmpty { secrets["token"] = t }
                    ws = w
                    typed = ""
                    return
                case "ms.channel.unauthorized":
                    throw WireError.needsPairing("The TV refused this phone. On the TV open Device Connection Manager, Device List, and allow Open Remote.")
                case "ms.channel.timeOut":
                    throw WireError.needsPairing("Nobody chose Allow on the TV in time")
                default: break
                }
            }
        } catch {
            w.close()
            throw error
        }
    }

    var isOpen: Bool { ws?.isOpen ?? false }
    func close() { ws?.close(); ws = nil }

    private func emit(_ method: String, _ params: [String: Any]) async throws {
        guard let w = ws, w.isOpen else { throw Link.closed }
        w.clear()
        try await w.send(jsonText(["method": method, "params": params] as [String: Any]))
    }

    private func control(_ p: [String: Any]) async throws { try await emit("ms.remote.control", p) }

    func has(_ key: String) -> Bool { Self.keys[key] != nil }

    private func send(_ cmd: String, _ key: String) async throws {
        try await control(["Cmd": cmd, "DataOfCmd": "KEY_\(Self.keys[key] ?? "")", "Option": "false", "TypeOfRemote": "SendRemoteKey"])
    }

    func key(_ key: String, holdMs: Int) async throws {
        if holdMs <= 0 { try await send("Click", key); return }
        try await send("Press", key)
        await pause(ms: holdMs)
        try await send("Release", key)
    }

    var hasPointer: Bool { true }

    func mouse(_ dx: Int, _ dy: Int, wheel: Int, click: Click) async throws {
        if dx != 0 || dy != 0 {
            try await control(["Cmd": "Move", "Position": ["x": dx, "y": dy, "Time": "0"] as [String: Any], "TypeOfRemote": "ProcessMouseDevice"])
        }
        // No drag on this TV.
        if click == .left || click == .right {
            try await control(["Cmd": click == .right ? "RightClick" : "LeftClick", "TypeOfRemote": "ProcessMouseDevice"])
        }
    }

    var canType: Bool { true }

    private func field() async throws {
        try await control(["Cmd": Data(typed.utf8).base64EncodedString(), "DataOfCmd": "base64", "TypeOfRemote": "SendInputString"])
    }

    func type(_ text: String) async throws { typed += text; try await field() }

    func delete() async throws {
        if typed.isEmpty { return }
        typed.removeLast()
        try await field()
    }

    func enter() async throws {
        try await control(["TypeOfRemote": "SendInputEnd"])
        typed = ""
    }

    var listsApps: Bool { true }

    func apps() async throws -> [TVApp] {
        try await emit("ms.channel.emit", ["event": "ed.installedApp.get", "to": "host"])
        let end = Date(timeIntervalSinceNow: 6)
        while let w = ws {
            let m: [String: Any]
            do { m = try jsonObject(await w.receive(until: end)) } catch WireError.timedOut { return [] }   // some models never answer
            guard m["event"] as? String == "ed.installedApp.get" else { continue }
            let l = (m["data"] as? [String: Any])?["data"] as? [[String: Any]] ?? []
            return l.compactMap { a in (a["appId"] as? String).map { TVApp(open: $0, name: a["name"] as? String ?? $0) } }
        }
        return []
    }

    var canLaunch: Bool { true }

    func launch(_ open: String) async throws {
        try await emit("ms.channel.emit", ["event": "ed.apps.launch", "to": "host",
                                           "data": ["action_type": "DEEP_LINK", "appId": open, "metaTag": ""]])
    }
}
