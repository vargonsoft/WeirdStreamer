import AVFoundation
import Foundation

// Slow connections: a video that keeps stopping to load goes on as a smaller stream (TranscodeMode's sizes,
// each held to a bitrate), and for a while what's opened next starts as one that fits. While one plays, the
// connection is measured now and then, and once it's fast enough again the video goes back up. Android
// (Bandwidth.kt) and the web (bandwidth.js) do the same with the same numbers: a change goes in all three.

/// Settings' "Automatically adjust for low bandwidth".
enum AdjustBandwidth: String, CaseIterable {
    case off, videos, guide, both

    var label: String {
        switch self {
        case .off: "Off"
        case .videos: "Videos only"
        case .guide: "Guide only"
        case .both: "Guide and videos"
        }
    }

    var forVideos: Bool { self == .videos || self == .both }
    var forGuide: Bool { self == .guide || self == .both }
}

/// What each server's connection managed when it was last too slow, which size fits, and when to go back up.
@MainActor
enum Bandwidth {
    static let kept: TimeInterval = 30 * 60 // then the full quality is tried again
    static let share = 0.8 // of the speed measured: it goes up and down
    /// Of a speed that has just dropped, while the video still plays: the new stream has to arrive faster than it plays.
    static let earlyShare = 0.6

    static let upShare = 0.65 // going back up asks for more to spare, so it doesn't go up and down
    static let unknownRate = 10e6 // what a file whose rate isn't known is taken to need
    static let spare = 15.0 // the least video, in seconds, that has to have arrived ahead for measuring beside it
    static let worth = 60.0 // nothing goes up with less than this left to play

    private struct Known {
        var speed: Double
        var until: Date
        var downAt: Date
        var wait: TimeInterval // how long after going down the connection is first measured
        var tryAt: Date
        var good: Double? // the last measurement, when it was enough to go up: a second one has to agree
        var roseAt: Date?
    }
    private static var slow: [String: Known] = [:] // by server

    /// The size (its place in TranscodeMode.all) to go down to from mode `current`, for a connection of `speed` bits
    /// a second (nil: not known). `rate` is what the stream now takes (0: not known): only a size well under it
    /// helps. `sound` is what a Dolby track the small sizes keep takes (TranscodeMode.dolbyRate). Nil when there's none.
    static func smaller(than current: Int, rate: Double, speed: Double?, share: Double = Bandwidth.share, sound: Double = 0) -> Int? {
        let modes = TranscodeMode.all
        let sized = modes[current].rate > 0
        let sizes = modes.indices.filter { i in
            modes[i].rate > 0 && (sound > 0 || !modes[i].smallDolby) && (!sized || i > current)
                && (rate <= 0 || modes[i].takes(sound) < rate * Bandwidth.share)
        }
        if let speed { return sizes.first { modes[$0].takes(sound) <= speed * share } ?? sizes.last }
        return sizes.first { sized || modes[$0].name != "1080p" }
    }

    /// The size a file of `rate` bits a second (0: not known) from `server` starts as; nil: as it is.
    static func startSize(server: String, rate: Double, sound: Double = 0, now: Date = Date()) -> Int? {
        guard let known = slow[server], now < known.until else { return nil }
        if (rate > 0 ? rate : unknownRate) <= known.speed * share { return nil }
        return smaller(than: 0, rate: rate, speed: known.speed, sound: sound)
    }

    /// What a change of size says: the size's name, but a video smaller than that keeps its own size at another
    /// bitrate (a cropped film counts by its width).
    static func note(up: Bool, mode index: Int, video: VideoCodec?) -> String {
        let mode = TranscodeMode.all[index]
        let own = max(video?.height ?? 0, (video?.width ?? 0) * 9 / 16)
        let smaller = mode.rate > 0 && own > 0 && own < Int(mode.resolution ?? "") ?? 0
        return "\(up ? "Faster" : "Slow") connection. Switching to \(smaller ? "a \(up ? "higher" : "lower") bitrate" : mode.name)."
    }

    /// What size `current` can go back up to with `speed`: `full` (the mode before it was made smaller) when the
    /// file's `rate` (0: not known) fits, else the largest size that does; nil when none is larger.
    static func larger(than current: Int, full: Int, rate: Double, speed: Double, sound: Double = 0) -> Int? {
        let room = speed * upShare
        if (rate > 0 ? rate : unknownRate) <= room { return full }
        let modes = TranscodeMode.all
        return modes.indices.first { i in
            i < current && modes[i].rate > 0 && modes[i].takes(sound) <= room && (rate <= 0 || modes[i].takes(sound) < rate * share)
        }
    }

    /// A stream from `server` was too slow, and goes on as `size`: `speed` is what the connection managed, if known,
    /// and `played` how many seconds the stream had played. One that played well for a while is likely to be only
    /// briefly slow, so it's measured again after a minute, others after 3; one that had just gone up waits longer
    /// each time.
    static func remember(server: String, size: Int, speed: Double?, played: Double = 0, sound: Double = 0, now: Date = Date()) {
        let was = slow[server]
        let wait: TimeInterval
        if let was, let rose = was.roseAt, now.timeIntervalSince(rose) < 600 {
            wait = min(max(was.wait * 2, 300), 1800)
        } else if let was, now.timeIntervalSince(was.downAt) < 120 {
            wait = was.wait // another step down
        } else {
            wait = played >= 300 ? 60 : 180
        }
        slow[server] = Known(speed: speed ?? TranscodeMode.all[size].takes(sound) / share + 1, until: now.addingTimeInterval(kept),
                             downAt: now, wait: wait, tryAt: now.addingTimeInterval(wait))
    }

    /// Whether it's time to measure the connection to `server` again.
    static func due(server: String, now: Date = Date()) -> Bool { slow[server].map { now >= $0.tryAt } ?? false }

    /// The connection to `server` managed `speed` (nil: it couldn't be measured) beside a stream of size `current`:
    /// what to go up to (as `larger`), once two measurements in a row agree; else nil.
    static func measured(server: String, current: Int, full: Int, rate: Double, speed: Double?, sound: Double = 0, now: Date = Date()) -> Int? {
        guard var known = slow[server] else { return nil }
        defer { slow[server] = known }
        if let speed {
            known.speed = speed
            known.until = now.addingTimeInterval(kept)
        }
        let first = known.good
        known.good = nil
        known.tryAt = now.addingTimeInterval(120)
        guard let speed, let size = larger(than: current, full: full, rate: rate, speed: min(first ?? speed, speed), sound: sound) else { return nil }
        if first == nil {
            known.good = speed
            known.tryAt = now.addingTimeInterval(15)
            return nil
        }
        known.roseAt = now
        known.tryAt = now.addingTimeInterval(known.wait)
        return size
    }

    /// The bits a second `client`'s server sends this phone now: up to 5 seconds of /api/media/speed, without the
    /// first (a connection starts slowly), plus what `relay`'s stream took meanwhile. Nil when it can't be told.
    static func measure(_ client: ServerClient, relay: HLSRelay?) async -> Double? {
        let before = relay?.received ?? 0
        let began = ProcessInfo.processInfo.systemUptime
        guard let speed = await SpeedTest().run(client) else { return nil }
        let took = ProcessInfo.processInfo.systemUptime - began
        return speed + Double(max((relay?.received ?? 0) - before, 0)) * 8 / max(took, 1)
    }
}

/// Reads /api/media/speed for a few seconds, counting what arrives.
private final class SpeedTest: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    private let lock = NSLock()
    private var began = 0.0
    private var from = 0.0
    private var last = 0.0
    private var bytes = 0
    private var skipped = 0
    private var done: CheckedContinuation<Double?, Never>?

    func run(_ client: ServerClient) async -> Double? {
        var request = URLRequest(url: client.baseURL.appending(path: "api/media/speed"))
        if let token = client.token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.timeoutInterval = 10
        let task = client.session.dataTask(with: request)
        task.delegate = self // the session's own still checks the server's certificate
        return await withCheckedContinuation { continuation in
            lock.withLock { done = continuation }
            task.resume()
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        completionHandler((response as? HTTPURLResponse)?.statusCode == 200 ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        let now = ProcessInfo.processInfo.systemUptime
        let enough = lock.withLock { () -> Bool in
            if began == 0 {
                began = now
                from = now
            }
            last = now
            bytes += data.count
            if from == began && now - began >= 1 {
                from = now
                skipped = bytes
            }
            return now - began >= 5
        }
        if enough { dataTask.cancel() }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        lock.withLock {
            if last - from < 0.5 { // all of it came at once
                from = began
                skipped = 0
            }
            done?.resume(returning: bytes > skipped ? Double(bytes - skipped) * 8 / max(last - from, 0.001) : nil)
            done = nil
        }
    }
}

/// What a stream made smaller by itself could go back up to: its size `current` and the mode before it, `full`
/// (places in TranscodeMode.all), the file's bits a second (0: not known) and the seconds left to play.
struct Smaller {
    let current: Int, full: Int, rate: Double, left: Double, sound: Double
}

/// Measures the connection beside a smaller stream now and then, for going back up.
@MainActor
final class RiseWatch {
    private var measuring: Task<Void, Never>?

    func stop() { measuring?.cancel() }

    /// Called with the slow watch: `smaller` says what plays now (nil: it isn't made smaller), `faster` gets the
    /// mode to go up to once the connection allows it.
    func tick(_ player: AVPlayer, client: ServerClient, relay: HLSRelay?, smaller: @escaping () -> Smaller?,
              faster: @escaping (Int) -> Void) {
        let server = client.baseURL.absoluteString
        guard measuring == nil, player.timeControlStatus == .playing, player.rate <= 1, let item = player.currentItem,
              Bandwidth.due(server: server), SlowWatch.buffered(player) - player.currentTime().seconds >= Bandwidth.spare,
              let small = smaller(), small.left >= Bandwidth.worth else { return }
        measuring = Task { [weak self] in
            let speed = await Bandwidth.measure(client, relay: relay)
            guard let self, !Task.isCancelled else { return }
            self.measuring = nil
            guard player.currentItem === item, let still = smaller(), still.current == small.current,
                  let mode = Bandwidth.measured(server: server, current: still.current, full: still.full,
                                                rate: still.rate, speed: speed) else { return }
            faster(mode)
        }
    }
}

/// Watches a player for a connection that can't keep up.
struct SlowWatch {
    /// `ratio`: seconds of video that arrived each second while it waited, nil when none did. `played`: how many
    /// seconds the stream had played. `early`: it still plays, but is about to run out (DrainWatch).
    /// `speed`: the bits a second that arrived, when that was counted.
    struct Slow {
        let ratio: Double?, played: Double
        var speed: Double?
        var early = false

        /// What the connection manages for a stream of `rate` bits a second, nil when it can't be told.
        func speed(rate: Double) -> Double? { (speed ?? ratio.map { $0 * rate }).flatMap { $0 > 0 ? $0 : nil } }
        /// How much of it a size may take.
        var share: Double { early ? Bandwidth.earlyShare : Bandwidth.share }
    }

    private(set) var played = 0.0

    private var key: AnyHashable?
    private var lastAt = 0.0
    private var lastPos = 0.0
    private var started = false // it has played since it was opened or sought in
    private var waitingSince: Double?
    private var arrivingSince: Double? // while waiting, when video first arrived
    private var bufferedThen = 0.0
    private var stops: [Double] = []

    private mutating func startOver() {
        started = false
        waitingSince = nil
        stops = []
    }

    /// Called about twice a second, all in seconds. `stream` names what plays (another one starts over), `wanted`
    /// whether it should be playing, `waiting` whether it's stopped to load; `pos` and `buffered` are where it plays
    /// and what has arrived. Returns the answer once, when it's too slow: it took 15 seconds to start or stopped for
    /// 6 (6 to start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes. `joined`:
    /// this stream took over from the one before without a break, so it counts as started. `speed`: the bits a second
    /// arriving now.
    mutating func tick(now: Double, stream: AnyHashable?, wanted: Bool, waiting: Bool, pos: Double, buffered: Double,
                       joined: Bool = false, speed: Double? = nil) -> Slow? {
        let since = now - lastAt
        if joined { (key, lastPos, played, waitingSince) = (stream, pos, 0, nil) }
        if stream != key || pos < lastPos - 1.5 || pos > lastPos + since + 3 { startOver() } // another stream, or a jump
        if stream != key { played = 0 }
        key = stream
        lastAt = now
        lastPos = pos
        guard wanted else { waitingSince = nil; return nil }
        guard waiting else {
            started = true
            waitingSince = nil
            played += min(max(since, 0), 2)
            return nil
        }
        if waitingSince == nil {
            waitingSince = now
            bufferedThen = buffered
            arrivingSince = nil
            if started { stops.append(now) }
        }
        stops.removeAll { now - $0 > 120 }
        let waited = now - (waitingSince ?? now)
        // measured from when video first arrives: opening the stream isn't the connection's speed
        if arrivingSince == nil && buffered > bufferedThen {
            arrivingSince = now
            bufferedThen = buffered
        }
        let arriving = now - (arrivingSince ?? now)
        let ratio = arriving >= 3 && buffered > bufferedThen ? (buffered - bufferedThen) / arriving : nil
        let slow = started ? waited >= 6 || (stops.count >= 3 && waited >= 3)
            : waited >= 15 || (waited >= 6 && (ratio ?? 1) < 0.6)
        guard slow else { return nil }
        // while a stream opens, the server's start is in it too: only the video's own time counts then
        let measured = started ? speed : nil
        startOver()
        return Slow(ratio: ratio, played: played, speed: measured)
    }

    /// How far what has arrived reaches, in seconds.
    @MainActor
    static func buffered(_ player: AVPlayer) -> Double {
        let seconds = player.currentTime().seconds
        let pos = seconds.isFinite ? seconds : 0
        return player.currentItem?.loadedTimeRanges.map(\.timeRangeValue).filter { $0.start.seconds <= pos + 0.5 }
            .map { ($0.start + $0.duration).seconds }.max() ?? pos
    }

    /// `tick` with what `player` does now.
    @MainActor
    mutating func tick(_ player: AVPlayer, joined: Bool = false, speed: Double? = nil) -> Slow? {
        let item = player.currentItem
        let seconds = player.currentTime().seconds
        let pos = seconds.isFinite ? seconds : 0
        let end = Self.buffered(player)
        // sped up, it needs more than the connection was asked for: not the connection's doing
        let wanted = item != nil && item?.status != .failed && player.timeControlStatus != .paused && player.rate <= 1
        return tick(now: ProcessInfo.processInfo.systemUptime, stream: item.map { AnyHashable(ObjectIdentifier($0)) },
                    wanted: wanted, waiting: player.timeControlStatus == .waitingToPlayAtSpecifiedRate,
                    pos: pos, buffered: max(end, pos), joined: joined, speed: speed)
    }
}
