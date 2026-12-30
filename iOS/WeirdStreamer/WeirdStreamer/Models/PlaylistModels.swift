import Foundation

// My Playlist (/api/playlist), as Android's PlaylistModels.kt.

/// What to add or remove: files (client paths in base64), a title or one of its seasons, an album, a folder
/// (its client path), or everything.
struct PlaylistTarget: Encodable, Equatable {
    var paths: [String]? = nil
    var library: String? = nil
    var kind: String? = nil
    var tmdbId: Int? = nil
    var season: Int? = nil
    var album: String? = nil
    var dir: String? = nil
    var all: Bool? = nil

    static func files(_ paths: [String]) -> PlaylistTarget { PlaylistTarget(paths: paths.map(ServerClient.encodePath)) }
}

/// The playlist: its first entries, and every entry's client path (what a menu goes by for Add or Remove).
struct MyPlaylistReply: Decodable {
    var items: [ContinueItem]? = nil
    var paths: [String]? = nil
    var added: Int? = nil
    /// Only what isn't watched yet was added (a show watched in part).
    var unwatched: Bool? = nil
}

/// The songs from an entry on, up to the video after them.
struct PlaylistRun: Decodable {
    var items: [ContinueItem]? = nil
    var next: ContinueItem? = nil
}

// Slideshows (/api/slideshow): the account's own named lists of photos, videos and songs

struct SlideshowList: Decodable {
    var slideshows: [SlideshowSummary]? = nil
}

struct SlideshowSummary: Decodable, Identifiable, Hashable {
    let id: Int64
    let name: String
    var count: Int? = nil
    /// Its first four items', for its card.
    var pictures: [String]? = nil
}

struct Slideshow: Decodable, Identifiable {
    let id: Int64
    var name: String
    /// As My Playlist's entries, and photos (type image) with their seconds, 0 the default.
    var items: [ContinueItem]? = nil
    /// How long a photo without a time of its own is shown.
    var defaultSeconds: Int? = nil
}

/// What to add (PlaylistTarget's fields), and where: slideshow `id`, or a new one called `name`.
struct SlideshowAddition: Encodable {
    var id: Int64? = nil
    var name: String? = nil
    var paths: [String]? = nil
    var library: String? = nil
    var kind: String? = nil
    var tmdbId: Int? = nil
    var season: Int? = nil
    var album: String? = nil
    var dir: String? = nil

    init(id: Int64? = nil, name: String? = nil, _ t: PlaylistTarget) {
        self.id = id
        self.name = name
        paths = t.paths; library = t.library; kind = t.kind; tmdbId = t.tmdbId; season = t.season; album = t.album; dir = t.dir
    }
}

struct SlideshowAdded: Decodable {
    let name: String
    var added: Int? = nil
}

/// A slideshow's new name, or its items in order (one left out leaves it), each path in base64.
struct SlideshowChange: Encodable {
    struct Item: Encodable { let path: String; let seconds: Int }
    let id: Int64
    var name: String? = nil
    var items: [Item]? = nil

    static func items(_ id: Int64, _ list: [ContinueItem]) -> SlideshowChange {
        SlideshowChange(id: id, items: list.map { Item(path: ServerClient.encodePath($0.path), seconds: $0.seconds ?? 0) })
    }
}
