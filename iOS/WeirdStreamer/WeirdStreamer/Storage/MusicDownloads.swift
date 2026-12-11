import Foundation
import Observation

// Music downloads (docs/MUSIC.md, Phase 7; Android's MusicDownloads and MusicDownloadWorker): albums, artists and
// playlists downloaded as groups of tracks, each track once per server and account however many groups hold it.
// Kept in Documents/Music with a JSON index. Tracks come through a background URLSession one at a time (a
// conversion is made by the server as it's sent), so they carry on while the app is away. Plays made offline wait
// in the index and go to the server once it answers.

/// A track downloaded (or being downloaded). `query` is the stream's conversion it's fetched with ("" the original).
struct MusicDownload: Codable, Identifiable, Equatable {
    var id: String = UUID().uuidString
    let address: String
    let account: String
    let track: MusicTrack
    let quality: String
    let query: String
    var state = "queued" // queued, downloading, done, failed
    var bytesDone: Int64 = 0
    var fileName: String? = nil
    var error: String? = nil
    var createdAt = Date()

    var path: String { track.path }
    var isActive: Bool { state == "queued" || state == "downloading" }
    var isDone: Bool { state == "done" }
}

/// What was downloaded: an album, artist or playlist, its tracks in its order (by path).
struct MusicDownloadGroup: Codable, Identifiable, Equatable {
    let id: String // album:<lib>:<id>, artist:<lib>:<id>, playlist:<id>
    let address: String
    let account: String
    let kind: String
    let name: String
    let detail: String
    let library: String?
    let cover: String?
    var coverFile: String? = nil
    var paths: [String] = []
    var quality: String = "original"
    var createdAt = Date()
}

/// A play made offline, sent once the server answers.
struct MusicPendingPlay: Codable, Equatable {
    let address: String
    let account: String
    let path: String
}

private struct MusicDownloadIndex: Codable {
    var tracks: [MusicDownload] = []
    var groups: [MusicDownloadGroup] = []
    var plays: [MusicPendingPlay] = []
}

/// How far a group's download has come.
struct MusicDownloadState: Equatable {
    var group: MusicDownloadGroup?
    var done = 0
    var total = 0
    var failed = 0
    var bytes: Int64 = 0
    var downloading: Bool { group != nil && done + failed < total }

    /// "12 songs · 84 MB", "Downloading 3 of 12", "11 of 12 songs · 1 failed".
    var text: String {
        if downloading { return "Downloading \(done + 1) of \(total)" }
        if failed > 0 { return "\(done) of \(total) songs · \(failed) failed" }
        return ["\(total) song\(total == 1 ? "" : "s")", formatBytes(bytes)].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

@MainActor
@Observable
final class MusicDownloads: NSObject {
    static let shared = MusicDownloads()
    static let sessionIdentifier = "com.vargon.WeirdStreamer.music"

    /// Stream qualities to download in: "original", or an AAC bitrate.
    static let qualities: [(String, String, String)] = [
        ("original", "Original", "The files as they are (songs this phone can't play are converted)"),
        ("256k", "High (AAC 256 kb/s)", "About 2 MB a minute"),
        ("128k", "Low (AAC 128 kb/s)", "About 1 MB a minute"),
    ]

    nonisolated static let folder: URL = {
        let docs = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]
        let url = docs.appendingPathComponent("Music", isDirectory: true)
        try? FileManager.default.createDirectory(at: url.appendingPathComponent("covers"), withIntermediateDirectories: true)
        return url
    }()

    private(set) var tracks: [MusicDownload] = []
    private(set) var groups: [MusicDownloadGroup] = []
    @ObservationIgnored private var plays: [MusicPendingPlay] = []
    @ObservationIgnored private var session: URLSession!
    @ObservationIgnored private var loaded = false
    @ObservationIgnored private var fetchingLyrics = false
    @ObservationIgnored var backgroundCompletion: (() -> Void)?
    @ObservationIgnored private var clients: [String: ServerClient] = [:] // by "address|account": the sign-ins that fetch

    /// The quality last chosen in the download sheet.
    var lastQuality: String {
        get { UserDefaults.standard.string(forKey: "music_download_quality") ?? "original" }
        set { UserDefaults.standard.set(newValue, forKey: "music_download_quality") }
    }

    private var index: URL { Self.folder.appendingPathComponent("index.json") }

    /// A downloaded file's extension, which AVPlayer goes by: a conversion's (FLAC, AAC in MP4 as MusicCache's), else the original's.
    nonisolated static func fileExtension(path: String, query: String) -> String {
        if query.contains("audiocodec=flac") { return "flac" }
        if query.contains("audiocodec=aac") { return "mp4" }
        let ext = (path as NSString).pathExtension.lowercased()
        return ext.isEmpty || ext.contains("/") ? "audio" : ext
    }

    /// Loads the index and opens the background session (once); downloads the session lost track of start again.
    func start(wifiOnly: Bool) {
        if !loaded {
            loaded = true
            if let data = try? Data(contentsOf: index), let saved = try? JSONDecoder().decode(MusicDownloadIndex.self, from: data) {
                tracks = saved.tracks
                groups = saved.groups
                plays = saved.plays
            }
        }
        makeSession(wifiOnly: wifiOnly)
        session.getAllTasks { tasks in
            let live = Set(tasks.compactMap(\.taskDescription))
            Task { @MainActor in
                for i in self.tracks.indices where self.tracks[i].state == "downloading" && !live.contains(self.tracks[i].id) {
                    self.tracks[i].state = "queued"
                }
                self.save()
                self.run()
            }
        }
    }

    func makeSession(wifiOnly: Bool) {
        let config = URLSessionConfiguration.background(withIdentifier: Self.sessionIdentifier)
        config.allowsCellularAccess = !wifiOnly
        config.sessionSendsLaunchEvents = true
        config.isDiscretionary = false
        config.httpMaximumConnectionsPerHost = 1 // one conversion at a time on the server
        session?.finishTasksAndInvalidate()
        session = URLSession(configuration: config, delegate: self, delegateQueue: .main)
    }

    // MARK: Looking up

    static func key(_ client: ServerClient) -> (address: String, account: String) {
        (client.baseURL.absoluteString, client.claims.username ?? "")
    }

    func groups(of client: ServerClient) -> [MusicDownloadGroup] {
        let k = Self.key(client)
        return groups.filter { $0.address == k.address && $0.account == k.account }.sorted { $0.createdAt > $1.createdAt }
    }

    func group(_ id: String, _ client: ServerClient) -> MusicDownloadGroup? {
        groups(of: client).first { $0.id == id }
    }

    func find(_ client: ServerClient, path: String) -> MusicDownload? {
        let k = Self.key(client)
        return tracks.first { $0.path == path && $0.address == k.address && $0.account == k.account }
    }

    /// The file a finished download of `path` plays from.
    func localFile(_ client: ServerClient, path: String) -> URL? {
        guard let d = find(client, path: path), d.isDone, let name = d.fileName else { return nil }
        let url = Self.folder.appendingPathComponent(name)
        return FileManager.default.fileExists(atPath: url.path) ? url : nil
    }

    /// A downloaded track's cover: its album's download's, else a group's that holds it.
    func localCover(_ client: ServerClient, path: String) -> URL? {
        groups(of: client).filter { $0.paths.contains(path) && $0.coverFile != nil }
            .sorted { ($0.kind == "album" ? 0 : 1) < ($1.kind == "album" ? 0 : 1) }
            .compactMap { $0.coverFile.map { Self.folder.appendingPathComponent("covers").appendingPathComponent($0) } }
            .first { FileManager.default.fileExists(atPath: $0.path) }
    }

    func tracks(in g: MusicDownloadGroup) -> [MusicDownload] {
        let mine = Dictionary(tracks.filter { $0.address == g.address && $0.account == g.account }.map { ($0.path, $0) }, uniquingKeysWith: { a, _ in a })
        return g.paths.compactMap { mine[$0] }
    }

    func state(_ id: String, _ client: ServerClient) -> MusicDownloadState {
        guard let g = group(id, client) else { return MusicDownloadState() }
        return state(of: g)
    }

    func state(of g: MusicDownloadGroup) -> MusicDownloadState {
        let list = tracks(in: g)
        return MusicDownloadState(group: g, done: list.filter(\.isDone).count, total: list.count,
                                  failed: list.filter { $0.state == "failed" }.count, bytes: bytes(list))
    }

    func bytes(_ list: [MusicDownload]) -> Int64 {
        list.reduce(Int64(0)) { sum, d in
            sum + (d.fileName.flatMap { try? FileManager.default.attributesOfItem(atPath: Self.folder.appendingPathComponent($0).path)[.size] as? Int64 } ?? 0)
        }
    }

    /// The account's downloaded songs on `client`'s server.
    func songs(_ client: ServerClient) -> [MusicDownload] {
        let k = Self.key(client)
        return tracks.filter { $0.address == k.address && $0.account == k.account }
    }

    // MARK: Changing

    /// Downloads `g`'s tracks at `quality`: a group downloaded before takes the new list (tracks it no longer has go,
    /// unless another group holds them), tracks already downloaded aren't fetched again, failed ones are tried again.
    func add(_ g: MusicDownloadGroup, tracks list: [MusicTrack], quality: String, client: ServerClient) {
        var group = g
        let playable = list.filter { !$0.isMissing }
        var seen = Set<String>()
        group.paths = playable.map(\.path).filter { seen.insert($0).inserted }
        group.quality = quality
        if let old = groups.first(where: { $0.id == g.id && $0.address == g.address && $0.account == g.account }) {
            group.createdAt = old.createdAt
            group.coverFile = old.coverFile
        }
        groups.removeAll { $0.id == g.id && $0.address == g.address && $0.account == g.account }
        groups.append(group)
        let have = Set(songs(client).map(\.path))
        var added = Set<String>()
        for t in playable where !have.contains(t.path) && added.insert(t.path).inserted {
            tracks.append(MusicDownload(address: g.address, account: g.account, track: t, quality: quality,
                                        query: MusicPlayer.conversion(for: t.codec ?? "", quality: quality)))
        }
        for i in tracks.indices where tracks[i].state == "failed" && tracks[i].address == g.address
            && tracks[i].account == g.account && group.paths.contains(tracks[i].path) {
            tracks[i].state = "queued"
            tracks[i].error = nil
        }
        clients["\(g.address)|\(g.account)"] = client
        prune()
        save()
        run()
        fetchCover(group, client)
    }

    // MARK: Lyrics, saved with each downloaded track ({} for none)

    nonisolated static func lyricsFile(_ d: MusicDownload) -> URL {
        folder.appendingPathComponent("lyrics", isDirectory: true).appendingPathComponent("\(d.id).json")
    }

    /// A downloaded track's saved lyrics, nil when none are saved.
    func localLyrics(_ client: ServerClient, path: String) -> MusicLyrics? {
        guard let d = find(client, path: path), let data = try? Data(contentsOf: Self.lyricsFile(d)) else { return nil }
        return try? JSONDecoder().decode(MusicLyrics.self, from: data)
    }

    /// Saves the lyrics of downloaded tracks that have none saved yet, one at a time; those the server can't give
    /// now are tried at the next run.
    private func fetchLyrics() {
        guard !fetchingLyrics else { return }
        let due = tracks.filter { $0.isDone && !FileManager.default.fileExists(atPath: Self.lyricsFile($0).path) }
            .compactMap { d in clients["\(d.address)|\(d.account)"].map { (d, $0) } }
        guard !due.isEmpty else { return }
        fetchingLyrics = true
        Task {
            defer { fetchingLyrics = false }
            try? FileManager.default.createDirectory(at: Self.folder.appendingPathComponent("lyrics"), withIntermediateDirectories: true)
            for (d, client) in due {
                guard let lyrics = try? await client.lyrics(d.path), tracks.contains(where: { $0.id == d.id }),
                      let data = try? JSONEncoder().encode(lyrics) else { continue }
                try? data.write(to: Self.lyricsFile(d), options: .atomic)
            }
        }
    }

    /// Removes a group, and its tracks no other group holds.
    func remove(_ g: MusicDownloadGroup) {
        groups.removeAll { $0.id == g.id && $0.address == g.address && $0.account == g.account }
        if let f = g.coverFile, !groups.contains(where: { $0.coverFile == f }) {
            try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent("covers").appendingPathComponent(f))
        }
        prune()
        save()
    }

    // The tracks some group holds; the rest go, files and running fetches too
    private func prune() {
        let held = Set(groups.flatMap { g in g.paths.map { "\(g.address)|\(g.account)|\($0)" } })
        let gone = tracks.filter { !held.contains("\($0.address)|\($0.account)|\($0.path)") }
        guard !gone.isEmpty else { return }
        let ids = Set(gone.map(\.id))
        session?.getAllTasks { tasks in tasks.filter { ids.contains($0.taskDescription ?? "") }.forEach { $0.cancel() } }
        for d in gone {
            if let name = d.fileName { try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent(name)) }
            try? FileManager.default.removeItem(at: Self.lyricsFile(d))
        }
        tracks.removeAll { ids.contains($0.id) }
    }

    private func save() {
        guard let data = try? JSONEncoder().encode(MusicDownloadIndex(tracks: tracks, groups: groups, plays: plays)) else { return }
        try? data.write(to: index, options: .atomic)
    }

    // MARK: Fetching

    /// Hands every queued track of a signed-in account to the background session (it fetches them one at a time).
    /// `client` is the app's open one, whose sign-in fetches its account's tracks.
    func run(_ client: ServerClient? = nil) {
        if let client { clients["\(Self.key(client).address)|\(Self.key(client).account)"] = client }
        guard session != nil else { return }
        sendPlays()
        var changed = false
        for i in tracks.indices where tracks[i].state == "queued" {
            let d = tracks[i]
            guard let client = clients["\(d.address)|\(d.account)"] else { continue } // waits for its account
            var request = URLRequest(url: client.streamURL(for: d.path, query: d.query))
            if let token = client.token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
            request.timeoutInterval = 180 // a conversion takes a while to start
            let task = session.downloadTask(with: request)
            task.taskDescription = d.id
            task.resume()
            tracks[i].state = "downloading"
            changed = true
        }
        if changed { save() }
        fetchLyrics()
    }

    func retry(_ g: MusicDownloadGroup, client: ServerClient) {
        for i in tracks.indices where tracks[i].state == "failed" && g.paths.contains(tracks[i].path)
            && tracks[i].address == g.address && tracks[i].account == g.account {
            tracks[i].state = "queued"
            tracks[i].error = nil
        }
        save()
        run(client)
    }

    private func fetchCover(_ g: MusicDownloadGroup, _ client: ServerClient) {
        guard let url = client.url(for: g.cover.map { $0 + "&size=600" }) else { return }
        Task {
            guard let data = try? await client.image(at: url) else { return }
            let name = UUID().uuidString + ".jpg"
            guard (try? data.write(to: Self.folder.appendingPathComponent("covers").appendingPathComponent(name))) != nil,
                  let i = groups.firstIndex(where: { $0.id == g.id && $0.address == g.address && $0.account == g.account }) else { return }
            if let old = groups[i].coverFile, !groups.contains(where: { $0.coverFile == old && $0.id != g.id }) {
                try? FileManager.default.removeItem(at: Self.folder.appendingPathComponent("covers").appendingPathComponent(old))
            }
            groups[i].coverFile = name
            save()
        }
    }

    private func index(of task: URLSessionTask) -> Int? {
        tracks.firstIndex { $0.id == task.taskDescription }
    }

    // MARK: Plays made offline

    func addPlay(_ play: MusicPendingPlay) {
        plays.append(play)
        save()
    }

    /// Sends the plays made offline whose account's sign-in the app has; those the server doesn't take now wait.
    func sendPlays() {
        guard !plays.isEmpty else { return }
        let pending = plays
        plays = []
        save()
        Task {
            var failed: [MusicPendingPlay] = []
            for p in pending {
                guard let client = clients["\(p.address)|\(p.account)"] else { failed.append(p); continue }
                do {
                    try await client.send("POST", "/api/music/played", body: MusicPlayed(path: ServerClient.encodePath(p.path)))
                } catch {
                    failed.append(p)
                }
            }
            if !failed.isEmpty {
                plays.append(contentsOf: failed)
                save()
            }
        }
    }
}

extension MusicDownloads: URLSessionDownloadDelegate {
    // The server's certificate, as TrustPolicy says (its kept one)
    nonisolated func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                                completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        TrustPolicy.shared.urlSession(session, didReceive: challenge, completionHandler: completionHandler)
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didWriteData bytesWritten: Int64,
                                totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64) {
        MainActor.assumeIsolated {
            guard let i = index(of: downloadTask) else { return }
            // Every half MB, so the views don't redraw for each packet
            if totalBytesWritten - tracks[i].bytesDone > 512 * 1024 { tracks[i].bytesDone = totalBytesWritten }
        }
    }

    nonisolated func urlSession(_ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL) {
        // The file has to be moved before this returns
        let id = downloadTask.taskDescription ?? UUID().uuidString
        let status = (downloadTask.response as? HTTPURLResponse)?.statusCode ?? 0
        let staged = MusicDownloads.folder.appendingPathComponent("\(id).partial")
        try? FileManager.default.removeItem(at: staged)
        let moved = (try? FileManager.default.moveItem(at: location, to: staged)) != nil
        MainActor.assumeIsolated {
            guard let i = index(of: downloadTask) else { try? FileManager.default.removeItem(at: staged); return }
            guard moved, (200..<300).contains(status) else {
                tracks[i].state = "failed"
                tracks[i].error = status == 401 ? "Sign in again to download." : status == 404 ? "No longer on the server" : "Download refused (\(status))"
                try? FileManager.default.removeItem(at: staged)
                save()
                return
            }
            let d = tracks[i]
            let name = "\(d.id).\(MusicDownloads.fileExtension(path: d.path, query: d.query))"
            let final = MusicDownloads.folder.appendingPathComponent(name)
            try? FileManager.default.removeItem(at: final)
            try? FileManager.default.moveItem(at: staged, to: final)
            tracks[i].fileName = name
            tracks[i].state = "done"
            tracks[i].bytesDone = (try? FileManager.default.attributesOfItem(atPath: final.path)[.size] as? Int64) ?? 0
            save()
            fetchLyrics()
        }
    }

    nonisolated func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        MainActor.assumeIsolated {
            guard let error, let i = index(of: task), tracks[i].state != "done" else { return }
            if (error as NSError).code != NSURLErrorCancelled {
                tracks[i].state = "failed"
                tracks[i].error = error.localizedDescription
            }
            save()
        }
    }

    nonisolated func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        MainActor.assumeIsolated {
            backgroundCompletion?()
            backgroundCompletion = nil
        }
    }
}
