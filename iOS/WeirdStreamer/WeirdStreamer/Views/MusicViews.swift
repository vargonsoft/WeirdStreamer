import SwiftUI

// A music library's Library view (docs/MUSIC.md, Clients; Android's PhoneMusic.kt): the views as tabs (Albums,
// Artists, Genres, Songs, Playlists), album, artist, genre and playlist pages over them, and each album's and
// track's menu (a long press, or its ⋮): Play next, Add to queue, Add to playlist, Go to album or artist, and
// Fix match for admins.

/// A square cover (or a placeholder symbol), from a server-relative cover URL at `size`.
struct MusicCover: View {
    let cover: String?
    var size = 300
    var placeholder = "square.stack"
    var round = false

    var body: some View {
        ZStack {
            Palette.raised
            Image(systemName: placeholder).font(.system(size: 26)).foregroundStyle(Palette.muted)
            RemoteImage(relative: cover.map { sizedCover($0, size) }) // a download's own, as it is
        }
        .aspectRatio(1, contentMode: .fit)
        .clipShape(round ? AnyShape(Circle()) : AnyShape(RoundedRectangle(cornerRadius: 6)))
    }
}

/// A picture from elsewhere (the Cover Art Archive's), fetched without the server's sign-in.
struct WebImage: View {
    let url: String?
    var body: some View {
        AsyncImage(url: url.flatMap(URL.init(string:))) { phase in
            if let image = phase.image { image.resizable().scaledToFill() } else { Color.clear }
        }
    }
}

struct MusicScreen: View {
    @Environment(AppModel.self) private var model
    let music: MusicBrowser

    var body: some View {
        // The view and every open page stay drawn, all but the top one hidden, so each keeps its scroll and
        // Back returns to where it was (Android's SaveableStateProvider and the TV's TvMusicMemory)
        ZStack {
            VStack(spacing: 0) {
                MusicTabs(music: music)
                switch music.tab {
                case .albums: MusicAlbumsView(music: music)
                case .artists: MusicArtistsView(music: music)
                case .genres: MusicGenresView(music: music)
                case .songs: MusicSongsView(music: music)
                case .playlists: MusicPlaylistsView(music: music)
                }
            }
            .shown(music.page == nil)
            ForEach(music.pages) { page in
                Group {
                    switch page.kind {
                    case .album: MusicAlbumPageView(music: music, page: page)
                    case .artist: MusicArtistPageView(music: music, page: page)
                    case .genre: MusicAlbumGrid(music: music, albums: page.genreAlbums)
                    case .playlist: MusicPlaylistPageView(music: music, page: page)
                    }
                }
                .shown(page === music.page)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .overlay(alignment: .bottom) { MusicToast(music: music) }
        .modifier(MusicDownloadChoice(music: music))
        .sheet(item: Binding(get: { music.fixing }, set: { music.fixing = $0 })) { album in
            MusicFixSheet(fix: MusicFix(client: music.client, lib: music.lib, album: album) { id in music.matchChanged(id) })
        }
        .sheet(isPresented: Binding(get: { music.adding != nil }, set: { if !$0 { music.adding = nil } })) {
            AddToPlaylistSheet(client: music.client, tracks: music.adding ?? []) { message in
                music.notice = message
                music.load(.playlists)
            }
        }
    }
}

private extension View {
    /// Drawn and usable, or kept (with its scroll) but hidden and out of reach of taps and VoiceOver.
    func shown(_ on: Bool) -> some View {
        opacity(on ? 1 : 0).allowsHitTesting(on).accessibilityHidden(!on)
    }
}

/// The browser's notices ("Added to the queue") and errors, shown for a few seconds.
private struct MusicToast: View {
    let music: MusicBrowser

    var body: some View {
        let text = music.notice ?? music.error
        Group {
            if let text {
                Text(text).font(.subheadline)
                    .foregroundStyle(music.notice == nil ? Palette.error : Palette.text)
                    .padding(.horizontal, 16).padding(.vertical, 10)
                    .background(Palette.raised, in: Capsule())
                    .padding(.bottom, 16)
                    .transition(.opacity)
            }
        }
        .task(id: text) {
            guard text != nil else { return }
            try? await Task.sleep(for: .seconds(3))
            music.notice = nil
            music.error = nil
        }
    }
}

private struct MusicTabs: View {
    let music: MusicBrowser

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(MusicTab.allCases) { t in
                    Button(t.label) { music.selectTab(t) }
                        .font(.subheadline.weight(.medium))
                        .padding(.horizontal, 14).padding(.vertical, 8)
                        .foregroundStyle(music.tab == t ? Palette.buttonLabel : Palette.text)
                        .background(music.tab == t ? Palette.button : Palette.raised, in: Capsule())
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 10)
        }
    }
}

private struct Loading: View {
    var body: some View { ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity) }
}

private struct ShuffleLabel: View {
    var body: some View { Label("Shuffle", systemImage: "shuffle") }
}

/// A sort menu: the choices, the one in use checked.
private struct SortMenu: View {
    let choices: [(String, String)]
    let current: String
    let pick: (String) -> Void

    var body: some View {
        Menu {
            ForEach(choices, id: \.0) { c in
                Button { pick(c.0) } label: {
                    if c.0 == current { Label(c.1, systemImage: "checkmark") } else { Text(c.1) }
                }
            }
        } label: {
            Label(choices.first { $0.0 == current }?.1 ?? "Sort", systemImage: "arrow.up.arrow.down").font(.subheadline)
        }
        .foregroundStyle(Palette.text)
    }
}

// MARK: Albums

private let albumColumns = [GridItem(.adaptive(minimum: 132), spacing: 12)]

private struct MusicAlbumsView: View {
    let music: MusicBrowser
    var body: some View {
        MusicAlbumGrid(music: music, albums: music.albums) {
            HStack {
                Button { music.shuffleFrom() } label: { ShuffleLabel() }.buttonStyle(PhoneButtonStyle())
                Spacer()
                SortMenu(choices: albumSorts, current: music.albumSort) { music.sortAlbums($0) }
            }
        }
    }
}

/// Albums in a grid, under an optional header.
struct MusicAlbumGrid<Header: View>: View {
    let music: MusicBrowser
    let albums: [MusicAlbum]?
    @ViewBuilder var header: Header

    var body: some View {
        if let albums {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    header
                    if albums.isEmpty { PhoneMessage(text: "No albums here.") }
                    LazyVGrid(columns: albumColumns, spacing: 14) {
                        ForEach(albums) { a in MusicAlbumTile(music: music, album: a) }
                    }
                }
                .padding(12)
            }
            .refreshable { music.load() }
        } else {
            Loading()
        }
    }
}

extension MusicAlbumGrid where Header == EmptyView {
    init(music: MusicBrowser, albums: [MusicAlbum]?) {
        self.init(music: music, albums: albums) { EmptyView() }
    }
}

struct MusicAlbumTile: View {
    let music: MusicBrowser
    let album: MusicAlbum
    var subtitle: String? = nil

    var body: some View {
        Button { music.openAlbum(album.id) } label: {
            VStack(alignment: .leading, spacing: 4) {
                MusicCover(cover: album.cover)
                Text(album.title).font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.leading)
                Text(subtitle ?? album.artist).font(.caption).foregroundStyle(Palette.muted).lineLimit(1)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .contextMenu { MusicAlbumMenu(music: music, album: album) }
    }
}

/// An album's menu: play, shuffle, queue, add to a playlist, its artist, and Fix match for admins.
struct MusicAlbumMenu: View {
    let music: MusicBrowser
    let album: MusicAlbum

    var body: some View {
        Button { music.withAlbumTracks(album) { music.play($0) } } label: { Label("Play", systemImage: "play.fill") }
        Button { music.withAlbumTracks(album) { music.shuffle($0) } } label: { ShuffleLabel() }
        Button { music.withAlbumTracks(album) { music.playNext($0) } } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
        Button { music.withAlbumTracks(album) { music.addToQueue($0) } } label: { Label("Add to queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
        Button { music.withAlbumTracks(album) { music.adding = $0 } } label: { Label("Add to playlist", systemImage: "text.badge.plus") }
        PlaylistTargetMenuItem(target: PlaylistTarget(library: music.lib, album: album.id))
        Button { music.askDownload(album) } label: { Label("Download", systemImage: "arrow.down.circle") }
        if !album.artistId.isEmpty {
            Button { music.openArtist(album.artistId) } label: { Label("Go to artist", systemImage: "person") }
        }
        if music.admin {
            Button { music.fixing = album } label: { Label("Fix match", systemImage: "pencil") }
        }
    }
}

// MARK: Artists and genres

private struct MusicArtistsView: View {
    let music: MusicBrowser
    var body: some View {
        if let artists = music.artists {
            ScrollView {
                if artists.isEmpty { PhoneMessage(text: "No artists here.") }
                LazyVGrid(columns: [GridItem(.adaptive(minimum: 110), spacing: 12)], spacing: 14) {
                    ForEach(artists) { a in
                        Button { music.openArtist(a.id) } label: {
                            VStack(spacing: 4) {
                                MusicCover(cover: a.cover, placeholder: "person.fill", round: true)
                                Text(a.name).font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.center)
                                Text(albumCount(a.albumCount)).font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            Button { music.shuffleFrom("artist", id: a.id) } label: { ShuffleLabel() }
                        }
                    }
                }
                .padding(12)
            }
            .refreshable { music.load() }
        } else {
            Loading()
        }
    }
}

private func albumCount(_ n: Int) -> String { "\(n) album\(n == 1 ? "" : "s")" }

private struct MusicGenresView: View {
    let music: MusicBrowser
    var body: some View {
        if let genres = music.genres {
            ScrollView {
                if genres.isEmpty { PhoneMessage(text: "No genres here.") }
                LazyVGrid(columns: albumColumns, spacing: 14) {
                    ForEach(genres) { g in
                        Button { music.openGenre(g) } label: {
                            VStack(alignment: .leading, spacing: 4) {
                                MusicCover(cover: g.cover, placeholder: "guitars")
                                Text(g.name).font(.subheadline.weight(.medium)).lineLimit(1)
                                Text(albumCount(g.albumCount)).font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                        .buttonStyle(.plain)
                        .contextMenu {
                            Button { music.shuffleFrom("genre", id: g.id) } label: { ShuffleLabel() }
                        }
                    }
                }
                .padding(12)
            }
            .refreshable { music.load() }
        } else {
            Loading()
        }
    }
}

// MARK: Songs

private struct MusicSongsView: View {
    let music: MusicBrowser
    var body: some View {
        if let songs = music.songs {
            ScrollView {
                LazyVStack(spacing: 0) {
                    HStack {
                        Button { music.shuffle(songs) } label: { ShuffleLabel() }.buttonStyle(PhoneButtonStyle()).disabled(songs.isEmpty)
                        Spacer()
                        SortMenu(choices: songSorts, current: music.songSort) { music.sortSongs($0) }
                    }
                    .padding(12)
                    if songs.isEmpty { PhoneMessage(text: "No songs here.") }
                    ForEach(Array(songs.enumerated()), id: \.offset) { i, t in
                        MusicTrackRow(music: music, track: t, cover: true) { music.play(songs, start: i) }
                    }
                    if music.songsTotal > songs.count {
                        Text("The first \(songs.count) of \(music.songsTotal) songs").font(.caption).foregroundStyle(Palette.muted).padding()
                    }
                }
            }
            .refreshable { music.load() }
        } else {
            Loading()
        }
    }
}

/// A track: its number (or cover), title, artist and length, the one playing marked. Its menu has Play next,
/// Add to queue, Add to playlist, Go to album, and `extra` items (a playlist's Move and Remove).
struct MusicTrackRow<Extra: View>: View {
    let music: MusicBrowser
    let track: MusicTrack
    var number: String? = nil
    var cover = false
    var showArtist = true
    @ViewBuilder var extra: Extra
    let onTap: () -> Void

    var body: some View {
        let playing = MusicPlayer.shared.current?.track.path == track.path
        HStack(spacing: 12) {
            Group {
                if cover {
                    MusicCover(cover: track.cover, placeholder: "music.note").frame(width: 44, height: 44)
                } else if playing {
                    Image(systemName: "speaker.wave.2.fill").foregroundStyle(Palette.accent)
                } else {
                    Text(number ?? "").font(.subheadline).foregroundStyle(Palette.muted)
                }
            }
            .frame(width: cover ? 44 : 28)
            VStack(alignment: .leading, spacing: 2) {
                Text(track.title).font(.body.weight(playing ? .semibold : .regular)).lineLimit(1)
                    .foregroundStyle(track.isMissing ? Palette.muted : playing ? Palette.accent : Palette.text)
                let sub = [showArtist ? track.artist : "", cover ? track.album : "", track.isMissing ? "Not found" : ""]
                    .filter { !$0.isEmpty }.joined(separator: " · ")
                if !sub.isEmpty { Text(sub).font(.caption).foregroundStyle(Palette.muted).lineLimit(1) }
            }
            Spacer(minLength: 4)
            MusicDownloadedMark(client: music.client, path: track.path)
            if track.duration > 0 { Text(musicTime(track.duration)).font(.caption).foregroundStyle(Palette.muted) }
            Menu { items } label: {
                Image(systemName: "ellipsis").rotationEffect(.degrees(90)).frame(width: 36, height: 40).contentShape(Rectangle())
            }
            .foregroundStyle(Palette.text)
        }
        .padding(.leading, 12).padding(.vertical, 6)
        .contentShape(Rectangle())
        .onTapGesture { if !track.isMissing { onTap() } }
        .contextMenu { items }
    }

    @ViewBuilder private var items: some View {
        if !track.isMissing {
            Button { music.playNext([track]) } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
            Button { music.addToQueue([track]) } label: { Label("Add to queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
            Button { music.adding = [track] } label: { Label("Add to playlist", systemImage: "text.badge.plus") }
            PlaylistMenuItem(path: track.path)
            if !track.albumId.isEmpty, music.page?.kind != .album(track.albumId), track.libraryId == nil || track.libraryId == music.lib {
                Button { music.openAlbum(track.albumId) } label: { Label("Go to album", systemImage: "square.stack") }
            }
        }
        extra
    }
}

extension MusicTrackRow where Extra == EmptyView {
    init(music: MusicBrowser, track: MusicTrack, number: String? = nil, cover: Bool = false, showArtist: Bool = true,
         onTap: @escaping () -> Void) {
        self.init(music: music, track: track, number: number, cover: cover, showArtist: showArtist, extra: { EmptyView() }, onTap: onTap)
    }
}

// MARK: Playlists

private struct MusicPlaylistsView: View {
    let music: MusicBrowser
    @State private var creating = false
    @State private var name = ""

    var body: some View {
        if let playlists = music.playlists {
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    Button { name = ""; creating = true } label: { Label("New playlist", systemImage: "plus") }
                        .buttonStyle(PhoneButtonStyle())
                    if playlists.isEmpty { PhoneMessage(text: "No playlists yet. Create one here, or use Add to playlist in a song or album menu.") }
                    LazyVGrid(columns: albumColumns, spacing: 14) {
                        ForEach(playlists) { p in
                            Button { music.openPlaylist(p.id) } label: {
                                VStack(alignment: .leading, spacing: 4) {
                                    ZStack {
                                        Palette.raised
                                        Image(systemName: "music.note.list").font(.system(size: 26)).foregroundStyle(Palette.muted)
                                        Collage(posters: (p.covers ?? []).map { $0 + "&size=300" })
                                    }
                                    .aspectRatio(1, contentMode: .fit)
                                    .clipShape(RoundedRectangle(cornerRadius: 6))
                                    Text(p.name).font(.subheadline.weight(.medium)).lineLimit(2).multilineTextAlignment(.leading)
                                    Text(musicLength(p.trackCount, p.duration)).font(.caption).foregroundStyle(Palette.muted)
                                }
                                .frame(maxWidth: .infinity, alignment: .leading)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
                .padding(12)
            }
            .refreshable { music.load() }
            .alert("New playlist", isPresented: $creating) {
                TextField("Name", text: $name)
                Button("Cancel", role: .cancel) {}
                Button("Make") { if !name.trimmingCharacters(in: .whitespaces).isEmpty { music.createPlaylist(name, open: true) } }
            }
        } else {
            Loading()
        }
    }
}

// MARK: Pages

private struct MusicAlbumPageView: View {
    let music: MusicBrowser
    let page: MusicPage

    var body: some View {
        if let data = page.album {
            let album = data.album
            let tracks = data.tracks ?? []
            let discs = Set(tracks.map { $0.disc ?? 0 }).count > 1
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    HStack(alignment: .top, spacing: 16) {
                        MusicCover(cover: album.cover, size: 600).frame(width: 150)
                        VStack(alignment: .leading, spacing: 4) {
                            Text(album.title).font(.title3.weight(.semibold)).lineLimit(3)
                            Button(album.artist) { if !album.artistId.isEmpty { music.openArtist(album.artistId) } }
                                .font(.subheadline.weight(.medium)).foregroundStyle(Palette.accent)
                            let line = [album.yearText, album.genres?.first ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
                            if !line.isEmpty { Text(line).font(.caption).foregroundStyle(Palette.muted) }
                            Text(musicLength(tracks.count, album.duration)).font(.caption).foregroundStyle(Palette.muted)
                            if let format = tracks.first?.format, !format.isEmpty {
                                Text(format).font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                    }
                    .padding(12)
                    HStack(spacing: 8) {
                        Button { music.play(tracks) } label: { Label("Play", systemImage: "play.fill") }
                            .buttonStyle(PhoneButtonStyle()).disabled(tracks.isEmpty)
                        Button { music.shuffle(tracks) } label: { ShuffleLabel() }
                            .buttonStyle(PhoneSecondaryButtonStyle()).disabled(tracks.isEmpty)
                        Spacer()
                        Button { music.adding = tracks } label: { Image(systemName: "text.badge.plus").font(.system(size: 20)) }
                            .foregroundStyle(Palette.text).accessibilityLabel("Add to playlist")
                        MusicDownloadButton(music: music, group: music.albumGroup(album)) { music.askDownload(album, tracks: tracks) }
                        Menu {
                            Button { music.playNext(tracks) } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                            Button { music.addToQueue(tracks) } label: { Label("Add to queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                            PlaylistTargetMenuItem(target: .files(tracks.filter { !$0.isMissing }.map(\.path)))
                            if music.admin {
                                Button { music.fixing = album } label: { Label("Fix match", systemImage: "pencil") }
                            }
                        } label: {
                            Image(systemName: "ellipsis").rotationEffect(.degrees(90)).font(.system(size: 20)).frame(width: 44, height: 44)
                        }
                        .foregroundStyle(Palette.text)
                    }
                    .padding(.horizontal, 12).padding(.bottom, 8)
                    ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                        if discs && (i == 0 || tracks[i - 1].disc != t.disc) {
                            Text("Disc \(t.disc ?? 0)").font(.subheadline.weight(.semibold)).padding(.leading, 12).padding(.top, 12).padding(.bottom, 4)
                        }
                        MusicTrackRow(music: music, track: t, number: (t.track ?? 0) > 0 ? String(t.track!) : "",
                                      showArtist: t.artist != album.artist) { music.play(tracks, start: i) }
                    }
                    let more = data.moreByArtist ?? []
                    if !more.isEmpty {
                        SectionHeader(text: "More by \(album.artist)").padding(.horizontal, 12).padding(.top, 16)
                        LazyVGrid(columns: albumColumns, spacing: 14) {
                            ForEach(more) { a in MusicAlbumTile(music: music, album: a, subtitle: a.yearText) }
                        }
                        .padding(12)
                    }
                }
            }
            .refreshable { music.reload(page) }
        } else {
            Loading()
        }
    }
}

private struct MusicArtistPageView: View {
    let music: MusicBrowser
    let page: MusicPage

    var body: some View {
        if let data = page.artist {
            let albums = data.albums ?? []
            let appears = data.appearsOn ?? []
            ScrollView {
                VStack(alignment: .leading, spacing: 12) {
                    HStack(spacing: 16) {
                        MusicCover(cover: data.artist.cover, placeholder: "person.fill", round: true).frame(width: 96)
                        VStack(alignment: .leading, spacing: 6) {
                            Text(data.artist.name).font(.title3.weight(.semibold))
                            Text(albumCount(albums.count)).font(.caption).foregroundStyle(Palette.muted)
                            if let credit = data.artist.photoCredit, !credit.isEmpty {
                                Text(credit).font(.caption2).foregroundStyle(Palette.muted)
                            }
                            HStack(spacing: 8) {
                                Button { music.shuffleFrom("artist", id: data.artist.id) } label: { ShuffleLabel() }.buttonStyle(PhoneButtonStyle())
                                MusicDownloadButton(music: music, group: music.artistGroup(data.artist)) { music.askDownload(data.artist) }
                            }
                        }
                    }
                    LazyVGrid(columns: albumColumns, spacing: 14) {
                        ForEach(albums) { a in MusicAlbumTile(music: music, album: a, subtitle: a.yearText) }
                    }
                    if !appears.isEmpty {
                        SectionHeader(text: "Appears on")
                        VStack(spacing: 0) {
                            ForEach(Array(appears.enumerated()), id: \.offset) { i, t in
                                MusicTrackRow(music: music, track: t, cover: true, showArtist: false) { music.play(appears, start: i) }
                            }
                        }
                    }
                }
                .padding(12)
            }
            .refreshable { music.reload(page) }
        } else {
            Loading()
        }
    }
}

private struct MusicPlaylistPageView: View {
    let music: MusicBrowser
    let page: MusicPage
    @State private var renaming = false
    @State private var deleting = false
    @State private var name = ""

    var body: some View {
        if let data = page.playlist {
            let tracks = data.tracks ?? []
            let id = data.playlist.id
            let playable = tracks.contains { !$0.isMissing }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    VStack(alignment: .leading, spacing: 4) {
                        Text(data.playlist.name).font(.title3.weight(.semibold))
                        if let d = data.playlist.description, !d.isEmpty { Text(d).font(.subheadline) }
                        Text(musicLength(tracks.count, data.playlist.duration)).font(.caption).foregroundStyle(Palette.muted)
                        HStack(spacing: 8) {
                            Button { music.play(tracks) } label: { Label("Play", systemImage: "play.fill") }
                                .buttonStyle(PhoneButtonStyle()).disabled(!playable)
                            Button { music.shuffle(tracks) } label: { ShuffleLabel() }
                                .buttonStyle(PhoneSecondaryButtonStyle()).disabled(!playable)
                            Spacer()
                            if playable {
                                MusicDownloadButton(music: music, group: music.playlistGroup(data.playlist)) { music.askDownload(data.playlist, tracks: tracks) }
                            }
                            Menu {
                                Button { music.playNext(tracks) } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                                Button { music.addToQueue(tracks) } label: { Label("Add to queue", systemImage: "text.line.last.and.arrowtriangle.forward") }
                                Button { name = data.playlist.name; renaming = true } label: { Label("Rename", systemImage: "pencil") }
                                Button(role: .destructive) { deleting = true } label: { Label("Delete playlist", systemImage: "trash") }
                            } label: {
                                Image(systemName: "ellipsis").rotationEffect(.degrees(90)).font(.system(size: 20)).frame(width: 44, height: 44)
                            }
                            .foregroundStyle(Palette.text)
                        }
                        .padding(.top, 8)
                    }
                    .padding(12)
                    if tracks.isEmpty { PhoneMessage(text: "No songs yet. Use Add to playlist in a song or album menu.") }
                    ForEach(Array(tracks.enumerated()), id: \.offset) { i, t in
                        MusicTrackRow(music: music, track: t, cover: true) {
                            if i > 0 {
                                Button { music.movePlaylistTrack(page, id, from: i, to: i - 1) } label: { Label("Move up", systemImage: "arrow.up") }
                            }
                            if i < tracks.count - 1 {
                                Button { music.movePlaylistTrack(page, id, from: i, to: i + 1) } label: { Label("Move down", systemImage: "arrow.down") }
                            }
                            Button(role: .destructive) { music.removeFromPlaylist(page, id, at: i) } label: {
                                Label("Remove from playlist", systemImage: "minus.circle")
                            }
                        } onTap: { music.play(tracks, start: i) }
                    }
                }
            }
            .refreshable { music.reload(page) }
            .alert("Rename playlist", isPresented: $renaming) {
                TextField("Name", text: $name)
                Button("Cancel", role: .cancel) {}
                Button("Save") { if !name.trimmingCharacters(in: .whitespaces).isEmpty { music.renamePlaylist(page, id, name: name) } }
            }
            .alert("Delete \(data.playlist.name)?", isPresented: $deleting) {
                Button("Cancel", role: .cancel) {}
                Button("Delete", role: .destructive) { music.deletePlaylist(page, id) }
            } message: {
                Text("The playlist is deleted. The songs stay in the library.")
            }
        } else {
            Loading()
        }
    }
}

// MARK: Add to playlist

/// The playlists to add tracks to, or a new one made of them (Android's PhoneAddToPlaylistDialog).
struct AddToPlaylistSheet: View {
    @Environment(\.dismiss) private var dismiss
    let client: ServerClient
    let tracks: [MusicTrack]
    let onDone: (String) -> Void
    @State private var playlists: [MusicPlaylist]?
    @State private var error: String?
    @State private var name = ""

    var body: some View {
        NavigationStack {
            List {
                Section("New playlist") {
                    HStack {
                        TextField("Name", text: $name)
                        Button("Make") { finish { await MusicPlaylists.create(client, name, tracks) } }
                            .disabled(name.trimmingCharacters(in: .whitespaces).isEmpty)
                    }
                }
                Section("Add to") {
                    if let error { Text(error).foregroundStyle(Palette.error) }
                    if playlists == nil && error == nil { ProgressView() }
                    ForEach(playlists ?? []) { p in
                        Button {
                            finish { await MusicPlaylists.add(client, p, tracks) }
                        } label: {
                            VStack(alignment: .leading) {
                                Text(p.name).foregroundStyle(Palette.text)
                                Text(musicLength(p.trackCount, p.duration)).font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                    }
                }
            }
            .navigationTitle(tracks.count == 1 ? "Add \(tracks[0].title)" : "Add \(tracks.count) songs")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        }
        .task {
            do { playlists = try await MusicPlaylists.list(client) } catch { self.error = error.localizedDescription }
        }
    }

    private func finish(_ change: @escaping () async -> String) {
        Task {
            let message = await change()
            onDone(message)
            dismiss()
        }
    }
}
