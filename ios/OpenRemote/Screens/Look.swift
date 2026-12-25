import SwiftUI
import UIKit

extension Color {
    init(hex: UInt32) {
        self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255)
    }
}

/// The same colours as the Android app.
enum Look {
    static let bg = Color(hex: 0x0D0F13), surface = Color(hex: 0x1A1D24), line = Color(hex: 0x2E333D)
    static let text = Color(hex: 0xECEEF2), muted = Color(hex: 0x9BA3B1), accent = Color(hex: 0x4C8DFF)
    static let power = Color(hex: 0xE5484D), green = Color(hex: 0x3DD68C), amber = Color(hex: 0xF5A623)
    static let volBg = Color(hex: 0x0F3D37), volFg = Color(hex: 0x8FF0DC)
    static let mediaBg = Color(hex: 0x2A2150), mediaFg = Color(hex: 0xD2C6FF), playBg = Color(hex: 0x4A3A92)
    static let navBg = Color(hex: 0x1C2E50), navFg = Color(hex: 0xC4D6FF)
    static let toolBg = Color(hex: 0x43320F), toolFg = Color(hex: 0xFFD27A)
    static let mutedBg = Color(hex: 0x5A1F23), mutedFg = Color(hex: 0xFFB4B7)
    static let key = Color(hex: 0x262A33)
}

@MainActor
enum Buzz {
    static func tap() { UIImpactFeedbackGenerator(style: .light).impactOccurred() }
    static func firm() { UIImpactFeedbackGenerator(style: .medium).impactOccurred() }
}

/// A remote key. It answers on touch down where that is safe, repeats while held, or waits for a long press.
struct KeyButton: View {
    enum Hold { case none, repeats, long(() -> Void), only(Double) }

    var icon: String?
    var label: String?
    let name: String
    var bg = Look.key, fg = Look.text
    var hold = Hold.none
    var size: CGFloat = 15
    let tap: (_ repeating: Bool) -> Void

    @State private var down = false
    @State private var used = false
    @State private var timer: Task<Void, Never>?

    var body: some View {
        HStack(spacing: 8) {
            if let icon { Image(systemName: icon).font(.system(size: 20, weight: .medium)) }
            if let label { Text(label).font(.system(size: size, weight: .medium)).lineLimit(1).minimumScaleFactor(0.7) }
        }
        .foregroundStyle(fg)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(bg).brightness(down ? 0.12 : 0))
        .scaleEffect(down ? 0.97 : 1)
        .animation(.easeOut(duration: 0.12), value: down)
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 0).onChanged { _ in if !down { press() } }.onEnded { _ in release() })
        .onDisappear { timer?.cancel(); down = false }
        .accessibilityElement()
        .accessibilityLabel(name)
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { tap(false) }
    }

    private func press() {
        down = true
        used = false
        timer?.cancel()
        switch hold {
        case .none:
            Buzz.tap()
            tap(false)
        case .repeats:
            Buzz.tap()
            tap(false)
            timer = Task { @MainActor in
                try? await Task.sleep(nanoseconds: 400_000_000)
                while !Task.isCancelled {
                    tap(true)
                    try? await Task.sleep(nanoseconds: 110_000_000)
                }
            }
        case .long(let f):
            timer = after(0.55) { f() }
        case .only(let s):
            Buzz.tap()
            timer = after(s) { tap(false) }
        }
    }

    private func after(_ s: Double, _ f: @escaping () -> Void) -> Task<Void, Never> {
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: UInt64(s * 1e9))
            if Task.isCancelled { return }
            used = true
            Buzz.firm()
            f()
        }
    }

    private func release() {
        timer?.cancel()
        down = false
        if case .long = hold, !used { Buzz.tap(); tap(false) }
    }
}
