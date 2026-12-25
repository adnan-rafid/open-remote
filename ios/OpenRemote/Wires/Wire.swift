import Foundation

enum WireError: LocalizedError {
    /// Something the person has to do first: pair, press Allow, fix the key. The text is shown as is.
    case needsPairing(String)
    case failed(String)
    case timedOut

    var errorDescription: String? {
        switch self {
        case .needsPairing(let s), .failed(let s): return s
        case .timedOut: return "The TV did not answer"
        }
    }
}

struct TVApp: Hashable, Identifiable {
    let open: String, name: String
    var id: String { open }
}

/// Private storage for the tokens and keys of one TV. Never part of a TV file.
protocol Secrets: AnyObject {
    subscript(name: String) -> String? { get set }
}

/// Mouse buttons, the same numbers as in the Android app.
enum Click: Int { case none = 0, left, right, down, up, downUp }

/// Asks the person for what the TV shows (a code) or what they chose (a key). nil = cancelled.
typealias Ask = (String) async -> String?

/// The Wi-Fi connection to one TV. One class per TV family; key names are the ones in spec/keys.json.
/// Call from one task at a time, and open it before use.
protocol Wire: AnyObject {
    /// First-time setup. Leaves the connection closed.
    func pair(_ ask: @escaping Ask) async throws
    func open() async throws
    var isOpen: Bool { get }
    func close()

    func has(_ key: String) -> Bool
    /// holdMs 0 = a tap
    func key(_ key: String, holdMs: Int) async throws

    var hasPointer: Bool { get }
    func mouse(_ dx: Int, _ dy: Int, wheel: Int, click: Click) async throws

    var canType: Bool { get }
    /// Adds text to the focused field.
    func type(_ text: String) async throws
    func delete() async throws
    func enter() async throws

    /// Real mute state, or nil when the TV does not say.
    func muted() async throws -> Bool?
    var listsApps: Bool { get }
    func apps() async throws -> [TVApp]
    var canLaunch: Bool { get }
    func launch(_ open: String) async throws
}

extension Wire {
    var hasPointer: Bool { false }
    func mouse(_ dx: Int, _ dy: Int, wheel: Int, click: Click) async throws { throw WireError.failed("This TV has no pointer") }
    var canType: Bool { false }
    func type(_ text: String) async throws { throw WireError.failed("This TV does not take typing over Wi-Fi") }
    func delete() async throws { throw WireError.failed("This TV does not take typing over Wi-Fi") }
    func enter() async throws { try await key("ok", holdMs: 0) }
    func muted() async throws -> Bool? { nil }
    var listsApps: Bool { false }
    func apps() async throws -> [TVApp] { [] }
    var canLaunch: Bool { false }
    func launch(_ open: String) async throws { throw WireError.failed("This TV does not open apps over Wi-Fi") }
}

func pause(ms: Int) async { try? await Task.sleep(nanoseconds: UInt64(max(0, ms)) * 1_000_000) }

func text(_ d: Data) -> String { String(decoding: d, as: UTF8.self) }

func jsonText(_ o: Any) throws -> String { text(try JSONSerialization.data(withJSONObject: o, options: [.withoutEscapingSlashes])) }

func jsonObject(_ s: String) throws -> [String: Any] {
    guard let o = (try? JSONSerialization.jsonObject(with: Data(s.utf8))) as? [String: Any] else {
        throw WireError.failed("Unexpected answer from the TV")
    }
    return o
}
