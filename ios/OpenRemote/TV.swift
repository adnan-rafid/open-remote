import Foundation

/// One TV or box, read from a TV file (spec/tv-file.md). A bad file is refused with a reason.
/// iPhones have no infrared and may not act as a Bluetooth remote, so only the Wi-Fi part is used here.
struct TV: Identifiable, Equatable {
    enum Power: String { case tap, hold, menu }

    let id: String, name: String, power: Power
    let driver: String, host: String
    let apps: [TVApp]
    let json: [String: Any]

    static func == (a: TV, b: TV) -> Bool { a.id == b.id && a.name == b.name && a.host == b.host && a.driver == b.driver }

    init(_ data: Data) throws {
        guard let o = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { throw Self.bad("it is not JSON") }
        try self.init(o)
    }

    init(_ o: [String: Any]) throws {
        guard o["format"] as? Int == 1 else { throw Self.bad("format must be 1") }
        guard let id = o["id"] as? String, Self.matches(id, "[a-z0-9][a-z0-9-]{0,40}") else {
            throw Self.bad("id must be lower-case letters, digits and dashes")
        }
        guard let name = (o["name"] as? String)?.trimmingCharacters(in: .whitespaces), !name.isEmpty else { throw Self.bad("name is missing") }
        guard let power = Power(rawValue: o["power"] as? String ?? "hold") else { throw Self.bad("power must be tap, hold or menu") }
        guard let w = o["wifi"] as? [String: Any] else {
            throw WireError.failed("The \(name) can only be controlled by infrared or Bluetooth. iPhone apps cannot use those; an Android phone can.")
        }
        guard let d = w["driver"] as? String, Wires.drivers.contains(d) else { throw Self.bad("unknown wifi driver") }
        guard let h = w["host"] as? String, Self.validHost(h) else { throw Self.bad("wifi.host must be an address without a port") }
        if let k = w["key_input"] {
            guard let k = k as? String, Self.matches(k, "/dev/input/event[0-9]+") else { throw Self.bad("key_input must look like /dev/input/event0") }
        }
        for (k, v) in w["scancodes"] as? [String: Any] ?? [:] {
            guard Keys.android[k] != nil, let n = v as? Int, (1..<768).contains(n) else { throw Self.bad("bad scancode for \(k)") }
        }
        apps = try (o["apps"] as? [Any] ?? []).map { a in
            guard let a = a as? [String: Any], let n = a["name"] as? String, let p = a["open"] as? String, !n.isEmpty, !p.isEmpty else {
                throw Self.bad("each app needs name and open")
            }
            return TVApp(open: p, name: n)
        }
        self.id = id
        self.name = name
        self.power = power
        driver = d
        host = h
        json = o
    }

    static func matches(_ s: String, _ pattern: String) -> Bool { s.range(of: "^(\(pattern))$", options: .regularExpression) != nil }
    static func validHost(_ h: String) -> Bool { matches(h, "[A-Za-z0-9.-]+") }
    private static func bad(_ why: String) -> WireError { .failed("This is not a TV file Open Remote can use: \(why)") }

    /// The same TV with some parts changed.
    func with(id: String? = nil, host: String? = nil) throws -> TV {
        var o = json, w = json["wifi"] as? [String: Any] ?? [:]
        if let id { o["id"] = id }
        if let host { w["host"] = host }
        o["wifi"] = w
        return try TV(o)
    }

    static func make(id: String, name: String, driver: String, host: String) throws -> TV {
        try TV(["format": 1, "id": id, "name": name, "wifi": ["driver": driver, "host": host]] as [String: Any])
    }
}

enum Wires {
    static let drivers = ["androidtv", "samsung", "lg", "sony", "adb"]
    static let driverNames = ["Android TV or Google TV", "Samsung", "LG", "Sony with IP control", "Android box with network debugging"]

    static func make(_ tv: TV) -> Wire {
        let w = tv.json["wifi"] as? [String: Any] ?? [:], s = KeychainSecrets(tv: tv.id), port = w["port"] as? Int
        switch tv.driver {
        case "samsung": return SamsungWire(host: tv.host, port: port ?? 8002, secrets: s)
        case "lg": return LgWire(host: tv.host, port: port ?? 3001, secrets: s)
        case "sony": return SonyWire(host: tv.host, port: port ?? 80, secrets: s)
        case "adb": return AdbWire(host: tv.host, wifi: w)
        default: return AndroidTvWire(host: tv.host, port: port ?? 6466, pairPort: w["pair_port"] as? Int ?? 6467, secrets: s)
        }
    }
}

/// The TVs on this phone. Files built into the app (from my-tvs) are copied here on the first start.
enum TVStore {
    private static var folder: URL {
        let f = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("tvs")
        try? FileManager.default.createDirectory(at: f, withIntermediateDirectories: true)
        return f
    }

    private static func json(_ dir: URL) -> [TV] {
        let l = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? []
        return l.filter { $0.pathExtension == "json" }.compactMap { try? TV(Data(contentsOf: $0)) }
    }

    static func all() -> [TV] {
        if !UserDefaults.standard.bool(forKey: "seeded") {
            for t in json(Bundle.main.bundleURL) { try? save(t) }
            UserDefaults.standard.set(true, forKey: "seeded")
        }
        return json(folder).sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
    }

    static func save(_ t: TV) throws {
        try JSONSerialization.data(withJSONObject: t.json, options: [.prettyPrinted, .sortedKeys])
            .write(to: folder.appendingPathComponent("\(t.id).json"), options: .atomic)
    }

    static func remove(_ t: TV) {
        try? FileManager.default.removeItem(at: folder.appendingPathComponent("\(t.id).json"))
        KeychainSecrets(tv: t.id).forget()
    }

    /// An id made from a name that no TV here has.
    static func freeId(_ name: String) -> String {
        let plain = name.lowercased().map { $0.isASCII && ($0.isLetter || $0.isNumber) ? $0 : "-" }
        var base = String(plain).split(separator: "-").joined(separator: "-")
        base = base.isEmpty ? "tv" : String(base.prefix(30))
        if base.hasSuffix("-") { base.removeLast() }
        let used = Set(all().map(\.id))
        return used.contains(base) ? (2...).lazy.map { "\(base)-\($0)" }.first { !used.contains($0) }! : base
    }
}
