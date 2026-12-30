import SwiftUI

// My Playlist: the account's own list of videos and songs, a row below Continue Watching on the home screen.
// Its state and requests are AppModel's; this has the menu entries that add to it and its editor.

/// A menu's Add to My Playlist, or Remove from it for a file that's on it, and Add to slideshow.
struct PlaylistMenuItem: View {
    @Environment(AppModel.self) private var model
    let path: String

    var body: some View {
        if model.playlistPaths.contains(path) {
            Button { model.removeFromPlaylist([path]) } label: { Label("Remove from My Playlist", systemImage: "text.badge.minus") }
        } else {
            Button { model.addToPlaylist(.files([path])) } label: { Label("Add to My Playlist", systemImage: "text.badge.plus") }
        }
        SlideshowMenuItem(target: .files([path]))
    }
}

/// A menu's Add to My Playlist and Add to slideshow for a title, a season, an album, a folder or several files.
struct PlaylistTargetMenuItem: View {
    @Environment(AppModel.self) private var model
    let target: PlaylistTarget
    /// "Season 1", where a menu has more than one thing to add.
    var what: String?

    var body: some View {
        Button { model.addToPlaylist(target) } label: { Label(what.map { "Add \($0) to My Playlist" } ?? "Add to My Playlist", systemImage: "text.badge.plus") }
        SlideshowMenuItem(target: target, label: what.map { "Add \($0) to a slideshow…" } ?? "Add to slideshow…")
    }
}

/// A file row's button: a menu that puts it on My Playlist or takes it off, or adds it to a slideshow.
struct PlaylistButton: View {
    @Environment(AppModel.self) private var model
    let path: String

    var body: some View {
        let on = model.playlistPaths.contains(path)
        Menu { PlaylistMenuItem(path: path) } label: {
            Image(systemName: on ? "text.badge.minus" : "text.badge.plus").font(.system(size: 20)).frame(width: 44, height: 44)
        }
        .accessibilityLabel("My Playlist and slideshows")
    }
}

/// An entry's picture: the episode's still, the backdrop or the thumbnail; a song's cover, whole.
struct EntryPicture: View {
    let item: ContinueItem

    var body: some View {
        ZStack {
            Palette.raised
            Image(systemName: item.track != nil ? "music.note" : item.isPhoto ? "photo" : "film").font(.system(size: 28))
            if let track = item.track {
                if track.cover != nil { MusicCover(cover: track.cover) }
            } else {
                RemoteImage(relative: item.metadata?.still ?? item.metadata?.backdrop ?? item.thumbnailUrl)
            }
        }
    }
}

/// The whole playlist, or a slideshow: drag an entry by its handle to move it, or take it off; a slideshow has a name
/// and its photos' times to change too. Each change is saved at once.
struct PlaylistEditor: View {
    @Environment(AppModel.self) private var model
    @State private var clearing = false
    @State private var naming = false
    @State private var name = ""
    @State private var timing: ContinueItem?
    @State private var seconds = ""

    private func set(_ items: [ContinueItem]) {
        if model.slideshows.editing != nil { model.slideshows.setItems(items) } else { model.orderPlaylist(items) }
    }

    private func close() { model.playlistEditing = nil; model.slideshows.editing = nil }

    private func note(_ show: Slideshow?, _ n: Int) -> String {
        guard show != nil else {
            return n == 0 ? "Nothing on it. Add videos, shows, songs and albums from their menus."
                : "\(itemsText(n)), played in this order. Each leaves the list once it's finished."
        }
        return n == 0 ? "Nothing in it. Add photos, videos and songs from their menus."
            : "\(itemsText(n)), shown in this order. Tap a photo's time to change it."
    }

    var body: some View {
        let show = model.slideshows.editing
        let items = show.map { $0.items ?? [] } ?? model.playlistEditing ?? []
        let usual = show?.defaultSeconds ?? 0
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text(show?.name ?? "My Playlist").font(.title2).lineLimit(1)
                if let show { IconButton(system: "pencil", label: "Rename") { name = show.name; naming = true } }
                Spacer()
                if !items.isEmpty { Button("Remove all") { clearing = true }.foregroundStyle(Palette.accent) }
                IconButton(system: "xmark", label: "Close") { close() }
            }
            .padding(.leading, 16).padding(.trailing, 4)
            Text(note(show, items.count))
                .font(.caption).foregroundStyle(Palette.muted).padding(.horizontal, 16)
            List {
                ForEach(items, id: \.path) { item in
                    let (title, subtitle) = item.titleLines
                    HStack(spacing: 12) {
                        EntryPicture(item: item).frame(width: 84, height: 47.25).clipShape(RoundedRectangle(cornerRadius: 4))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(title).font(.body).lineLimit(1)
                            if let subtitle { Text(subtitle).font(.caption).foregroundStyle(Palette.muted).lineLimit(1) }
                        }
                        if show != nil, item.isPhoto {
                            Spacer(minLength: 4)
                            Button("\((item.seconds ?? 0) > 0 ? item.seconds! : usual) s") {
                                seconds = (item.seconds ?? 0) > 0 ? "\(item.seconds!)" : ""
                                timing = item
                            }
                            .buttonStyle(.borderless).foregroundStyle(Palette.accent)
                            .accessibilityLabel("Time of \(item.name)")
                        }
                    }
                    .listRowBackground(Color.clear)
                }
                .onMove { from, to in
                    var moved = items
                    moved.move(fromOffsets: from, toOffset: to)
                    set(moved)
                }
                .onDelete { gone in
                    if show == nil { model.removeFromPlaylist(gone.map { items[$0].path }) } else {
                        var left = items
                        left.remove(atOffsets: gone)
                        set(left)
                    }
                }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .environment(\.editMode, .constant(.active)) // the handles and the delete buttons, always
        }
        .padding(.top, 12)
        .foregroundStyle(Palette.text)
        .presentationBackground(Palette.background)
        .confirmationDialog("Remove everything from \(show?.name ?? "My Playlist")?", isPresented: $clearing, titleVisibility: .visible) {
            Button("Remove all", role: .destructive) { if show == nil { model.clearPlaylist() } else { set([]) } }
            Button("Cancel", role: .cancel) {}
        }
        .alert("Rename slideshow", isPresented: $naming) {
            TextField("Name", text: $name)
            Button("Cancel", role: .cancel) {}
            Button("Save") { model.slideshows.rename(name) }
        }
        .alert("Show this photo for", isPresented: Binding(get: { timing != nil }, set: { if !$0 { timing = nil } }), presenting: timing) { photo in
            TextField("\(usual)", text: $seconds).keyboardType(.numberPad)
            Button("Cancel", role: .cancel) {}
            Button("Save") {
                set(items.map { var i = $0; if i.path == photo.path { i.seconds = min(max(Int(seconds) ?? 0, 0), 3600) }; return i })
            }
        } message: { _ in Text("In seconds. Empty: the default, \(usual) seconds.") }
    }
}

/// The app's short notices ("Added to My Playlist"), shown for a few seconds.
struct NoticeToast: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        Group {
            if let text = model.notice {
                Text(text).font(.subheadline).foregroundStyle(Palette.text).multilineTextAlignment(.center)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(Palette.raised, in: Capsule())
                    .background(Palette.background, in: Capsule())
                    .padding(.horizontal, 24).padding(.bottom, 80)
                    .transition(.opacity)
            }
        }
        .allowsHitTesting(false)
        .task(id: model.notice) {
            guard model.notice != nil else { return }
            try? await Task.sleep(for: .seconds(3))
            if !Task.isCancelled { model.notice = nil }
        }
    }
}
