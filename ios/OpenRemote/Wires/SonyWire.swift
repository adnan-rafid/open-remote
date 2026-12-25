import Foundation

/// Sony Bravia TVs that have IP control. The person chooses a key (PSK) in the TV's menu.
final class SonyWire: NSObject, Wire, URLSessionTaskDelegate {
    /// category, device, command: the same numbers as Sony's infrared remote
    private static let keys: [String: [UInt32]] = {
        var k: [String: [UInt32]] = [
            "power": [1, 1, 21], "home": [1, 1, 96], "back": [2, 151, 35], "menu": [2, 151, 54], "info": [1, 1, 58],
            "exit": [1, 1, 99], "up": [1, 1, 116], "down": [1, 1, 117], "left": [1, 1, 52], "right": [1, 1, 51],
            "ok": [1, 1, 101], "volume_up": [1, 1, 18], "volume_down": [1, 1, 19], "mute": [1, 1, 20],
            "channel_up": [1, 1, 16], "channel_down": [1, 1, 17], "input": [1, 1, 37], "stop": [2, 151, 24],
            "rewind": [2, 151, 27], "forward": [2, 151, 28], "previous": [2, 151, 60], "next": [2, 151, 61],
            "play": [2, 151, 26], "pause": [2, 151, 25], "red": [2, 151, 37], "green": [2, 151, 38],
            "yellow": [2, 151, 39], "blue": [2, 151, 36], "settings": [2, 196, 75], "0": [1, 1, 9]]
        for n in 1...9 { k["\(n)"] = [1, 1, UInt32(n - 1)] }
        return k
    }()

    private let host: String, port: Int, secrets: Secrets
    private(set) var isOpen = false
    private var playing = true
    private lazy var web = URLSession(configuration: .ephemeral, delegate: self, delegateQueue: nil)

    init(host: String, port: Int, secrets: Secrets) {
        self.host = host
        self.port = port
        self.secrets = secrets
    }

    deinit { if isOpen { web.finishTasksAndInvalidate() } }

    static func ircc(_ c: [UInt32]) -> String {
        var d = Data()
        for v in c { withUnsafeBytes(of: v.bigEndian) { d.append(contentsOf: $0) } }
        return (d + Data([3])).base64EncodedString()
    }

    /// The key only goes to this TV, so redirects are not followed.
    func urlSession(_ s: URLSession, task: URLSessionTask, willPerformHTTPRedirection r: HTTPURLResponse, newRequest: URLRequest,
                    completionHandler: @escaping (URLRequest?) -> Void) { completionHandler(nil) }

    private func post(_ path: String, _ body: String, _ type: String, action: String? = nil) async throws -> Data {
        guard let psk = secrets["psk"] else { throw WireError.needsPairing("The Sony key is not set yet") }
        guard let u = URL(string: "http://\(host):\(port)/sony/\(path)") else { throw WireError.failed("Not an address: \(host)") }
        var r = URLRequest(url: u, timeoutInterval: 5)
        r.httpMethod = "POST"
        r.httpBody = Data(body.utf8)
        r.setValue(psk, forHTTPHeaderField: "X-Auth-PSK")
        r.setValue(type, forHTTPHeaderField: "Content-Type")
        if let a = action { r.setValue(a, forHTTPHeaderField: "SOAPACTION") }
        do {
            let (d, res) = try await web.data(for: r)
            switch (res as? HTTPURLResponse)?.statusCode ?? 0 {
            case 200: return d
            case 401, 403: throw WireError.needsPairing("The TV did not accept the key. Compare it with IP control in the TV's menu.")
            case 404: throw WireError.failed("This Sony has no IP control.")
            case let c: throw WireError.failed("The TV answered with error \(c)")
            }
        } catch {
            isOpen = false
            throw error
        }
    }

    @discardableResult
    private func call(_ service: String, _ method: String, _ params: [Any] = []) async throws -> [Any] {
        let body = try jsonText(["method": method, "id": 1, "params": params, "version": "1.0"] as [String: Any])
        let a = try jsonObject(text(await post(service, body, "application/json")))
        if let e = a["error"] { throw WireError.failed("The TV said no: \(e)") }
        return a["result"] as? [Any] ?? []
    }

    func pair(_ ask: @escaping Ask) async throws {
        let k = await ask("On the TV open Settings, Network, Home network, IP control. Set Authentication to Normal and "
            + "Pre-Shared Key, and choose a key. Type the same key here.")?.trimmingCharacters(in: .whitespaces)
        guard let k, !k.isEmpty else { throw WireError.needsPairing("No key given") }
        secrets["psk"] = k
        try await open()
    }

    func open() async throws {
        try await call("appControl", "getApplicationList")   // needs the key, so a wrong key shows now
        isOpen = true
    }

    func close() { isOpen = false }
    func has(_ key: String) -> Bool { Self.keys[key] != nil || key == "play_pause" }

    func key(_ name: String, holdMs: Int) async throws {
        var k = name
        if k == "play_pause" {
            playing.toggle()
            k = playing ? "play" : "pause"
        }
        let body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
            + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:X_SendIRCC "
            + "xmlns:u=\"urn:schemas-sony-com:service:IRCC:1\"><IRCCCode>\(Self.ircc(Self.keys[k] ?? []))"
            + "</IRCCCode></u:X_SendIRCC></s:Body></s:Envelope>"
        let end = Date(timeIntervalSinceNow: Double(holdMs) / 1000)
        repeat {
            _ = try await post("ircc", body, "text/xml; charset=UTF-8", action: "\"urn:schemas-sony-com:service:IRCC:1#X_SendIRCC\"")
        } while Date() < end
    }

    func muted() async throws -> Bool? {
        let l = try await call("audio", "getVolumeInformation").first as? [[String: Any]] ?? []
        return l.first { $0["target"] as? String == "speaker" }?["mute"] as? Bool
    }

    var listsApps: Bool { true }
    func apps() async throws -> [TVApp] {
        let l = try await call("appControl", "getApplicationList").first as? [[String: Any]] ?? []
        return l.compactMap { a in (a["uri"] as? String).map { TVApp(open: $0, name: a["title"] as? String ?? $0) } }
    }

    var canLaunch: Bool { true }
    func launch(_ open: String) async throws { try await call("appControl", "setActiveApp", [["uri": open]]) }
}
