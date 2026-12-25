import Foundation

/// The few protobuf pieces the Android TV remote protocol needs.
struct Proto {
    enum Value { case num(UInt64), bytes(Data) }

    private var f: [Int: Value] = [:]   // the first value of each field

    static func varint(_ v: UInt64) -> Data {
        var n = v, o = Data()
        while n > 127 { o.append(UInt8(n & 127 | 128)); n >>= 7 }
        o.append(UInt8(n))
        return o
    }

    static func msg(_ fields: (Int, Any)...) -> Data {
        var o = Data()
        for (n, v) in fields {
            if let i = v as? Int {
                o += varint(UInt64(n) << 3) + varint(UInt64(bitPattern: Int64(i)))
            } else {
                let b = v as? Data ?? Data((v as? String ?? "").utf8)
                o += varint(UInt64(n) << 3 | 2) + varint(UInt64(b.count)) + b
            }
        }
        return o
    }

    /// One message with its length in front.
    static func framed(_ m: Data) -> Data { varint(UInt64(m.count)) + m }

    static func read(_ l: Link, timeout: Double) async throws -> Proto {
        var n = 0, shift = 0
        while true {
            let b = try await l.read(1, timeout: timeout)[0]
            n |= Int(b & 127) << shift
            if b < 128 { break }
            shift += 7
            if shift > 28 { throw bad }
        }
        if n > 1 << 20 { throw bad }
        return try Proto(await l.read(n, timeout: timeout))
    }

    private static let bad = WireError.failed("Unexpected data from the TV")

    init(_ data: Data) throws {
        let d = [UInt8](data)
        var i = 0
        func vi() throws -> UInt64 {
            var n: UInt64 = 0, shift: UInt64 = 0
            while i < d.count, shift < 64 {
                let b = d[i]
                i += 1
                n |= UInt64(b & 127) << shift
                if b < 128 { return n }
                shift += 7
            }
            throw Self.bad
        }
        while i < d.count {
            let tag = try vi()
            let v: Value
            if tag & 7 == 0 {
                v = .num(try vi())
            } else {
                let n: UInt64
                switch tag & 7 {
                case 2: n = try vi()
                case 1: n = 8
                case 5: n = 4
                default: throw Self.bad
                }
                guard n <= UInt64(d.count - i) else { throw Self.bad }
                v = .bytes(Data(d[i..<(i + Int(n))]))
                i += Int(n)
            }
            let key = Int(truncatingIfNeeded: tag >> 3)
            if f[key] == nil { f[key] = v }
        }
    }

    func has(_ n: Int) -> Bool { f[n] != nil }
    func num(_ n: Int, _ otherwise: Int = 0) -> Int {
        if case .num(let v)? = f[n] { return Int(truncatingIfNeeded: v) }
        return otherwise
    }
    func bytes(_ n: Int) -> Data {
        if case .bytes(let v)? = f[n] { return v }
        return Data()
    }
    func str(_ n: Int) -> String { text(bytes(n)) }
    func sub(_ n: Int) throws -> Proto { try Proto(bytes(n)) }
}
