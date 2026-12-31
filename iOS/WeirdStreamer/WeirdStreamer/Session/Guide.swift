import AVFoundation
import Foundation
import Observation
import SwiftUI

// The Guide (docs/GUIDE.md): live channels the server plans, as Android's GuideModel. A channel
// plays only what's on now, from where it is: no seeking, and a pause mutes instead. GuideView.swift
// draws the screen on it.

@MainActor
@Observable
final class GuideModel {
    static let halfHour: Int64 = 30 * 60 * 1000

    let client: ServerClient
    /// The library whose own Guide it is, nil the home screen's.
    let library: String?
    private(set) var data: GuideListings?
    private(set) var error: String?
    private(set) var channel: Int?
    private(set) var now: GuideNow?
    /// The program whose details show: the one chosen in the grid, else the channel's.
    var selected: (channel: GuideChannel, listing: GuideListing)?
    /// Whether something plays (a program or filler); nil between programs, where the card shows.
    private(set) var playing = false
    /// The picture's opacity (and, times the volume, its sound): the Guide channel's clips fade out over their last
    /// second, and what plays next fades in once it's ready (Android's CLIP_FADE_MS).
    private(set) var clipFade: Double = 1
    @ObservationIgnored private var fadeTask: Task<Void, Never>?
    static let clipFadeMs: Int64 = 1000
    var muted = false { didSet { player.isMuted = muted; music.isMuted = muted } }
    /// The program's voice-over while it plays (the program is lowered under it), for a report.
    private(set) var voiceOverOn: GuideVoiceOver?
    /// The credits squeezed into the corner beside what's next.
    private(set) var squeezed = false
    @ObservationIgnored private var voiceTask: Task<Void, Never>?
    /// Where the player's time 0 is in the file: a stream's start (0 for the file itself).
    @ObservationIgnored private var fileStart: Double = 0
    /// The Weather channel's forecast, while it's tuned.
    private(set) var weather: GuideWeather?
    @ObservationIgnored private var weatherAt = Date.distantPast
    /// The music under the Weather channel and the Guide channel's cards.
    let music = AVPlayer()
    @ObservationIgnored private var musicURL: URL?
    var fullscreen = false
    /// Shown for a few seconds after tuning: the channel's number (or the digits being typed), and its logo.
    private(set) var osd: String?
    private(set) var osdLogo: GuideChannel?
    /// The server's time, each second, for the time line.
    private(set) var clock: Int64 = 0

    /// The player, and the stream it changes to without a break.
    @ObservationIgnored private let streams = SeamlessStreams()
    var player: AVQueuePlayer { streams.player }
    @ObservationIgnored private var joining = false // a stream to go over to is being found
    @ObservationIgnored private var nextObservation: NSKeyValueObservation?
    @ObservationIgnored private var skew: Int64 = 0 // the server's clock less this one's
    @ObservationIgnored private var loop: Task<Void, Never>?
    @ObservationIgnored private var follow: Task<Void, Never>?
    @ObservationIgnored private var osdTask: Task<Void, Never>?
    @ObservationIgnored private var relay: HLSRelay?
    @ObservationIgnored private var fellBack = false
    @ObservationIgnored private var itemObservation: NSKeyValueObservation?
    @ObservationIgnored private var pauseObservation: NSKeyValueObservation?
    @ObservationIgnored private var streamKey = ""
    @ObservationIgnored private let lastKey: String

    /// Settings' "Mark Guide shows watched": a show that plays to its end on the tuned channel is marked watched.
    @ObservationIgnored private let marksWatched: Bool

    /// Settings' "Automatically adjust for low bandwidth", for the Guide (Bandwidth.swift).
    @ObservationIgnored private let adjusts: Bool
    /// The quality chosen, a place in TranscodeMode.all (0 the original, else a size), for every channel until the
    /// Guide closes; nil: automatic.
    private(set) var quality: Int?
    /// The size a slow connection brought the item down to by itself; 0 none.
    private var slowSize = 0
    /// What the item takes of the connection, in bits a second; 0 not known.
    @ObservationIgnored private var streamRate = 0.0
    @ObservationIgnored private var fileRate = 0.0 // the item's file's, the same way
    @ObservationIgnored private var fileCodecs: CodecsInfo? // the item's file's; nil when not known
    private var size: Int { quality ?? slowSize }

    var qualityName: String {
        if let quality { return TranscodeMode.all[quality].name }
        return slowSize > 0 ? "Auto (\(TranscodeMode.all[slowSize].name))" : "Automatic"
    }

    /// Whether a quality applies: a video plays (not a music channel's track).
    var hasQuality: Bool { now?.path != nil && now?.kind != "bumper" && now?.channel.kind != "music" }

    func chooseQuality(_ q: Int?) {
        guard q != quality else { return }
        quality = q
        slowSize = 0
        fellBack = false
        guard let n = now, let path = n.path, hasQuality else { return }
        Task { await play(n, path: path, transcode: false) }
    }

    /// The connection can't keep up with what plays: a smaller size from where the channel is (not for an item about
    /// to end, nor a quality chosen).
    private func tooSlow(_ slow: SlowWatch.Slow) {
        guard adjusts, quality == nil, hasQuality, let n = now, let path = n.path, n.end - serverNow() > 20_000 else { return }
        let speed = slow.speed(rate: streamRate)
        if let coming = streams.coming { // it stopped before the new size could take over: that size from here, or this one again
            if coming.up { again(n, path: path) } else { switchNow(coming.mode, up: false) }
            return
        }
        guard !joining, let smaller = Bandwidth.smaller(than: slowSize, rate: streamRate, speed: speed, share: slow.share, sound: sound) else { return }
        Bandwidth.remember(server: client.baseURL.absoluteString, size: smaller, speed: speed, played: slow.played, sound: sound)
        // still playing, and what's arrived lasts nearly to the item's end: only the next one starts smaller
        let ahead = streams.arrived(relay) - player.currentTime().seconds
        if player.timeControlStatus == .playing, Double(n.end - serverNow()) / 1000 < ahead + 10 { return }
        goTo(smaller, up: false, onlySeamless: slow.early) // still playing: with a break only if it does stop
    }

    /// The connection is too slow for the size that's to take over as well: a smaller one instead, or after going up the
    /// one that plays, from where what has arrived of it ends.
    private func joinTooSlow(_ coming: StreamSwitch, speed: Double, played: Double) {
        guard let size = coming.up ? slowSize : Bandwidth.smaller(than: coming.mode, rate: 0, speed: speed, share: Bandwidth.earlyShare, sound: sound) else { return }
        streams.drop()
        Bandwidth.remember(server: client.baseURL.absoluteString, size: size, speed: speed, played: played, sound: sound)
        goTo(size, up: false, onlySeamless: true)
    }

    /// Size `mode` from where the channel is, with the break that takes.
    private func switchNow(_ mode: Int, up: Bool) {
        guard let n = now, let path = n.path else { return }
        slowSize = mode
        if up { fellBack = false }
        showOsd(Bandwidth.note(up: up, mode: mode, video: fileCodecs?.video), nil)
        again(n, path: path)
    }

    private func again(_ n: GuideNow, path: String, transcode: Bool = false) {
        streamKey = ""
        Task { await play(n, path: path, transcode: transcode) }
    }

    /// Plays the item in size `mode` because of the connection: without a break when it can be done (as far behind the
    /// channel as it is by then), else from where the channel is.
    private func goTo(_ mode: Int, up: Bool, onlySeamless: Bool = false) {
        guard let n = now, let playing = player.currentItem else { return }
        joining = true
        Task {
            defer { joining = false }
            let same = { self.now?.start == n.start && self.now?.channel.number == n.channel.number
                && self.player.currentItem === playing && self.quality == nil }
            if let next = await nextStream(n, mode: mode, up: up) {
                if same(), next.begins - filePosition >= JoinPoint.margin(up: up) {
                    streams.queue(next, offset: fileStart, relay: relay)
                    return
                }
                if let relay = next.relay { HLSServer.shared.remove(relay) }
            }
            if same() && !onlySeamless { switchNow(mode, up: up) }
        }
    }

    /// The stream's connection was lost: the same goes on from the server where what has arrived of it ends, once it
    /// answers. When that plays out first: from where the channel is.
    private func goOnFromServer() {
        guard !joining, hasQuality, let n = now, let path = n.path, let playing = player.currentItem else { return }
        let left = Double(n.end - serverNow()) / 1000, ahead = streams.arrived(relay) - player.currentTime().seconds
        guard left > ahead + 1 else { return }
        if ahead < 0.5 { again(n, path: path, transcode: fellBack); return }
        joining = true
        Task {
            defer { joining = false }
            guard let next = await nextStream(n, mode: size, up: false, again: true) else { return }
            if now?.start == n.start, now?.channel.number == n.channel.number, player.currentItem === playing,
               next.begins - filePosition >= JoinPoint.margin(up: false) {
                streams.queue(next, offset: fileStart, relay: relay)
            } else if let relay = next.relay {
                HLSServer.shared.remove(relay)
            }
        }
    }

    /// Where in the item's file the player is, in seconds.
    private var filePosition: Double { fileStart + player.currentTime().seconds }

    /// The item in size `mode` as a stream that can take over from the one playing; nil: none can.
    private func nextStream(_ n: GuideNow, mode index: Int, up: Bool, again: Bool = false) async -> StreamSwitch? {
        let codecs = fileCodecs
        guard let path = n.path, codecs != nil || again, player.currentItem?.status == .readyToPlay else { return nil }
        let mode = TranscodeMode.all[index]
        let plan = plan(codecs, path: path, mode: mode, transcode: again && fellBack)
        var ask = "", begins = 0.0
        if up {
            guard let join = await JoinPoint.up(pos: filePosition, copies: plan.copies, client: client, path: path) else { return nil }
            (ask, begins) = join
        } else if again {
            guard let join = await JoinPoint.again(pos: filePosition, arrived: streams.arrived(relay) + fileStart, copies: plan.copies,
                                                   client: client, path: path) else { return nil }
            (ask, begins) = join
        } else {
            guard let end = JoinPoint.down(pos: filePosition, arrived: streams.arrived(relay) + fileStart - (relay == nil ? 0.3 : 0)) else { return nil }
            ask = String(format: "%.2f", end)
            begins = end
        }
        let key = again ? streamKey : Self.key(n, transcode: false, size: index)
        if plan.original {
            return StreamSwitch(up: up, mode: index, item: AVPlayerItem(asset: OriginalLoader.asset(for: client.streamURL(for: path), token: client.token)),
                                relay: nil, offset: 0, begins: begins, rate: codecs?.bitrate ?? 0, key: key)
        }
        guard let (item, relay) = try? await SeamlessStreams.relayed(client.streamURL(for: path, query: plan.query + "&start=" + ask),
            token: client.token, length: Double(n.end - serverNow()) / 1000 - (begins - filePosition), next: true) else { return nil }
        return StreamSwitch(up: up, mode: index, item: item, relay: relay, offset: begins, begins: begins, copies: plan.copies,
                            rate: plan.rate, key: key, again: again)
    }

    private static func key(_ n: GuideNow, transcode: Bool, size: Int) -> String {
        "\(n.channel.number)|\(n.start)|\(transcode)|\(size)"
    }

    /// The stream that was coming plays now.
    private func tookOver() {
        guard let next = streams.tookOver() else { return }
        if let relay { HLSServer.shared.remove(relay) }
        relay = next.relay
        fileStart = next.offset
        streamRate = next.rate
        streamKey = next.key
        if !next.again { slowSize = next.mode }
        if next.up { fellBack = false }
        observe(next.item, seekTo: nil)
        if next.item.status == .failed { playerFailed() }
        if !next.again { showOsd(Bandwidth.note(up: next.up, mode: next.mode, video: fileCodecs?.video), nil) }
    }

    /// What plays when a slow connection made it smaller, for going back up; nil when it didn't.
    private func smallerStream() -> Smaller? {
        guard adjusts, quality == nil, slowSize > 0, hasQuality, let n = now else { return nil }
        return Smaller(current: slowSize, full: 0, rate: fileRate, left: Double(n.end - serverNow()) / 1000, sound: sound)
    }

    /// The connection is fast enough again: mode `index` from where the channel is.
    private func goFaster(_ index: Int) {
        goTo(index, up: true)
    }

    init(client: ServerClient, library: String?, marksWatched: Bool = false, adjusts: Bool = false) {
        self.adjusts = adjusts
        self.client = client
        self.library = library
        self.marksWatched = marksWatched
        lastKey = "guideChannel:\(client.baseURL.absoluteString):\(library ?? "")"
        nextObservation = streams.player.observe(\.currentItem, options: [.new]) { [weak self] _, _ in
            guard let self else { return }
            Task { @MainActor in self.tookOver() }
        }
        // Live TV doesn't pause: a pause from outside (a headset's button, Control Center) mutes instead.
        pauseObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] player, _ in
            guard let self else { return }
            Task { @MainActor in
                guard self.playing, player.timeControlStatus == .paused,
                      player.currentItem?.status == .readyToPlay else { return }
                let item = player.currentItem
                if let item, item.duration.isNumeric, item.currentTime().seconds >= item.duration.seconds - 0.5 { return } // its end
                self.muted = true
                player.play()
            }
        }
    }

    func serverNow() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) + skew }

    private var libQuery: [(String, String)] { library.map { [("lib", $0)] } ?? [] }

    /// Loads the grid and tunes to the last channel watched here (else the first); keeps the grid current.
    func start() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        loop = Task { [weak self] in
            guard let self else { return }
            await self.loadGrid()
            if let channels = self.data?.channels, !channels.isEmpty, self.channel == nil {
                let last = UserDefaults.standard.object(forKey: self.lastKey) as? Int
                self.tune((channels.first { $0.number == last } ?? channels[0]).number)
            }
            var watch = SlowWatch()
            var drain = DrainWatch()
            var join = JoinWatch()
            var arriving = ArrivalSpeed()
            var last: AVPlayerItem?
            let rise = RiseWatch(), check = RiseCheck()
            defer { rise.stop() }
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(1))
                self.clock = self.serverNow()
                let time = ProcessInfo.processInfo.systemUptime
                arriving.tick(time, self.player.currentItem, relay: self.relay)
                let joined = last != nil && self.player.currentItem === last
                last = self.streams.coming?.item
                if self.streams.lost(self.relay, now: time) {
                    self.goOnFromServer()
                } else if let slow = watch.tick(self.player, joined: joined, speed: arriving.now) {
                    self.tooSlow(slow)
                } else if let coming = self.streams.coming {
                    let left = self.streams.untilNext
                    if let speed = join.tick(time, coming, left: left) ?? check.tick(time, coming, left: left, client: self.client) { self.joinTooSlow(coming, speed: speed, played: watch.played) }
                } else if self.streams.coming == nil && !self.joining {
                    if self.hasQuality, self.player.timeControlStatus == .playing,
                       let ratio = drain.tick(now: time,
                                              stream: self.player.currentItem.map { AnyHashable(ObjectIdentifier($0)) },
                                              loading: self.streams.loading(self.relay), pos: self.player.currentTime().seconds,
                                              arrived: self.streams.arrived(self.relay), evenly: self.relay == nil) {
                        self.tooSlow(SlowWatch.Slow(ratio: ratio, played: watch.played, speed: arriving.now, early: true))
                        continue
                    }
                    rise.tick(self.player, client: self.client, relay: self.relay, smaller: { [weak self] in self?.smallerStream() },
                              faster: { [weak self] in self?.goFaster($0) })
                }
                if let from = self.data?.from, self.serverNow() >= from + Self.halfHour { await self.loadGrid() }
            }
        }
    }

    /// Loads the grid from the current half hour, keeping as many hours as were loaded (at least 3½).
    func loadGrid() async {
        let first = serverNow() / Self.halfHour * Self.halfHour
        let hours = max(3.5, Double((data?.to ?? 0) - first) / 3_600_000)
        do {
            let grid: GuideListings = try await client.get("/api/guide", query: libQuery + [("hours", String(hours))])
            skew = grid.now - Int64(Date().timeIntervalSince1970 * 1000)
            data = grid
            error = nil
        } catch {
            if data == nil { self.error = errorText(error) }
        }
    }

    @ObservationIgnored private var extending = false

    /// Loads the next 3 hours onto the grid (scrolled near its end), up to as far as the plan reaches.
    func extendGrid() {
        guard let d = data, !extending, d.until.map({ d.to < $0 }) ?? true else { return }
        extending = true
        Task {
            defer { extending = false }
            guard let more: GuideListings = try? await client.get("/api/guide",
                query: libQuery + [("hours", "3"), ("from", "\(d.to)")]), data?.to == d.to else { return }
            var grid = d
            grid.to = more.to
            grid.until = more.until
            let byNumber = Dictionary((more.channels ?? []).map { ($0.number, $0) }, uniquingKeysWith: { a, _ in a })
            grid.channels = d.channels?.map { c in
                var c = c
                let have = c.listings ?? []
                // a program across the boundary comes in both: kept once
                let add = (byNumber[c.number]?.listings ?? []).filter { a in !have.contains { $0.start == a.start } }
                c.listings = have + add
                return c
            }
            data = grid
        }
    }

    /// A channel's logo, width pixels wide in color ("rrggbb"), transparent around it.
    func logoPath(_ c: GuideChannel, width: Int, color: String = "ffffff") -> String? {
        guard let logo = c.logo, !logo.isEmpty else { return nil }
        return "\(logo)&w=\(width)&color=\(color)"
    }

    /// Tunes to a channel: plays what it airs now, from where it is.
    func tune(_ number: Int) {
        let changed = channel != number
        channel = number
        UserDefaults.standard.set(number, forKey: lastKey)
        if changed { showOsd("\(number)", data?.channels?.first { $0.number == number }) }
        follow?.cancel()
        follow = Task { [weak self] in await self?.follow(number) }
    }

    /// The next or previous channel in the grid's order.
    func surf(_ step: Int) {
        guard let channels = data?.channels, !channels.isEmpty else { return }
        let i = channels.firstIndex { $0.number == channel } ?? 0
        tune(channels[((i + step) % channels.count + channels.count) % channels.count].number)
    }

    private func showOsd(_ text: String, _ c: GuideChannel?) {
        osd = text
        osdLogo = c
        osdTask?.cancel()
        osdTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(4))
            guard !Task.isCancelled else { return }
            self?.osd = nil
            self?.osdLogo = nil
        }
    }

    // Follows the channel: what it airs, and when that ends, what's next.
    private func follow(_ number: Int) async {
        while !Task.isCancelled && channel == number {
            fadeTask?.cancel()
            let n: GuideNow
            do {
                n = try await client.get("/api/guide/now", query: [("channel", "\(number)")] + libQuery)
            } catch {
                guard !Task.isCancelled else { return }
                now = nil
                stopItem()
                if case ServerError.http(503, _) = error { self.error = "This channel isn't planned yet" } else { self.error = errorText(error) }
                try? await Task.sleep(for: .seconds(30))
                continue
            }
            guard !Task.isCancelled && channel == number else { return }
            skew = n.serverTime - Int64(Date().timeIntervalSince1970 * 1000)
            // A show that just played to its end on this channel, with the setting on: marked watched
            if marksWatched, let ended = now, ended.kind == "program", ended.channel.number == number,
               ended.channel.kind == nil, n.start >= ended.end {
                markWatched(channel: number, start: ended.start)
            }
            now = n
            fellBack = false
            slowSize = 0
            // the details follow the channel unless something else on it was picked
            if let c = data?.channels?.first(where: { $0.number == number }),
               let l = c.listings?.first(where: { $0.start <= n.start && n.start < $0.end }),
               selected?.channel.number != number || (selected?.listing.end ?? 0) <= serverNow() {
                selected = (c, l)
            }
            if n.channel.kind == "weather" { Task { await loadWeather() } }
            // The Weather channel and the Guide channel's cards are drawn, with music; the rest plays
            if n.channel.kind == "weather" || (n.channel.kind == "guide" && n.kind == "promo") {
                stopItem()
                playMusic(n)
            } else if let path = n.path, n.kind != "bumper" {
                stopMusic()
                await play(n, path: path, transcode: false)
            } else {
                stopMusic()
                stopItem()
            }
            scheduleVoiceOver(n)
            scheduleClipFade(n)
            let wait = max(n.end - serverNow(), 0) + 50
            try? await Task.sleep(for: .milliseconds(wait))
        }
    }

    /// Plays an item: the file itself, seeked, where this phone plays it; else the server's stream
    /// from where the channel is (the video copied when it can be, the audio kept when it plays here).
    private func play(_ n: GuideNow, path: String, transcode: Bool) async {
        if n.channel.kind == "music" {
            let key = "\(n.channel.number)|\(n.start)|\(transcode)"
            if key == streamKey && playing { return }
            await playTrack(n, path: path, transcode: transcode, key: key)
            return
        }
        let codecs: CodecsInfo? = transcode ? nil
            : try? await client.get("/api/media/codecs", query: [("path", ServerClient.encodePath(path))])
        guard !Task.isCancelled && channel == n.channel.number else { return }
        // A connection too slow for the file a while ago: a size that fits, from the start.
        if adjusts, quality == nil, slowSize == 0, !transcode {
            slowSize = Bandwidth.startSize(server: client.baseURL.absoluteString, rate: codecs?.bitrate ?? 0, sound: Self.sound(codecs)) ?? 0
        }
        let mode = TranscodeMode.all[size]
        let key = Self.key(n, transcode: transcode, size: size)
        if key == streamKey && playing { return }
        stopItem()
        streamKey = key
        fileRate = codecs?.bitrate ?? 0
        fileCodecs = codecs
        let plan = plan(codecs, path: path, mode: mode, transcode: transcode)
        streamRate = plan.rate
        // where the server said it is in the file, plus the time since
        let offset = max((n.offset ?? 0) + Double(serverNow() - n.serverTime) / 1000, 0)
        let item: AVPlayerItem
        fileStart = 0
        if plan.original {
            // The file as it is, in byte ranges through the app (for the server's kept certificate).
            item = AVPlayerItem(asset: OriginalLoader.asset(for: client.streamURL(for: path), token: client.token))
            observe(item, seekTo: offset)
        } else {
            var query = plan.query
            if offset > 1 {
                query += "&start=" + String(format: "%.2f", offset)
                fileStart = offset
            }
            do {
                let (relayed, relay) = try await SeamlessStreams.relayed(client.streamURL(for: path, query: query), token: client.token,
                                                                         length: Double(n.end - serverNow()) / 1000)
                guard streamKey == key else { HLSServer.shared.remove(relay); return }
                self.relay = relay
                item = relayed
            } catch {
                self.error = error.localizedDescription
                return
            }
            observe(item, seekTo: nil)
        }
        streams.play(item)
        player.isMuted = muted
        playing = true
        player.play()
    }

    /// What a file's audio takes where a small size keeps it (TranscodeMode.dolbyRate).
    private static func sound(_ codecs: CodecsInfo?) -> Double {
        TranscodeMode.dolbyRate(codecs?.audio?.first { $0.default == true } ?? codecs?.audio?.first)
    }
    private var sound: Double { Self.sound(fileCodecs) }

    /// How a file plays in `mode`: as it is, or the server's stream (its URL parameters, without where it starts; whether
    /// it copies the video) and what it takes of the connection, in bits a second (0: not known).
    private func plan(_ codecs: CodecsInfo?, path: String, mode: TranscodeMode, transcode: Bool)
        -> (original: Bool, query: String, copies: Bool, rate: Double) {
        let whole = transcode || mode.rate > 0 // all of it transcoded
        let fileRate = codecs?.bitrate ?? 0
        if !whole, let codecs, OfflinePlayback.of(codecs, path: path).plays { return (true, "", false, fileRate) }
        let video = codecs?.video
        let copy = !whole && video?.codec == "h264" && ["yuv420p", "yuvj420p"].contains(video?.pixFmt ?? "")
        let track = codecs?.audio?.first { $0.default == true } ?? codecs?.audio?.first
        var parts = [copy ? "transcode=audio" : "transcode=1"]
        if let b = mode.bitrate, let r = mode.resolution { parts.append("bitrate=\(b)&resolution=\(r)") }
        parts.append(transcode ? "audiocodec=aac&channels=2" : mode.audio(track))
        // (a transcode of no given size: the encoder decides)
        return (false, parts.joined(separator: "&"), copy, mode.rate > 0 ? mode.takes(Self.sound(codecs)) : copy ? fileRate : 0)
    }

    /// A music channel's track, from where the channel is: the original where AVPlayer plays it, else converted whole into
    /// the music cache first (as the music player does: AVPlayer can't play a conversion of unknown length).
    private func playTrack(_ n: GuideNow, path: String, transcode: Bool, key: String) async {
        stopItem()
        streamKey = key
        fileStart = 0
        let track = n.track ?? MusicTrack(path: path, title: "")
        let conversion = transcode ? MusicPlayer.fallback(for: track) : MusicPlayer.conversion(for: track.codec ?? "", quality: "original")
        let item: AVPlayerItem
        if conversion.isEmpty {
            item = AVPlayerItem(asset: OriginalLoader.asset(for: client.streamURL(for: path), token: client.token))
        } else {
            do {
                let file = try await MusicCache.shared.file(client, path: path, query: conversion)
                guard !Task.isCancelled && streamKey == key else { return }
                item = AVPlayerItem(url: file)
            } catch {
                guard !Task.isCancelled && streamKey == key else { return }
                if !transcode { // once: the fallback's conversion (as a failed original gets)
                    await play(n, path: path, transcode: true)
                    return
                }
                self.error = error.localizedDescription
                return
            }
        }
        // where the channel is once it's ready (observe works it out again then)
        observe(item, seekTo: max((n.offset ?? 0) + Double(serverNow() - n.serverTime) / 1000, 0))
        streams.play(item)
        player.isMuted = muted
        playing = true
        player.play()
    }

    /// The Guide channel's clips (its previews and commercials) fade out, picture and sound together, over their last
    /// second by the server's clock, instead of cutting off.
    private func scheduleClipFade(_ n: GuideNow) {
        guard n.channel.kind == "guide", n.path != nil, n.kind != "promo", playing else { return }
        fadeTask = Task { [weak self] in
            guard let self else { return }
            let left = n.end - self.serverNow()
            if left > Self.clipFadeMs { try? await Task.sleep(for: .milliseconds(left - Self.clipFadeMs)) }
            guard !Task.isCancelled else { return }
            let ms = Double(max(min(n.end - self.serverNow(), Self.clipFadeMs), 1))
            withAnimation(.linear(duration: ms / 1000)) { self.clipFade = 0 }
            let started = Date()
            while !Task.isCancelled {
                let k = min(Date().timeIntervalSince(started) * 1000 / ms, 1)
                self.player.volume = Float(1 - k)
                if k >= 1 { break }
                try? await Task.sleep(for: .milliseconds(40))
            }
        }
    }

    /// What plays next is ready: it fades in (after a clip faded out).
    private func fadeIn() {
        guard clipFade < 1 else { return }
        withAnimation(.linear(duration: 0.3)) { clipFade = 1 }
        player.volume = voiceOverOn == nil ? 1 : 0.3
    }

    private var observedAt = 0.0 // when the stream playing was opened
    private func observe(_ item: AVPlayerItem, seekTo offset: Double?) {
        observedAt = ProcessInfo.processInfo.systemUptime
        var pending = offset
        itemObservation = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            guard let self else { return }
            Task { @MainActor in
                guard self.player.currentItem === item else { return }
                switch item.status {
                case .readyToPlay:
                    self.fadeIn()
                    if let seek = pending, seek > 0.5 {
                        pending = nil
                        // where the channel is now, not where it was when the item was opened
                        let start = self.now.map { max(($0.offset ?? 0) + Double(self.serverNow() - $0.serverTime) / 1000, 0) } ?? seek
                        self.player.seek(to: CMTime(seconds: start, preferredTimescale: 600),
                                         toleranceBefore: .zero, toleranceAfter: .zero)
                    }
                case .failed:
                    self.playerFailed()
                default: break
                }
            }
        }
    }

    /// The player failed on what it was given: a full transcode from where the channel is, once.
    private func playerFailed() {
        guard let n = now, let path = n.path else { return }
        if SeamlessStreams.ranDry(relay, since: observedAt) { // the connection's doing, not the video's
            again(n, path: path)
            return
        }
        guard !fellBack else { return }
        fellBack = true
        Task { await play(n, path: path, transcode: true) }
    }

    private func stopItem() {
        playing = false
        streamKey = ""
        itemObservation?.invalidate()
        itemObservation = nil
        player.pause()
        streams.play(nil)
        if let relay { HLSServer.shared.remove(relay) }
        relay = nil
    }

    /// Marks the program that started at start on a channel watched: it played to its end.
    /// The file playing and where in it (seconds), when it's a library's program (not filler, a bumper or a channel of
    /// its own's): what Jump to Original opens in the normal player.
    func originalAt() -> (path: String, seconds: Double)? {
        guard let n = now, n.kind == "program", (n.channel.kind ?? "").isEmpty, let path = n.path else { return nil }
        if player.currentItem?.status == .readyToPlay {
            let t = player.currentTime().seconds
            if t.isFinite { return (path, fileStart + t) }
        }
        return (path, max((n.offset ?? 0) + Double(serverNow() - n.serverTime) / 1000, 0))
    }

    private func markWatched(channel: Int, start: Int64) {
        let query = [("channel", "\(channel)"), ("start", "\(start)")] + libQuery
        Task { try? await client.execute("POST", "/api/guide/watched", query: query) }
    }

    /// The program's voice-over when the player reaches its place in the file (the player's own
    /// position, so it lines up with the picture even after a stall): the squeeze, then the announcer
    /// (on the music's player, which is quiet during programs), then back.
    private func scheduleVoiceOver(_ n: GuideNow) {
        endVoiceOver()
        guard let vo = n.voiceOver, n.kind == "program" else { return }
        let filePos = { [weak self] () -> Double in
            guard let self else { return 0 }
            if self.player.currentItem?.status == .readyToPlay {
                let t = self.player.currentTime().seconds
                if t.isFinite { return self.fileStart + t }
            }
            return (n.offset ?? 0) + Double(self.serverNow() - n.serverTime) / 1000
        }
        let end = vo.at + vo.seconds
        guard filePos() < end else { return }
        voiceTask = Task { [weak self] in
            func until(_ secs: Double) async {
                while !Task.isCancelled && filePos() < secs { try? await Task.sleep(for: .milliseconds(250)) }
            }
            if let squeeze = vo.squeezeAt, squeeze > 0 {
                await until(squeeze)
                guard !Task.isCancelled, let self else { return }
                self.squeezed = true
            }
            await until(vo.at)
            guard !Task.isCancelled, let self, let url = self.client.url(for: vo.url) else { return }
            let into = max(filePos() - vo.at, 0)
            self.musicURL = nil
            self.music.replaceCurrentItem(with: AVPlayerItem(asset: OriginalLoader.asset(for: url, token: self.client.token)))
            if into > 0.5 { await self.music.seek(to: CMTime(seconds: into, preferredTimescale: 600)) }
            self.music.isMuted = self.muted
            self.music.play()
            self.voiceOverOn = vo
            self.player.volume = 0.3 // the program under the announcer
            await until(end + 0.3)
            guard !Task.isCancelled else { return }
            self.voiceOverOn = nil
            self.player.volume = 1
        }
    }

    private func endVoiceOver() {
        voiceTask?.cancel()
        voiceTask = nil
        if voiceOverOn != nil { stopMusic() }
        voiceOverOn = nil
        squeezed = false
        player.volume = 1
    }

    /// Reports the voice-over playing, heard said wrong (for the tester's list).
    func reportVoiceOver() async -> Bool {
        guard let vo = voiceOverOn else { return false }
        let body: [String: Any] = ["channel": channel ?? 0, "line": vo.line, "announcer": vo.announcer]
        return (try? await client.json("POST", "/api/guide/voiceover/report", body: body)) != nil
    }

    /// Plays the item's music from where the clock says (going on if it's already that track).
    private func playMusic(_ n: GuideNow) {
        guard let m = n.music, let url = client.url(for: m.url) else { return stopMusic() }
        let at = max(m.offset + Double(serverNow() - n.serverTime) / 1000, 0)
        music.isMuted = muted
        if musicURL == url, music.currentItem != nil {
            if abs(music.currentTime().seconds - at) > 3 { music.seek(to: CMTime(seconds: at, preferredTimescale: 600)) }
        } else {
            musicURL = url
            let item = AVPlayerItem(asset: OriginalLoader.asset(for: url, token: client.token))
            music.replaceCurrentItem(with: item)
            music.seek(to: CMTime(seconds: at, preferredTimescale: 600))
        }
        music.play()
    }

    private func stopMusic() {
        musicURL = nil
        music.pause()
        music.replaceCurrentItem(with: nil)
    }

    /// The music's credit line while it plays ("♪ …"), else nil.
    var musicCredit: String? {
        guard let m = now?.music else { return nil }
        let text = (m.credit?.isEmpty == false ? m.credit : m.title) ?? ""
        return text.isEmpty ? nil : "♪ " + text
    }

    /// Reads the forecast (the server keeps it 10 minutes; asked again after 5).
    func loadWeather() async {
        // after 5 minutes, or 30 seconds while the regional and national pages aren't in yet (the server reads them
        // in the background)
        if weather != nil && Date().timeIntervalSince(weatherAt) < (weather?.national != nil ? 300 : 30) { return }
        do {
            weather = try await client.get("/api/guide/weather")
            weatherAt = Date()
        } catch {
            if weather == nil { weather = GuideWeather(error: errorText(error)) }
        }
    }

    func weatherIconPath(_ name: String?) -> String {
        "/api/guide/weather/icon?name=\(name ?? "cloud")&w=256"
    }

    var weatherRadarPath: String { "/api/guide/weather/radar?v=\(serverNow() / 300_000)" }

    func stop() {
        endVoiceOver()
        stopMusic()
        loop?.cancel()
        follow?.cancel()
        osdTask?.cancel()
        stopItem()
        now = nil
        channel = nil
    }
}

/// A day other than today as "Fri, Nov 27 " (before a time), else "".
func guideDay(_ ms: Int64) -> String {
    let date = Date(timeIntervalSince1970: Double(ms) / 1000)
    if Calendar.current.isDateInToday(date) { return "" }
    return date.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day()) + " "
}

/// A half hour's label in the grid: its time, or the day at midnight ("Fri, Nov 27").
func guideTimeOrDay(_ ms: Int64) -> String {
    let date = Date(timeIntervalSince1970: Double(ms) / 1000)
    let parts = Calendar.current.dateComponents([.hour, .minute], from: date)
    if parts.hour == 0 && parts.minute == 0 { return date.formatted(.dateTime.weekday(.abbreviated).month(.abbreviated).day()) }
    return guideTime(ms)
}

/// A time of day as the phone shows them ("8:30 PM").
func guideTime(_ ms: Int64) -> String {
    Date(timeIntervalSince1970: Double(ms) / 1000).formatted(date: .omitted, time: .shortened)
}

/// A program's start, "(8:15 PM)", when it's at a quarter past or to the hour (the grid's times are half hours); else nil.
/// A grid row's programs, each with where it's drawn from. The program on now that began after the grid's left edge
/// (at the quarter past or to the hour) fills the grid from that edge once the one before it has ended: its "(7:15)"
/// says when it began, and the ended program, a sliver of the past, isn't drawn. As Android's gridRow.
func gridRow(_ listings: [GuideListing], from: Int64, now: Int64) -> [(listing: GuideListing, shownFrom: Int64)] {
    guard let on = listings.first(where: { $0.start <= now && now < $0.end }),
          on.start > from, on.start < from + GuideModel.halfHour else { return listings.map { ($0, $0.start) } }
    return listings.filter { $0.start == on.start || $0.end > on.start }.map { ($0, $0.start == on.start ? from : $0.start) }
}

func quarterStart(_ ms: Int64) -> String? {
    Calendar.current.component(.minute, from: Date(timeIntervalSince1970: Double(ms) / 1000)) % 30 != 0
        ? "(\(guideTime(ms)))" : nil
}

/// A program's time slot, channel, rating and genres, for the details ("8:00 PM – 8:30 PM · Channel 4 · KBTV · TV-PG · Comedy").
func guideFacts(_ c: GuideChannel, _ l: GuideListing) -> String {
    var parts = ["\(guideDay(l.start))\(guideTime(l.start)) – \(guideTime(l.end))", "Channel \(c.number) · \(c.name)"]
    if let r = l.info?.rating, !r.isEmpty { parts.append(r) }
    // a music channel is its genre's: not said twice
    if let g = l.info?.genres?.filter({ $0 != c.name }), !g.isEmpty { parts.append(g.joined(separator: ", ")) }
    if let info = l.info, info.kind == "album", let n = info.tracks, n > 0 { parts.append("\(n) songs") }
    return parts.joined(separator: " · ")
}
