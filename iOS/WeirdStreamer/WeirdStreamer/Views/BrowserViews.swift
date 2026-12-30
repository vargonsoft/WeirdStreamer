import SwiftUI

/// A folder (or a server's libraries), as Android's PhoneFileBrowserScreen: Continue Watching and
/// Recently Added on top where they apply, then the folders and files as a list or a grid, with
/// an A–Z strip at the side.
struct FileBrowserScreen: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        // The home screen: typed libraries (TV Shows, Movies and Music) first, the Guide's and Slideshows tiles after them, then
        // the others from the next row (Android's HomeTiles; the web's renderMedia).
        let all = model.filteredEntries
        let home = model.listedPath.isEmpty
        let typed = home ? all.filter { !($0.libraryType ?? "").isEmpty }
            .sorted { $0.libraryOrder < $1.libraryOrder } : [] // as config.yml lists them
        let rest = home ? all.filter { !typed.contains($0) }.sorted { $0.libraryOrder < $1.libraryOrder } : all.filter { !typed.contains($0) }
        let guide = home && model.guideRow == ""
        let items = typed + rest
        let letters = alphabetIndex(items.map(\.name), groups: items.map { $0.isDirectory ? 0 : 1 })
        ScrollViewReader { proxy in
            HStack(spacing: 0) {
                ScrollView {
                    if model.isGridView {
                        VStack(spacing: 8) {
                            if model.hasTopRows { ContinueRows() }
                            if !typed.isEmpty || home {
                                LazyVGrid(columns: [GridItem(.adaptive(minimum: 120), spacing: 8)], spacing: 8) {
                                    ForEach(typed) { item in
                                        FileTile(item: item).id(item.path)
                                    }
                                    if guide { SectionTile(name: "Guide", icon: "play.tv") { model.openGuide("") } }
                                    if home { SectionTile(name: "Slideshows", icon: "Slideshow") { model.slideshows.show() } }
                                }
                            }
                            LazyVGrid(columns: [GridItem(.adaptive(minimum: 120), spacing: 8)], spacing: 8) {
                                ForEach(rest) { item in
                                    FileTile(item: item).id(item.path)
                                }
                            }
                        }
                        .padding(8)
                        .keepsScroll("folder:" + model.listedPath)
                    } else {
                        LazyVStack(spacing: 0) {
                            if model.hasTopRows {
                                ContinueRows().padding(.horizontal, 8).padding(.bottom, 8)
                            }
                            ForEach(typed) { item in
                                FileRow(item: item).id(item.path)
                            }
                            if guide { SectionRow(name: "Guide", icon: "play.tv") { model.openGuide("") } }
                            if home { SectionRow(name: "Slideshows", icon: "Slideshow") { model.slideshows.show() } }
                            ForEach(rest) { item in
                                FileRow(item: item).id(item.path)
                            }
                        }
                        .padding(.vertical, 8)
                        .keepsScroll("folder:" + model.listedPath)
                    }
                }
                .refreshable { model.loadPath(model.path, displayName: model.pathDisplayName) }
                .onAppear { scrollToJumped(proxy, items) }
                .onChange(of: model.isLoading) { scrollToJumped(proxy, items) }
                .onChange(of: model.folderScrollTo) { scrollToJumped(proxy, items) }
                if letters.count > 1 {
                    IndexBar(letters: letters) { entry in
                        withAnimation { proxy.scrollTo(items[entry.position].path, anchor: .top) }
                    }
                    .padding(.vertical, 8)
                }
            }
        }
    }
}

extension FileBrowserScreen {
    /// A Jump's video, once its folder is listed.
    func scrollToJumped(_ proxy: ScrollViewProxy, _ items: [FileEntry]) {
        guard let target = model.folderScrollTo, !model.isLoading, items.contains(where: { $0.path == target }) else { return }
        model.folderScrollTo = nil
        DispatchQueue.main.async { withAnimation { proxy.scrollTo(target, anchor: .center) } }
    }
}

/// A folder or file row (Android's PhoneFileRowItem): a 40-point thumbnail or icon with its
/// progress, the name, and "size, length · time left". Holding a video offers Play from start
/// and Mark watched.
struct FileRow: View {
    @Environment(AppModel.self) private var model
    let item: FileEntry

    var body: some View {
        Button { open(model, item) } label: {
            HStack(spacing: 16) {
                ZStack {
                    if item.isDirectory {
                        FolderPreview(url: item.thumbnailUrl, kind: item.libraryType)
                    } else {
                        Image(systemName: item.isImage ? "photo" : item.isPdf ? "doc.richtext" : item.isAudio ? "music.note" : "doc.text")
                            .font(.system(size: 20))
                            .foregroundStyle(Palette.text)
                    }
                    if !item.isDirectory {
                        RemoteImage(relative: item.thumbnailUrl).frame(width: 40, height: 40)
                            .clipShape(RoundedRectangle(cornerRadius: 4))
                    }
                    // Videos have filmstrip edges, telling them from photos in the same folder.
                    if item.isVideo { Filmstrip().clipShape(RoundedRectangle(cornerRadius: 4)) }
                    WatchProgressOverlay(fraction: item.playback?.fraction(fallbackDuration: item.duration) ?? 0,
                                         watched: item.playback?.watched == true, barHeight: 3, badgeSize: 14)
                }
                .frame(width: 40, height: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(item.shownName).font(.body).lineLimit(1)
                    if !item.byline.isEmpty {
                        Text(item.byline).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                    }
                    // A video's format, between its name and its size and length
                    if let format = item.format, !format.isEmpty {
                        Text(format).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
                    }
                    if !item.isDirectory {
                        Text(infoLine(item)).font(.subheadline).foregroundStyle(Palette.muted)
                    }
                }
                Spacer(minLength: 0)
                if item.isVideo {
                    DownloadButton(request: DownloadRequest(path: item.path, name: item.name, title: nil,
                                                            thumb: item.thumbnailUrl, size: item.size))
                }
            }
            .padding(.horizontal, 16).padding(.vertical, 8)
            .frame(minHeight: item.isDirectory ? 56 : 72)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu {
            if item.isVideo { VideoMenu(item: item) }
            if item.isVideo || item.isAudio { PlaylistMenuItem(path: item.path) }
            if item.isImage { SlideshowMenuItem(target: .files([item.path])) }
            // a folder's videos and songs (not a whole library's)
            if item.isDirectory && item.path.contains("/") { PlaylistTargetMenuItem(target: PlaylistTarget(dir: item.path)) }
            FixMatchMenuItem(item: item)
        }
    }
}

/// A folder or file tile (Android's PhoneFileTileItem): a square card with the thumbnail or icon,
/// the name, and size and length.
struct FileTile: View {
    @Environment(AppModel.self) private var model
    let item: FileEntry

    var body: some View {
        Button { open(model, item) } label: {
            VStack(spacing: 4) {
                ZStack {
                    if item.isDirectory {
                        FolderPreview(url: item.thumbnailUrl, kind: item.libraryType).padding(4)
                    } else {
                        Image(systemName: item.isAudio ? "music.note" : "doc.text")
                            .font(.system(size: 28))
                            .foregroundStyle(Palette.text)
                    }
                    if !item.isDirectory {
                        RemoteImage(relative: item.thumbnailUrl).clipShape(RoundedRectangle(cornerRadius: 8))
                    }
                    if item.isVideo { Filmstrip().clipShape(RoundedRectangle(cornerRadius: 8)) }
                    WatchProgressOverlay(fraction: item.playback?.fraction(fallbackDuration: item.duration) ?? 0,
                                         watched: item.playback?.watched == true, barHeight: 3, badgeSize: 18)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                Text(item.shownName).font(.caption.weight(.medium)).lineLimit(1)
                if !item.isDirectory {
                    Text(sizeAndLength(item)).font(.caption2).foregroundStyle(Palette.muted).lineLimit(1)
                }
            }
            .padding(8)
            .aspectRatio(1, contentMode: .fit)
            .background(Palette.raised.opacity(0.3), in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
        .contextMenu {
            if item.isVideo { VideoMenu(item: item) }
            if item.isVideo || item.isAudio { PlaylistMenuItem(path: item.path) }
            if item.isImage { SlideshowMenuItem(target: .files([item.path])) }
            // a folder's videos and songs (not a whole library's)
            if item.isDirectory && item.path.contains("/") { PlaylistTargetMenuItem(target: PlaylistTarget(dir: item.path)) }
            FixMatchMenuItem(item: item)
        }
    }
}

/// Holding a video: Play from start (when it has a place to resume), Mark watched or unwatched.
struct VideoMenu: View {
    @Environment(AppModel.self) private var model
    let item: FileEntry

    var body: some View {
        if (item.playback?.resumeAt ?? 0) > 0 {
            Button("Play from start") { model.playFromStart(item) }
        }
        let watched = item.playback?.watched == true
        Button(watched ? "Mark unwatched" : "Mark watched") { model.setWatched([item.path], !watched) }
    }
}

/// Holding a video, or a folder standing for one title: Fix match (admins).
struct FixMatchMenuItem: View {
    @Environment(AppModel.self) private var model
    let item: FileEntry

    var body: some View {
        if model.canFixMatches && (item.isVideo || (item.isDirectory && item.fixable)) {
            Button("Fix match") { model.openMatch(path: item.path, isDir: item.isDirectory, name: item.name) }
        }
    }
}

private func open(_ model: AppModel, _ item: FileEntry) {
    if item.isDirectory {
        model.openFolder(item.path, displayName: item.name)
    } else if item.isVideo {
        model.openVideo(item)
    } else if item.isImage {
        model.viewingImage = item
    } else if item.isPdf {
        model.viewingPdf = item
    } else if item.isAudio {
        model.playAudioFile(item)
    }
}

private func sizeAndLength(_ item: FileEntry) -> String {
    let size = formatFileSize(item.size)
    if let d = item.duration, d > 0 { return "\(size), \(clockText(d))" }
    return size
}

private func infoLine(_ item: FileEntry) -> String {
    let info = sizeAndLength(item)
    if let left = timeLeftText(item.playback, item.duration) { return "\(info) · \(left)" }
    return info
}

// MARK: Continue Watching and Recently Added

/// Continue Watching, then the Recently Added rows, then the Guide's button (nothing when there are none).
struct ContinueRows: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            VideoRow(heading: "Continue Watching", items: model.continueItems)
            if model.rowsPage == "" { VideoRow(heading: "My Playlist", items: model.playlistItems, playlist: true) }
            ForEach(model.newRows, id: \.heading) { row in
                VideoRow(heading: row.heading, items: row.items)
            }
            // A library's own Guide's row last, just above the folders (the home screen's is a tile)
            if let library = model.guideRow, !library.isEmpty {
                Button { model.openGuide(library) } label: { Label("Guide", systemImage: "tv") }
                    .buttonStyle(PhoneButtonStyle())
                    .padding(.top, 12).padding(.bottom, 4)
            }
        }
    }
}

struct VideoRow: View {
    @Environment(AppModel.self) private var model
    let heading: String
    let items: [ContinueItem]
    var playlist = false

    var body: some View {
        if !items.isEmpty {
            HStack(spacing: 16) {
                Text(heading).font(.headline)
                if playlist {
                    let count = model.playlistPaths.count
                    Button(count > items.count ? "Edit all \(count)" : "Edit") { model.editPlaylist() }
                        .font(.subheadline).foregroundStyle(Palette.accent)
                }
            }
            .padding(.top, 12).padding(.bottom, 8)
            .frame(maxWidth: .infinity, alignment: .leading)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(items, id: \.path) { ContinueCard(item: $0, playlist: playlist) }
                }
            }
        }
    }
}

/// A card: the still (or backdrop, or thumbnail) with its progress and a ⋮ for its menu, then the
/// title, subtitle and "23 min left" / "Added 2 days ago".
struct ContinueCard: View {
    @Environment(AppModel.self) private var model
    let item: ContinueItem
    var playlist = false

    private func play(fromStart: Bool = false) {
        if playlist { model.playPlaylistItem(item, fromStart: fromStart) } else { model.playContinue(item, fromStart: fromStart) }
    }

    var body: some View {
        let (title, subtitle) = item.titleLines
        Button { play() } label: {
            VStack(alignment: .leading, spacing: 0) {
                ZStack {
                    EntryPicture(item: item)
                    WatchProgressOverlay(fraction: item.playback?.fraction(fallbackDuration: item.duration) ?? 0,
                                         watched: item.playback?.watched == true)
                }
                .frame(width: 200, height: 112.5)
                .clipShape(RoundedRectangle(cornerRadius: 8))
                .overlay(alignment: .topTrailing) {
                    // ⋮: the same menu as holding the card
                    Menu { menuItems } label: {
                        Image(systemName: "ellipsis").rotationEffect(.degrees(90))
                            .font(.system(size: 11, weight: .bold)).foregroundStyle(.white)
                            .frame(width: 26, height: 26).background(.black.opacity(0.6), in: Circle())
                            .frame(width: 36, height: 36)
                    }
                    .accessibilityLabel("More")
                }
                Text(title).font(.subheadline.weight(.medium)).lineLimit(1).padding(.top, 6)
                if let subtitle {
                    Text(subtitle).font(.caption2).foregroundStyle(Palette.muted).lineLimit(1)
                }
                if let note = continueNote(item) {
                    Text(note).font(.caption2).foregroundStyle(Palette.muted)
                }
            }
            .frame(width: 200, alignment: .leading)
        }
        .buttonStyle(.plain)
        // Holding a card (Android's long press): play, Jump to the episode or movie, and Remove.
        .contextMenu { menuItems }
    }

    /// Play, Jump to the episode or movie, and Remove: the ⋮ menu's and holding the card's.
    @ViewBuilder private var menuItems: some View {
        let at = model.resumeSeconds(item.path, item.playback)
        if at > 0 {
            Button { play() } label: { Label("Resume from \(clockText(at))", systemImage: "play.fill") }
            Button { play(fromStart: true) } label: { Label("Play from start", systemImage: "arrow.counterclockwise") }
        } else {
            Button { play() } label: { Label("Play", systemImage: "play.fill") }
        }
        Button { model.jumpToContinue(item) } label: { Label(item.jumpLabel, systemImage: "list.bullet") }
        PlaylistMenuItem(path: item.path)
        if playlist {
            Button { model.editPlaylist() } label: { Label("Edit My Playlist", systemImage: "pencil") }
        } else if item.addedAt != nil {
            Button(role: .destructive) { model.removeFromNewAdditions(item) } label: {
                Label("Remove from Recently Added", systemImage: "xmark")
            }
        } else {
            Button(role: .destructive) { model.removeFromContinue(item) } label: {
                Label("Remove from Continue Watching", systemImage: "xmark")
            }
        }
    }
}

// MARK: The A–Z strip

struct IndexEntry: Hashable {
    let label: String
    let position: Int
}

private let articles = ["the ", "a ", "an "]

/// A name's letter for the strip ("#" for anything else); with `skipArticles`, "The Wire" is W.
func indexLabel(_ name: String, skipArticles: Bool = false) -> String? {
    var n = name.trimmingCharacters(in: .whitespaces)
    guard !n.isEmpty, n != ".." else { return nil }
    if skipArticles, let article = articles.first(where: { n.lowercased().hasPrefix($0) && n.count > $0.count }) {
        n = String(n.dropFirst(article.count)).trimmingCharacters(in: .whitespaces)
    }
    guard let c = n.first else { return nil }
    return c.isLetter ? String(c).uppercased() : "#"
}

/// The strip's entries: each letter's first item in each run, folders' letters then files'.
func alphabetIndex(_ names: [String], groups: [Int], skipArticles: Bool = false) -> [IndexEntry] {
    var result: [IndexEntry] = []
    var last: (String, Int)?
    for (i, name) in names.enumerated() {
        guard let label = indexLabel(name, skipArticles: skipArticles) else { continue }
        if last?.0 != label || last?.1 != groups[i] { result.append(IndexEntry(label: label, position: i)) }
        last = (label, groups[i])
    }
    return result
}

/// The letters down the right edge, like the contacts app's (Android's PhoneIndexBar): each in a
/// slot of at most 20 points from the top; tapping or dragging along it jumps there, with the
/// letter under the finger in gold.
struct IndexBar: View {
    let letters: [IndexEntry]
    let onSelect: (IndexEntry) -> Void

    @State private var touched: Int?

    var body: some View {
        GeometryReader { geo in
            let slot = min(20, (geo.size.height - 16) / CGFloat(max(letters.count, 1)))
            VStack(spacing: 0) {
                ForEach(Array(letters.enumerated()), id: \.offset) { i, entry in
                    Text(entry.label).font(.system(size: 11, weight: .semibold))
                        .foregroundStyle(i == touched ? Palette.onAccent : Palette.muted)
                        .frame(width: 20, height: slot)
                        .background(i == touched ? Palette.accent : .clear, in: Circle())
                }
            }
            .padding(.vertical, 8)
            .frame(width: 24, alignment: .top)
            .contentShape(Rectangle())
            .gesture(DragGesture(minimumDistance: 0)
                .onChanged { drag in
                    let i = min(max(Int((drag.location.y - 8) / max(slot, 1)), 0), letters.count - 1)
                    if i != touched {
                        touched = i
                        UISelectionFeedbackGenerator().selectionChanged()
                        onSelect(letters[i])
                    }
                }
                .onEnded { _ in touched = nil })
        }
        .frame(width: 24)
    }
}

/// The home screen's Guide or Slideshows: a tile like a library's folder, after the typed libraries (TV Shows, Movies and Music).
struct SectionTile: View {
    let name: String
    let icon: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: 4) {
                Image(icon: icon)
                    .resizable().scaledToFit()
                    .foregroundStyle(Palette.accent)
                    .padding(14)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                Text(name).font(.caption.weight(.medium)).lineLimit(1)
            }
            .padding(8)
            .aspectRatio(1, contentMode: .fit)
            .background(Palette.raised.opacity(0.3), in: RoundedRectangle(cornerRadius: 12))
        }
        .buttonStyle(.plain)
    }
}

/// The home screen's Guide or Slideshows in the list view: a row like a library's.
struct SectionRow: View {
    let name: String
    let icon: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 16) {
                Image(icon: icon).font(.system(size: 22)).foregroundStyle(Palette.accent)
                    .frame(width: 40, height: 40)
                Text(name).font(.body)
                Spacer()
            }
            .padding(.horizontal, 16).padding(.vertical, 10)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
    }
}
