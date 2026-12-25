import Foundation
import Network

/// Looks for TVs on the home network. Only looks: sends no key and changes nothing.
/// It asks each address in turn; listening for announcements would need a permission from Apple.
enum Finder {
    struct Found: Identifiable, Hashable {
        let ip: String, driver: String?, name: String, note: String   // driver nil = seen, but no Wi-Fi control
        var id: String { ip + (driver ?? "") }
    }

    private static let ports = [6466, 5555, 8001, 8002, 3000, 3001, 8060, 80]

    /// This phone's home address, or nil when it is not on a home network.
    static func myAddress() -> String? {
        var list: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&list) == 0 else { return nil }
        defer { freeifaddrs(list) }
        for p in sequence(first: list, next: { $0?.pointee.ifa_next }) {
            guard let i = p?.pointee, let a = i.ifa_addr, a.pointee.sa_family == UInt8(AF_INET),
                  String(cString: i.ifa_name).hasPrefix("en"), Int32(i.ifa_flags) & IFF_UP != 0 else { continue }
            var b = [CChar](repeating: 0, count: Int(NI_MAXHOST))
            guard getnameinfo(a, socklen_t(a.pointee.sa_len), &b, socklen_t(b.count), nil, 0, NI_NUMERICHOST) == 0 else { continue }
            let s = String(cString: b)
            if TV.matches(s, "(192\\.168|10\\.[0-9]+|172\\.(1[6-9]|2[0-9]|3[01]))\\.[0-9.]+") { return s }
        }
        return nil
    }

    static func scan(_ me: String) async -> [Found] {
        let net = me.split(separator: ".").dropLast().joined(separator: ".")
        var todo = (1...254).filter { "\(net).\($0)" != me }.flatMap { h in ports.map { (h, $0) } }[...]
        var open: [Int: Set<Int>] = [:]
        await withTaskGroup(of: (Int, Int, Bool).self) { g in
            func more() {
                guard let (h, p) = todo.popFirst() else { return }
                g.addTask { (h, p, await answers("\(net).\(h)", p)) }
            }
            for _ in 0..<200 { more() }
            for await (h, p, ok) in g {
                if ok { open[h, default: []].insert(p) }
                more()
            }
        }
        var out: [Found] = []
        for h in open.keys.sorted() { out += await describe("\(net).\(h)", open[h]!) }
        return out
    }

    private static func answers(_ ip: String, _ port: Int) async -> Bool {
        let l = Link(host: ip, port: port)
        defer { l.close() }
        do { try await l.connect(timeout: 0.8); return true } catch { return false }
    }

    private static func describe(_ ip: String, _ p: Set<Int>) async -> [Found] {
        var out: [Found] = []
        if p.contains(6466) { out.append(Found(ip: ip, driver: "androidtv", name: "Android TV", note: "Pairs with a code shown on the TV")) }
        if p.contains(5555) { out.append(Found(ip: ip, driver: "adb", name: "Android device", note: "Network debugging is on")) }
        if p.contains(8001) || p.contains(8002) {
            let d = await http("http://\(ip):8001/api/v2/")?["device"] as? [String: Any]
            if d != nil || p.contains(8002) {
                out.append(Found(ip: ip, driver: "samsung", name: d?["name"] as? String ?? "Samsung TV", note: "Choose Allow on the TV"))
            }
        }
        if p.contains(3000) || p.contains(3001) { out.append(Found(ip: ip, driver: "lg", name: "LG TV", note: "Accept the request on the TV")) }
        if p.contains(80) {
            let a = await http("http://\(ip)/sony/system", "{\"method\":\"getInterfaceInformation\",\"id\":1,\"params\":[],\"version\":\"1.0\"}")
            if let m = ((a?["result"] as? [Any])?.first as? [String: Any])?["modelName"] as? String, !m.isEmpty {
                out.append(Found(ip: ip, driver: "sony", name: "Sony \(m)", note: "Needs IP control and a key set on the TV"))
            }
        }
        if p.contains(8060) { out.append(Found(ip: ip, driver: nil, name: "Roku", note: "Roku's rules do not allow control from other apps")) }
        return out
    }

    private static func http(_ url: String, _ body: String? = nil) async -> [String: Any]? {
        guard let u = URL(string: url) else { return nil }
        var r = URLRequest(url: u, timeoutInterval: 2)
        if let body {
            r.httpMethod = "POST"
            r.httpBody = Data(body.utf8)
            r.setValue("application/json", forHTTPHeaderField: "Content-Type")
        }
        guard let (d, _) = try? await URLSession.shared.data(for: r) else { return nil }
        return try? jsonObject(text(d))
    }
}
