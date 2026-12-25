import SwiftUI

struct RemoteScreen: View {
    @EnvironmentObject private var remote: Remote
    @State private var adding = false
    @State private var typing = false
    @State private var showApps = false
    @State private var more = false
    @State private var removing = false
    @State private var pairing: TV?
    @State private var pulse = false

    var body: some View {
        VStack(spacing: 10) {
            header
            if let tv = remote.tv {
                status(tv)
                if !tv.apps.isEmpty, remote.wire?.canLaunch == true { pins(tv) }
                if more { MoreKeys(can: remote.can) { remote.press($0) } } else { PadCard(tv: tv, typing: $typing).id(tv.id) }
                keys
            } else {
                welcome
            }
        }
        .padding(.horizontal, 14)
        .padding(.bottom, 8)
        .background(Look.bg.ignoresSafeArea())
        .sheet(isPresented: $adding) { AddTVScreen() }
        .sheet(isPresented: $typing) { TypeScreen() }
        .sheet(isPresented: $showApps) { AppsScreen() }
        .sheet(item: $pairing) { t in PairScreen(tv: t) { ok in pairing = nil; if ok { remote.paired() } } }
        .confirmationDialog("Remove \(remote.tv?.name ?? "")?", isPresented: $removing, titleVisibility: .visible) {
            Button("Remove", role: .destructive) { if let t = remote.tv { remote.remove(t) } }
        } message: { Text("Its pairing is forgotten too. You can add it again later.") }
        .onChange(of: remote.sent) { _ in
            pulse = true
            Task { @MainActor in
                await pause(ms: 180)
                pulse = false
            }
        }
        .onChange(of: remote.tv) { _ in more = false }
    }

    // ---- top

    private var header: some View {
        HStack(spacing: 14) {
            Menu {
                ForEach(remote.tvs) { t in
                    Button { remote.select(t) } label: { if t.id == remote.tv?.id { Label(t.name, systemImage: "checkmark") } else { Text(t.name) } }
                }
                Divider()
                Button { adding = true } label: { Label("Add a TV", systemImage: "plus") }
                if remote.tv != nil { Button(role: .destructive) { removing = true } label: { Label("Remove this TV", systemImage: "trash") } }
            } label: {
                HStack(spacing: 6) {
                    Text(remote.tv?.name ?? "No TV yet").font(.system(size: 22, weight: .medium)).lineLimit(1).minimumScaleFactor(0.7)
                    Image(systemName: "chevron.down").font(.system(size: 13, weight: .semibold))
                }
                .foregroundStyle(Look.text)
            }
            Spacer(minLength: 0)
            if remote.wire?.listsApps == true {
                Button { showApps = true } label: { Image(systemName: "square.grid.2x2").font(.system(size: 21)).frame(width: 44, height: 44) }
                    .foregroundStyle(Look.text).accessibilityLabel("Apps")
            }
            if remote.can("power") {
                KeyButton(icon: "power", name: "Power", bg: Look.power, fg: .white, hold: powerHold) { _ in remote.press("power") }
                    .frame(width: 52, height: 52).clipShape(Circle())
            }
        }
        .frame(height: 58)
    }

    private var powerHold: KeyButton.Hold {
        switch remote.tv?.power {
        case .tap: return .none
        case .menu: return .long { remote.powerMenu() }
        default: return .only(0.7)
        }
    }

    private func status(_ tv: TV) -> some View {
        let s: (Color, String, String)
        switch remote.state {
        case .ready: s = (Look.green, "Wi-Fi", remote.message.isEmpty ? powerHint(tv) : remote.message)
        case .off, .connecting: s = (Look.amber, "Connecting", tv.host)
        case .failed: s = (Look.power, "Not reachable", "Is the TV on, and on this Wi-Fi?")
        case .unpaired: s = (Look.power, "Tap to pair", remote.message)
        }
        return Button { if remote.state == .unpaired { pairing = tv } else { remote.connect() } } label: {
            HStack(spacing: 8) {
                Circle().fill(s.0).frame(width: 9, height: 9).scaleEffect(pulse ? 1.9 : 1).animation(.easeOut(duration: 0.18), value: pulse)
                Text(s.1).font(.system(size: 14, weight: .medium)).foregroundStyle(Look.text)
                Text(s.2).font(.system(size: 13)).foregroundStyle(Look.muted).lineLimit(2).multilineTextAlignment(.leading)
                Spacer(minLength: 0)
            }
            .padding(.horizontal, 12).frame(minHeight: 40)
            .background(Look.surface, in: RoundedRectangle(cornerRadius: 12, style: .continuous))
        }
        .buttonStyle(.plain)
    }

    private func powerHint(_ tv: TV) -> String {
        switch tv.power {
        case .tap: return "Tap Power to turn the TV off"
        case .hold: return "Hold Power to turn the TV off"
        case .menu: return "Hold Power for the power menu"
        }
    }

    private func pins(_ tv: TV) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(tv.apps) { a in
                    Button { Buzz.tap(); remote.launch(a) } label: {
                        Text(a.name).font(.system(size: 14, weight: .medium)).foregroundStyle(Look.text)
                            .padding(.horizontal, 16).frame(height: 44).background(Look.key, in: Capsule())
                    }
                }
            }
        }
    }

    private var welcome: some View {
        VStack(spacing: 10) {
            Spacer()
            Text("Add your TV").font(.system(size: 22, weight: .medium)).foregroundStyle(Look.text)
            Text("Turn it on and put this phone on the same Wi-Fi. The app looks for it.")
                .font(.system(size: 15)).foregroundStyle(Look.muted).multilineTextAlignment(.center).frame(maxWidth: 280)
            Button { adding = true } label: {
                Text("Find my TV").font(.system(size: 16, weight: .medium)).foregroundStyle(.white)
                    .frame(width: 200, height: 54).background(Look.accent, in: RoundedRectangle(cornerRadius: 16, style: .continuous))
            }
            .padding(.top, 12)
            Spacer()
        }
        .frame(maxWidth: .infinity)
    }

    // ---- bottom

    private var keys: some View {
        VStack(spacing: 8) {
            row(50, [("previous", "backward.end.fill", false), ("rewind", "backward.fill", true), ("play_pause", "playpause.fill", false),
                     ("forward", "forward.fill", true), ("next", "forward.end.fill", false)])
            HStack(spacing: 8) {
                if remote.can("volume_down") {
                    KeyButton(icon: "speaker.minus", name: "Volume down", bg: Look.volBg, fg: Look.volFg, hold: .repeats) { remote.press("volume_down", repeating: $0) }
                }
                if remote.can("mute") {
                    KeyButton(icon: "speaker.slash", name: remote.muted ? "Muted" : "Mute", bg: remote.muted ? Look.mutedBg : Look.surface,
                              fg: remote.muted ? Look.mutedFg : Look.volFg) { _ in remote.press("mute") }
                }
                if remote.can("volume_up") {
                    KeyButton(icon: "speaker.plus", name: "Volume up", bg: Look.volBg, fg: Look.volFg, hold: .repeats) { remote.press("volume_up", repeating: $0) }
                }
            }
            .frame(height: 50)
            HStack(spacing: 8) {
                nav("back", "arrow.uturn.backward", "Back")
                nav("home", "house", "Home")
                nav("menu", "line.3.horizontal", "Menu")
                KeyButton(label: "123", name: "Numbers and more keys", bg: more ? Look.accent : Look.navBg, fg: more ? .white : Look.navFg) { _ in more.toggle() }
                    .frame(maxWidth: 64)
            }
            .frame(height: 58)
        }
    }

    @ViewBuilder
    private func row(_ height: CGFloat, _ l: [(key: String, icon: String, repeats: Bool)]) -> some View {
        let have = l.filter { remote.can($0.key) }
        if !have.isEmpty {
            HStack(spacing: 8) {
                ForEach(have, id: \.key) { k in
                    KeyButton(icon: k.icon, name: k.key.replacingOccurrences(of: "_", with: " or ").capitalized,
                              bg: k.key == "play_pause" ? Look.playBg : Look.mediaBg, fg: Look.mediaFg,
                              hold: k.repeats ? .repeats : .none) { remote.press(k.key, repeating: $0) }
                }
            }
            .frame(height: height)
        }
    }

    @ViewBuilder
    private func nav(_ key: String, _ icon: String, _ label: String) -> some View {
        if remote.can(key) {
            KeyButton(icon: icon, label: label, name: label, bg: Look.navBg, fg: Look.navFg, hold: .long { remote.press(key, hold: 900) }) { _ in remote.press(key) }
        }
    }
}

/// Touchpad, air mouse or arrows, whichever this TV can take.
struct PadCard: View {
    @EnvironmentObject private var remote: Remote
    let tv: TV
    @Binding var typing: Bool
    @AppStorage private var mode: String
    @AppStorage private var speed: Double
    @AppStorage private var flickOn: Bool

    init(tv: TV, typing: Binding<Bool>) {
        self.tv = tv
        _typing = typing
        _mode = AppStorage(wrappedValue: "", "pad_\(tv.id)")
        _speed = AppStorage(wrappedValue: 1, "speed_\(tv.id)")
        _flickOn = AppStorage(wrappedValue: false, "flick_\(tv.id)")
    }

    private var points: Bool { remote.wire?.hasPointer == true }
    private var modes: [String] { (points ? ["Pad"] : []) + (AirPad.available ? ["Air"] : []) + ["Arrows"] }
    private var now: String { modes.contains(mode) ? mode : modes.first { $0 != "Air" } ?? "Arrows" }

    var body: some View {
        VStack(spacing: 8) {
            HStack(spacing: 8) {
                if remote.wire?.canType == true {
                    Button { typing = true } label: {
                        Image(systemName: "keyboard").font(.system(size: 18)).foregroundStyle(Look.toolFg)
                            .frame(width: 54, height: 44).background(Look.toolBg, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    }
                    .accessibilityLabel("Type on the TV")
                }
                Spacer(minLength: 0)
                Picker("Mode", selection: Binding(get: { now }, set: { mode = $0 })) { ForEach(modes, id: \.self) { Text($0) } }
                    .pickerStyle(.segmented).frame(maxWidth: 210)
                if points, now != "Arrows" {
                    Menu {
                        if now == "Air" { Toggle("Flick: arrows instead of pointer", isOn: $flickOn) }
                        Picker("Speed", selection: $speed) { ForEach([0.5, 0.75, 1, 1.5, 2, 3], id: \.self) { Text(String(format: "%.2gx", $0)) } }
                    } label: {
                        Text(String(format: "%.2gx", speed)).font(.system(size: 14, weight: .medium)).foregroundStyle(Look.text)
                            .frame(width: 50, height: 44).background(Look.bg, in: Capsule())
                    }
                    .accessibilityLabel("Pointer speed")
                }
            }
            .frame(height: 44)
            switch now {
            case "Pad": pad
            case "Air": AirPad(flick: flickOn || !points, gain: speed, mouse: { remote.mouse($0, $1, click: $2) }, key: { remote.press($0) })
            default: Arrows { remote.press($0, hold: $1, repeating: $2) }
            }
        }
        .padding(8)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(Look.surface, in: RoundedRectangle(cornerRadius: 22, style: .continuous))
        .overlay(RoundedRectangle(cornerRadius: 22, style: .continuous).stroke(Look.line))
    }

    private var pad: some View {
        ZStack(alignment: .trailing) {
            VStack(spacing: 5) {
                Image(systemName: "computermouse").font(.system(size: 30)).padding(.bottom, 8)
                Text("Drag to move the pointer\nTap to click").multilineTextAlignment(.center).lineSpacing(5)
            }
            .font(.system(size: 14)).foregroundStyle(Look.muted)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .padding(.trailing, TouchPad.Pad.strip)
            VStack {
                Image(systemName: "chevron.up")
                Spacer()
                Image(systemName: "chevron.down")
            }
            .font(.system(size: 14, weight: .semibold)).foregroundStyle(Look.muted)
            .padding(.vertical, 16)
            .frame(width: TouchPad.Pad.strip - 6)
            .background(Look.key, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
            TouchPad(gain: speed) { remote.mouse($0, $1, wheel: $2, click: $3) }
        }
    }
}

/// Numbers, channels, input, captions, colours: whatever of these the TV has.
struct MoreKeys: View {
    let can: (String) -> Bool
    let press: (String) -> Void

    private static let rows: [[(String, String)]] = [
        [("1", "1"), ("2", "2"), ("3", "3")], [("4", "4"), ("5", "5"), ("6", "6")], [("7", "7"), ("8", "8"), ("9", "9")],
        [("exit", "Exit"), ("0", "0"), ("info", "Info")],
        [("channel_down", "Ch \u{2212}"), ("channel_up", "Ch +"), ("input", "Input"), ("settings", "Settings")],
        [("captions", "Captions"), ("stop", "Stop")],
        [("red", "Red"), ("green", "Green"), ("yellow", "Yellow"), ("blue", "Blue")]]
    private static let colours: [String: UInt32] = ["red": 0xB3363B, "green": 0x2B7D4B, "yellow": 0x8A6A14, "blue": 0x2F5CB8]

    var body: some View {
        ScrollView {
            VStack(spacing: 8) {
                ForEach(Array(Self.rows.enumerated()), id: \.offset) { _, r in
                    let have = r.filter { can($0.0) }
                    if !have.isEmpty {
                        HStack(spacing: 8) {
                            ForEach(have, id: \.0) { k in
                                Button { Buzz.tap(); press(k.0) } label: {
                                    Text(k.1).font(.system(size: k.1.count == 1 ? 22 : 15, weight: .medium)).foregroundStyle(.white)
                                        .frame(maxWidth: .infinity).frame(height: 48)
                                        .background(Self.colours[k.0].map { Color(hex: $0) } ?? Look.key, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                                }
                            }
                        }
                    }
                }
            }
        }
        .frame(maxHeight: .infinity)
    }
}
