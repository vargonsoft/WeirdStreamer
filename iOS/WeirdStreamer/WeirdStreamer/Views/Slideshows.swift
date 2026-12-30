import SwiftUI

// Slideshows: the account's own named lists of photos, videos and songs (the server's /api/slideshow), on a
// screen of their own that a tile after the Guide's opens, each played as a whole (SlideshowPlayer.swift). Items are added from the menus that
// offer My Playlist, and stay once shown. The editor is My Playlist's (MyPlaylist.swift), with a time per photo.

extension Image {
    /// An SF Symbol, or the app's own "Slideshow" (the web's and Android's drawing).
    init(icon: String) { if icon == "Slideshow" { self.init(icon) } else { self.init(systemName: icon) } }
}

func itemsText(_ n: Int) -> String { n == 1 ? "1 item" : "\(n) items" }

@MainActor @Observable
final class Slideshows {
    @ObservationIgnored weak var app: AppModel?
    private(set) var list: [SlideshowSummary] = []
    /// What's being added, while it's asked where to.
    var adding: PlaylistTarget?
    var editing: Slideshow?
    var playing: Slideshow?
    /// The slideshow about to be deleted, once confirmed.
    var deleting: SlideshowSummary?
    @ObservationIgnored private var turn: Task<Void, Never>?

    /// The Slideshows screen is open, over the server's home screen.
    var shown = false

    func show() {
        shown = true
        if let client = app?.client { Task { await load(client) } }
    }

    func clear() { shown = false; list = []; adding = nil; editing = nil; playing = nil; deleting = nil }

    func load(_ client: ServerClient) async {
        let got: SlideshowList? = try? await client.get("/api/slideshows")
        if let got, app?.client === client { list = got.slideshows ?? [] }
    }

    /// Changes go one after another, each followed by the row.
    private func change(_ failed: String, _ request: @escaping (ServerClient) async throws -> Void) {
        guard let client = app?.client else { return }
        let before = turn
        turn = Task {
            await before?.value
            do { try await request(client) } catch {
                app?.handle(error)
                app?.notice = "\(failed): \(error.localizedDescription)"
            }
            await load(client)
        }
    }

    /// Adds to slideshow `id`, or to a new one called `name`.
    func add(_ target: PlaylistTarget, id: Int64? = nil, name: String? = nil) {
        let body = SlideshowAddition(id: id, name: name?.trimmingCharacters(in: .whitespaces), target)
        change("The slideshow couldn't be saved") { [weak self] client in
            let got: SlideshowAdded = try await client.callSnake("POST", "/api/slideshow", body: body)
            switch got.added ?? 0 {
            case 0: self?.app?.notice = "Already in \(got.name)"
            case 1: self?.app?.notice = "Added to \(got.name)"
            case let n: self?.app?.notice = "Added \(n) items to \(got.name)"
            }
        }
    }

    private func open(_ id: Int64, _ then: @escaping (Slideshow) -> Void) {
        guard let client = app?.client else { return }
        Task {
            await turn?.value
            do {
                let got: Slideshow = try await client.get("/api/slideshow", query: [("id", String(id))])
                if app?.client === client { then(got) }
            } catch {
                app?.handle(error)
                app?.notice = "The slideshow couldn't be loaded: \(error.localizedDescription)"
            }
        }
    }

    func play(_ id: Int64) {
        open(id) { [weak self] s in
            if (s.items ?? []).isEmpty { self?.app?.notice = "\(s.name) has nothing in it" } else {
                MusicPlayer.shared.pause()
                self?.playing = s
            }
        }
    }

    func edit(_ id: Int64) { open(id) { [weak self] in self?.editing = $0 } }

    /// The editor's: the items as they are now, shown at once and then saved.
    func setItems(_ items: [ContinueItem]) {
        guard let s = editing else { return }
        editing?.items = items
        change("\(s.name) couldn't be saved") { try await $0.send("PUT", "/api/slideshow", body: SlideshowChange.items(s.id, items)) }
    }

    func rename(_ name: String) {
        let name = name.trimmingCharacters(in: .whitespaces)
        guard let s = editing, !name.isEmpty else { return }
        editing?.name = name
        change("The name couldn't be saved") { try await $0.send("PUT", "/api/slideshow", body: SlideshowChange(id: s.id, name: name)) }
    }

    func delete(_ s: SlideshowSummary) {
        list.removeAll { $0.id == s.id }
        change("\(s.name) couldn't be deleted") { try await $0.execute("DELETE", "/api/slideshow", query: [("id", String(s.id))]) }
    }
}

/// A menu's Add to slideshow…
struct SlideshowMenuItem: View {
    @Environment(AppModel.self) private var model
    let target: PlaylistTarget
    var label = "Add to slideshow…"

    var body: some View {
        Button { model.slideshows.adding = target } label: { Label(label, image: "Slideshow") }
    }
}

/// Every slideshow as a card, opened by the home screen's tile after the Guide's.
struct SlideshowsScreen: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let shows = model.slideshows
        ScrollView {
            if shows.list.isEmpty {
                Text("No slideshows yet. Add photos, videos, songs and folders to one from their menus (press and hold them).")
                    .foregroundStyle(Palette.muted).padding(24).frame(maxWidth: .infinity, alignment: .leading)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 150), spacing: 12)], spacing: 14) {
                ForEach(shows.list) { SlideshowCard(show: $0) }
            }
            .padding(12)
        }
        .refreshable { if let client = model.client { await shows.load(client) } }
    }
}

struct SlideshowCard: View {
    @Environment(AppModel.self) private var model
    let show: SlideshowSummary

    var body: some View {
        Button { model.slideshows.play(show.id) } label: {
            VStack(alignment: .leading, spacing: 0) {
                collage
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .aspectRatio(16 / 9, contentMode: .fit)
                    .background(Palette.raised)
                    .clipShape(RoundedRectangle(cornerRadius: 8))
                    .overlay(alignment: .topTrailing) {
                        Menu { menuItems } label: {
                            Image(systemName: "ellipsis").rotationEffect(.degrees(90))
                                .font(.system(size: 11, weight: .bold)).foregroundStyle(.white)
                                .frame(width: 26, height: 26).background(.black.opacity(0.6), in: Circle())
                                .frame(width: 36, height: 36)
                        }
                        .accessibilityLabel("More")
                    }
                Text(show.name).font(.subheadline.weight(.medium)).lineLimit(1).padding(.top, 6)
                Text(itemsText(show.count ?? 0)).font(.caption2).foregroundStyle(Palette.muted)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .buttonStyle(.plain)
        .contextMenu { menuItems }
    }

    /// Its first items' pictures: one fills the card, two side by side, three one tall and two stacked, four 2×2.
    @ViewBuilder private var collage: some View {
        let p = Array((show.pictures ?? []).prefix(4))
        switch p.count {
        case 0: Image("Slideshow").resizable().scaledToFit().frame(width: 34).frame(maxWidth: .infinity, maxHeight: .infinity)
        case 1: picture(p[0])
        case 2: HStack(spacing: 2) { picture(p[0]); picture(p[1]) }
        case 3: HStack(spacing: 2) { picture(p[0]); VStack(spacing: 2) { picture(p[1]); picture(p[2]) } }
        default: VStack(spacing: 2) { HStack(spacing: 2) { picture(p[0]); picture(p[1]) }; HStack(spacing: 2) { picture(p[2]); picture(p[3]) } }
        }
    }

    private func picture(_ url: String) -> some View {
        Color.clear.overlay { RemoteImage(relative: url) }.clipped()
    }

    @ViewBuilder private var menuItems: some View {
        Button { model.slideshows.play(show.id) } label: { Label("Play", systemImage: "play.fill") }
        Button { model.slideshows.edit(show.id) } label: { Label("Edit", systemImage: "pencil") }
        Button(role: .destructive) { model.slideshows.deleting = show } label: { Label("Delete", systemImage: "trash") }
    }
}

/// Asks which slideshow what's being added goes in, or makes a new one of it.
struct AddToSlideshowSheet: View {
    @Environment(AppModel.self) private var model
    @State private var name = ""

    var body: some View {
        let shows = model.slideshows
        NavigationStack {
            List {
                Section("New slideshow") {
                    HStack {
                        TextField("Name", text: $name)
                        Button("Create") { add(name: name) }.disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
                if !shows.list.isEmpty {
                    Section("Add to") {
                        ForEach(shows.list) { s in
                            Button { add(id: s.id) } label: {
                                VStack(alignment: .leading) {
                                    Text(s.name).foregroundStyle(Palette.text)
                                    Text(itemsText(s.count ?? 0)).font(.caption).foregroundStyle(Palette.muted)
                                }
                            }
                        }
                    }
                }
            }
            // a folder's name is a new slideshow's to start from
            .onAppear { if name.isEmpty, let dir = shows.adding?.dir { name = dir.split(separator: "/").last.map(String.init) ?? "" } }
            .navigationTitle("Add to slideshow")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { shows.adding = nil } } }
        }
        .presentationDetents([.medium, .large])
    }

    private func add(id: Int64? = nil, name: String? = nil) {
        if let target = model.slideshows.adding { model.slideshows.add(target, id: id, name: name) }
        model.slideshows.adding = nil
    }
}

extension View {
    /// Shows AddToSlideshowSheet when a menu here asks for it; `active`: this is the screen on top.
    func addsToSlideshows(_ model: AppModel, active: Bool = true) -> some View {
        sheet(isPresented: Binding(get: { active && model.slideshows.adding != nil }, set: { if !$0 { model.slideshows.adding = nil } })) {
            AddToSlideshowSheet().environment(model)
        }
    }
}
