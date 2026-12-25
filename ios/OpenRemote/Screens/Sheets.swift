import SwiftUI
import UniformTypeIdentifiers

/// Looks for TVs on the Wi-Fi, or takes an address or a TV file.
struct AddTVScreen: View {
    @EnvironmentObject private var remote: Remote
    @Environment(\.dismiss) private var dismiss
    @State private var found: [Finder.Found] = []
    @State private var scanning = false
    @State private var note = ""
    @State private var draft: Draft?
    @State private var pairing: TV?
    @State private var opening = false
    @State private var problem: String?

    struct Draft: Identifiable { let id = UUID(); var name: String, host: String, driver: String, file: TV? }

    var body: some View {
        NavigationStack {
            List {
                Section {
                    ForEach(found) { f in
                        if let d = f.driver {
                            Button { draft = Draft(name: f.name, host: f.ip, driver: d, file: nil) } label: { line(f.name, "\(f.ip) \u{00b7} \(f.note)") }
                        } else {
                            line(f.name, f.note).opacity(0.6)
                        }
                    }
                    Button { Task { await scan() } } label: {
                        HStack { Text("Search again"); Spacer(); if scanning { ProgressView() } }
                    }
                    .disabled(scanning)
                } header: { Text(note).textCase(nil) }
                Section {
                    Button { draft = Draft(name: "TV", host: "", driver: "androidtv", file: nil) } label: {
                        line("Type its address", "For a TV on another part of the network")
                    }
                    Button { opening = true } label: { line("Open a TV file", "Made by the Open Remote skill, or shared by someone with the same TV") }
                } header: { Text("Not in the list?").textCase(nil) }
            }
            .foregroundStyle(Look.text)
            .navigationTitle("Add a TV")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .task { await scan() }
            .fileImporter(isPresented: $opening, allowedContentTypes: [.json]) { open($0) }
            .sheet(item: $draft) { d in DraftScreen(draft: d) { t in draft = nil; if let t { pairing = t } } }
            .sheet(item: $pairing) { t in
                PairScreen(tv: t) { ok in
                    pairing = nil
                    if ok { do { try remote.add(t); dismiss() } catch { problem = error.localizedDescription } } else { KeychainSecrets(tv: t.id).forget() }
                }
            }
            .alert("That did not work", isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {} message: { Text(problem ?? "") }
        }
        .preferredColorScheme(.dark)
    }

    private func line(_ a: String, _ b: String) -> some View {
        VStack(alignment: .leading, spacing: 2) { Text(a); Text(b).font(.footnote).foregroundStyle(Look.muted) }
    }

    private func scan() async {
        guard !scanning else { return }
        found = []
        guard let me = Finder.myAddress() else {
            note = "This phone is not on Wi-Fi. Join the same Wi-Fi as the TV, then search again."
            return
        }
        scanning = true
        note = "Looking for TVs on this Wi-Fi\u{2026}"
        found = await Finder.scan(me)
        scanning = false
        note = found.isEmpty ? "Nothing found. Is the TV on, and on the same Wi-Fi? If you did not allow Local Network, turn it on in Settings, Open Remote."
            : "Tap your TV"
    }

    private func open(_ r: Result<URL, Error>) {
        do {
            let u = try r.get()
            let inside = u.startAccessingSecurityScopedResource()
            defer { if inside { u.stopAccessingSecurityScopedResource() } }
            let t = try TV(Data(contentsOf: u))
            draft = Draft(name: t.name, host: t.host, driver: t.driver, file: t)   // shared files carry somebody else's address
        } catch { problem = error.localizedDescription }
    }
}

struct DraftScreen: View {
    @State var draft: AddTVScreen.Draft
    let done: (TV?) -> Void
    @State private var problem: String?

    var body: some View {
        NavigationStack {
            Form {
                Section { TextField("Name", text: $draft.name).disabled(draft.file != nil) } header: { Text("Name") }
                Section {
                    TextField("192.168.1.50", text: $draft.host).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                } header: { Text("Address") } footer: { Text(problem ?? "The TV shows it in its network settings.") }
                if draft.file == nil {
                    Picker("Kind of TV", selection: $draft.driver) {
                        ForEach(Array(zip(Wires.drivers, Wires.driverNames)), id: \.0) { Text($0.1).tag($0.0) }
                    }
                    .pickerStyle(.inline)
                }
            }
            .navigationTitle("Your TV")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { done(nil) } }
                ToolbarItem(placement: .confirmationAction) { Button("Next") { next() } }
            }
        }
        .preferredColorScheme(.dark)
    }

    private func next() {
        let host = draft.host.trimmingCharacters(in: .whitespaces), name = draft.name.trimmingCharacters(in: .whitespaces)
        do {
            // A shared file must not replace a TV that is already here, nor take over its pairing.
            if let f = draft.file { done(try f.with(id: TVStore.freeId(f.id), host: host)) }
            else { done(try TV.make(id: TVStore.freeId(name), name: name.isEmpty ? "TV" : name, driver: draft.driver, host: host)) }
        } catch { problem = TV.validHost(host) ? error.localizedDescription : "An address looks like 192.168.1.50." }
    }
}

/// First-time setup: what to do on the TV, and the code or key if it needs one.
struct PairScreen: View {
    let tv: TV
    let done: (Bool) -> Void
    @State private var question: String?
    @State private var answer = ""
    @State private var problem: String?
    @State private var attempt = 0
    @State private var reply: CheckedContinuation<String?, Never>?
    @FocusState private var focus: Bool

    var body: some View {
        NavigationStack {
            VStack(spacing: 18) {
                if let p = problem {
                    Text(p).multilineTextAlignment(.center)
                    Button("Try again") { problem = nil; attempt += 1 }.buttonStyle(.borderedProminent)
                } else if let q = question {
                    Text(q).multilineTextAlignment(.center)
                    TextField("", text: $answer).focused($focus).font(.system(size: 26, weight: .medium, design: .monospaced))
                        .multilineTextAlignment(.center).textInputAutocapitalization(.never).autocorrectionDisabled()
                        .padding(12).background(Look.key, in: RoundedRectangle(cornerRadius: 14, style: .continuous)).onSubmit(send)
                    Button("OK", action: send).buttonStyle(.borderedProminent).disabled(answer.isEmpty)
                } else {
                    ProgressView()
                    Text(["androidtv", "sony"].contains(tv.driver) ? "One moment\u{2026}" : "Look at the TV and choose Allow. This can take a minute.")
                        .multilineTextAlignment(.center)
                }
                Spacer()
            }
            .foregroundStyle(Look.text)
            .padding(24)
            .frame(maxWidth: .infinity)
            .navigationTitle("Connecting to \(tv.name)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { cancel(); done(false) } } }
            .task(id: attempt) { await pair() }
        }
        .interactiveDismissDisabled()
        .preferredColorScheme(.dark)
    }

    private func send() { let a = answer; question = nil; answer = ""; reply?.resume(returning: a); reply = nil }
    private func cancel() { reply?.resume(returning: nil); reply = nil }

    private func pair() async {
        let w = Wires.make(tv)
        do {
            try await w.pair { q in await ask(q) }
            w.close()
            if !Task.isCancelled { done(true) }
        } catch {
            w.close()
            if Task.isCancelled { return }
            problem = (error as? WireError)?.errorDescription ?? "The TV did not answer. Is it on, and on the same Wi-Fi?"
        }
    }

    @MainActor
    private func ask(_ q: String) async -> String? {
        await withCheckedContinuation { k in reply = k; question = q; focus = true }
    }
}

/// Typing on the TV, letter by letter.
struct TypeScreen: View {
    @EnvironmentObject private var remote: Remote
    @Environment(\.dismiss) private var dismiss
    @State private var typed = ""
    @State private var entered = false   // the field was emptied by Enter, not by deleting
    @FocusState private var focus: Bool

    private func enter() {
        remote.enter()
        entered = !typed.isEmpty
        typed = ""
        focus = true
    }

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 14) {
                Text("Every letter appears on the TV as you type.").font(.footnote).foregroundStyle(Look.muted)
                TextField("Type here", text: $typed).focused($focus).autocorrectionDisabled().textInputAutocapitalization(.never).font(.system(size: 20))
                    .padding(12).background(Look.key, in: RoundedRectangle(cornerRadius: 14, style: .continuous))
                    .onSubmit(enter)
                HStack(spacing: 10) {
                    KeyButton(icon: "delete.left", label: "Delete", name: "Delete", hold: .repeats) { _ in if typed.isEmpty { remote.delete() } else { typed.removeLast() } }
                    KeyButton(icon: "return", label: "Enter", name: "Enter") { _ in enter() }
                }
                .frame(height: 52)
                Spacer()
            }
            .padding(18)
            .foregroundStyle(Look.text)
            .navigationTitle("Type on the TV")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .onAppear { focus = true }
            .background(Changes(text: typed) { old, new in
                if entered { entered = false; return }
                let same = zip(old, new).prefix { $0 == $1 }.count
                for _ in 0..<(old.count - same) { remote.delete() }
                if new.count > same { remote.type(String(new.dropFirst(same))) }
            })
        }
        .presentationDetents([.medium, .large])
        .preferredColorScheme(.dark)
    }
}

/// Reports old and new text; iOS 16 has no onChange that gives both.
private struct Changes: View {
    let text: String
    let changed: (String, String) -> Void
    @State private var last = ""
    var body: some View { Color.clear.onChange(of: text) { n in let o = last; last = n; changed(o, n) } }
}

struct AppsScreen: View {
    @EnvironmentObject private var remote: Remote
    @Environment(\.dismiss) private var dismiss
    @State private var apps: [TVApp] = []
    @State private var note = "Asking the TV\u{2026}"

    var body: some View {
        NavigationStack {
            List {
                if apps.isEmpty { Text(note).foregroundStyle(Look.muted) }
                ForEach(apps) { a in Button { Buzz.tap(); remote.launch(a); dismiss() } label: { Text(a.name).foregroundStyle(Look.text) } }
            }
            .navigationTitle("Apps on the TV")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Close") { dismiss() } } }
            .task {
                do {
                    apps = try await remote.apps().sorted { $0.name.localizedCaseInsensitiveCompare($1.name) == .orderedAscending }
                    if apps.isEmpty { note = "The TV gave no list" }
                } catch { note = error.localizedDescription }
            }
        }
        .preferredColorScheme(.dark)
    }
}
