import Foundation
import Testing
@testable import WeirdStreamer

/// Music libraries (docs/MUSIC.md): the /api/music JSON against the Go server's names (handlers/music.go,
/// playlists.go, musicmatch.go), the player's choice of what to convert, and the text it shows.
@MainActor
struct MusicTests {

    private func json<B: Encodable>(_ body: B) throws -> String {
        String(decoding: try ServerClient.encodeBody(body), as: UTF8.self)
    }

    private func decode<T: Decodable>(_ type: T.Type, _ text: String) throws -> T {
        try ServerClient.decode(type, from: Data(text.utf8))
    }

    // MARK: Replies

    /// An album page: what `omitempty` leaves out is nil, a track's missing fields take their defaults.
    @Test func albumPage() throws {
        let p = try decode(MusicAlbumPage.self, """
        {"album":{"id":"a1","title":"Moon Safari","artist":"Air","artist_id":"r1","year":1998,"genres":["Electronic"],
          "track_count":2,"duration":600.5,"cover":"/api/music/cover?lib=m&id=a1","match":"matched","release_id":"mb1"},
         "tracks":[{"path":"m/Air/01 La Femme.flac","title":"La Femme d'Argent","artist":"Air","album":"Moon Safari",
           "album_id":"a1","disc":1,"track":1,"duration":428.1,"format":"FLAC · 16-bit 44.1 kHz","codec":"flac","plays":3,
           "last_played":1700000000000,"track_gain":-6.5},
           {"path":"m/Air/02.wma","title":"Sexy Boy","artist":"Air","album":"Moon Safari","album_id":"a1","duration":298,"format":"","codec":"wmav2"}],
         "more_by_artist":[{"id":"a2","title":"Talkie Walkie","artist":"Air","artist_id":"r1","track_count":11,"duration":2500}]}
        """)
        #expect(p.album.artistId == "r1" && p.album.trackCount == 2 && p.album.releaseId == "mb1" && p.album.yearText == "1998")
        #expect(p.tracks?.count == 2)
        let t = p.tracks![0]
        #expect(t.albumId == "a1" && t.disc == 1 && t.track == 1 && t.codec == "flac" && t.lastPlayed == 1_700_000_000_000 && t.trackGain == -6.5)
        let w = p.tracks![1]
        #expect(w.disc == nil && w.track == nil && w.cover == nil && !w.isMissing)
        #expect(p.moreByArtist?.first?.year == nil && p.moreByArtist?.first?.yearText == "")
    }

    /// A folder listing's audio file carries its tags; a music cover takes a size and a file's thumbnail doesn't.
    @Test func folderAudioTags() throws {
        let d = try decode(Directory.self, """
        {"path":"lib/Album","name":"Album","items":[{"id":1,"path":"lib/Album/01.mp3","name":"01.mp3","type":"audio",
         "thumbnail_url":"/api/thumbnails/ab/cd.jpg?v=1","duration":200,"format":"MP3 · 320k · 2.0",
         "music":{"title":"Song","artist":"Band","album":"Album","codec":"mp3","track_gain":-6.5}}]}
        """)
        let item = try #require(d.items?.first)
        #expect(item.music?.title == "Song" && item.music?.artist == "Band" && item.music?.codec == "mp3")
        #expect(item.music?.trackGain == -6.5 && item.music?.albumGain == nil)
        #expect(sizedCover("/api/music/cover?lib=a&id=b", 300) == "/api/music/cover?lib=a&id=b&size=300")
        #expect(sizedCover("/api/thumbnails/ab/cd.jpg?v=1", 300) == "/api/thumbnails/ab/cd.jpg?v=1")
        let e = FileEntry(name: "01.mp3", path: "lib/Album/01.mp3", isDirectory: false, music: item.music)
        #expect(e.shownName == "Song" && e.byline == "Band · Album")
        #expect(FileEntry(name: "02.mp3", path: "p", isDirectory: false).shownName == "02.mp3")
    }

    /// An artist's photo comes as their cover, with the credit line a Wikimedia Commons photo needs.
    @Test func artistPhotoCredit() throws {
        let a = try decode(MusicArtist.self, #"{"id":"a1","name":"Depeche Mode","album_count":3,"cover":"/api/music/cover?lib=l&artist=a1&v=1","photo_credit":"Photo: Jane, CC BY-SA 4.0, Wikimedia Commons"}"#)
        #expect(a.photoCredit == "Photo: Jane, CC BY-SA 4.0, Wikimedia Commons")
        #expect(sizedCover(a.cover ?? "", 600).hasSuffix("&size=600"))
        let b = try decode(MusicArtist.self, #"{"id":"a2","name":"Yazoo","album_count":1}"#)
        #expect(b.photoCredit == nil && b.cover == nil)
    }

    @Test func artistGenreSongsAndPlaylists() throws {
        let a = try decode(MusicArtistPage.self, """
        {"artist":{"id":"r1","name":"Air","album_count":2,"cover":"/c"},"albums":[],
         "appears_on":[{"path":"m/V/01.mp3","title":"Guest","artist":"Air","album":"Various","album_id":"v","duration":200,"format":"","codec":"mp3"}]}
        """)
        #expect(a.artist.albumCount == 2 && a.appearsOn?.first?.albumId == "v")
        let g = try decode(MusicGenreList.self, #"{"genres":[{"id":"g1","name":"Jazz","album_count":4}]}"#)
        #expect(g.genres?.first?.albumCount == 4 && g.genres?.first?.cover == nil)
        let s = try decode(MusicTrackList.self, #"{"total":3000,"offset":0,"tracks":[]}"#)
        #expect(s.total == 3000 && s.tracks?.isEmpty == true)
        let p = try decode(MusicPlaylistPage.self, """
        {"playlist":{"id":7,"name":"Road trip","track_count":2,"duration":500,"covers":["/c1"],"created":1,"updated":2},
         "tracks":[{"path":"m/a.mp3","title":"a.mp3","artist":"","album":"","album_id":"","duration":0,"format":"","codec":"","library_id":"m","missing":true}]}
        """)
        #expect(p.playlist.id == 7 && p.playlist.description == nil && p.playlist.covers == ["/c1"])
        #expect(p.tracks?.first?.isMissing == true && p.tracks?.first?.libraryId == "m")
    }

    @Test func matchReplies() throws {
        let info = try decode(MusicMatchInfo.self, """
        {"album":{"id":"a1","title":"X","artist":"Y","artist_id":"","track_count":1,"duration":1},"search_album":"X","search_artist":"Y",
         "tags":[{"path":"m/x.flac","title":"One","disc":1,"track":1,"duration":60,"release_title":"One"}],
         "match":{"state":"matched","by_hand":true,"source":"tags","score":0.9,"cover":"front",
                  "release":{"id":"mb1","title":"X","artist":"Y","date":"2001","track_count":1,"group_id":"g1","score":-1}},
         "fingerprint":true}
        """)
        #expect(info.searchArtist == "Y" && info.tags?.first?.releaseTitle == "One" && info.fingerprint == true)
        #expect(info.match?.byHand == true && info.match?.release?.groupId == "g1")
        #expect(matchSummary(info.match) == "X · Y (by tags, by hand)")
        #expect(matchSummary(nil) == "Not looked up yet")
        let covers = try decode(MusicCoverList.self, #"{"covers":[{"id":"123","thumb":"https://c/250","front":true,"types":["Front"]}]}"#)
        #expect(covers.covers?.first?.id == "123")
        let saved = try decode(MusicMatchSaved.self, #"{"album_id":"new"}"#)
        #expect(saved.albumId == "new")
    }

    @Test func releaseDetailsText() {
        let r = MusicRelease(id: "1", title: "T", artist: "A", date: "2001", country: "GB", label: "", formats: "CD",
                             trackCount: 12, note: "deluxe", score: 0.5)
        #expect(releaseDetails(r) == "2001 · GB · CD · 12 tracks · deluxe · 50% fit")
        let unscored = MusicRelease(id: "1", title: "T", artist: "A", trackCount: 3, score: -1)
        #expect(releaseDetails(unscored) == "3 tracks")
    }

    // MARK: Request bodies

    @Test func playlistBodies() throws {
        #expect(try json(PlaylistCreate(name: "Road trip", paths: ["bS9hLm1wMw=="])) == #"{"description":"","name":"Road trip","paths":["bS9hLm1wMw=="]}"#)
        // What a change leaves out stays as it is on the server
        #expect(try json(PlaylistChange(id: 7, add: ["cA=="])) == #"{"add":["cA=="],"id":7}"#)
        #expect(try json(PlaylistChange(id: 7, order: [1, 0])) == #"{"id":7,"order":[1,0]}"#)
        #expect(try json(PlaylistChange(id: 7, name: "New")) == #"{"id":7,"name":"New"}"#)
        #expect(try json(MusicPlayed(path: "cA==")) == #"{"path":"cA=="}"#)
        #expect(try json(MusicMatchSave(lib: "m", id: "a1", action: "release", release: "mb1")) ==
                #"{"action":"release","cover":"","id":"a1","lib":"m","release":"mb1"}"#)
    }

    // MARK: What plays as it is

    @Test func conversions() {
        #expect(MusicPlayer.conversion(for: "mp3", quality: "original") == "")
        #expect(MusicPlayer.conversion(for: "flac", quality: "original") == "")
        #expect(MusicPlayer.conversion(for: "alac", quality: "original") == "")
        #expect(MusicPlayer.conversion(for: "", quality: "original") == "") // a folder's file: tried as it is
        #expect(MusicPlayer.conversion(for: "wmav2", quality: "original") == "audiocodec=aac&bitrate=256k")
        #expect(MusicPlayer.conversion(for: "opus", quality: "original") == "audiocodec=aac&bitrate=256k")
        #expect(MusicPlayer.conversion(for: "cdda", quality: "original") == "audiocodec=flac")
        #expect(MusicPlayer.conversion(for: "ape", quality: "original") == "audiocodec=flac")
        #expect(MusicPlayer.conversion(for: "dsd_lsbf_planar", quality: "original") == "audiocodec=flac")
        #expect(MusicPlayer.conversion(for: "flac", quality: "128k") == "audiocodec=aac&bitrate=128k")
        // An original that failed: lossless by its codec or name goes as FLAC, the rest as AAC
        #expect(MusicPlayer.fallback(for: MusicTrack(path: "m/a.flac", title: "a", codec: "flac")) == "audiocodec=flac")
        #expect(MusicPlayer.fallback(for: MusicTrack(path: "m/a.ogg", title: "a")) == "audiocodec=aac&bitrate=256k")
        #expect(MusicPlayer.fallback(for: MusicTrack(path: "m/a.WAV", title: "a")) == "audiocodec=flac")
        #expect(MusicPlayer.fallback(for: MusicTrack(path: "m/a.mp3", title: "a", codec: "mp3")) == "audiocodec=aac&bitrate=256k")
    }

    @Test func cacheNames() {
        let flac = MusicCache.fileName(server: "https://s:9000", path: "m/a.toc/3", query: "audiocodec=flac")
        let aac = MusicCache.fileName(server: "https://s:9000", path: "m/a.toc/3", query: "audiocodec=aac&bitrate=256k")
        #expect(flac.hasSuffix(".flac") && aac.hasSuffix(".mp4") && flac.dropLast(5) != aac.dropLast(4))
        #expect(flac == MusicCache.fileName(server: "https://s:9000", path: "m/a.toc/3", query: "audiocodec=flac"))
        #expect(!flac.contains("a.toc")) // the track's name never goes into the cache's
    }

    /// Music downloads: the index's records survive a round trip, files are named for what AVPlayer opens, and the
    /// state's text.
    @Test func downloads() throws {
        var track = MusicTrack(path: "01c6653f/A/01 Song.wma", title: "Song", artist: "Air Supply", album: "Greatest Hits", duration: 343, codec: "wmav2")
        track.cover = "/api/music/cover?lib=01c6653f&id=ab"
        track.disc = 1
        let d = MusicDownload(address: "https://s:9000", account: "ash", track: track, quality: "original",
                              query: MusicPlayer.conversion(for: "wmav2", quality: "original"))
        let back = try JSONDecoder().decode(MusicDownload.self, from: JSONEncoder().encode(d))
        #expect(back == d && back.track.cover == track.cover && back.track.disc == 1 && back.state == "queued")
        #expect(MusicDownloads.fileExtension(path: track.path, query: d.query) == "mp4")
        #expect(MusicDownloads.fileExtension(path: "m/a.toc/3", query: "audiocodec=flac") == "flac")
        #expect(MusicDownloads.fileExtension(path: "m/A/01.MP3", query: "") == "mp3")
        #expect(MusicDownloads.fileExtension(path: "m/A/01", query: "") == "audio")

        let g = MusicDownloadGroup(id: "album:l:ab", address: "https://s:9000", account: "ash", kind: "album", name: "Greatest Hits",
                                   detail: "Air Supply", library: "l", cover: nil)
        #expect(MusicDownloadState(group: g, done: 3, total: 12).text == "Downloading 4 of 12")
        #expect(MusicDownloadState(group: g, done: 11, total: 12, failed: 1).text == "11 of 12 songs · 1 failed")
        #expect(MusicDownloadState(group: g, done: 1, total: 1).text == "1 song")
        #expect(!MusicDownloadState().downloading)
    }

    /// A music channel's /api/guide/now (the track playing and the next) and its album in the grid.
    @Test func guideMusicChannel() throws {
        let now = try decode(GuideNow.self, #"""
        {"channel":{"number":100,"name":"Electronic","genre":"Music","color":"#123456","logo":"/l","kind":"music"},
         "kind":"filler","path":"lib/a/06.wma","offset":24.6,"start":1,"end":2,"server_time":3,
         "program":{"kind":"album","tmdb_id":0,"library":"lib","title":"Discography","year":1991,"genres":["Electronic"],
                    "overview":"Pet Shop Boys","poster":"/api/music/cover?lib=lib&id=x","block":true,"tracks":17},
         "track":{"path":"lib/a/06.wma","title":"What Have I Done","artist":"Pet Shop Boys","album":"Discography",
                  "album_id":"x","track":6,"duration":260.1,"format":"WMA","codec":"wmav2","cover":"/api/music/cover?lib=lib&id=x"},
         "next_track":{"path":"lib/a/07.wma","title":"Rent","artist":"Pet Shop Boys","duration":213,"codec":"wmav2"}}
        """#)
        #expect(now.channel.kind == "music" && now.track?.codec == "wmav2" && now.nextTrack?.title == "Rent")
        #expect(now.program?.episodeLabel == "Pet Shop Boys" && now.program?.about == nil && now.program?.tracks == 17)
        let c = now.channel
        let l = GuideListing(start: 0, end: 60_000, info: now.program)
        #expect(guideFacts(c, l).hasSuffix("Channel 100 · Electronic · 17 songs"))
        // WMA isn't played as it is: converted to AAC
        #expect(MusicPlayer.conversion(for: now.track?.codec ?? "", quality: "original") == "audiocodec=aac&bitrate=256k")
    }

    /// Lyrics as the server sends them (media.Lyrics), and the line sung at a time.
    @Test func lyrics() throws {
        let l = try decode(MusicLyrics.self, #"{"lines":[{"at":12.5,"text":"One"},{"at":20,"text":""},{"at":31.25,"text":"Two"}],"source":"lrclib"}"#)
        #expect(l.lines?.count == 3 && l.source == "lrclib" && l.plain == nil && l.instrumental == nil)
        #expect(l.lineAt(0) == -1 && l.lineAt(12.4) == 0 && l.lineAt(25) == 1 && l.lineAt(400) == 2)
        let none = try decode(MusicLyrics.self, "{}")
        #expect(none.lines == nil && none.lineAt(10) == -1)
        #expect(try decode(MusicLyrics.self, #"{"instrumental":true}"#).instrumental == true)
        // Saved with a download and read back offline
        #expect(try JSONDecoder().decode(MusicLyrics.self, from: JSONEncoder().encode(l)) == l)
    }

    @Test func text() {
        #expect(musicTime(187) == "3:07" && musicTime(3765) == "1:02:45" && musicTime(.nan) == "0:00")
        #expect(musicLength(1, 59) == "1 song · 0 min" && musicLength(12, 4000) == "12 songs · 1 hr 6 min")
    }
}
