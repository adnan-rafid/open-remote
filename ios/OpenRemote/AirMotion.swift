import Foundation

/// The air mouse's maths, the same as in the Android app.
/// Input: the phone's turn rate (rad/s, device axes) and which way is up.
/// Output: pointer counts, or arrow steps for flick mode.
///
/// Turns are measured around the room's vertical (left/right) and around the level line across the
/// pointing direction (up/down), so a wrist that is rolled a bit still moves the pointer straight.
struct AirMotion {
    /// Pointer counts per radian at 1.0x; the TV adds its own acceleration on top.
    static let countsPerRadian = 1400.0
    /// Turn rates under this are hand tremor and sensor noise.
    private static let still = 0.02, smoothUntil = 0.6, smoothMin = 0.3
    /// Flick mode: a step past `fire`, ready again below `rearm`, repeats while the phone stays tilted.
    private static let fire = 13 * Double.pi / 180, rearm = 7 * Double.pi / 180
    private static let recentrePerSecond = 0.4, firstRepeat = 0.55, nextRepeat = 0.28

    private var up = (x: 0.0, y: 0.0, z: 1.0)   // in device axes (flat on a table = +z)
    private var right = 0.0, down = 0.0          // smoothed turn rates: + = right, + = down
    private var restX = 0.0, restY = 0.0, tiltX = 0.0, tiltY = 0.0, heldFor = 0.0, repeatAt = 0.0
    private var fired: String?

    /// New hold: the way the phone points now becomes the centre.
    mutating func begin() {
        let u = up
        self = AirMotion()
        up = u
    }

    mutating func setUp(_ x: Double, _ y: Double, _ z: Double) {
        let n = (x * x + y * y + z * z).squareRoot()
        if n > 0.1 { up = (x / n, y / n, z / n) }
    }

    private func rates(_ g: (x: Double, y: Double, z: Double)) -> (right: Double, down: Double) {
        let r = -(g.x * up.x + g.y * up.y + g.z * up.z)   // clockwise seen from above = right
        // level axis pointing to the phone's right: (top edge direction) x (up)
        let ax = up.z, az = -up.x, n = (ax * ax + az * az).squareRoot()
        return (r, n < 0.35 ? -g.x : -(g.x * ax + g.z * az) / n)   // held upright: its own side-to-side axis
    }

    /// One sample in pointer mode: the counts to send now.
    mutating func pointer(_ g: (x: Double, y: Double, z: Double), dt: Double, gain: Double) -> (x: Int, y: Int) {
        var (r, d) = rates(g)
        let speed = (r * r + d * d).squareRoot()
        if speed < Self.still { r = 0; d = 0 }
        // Slow = smoothed, for small targets. Fast = straight through, no lag.
        let a = max(Self.smoothMin, min(1, speed / Self.smoothUntil))
        right += (r - right) * a
        down += (d - down) * a
        restX += right * dt * Self.countsPerRadian * gain
        restY += down * dt * Self.countsPerRadian * gain
        let x = Int(restX), y = Int(restY)
        restX -= Double(x)
        restY -= Double(y)
        return (x, y)
    }

    /// One sample in flick mode: the arrow to send now, or nil.
    mutating func flick(_ g: (x: Double, y: Double, z: Double), dt: Double) -> String? {
        let r = rates(g)
        tiltX += r.right * dt
        tiltY += r.down * dt
        let far = max(abs(tiltX), abs(tiltY))
        if far < Self.rearm {
            fired = nil
            let keep = max(0, 1 - Self.recentrePerSecond * dt)   // the hand settles: follow it slowly
            tiltX *= keep
            tiltY *= keep
            return nil
        }
        if let f = fired {
            heldFor += dt
            if far < Self.fire || heldFor < repeatAt { return nil }
            repeatAt += Self.nextRepeat
            return f
        }
        if far < Self.fire { return nil }
        fired = abs(tiltX) >= abs(tiltY) ? (tiltX > 0 ? "right" : "left") : (tiltY > 0 ? "down" : "up")
        heldFor = 0
        repeatAt = Self.firstRepeat
        return fired
    }
}
