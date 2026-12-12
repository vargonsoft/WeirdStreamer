import Foundation

/// A music library's views (Library view's tabs; Android's MusicTab).
enum MusicTab: String, CaseIterable, Identifiable {
    case albums, artists, genres, songs, playlists
    var id: String { rawValue }
    var label: String { rawValue.capitalized }
}

/// The album and song sorts the server offers.
let albumSorts = [("title", "Title"), ("artist", "Artist"), ("year", "Year"), ("added", "Recently added")]
let songSorts = [("title", "Title"), ("artist", "Artist"), ("album", "Album"), ("added", "Recently added"), ("plays", "Most played")]

/// A page opened over a view: an album, an artist, a genre's albums or a playlist, each loaded when opened.
@Observable
final class MusicPage: Identifiable {
    enum Kind: Equatable {
        case album(String)
        case artist(String)
        case genre(MusicGenre)
        case playlist(Int64)
    }

    let kind: Kind
    var album: MusicAlbumPage?
    var artist: MusicArtistPage?
    var genreAlbums: [MusicAlbum]?
    var playlist: MusicPlaylistPage?
    @ObservationIgnored let id = UUID()

    init(_ kind: Kind) { self.kind = kind }

    var title: String {
        switch kind {
        case .album: return album?.album.title ?? "Album"
        case .artist: return artist?.artist.name ?? "Artist"
        case .genre(let g): return g.name
        case .playlist: return playlist?.playlist.name ?? "Playlist"
        }
    }
}

/// A download being asked about: what it is, and how to list its songs.
struct MusicDownloadAsk {
    let group: MusicDownloadGroup
    let tracks: () async throws -> [MusicTrack]
}

/// A music library's browsing state (docs/MUSIC.md, Clients; Android's MusicBrowser): the view shown, its
/// lists, the pages opened over it, and the playlist changes. `admin` can fix matches.
@Observable
final class MusicBrowser {
    let client: ServerClient
    let lib: String
    let libraryName: String
    let admin: Bool

    private(set) var tab: MusicTab
    private(set) var albumSort: String
    private(set) var songSort: String
    private(set) var albums: [MusicAlbum]?
    private(set) var artists: [MusicArtist]?
    private(set) var genres: [MusicGenre]?
    private(set) var songs: [MusicTrack]?
    private(set) var songsTotal = 0
    private(set) var playlists: [MusicPlaylist]?
    /// The last load or change that failed.
    var error: String?
    /// A short message to show once ("Added to Road trip").
    var notice: String?
    /// The album whose match is being fixed (admins).
    var fixing: MusicAlbum?
    /// The tracks being added to a playlist (the Add to playlist sheet).
    var adding: [MusicTrack]?
    /// The download whose quality is being chosen (the sheet shows while it's set).
    var downloadAsk: MusicDownloadAsk?

    private(set) var pages: [MusicPage] = []
    var page: MusicPage? { pages.last }

    init(client: ServerClient, lib: String, libraryName: String, admin: Bool) {
        self.client = client
        self.lib = lib
        self.libraryName = libraryName
        self.admin = admin
        let d = UserDefaults.standard
        tab = MusicTab(rawValue: d.string(forKey: "music_tab_\(lib)") ?? "") ?? .albums
        albumSort = d.string(forKey: "music_album_sort") ?? "title" // Artists lists them by artist
        songSort = d.string(forKey: "music_song_sort") ?? "title"
        load(tab)
    }

    /// The bar's title: the page's, else the library's.
    var title: String { page?.title ?? libraryName }

    func selectTab(_ t: MusicTab) {
        tab = t
        pages = []
        UserDefaults.standard.set(t.rawValue, forKey: "music_tab_\(lib)")
        load(t)
    }

    func sortAlbums(_ sort: String) {
        albumSort = sort
        UserDefaults.standard.set(sort, forKey: "music_album_sort")
        albums = nil
        load(.albums)
    }

    func sortSongs(_ sort: String) {
        songSort = sort
        UserDefaults.standard.set(sort, forKey: "music_song_sort")
        songs = nil
        load(.songs)
    }

    /// Runs a request, keeping its error for the screen.
    private func attempt<T>(_ call: () async throws -> T) async -> T? {
        do {
            error = nil
            return try await call()
        } catch {
            self.error = error.localizedDescription
            return nil
        }
    }

    /// Loads a view's list (again).
    func load(_ t: MusicTab? = nil) {
        let client = client, lib = lib
        Task {
            switch t ?? tab {
            case .albums:
                let r: MusicAlbumList? = await attempt { try await client.get("/api/music/albums", query: [("lib", lib), ("sort", albumSort)]) }
                albums = r?.albums ?? []
            case .artists:
                let r: MusicArtistList? = await attempt { try await client.get("/api/music/artists", query: [("lib", lib)]) }
                artists = r?.artists ?? []
            case .genres:
                let r: MusicGenreList? = await attempt { try await client.get("/api/music/genres", query: [("lib", lib)]) }
                genres = r?.genres ?? []
            case .songs:
                let r: MusicTrackList? = await attempt {
                    try await client.get("/api/music/songs", query: [("lib", lib), ("sort", songSort), ("offset", "0"), ("limit", "2000")])
                }
                songs = r?.tracks ?? []
                songsTotal = r?.total ?? 0
            case .playlists:
                await loadPlaylists()
            }
        }
    }

    func loadPlaylists() async {
        let r: MusicPlaylistList? = await attempt { try await client.get("/api/music/playlists") }
        playlists = r?.playlists ?? []
    }

    // MARK: Pages

    private func open(_ p: MusicPage) {
        pages.append(p)
        reload(p)
    }

    func openAlbum(_ id: String) { open(MusicPage(.album(id))) }
    func openArtist(_ id: String) { open(MusicPage(.artist(id))) }
    func openGenre(_ g: MusicGenre) { open(MusicPage(.genre(g))) }
    func openPlaylist(_ id: Int64) { open(MusicPage(.playlist(id))) }

    /// An album's artist's page (now playing's Artist: a track knows its album, not its artist's ID).
    func openArtistOfAlbum(_ albumId: String) {
        Task {
            let r: MusicAlbumPage? = await attempt { try await client.get("/api/music/album", query: [("lib", lib), ("id", albumId)]) }
            if let id = r?.album.artistId, !id.isEmpty { openArtist(id) } else if error == nil { error = "No artist" }
        }
    }

    /// Closes the page on top; false when there's none.
    @discardableResult
    func back() -> Bool {
        guard !pages.isEmpty else { return false }
        pages.removeLast()
        return true
    }

    /// Closes every page (Go to album and artist open theirs over the view).
    func closePages() { pages = [] }

    func reload(_ p: MusicPage) {
        let client = client, lib = lib
        Task {
            switch p.kind {
            case .album(let id):
                p.album = await attempt { try await client.get("/api/music/album", query: [("lib", lib), ("id", id)]) }
            case .artist(let id):
                p.artist = await attempt { try await client.get("/api/music/artist", query: [("lib", lib), ("id", id)]) }
            case .genre(let g):
                let r: MusicAlbumList? = await attempt {
                    try await client.get("/api/music/albums", query: [("lib", lib), ("sort", "artist"), ("genre", g.id)])
                }
                p.genreAlbums = r?.albums ?? []
            case .playlist(let id):
                p.playlist = await attempt { try await client.get("/api/music/playlist", query: [("id", String(id))]) }
            }
        }
    }

    // MARK: Playing

    private var player: MusicPlayer { MusicPlayer.shared }

    func play(_ tracks: [MusicTrack], start: Int = 0) { player.play(client, library: lib, tracks, start: start) }
    func shuffle(_ tracks: [MusicTrack]) { player.shuffle(client, library: lib, tracks) }
    func playNext(_ tracks: [MusicTrack]) { player.playNext(client, library: lib, tracks); notice = "Playing next" }
    func addToQueue(_ tracks: [MusicTrack]) { player.addToQueue(client, library: lib, tracks); notice = "Added to the queue" }

    /// An album's tracks, then `then` with them (an album's menu: play, queue, add to a playlist).
    func withAlbumTracks(_ album: MusicAlbum, then: @escaping ([MusicTrack]) -> Void) {
        Task {
            let r: MusicAlbumPage? = await attempt { try await client.get("/api/music/album", query: [("lib", lib), ("id", album.id)]) }
            if let r { then(r.tracks ?? []) }
        }
    }

    /// Shuffles the library, an artist ("artist"), a genre ("genre") or an album: the server picks up to 200.
    func shuffleFrom(_ scope: String? = nil, id: String? = nil) {
        var query = [("lib", lib), ("count", "200")]
        if let scope { query.append(("scope", scope)) }
        if let id { query.append(("id", id)) }
        Task {
            let r: MusicTrackList? = await attempt { try await client.get("/api/music/shuffle", query: query) }
            let tracks = r?.tracks ?? []
            if !tracks.isEmpty { play(tracks) } else if error == nil { error = "Nothing to play" }
        }
    }

    // MARK: Downloads (MusicDownloads)

    private func group(_ id: String, _ kind: String, _ name: String, _ detail: String, _ library: String?, _ cover: String?) -> MusicDownloadGroup {
        let k = MusicDownloads.key(client)
        return MusicDownloadGroup(id: id, address: k.address, account: k.account, kind: kind, name: name, detail: detail, library: library, cover: cover)
    }

    func albumGroup(_ a: MusicAlbum) -> MusicDownloadGroup { group("album:\(lib):\(a.id)", "album", a.title, a.artist, lib, a.cover) }
    func artistGroup(_ a: MusicArtist) -> MusicDownloadGroup { group("artist:\(lib):\(a.id)", "artist", a.name, "Artist", lib, a.cover) }
    func playlistGroup(_ p: MusicPlaylist) -> MusicDownloadGroup {
        group("playlist:\(p.id)", "playlist", p.name, "Playlist", nil, p.covers?.first)
    }

    func askDownload(_ a: MusicAlbum, tracks: [MusicTrack]? = nil) {
        let client = client, lib = lib
        downloadAsk = MusicDownloadAsk(group: albumGroup(a)) {
            if let tracks { return tracks }
            let r: MusicAlbumPage = try await client.get("/api/music/album", query: [("lib", lib), ("id", a.id)])
            return r.tracks ?? []
        }
    }

    /// An artist's: every album's songs, album by album.
    func askDownload(_ a: MusicArtist) {
        let client = client, lib = lib
        downloadAsk = MusicDownloadAsk(group: artistGroup(a)) {
            let artist: MusicArtistPage = try await client.get("/api/music/artist", query: [("lib", lib), ("id", a.id)])
            var all: [MusicTrack] = []
            for album in artist.albums ?? [] {
                let page: MusicAlbumPage = try await client.get("/api/music/album", query: [("lib", lib), ("id", album.id)])
                all += page.tracks ?? []
            }
            return all
        }
    }

    func askDownload(_ p: MusicPlaylist, tracks: [MusicTrack]? = nil) {
        let client = client
        downloadAsk = MusicDownloadAsk(group: playlistGroup(p)) {
            if let tracks { return tracks }
            let r: MusicPlaylistPage = try await client.get("/api/music/playlist", query: [("id", String(p.id))])
            return r.tracks ?? []
        }
    }

    /// Downloads what `ask` names at `quality` ("original" or an AAC bitrate).
    func download(_ ask: MusicDownloadAsk, quality: String) {
        downloadAsk = nil
        MusicDownloads.shared.lastQuality = quality
        Task {
            guard let tracks = await attempt(ask.tracks) else { return }
            MusicDownloads.shared.add(ask.group, tracks: tracks, quality: quality, client: client)
            notice = "Downloading \(ask.group.name)"
        }
    }

    // MARK: Playlists

    func createPlaylist(_ name: String, tracks: [MusicTrack] = [], open: Bool = false) {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        Task {
            let r: PlaylistCreated? = await attempt {
                try await client.call("POST", "/api/music/playlists",
                                      body: PlaylistCreate(name: trimmed, paths: tracks.map { ServerClient.encodePath($0.path) }))
            }
            guard let r else { return }
            notice = tracks.isEmpty ? "Made \(trimmed)" : "Added to \(trimmed)"
            await loadPlaylists()
            if open { openPlaylist(r.id) }
        }
    }

    func addToPlaylist(_ playlist: MusicPlaylist, _ tracks: [MusicTrack]) {
        Task {
            let done: Void? = await attempt {
                try await client.send("PUT", "/api/music/playlists",
                                      body: PlaylistChange(id: playlist.id, add: tracks.map { ServerClient.encodePath($0.path) }))
            }
            guard done != nil else { return }
            notice = "Added to \(playlist.name)"
            await loadPlaylists()
            for p in pages where p.kind == .playlist(playlist.id) { reload(p) }
        }
    }

    func renamePlaylist(_ p: MusicPage, _ id: Int64, name: String) {
        changePlaylist(p, PlaylistChange(id: id, name: name.trimmingCharacters(in: .whitespaces)))
    }

    /// Keeps the tracks in `order` (positions in the playlist now): reorders and removes.
    func reorderPlaylist(_ p: MusicPage, _ id: Int64, _ order: [Int]) {
        changePlaylist(p, PlaylistChange(id: id, order: order))
    }

    func removeFromPlaylist(_ p: MusicPage, _ id: Int64, at i: Int) {
        let n = p.playlist?.tracks?.count ?? 0
        reorderPlaylist(p, id, (0..<n).filter { $0 != i })
    }

    func movePlaylistTrack(_ p: MusicPage, _ id: Int64, from: Int, to: Int) {
        let n = p.playlist?.tracks?.count ?? 0
        guard (0..<n).contains(from), (0..<n).contains(to) else { return }
        var order = Array(0..<n)
        order.insert(order.remove(at: from), at: to)
        reorderPlaylist(p, id, order)
    }

    private func changePlaylist(_ p: MusicPage, _ change: PlaylistChange) {
        Task {
            _ = await attempt { try await client.send("PUT", "/api/music/playlists", body: change) }
            reload(p)
            await loadPlaylists()
        }
    }

    func deletePlaylist(_ p: MusicPage, _ id: Int64) {
        Task {
            let done: Void? = await attempt { try await client.execute("DELETE", "/api/music/playlists", query: [("id", String(id))]) }
            guard done != nil else { return }
            pages.removeAll { $0 === p }
            await loadPlaylists()
        }
    }

    /// After a match was fixed: the album's page and the lists show the new names and cover.
    func matchChanged(_ newAlbumId: String?) {
        let old = fixing?.id
        fixing = nil
        albums = nil
        load(tab)
        if tab != .albums { load(.albums) }
        for (i, p) in pages.enumerated() {
            if case .album(let id) = p.kind, id == old, let newAlbumId, newAlbumId != old {
                let fresh = MusicPage(.album(newAlbumId))
                pages[i] = fresh
                reload(fresh)
            } else {
                reload(p)
            }
        }
    }
}

/// Adding to playlists from anywhere a track is (now playing, the queue): the playlists, and the changes.
enum MusicPlaylists {
    static func list(_ client: ServerClient) async throws -> [MusicPlaylist] {
        let r: MusicPlaylistList = try await client.get("/api/music/playlists")
        return r.playlists ?? []
    }

    /// Adds `tracks` to `playlist`: the message to show.
    static func add(_ client: ServerClient, _ playlist: MusicPlaylist, _ tracks: [MusicTrack]) async -> String {
        do {
            try await client.send("PUT", "/api/music/playlists",
                                  body: PlaylistChange(id: playlist.id, add: tracks.map { ServerClient.encodePath($0.path) }))
            return "Added to \(playlist.name)"
        } catch { return error.localizedDescription }
    }

    /// Makes a playlist of `tracks`: the message to show.
    static func create(_ client: ServerClient, _ name: String, _ tracks: [MusicTrack]) async -> String {
        let trimmed = name.trimmingCharacters(in: .whitespaces)
        do {
            let _: PlaylistCreated = try await client.call("POST", "/api/music/playlists",
                                                           body: PlaylistCreate(name: trimmed, paths: tracks.map { ServerClient.encodePath($0.path) }))
            return "Saved as \(trimmed)"
        } catch { return error.localizedDescription }
    }
}

/// Fixing an album's MusicBrainz match (admins; Android's MusicFix, the web's openMusicFix): its match and tags,
/// a search by album and artist or by fingerprint, a release's other editions, and its covers. `onChanged` gets the
/// album's ID after a change (it changes when the match changes the album's name).
@Observable
final class MusicFix {
    let client: ServerClient
    let lib: String
    let album: MusicAlbum
    @ObservationIgnored private let onChanged: (String?) -> Void

    private(set) var info: MusicMatchInfo?
    var albumQuery: String
    var artistQuery: String
    /// Releases found, and what they are ("Search results", "Other editions").
    private(set) var results: [MusicRelease]?
    private(set) var resultsTitle = ""
    /// The matched release's pictures, to choose its cover.
    private(set) var covers: [MusicCoverChoice]?
    private(set) var busy = false
    var error: String?

    /// MusicBrainz takes a request every 1.1 s, so a search can take minutes.
    static let timeout: TimeInterval = 180

    init(client: ServerClient, lib: String, album: MusicAlbum, onChanged: @escaping (String?) -> Void) {
        self.client = client
        self.lib = lib
        self.album = album
        self.onChanged = onChanged
        albumQuery = album.title
        artistQuery = album.artist
    }

    /// The album's match and its files' tags (the sheet's first load).
    func load() async {
        guard info == nil else { return }
        do {
            let r: MusicMatchInfo = try await client.get("/api/music/match", query: [("lib", lib), ("id", album.id)])
            info = r
            if let a = r.searchAlbum, !a.isEmpty { albumQuery = a }
            if let a = r.searchArtist, !a.isEmpty { artistQuery = a }
        } catch { self.error = error.localizedDescription }
    }

    private func slow<T: Decodable>(_ path: String, _ query: [(String, String)]) async throws -> T {
        try ServerClient.decode(T.self, from: try await client.data(path, query: query, timeout: Self.timeout))
    }

    private func releases(_ title: String, _ path: String, _ query: [(String, String)]) {
        Task {
            busy = true
            error = nil
            covers = nil
            defer { busy = false }
            do {
                let r: MusicReleaseList = try await slow(path, [("lib", lib), ("id", album.id)] + query)
                results = r.releases ?? []
                resultsTitle = title
            } catch { self.error = error.localizedDescription }
        }
    }

    func search() {
        releases("Search results", "/api/music/match/search", [("album", albumQuery.trimmingCharacters(in: .whitespaces)),
                                                                ("artist", artistQuery.trimmingCharacters(in: .whitespaces))])
    }

    func fingerprint() { releases("By fingerprint", "/api/music/match/fingerprint", []) }

    func editions(_ r: MusicRelease) { releases("Other editions of \(r.title)", "/api/music/match/group", [("group", r.groupId ?? "")]) }

    func loadCovers() {
        guard let release = info?.match?.release else { return }
        Task {
            busy = true
            error = nil
            defer { busy = false }
            do {
                let r: MusicCoverList = try await slow("/api/music/match/covers", [("lib", lib), ("id", album.id), ("release", release.id)])
                covers = r.covers ?? []
            } catch { self.error = error.localizedDescription }
        }
    }

    /// Saves: "release" (with `release`), "cover" (with `cover`), "tags", "none" or "reset".
    func save(_ action: String, release: String = "", cover: String = "") {
        Task {
            busy = true
            error = nil
            defer { busy = false }
            do {
                let r: MusicMatchSaved = try await client.call("POST", "/api/music/match",
                                                               body: MusicMatchSave(lib: lib, id: album.id, action: action, release: release, cover: cover),
                                                               timeout: Self.timeout)
                onChanged((r.albumId ?? "").isEmpty ? nil : r.albumId)
            } catch { self.error = error.localizedDescription }
        }
    }
}
