import CoreMotion
import SwiftUI
import UIKit

/// Drag moves the pointer, tap clicks, two-finger tap is a right click, holding presses the button until
/// the finger lifts, and the right edge scrolls.
struct TouchPad: UIViewRepresentable {
    let gain: Double
    let mouse: (_ dx: Int, _ dy: Int, _ wheel: Int, _ click: Click) -> Void

    func makeUIView(context: Context) -> Pad { Pad() }
    func updateUIView(_ v: Pad, context: Context) { v.gain = gain; v.mouse = mouse }

    final class Pad: UIView {
        static let strip: CGFloat = 50
        var gain = 1.0
        var mouse: (Int, Int, Int, Click) -> Void = { _, _, _, _ in }
        private var start = CGPoint.zero, last = CGPoint.zero, rest = CGPoint.zero, wheel: CGFloat = 0, since: TimeInterval = 0
        private var moved = false, far = false, inStrip = false, dragging = false, two = false
        private var long: Timer?

        override init(frame: CGRect) {
            super.init(frame: frame)
            isMultipleTouchEnabled = true
            isAccessibilityElement = true
            accessibilityLabel = "Touchpad. Drag to move the pointer, tap to click."
            accessibilityTraits = .allowsDirectInteraction
        }
        required init?(coder: NSCoder) { fatalError() }

        override func touchesBegan(_ t: Set<UITouch>, with e: UIEvent?) {
            let n = e?.touches(for: self)?.count ?? 1
            guard n == 1, let p = t.first else {
                if n == 2, !dragging, !inStrip { two = true; long?.invalidate() }
                return
            }
            start = p.location(in: self)
            last = start
            rest = .zero
            wheel = 0
            since = p.timestamp
            moved = false; far = false; dragging = false; two = t.count > 1
            inStrip = start.x > bounds.width - Self.strip
            if !inStrip, !two {
                long = Timer.scheduledTimer(withTimeInterval: 0.55, repeats: false) { [weak self] _ in
                    MainActor.assumeIsolated {   // a timer started here also fires here
                        guard let self, !self.far, !self.two else { return }
                        self.dragging = true
                        Buzz.firm()
                        self.mouse(0, 0, 0, .down)
                    }
                }
            }
        }

        override func touchesMoved(_ t: Set<UITouch>, with e: UIEvent?) {
            guard let p = t.first?.location(in: self) else { return }
            let d = hypot(p.x - start.x, p.y - start.y)
            if !moved, d > 3 { moved = true; last = p }   // the first move starts from here (no jump)
            if d > 8 { far = true; if !dragging { long?.invalidate() } }
            if inStrip {
                wheel += last.y - p.y
                let steps = Int(wheel / 9)
                if steps != 0 { wheel -= CGFloat(steps) * 9; mouse(0, 0, steps, .none) }
            } else if moved, !two {
                // Points are about three pixels, which is what the Android pad counts.
                rest.x += (p.x - last.x) * 3 * gain
                rest.y += (p.y - last.y) * 3 * gain
                let x = Int(rest.x), y = Int(rest.y)
                if x != 0 || y != 0 {
                    rest.x -= CGFloat(x)
                    rest.y -= CGFloat(y)
                    mouse(x, y, 0, .none)
                }
            }
            last = p
        }

        override func touchesEnded(_ t: Set<UITouch>, with e: UIEvent?) {
            if (e?.touches(for: self) ?? []).contains(where: { $0.phase != .ended && $0.phase != .cancelled }) { return }
            long?.invalidate()
            let quick = (t.first?.timestamp ?? 0) - since < 0.85
            if dragging { dragging = false; mouse(0, 0, 0, .up) }
            else if !inStrip, !far, quick { Buzz.tap(); mouse(0, 0, 0, two ? .right : .left) }
        }

        override func touchesCancelled(_ t: Set<UITouch>, with e: UIEvent?) {
            long?.invalidate()
            if dragging { dragging = false; mouse(0, 0, 0, .up) }
        }
    }
}

/// While the thumb rests here, tilting the phone moves the pointer, or in flick mode the selection.
struct AirPad: View {
    let flick: Bool, gain: Double
    let mouse: (Int, Int, Click) -> Void
    let key: (String) -> Void

    private static let motion = CMMotionManager()
    static var available: Bool {
        #if targetEnvironment(simulator)
        return true   // so that the screen can be looked at
        #else
        return motion.isDeviceMotionAvailable
        #endif
    }

    @State private var moving = false
    @State private var since: Date?

    var body: some View {
        VStack(spacing: 8) {
            Image(systemName: "iphone.gen3.radiowaves.left.and.right").font(.system(size: 38)).foregroundStyle(moving ? Look.navFg : Look.muted)
                .padding(.bottom, 6)
            Text(moving ? (flick ? "Flick to move" : "Pointer is moving") : flick ? "Hold and flick the phone" : "Hold and tilt the phone")
                .font(.system(size: 17, weight: .medium)).foregroundStyle(Look.text)
            Text(moving ? "Lift your thumb to stop" : flick ? "One flick moves one step\nStay tilted to keep going\nQuick tap: OK"
                 : "Lift your thumb to stop\nQuick tap: click")
                .font(.system(size: 14)).foregroundStyle(Look.muted).multilineTextAlignment(.center)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(moving ? Color(hex: 0x16264A) : Color(hex: 0x1F232C), in: RoundedRectangle(cornerRadius: 16, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 16, style: .continuous).stroke(moving ? Look.accent : Look.line, lineWidth: 1.5))
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 0).onChanged { _ in if since == nil { begin() } }.onEnded { _ in end() })
        .onDisappear { stop() }
        .accessibilityElement()
        .accessibilityLabel(flick ? "Air flick: hold and flick the phone to move the selection, tap for OK"
                            : "Air mouse: hold and tilt the phone to move the pointer, tap to click")
    }

    private func begin() {
        let now = Date()
        since = now
        // Movement starts a moment after the thumb lands, so a tap never shakes the pointer.
        Task { @MainActor in
            await pause(ms: 140)
            guard since == now else { return }
            moving = true
            Buzz.tap()
            var m = AirMotion(), last: TimeInterval = 0
            Self.motion.deviceMotionUpdateInterval = 0.01
            Self.motion.startDeviceMotionUpdates(to: .main) { s, _ in
                guard let s, moving else { return }
                m.setUp(-s.gravity.x, -s.gravity.y, -s.gravity.z)   // iOS gives the way down
                let dt = last == 0 ? 0 : min(s.timestamp - last, 0.05)
                last = s.timestamp
                if dt <= 0 { return }
                let g = (x: s.rotationRate.x, y: s.rotationRate.y, z: s.rotationRate.z)
                if flick {
                    if let k = m.flick(g, dt: dt) { Buzz.tap(); key(k) }
                } else {
                    let p = m.pointer(g, dt: dt, gain: gain)
                    if p.x != 0 || p.y != 0 { mouse(p.x, p.y, .none) }
                }
            }
        }
    }

    private func end() {
        let quick = !moving && since != nil
        stop()
        guard quick else { return }
        Buzz.tap()
        if flick { key("ok") } else { mouse(0, 0, .left) }
    }

    private func stop() {
        since = nil
        moving = false
        Self.motion.stopDeviceMotionUpdates()
    }
}

struct Arrows: View {
    let press: (_ key: String, _ hold: Int, _ repeating: Bool) -> Void

    var body: some View {
        GeometryReader { g in
            let d = min(g.size.width, g.size.height) * 0.94, r = d * 0.355
            ZStack {
                Circle().stroke(Look.line, lineWidth: 1).frame(width: d, height: d)
                arrow("up", "chevron.up", d).offset(y: -r)
                arrow("down", "chevron.down", d).offset(y: r)
                arrow("left", "chevron.left", d).offset(x: -r)
                arrow("right", "chevron.right", d).offset(x: r)
                KeyButton(label: "OK", name: "OK", bg: .clear, fg: .white, hold: .long { press("ok", 900, false) }, size: 24) { _ in press("ok", 0, false) }
                    .frame(width: d * 0.4, height: d * 0.4)
                    .background(Look.accent, in: Circle())
                    .clipShape(Circle())
            }
            .frame(width: g.size.width, height: g.size.height)
        }
    }

    private func arrow(_ key: String, _ icon: String, _ d: CGFloat) -> some View {
        KeyButton(icon: icon, name: key.capitalized, bg: .clear, fg: Look.muted, hold: .repeats) { press(key, 0, $0) }
            .frame(width: d * 0.29, height: d * 0.29)
    }
}
