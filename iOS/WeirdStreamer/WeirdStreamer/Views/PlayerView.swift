import SwiftUI
import AVKit
import AVFoundation
import MediaPlayer

// The phone player, as Android's PhoneVideoPlayer: the video on black (pinch to zoom, drag to
// pan, aspect ratio and rotation), and controls that show on a tap and hide after 5 seconds —
// Back, the title, the Transcode menu and Rotate along the top; −10 s, play/pause and +30 s, and
// frame steps, in the middle; trickplay frames, Aspect and Speed, the seek bar and times at the
// bottom; Skip Intro / Skip Credits above them. Picture in picture when you go home.

/// A transcode mode, as Android's transcodeModes.
struct TranscodeMode: Hashable {
    let name: String
    var isOriginal = false
    var auto = false
    var safe = false
    var bitrate: String? = nil
    var resolution: String? = nil
    var rate: Double = 0     // the most a size's stream takes of the connection, in bits a second, its audio too
    var smallAudio = false   // too small for the file's own surround audio: the server makes 5.1 of 192 or 256 kb/s
    var smallDolby = false   // of Dolby too, which the other sizes keep: converted, it may play at another level

    /// What the size's stream takes, with a surround Dolby track of `sound` bits a second kept (0: none, `dolbyRate`).
    func takes(_ sound: Double) -> Double {
        sound > 0 && smallAudio && !smallDolby ? (Double(bitrate?.dropLast() ?? "") ?? 0) * 1000 + sound : rate
    }

    /// The most a surround Dolby track takes, in bits a second: what the small sizes keep beside their video.
    static func dolbyRate(_ track: AudioTrackInfo?) -> Double {
        guard (track?.channels ?? 0) > 2 else { return 0 }
        return ["eac3": 768_000, "ac3": 640_000][track?.codec?.lowercased() ?? ""] ?? 0
    }

    /// The audio to ask the server for beside this mode's video: the track as it is where the phone plays it. The sizes
    /// keep only Dolby audio, which the last one converts to a lower rate in its own format: as AAC it would play louder,
    /// since only Dolby's carries a level that players turn it down by.
    func audio(_ track: AudioTrackInfo?) -> String {
        guard !safe else { return "audiocodec=aac&channels=2" }
        let codec = track?.codec?.lowercased() ?? "", dolby = ["ac3", "eac3"].contains(codec)
        if smallDolby, dolby, (track?.channels ?? 0) > 2 { return "audiocodec=" + codec }
        let keeps = rate > 0 ? dolby : bitrate == nil && resolution == nil && playableAudio.contains(codec)
        return keeps ? "audiocodec=copy" : "audiocodec=aac"
    }

    static let all: [TranscodeMode] = [
        .init(name: "Original", isOriginal: true),
        .init(name: "Compatibility (Auto)", auto: true),
        .init(name: "Compatibility (Safe)", safe: true),
        .init(name: "Quality -20%", bitrate: "80%"),
        .init(name: "Quality -35%", bitrate: "65%"),
        .init(name: "Quality -50%", bitrate: "50%"),
        // The sizes, for slow connections: Bandwidth.swift picks among them by itself. Android's and the web's are the same.
        .init(name: "1080p", bitrate: "5000k", resolution: "1080", rate: 5_640_000),
        .init(name: "720p", bitrate: "2500k", resolution: "720", rate: 3_140_000),
        .init(name: "480p", bitrate: "1200k", resolution: "480", rate: 1_456_000, smallAudio: true),
        .init(name: "360p", bitrate: "600k", resolution: "360", rate: 792_000, smallAudio: true),
        .init(name: "360p, smaller sound", bitrate: "600k", resolution: "360", rate: 792_000, smallAudio: true, smallDolby: true),
    ]
}

private let speeds: [Float] = [0.1, 0.25, 0.5, 1, 2, 4, 6, 8, 10, 12, 16, 32, 64]
private let aspectNames = ["Original", "16:9", "21:9", "4:3", "5:4", "1:1"]
private let aspectValues: [CGFloat?] = [nil, 16 / 9, 21 / 9, 4 / 3, 5 / 4, 1]

/// What iOS plays as it is: containers and codecs AVPlayer reads from a progressive stream.
private let playableContainers: Set<String> = ["mp4", "m4v", "mov"]
private let playableVideo: Set<String> = ["h264", "hevc", "mpeg4"]
private let playableAudio: Set<String> = ["aac", "mp3", "ac3", "eac3", "alac", "flac"]

@MainActor
@Observable
final class PlaybackModel {
    let request: PlayRequest
    /// The player, and the stream it changes to without a break.
    @ObservationIgnored private let streams = SeamlessStreams()
    var player: AVQueuePlayer { streams.player }
    @ObservationIgnored private var joining = false // a stream to go over to is being found
    private(set) var modeIndex = 0
    private(set) var isPlaying = false
    private(set) var isBuffering = true
    private(set) var failure: String?
    private(set) var position: Double = 0          // seconds, in the whole video
    private(set) var duration: Double = 0
    private(set) var trickplay: [TrickplayFrame] = []
    private(set) var segments: MediaSegments?
    private(set) var scenes: VideoScenes? // who's on screen when (nil: nobody recognised, another of a disc's titles or a download)
    /// Started from My Playlist: the entry after it, asked for as it starts (a finished one leaves the list).
    private var playlistNext: ContinueItem?
    private var hasNext: Bool {
        request.onPlaylist ? playlistNext != nil : nextDownload != nil || (download == nil && segments?.next != nil)
    }
    private(set) var copiesVideo = false
    private(set) var subtitles: ServerSubtitles?
    /// The file's audio tracks, as the server lists them, and the one chosen (the server's index;
    /// -1: the file's default). A track other than the default comes from the server (audio=N),
    /// as on the web: AVPlayer plays only the original's default track here.
    private(set) var audioTracks: [AudioTrackInfo] = []
    private(set) var audioTrack = -1
    /// A DVD image (.iso): always transcoded by the server, one title at a time, with the chosen
    /// angle and tracks; the Disc sheet changes them.
    let isDisc: Bool
    private(set) var disc: DiscInfo?
    private(set) var discTitle = 0          // 0: the main title
    private(set) var discAngle = 1
    private(set) var discAudio = 0
    private(set) var discSubtitle = -1
    @ObservationIgnored private var allTrickplay: TrickplayInfo?
    @ObservationIgnored private var allScenes: VideoScenes? // a disc's
    var speedIndex = 3
    var title: String

    /// Where the current stream starts in the video: transcodes are restarted at an offset.
    @ObservationIgnored private var offset: Double = 0
    @ObservationIgnored private var codecs: CodecsInfo?
    /// The download playing, when it's a file on this phone.
    @ObservationIgnored private(set) var download: Download?
    @ObservationIgnored private var originalByHand = false
    @ObservationIgnored private var videoFailed = false
    @ObservationIgnored private var modeByHand = false // a transcode mode picked: a slow connection doesn't change it
    @ObservationIgnored private var slowTask: Task<Void, Never>?
    @ObservationIgnored private var fullMode = 0 // the mode before a slow connection made it smaller
    /// What a slow connection just changed, to say over the picture.
    var slowNote: String?
    @ObservationIgnored private var timeToken: Any?
    @ObservationIgnored private var observations: [NSKeyValueObservation] = []
    @ObservationIgnored private var endToken: NSObjectProtocol?
    @ObservationIgnored private var lastReport = Date.distantPast
    @ObservationIgnored private var pendingSeek: Double?
    @ObservationIgnored private weak var model: AppModel?
    @ObservationIgnored private var relay: HLSRelay?
    /// A skip on its way to video the phone doesn't have yet, and the picture it stopped on.
    private(set) var skip: Skip?
    private(set) var frozen: UIImage?
    @ObservationIgnored private var skipWait: Task<Void, Never>?
    @ObservationIgnored private var opening = 0 // counts `open`s, so one overtaken stops
    @ObservationIgnored private var seeks = 0
    @ObservationIgnored private var seeking = false // until it's there the player still tells of the old place
    @ObservationIgnored weak var layer: AVPlayerLayer?
    /// Whether it plays, or will once a skip is there.
    var plays: Bool { skip?.plays ?? isPlaying }
    @ObservationIgnored var onFinished: (() -> Void)?

    var mode: TranscodeMode { TranscodeMode.all[modeIndex] }
    var isTranscoding: Bool { !mode.isOriginal }

    init(request: PlayRequest) {
        self.request = request
        self.title = request.title
        self.isDisc = request.localFile == nil && isDiscPath(request.path)
    }

    // MARK: Starting

    func start(model: AppModel) async {
        self.model = model
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        if let file = request.localFile {
            // A download: the file on this phone, as it is (it was made to play here), with the
            // subtitles, skip times and trickplay frames saved beside it.
            originalByHand = true
            modeIndex = 0
            if let d = DownloadManager.shared.download(atFile: file) {
                download = d
                codecs = DownloadExtras.codecs(d.id)
                if let length = codecs?.duration, length > 0 { duration = length }
                if let saved = DownloadExtras.subtitleTracks(d.id) {
                    let subs = ServerSubtitles(client: model.client, path: request.path, downloadId: d.id)
                    subs.setTracks(saved)
                    let remembered = model.setting(subtitleMemoryKey(model)).flatMap { label in subs.labels.firstIndex(of: label) }
                    // Else the one chosen when it was downloaded, else a forced text track.
                    let chosen = (d.subtitleTrack ?? -1) < 0 ? nil : subs.tracks.firstIndex { $0.index == d.subtitleTrack }
                    subs.select(remembered ?? chosen ?? subs.tracks.firstIndex { $0.forced == true && $0.isText } ?? -1)
                    subtitles = subs
                }
                trickplay = DownloadExtras.trickplay(d.id)
                segments = DownloadExtras.segments(d.id)
                if let t = segments?.metadata?.playerTitle { title = t }
            }
            if request.onPlaylist, let client = model.client {
                Task { // from My Playlist, what's next is the playlist's
                    let found: MediaSegments? = try? await client.get("/api/media/segments", query: [("path", ServerClient.encodePath(request.path)), ("playlist", "1")])
                    playlistNext = found?.next
                }
            }
            let item = AVPlayerItem(url: file)
            streams.play(item)
            pendingSeek = request.startAt > 0 ? request.startAt : nil
            observe(item)
            // A download kept whole plays the audio track it was downloaded with (its tracks are the server's, in order).
            if let d = download, let track = d.audioTrack, track >= 0, let count = d.audioTracks, count > 1 {
                Task {
                    if let group = try? await item.asset.loadMediaSelectionGroup(for: .audible), group.options.count == count {
                        item.select(group.options[track], in: group)
                    }
                }
            }
            player.rate = speeds[speedIndex]
            return
        }
        guard let client = model.client else { failure = "Not signed in."; return }
        watchBandwidth()
        let encoded = ServerClient.encodePath(request.path)
        if isDisc {
            // A disc: its titles, then the main one transcoded (a disc can't play as it is).
            disc = try? await client.get("/api/media/disc", query: [("path", encoded)])
            if let t = disc?.title(0) { duration = t.duration }
            subtitles = ServerSubtitles(client: client, path: request.path) // the title's tracks (useDisc)
            modeIndex = 1
            await open(at: request.startAt)
            if let info: TrickplayInfo = try? await client.get("/api/media/trickplay", query: [("path", encoded)]) {
                allTrickplay = info
                applyDiscTrickplay()
            }
            if let found: VideoScenes = try? await client.get("/api/media/scenes", query: [("path", encoded)]), !found.people.isEmpty {
                allScenes = found
                applyDiscTrickplay()
            }
            return
        }
        codecs = try? await client.get("/api/media/codecs", query: [("path", encoded)])
        if let d = codecs?.duration, d > 0 { duration = d }
        // Subtitles: the one chosen for this video before, else the one in the account's subtitle language (the
        // server's pick), else a forced text track, else off.
        let subs = ServerSubtitles(client: client, path: request.path)
        subs.setTracks(codecs?.subtitles ?? [])
        subs.setFonts(codecs?.fonts ?? [])
        let remembered = model.setting(subtitleMemoryKey(model)).flatMap { label in subs.labels.firstIndex(of: label) }
        let preferred = (codecs?.preferredSubtitle ?? -1) < 0 ? nil : subs.tracks.firstIndex { $0.index == codecs?.preferredSubtitle }
        subs.select(remembered ?? preferred ?? subs.tracks.firstIndex { $0.forced == true && $0.isText } ?? -1)
        subtitles = subs
        // Audio: the track chosen for this video before, else the one in the account's audio language, else the file's default.
        audioTracks = codecs?.audio ?? []
        if let label = model.setting(audioMemoryKey(model)), let i = audioLabels(audioTracks).firstIndex(of: label) {
            audioTrack = audioTracks[i].index ?? i
        } else if let p = codecs?.preferredAudio, p >= 0 {
            audioTrack = p
        }
        // As Android: the original unless this phone can't play it, then Compatibility (Auto).
        modeIndex = originalPlays() ? 0 : 1
        // A connection too slow for the file a while ago: a size that fits.
        if model.adjustBandwidth.forVideos,
           let size = Bandwidth.startSize(server: client.baseURL.absoluteString, rate: codecs?.bitrate ?? 0, sound: sound) {
            fullMode = modeIndex
            modeIndex = size
        }
        await open(at: request.startAt)
        Task {
            if let found: VideoScenes = try? await client.get("/api/media/scenes", query: [("path", encoded)]), !found.people.isEmpty {
                scenes = found
            }
        }
        Task {
            if let info: TrickplayInfo = try? await client.get("/api/media/trickplay", query: [("path", encoded)]) {
                trickplay = info.frames ?? []
            }
        }
        Task {
            if let found: MediaSegments = try? await client.get("/api/media/segments", query: [("path", encoded)] + (request.onPlaylist ? [("playlist", "1")] : [])) {
                segments = found
                if request.onPlaylist { playlistNext = found.next }
                if let t = found.metadata?.playerTitle { title = t }
            }
        }
    }

    /// Whether the file plays as it is here: its container and its video and default audio codecs.
    private func originalPlays() -> Bool {
        let ext = (request.path as NSString).pathExtension.lowercased()
        guard playableContainers.contains(ext) else { return false }
        if (subtitles?.burnIn ?? -1) >= 0 { return false } // a DVD picture track is burned into a transcode
        guard let codecs else { return true }
        if let v = codecs.video?.codec?.lowercased(), !playableVideo.contains(v) { return false }
        if let a = defaultAudio()?.codec?.lowercased(), !playableAudio.contains(a) { return false }
        if choosesOtherAudio { return false } // another track comes from the server
        return true
    }

    /// A connection that can't keep up: on from here in a size that fits, unless the mode was picked by hand; and
    /// back up once it can.
    private func watchBandwidth() {
        slowTask?.cancel()
        slowTask = Task { [weak self] in
            var watch = SlowWatch()
            var drain = DrainWatch()
            var join = JoinWatch()
            var arriving = ArrivalSpeed()
            var last: AVPlayerItem?
            let rise = RiseWatch(), check = RiseCheck()
            defer { rise.stop() }
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard let self, !Task.isCancelled else { return }
                if self.streams.lost(self.relay, now: ProcessInfo.processInfo.systemUptime) {
                    _ = await self.goOver(to: self.modeIndex, up: false, again: true)
                    continue
                }
                guard let model = self.model, model.adjustBandwidth.forVideos, !self.modeByHand else { continue }
                let time = ProcessInfo.processInfo.systemUptime
                arriving.tick(time, self.player.currentItem, relay: self.relay)
                let joined = last != nil && self.player.currentItem === last
                last = self.streams.coming?.item
                var seen = watch.tick(self.player, joined: joined, speed: arriving.now)
                if seen != nil, let coming = self.streams.coming {
                    // it stopped before the new size could take over: that size from here, or this one again
                    if !coming.up { self.goDown(to: coming.mode) }
                    await self.open(at: self.position)
                    continue
                }
                if let coming = self.streams.coming, let client = model.client,
                   let speed = join.tick(time, coming, left: self.streams.untilNext)
                    ?? check.tick(time, coming, left: self.streams.untilNext, client: client) {
                    // too slow for that size as well: a smaller one, or after going up the one that plays, from here on
                    let size = coming.up ? self.modeIndex : Bandwidth.smaller(than: coming.mode, rate: 0, speed: speed, share: Bandwidth.earlyShare, sound: self.sound)
                    guard let size else { continue }
                    self.streams.drop()
                    Bandwidth.remember(server: model.client?.baseURL.absoluteString ?? "", size: size, speed: speed, played: watch.played, sound: self.sound)
                    _ = await self.goOver(to: size, up: false)
                    continue
                }
                if self.streams.coming != nil || self.joining { continue } // on its way to another size
                if seen == nil, !self.isDisc, self.player.timeControlStatus == .playing, self.player.rate <= 1 {
                    let item = self.player.currentItem.map { AnyHashable(ObjectIdentifier($0)) }
                    seen = drain.tick(now: time, stream: item, loading: self.streams.loading(self.relay),
                                      pos: self.player.currentTime().seconds, arrived: self.streams.arrived(self.relay), evenly: self.relay == nil)
                        .map { SlowWatch.Slow(ratio: $0, played: watch.played, speed: arriving.now, early: true) }
                }
                guard let slow = seen else {
                    if let client = model.client {
                        rise.tick(self.player, client: client, relay: self.relay, smaller: { [weak self] in self?.smallerStream() },
                                  faster: { [weak self] in self?.goFaster($0) })
                    }
                    continue
                }
                let server = model.client?.baseURL.absoluteString ?? ""
                let rate = self.mode.isOriginal || self.copiesVideo ? self.codecs?.bitrate ?? 0 : self.mode.takes(self.sound)
                let speed = slow.speed(rate: rate)
                guard let size = Bandwidth.smaller(than: self.modeIndex, rate: rate, speed: speed, share: slow.share, sound: self.sound) else { continue }
                Bandwidth.remember(server: server, size: size, speed: speed, played: slow.played, sound: self.sound)
                // still playing: with a break only if it does stop
                if await self.goOver(to: size, up: false) || slow.early { continue }
                self.goDown(to: size)
                await self.open(at: self.position)
            }
        }
    }

    /// What plays when a slow connection made it smaller, for going back up; nil when it didn't.
    private func smallerStream() -> Smaller? {
        guard mode.rate > 0, !modeByHand else { return nil }
        // The original can't play another audio track or burned-in subtitles chosen meanwhile
        let full = isDisc || !originalPlays() ? max(fullMode, 1) : fullMode
        return Smaller(current: modeIndex, full: full, rate: codecs?.bitrate ?? 0, left: duration > 0 ? duration - position : .infinity, sound: sound)
    }

    /// The connection is fast enough again: on from here in mode `index`.
    private func goFaster(_ index: Int) {
        Task {
            let opened = opening
            if await goOver(to: index, up: true) || opened != opening { return }
            modeIndex = index
            slowNote = Bandwidth.note(up: true, mode: index, video: codecs?.video)
            await open(at: position)
        }
    }

    private func goDown(to size: Int) {
        if mode.rate <= 0 { fullMode = modeIndex }
        modeIndex = size
        slowNote = Bandwidth.note(up: false, mode: size, video: codecs?.video)
    }

    /// Has mode `index` take over a little ahead of what plays, without a break. False when that can't be done: a disc,
    /// too little video in hand, or no keyframe near enough.
    /// `again`: the same stream, whose connection was lost, from where what has arrived of it ends.
    private func goOver(to index: Int, up: Bool, again: Bool = false) async -> Bool {
        guard !isDisc, skip == nil, !joining, streams.coming == nil, let client = model?.client,
              let playing = player.currentItem, playing.status == .readyToPlay, pendingSeek == nil else { return false }
        joining = true
        defer { joining = false }
        let opened = opening, target = TranscodeMode.all[index]
        let now = { self.player.currentTime().seconds + self.offset }
        var ask = "", begins = 0.0
        if up {
            guard let join = await JoinPoint.up(pos: now(), copies: plan(target, start: "").copies, client: client, path: request.path)
            else { return false }
            (ask, begins) = join
        } else if again {
            guard duration <= 0 || duration - streams.arrived(relay) - offset > 2,
                  let join = await JoinPoint.again(pos: now(), arrived: streams.arrived(relay) + offset, copies: copiesVideo,
                                                   client: client, path: request.path) else { return false }
            (ask, begins) = join
        } else {
            // (a little before the end of an original's)
            guard let end = JoinPoint.down(pos: now(), arrived: streams.arrived(relay) + offset - (relay == nil ? 0.3 : 0)) else { return false }
            if duration > 0 && duration - end < 10 { return true } // nearly all of it is here
            begins = end
            ask = String(format: "%.2f", begins)
        }
        let plan = plan(target, start: ask)
        let url = client.streamURL(for: request.path, query: plan.query)
        var next: StreamSwitch
        if target.isOriginal {
            next = StreamSwitch(up: up, mode: index, item: AVPlayerItem(asset: OriginalLoader.asset(for: url, token: client.token)),
                                relay: nil, offset: 0, begins: begins, rate: codecs?.bitrate ?? 0)
        } else {
            guard let (item, relay) = try? await SeamlessStreams.relayed(url, token: client.token, length: duration - begins, next: true) else { return false }
            next = StreamSwitch(up: up, mode: index, item: item, relay: relay, offset: begins, begins: begins, copies: plan.copies,
                                rate: plan.copies ? codecs?.bitrate ?? 0 : target.takes(sound))
        }
        next.again = again
        // finding it took a moment: the player may have moved on
        guard opened == opening, skip == nil, player.currentItem === playing, begins - now() >= JoinPoint.margin(up: up) else {
            if let relay = next.relay { HLSServer.shared.remove(relay) }
            return false
        }
        streams.queue(next, offset: offset, relay: relay)
        return true
    }

    /// The stream that was coming plays now.
    private func tookOver() {
        guard let now = streams.tookOver() else { return }
        tearDownItem()
        if now.again {
            // nothing to say
        } else if now.up {
            modeIndex = now.mode
            slowNote = Bandwidth.note(up: true, mode: now.mode, video: codecs?.video)
        } else {
            goDown(to: now.mode)
        }
        copiesVideo = now.copies
        relay = now.relay
        offset = now.offset
        observe(now.item)
        statusChanged(now.item) // it may have failed before it was observed
    }

    private func defaultAudio() -> AudioTrackInfo? {
        codecs?.audio?.first { $0.default == true } ?? codecs?.audio?.first
    }

    /// The audio track the stream plays: the one chosen, else the default.
    /// What the audio track playing takes where a small size keeps it.
    private var sound: Double { TranscodeMode.dolbyRate(playingAudio()) }

    private func playingAudio() -> AudioTrackInfo? {
        audioTracks.first { $0.index == audioTrack } ?? defaultAudio()
    }

    /// The track the Audio menu checks: the one chosen, else the default.
    var shownAudioTrack: Int { audioTrack >= 0 ? audioTrack : (defaultAudio()?.index ?? -1) }

    /// Whether a track other than the file's default is chosen.
    private var choosesOtherAudio: Bool {
        audioTrack >= 0 && audioTrack != (defaultAudio()?.index ?? -1)
    }

    private var keepsAudio: Bool { mode.audio(playingAudio()) == "audiocodec=copy" }

    /// The stream's URL parameters for the mode, from `start` seconds.
    private func query(start: Double) -> String {
        let plan = plan(mode, start: start > 0 ? String(format: "%.2f", start) : "")
        if !mode.isOriginal { copiesVideo = plan.copies }
        return plan.query
    }

    /// The URL parameters for a stream in `mode` from `start` seconds ("": the beginning), and whether it copies the video.
    private func plan(_ mode: TranscodeMode, start: String) -> (query: String, copies: Bool) {
        if isDisc {
            var parts = ["transcode=1"]
            if let b = mode.bitrate { parts.append("bitrate=\(b)") }
            if let r = mode.resolution { parts.append("resolution=\(r)") }
            parts.append(mode.safe ? "audiocodec=aac&channels=2" : "audiocodec=aac")
            parts.append("title=\(discTitle)&angle=\(discAngle)&audio=\(discAudio)") // subtitles drawn over it
            if !start.isEmpty { parts.append("start=" + start) }
            return (parts.joined(separator: "&"), false)
        }
        if mode.isOriginal { return ("", false) }
        let video = codecs?.video
        let burn = subtitles?.burnIn ?? -1
        let copies = mode.auto && !videoFailed && burn < 0 && video?.codec == "h264"
            && ["yuv420p", "yuv420p", "yuvj420p"].contains(video?.pixFmt ?? "")
        var parts: [String] = []
        if copies {
            parts.append("transcode=audio")
        } else {
            parts.append("transcode=1")
            if let b = mode.bitrate { parts.append("bitrate=\(b)") }
            if let r = mode.resolution { parts.append("resolution=\(r)") }
        }
        parts.append(mode.audio(playingAudio()))
        if audioTrack >= 0 { parts.append("audio=\(audioTrack)") }
        if burn >= 0 { parts.append("subtitle=\(burn)") }
        if !start.isEmpty { parts.append("start=" + start) }
        return (parts.joined(separator: "&"), copies)
    }

    /// Opens the stream for the current mode at `start` seconds.
    private func open(at start: Double) async {
        guard let model, let client = model.client else { return }
        opening += 1
        let opened = opening
        if skip != nil { // asked for now, whoever asked
            skip?.started = true
            skipWait?.cancel()
        }
        tearDownItem()
        failure = nil
        isBuffering = true
        var begins = start
        if !mode.isOriginal {
            _ = query(start: start) // decides copiesVideo
            if copiesVideo, start > 0,
               let point: SeekPoint = try? await client.get("/api/media/seekpoint",
                                                            query: [("path", ServerClient.encodePath(request.path)),
                                                                    ("start", String(format: "%.2f", start))]),
               let s = point.start, s >= 0 {
                begins = s
            }
            guard opened == opening else { return } // another place or stream meanwhile
        }
        offset = mode.isOriginal ? 0 : begins
        position = start
        if isDisc, let t = disc?.title(discTitle) {
            // A disc's subtitles go with its stream: read as it reads the disc, from where it starts.
            subtitles?.useDisc(t, angle: discAngle, from: start, audio: discAudio)
        } else {
            subtitles?.useForcedLanguage(playingAudio()?.language) // a DVD track's forced lines, with none chosen
        }
        let url = client.streamURL(for: request.path, query: query(start: start))
        let item: AVPlayerItem
        if mode.isOriginal {
            // The file as it is, from the server in byte ranges (over HTTPS through the app, for
            // its kept certificate: OriginalLoader).
            item = AVPlayerItem(asset: OriginalLoader.asset(for: url, token: client.token))
        } else {
            do {
                let (relayed, relay) = try await SeamlessStreams.relayed(url, token: client.token, length: duration - begins)
                guard opened == opening else { HLSServer.shared.remove(relay); return }
                self.relay = relay
                item = relayed
            } catch {
                failure = error.localizedDescription
                isBuffering = false
                return
            }
        }
        streams.play(item)
        pendingSeek = mode.isOriginal && start > 0 ? start : nil
        seeks += 1 // the old stream's
        seeking = false
        observe(item)
        if skip.map({ $0.plays && !mode.isOriginal }) ?? true { player.rate = speeds[speedIndex] }
        if skip != nil { awaitSkip() }
    }

    private var observedAt = 0.0 // when the stream playing was opened
    private func observe(_ item: AVPlayerItem) {
        observedAt = ProcessInfo.processInfo.systemUptime
        observations = [
            item.observe(\.status, options: [.new]) { [weak self] item, _ in
                guard let self else { return }
                Task { @MainActor in self.statusChanged(item) }
            },
            player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
                guard let self else { return }
                Task { @MainActor in
                    self.isPlaying = player.timeControlStatus != .paused
                    self.isBuffering = player.timeControlStatus == .waitingToPlayAtSpecifiedRate
                }
            },
            player.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
                guard let self else { return }
                Task { @MainActor in self.tookOver() }
            },
        ]
        timeToken = player.addPeriodicTimeObserver(forInterval: CMTime(seconds: 0.5, preferredTimescale: 600),
                                                   queue: .main) { [weak self] time in
            MainActor.assumeIsolated { self?.tick(time) }
        }
        endToken = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item,
                                                          queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.ended() }
        }
    }

    private func statusChanged(_ item: AVPlayerItem) {
        switch item.status {
        case .readyToPlay:
            if duration <= 0, item.duration.seconds.isFinite { duration = item.duration.seconds }
            if let seek = pendingSeek {
                pendingSeek = nil
                seekPlayer(to: seek)
            }
        case .failed:
            Task { await recover(item.error) }
        default:
            break
        }
    }

    /// As Android: the original fails over to Compatibility (Auto) unless it was picked by hand;
    /// a copied video gets a transcode; then the player says it can't play the video.
    private func recover(_ error: Error?) async {
        let at = position
        if SeamlessStreams.ranDry(relay, since: observedAt) {
            await open(at: at) // the connection's doing, not the video's
        } else if mode.isOriginal && !originalByHand {
            modeIndex = 1
            await open(at: at)
        } else if copiesVideo && !videoFailed {
            videoFailed = true
            await open(at: at)
        } else {
            // The relay knows why better than AVPlayer (which only saw a failed playlist).
            failure = relay?.failed?.localizedDescription ?? error?.localizedDescription ?? "This video can't be played."
            isBuffering = false
        }
    }

    private func tick(_ time: CMTime) {
        if let coming = streams.coming, player.currentItem === coming.item { // its times are the new stream's
            tookOver()
            return
        }
        guard time.seconds.isFinite, pendingSeek == nil, skip == nil else { return }
        position = offset + time.seconds
        if Date().timeIntervalSince(lastReport) >= 5 { report(paused: !isPlaying, ended: false) }
    }

    private func ended() {
        if streams.coming != nil { return } // the next stream goes on
        let broke = relay?.broke == true && (duration <= 0 || duration - position > 2)
        if streams.cutShort || broke { // it was to, but was given up; or its connection was lost
            Task { await open(at: position) }
            return
        }
        report(paused: true, ended: true)
        onFinished?()
    }

    // MARK: Controls

    /// Plays a paused video, or pauses. With `rewinding` (Settings' "Rewind 5 seconds when
    /// resuming"), playing goes back up to 5 seconds first; returns how far, for the indicator.
    @discardableResult
    func togglePlay(rewinding: Bool = false) -> Double {
        if let skip { // for when it's there
            self.skip?.plays = !skip.plays
            if skip.started && !mode.isOriginal { player.rate = skip.plays ? 0 : speeds[speedIndex] }
            return 0
        }
        if player.timeControlStatus == .paused {
            let back = rewinding ? min(resumeRewindSeconds, position.rounded(.down)) : 0
            if back > 0 { seek(to: position - back) }
            if skip != nil {
                skip?.plays = true
                return 0
            }
            player.rate = speeds[speedIndex]
            return back
        } else {
            player.pause()
            report(paused: true, ended: false)
            return 0
        }
    }

    /// Plays on from a scene just picked, now or once its stream is here.
    func playFromScene() {
        if skip != nil { skip?.plays = true } else { player.rate = speeds[speedIndex] }
    }

    /// Goes to `target` seconds: at once where the player has the video (all of a transcode so far is on the phone,
    /// HLSRelay). Anywhere else the video stops with the press and shows where it's going (`skip`).
    func seek(to target: Double) {
        // a second short of the end: a stream from the end itself is empty
        let t = max(0, duration > 0 ? min(target, duration - 1) : target)
        if skip?.started != true && has(t) {
            let resumes = skip?.plays == true
            endSkip()
            position = t
            seekPlayer(to: t - offset)
            if resumes { player.rate = speeds[speedIndex] }
            return
        }
        if skip == nil {
            skip = Skip(from: position, target: t, plays: player.timeControlStatus != .paused)
            frozen = mode.isOriginal ? nil : picture() // an original's last picture stays by itself
        }
        skip?.target = t
        skip?.started = false
        position = t
        opening += 1 // a stream still being opened is for the last target
        player.pause()
        skipWait?.cancel()
        skipWait = Task { [weak self] in
            try? await Task.sleep(for: .milliseconds(500)) // after the last press
            guard !Task.isCancelled, let self, let t = self.skip?.target else { return }
            Task { await self.go(to: t) }
        }
    }

    private func seekPlayer(to seconds: Double) {
        seeks += 1
        let this = seeks
        seeking = true
        player.seek(to: CMTime(seconds: seconds, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            Task { @MainActor in
                if let self, self.seeks == this { self.seeking = false }
            }
        }
    }

    /// Asks for the place a skip goes to, once.
    private func go(to t: Double) async {
        // (an original ended early for another stream is opened again)
        guard mode.isOriginal, !streams.cutShort else { await open(at: t); return }
        skip?.started = true
        awaitSkip()
        if player.currentItem?.status == .readyToPlay {
            seekPlayer(to: t)
        } else {
            pendingSeek = t
        }
        // It plays once it's there (awaitSkip): playing already, the player says the seek is done before the picture is.
    }

    /// Ends the skip once the video is there, or can't be played.
    private func awaitSkip() {
        skipWait?.cancel()
        skipWait = Task { [weak self] in
            var landed: Double? // the player's time once it's there: it says it plays before it does
            while true {
                try? await Task.sleep(for: .milliseconds(100))
                guard !Task.isCancelled, let self, let skip = self.skip else { return }
                let ready = self.player.currentItem?.status == .readyToPlay && self.pendingSeek == nil && !self.seeking
                let now = self.player.currentTime().seconds
                if ready && landed == nil { landed = now }
                if ready && self.mode.isOriginal {
                    if skip.plays { self.player.rate = speeds[self.speedIndex] }
                    break
                }
                let moving = self.player.timeControlStatus == .playing && now > (landed ?? now) + 0.05
                let atEnd = self.duration > 0 && now + self.offset > self.duration - 0.5
                if self.failure != nil || ready && (moving || atEnd
                                                    || !skip.plays && self.player.currentItem?.isPlaybackLikelyToKeepUp == true) { break }
            }
            guard let self else { return }
            self.endSkip()
            self.isBuffering = self.player.timeControlStatus == .waitingToPlayAtSpecifiedRate // paused, nothing else says so
        }
    }

    private func endSkip() {
        skipWait?.cancel()
        skipWait = nil
        skip = nil
        frozen = nil
    }

    /// Whether the player has `t` (seconds into the file) without asking the server.
    private func has(_ t: Double) -> Bool {
        guard let item = player.currentItem, item.status == .readyToPlay, pendingSeek == nil else { return false }
        if let coming = streams.coming, t > coming.begins - 1 { return false } // the stream playing ends there
        if download != nil || request.localFile != nil { return true }
        let ranges = mode.isOriginal ? item.loadedTimeRanges : item.loadedTimeRanges + item.seekableTimeRanges
        return Skip.has(t - offset, in: ranges.map { ($0.timeRangeValue.start.seconds, $0.timeRangeValue.end.seconds) })
    }

    /// The picture on screen, to keep there while another stream opens (the layer goes black).
    private func picture() -> UIImage? {
        guard let pixels = layer?.displayedPixelBuffer() else { return nil }
        let image = CIImage(cvPixelBuffer: pixels)
        return CIContext().createCGImage(image, from: image.extent).map { UIImage(cgImage: $0) }
    }

    func step(frames: Int) {
        guard skip == nil else { return }
        player.pause()
        player.currentItem?.step(byCount: frames)
    }

    func chooseMode(_ index: Int) {
        modeByHand = true
        guard index != modeIndex, !(isDisc && TranscodeMode.all[index].isOriginal) else { return }
        if TranscodeMode.all[index].isOriginal { originalByHand = true }
        modeIndex = index
        videoFailed = false
        let at = position
        Task { await open(at: at) }
    }

    /// Turns a subtitle track on (or off: -1) and remembers it for this video. A DVD picture track
    /// is burned into the stream, so the stream restarts (as a transcode) where it was.
    func chooseSubtitle(_ index: Int) {
        guard let subtitles, let model else { return }
        let before = subtitles.burnIn
        subtitles.select(index)
        model.setSetting(subtitleMemoryKey(model), subtitles.labels.indices.contains(index) ? subtitles.labels[index] : "off")
        guard subtitles.burnIn != before else { return }
        if subtitles.burnIn >= 0 && mode.isOriginal { modeIndex = 1 }
        let at = position
        Task { await open(at: at) }
    }

    /// Deletes a downloaded subtitle (its track's key) from the server; what's remembered for this
    /// video follows its track, or is off when that was the one deleted. The error to show, if any.
    func deleteSubtitle(_ key: String) async -> String? {
        guard let subtitles, let model else { return nil }
        let remembered = model.setting(subtitleMemoryKey(model)).flatMap { subtitles.labels.firstIndex(of: $0) }
            .map { subtitles.tracks[$0].key }
        do {
            try await subtitles.delete(key: key)
        } catch {
            return error.localizedDescription
        }
        if let remembered {
            let now = subtitles.tracks.firstIndex { $0.key == remembered }
            model.setSetting(subtitleMemoryKey(model), now.map { subtitles.labels[$0] } ?? "off")
        }
        return nil
    }

    /// Plays audio track `index` (the server's) and remembers it for this video. The original
    /// plays only its default track, so another one switches it to Compatibility (Auto).
    func chooseAudio(_ index: Int) {
        guard let model, let i = audioTracks.firstIndex(where: { $0.index == index }) else { return }
        model.setSetting(audioMemoryKey(model), audioLabels(audioTracks)[i])
        guard index != shownAudioTrack || audioTrack < 0 else { return }
        let before = audioTrack
        audioTrack = index
        if mode.isOriginal {
            guard choosesOtherAudio else { return } // the default, which the original plays already
            modeIndex = 1
            originalByHand = false
        } else if before < 0 && !choosesOtherAudio {
            return // the default, which the stream plays already
        }
        let at = position
        Task { await open(at: at) }
    }

    private func audioMemoryKey(_ model: AppModel) -> String {
        "audio_choice_\(model.currentAddress ?? "")|\(request.path)"
    }

    /// The picture's shape, for drawing PGS subtitles on it.
    var videoAspect: CGFloat {
        guard let size = player.currentItem?.presentationSize, size.height > 0 else { return 0 }
        return size.width / size.height
    }

    private func subtitleMemoryKey(_ model: AppModel) -> String {
        "subtitle_choice_\(model.currentAddress ?? "")|\(request.path)"
    }

    func chooseSpeed(_ index: Int) {
        speedIndex = index
        if player.timeControlStatus != .paused { player.rate = speeds[index] }
    }

    /// The Transcode menu's line on what the stream does.
    var status: String? {
        guard let codecs else { return nil }
        let track = playingAudio()
        let ch = track?.channels ?? 0
        let channels = ch >= 8 ? " 7.1" : (ch >= 6 ? " 5.1" : "")
        let kept = "original" + (track?.codec.map { " (\($0.uppercased())\(channels))" } ?? "")
        if mode.isOriginal { return codecs.video == nil ? nil : "Video: original · Audio: \(kept)" }
        let smallDolby = !isDisc && mode.audio(track) != "audiocodec=aac"
        let audio = mode.safe ? "converted to stereo" : (keepsAudio ? kept : smallDolby ? "converted to a smaller \(track?.codec?.uppercased() ?? "")" : "converted to AAC")
        return "Video: " + (copiesVideo ? "copied" : "transcoded to H.264") + " · Audio: " + audio
    }

    /// Skip Intro or Skip Credits, while the position is in one.
    var skipPrompt: (label: String, to: Double, goesOn: Bool)? {
        if let intro = segments?.intro, position >= intro.start, position < intro.end - 1 {
            return ("Skip Intro", intro.end, false)
        }
        // the credits, or one of their later stretches (after a mid-credits scene)
        let stretches = [segments?.credits].compactMap { $0 } + (segments?.moreCredits ?? [])
        if let credits = stretches.first(where: { position >= $0.start && position < $0.end - 1 }) {
            // a scene after them (a film's mid-credits scene): on to their end, not the next video
            let goesOn = credits.sceneAfter != true && hasNext
            return ("Skip Credits", credits.end, goesOn)
        }
        return nil
    }

    /// Offline, the next episode is the next one downloaded: the server's next if it's on the
    /// phone, else the next downloaded in the same folder.
    private var nextDownload: Download? {
        guard let download else { return nil }
        let manager = DownloadManager.shared
        if let next = segments?.next, let d = manager.find(next.path), d.isDone, d.localURL != nil { return d }
        return manager.nextDownloaded(after: download)
    }

    /// Goes on to the next episode; false if there's none.
    @discardableResult
    func playNext(_ model: AppModel) -> Bool {
        if request.onPlaylist {
            guard let next = playlistNext else { return false }
            if next.track != nil { model.playing = nil } // the player closes for the songs
            // from this phone, as this one was, when it's here
            let here = download == nil ? nil : DownloadManager.shared.find(next.path).flatMap { $0.isDone ? $0.localURL : nil }
            model.playPlaylistItem(next, ask: false, file: here)
            return true
        }
        if let d = nextDownload, let file = d.localURL {
            model.playDownload(d, file: file)
            return true
        }
        if download == nil, let next = segments?.next {
            model.playContinue(next, ask: false) // streamed, as this one was
            return true
        }
        return false
    }

    // MARK: Discs

    /// Another title: it starts at its beginning, with the first angle and tracks.
    func chooseDiscTitle(_ number: Int) {
        guard let t = disc?.title(number), t.number != disc?.title(discTitle)?.number else { return }
        report(paused: true, ended: false)
        discTitle = number
        discAngle = 1
        discAudio = 0
        discSubtitle = -1
        subtitles?.select(-1)
        duration = t.duration
        applyDiscTrickplay()
        Task { await open(at: 0) }
    }

    func chooseDiscAngle(_ angle: Int) { discAngle = angle; restartDisc() }
    func chooseDiscAudio(_ index: Int) { discAudio = index; restartDisc() }
    /// Drawn over the stream: no restart.
    func chooseDiscSubtitle(_ index: Int) { discSubtitle = index; subtitles?.select(index) }

    private func restartDisc() {
        let at = position
        Task { await open(at: at) }
    }

    /// A disc's frames, and who's in them, are of its main feature: none while another title plays.
    private func applyDiscTrickplay() {
        let main = disc?.mainTitle
        func fits(_ made: Int) -> Bool { made == 0 || discTitle == made || (discTitle == 0 && (main == nil || main == made)) }
        if let info = allTrickplay { trickplay = fits(info.title ?? 0) ? (info.frames ?? []) : [] }
        if let found = allScenes { scenes = fits(found.title ?? 0) ? found : nil }
    }

    // MARK: Progress

    func report(paused: Bool, ended: Bool) {
        guard let model, position.isFinite else { return }
        lastReport = Date()
        let path = request.path, at = position, total = duration
        // The main title is 0 to the server even when picked by its number (as the web sends it).
        let title = discTitle == disc?.mainTitle ? 0 : discTitle
        Task { await model.recordProgress(path: path, position: at, duration: total, paused: paused, ended: ended, discTitle: title) }
    }

    func stop() {
        slowTask?.cancel()
        endSkip()
        opening += 1
        report(paused: true, ended: false)
        tearDownItem()
        player.pause()
        streams.play(nil)
    }

    private func tearDownItem() {
        streams.drop()
        if let relay { HLSServer.shared.remove(relay) }
        relay = nil
        if let timeToken { player.removeTimeObserver(timeToken) }
        timeToken = nil
        if let endToken { NotificationCenter.default.removeObserver(endToken) }
        endToken = nil
        observations.forEach { $0.invalidate() }
        observations = []
    }
}

/// A skip on its way: `from` where it began, `target` where it goes; `plays`: whether it plays once it's there;
/// `started`: the place has been asked for. As Android's `Skipper`.
struct Skip: Equatable {
    var from: Double
    var target: Double
    var plays: Bool
    var started = false

    /// "-30 · 20:55": how far, then where.
    var text: String {
        func clock(_ s: Int) -> String {
            s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
        }
        let by = Int((target - from).rounded())
        return (by < 0 ? "-" : "+") + (abs(by) < 60 ? "\(abs(by))" : clock(abs(by))) + " · " + clock(Int(target))
    }

    /// Whether `t` is in one of `ranges`, with half a second to go on from there.
    static func has(_ t: Double, in ranges: [(Double, Double)]) -> Bool {
        ranges.contains { t >= $0.0 && t <= $0.1 - 0.5 }
    }
}

/// Where a skip is going, over the dimmed picture: its preview frame, how far and the time. `aside`: in a low row near
/// the top, clear of the buttons in the middle.
struct SkipView: View {
    let skip: Skip
    let frames: [TrickplayFrame]
    let aside: Bool

    var body: some View {
        let layout = aside ? AnyLayout(HStackLayout(spacing: 16)) : AnyLayout(VStackLayout(spacing: 12))
        ZStack {
            Color.black.opacity(0.55).ignoresSafeArea()
            layout {
                if let frame = frames.last(where: { Double($0.time) <= skip.target }) ?? frames.first {
                    RemoteImage(relative: frame.url)
                        .frame(width: aside ? 104 : 200, height: aside ? 58.5 : 112.5)
                        .clipShape(RoundedRectangle(cornerRadius: 8))
                }
                Text(skip.text).font(.title2.weight(.medium)).monospacedDigit().foregroundStyle(.white)
                ProgressView().tint(.white)
            }
            .padding(.top, aside ? 84 : 0)
            .frame(maxHeight: .infinity, alignment: aside ? .top : .center)
        }
        .allowsHitTesting(false)
    }
}

/// The player's cover: the video playing, and the next one in its place when it goes on by itself (a player of
/// its own for each, without the cover closing between them).
struct PlayerHost: View {
    @Environment(AppModel.self) private var model
    @State private var last: PlayRequest? // still drawn while the cover closes

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let request = model.playing ?? last { PlayerView(request: request).id(request.id) }
        }
        .onChange(of: model.playing, initial: true) { if let now = model.playing { last = now } }
    }
}

struct PlayerView: View {
    @Environment(AppModel.self) private var model
    let request: PlayRequest

    @State private var playback: PlaybackModel
    @State private var showControls = true
    @State private var lastInteraction = Date()
    @State private var openMenu: PlayerMenu? // the Transcode, Audio or Subtitles list on screen
    @State private var aspectIndex = 0
    // Black bars that are part of the picture (a wide film in a 16:9 file) may go past the screen's edges, so the
    // picture itself fills it. Not with styled subtitles, which can be in them.
    @State private var blackBars = BlackBars()
    @State private var cropBars = true
    private var barsCropped: Bool { cropBars && blackBars.any && aspectIndex == 0 && playback.subtitles?.styled != true }
    @Environment(\.verticalSizeClass) private var verticalSize
    private var short: Bool { verticalSize == .compact } // a phone on its side: the controls are laid out lower
    @State private var rotation: Double = 0
    @State private var zoom: CGFloat = 1
    @State private var pinchBase: CGFloat = 1
    @State private var pan: CGSize = .zero
    @State private var panBase: CGSize = .zero
    @State private var scrubbing: Double?
    @State private var showSpeed = false
    @State private var showDisc = false
    @State private var showTiming = false
    @State private var scenePerson: ScenePerson? // someone in the paused scene, their window open
    @State private var showSubtitleSearch = false
    @State private var deletingSubtitle: (key: String, label: String)? // a downloaded one, asked about
    @State private var subtitleDeleteError: String?
    // Swipes (as Android's PhoneGestures), once the finger has moved `swipeStart`: sideways seeks
    // (started in the middle half of the height), applied on release; up and down set the brightness
    // (started in the left quarter of the width) or the volume (the right quarter) as the finger moves.
    @State private var swipe: PlayerSwipe?
    @State private var swipeCancelled = false   // a second finger came: this drag swipes no more
    @State private var swipeLast: CGSize = .zero // the drag's translation last time
    @State private var dragging = false
    @State private var swipeSeekFrom: Double = 0
    @State private var swipeSeekDelta: Double = 0
    @State private var swipeLevel: Double = 0
    @State private var swipeIndicator: SwipeIndicator?
    @State private var swipeHide: Task<Void, Never>?
    @State private var videoArea: CGSize = .zero
    @State private var bottomControlsTop: CGFloat = .infinity // global y; see `controls`
    @State private var brightnessBefore: CGFloat? // the screen's, given back when the player closes

    init(request: PlayRequest) {
        self.request = request
        _playback = State(initialValue: PlaybackModel(request: request))
    }

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
                .task(id: playback.trickplay) { blackBars = await BlackBars.find(playback.trickplay, client: model.client) }
            // The hidden system volume slider the swipe sets (it also keeps the volume pop-up away).
            // At the bottom, under the picture: anywhere above it, this UIKit view took the touches
            // meant for the controls, whatever SwiftUI's hit testing says.
            VolumeControl().frame(width: 1, height: 1).opacity(0.01).allowsHitTesting(false)
            GeometryReader { geo in
                let turned = rotation.truncatingRemainder(dividingBy: 180) != 0
                let size = turned ? CGSize(width: geo.size.height, height: geo.size.width) : geo.size
                ZStack {
                    VideoLayerView(player: playback.player, aspect: aspectValues[aspectIndex]) { [weak playback] in playback?.layer = $0 }
                    if let frozen = playback.frozen {
                        Image(uiImage: frozen).resizable()
                            .aspectRatio(aspectValues[aspectIndex], contentMode: .fit)
                    }
                    // ASS subtitles on the picture itself, through its zoom and rotation.
                    if let subtitles = playback.subtitles, subtitles.styled {
                        AssSubtitleView(subtitles: subtitles, position: { Int64(playback.position * 1000) },
                                        videoAspect: { playback.videoAspect })
                    }
                }
                    .frame(width: size.width, height: size.height)
                    .rotationEffect(.degrees(rotation))
                    .scaleEffect(zoom * (barsCropped ? blackBars.fit(size, aspect: playback.videoAspect) : 1))
                    .offset(pan)
                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
                Color.clear
                    .onAppear { videoArea = geo.size }
                    .onChange(of: geo.size) { _, now in videoArea = now }
            }
            .ignoresSafeArea()
            .contentShape(Rectangle())
            .onTapGesture { showControls.toggle(); lastInteraction = Date() }
            .gesture(MagnificationGesture()
                .onChanged {
                    endSwipe(cancelled: true) // a second finger: the swipe stops, the pinch zooms
                    zoom = max(1, min(pinchBase * $0, 5))
                }
                .onEnded { _ in
                    pinchBase = zoom
                    if zoom == 1 { pan = .zero; panBase = .zero }
                    if !dragging { swipeCancelled = false }
                })
            .simultaneousGesture(DragGesture(minimumDistance: 10, coordinateSpace: .global)
                .onChanged { drag in
                    dragging = true
                    if zoom > 1 {
                        pan = CGSize(width: panBase.width + drag.translation.width, height: panBase.height + drag.translation.height)
                    } else {
                        swipeMoved(drag)
                    }
                }
                .onEnded { _ in
                    panBase = pan
                    endSwipe(cancelled: false)
                    swipeCancelled = false
                    swipeLast = .zero
                    dragging = false
                })

            if let subtitles = playback.subtitles {
                SubtitleOverlay(subtitles: subtitles, position: { Int64(playback.position * 1000) },
                                videoAspect: { playback.videoAspect }, bottomPadding: showControls ? 160 : 32)
            }

            if let failure = playback.failure {
                VStack(spacing: 8) {
                    Text("Can't play this video").font(.headline)
                    Text(failure).font(.footnote).multilineTextAlignment(.center).opacity(0.8)
                }
                .foregroundStyle(.white).padding(24)
                .offset(y: 140) // below play/pause and the frame steps
            } else if let skip = playback.skip {
                SkipView(skip: skip, frames: playback.trickplay, aside: showControls)
            } else if playback.isBuffering {
                ProgressView().tint(.white).scaleEffect(1.4)
            }

            if showControls { controls.transition(.opacity) }

            if let note = playback.slowNote {
                SwipeIndicatorView(indicator: .seek(note)).allowsHitTesting(false)
                    .task(id: note) {
                        try? await Task.sleep(for: .seconds(4))
                        if !Task.isCancelled { playback.slowNote = nil }
                    }
            }
            if let swipeIndicator {
                SwipeIndicatorView(indicator: swipeIndicator).allowsHitTesting(false)
            }

            if showControls, let menu = openMenu, let list = pickList(menu) {
                PickListView(list: list, onPick: { i in
                    openMenu = nil
                    touch()
                    list.onPick(i)
                }, onDelete: { i in
                    openMenu = nil
                    touch()
                    list.onDelete?(i)
                }, onClose: { openMenu = nil; touch() })
            }

            if let asked = deletingSubtitle {
                PhoneDialog(title: "Delete this subtitle?", onDismiss: { deletingSubtitle = nil; touch() }) {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(asked.label)
                        Text("It's deleted for everyone.")
                        if let subtitleDeleteError { Text(subtitleDeleteError).foregroundStyle(.red) }
                    }
                    .font(.subheadline)
                } buttons: {
                    Button("Cancel") { deletingSubtitle = nil; touch() }.buttonStyle(PhoneSecondaryButtonStyle())
                    Button("Delete") {
                        Task {
                            subtitleDeleteError = await playback.deleteSubtitle(asked.key)
                            if subtitleDeleteError == nil { deletingSubtitle = nil }
                            touch()
                        }
                    }
                    .buttonStyle(PhoneButtonStyle(destructive: true))
                }
            }

            if showTiming, let subtitles = playback.subtitles {
                SubtitleTimingPanel(offsetMs: subtitles.offsetMs, onShift: { subtitles.shift($0); touch() },
                                    onClose: { showTiming = false; touch() })
                    .frame(maxHeight: .infinity, alignment: .top)
                    .padding(.top, 24).padding(.horizontal, 12)
            }

            if showSubtitleSearch, let subtitles = playback.subtitles {
                SubtitleSearchDialog(subtitles: subtitles, onDismiss: { showSubtitleSearch = false; touch() }) { index in
                    showSubtitleSearch = false
                    touch()
                    playback.chooseSubtitle(index)
                }
            }

            // Speed and the disc's choices: panels from the bottom in the player itself (as Android's
            // bottom sheets), not UIKit sheets, which left touches blocked after closing here.
            if showSpeed {
                PlayerPanel(onClose: { showSpeed = false }) { speedSheet }
            }
            if showDisc {
                PlayerPanel(onClose: { showDisc = false }) { discSheet }
            }

            // Who's on screen, while paused; a tap opens their window (over the player, as the panels above).
            if let scenes = playback.scenes {
                let here = scenes.at(playback.position)
                if !playback.isPlaying, !playback.isBuffering, playback.skip == nil, playback.failure == nil, playback.position > 0,
                   openMenu == nil, !showSpeed, !here.isEmpty {
                    SceneRow(people: here) { scenePerson = $0 }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .padding(.top, showControls ? 88 : 24).padding(.horizontal, 16)
                }
            }

            if let skip = playback.skipPrompt {
                Button {
                    if skip.goesOn {
                        playback.report(paused: true, ended: true)
                        playback.playNext(model)
                    } else {
                        playback.seek(to: skip.to)
                    }
                } label: {
                    Text(skip.label).font(.subheadline.weight(.semibold))
                }
                .buttonStyle(PhoneButtonStyle())
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                .padding(.trailing, 20)
                .padding(.bottom, showControls ? 150 : 40)
            }

            if let person = scenePerson, let scenes = playback.scenes {
                PersonSheet(cast: person.credit, scenes: PersonScenes(
                    heading: "Scenes in this video", starts: person.scenes, frames: playback.trickplay,
                    play: { playback.seek(to: Double($0)); playback.playFromScene() }, libraryId: scenes.libraryId,
                    openTitle: model.opensTitlePages(scenes.libraryId) ? { model.jumpToTitle(scenes.libraryId, kind: $0, id: $1) } : nil),
                    onClose: { scenePerson = nil; touch() })
                    .id(person.id)
            }
        }
        .statusBarHidden(!showControls)
        .persistentSystemOverlays(showControls ? .automatic : .hidden)
        .animation(.easeInOut(duration: 0.2), value: showControls)
        .task {
            let model = self.model
            let playback = self.playback
            playback.onFinished = {
                if !playback.playNext(model) { model.playing = nil }
            }
            Screensaver.shared.video = playback
            await playback.start(model: model)
        }
        .task(id: lastInteraction) {
            // A newer interaction cancels this wait: then the controls stay (the new task decides).
            do {
                try await Task.sleep(for: .seconds(max(1, lastInteraction.timeIntervalSinceNow + 5)))
            } catch { return }
            // An open menu keeps the controls up; closing it (a pick or a tap outside) starts the 5 s again.
            if playback.isPlaying && scrubbing == nil && !showDisc && !showSpeed && openMenu == nil { showControls = false }
        }
        .onDisappear {
            playback.stop()
            if let brightnessBefore { currentScreen?.brightness = brightnessBefore }
        }
    }

    private func touch() { lastInteraction = Date() }

    private var currentScreen: UIScreen? {
        UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.screen }.first
    }

    /// How far a finger moves before a swipe starts.
    private let swipeStart: CGFloat = 24

    /// A one-finger drag on the unzoomed picture: once it has moved `swipeStart`, sideways seeks if
    /// it started in the middle half of the height, up or down is brightness if it started in the
    /// left quarter of the width and volume in the right quarter; elsewhere it does nothing.
    private func swipeMoved(_ drag: DragGesture.Value) {
        guard !swipeCancelled, !showSpeed, !showDisc, videoArea.width > 0, videoArea.height > 0,
              !(showControls && drag.startLocation.y >= bottomControlsTop) else { return }
        let move = CGSize(width: drag.translation.width - swipeLast.width, height: drag.translation.height - swipeLast.height)
        swipeLast = drag.translation
        let kind: PlayerSwipe
        if let swipe {
            kind = swipe
        } else {
            guard hypot(drag.translation.width, drag.translation.height) >= swipeStart else { return }
            guard let started = swipeKind(start: drag.startLocation, moved: drag.translation, area: videoArea) else {
                swipeCancelled = true // outside the swipe areas: this drag does nothing
                return
            }
            kind = started
            swipe = kind
            swipeHide?.cancel()
            switch kind {
            case .seek:
                swipeSeekFrom = playback.position
                swipeSeekDelta = 0
            case .brightness:
                if brightnessBefore == nil { brightnessBefore = currentScreen?.brightness }
                swipeLevel = Double(currentScreen?.brightness ?? 0.5)
            case .volume:
                swipeLevel = Double(VolumeControl.level)
            }
            return
        }
        switch kind {
        case .seek:
            let duration = playback.duration
            guard duration > 0 else { return }
            // The screen's width is 90 seconds.
            swipeSeekDelta += move.width / videoArea.width * 90
            let target = min(max(swipeSeekFrom + swipeSeekDelta, 0), duration)
            swipeSeekDelta = target - swipeSeekFrom
            swipeIndicator = .seek(seekGestureText(delta: swipeSeekDelta, target: target))
        case .brightness, .volume:
            // The height of the picture's area goes from none to full.
            swipeLevel = min(max(swipeLevel - move.height / videoArea.height, 0), 1)
            if kind == .volume {
                VolumeControl.set(Float(swipeLevel))
            } else {
                currentScreen?.brightness = CGFloat(swipeLevel)
            }
            swipeIndicator = .level(volume: kind == .volume, level: swipeLevel)
        }
    }

    /// The swipe a drag makes, as Android's `swipeKind`: sideways in the middle half of the height
    /// seeks; up or down in the left quarter of the width is brightness, in the right quarter volume.
    private func swipeKind(start: CGPoint, moved: CGSize, area: CGSize) -> PlayerSwipe? {
        if abs(moved.width) > abs(moved.height) {
            return start.y >= area.height * 0.25 && start.y <= area.height * 0.75 ? .seek : nil
        }
        if start.x <= area.width * 0.25 { return .brightness }
        if start.x >= area.width * 0.75 { return .volume }
        return nil
    }

    /// The swipe ended (a lift, or a second finger: `cancelled`): a seek is applied unless cancelled,
    /// a level's indicator fades a moment after.
    private func endSwipe(cancelled: Bool) {
        if cancelled && swipe == nil && !swipeCancelled { swipeCancelled = true; return }
        guard let kind = swipe else { return }
        swipe = nil
        swipeLast = .zero
        if cancelled { swipeCancelled = true }
        if kind == .seek {
            let target = swipeSeekFrom + swipeSeekDelta
            if !cancelled, playback.duration > 0, abs(swipeSeekDelta) >= 0.5 { playback.seek(to: target) }
            swipeIndicator = nil
        } else {
            swipeHide?.cancel()
            swipeHide = Task {
                try? await Task.sleep(for: .milliseconds(700))
                if !Task.isCancelled { swipeIndicator = nil }
            }
        }
    }

    /// Resuming went back `back` seconds: shown as a swipe back would be, a moment longer.
    private func showResumeRewind(_ back: Double) {
        swipeIndicator = .seek(seekGestureText(delta: -back, target: playback.position))
        swipeHide?.cancel()
        swipeHide = Task {
            try? await Task.sleep(for: .milliseconds(1500))
            if !Task.isCancelled { swipeIndicator = nil }
        }
    }

    /// A panel opened from the controls (the Disc sheet): they stay up a while longer.
    private func holdControls() { lastInteraction = Date().addingTimeInterval(25) }

    /// A toolbar menu button: opens its list, or closes it if it's open.
    private func menuButton(_ menu: PlayerMenu, icon: String, tint: Color, label: String) -> some View {
        Button {
            openMenu = openMenu == menu ? nil : menu
            touch()
        } label: {
            Image(systemName: icon).font(.system(size: 22)).foregroundStyle(tint)
                .frame(width: 48, height: 48).contentShape(Rectangle())
        }
        .accessibilityLabel(label)
    }

    private func pickList(_ menu: PlayerMenu) -> PickList? {
        switch menu {
        case .transcode: return transcodeList
        case .audio: return playback.audioTracks.count > 1 ? audioList : nil
        case .subtitles: return playback.subtitles.map(subtitleList)
        }
    }

    /// Transcode: the modes (a check on the one in use), under what the stream does.
    private var transcodeList: PickList {
        PickList(header: playback.status,
                 items: TranscodeMode.all.enumerated().map { i, mode in
                     MenuItem(title: mode.name, checked: i == playback.modeIndex,
                              disabled: playback.isDisc && mode.isOriginal) // discs can't play as they are
                 },
                 onPick: { i in playback.chooseMode(i) })
    }

    @ViewBuilder private var aspectAndSpeed: some View {
        Button {
            // Crop bars (a video with black bars in its picture), then the shapes
            if barsCropped { cropBars = false }
            else {
                aspectIndex = (aspectIndex + 1) % aspectNames.count
                if aspectIndex == 0 { cropBars = true }
            }
            touch()
        } label: {
            Label(barsCropped ? "Crop bars" : aspectNames[aspectIndex], systemImage: "aspectratio").font(.caption.weight(.medium))
        }
        Button { showSpeed = true; touch() } label: {
            Label(speedLabel(speeds[playback.speedIndex]), systemImage: "speedometer").font(.caption.weight(.medium))
        }
    }

    private var controls: some View {
        ZStack {
            Color.black.opacity(0.4).ignoresSafeArea().allowsHitTesting(false)
            VStack(spacing: 0) {
                // Top: Back, the title (and the file under a show's or movie's name), Transcode, Rotate
                HStack(spacing: 4) {
                    PlayerIcon(system: "arrow.left", label: "Back") { model.playing = nil }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(playback.title).font(.headline).lineLimit(2)
                        if playback.title != fileName {
                            Text(fileName).font(.caption).opacity(0.8).lineLimit(1)
                        }
                    }
                    .padding(.leading, 8)
                    Spacer(minLength: 4)
                    menuButton(.transcode, icon: "slider.horizontal.below.rectangle",
                               tint: playback.isTranscoding ? .green : .white, label: "Transcode")
                    if playback.disc != nil {
                        // Disc: chapters, angles, tracks, titles
                        PlayerIcon(system: "opticaldisc", label: "Disc") { showDisc = true; holdControls() }
                    }
                    if playback.audioTracks.count > 1 {
                        menuButton(.audio, icon: "waveform", tint: .white, label: "Audio")
                    }
                    if let subtitles = playback.subtitles, !playback.isDisc { // a disc's are in its sheet
                        menuButton(.subtitles, icon: "captions.bubble",
                                   tint: subtitles.selected >= 0 ? .green : .white, label: "Subtitles")
                    }
                    if short { HStack(spacing: 16) { aspectAndSpeed }.foregroundStyle(.white) }
                    PlayerIcon(system: "rotate.right", label: "Rotate") {
                        rotation = (rotation + 90).truncatingRemainder(dividingBy: 360)
                        touch()
                    }
                }
                .padding(.horizontal, 16).padding(.vertical, short ? 4 : 16)
                Spacer()
                // Middle: −10 s, play/pause, +30 s; frame steps under them
                VStack(spacing: short ? 4 : 16) {
                    HStack(spacing: 48) {
                        PlayerIcon(system: "gobackward.10", label: "-10s", size: 40) {
                            playback.seek(to: playback.position - 10); touch()
                        }
                        PlayerIcon(system: playback.plays ? "pause.fill" : "play.fill", label: "Play/Pause", size: 56) {
                            let back = playback.togglePlay(rewinding: model.rewindOnResume); touch()
                            if back > 0 { showResumeRewind(back) }
                        }
                        PlayerIcon(system: "goforward.30", label: "+30s", size: 40) {
                            playback.seek(to: playback.position + 30); touch()
                        }
                    }
                    HStack(spacing: 64) {
                        PlayerIcon(system: "backward.end.fill", label: "Frame Back", size: 26) { playback.step(frames: -1); touch() }
                        PlayerIcon(system: "forward.end.fill", label: "Frame Forward", size: 26) { playback.step(frames: 1); touch() }
                    }
                }
                Spacer()
                // Bottom: trickplay, Aspect and Speed, the seek bar and times
                VStack(spacing: 0) {
                    if !playback.trickplay.isEmpty { trickplayRow }
                    if !short {
                    HStack(spacing: 16) {
                        Spacer()
                        aspectAndSpeed
                    }
                    .foregroundStyle(.white)
                    .padding(.bottom, 8)
                    }
                    Slider(value: Binding(get: { scrubbing ?? playback.position }, set: { scrubbing = $0; touch() }),
                           in: 0...max(playback.duration, 1)) { editing in
                        if !editing, let target = scrubbing {
                            playback.seek(to: target)
                            scrubbing = nil
                        }
                    }
                    .tint(.red)
                    HStack {
                        Text(longClock(scrubbing ?? playback.position))
                        Spacer()
                        Text(longClock(playback.duration))
                    }
                    .font(.caption2)
                }
                .padding(.horizontal, 16).padding(.vertical, short ? 4 : 16)
                // Where the bottom controls start: a drag there (the seek bar's track, which its
                // Slider lets through, the trickplay row) is theirs, never a swipe.
                .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { bottomControlsTop = $0 }
            }
            .foregroundStyle(.white)
        }
    }

    /// Audio: the file's tracks (a check on the one playing).
    private var audioList: PickList {
        let tracks = playback.audioTracks
        let labels = audioLabels(tracks)
        let indexes = tracks.enumerated().map { i, track in track.index ?? i }
        return PickList(header: nil,
                        items: labels.enumerated().map { i, label in
                            MenuItem(title: label, checked: indexes[i] == playback.shownAudioTrack)
                        },
                        onPick: { i in playback.chooseAudio(indexes[i]) })
    }

    /// Subtitles: Off and the tracks (a check on the one in use), then Timing and Search online.
    private func subtitleList(_ subtitles: ServerSubtitles) -> PickList {
        let labels = subtitles.labels
        var items = (-1..<labels.count).map { i in
            MenuItem(title: i < 0 ? "Off" : labels[i], checked: i == subtitles.selected, deletable: subtitles.canDelete(i))
        }
        let timing = subtitles.selectedTrack?.isText == true ? items.count : -1
        if timing >= 0 {
            items.append(MenuItem(title: "Timing: \(subtitleOffsetText(subtitles.offsetMs))", systemImage: "clock", dividerBefore: true))
        }
        let search = items.count
        items.append(MenuItem(title: "Search online…", systemImage: "magnifyingglass", dividerBefore: timing < 0))
        return PickList(header: nil, items: items, onPick: { i in
            if i == search { showSubtitleSearch = true }
            else if i == timing { showTiming = true }
            else { playback.chooseSubtitle(i - 1) }
        }, onDelete: { i in
            guard subtitles.canDelete(i - 1), let key = subtitles.tracks[i - 1].key else { return }
            subtitleDeleteError = nil
            deletingSubtitle = (key, labels[i - 1])
        })
    }

    private var trickplayRow: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(spacing: 4) {
                    ForEach(playback.trickplay, id: \.time) { frame in
                        Button { playback.seek(to: Double(frame.time)); touch() } label: {
                            ZStack(alignment: .bottomTrailing) {
                                Color.black
                                RemoteImage(relative: frame.url)
                                Text(longClock(Double(frame.time))).font(.caption2).foregroundStyle(.white)
                                    .padding(.horizontal, 2).background(.black.opacity(0.6))
                            }
                            .frame(width: 100, height: 72)
                            .clipShape(RoundedRectangle(cornerRadius: 4))
                        }
                        .buttonStyle(.plain)
                        .id(frame.time)
                    }
                }
                .padding(.horizontal, 8)
            }
            .frame(height: 72)
            .padding(.bottom, 8)
            .onChange(of: Int(playback.position) / 10) {
                guard Date().timeIntervalSince(lastInteraction) > 8,
                      let frame = playback.trickplay.first(where: { Double($0.time) >= playback.position }) else { return }
                withAnimation { proxy.scrollTo(frame.time, anchor: .leading) }
            }
        }
    }

    /// A DVD's chapters, angles, audio and subtitle tracks, and other titles; picking one
    /// restarts the stream there (Android's PhoneDiscSheet).
    @ViewBuilder
    private var discSheet: some View {
        if let disc = playback.disc, let title = disc.title(playback.discTitle) {
            let chapters = title.chapters ?? []
            let current = max(0, chapters.lastIndex { playback.position + 0.5 >= $0 } ?? 0)
            List {
                if chapters.count > 1 {
                    Section("Chapters") {
                        ForEach(Array(chapters.enumerated()), id: \.offset) { i, start in
                            discChoice("\(i + 1)   \(discClock(start))", selected: i == current) { playback.seek(to: start) }
                        }
                    }
                }
                if let angles = title.angles, angles > 1 {
                    Section("Angle") {
                        ForEach(1...angles, id: \.self) { a in
                            discChoice("Angle \(a) of \(angles)", selected: a == playback.discAngle) { playback.chooseDiscAngle(a) }
                        }
                    }
                }
                if let audio = title.audio, audio.count > 1 {
                    Section("Audio") {
                        ForEach(audio, id: \.index) { t in
                            discChoice("\(t.index + 1)   \(t.label)", selected: t.index == playback.discAudio) { playback.chooseDiscAudio(t.index) }
                        }
                    }
                }
                Section("Subtitles") {
                    discChoice("Off", selected: playback.discSubtitle < 0) { playback.chooseDiscSubtitle(-1) }
                    ForEach(title.subtitles ?? [], id: \.index) { t in
                        discChoice("\(t.index + 1)   \(t.label)", selected: t.index == playback.discSubtitle) { playback.chooseDiscSubtitle(t.index) }
                    }
                }
                if let titles = disc.titles, titles.count > 1 {
                    Section("Titles") {
                        ForEach(titles.sorted { $0.number < $1.number }, id: \.number) { t in
                            let main = t.number == disc.mainTitle ? "  (main)" : ""
                            discChoice("Title \(t.number)   \(discClock(t.duration))\(main)", selected: t.number == title.number) {
                                playback.chooseDiscTitle(t.number)
                            }
                        }
                    }
                }
            }
            .scrollContentBackground(.hidden)
            .background(Palette.panel)
            .foregroundStyle(Palette.text)

        }
    }

    private func discChoice(_ label: String, selected: Bool, action: @escaping () -> Void) -> some View {
        Button {
            showDisc = false
            action()
            touch()
        } label: {
            HStack(spacing: 12) {
                Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                    .foregroundStyle(selected ? Palette.accent : Palette.muted)
                Text(label).monospacedDigit()
                Spacer()
            }
        }
        .listRowBackground(Palette.panel)
    }

    private func discClock(_ seconds: Double) -> String {
        let s = Int(seconds)
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s % 3600 / 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
    }

    private var speedSheet: some View {
        List {
            ForEach(Array(speeds.enumerated()), id: \.offset) { i, speed in
                Button {
                    playback.chooseSpeed(i)
                    showSpeed = false
                } label: {
                    HStack {
                        Text(speedLabel(speed))
                        Spacer()
                        if i == playback.speedIndex { Image(systemName: "checkmark").foregroundStyle(Palette.accent) }
                    }
                }
                .listRowBackground(Palette.panel)
            }
        }
        .scrollContentBackground(.hidden)
        .background(Palette.panel)
        .foregroundStyle(Palette.text)

    }

    private var fileName: String { (request.path as NSString).lastPathComponent }

    private func speedLabel(_ speed: Float) -> String {
        speed == speed.rounded() ? "\(Int(speed)).0x" : "\(speed)x"
    }

    /// "0:12:34", as Android's player shows times.
    private func longClock(_ seconds: Double) -> String {
        let s = max(0, Int(seconds.isFinite ? seconds : 0))
        return String(format: "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
    }
}

/// One line of a player menu (PickList).
struct MenuItem: Equatable {
    var title: String
    var checked = false
    var disabled = false
    var systemImage: String? = nil
    var dividerBefore = false
    var deletable = false // a trash button at its end
}

/// The player's menus.
enum PlayerMenu { case transcode, audio, subtitles }

/// What a player menu lists, and what a pick does (by the line's index).
struct PickList {
    let header: String?
    let items: [MenuItem]
    let onPick: (Int) -> Void
    var onDelete: ((Int) -> Void)? = nil
}

/// A player menu's list, drawn by the player under its toolbar. Not a SwiftUI Menu: UIKit presents
/// that outside the player and never says when it closes without a pick, so the controls either
/// hid under an open menu (taking it with them) or stayed up after it closed. This one is the
/// player's own state (`openMenu`): the controls stay while it's open and hide 5 s after it closes.
/// A tap outside closes it.
struct PickListView: View {
    let list: PickList
    let onPick: (Int) -> Void
    let onDelete: (Int) -> Void
    let onClose: () -> Void

    var body: some View {
        ZStack(alignment: .topTrailing) {
            Color.black.opacity(0.001).ignoresSafeArea()
                .contentShape(Rectangle())
                .onTapGesture(perform: onClose)
            ViewThatFits(in: .vertical) {
                rows
                ScrollView { rows }
            }
            .frame(width: 290)
            .background(.ultraThinMaterial.opacity(0.95), in: RoundedRectangle(cornerRadius: 14))
            .background(Color.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 14))
            .frame(maxHeight: 520, alignment: .top) // longer lists scroll
            .padding(.top, 70).padding(.trailing, 12)
            .environment(\.colorScheme, .dark)
        }
    }

    private var rows: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let header = list.header {
                Text(header).font(.footnote).foregroundStyle(.white.opacity(0.7))
                    .padding(.horizontal, 16).padding(.vertical, 10)
                Divider().overlay(.white.opacity(0.2))
            }
            ForEach(list.items.indices, id: \.self) { i in
                let item = list.items[i]
                if item.dividerBefore { Divider().overlay(.white.opacity(0.2)) }
                HStack(spacing: 0) {
                    Button { onPick(i) } label: {
                        HStack(spacing: 12) {
                            Image(systemName: item.checked ? "checkmark" : (item.systemImage ?? "checkmark"))
                                .frame(width: 20)
                                .opacity(item.checked || item.systemImage != nil ? 1 : 0)
                            Text(item.title).multilineTextAlignment(.leading)
                            Spacer(minLength: 0)
                        }
                        .padding(.horizontal, 16).padding(.vertical, 12)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .foregroundStyle(.white.opacity(item.disabled ? 0.35 : 1))
                    .disabled(item.disabled)
                    if item.deletable {
                        Button { onDelete(i) } label: {
                            Image(systemName: "trash").foregroundStyle(.white)
                                .frame(width: 48, height: 44).contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .accessibilityLabel("Delete \(item.title)")
                    }
                }
            }
        }
    }
}

/// A white icon button on the video.
struct PlayerIcon: View {
    let system: String
    let label: String
    var size: CGFloat = 22
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(icon: system).font(.system(size: size)).foregroundStyle(.white)
                .frame(width: max(48, size + 8), height: max(48, size + 8))
                .contentShape(Rectangle()) // the whole square, not only the symbol's strokes (pause's gap, the disc's hole)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }
}

/// The video's layer, fit to the view or stretched to a chosen aspect ratio, with picture in
/// picture starting by itself when you go home.
struct VideoLayerView: UIViewRepresentable {
    let player: AVPlayer
    let aspect: CGFloat?
    var made: (AVPlayerLayer) -> Void = { _ in }

    func makeUIView(context: Context) -> PlayerLayerView {
        let view = PlayerLayerView()
        view.playerLayer.player = player
        view.backgroundColor = .black
        made(view.playerLayer)
        if AVPictureInPictureController.isPictureInPictureSupported(),
           let pip = AVPictureInPictureController(playerLayer: view.playerLayer) {
            pip.canStartPictureInPictureAutomaticallyFromInline = true
            context.coordinator.pip = pip
        }
        return view
    }

    func updateUIView(_ view: PlayerLayerView, context: Context) {
        if view.playerLayer.player !== player { view.playerLayer.player = player }
        view.aspect = aspect
        view.setNeedsLayout()
    }

    func makeCoordinator() -> Coordinator { Coordinator() }

    final class Coordinator { var pip: AVPictureInPictureController? }
}

final class PlayerLayerView: UIView {
    let playerLayer = AVPlayerLayer()
    var aspect: CGFloat?

    override init(frame: CGRect) {
        super.init(frame: frame)
        layer.addSublayer(playerLayer)
    }

    required init?(coder: NSCoder) { fatalError("not used") }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        if let aspect {
            // A chosen aspect ratio: the picture is stretched to it, as big as fits.
            playerLayer.videoGravity = .resize
            let w = min(bounds.width, bounds.height * aspect)
            let h = w / aspect
            playerLayer.frame = CGRect(x: (bounds.width - w) / 2, y: (bounds.height - h) / 2, width: w, height: h)
        } else {
            playerLayer.videoGravity = .resizeAspect
            playerLayer.frame = bounds
        }
        CATransaction.commit()
    }
}

/// A panel over the bottom of the player (up to two thirds of it) on a dimmed backdrop; a tap on
/// the backdrop or a swipe down on the panel closes it.
struct PlayerPanel<Content: View>: View {
    let onClose: () -> Void
    @ViewBuilder let content: Content
    @State private var drag: CGFloat = 0

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .bottom) {
                Color.black.opacity(0.4).ignoresSafeArea()
                    .contentShape(Rectangle())
                    .onTapGesture(perform: onClose)
                VStack(spacing: 0) {
                    Capsule().fill(Palette.muted.opacity(0.6)).frame(width: 40, height: 5).padding(.vertical, 8)
                        .frame(maxWidth: .infinity)
                        .contentShape(Rectangle())
                        .gesture(DragGesture()
                            .onChanged { drag = max(0, $0.translation.height) }
                            .onEnded { if $0.translation.height > 80 { onClose() }; drag = 0 })
                    content
                }
                .frame(maxHeight: geo.size.height * 0.66)
                .background(Palette.panel, in: UnevenRoundedRectangle(topLeadingRadius: 20, topTrailingRadius: 20))
                .background(Palette.background, in: UnevenRoundedRectangle(topLeadingRadius: 20, topTrailingRadius: 20))
                .offset(y: drag)
            }
            .ignoresSafeArea(edges: .bottom)
        }
        .transition(.move(edge: .bottom))
    }
}

// MARK: Swipe gestures

/// What a one-finger swipe on the player's picture does.
enum PlayerSwipe { case seek, brightness, volume }

/// Settings' "Rewind 5 seconds when resuming": how far resuming goes back first.
let resumeRewindSeconds: Double = 5

/// What a swipe shows while it lasts: the seek's text, or the brightness or volume level.
enum SwipeIndicator: Equatable {
    case seek(String)
    case level(volume: Bool, level: Double)
}

/// A seek's "+0:30 / 12:34": the jump, then where it lands.
func seekGestureText(delta: Double, target: Double) -> String {
    func clock(_ seconds: Double) -> String {
        let s = Int(abs(seconds))
        return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, (s % 3600) / 60, s % 60)
            : String(format: "%d:%02d", s / 60, s % 60)
    }
    return (delta < 0 ? "−" : "+") + clock(delta) + " / " + clock(target)
}

struct SwipeIndicatorView: View {
    let indicator: SwipeIndicator

    var body: some View {
        VStack(spacing: 10) {
            switch indicator {
            case .seek(let text):
                Text(text).font(.title2.weight(.medium)).monospacedDigit()
            case .level(let volume, let level):
                let percent = Int((level * 100).rounded())
                HStack(spacing: 10) {
                    Image(systemName: !volume ? "sun.max.fill" : percent == 0 ? "speaker.slash.fill" : "speaker.wave.2.fill")
                        .font(.system(size: 24))
                    Text("\(percent)%").font(.title3.weight(.medium)).monospacedDigit()
                }
                ProgressView(value: min(max(level, 0), 1))
                    .tint(.white)
                    .frame(width: 160)
            }
        }
        .foregroundStyle(.white)
        .padding(.horizontal, 20).padding(.vertical, 14)
        .background(.black.opacity(0.65), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// The system volume, set through an MPVolumeView kept on screen but invisible (iOS has no other
/// way for an app; it also keeps the system's volume pop-up away while the player is open).
struct VolumeControl: UIViewRepresentable {
    @MainActor private static weak var view: MPVolumeView?

    /// The output volume, 0 to 1.
    @MainActor static var level: Float { AVAudioSession.sharedInstance().outputVolume }

    @MainActor static func set(_ level: Float) {
        guard let slider = view?.subviews.compactMap({ $0 as? UISlider }).first else { return }
        slider.value = min(max(level, 0), 1)
        slider.sendActions(for: .valueChanged)
    }

    func makeUIView(context: Context) -> MPVolumeView {
        let view = MPVolumeView(frame: CGRect(x: 0, y: 0, width: 1, height: 1))
        Self.view = view
        return view
    }

    func updateUIView(_ uiView: MPVolumeView, context: Context) {}
}

/// A DVD: an image (.iso), or an unpacked disc's VIDEO_TS folder (listed by its parent folder's name).
func isDiscPath(_ path: String) -> Bool {
    let p = path as NSString
    return p.pathExtension.lowercased() == "iso" || p.lastPathComponent.uppercased() == "VIDEO_TS"
}
