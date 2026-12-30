import AVFoundation
import CryptoKit
import MediaPlayer
import UIKit

/// The music queue (docs/MUSIC.md, Clients; Android's MusicPlayer): one AVQueuePlayer holding the track
/// playing and the one after it, so the next starts without a gap. The queue is the app's own list
/// (shuffle reorders it, as on Android and the web, so the queue shows what plays next); whenever it
/// changes, the player's next item is made again. The lock screen and Control Center show the track
/// (MPNowPlayingInfoCenter) and their buttons work it (MPRemoteCommandCenter); the app's audio background
/// mode keeps it playing.
///
/// A track plays as it is where AVPlayer decodes it (`playsAsIs`). Otherwise it's converted by the server,
/// lossless ones to FLAC and the rest to AAC (or every track to AAC at a lower Stream quality). AVPlayer
/// can't stream those (a transcode has no length while it's made), so a converted track is fetched whole
/// into the cache (MusicCache) before it plays; the next one is fetched while this one plays. A track
/// whose original fails is tried once more converted.
@MainActor
@Observable
final class MusicPlayer {
    static let shared = MusicPlayer()

    /// A track in the queue. `key` is its place's own (a track can be queued twice).
    final class Entry: Identifiable {
        let key: Int
        let track: MusicTrack
        /// The stream's query when the server converts it ("" plays the original).
        var conversion: String
        /// The downloaded file it plays from (MusicDownloads), nil to fetch it from the server.
        var local: URL?
        /// Its cover: the download's saved one, else the server's.
        let cover: String?
        var id: Int { key }

        init(key: Int, track: MusicTrack, conversion: String, local: URL? = nil, cover: String? = nil) {
            self.key = key
            self.track = track
            self.conversion = conversion
            self.local = local
            self.cover = cover ?? track.cover
        }
    }

    enum Repeat { case off, all, one }

    private(set) var queue: [Entry] = []
    private(set) var index = -1
    private(set) var playing = false
    /// Seconds into the current track.
    private(set) var position: Double = 0
    /// Waiting for the track to arrive (a conversion being fetched, or buffering).
    private(set) var loading = false
    private(set) var shuffled = false
    private(set) var repeatMode = Repeat.off
    /// The library the queue was started from (Go to album and artist open there).
    private(set) var libraryId: String?
    /// The now-playing screen is open.
    var nowPlayingOpen = false
    /// A failure to show (a track that wouldn't play).
    var error: String?

    var current: Entry? { queue.indices.contains(index) ? queue[index] : nil }

    /// The server the queue plays from.
    private(set) var client: ServerClient?

    @ObservationIgnored private let player = AVQueuePlayer()
    @ObservationIgnored private var items: [ObjectIdentifier: Int] = [:] // player item → its entry's key
    @ObservationIgnored private var unshuffled: [Entry]?
    @ObservationIgnored private var nextKey = 1
    @ObservationIgnored private var reported: Set<Int> = []
    @ObservationIgnored private var observers: [NSKeyValueObservation] = []
    @ObservationIgnored private var timeObserver: Any?
    @ObservationIgnored private var loadToken = 0
    @ObservationIgnored private var ended = false
    /// What plays once the queue has played to its end (My Playlist's next video): a new queue or a stop drops it.
    @ObservationIgnored var then: (() -> Void)?
    /// Told a track's client path once it counts as played (which takes it off My Playlist).
    @ObservationIgnored var onPlayed: ((String) -> Void)?
    @ObservationIgnored private var retried: Set<Int> = [] // entries whose original failed, tried converted
    @ObservationIgnored private var artwork: (url: URL, art: MPMediaItemArtwork)?
    @ObservationIgnored private var playingWhenInterrupted = false

    private init() {
        player.actionAtItemEnd = .advance
        player.automaticallyWaitsToMinimizeStalling = true
        observers.append(player.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.itemChanged() }
        })
        observers.append(player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.statusChanged() }
        })
        timeObserver = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600), queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.tick() }
        }
        let center = NotificationCenter.default
        center.addObserver(forName: AVPlayerItem.failedToPlayToEndTimeNotification, object: nil, queue: .main) { [weak self] note in
            let item = note.object as? AVPlayerItem
            let message = (note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error)?.localizedDescription
            MainActor.assumeIsolated { if let item { self?.failed(item, message) } }
        }
        center.addObserver(forName: AVAudioSession.interruptionNotification, object: nil, queue: .main) { [weak self] note in
            let type = (note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt).flatMap(AVAudioSession.InterruptionType.init)
            let options = (note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt).map(AVAudioSession.InterruptionOptions.init)
            MainActor.assumeIsolated { self?.interrupted(began: type == .began, resume: options?.contains(.shouldResume) == true) }
        }
        center.addObserver(forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main) { [weak self] note in
            let reason = (note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt).flatMap(AVAudioSession.RouteChangeReason.init)
            // Headphones unplugged: the player paused itself
            guard reason == .oldDeviceUnavailable else { return }
            MainActor.assumeIsolated { self?.pause() }
        }
        setUpRemoteCommands()
    }

    /// A call, Siri or another app's audio paused the player (`began`); when it's over, music that was
    /// playing goes on if the system says so.
    private func interrupted(began: Bool, resume shouldResume: Bool) {
        if began {
            playingWhenInterrupted = playing
            if playing { pause() }
        } else if shouldResume, playingWhenInterrupted, current != nil {
            playingWhenInterrupted = false
            resume()
        }
    }

    // MARK: What plays as it is

    /// "original", or an AAC bitrate ("256k", "128k"): this phone's choice (Android's MusicPlayer.quality).
    static var quality: String {
        get { UserDefaults.standard.string(forKey: "music_quality") ?? "original" }
        set { UserDefaults.standard.set(newValue, forKey: "music_quality") }
    }

    /// ffprobe's codec names AVPlayer plays as they are; "" (a folder's file, not probed) is tried.
    nonisolated static func playsAsIs(_ codec: String) -> Bool {
        switch codec {
        case "", "mp3", "aac", "alac", "flac", "ac3", "eac3": return true
        case "pcm_s16le", "pcm_s24le", "pcm_s32le", "pcm_f32le", "pcm_u8", "pcm_s16be", "pcm_s24be", "pcm_s32be", "pcm_f32be": return true
        default: return false // Opus and Vorbis (in Ogg), WMA, APE, WavPack, DSD, a CD image's raw audio…
        }
    }

    nonisolated static func lossless(_ codec: String) -> Bool {
        ["flac", "alac", "ape", "wavpack", "tta", "cdda", "mlp", "truehd"].contains(codec)
            || codec.hasPrefix("pcm_") || codec.hasPrefix("dsd_")
    }

    /// The stream's query for a track ("" for the original), at a Stream quality.
    nonisolated static func conversion(for codec: String, quality: String) -> String {
        if quality != "original" { return "audiocodec=aac&bitrate=\(quality)" }
        if playsAsIs(codec) { return "" }
        return lossless(codec) ? "audiocodec=flac" : "audiocodec=aac&bitrate=256k"
    }

    /// The conversion for a track whose original wouldn't play: by its codec, else its name's extension.
    nonisolated static func fallback(for track: MusicTrack) -> String {
        let codec = track.codec ?? ""
        if !codec.isEmpty && codec != "flac" && codec != "alac" && !codec.hasPrefix("pcm_") {
            return lossless(codec) ? "audiocodec=flac" : "audiocodec=aac&bitrate=256k"
        }
        let ext = (track.path as NSString).pathExtension.lowercased()
        return lossless(codec) || ["flac", "wav", "aif", "aiff", "ape", "wv", "tta", "dsf", "dff", "m4a"].contains(ext)
            ? "audiocodec=flac" : "audiocodec=aac&bitrate=256k"
    }

    private func entries(_ tracks: [MusicTrack], _ client: ServerClient) -> [Entry] {
        let quality = Self.quality
        let downloads = MusicDownloads.shared
        return tracks.filter { !$0.isMissing }.map { t in
            defer { nextKey += 1 }
            let local = downloads.localFile(client, path: t.path)
            return Entry(key: nextKey, track: t, conversion: Self.conversion(for: t.codec ?? "", quality: quality), local: local,
                         cover: local == nil ? nil : downloads.localCover(client, path: t.path)?.absoluteString)
        }
    }

    // MARK: What the screens do

    /// Plays `tracks` from `start`, replacing the queue.
    func play(_ client: ServerClient, library: String?, _ tracks: [MusicTrack], start: Int = 0) {
        let list = entries(tracks, client)
        guard !list.isEmpty else { return }
        let wanted = tracks.indices.contains(start) ? tracks[start] : nil
        let first = wanted.flatMap { t in list.firstIndex { $0.track == t } } ?? 0
        then = nil
        self.client = client
        libraryId = library
        unshuffled = nil
        shuffled = false
        reported = []
        retried = []
        queue = list
        error = nil
        load(first, play: true)
    }

    /// Plays `tracks` in a random order.
    func shuffle(_ client: ServerClient, library: String?, _ tracks: [MusicTrack]) {
        play(client, library: library, tracks.shuffled())
    }

    /// Puts `tracks` after the current one (else plays them).
    func playNext(_ client: ServerClient, library: String?, _ tracks: [MusicTrack]) {
        insert(client, library: library, tracks, next: true)
    }

    /// Adds `tracks` at the end of the queue (else plays them).
    func addToQueue(_ client: ServerClient, library: String?, _ tracks: [MusicTrack]) {
        insert(client, library: library, tracks, next: false)
    }

    private func insert(_ client: ServerClient, library: String?, _ tracks: [MusicTrack], next: Bool) {
        // Another server or account starts a new queue (its sign-in and play reports are the queue's)
        guard !queue.isEmpty, self.client?.baseURL == client.baseURL,
              self.client?.claims.username == client.claims.username else {
            play(client, library: library, tracks)
            return
        }
        let list = entries(tracks, client)
        guard !list.isEmpty else { return }
        let at = next ? index + 1 : queue.count
        queue.insert(contentsOf: list, at: at)
        unshuffled?.append(contentsOf: list)
        prepareNext()
    }

    func toggle() {
        if playing { pause() } else { resume() }
    }

    func pause() {
        guard playing || player.rate != 0 else { return }
        player.pause()
        playing = false
        updateNowPlaying()
    }

    func resume() {
        guard current != nil else { return }
        if ended {
            load(0, play: true) // played to the end: from the top, as Android
            return
        }
        activateSession()
        if player.currentItem == nil {
            playing = true
            if !loading { load(index, play: true) } // else it plays once it's there
            return
        }
        player.play()
        playing = true
        updateNowPlaying()
    }

    func next() {
        guard let n = following(wrap: repeatMode != .off) else { return }
        load(n, play: true)
    }

    var hasNext: Bool { following(wrap: repeatMode == .all) != nil }

    /// The track before, or this one from its start when it's past 3 seconds.
    func previous() {
        if position > 3 || index <= 0 { seek(to: 0) } else { load(index - 1, play: true) }
    }

    /// Plays the queue's track at `i`.
    func skipTo(_ i: Int) {
        guard queue.indices.contains(i) else { return }
        load(i, play: true)
    }

    /// Seconds into the current track.
    func seek(to seconds: Double) {
        guard let e = current else { return }
        let at = min(max(seconds, 0), max(e.track.duration - 1, 0))
        position = at
        player.seek(to: CMTime(seconds: at, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
    }

    func cycleRepeat() {
        repeatMode = switch repeatMode {
        case .off: .all
        case .all: .one
        case .one: .off
        }
        prepareNext()
    }

    /// Shuffles the queue after the current track (it goes first), or puts it back in its order.
    func toggleShuffle() {
        guard let now = current else { return }
        if !shuffled {
            unshuffled = queue
            queue = [now] + queue.filter { $0 !== now }.shuffled()
            shuffled = true
        } else {
            let order = (unshuffled ?? []).filter { e in queue.contains { $0 === e } }
            let added = queue.filter { e in !order.contains { $0 === e } }
            queue = order + added
            unshuffled = nil
            shuffled = false
        }
        index = queue.firstIndex { $0 === now } ?? 0
        prepareNext()
    }

    /// Moves the queue's track at `from` to `to`.
    func move(_ from: Int, _ to: Int) {
        guard queue.indices.contains(from), queue.indices.contains(to), from != to else { return }
        let now = current
        queue.insert(queue.remove(at: from), at: to)
        index = queue.firstIndex { $0 === now } ?? index
        prepareNext()
    }

    /// Takes the queue's track at `i` out (the current one: the next plays).
    func remove(_ i: Int) {
        guard queue.indices.contains(i) else { return }
        let gone = queue.remove(at: i)
        unshuffled?.removeAll { $0 === gone }
        if queue.isEmpty { stop(); return }
        if i < index {
            index -= 1
            prepareNext()
        } else if i == index {
            if i < queue.count {
                load(i, play: playing)
            } else { // it was the last: played to the end
                loadToken += 1
                player.removeAllItems()
                items = [:]
                index = queue.count - 1
                loading = false
                finished()
            }
        } else {
            prepareNext()
        }
    }

    /// Empties the queue after the current track.
    func clearAfterCurrent() {
        guard index >= 0, index < queue.count - 1 else { return }
        let keep = Array(queue[...index])
        queue = keep
        unshuffled = unshuffled?.filter { e in keep.contains { $0 === e } }
        prepareNext()
    }

    /// Stops and empties the queue (the lock screen's player goes).
    func stop() {
        then = nil
        loadToken += 1
        player.pause()
        player.removeAllItems()
        items = [:]
        queue = []
        index = -1
        playing = false
        loading = false
        position = 0
        unshuffled = nil
        shuffled = false
        nowPlayingOpen = false
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    // MARK: The player's items

    /// The next track's place: the one after, or (`wrap`) the first after the last; with Repeat one, this one.
    private func following(wrap: Bool) -> Int? {
        guard index >= 0 else { return nil }
        if index + 1 < queue.count { return index + 1 }
        return wrap && !queue.isEmpty ? 0 : nil
    }

    private var upcoming: Int? { repeatMode == .one ? (index >= 0 ? index : nil) : following(wrap: repeatMode == .all) }

    /// Plays the queue's track at `i` from its start, replacing the player's items.
    private func load(_ i: Int, play: Bool) {
        guard queue.indices.contains(i), let client else { return }
        loadToken += 1
        let token = loadToken
        let e = queue[i]
        index = i
        position = 0
        ended = false
        reported.remove(e.key)
        player.removeAllItems()
        items = [:]
        updateNowPlaying()
        if play { activateSession() }
        playing = play
        loading = true
        Task {
            do {
                let item = try await makeItem(e, client)
                guard token == loadToken else { return }
                items[ObjectIdentifier(item)] = e.key
                player.insert(item, after: nil)
                loading = false
                if playing { player.play() } // a pause while it loaded holds
                updateNowPlaying()
                prepareNext()
            } catch {
                guard token == loadToken else { return }
                loading = false
                trackFailed(e, error.localizedDescription)
            }
        }
    }

    /// Makes the player's next item again (the queue, repeat or shuffle changed): the track after this one,
    /// fetched first when it's converted.
    private func prepareNext() {
        guard let client, let currentItem = player.currentItem else { return }
        for item in player.items() where item !== currentItem {
            player.remove(item)
            items[ObjectIdentifier(item)] = nil
        }
        guard let n = upcoming else { return }
        let e = queue[n]
        let token = loadToken
        Task {
            guard let item = try? await makeItem(e, client) else { return }
            // Still the one after, and nothing queued meanwhile
            guard token == loadToken, upcoming.map({ queue[$0] }) === e, player.currentItem === currentItem,
                  player.items().count == 1 else { return }
            items[ObjectIdentifier(item)] = e.key
            player.insert(item, after: currentItem)
        }
    }

    private func makeItem(_ e: Entry, _ client: ServerClient) async throws -> AVPlayerItem {
        if let local = e.local { return AVPlayerItem(url: local) }
        if e.conversion.isEmpty {
            let asset = OriginalLoader.asset(for: client.streamURL(for: e.track.path), token: client.token)
            return AVPlayerItem(asset: asset)
        }
        let file = try await MusicCache.shared.file(client, path: e.track.path, query: e.conversion)
        return AVPlayerItem(url: file)
    }

    /// The player went on to its next item (or ran out).
    private func itemChanged() {
        guard let item = player.currentItem else {
            guard current != nil, !loading else { return }
            if let n = upcoming, n != index || repeatMode == .one {
                load(n, play: playing) // its conversion wasn't there yet
            } else {
                finished()
            }
            return
        }
        guard let key = items[ObjectIdentifier(item)], let i = queue.firstIndex(where: { $0.key == key }) else { return }
        if i != index || repeatMode == .one {
            index = i
            position = 0
            reported.remove(key)
            updateNowPlaying()
            prepareNext()
        }
    }

    private func statusChanged() {
        let waiting = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
        if waiting != loading && player.currentItem != nil { loading = waiting }
        if let item = player.currentItem, item.status == .failed { failed(item, item.error?.localizedDescription) }
    }

    private func failed(_ item: AVPlayerItem, _ message: String?) {
        guard let key = items[ObjectIdentifier(item)], let e = queue.first(where: { $0.key == key }) else { return }
        trackFailed(e, message)
    }

    /// A track that wouldn't play: its original is tried once more converted; else the next one plays,
    /// as a CD player skips a bad track.
    private func trackFailed(_ e: Entry, _ message: String?) {
        guard let i = queue.firstIndex(where: { $0 === e }) else { return }
        if e.local != nil {
            e.local = nil // a download that won't play: the server's
            if i == index { load(i, play: true) } else { prepareNext() }
            return
        }
        if e.conversion.isEmpty, !retried.contains(e.key) {
            retried.insert(e.key)
            e.conversion = Self.fallback(for: e.track)
            if i == index { load(i, play: true) } else { prepareNext() }
            return
        }
        error = "Couldn't play \(e.track.title)" + (message.map { ": \($0)" } ?? "")
        guard i == index else { return }
        if i + 1 < queue.count { load(i + 1, play: true) } else { finished() }
    }

    /// The queue played to its end: Play starts it again from the top.
    private func finished() {
        if let next = then {
            stop()
            next()
            return
        }
        ended = true
        playing = false
        position = 0
        updateNowPlaying()
    }

    // Position every half second; a play counts once half the track (or 4 minutes) has played
    private func tick() {
        guard let e = current, player.currentItem != nil else { return }
        let seconds = player.currentTime().seconds
        if seconds.isFinite { position = seconds }
        guard playing, !reported.contains(e.key), e.track.duration > 0,
              position >= min(e.track.duration / 2, 240), let client else { return }
        reported.insert(e.key)
        let body = MusicPlayed(path: ServerClient.encodePath(e.track.path))
        let play = MusicPendingPlay(address: MusicDownloads.key(client).address, account: MusicDownloads.key(client).account, path: e.track.path)
        Task {
            do {
                try await client.send("POST", "/api/music/played", body: body)
                onPlayed?(play.path)
            } catch is URLError {
                MusicDownloads.shared.addPlay(play) // offline: sent once the server answers
            } catch {}
        }
    }

    private func activateSession() {
        let session = AVAudioSession.sharedInstance()
        if session.category != .playback || session.mode != .default {
            try? session.setCategory(.playback, mode: .default)
        }
        try? session.setActive(true)
    }

    // MARK: The lock screen and Control Center

    private func updateNowPlaying() {
        guard let e = current else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: e.track.title,
            MPMediaItemPropertyArtist: e.track.artist,
            MPMediaItemPropertyAlbumTitle: e.track.album,
            MPMediaItemPropertyPlaybackDuration: e.track.duration,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: position,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyPlaybackQueueIndex: index,
            MPNowPlayingInfoPropertyPlaybackQueueCount: queue.count,
            MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.audio.rawValue,
        ]
        let cover = e.cover?.hasPrefix("file:") == true ? URL(string: e.cover!) : client?.url(for: e.cover.map { sizedCover($0, 600) })
        if let cover, let artwork, artwork.url == cover { info[MPMediaItemPropertyArtwork] = artwork.art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
        if let cover, artwork?.url != cover, let client { fetchArtwork(cover, client) }
    }

    private func fetchArtwork(_ url: URL, _ client: ServerClient) {
        Task {
            let data = url.isFileURL ? try? Data(contentsOf: url) : try? await client.image(at: url)
            guard let data, let image = UIImage(data: data) else { return }
            let art = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
            artwork = (url, art)
            updateNowPlaying()
        }
    }

    private func setUpRemoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.resume() }
            return .success
        }
        c.pauseCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.pause() }
            return .success
        }
        c.togglePlayPauseCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.toggle() }
            return .success
        }
        c.nextTrackCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.next() }
            return .success
        }
        c.previousTrackCommand.addTarget { [weak self] _ in
            MainActor.assumeIsolated { self?.previous() }
            return .success
        }
        c.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let event = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            MainActor.assumeIsolated { self?.seek(to: event.positionTime) }
            return .success
        }
    }
}

/// Converted tracks, fetched whole before they play (AVPlayer can't stream a transcode of unknown length):
/// files in Caches/music named by a hash of the server, the track and the conversion, the oldest removed
/// past 1 GB. A fetch already running is shared.
final class MusicCache {
    static let shared = MusicCache()
    private var fetching: [String: Task<URL, Error>] = [:]
    private let limit: Int64 = 1 << 30

    private var folder: URL {
        let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0]
        return caches.appendingPathComponent("music", isDirectory: true)
    }

    /// The file's name: the hash, and the extension AVPlayer reads its type from.
    nonisolated static func fileName(server: String, path: String, query: String) -> String {
        let hash = SHA256.hash(data: Data("\(server)|\(path)|\(query)".utf8)).prefix(16).map { String(format: "%02x", $0) }.joined()
        return hash + (query.contains("audiocodec=flac") ? ".flac" : ".mp4")
    }

    func file(_ client: ServerClient, path: String, query: String) async throws -> URL {
        let name = Self.fileName(server: client.baseURL.absoluteString, path: path, query: query)
        let target = folder.appendingPathComponent(name)
        if FileManager.default.fileExists(atPath: target.path) {
            try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: target.path) // used now
            return target
        }
        if let running = fetching[name] { return try await running.value }
        let folder = folder
        let task = Task<URL, Error> {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            var request = URLRequest(url: client.streamURL(for: path, query: query))
            if let token = client.token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
            request.timeoutInterval = 120 // a converted DSD or CD track can take a while to start
            let (download, response) = try await client.session.download(for: request)
            let status = (response as? HTTPURLResponse)?.statusCode ?? 0
            guard (200..<300).contains(status) else {
                try? FileManager.default.removeItem(at: download)
                throw ServerError.http(status: status, message: "The server couldn't convert the track (\(status))")
            }
            try? FileManager.default.removeItem(at: target)
            try FileManager.default.moveItem(at: download, to: target)
            return target
        }
        fetching[name] = task
        defer { fetching[name] = nil }
        let url = try await task.value
        trim()
        return url
    }

    /// Keeps the folder under its limit, the files used longest ago going first.
    private func trim() {
        let keys: [URLResourceKey] = [.contentModificationDateKey, .fileSizeKey]
        guard let files = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: keys) else { return }
        var list = files.compactMap { url -> (URL, Date, Int64)? in
            guard let v = try? url.resourceValues(forKeys: Set(keys)) else { return nil }
            return (url, v.contentModificationDate ?? .distantPast, Int64(v.fileSize ?? 0))
        }
        var total = list.reduce(Int64(0)) { $0 + $1.2 }
        list.sort { $0.1 < $1.1 }
        for (url, _, size) in list where total > limit {
            try? FileManager.default.removeItem(at: url)
            total -= size
        }
    }
}
