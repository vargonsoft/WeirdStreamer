import AVFoundation
import Foundation

// Slow connections: a video that keeps stopping to load goes on as a smaller stream (TranscodeMode's sizes,
// each held to a bitrate), and for a while what's opened next starts as one that fits. Android (Bandwidth.kt)
// and the web (bandwidth.js) do the same with the same numbers: a change goes in all three.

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

/// What each server's connection managed when it was last too slow, and which size fits.
@MainActor
enum Bandwidth {
    static let kept: TimeInterval = 30 * 60 // then the full quality is tried again
    static let share = 0.8 // of the speed measured: it goes up and down

    private static var slow: [String: (speed: Double, until: Date)] = [:] // by server

    /// The size (its place in TranscodeMode.all) to go down to from mode `current`, for a connection of `speed` bits
    /// a second (nil: not known). `rate` is what the stream now takes (0: not known): only a size well under it
    /// helps. Nil when there's none.
    static func smaller(than current: Int, rate: Double, speed: Double?) -> Int? {
        let modes = TranscodeMode.all
        let sized = modes[current].rate > 0
        let sizes = modes.indices.filter { i in
            modes[i].rate > 0 && (!sized || i > current) && (rate <= 0 || modes[i].rate < rate * share)
        }
        if let speed { return sizes.first { modes[$0].rate <= speed * share } ?? sizes.last }
        return sizes.first { sized || modes[$0].name != "1080p" }
    }

    /// The size a file of `rate` bits a second (0: not known) from `server` starts as; nil: as it is.
    static func startSize(server: String, rate: Double, now: Date = Date()) -> Int? {
        guard let known = slow[server], now < known.until else { return nil }
        if rate > 0 && rate <= known.speed * share { return nil }
        return smaller(than: 0, rate: rate, speed: known.speed)
    }

    /// A stream from `server` was too slow, and goes on as `size`: `speed` is what the connection managed, if known.
    static func remember(server: String, size: Int, speed: Double?, now: Date = Date()) {
        slow[server] = (speed ?? TranscodeMode.all[size].rate / share + 1, now.addingTimeInterval(kept))
    }
}

/// Watches a player for a connection that can't keep up.
struct SlowWatch {
    /// `ratio`: seconds of video that arrived each second while it waited, nil when none did.
    struct Slow { let ratio: Double? }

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
    /// 6 (6 to start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes.
    mutating func tick(now: Double, stream: AnyHashable?, wanted: Bool, waiting: Bool, pos: Double, buffered: Double) -> Slow? {
        let since = now - lastAt
        if stream != key || pos < lastPos - 1.5 || pos > lastPos + since + 3 { startOver() } // another stream, or a jump
        key = stream
        lastAt = now
        lastPos = pos
        guard wanted else { waitingSince = nil; return nil }
        guard waiting else { started = true; waitingSince = nil; return nil }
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
        startOver()
        return Slow(ratio: ratio)
    }

    /// `tick` with what `player` does now.
    @MainActor
    mutating func tick(_ player: AVPlayer) -> Slow? {
        let item = player.currentItem
        let seconds = player.currentTime().seconds
        let pos = seconds.isFinite ? seconds : 0
        let end = item?.loadedTimeRanges.map(\.timeRangeValue).filter { $0.start.seconds <= pos + 0.5 }
            .map { ($0.start + $0.duration).seconds }.max() ?? pos
        // sped up, it needs more than the connection was asked for: not the connection's doing
        let wanted = item != nil && item?.status != .failed && player.timeControlStatus != .paused && player.rate <= 1
        return tick(now: ProcessInfo.processInfo.systemUptime, stream: item.map { AnyHashable(ObjectIdentifier($0)) },
                    wanted: wanted, waiting: player.timeControlStatus == .waitingToPlayAtSpecifiedRate,
                    pos: pos, buffered: max(end, pos))
    }
}
