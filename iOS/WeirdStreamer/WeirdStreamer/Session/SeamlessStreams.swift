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
        cutShort = true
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

    /// Forgets the stream that was to follow. A stream that was ended early for it stays so when it's a relay's.
    func drop() {
        player.actionAtItemEnd = .pause
        guard let next = coming else { return }
        coming = nil
        if player.currentItem !== next.item { player.remove(next.item) }
        player.currentItem?.forwardPlaybackEndTime = .invalid
        if let relay = next.relay { HLSServer.shared.remove(relay) }
    }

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
    static let up = 15.0  // going up needn't wait for the end of what's arrived
    static let latest = 45.0 // keyframes further apart than this: not worth waiting for

    /// Going down: at the end of what has arrived, so nothing more of the large stream is needed. Nil: too little.
    static func down(pos: Double, arrived: Double) -> Double? { arrived - pos >= load ? arrived : nil }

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
    /// run out within 40 seconds and is down to 25. `evenly`: it arrives evenly (an original; a converted stream comes
    /// in pieces of some seconds), so the last seconds say how fast the connection is now.
    mutating func tick(now: Double, stream: AnyHashable?, loading: Bool, pos: Double, arrived: Double, evenly: Bool = false) -> Double? {
        if stream != key || !loading || (seen.last.map { arrived < $0.arrived } ?? false) { seen = [] } // another, full, or a jump
        key = stream
        guard loading else { return nil }
        seen.append((now, arrived))
        while seen.count > 2, now - seen[1].at >= 8 { seen.removeFirst() }
        let span = now - seen[0].at, ahead = arrived - pos
        guard span >= 8, ahead <= 25 else { return nil }
        let ratio = (arrived - seen[0].arrived) / span
        guard ratio < 0.9, ahead / (1 - ratio) <= 40 else { return nil }
        let late = seen.first { now - $0.at <= 4 } ?? seen[0]
        seen = []
        return evenly ? min(ratio, (arrived - late.arrived) / max(now - late.at, 0.1)) : ratio
    }
}
