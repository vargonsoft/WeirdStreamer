import Foundation

// Music libraries (docs/MUSIC.md): the server's /api/music replies, as Android's MusicModels.kt reads them.
// Paths are client paths, covers server-relative URLs (add &size=300|600|1200). What the server leaves out
// when empty (`omitempty`) is optional.

struct MusicAlbum: Decodable, Hashable, Identifiable {
    let id: String
    let title: String
    let artist: String
    let artistId: String
    var year: Int? = nil
    var genres: [String]? = nil
    var compilation: Bool? = nil
    let trackCount: Int
    let duration: Double
    var addedAt: Int64? = nil
    var cover: String? = nil
    var match: String? = nil     // matched, none, tags; nil not looked up yet
    var releaseId: String? = nil

    /// "2009", or "" when unknown.
    var yearText: String { (year ?? 0) > 0 ? String(year!) : "" }
}

struct MusicTrack: Codable, Hashable {
    let path: String
    let title: String
    var artist: String = ""
    var album: String = ""
    var albumId: String = ""
    var disc: Int? = nil
    var track: Int? = nil
    var duration: Double = 0
    var format: String? = nil
    var codec: String? = nil     // ffprobe's name: whether the original plays here
    var cover: String? = nil
    var plays: Int? = nil
    var lastPlayed: Int64? = nil
    var trackGain: Double? = nil
    var albumGain: Double? = nil
    // A playlist's: the library the track is in, and whether it's gone (or can't be opened now)
    var libraryId: String? = nil
    var missing: Bool? = nil

    var isMissing: Bool { missing == true }

    init(path: String, title: String, artist: String = "", album: String = "", duration: Double = 0, codec: String? = nil) {
        self.path = path
        self.title = title
        self.artist = artist
        self.album = album
        self.duration = duration
        self.codec = codec
    }

    private enum CodingKeys: String, CodingKey {
        case path, title, artist, album, albumId, disc, track, duration, format, codec, cover, plays, lastPlayed,
             trackGain, albumGain, libraryId, missing
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        path = try c.decode(String.self, forKey: .path)
        title = try c.decodeIfPresent(String.self, forKey: .title) ?? ""
        artist = try c.decodeIfPresent(String.self, forKey: .artist) ?? ""
        album = try c.decodeIfPresent(String.self, forKey: .album) ?? ""
        albumId = try c.decodeIfPresent(String.self, forKey: .albumId) ?? ""
        disc = try c.decodeIfPresent(Int.self, forKey: .disc)
        track = try c.decodeIfPresent(Int.self, forKey: .track)
        duration = try c.decodeIfPresent(Double.self, forKey: .duration) ?? 0
        format = try c.decodeIfPresent(String.self, forKey: .format)
        codec = try c.decodeIfPresent(String.self, forKey: .codec)
        cover = try c.decodeIfPresent(String.self, forKey: .cover)
        plays = try c.decodeIfPresent(Int.self, forKey: .plays)
        lastPlayed = try c.decodeIfPresent(Int64.self, forKey: .lastPlayed)
        trackGain = try c.decodeIfPresent(Double.self, forKey: .trackGain)
        albumGain = try c.decodeIfPresent(Double.self, forKey: .albumGain)
        libraryId = try c.decodeIfPresent(String.self, forKey: .libraryId)
        missing = try c.decodeIfPresent(Bool.self, forKey: .missing)
    }
}

struct MusicArtist: Decodable, Hashable, Identifiable {
    let id: String
    let name: String
    let albumCount: Int
    var cover: String? = nil  // their photo, else their newest album's cover
    var photoCredit: String? = nil  // the credit line a Wikimedia Commons photo needs
}

struct MusicGenre: Decodable, Hashable, Identifiable {
    let id: String
    let name: String
    let albumCount: Int
    var cover: String? = nil
}

struct MusicAlbumList: Decodable { var albums: [MusicAlbum]? = nil }

struct MusicAlbumPage: Decodable {
    let album: MusicAlbum
    var tracks: [MusicTrack]? = nil
    var moreByArtist: [MusicAlbum]? = nil
}

struct MusicArtistList: Decodable { var artists: [MusicArtist]? = nil }

struct MusicArtistPage: Decodable {
    let artist: MusicArtist
    var albums: [MusicAlbum]? = nil
    var appearsOn: [MusicTrack]? = nil
}

struct MusicGenreList: Decodable { var genres: [MusicGenre]? = nil }

/// What a folder listing says of an audio file from its tags: what the players show, and its codec and loudness.
struct AudioTags: Decodable, Hashable {
    var title: String? = nil
    var artist: String? = nil
    var album: String? = nil
    var codec: String? = nil
    var trackGain: Double? = nil
    var albumGain: Double? = nil
}

/// A cover at size pixels across: a music cover (/api/music/cover…) takes &size=; a download's own file, or a track
/// played from a folder (its file's thumbnail: its embedded picture, or its folder's cover.jpg), is as it is.
func sizedCover(_ cover: String, _ size: Int) -> String {
    cover.hasPrefix("/api/music/cover") ? "\(cover)&size=\(size)" : cover
}

struct MusicTrackList: Decodable {
    var tracks: [MusicTrack]? = nil
    var total: Int? = nil
    var offset: Int? = nil
}

/// POST /api/music/played: the track's base64 client path.
struct MusicPlayed: Encodable { let path: String }

/// A track's lyrics (GET /api/music/lyrics): timed lines, else plain text; none of them when there are none.
struct MusicLyrics: Codable, Equatable {
    var lines: [LyricLine]? = nil
    var plain: String? = nil
    var instrumental: Bool? = nil
    var source: String? = nil

    /// The index of the timed line being sung at `seconds` (-1 before the first).
    func lineAt(_ seconds: Double) -> Int {
        let lines = lines ?? []
        var i = -1
        while i + 1 < lines.count && lines[i + 1].at <= seconds + 0.2 { i += 1 }
        return i
    }
}

struct LyricLine: Codable, Equatable {
    let at: Double
    let text: String
}

// MARK: Playlists: each account's own

struct MusicPlaylist: Decodable, Hashable, Identifiable {
    let id: Int64
    let name: String
    var description: String? = nil
    let trackCount: Int
    let duration: Double
    var covers: [String]? = nil  // its first four albums' covers, for its collage
    var created: Int64? = nil
    var updated: Int64? = nil
}

struct MusicPlaylistList: Decodable { var playlists: [MusicPlaylist]? = nil }

struct MusicPlaylistPage: Decodable {
    let playlist: MusicPlaylist
    var tracks: [MusicTrack]? = nil
}

/// POST /api/music/playlists: a new playlist, with its tracks' base64 client paths.
struct PlaylistCreate: Encodable {
    let name: String
    var description: String = ""
    var paths: [String] = []
}

struct PlaylistCreated: Decodable { let id: Int64 }

/// PUT /api/music/playlists: `order` keeps the tracks at those positions, in that order; `add` inserts at `at`,
/// else at the end. What's nil is left out, and left as it is.
struct PlaylistChange: Encodable {
    let id: Int64
    var name: String? = nil
    var description: String? = nil
    var order: [Int]? = nil
    var add: [String]? = nil
    var at: Int? = nil
}

// MARK: Fixing an album's match (admins)

struct MusicRelease: Decodable, Hashable, Identifiable {
    let id: String
    let title: String
    let artist: String
    var date: String? = nil
    var country: String? = nil
    var label: String? = nil
    var formats: String? = nil
    let trackCount: Int
    var status: String? = nil
    var note: String? = nil      // MusicBrainz's disambiguation ("deluxe edition")
    var groupId: String? = nil
    var score: Double? = nil     // against the album's files, 0 to 1; -1 not scored
    var cover: String? = nil
}

struct MusicTagTrack: Decodable, Hashable {
    let path: String
    let title: String
    var artist: String? = nil
    var disc: Int? = nil
    var track: Int? = nil
    var duration: Double? = nil
    var releaseTitle: String? = nil
}

struct MusicMatchState: Decodable {
    let state: String
    var byHand: Bool? = nil
    var source: String? = nil
    var score: Double? = nil
    var cover: String? = nil
    var release: MusicRelease? = nil
}

struct MusicMatchInfo: Decodable {
    let album: MusicAlbum
    var searchAlbum: String? = nil
    var searchArtist: String? = nil
    var tags: [MusicTagTrack]? = nil
    var match: MusicMatchState? = nil
    var fingerprint: Bool? = nil
}

struct MusicReleaseList: Decodable { var releases: [MusicRelease]? = nil }

struct MusicCoverChoice: Decodable, Hashable, Identifiable {
    let id: String
    let thumb: String
    var front: Bool? = nil
    var types: [String]? = nil
}

struct MusicCoverList: Decodable { var covers: [MusicCoverChoice]? = nil }

/// POST /api/music/match. action: release (with `release` and `cover`), cover, tags, none or reset.
struct MusicMatchSave: Encodable {
    let lib: String
    let id: String
    let action: String
    var release: String = ""
    var cover: String = ""
}

struct MusicMatchSaved: Decodable { var albumId: String? = nil }

// MARK: Text

/// "3:07", "1:02:45".
func musicTime(_ seconds: Double) -> String {
    let s = max(Int(seconds.isFinite ? seconds : 0), 0)
    return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
}

/// "12 songs · 48 min".
func musicLength(_ tracks: Int, _ seconds: Double) -> String {
    let min = Int(seconds / 60)
    let length = min >= 60 ? "\(min / 60) hr \(min % 60) min" : "\(min) min"
    return "\(tracks) song\(tracks == 1 ? "" : "s") · \(length)"
}
