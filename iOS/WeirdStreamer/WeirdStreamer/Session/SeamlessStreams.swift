import AVFoundation
import os

// Changing a video's size without a break (Bandwidth.swift decides when), as Android's SeamlessStreams.kt: the stream
// that plays gets an end some seconds ahead, and the new one, which starts right there, is the player's next item.
// AVPlayer loads it while the first plays on.

/// A stream to go over to: `item` in mode `mode` (a place in TranscodeMode.all). `offset` is where its time 0 is in the
/// file, `begins` where in the file it takes over.
@MainActor
struct StreamSwitch {
    let up: Bool
    let mode: Int
    let item: AVPlayerItem
    let relay: HLSRelay?
    let offset: Double
    let begins: Double
    var copies = false
    var rate = 0.0 // what it takes of the connection, in bits a second; 0 not known
    var key = ""   // the Guide's
    var again = false // the same stream as the one playing, whose connection was lost

    /// Where it takes over, in its own time.
    var start: CMTime { CMTime(seconds: max(begins - offset, 0), preferredTimescale: 600) }
}

@MainActor
final class SeamlessStreams {
    let player = AVQueuePlayer()
    /// The stream that follows the one playing; nil: none.
    private(set) var coming: StreamSwitch?
    /// The stream playing was ended early for another: its end isn't the video's.
    private(set) var cutShort = false
    private var grown = (end: 0.0, at: 0.0) // where what has arrived ended, and since when
    private static let log = Logger(subsystem: "WeirdStreamer", category: "SeamlessStreams")

    init() { player.actionAtItemEnd = .pause }

    /// Plays `item` in place of what the player has.
    func play(_ item: AVPlayerItem?) {
        drop()
        cutShort = false
        player.replaceCurrentItem(with: item)
    }

    /// Ends the stream playing, whose time 0 is at `offset` in the file and which `relay` brings, where `next` begins.
    func queue(_ next: StreamSwitch, offset: Double, relay: HLSRelay?) {
        guard let playing = player.currentItem else { return }
        coming = next
        cutShort = relay?.isFinished != true || relay?.broke == true // all of it is here: it can still play to its end
        let end = next.begins - offset
        Self.log.info("To \(TranscodeMode.all[next.mode].name) at \(next.begins) s, playing \(end - playing.currentTime().seconds) s before it")
        // What it has is enough: the connection is the new one's
        if let relay { if relay.arrived >= end { relay.halt() } } else if !next.up { OriginalLoader.halt(playing.asset) }
        playing.forwardPlaybackEndTime = CMTime(seconds: end, preferredTimescale: 600)
        player.actionAtItemEnd = .advance
        // An original starts partway. A seek before the item is ready (which can't have a completion handler) says where
        // it begins; a converted stream's says that it isn't at the newest part, as with live television.
        next.item.seek(to: next.start, toleranceBefore: .zero, toleranceAfter: .zero, completionHandler: nil)
        player.insert(next.item, after: playing)
        // An original's index is read ahead too: the player would only do that once it gets there
        if next.relay == nil { Task { _ = try? await next.item.asset.load(.isPlayable, .duration, .tracks) } }
    }

    /// The seconds left until the stream that's coming takes over.
    var untilNext: Double {
        guard coming != nil, let playing = player.currentItem, playing.forwardPlaybackEndTime.isNumeric else { return 0 }
        return playing.forwardPlaybackEndTime.seconds - playing.currentTime().seconds
    }

    /// Forgets the stream that was to follow. A stream that was ended early for it stays so when it's a relay's.
    func drop() {
        player.actionAtItemEnd = .pause
        guard let next = coming else { return }
        coming = nil
        if player.currentItem !== next.item { player.remove(next.item) }
        player.currentItem?.forwardPlaybackEndTime = .invalid
        if let relay = next.relay { HLSServer.shared.remove(relay) }
    }

    /// Whether the stream playing, which `relay` brings, lost its connection and needs another to go on from the server;
    /// asked about every half second, true every 2 seconds at most.
    func lost(_ relay: HLSRelay?, now: Double) -> Bool {
        if let next = coming, let failed = next.relay, failed.failed != nil, failed.arrived == 0 { drop() } // that one as well
        guard relay?.broke == true, coming == nil, now - askedAt >= 2 else { return false }
        askedAt = now
        return true
    }
    private var askedAt = 0.0

    /// The stream that was `coming`, once it plays; the caller has its relay from then on.
    func tookOver() -> StreamSwitch? {
        guard let next = coming, player.currentItem === next.item else { return nil }
        coming = nil
        cutShort = false
        Self.log.info("Now \(TranscodeMode.all[next.mode].name)")
        player.actionAtItemEnd = .pause
        // Should it have begun elsewhere all the same
        if abs(next.item.currentTime().seconds - next.start.seconds) > 1 {
            player.seek(to: next.start, toleranceBefore: .zero, toleranceAfter: .zero)
        }
        return next
    }

    /// Up to where the video has arrived, in the time of the stream playing.
    func arrived(_ relay: HLSRelay?) -> Double { relay?.arrived ?? SlowWatch.buffered(player) }

    /// Whether the player is reading more and may run short of it; asked about every half second.
    func loading(_ relay: HLSRelay?) -> Bool {
        if let relay { return !relay.isFinished }
        // An original's player doesn't say that it has enough and reads no more: then nothing arrives for a while
        let now = ProcessInfo.processInfo.systemUptime, end = SlowWatch.buffered(player)
        if end != grown.end { grown = (end, now) }
        return now - grown.at < 3
    }

    /// Whether a stream that failed only ran dry: AVPlayer gives up one whose playlist hasn't grown for a while. One that
    /// can't be played fails soon after it's opened (`since`: when that was).
    static func ranDry(_ relay: HLSRelay?, since: Double) -> Bool {
        guard let relay, relay.failed == nil, !relay.isFinished else { return false }
        return ProcessInfo.processInfo.systemUptime - since >= 10
    }

    /// `item` for a converted stream at `url`, relayed (HLSRelay). `length`: the seconds it has left; `next`: it follows
    /// another.
    static func relayed(_ url: URL, token: String?, length: Double, next: Bool = false) async throws -> (AVPlayerItem, HLSRelay) {
        _ = try await HLSServer.shared.start() // a transcode has no length: HLS from the app's own little server
        let relay = HLSRelay(source: url, token: token, expectedDuration: max(length, 1))
        if next { relay.firstPieces = 2 }
        HLSServer.shared.add(relay)
        relay.start()
        return (AVPlayerItem(url: HLSServer.shared.playlistURL(for: relay)), relay)
    }
}

/// Where a stream can take over from one playing at `pos` with video up to `arrived` (the file's seconds).
enum JoinPoint {
    static let load = 5.0 // the least the new stream gets to load in
    static let least = 2.0 // going down: one that comes late stops the video no longer than starting it anew would
    static let up = 15.0  // going up needn't wait for the end of what's arrived
    static let latest = 45.0 // keyframes further apart than this: not worth waiting for

    /// Going down: at the end of what has arrived, so nothing more of the large stream is needed. Nil: too little.
    static func down(pos: Double, arrived: Double) -> Double? { arrived - pos >= least ? arrived : nil }

    /// Going on with a stream whose connection was lost, once the server answers again: what to ask for and where it begins.
    /// What arrived of a copied video ends at a keyframe, where the new one can start.
    static func again(pos: Double, arrived: Double, copies: Bool, client: ServerClient, path: String) async -> (ask: String, begins: Double)? {
        guard let end = down(pos: pos, arrived: arrived) else { return nil }
        let ask = String(format: "%.2f", copies ? end + 0.1 : end)
        guard let point = try? await client.get("/api/media/seekpoint", query: [("path", ServerClient.encodePath(path)), ("start", ask)]) as SeekPoint
        else { return nil }
        return (ask, copies ? min(point.start ?? end, end) : end)
    }

    /// What has to be left of that once the new stream has been found.
    static func margin(up: Bool) -> Double { up ? load - 1 : least / 2 }

    /// Going up: what to ask for and where it begins. `copies`: it starts only at keyframes, which `client` finds.
    static func up(pos: Double, copies: Bool, client: ServerClient, path: String) async -> (ask: String, begins: Double)? {
        let target = String(format: "%.2f", pos + up)
        guard copies else { return (target, Double(target) ?? pos + up) }
        let query = [("path", ServerClient.encodePath(path)), ("start", target)]
        if let begins = (try? await client.get("/api/media/seekpoint", query: query) as SeekPoint)?.start,
           begins - pos >= load + 3 { return (target, begins) }
        guard let next = try? await client.get("/api/media/seekpoint", query: query + [("next", "1")]) as SeekPoint,
              let ask = next.ask, let begins = next.start, (load + 3...latest).contains(begins - pos) else { return nil }
        return (ask, begins)
    }
}

/// Sees a connection that can't keep up before the video stops: what's arrived ahead runs down while more is loading.
struct DrainWatch {
    private var key: AnyHashable?
    private var seen: [(at: Double, arrived: Double)] = []

    /// As SlowWatch.tick, all in seconds. Returns the seconds of video that arrive each second once what's in hand would
    /// run out within a minute and is down to 40 seconds. `evenly`: it arrives evenly (an original; a converted stream comes
    /// in pieces of some seconds), so the last seconds say how fast the connection is now.
    mutating func tick(now: Double, stream: AnyHashable?, loading: Bool, pos: Double, arrived: Double, evenly: Bool = false) -> Double? {
        if stream != key || !loading || (seen.last.map { arrived < $0.arrived } ?? false) { seen = [] } // another, full, or a jump
        key = stream
        guard loading else { return nil }
        seen.append((now, arrived))
        while seen.count > 2, now - seen[1].at >= 8 { seen.removeFirst() }
        let span = now - seen[0].at, ahead = arrived - pos
        guard span >= 8, ahead <= 40 else { return nil }
        let ratio = (arrived - seen[0].arrived) / span
        guard ratio < 0.9, ahead / (1 - ratio) <= 60 else { return nil }
        let late = seen.first { now - $0.at <= 4 } ?? seen[0]
        seen = []
        return evenly ? min(ratio, (arrived - late.arrived) / max(now - late.at, 0.1)) : ratio
    }
}

/// The bits a second that arrive while a stream loads without a pause: over the last 8 seconds, or the last 4 when those
/// were slower, since a connection that drops is as slow as it is now.
struct ArrivalSpeed {
    private var seen: [(at: Double, bytes: Int)] = []
    private var stream: ObjectIdentifier?

    mutating func clear() { seen = [] }

    mutating func tick(_ now: Double, bytes: Int) {
        seen.append((now, bytes))
        while seen.count > 2, now - seen[1].at >= 8 { seen.removeFirst() }
    }

    /// `tick` with what has arrived of `item`, which `relay` brings (nil: an original).
    @MainActor
    mutating func tick(_ now: Double, _ item: AVPlayerItem?, relay: HLSRelay?) {
        let id = item.map { ObjectIdentifier($0) }, got = Self.arrived(item, relay: relay)
        if id != stream || got?.loading != true { clear() }
        stream = id
        if let got, got.loading { tick(now, bytes: got.bytes) }
    }

    @MainActor
    static func arrived(_ item: AVPlayerItem?, relay: HLSRelay?) -> (bytes: Int, loading: Bool)? {
        relay.map { ($0.received, !$0.isFinished) } ?? OriginalLoader.arrived(item?.asset)
    }

    /// Nil when it hasn't loaded for long enough to tell.
    var now: Double? {
        guard let last = seen.last, let first = seen.first, let late = seen.last(where: { last.at - $0.at >= 4 }) else { return nil }
        func speed(_ from: (at: Double, bytes: Int)) -> Double { Double(last.bytes - from.bytes) * 8 / (last.at - from.at) }
        return min(speed(late), speed(first))
    }
}

/// Watches the stream that's to take over: one that arrives slower than it plays would stop the video soon after, so it's
/// given up while the one before it still plays.
struct JoinWatch {
    private var key: ObjectIdentifier?
    private var since = 0.0
    private var speed = ArrivalSpeed()

    /// The bits a second `coming` gets, once that's known to be less than it needs, with `left` seconds until it takes over.
    @MainActor
    mutating func tick(_ now: Double, _ coming: StreamSwitch, left: Double) -> Double? {
        guard let got = ArrivalSpeed.arrived(coming.item, relay: coming.relay) else { return nil }
        return tick(now, stream: ObjectIdentifier(coming.item), loading: got.loading, bytes: got.bytes, rate: coming.rate, left: left)
    }

    mutating func tick(_ now: Double, stream: ObjectIdentifier, loading: Bool, bytes: Int, rate: Double, left: Double) -> Double? {
        if stream != key { (key, since) = (stream, now); speed.clear() }
        // opening it isn't the connection's speed
        guard loading, bytes > 0 || now - since >= 5 else { speed.clear(); return nil }
        speed.tick(now, bytes: bytes)
        guard rate > 0, left >= 4, let got = speed.now, got < rate * 1.1 else { return nil }
        return got
    }
}

/// Before an original takes over from a smaller stream, whether the connection is still fast enough: AVPlayer loads hardly
/// anything of it until then, so there's nothing for JoinWatch to go by.
@MainActor
final class RiseCheck {
    private var item: ObjectIdentifier?
    private var began = 0.0
    private var speed: Double?

    /// The bits a second the connection managed, once that's known to be too little for `coming`, `left` seconds before it
    /// takes over.
    func tick(_ now: Double, _ coming: StreamSwitch, left: Double, client: ServerClient) -> Double? {
        guard coming.up, coming.relay == nil else { return nil }
        let id = ObjectIdentifier(coming.item)
        if id != item {
            guard left <= 9, left > 5 else { return nil }
            (item, began, speed) = (id, now, nil)
            Task {
                let measured = await Bandwidth.measure(client, relay: nil)
                if item == id { speed = measured }
            }
            return nil
        }
        guard left > 0.5 else { return nil }
        if let speed { return speed < (coming.rate > 0 ? coming.rate : Bandwidth.unknownRate) * 1.1 ? speed : nil }
        return now - began >= 6.5 ? 1 : nil // nothing came at all
    }
}
