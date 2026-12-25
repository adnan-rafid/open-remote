import Foundation

/// LG webOS TVs. Buttons and the pointer use a second socket that the TV hands out.
final class LgWire: Wire {
    private static let permissions = ["LAUNCH", "CONTROL_AUDIO", "CONTROL_POWER", "CONTROL_INPUT_TEXT",
        "CONTROL_MOUSE_AND_KEYBOARD", "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_PLAYBACK", "READ_INSTALLED_APPS",
        "READ_CURRENT_CHANNEL", "READ_RUNNING_APPS", "READ_POWER_STATE"]
    private static let keys: [String: String] = {
        var k = ["home": "HOME", "back": "BACK", "menu": "MENU", "settings": "QMENU", "info": "INFO", "exit": "EXIT",
                 "up": "UP", "down": "DOWN", "left": "LEFT", "right": "RIGHT", "ok": "ENTER", "volume_up": "VOLUMEUP",
                 "volume_down": "VOLUMEDOWN", "mute": "MUTE", "channel_up": "CHANNELUP", "channel_down": "CHANNELDOWN",
                 "stop": "STOP", "rewind": "REWIND", "forward": "FASTFORWARD", "captions": "CC",
                 "red": "RED", "green": "GREEN", "yellow": "YELLOW", "blue": "BLUE"]
        for n in 0...9 { k["\(n)"] = "\(n)" }
        return k
    }()

    private let host: String, port: Int, tls: Bool, secrets: Secrets
    private var ws: Ws?, input: Ws?
    private var id = 0, playing = true

    init(host: String, port: Int, tls: Bool = true, secrets: Secrets) {
        self.host = host
        self.port = port
        self.tls = tls
        self.secrets = secrets
    }

    func pair(_ ask: @escaping Ask) async throws {
        try await connect(wait: 120, pairing: true)
        close()
    }

    func open() async throws { try await connect(wait: 8, pairing: false) }

    private func connect(wait: Double, pairing: Bool) async throws {
        close()
        let w = try Ws("\(tls ? "wss" : "ws")://\(host):\(port)/", secrets, pairing: pairing)
        let end = Date(timeIntervalSinceNow: wait)
        do {
            try await w.connect()
            var p: [String: Any] = ["forcePairing": false, "pairingType": "PROMPT",
                "manifest": ["manifestVersion": 1, "appVersion": "1.0", "permissions": Self.permissions] as [String: Any]]
            if !pairing, let k = secrets["client-key"] { p["client-key"] = k }
            try await w.send(jsonText(["type": "register", "id": "register_0", "payload": p] as [String: Any]))
            waiting: while true {
                let m: [String: Any]
                do { m = try jsonObject(await w.receive(until: end)) } catch WireError.timedOut {
                    throw WireError.needsPairing("Nobody accepted the request on the TV in time")
                }
                switch m["type"] as? String {
                case "registered":
                    if let k = (m["payload"] as? [String: Any])?["client-key"] as? String { secrets["client-key"] = k }
                    break waiting
                case "error": throw WireError.needsPairing("The TV refused this phone: \(m["error"] as? String ?? "")")
                default: break
                }
            }
            ws = w
            guard let path = try await request("com.webos.service.networkinput/getPointerInputSocket")["socketPath"] as? String else {
                throw WireError.failed("Unexpected answer from the TV")
            }
            let i = try Ws(path, secrets, pairing: false)
            try await i.connect()
            input = i
        } catch {
            w.close()
            ws = nil
            throw error
        }
    }

    var isOpen: Bool { ws?.isOpen ?? false && input?.isOpen ?? false }

    func close() {
        input?.close()
        ws?.close()
        ws = nil
        input = nil
    }

    @discardableResult
    private func request(_ uri: String, _ payload: [String: Any] = [:]) async throws -> [String: Any] {
        guard let w = ws, w.isOpen else { throw Link.closed }
        id += 1
        let rid = "r\(id)", end = Date(timeIntervalSinceNow: 6)
        try await w.send(jsonText(["id": rid, "type": "request", "uri": "ssap://\(uri)", "payload": payload] as [String: Any]))
        while true {
            let m = try jsonObject(await w.receive(until: end))
            guard m["id"] as? String == rid else { continue }
            let p = m["payload"] as? [String: Any] ?? [:]
            if m["type"] as? String == "error" || p["returnValue"] as? Bool == false {
                throw WireError.failed("The TV said no: \(m["error"] as? String ?? p["errorText"] as? String ?? "")")
            }
            return p
        }
    }

    private func raw(_ s: String) async throws {
        guard let i = input, i.isOpen else { throw Link.closed }
        try await i.send(s)
    }

    private func button(_ name: String) async throws { try await raw("type:button\nname:\(name)\n\n") }

    func has(_ key: String) -> Bool { Self.keys[key] != nil || key == "power" || key == "play_pause" }

    /// webOS buttons have no down and up, so a hold is one press.
    func key(_ key: String, holdMs: Int) async throws {
        if key == "power" {
            try await request("system/turnOff")
        } else if key == "play_pause" {
            playing.toggle()
            try await button(playing ? "PLAY" : "PAUSE")
        } else {
            try await button(Self.keys[key] ?? "")
        }
    }

    var hasPointer: Bool { true }

    func mouse(_ dx: Int, _ dy: Int, wheel: Int, click: Click) async throws {
        if dx != 0 || dy != 0 { try await raw("type:move\ndx:\(dx)\ndy:\(dy)\ndown:\(click == .down || click == .downUp ? 1 : 0)\n\n") }
        if wheel != 0 { try await raw("type:scroll\ndx:0\ndy:\(wheel * 10)\n\n") }
        if click == .left { try await raw("type:click\n\n") }
        if click == .right { try await button("BACK") }
    }

    var canType: Bool { true }
    func type(_ text: String) async throws { try await request("com.webos.service.ime/insertText", ["text": text, "replace": 0]) }
    func delete() async throws { try await request("com.webos.service.ime/deleteCharacters", ["count": 1]) }
    func enter() async throws { try await request("com.webos.service.ime/sendEnterKey") }
    func muted() async throws -> Bool? { try await request("audio/getStatus")["mute"] as? Bool }

    var listsApps: Bool { true }
    func apps() async throws -> [TVApp] {
        let l = try await request("com.webos.applicationManager/listLaunchPoints")["launchPoints"] as? [[String: Any]] ?? []
        return l.compactMap { a in (a["id"] as? String).map { TVApp(open: $0, name: a["title"] as? String ?? $0) } }
    }

    var canLaunch: Bool { true }
    func launch(_ open: String) async throws { try await request("system.launcher/launch", ["id": open]) }
}
