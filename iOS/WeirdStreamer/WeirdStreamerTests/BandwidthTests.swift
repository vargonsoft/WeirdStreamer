import Foundation
import Testing
@testable import WeirdStreamer

@MainActor
struct BandwidthTests {
    private func name(_ i: Int?) -> String? { i.map { TranscodeMode.all[$0].name } }
    private func mode(_ name: String) -> Int { TranscodeMode.all.firstIndex { $0.name == name }! }

    @Test func theSizeThatFits() {
        #expect(name(Bandwidth.smaller(than: 0, rate: 15.5e6, speed: 2.7e6)) == "480p")
        #expect(name(Bandwidth.smaller(than: 0, rate: 15.5e6, speed: 8e6)) == "1080p")
        #expect(name(Bandwidth.smaller(than: 0, rate: 15.5e6, speed: nil)) == "720p")
        #expect(name(Bandwidth.smaller(than: 0, rate: 1.6e6, speed: 1e6)) == "360p")
        #expect(Bandwidth.smaller(than: 0, rate: 0.8e6, speed: 0.3e6) == nil) // already small
        #expect(name(Bandwidth.smaller(than: mode("720p"), rate: 3_140_000, speed: nil)) == "480p")
        #expect(Bandwidth.smaller(than: mode("360p"), rate: 792_000, speed: 1e5) == nil)
    }

    /// A Dolby track is kept, and counted, at every size but the last, which only such a video uses.
    @Test func dolbyKeepsItsSound() {
        let track = { (codec: String, channels: Int) in
            AudioTrackInfo(index: 0, codec: codec, channels: channels, language: nil, title: nil, default: true)
        }
        let sound = TranscodeMode.dolbyRate(track("eac3", 6))
        #expect(sound == 768_000 && TranscodeMode.dolbyRate(track("aac", 6)) == 0 && TranscodeMode.dolbyRate(track("eac3", 2)) == 0)
        func size(_ speed: Double) -> String? { name(Bandwidth.smaller(than: 0, rate: 15.5e6, speed: speed, sound: sound)) }
        #expect(size(2.7e6) == "480p")
        #expect(size(2e6) == "360p") // 480p's video fits, but not with that sound
        #expect(size(1.2e6) == "360p, smaller sound")
        #expect(name(Bandwidth.smaller(than: mode("360p"), rate: 1_368_000, speed: 1e6, sound: sound)) == "360p, smaller sound")
        #expect(name(Bandwidth.larger(than: mode("360p, smaller sound"), full: 0, rate: 15.5e6, speed: 2.5e6, sound: sound)) == "360p")
        #expect(name(Bandwidth.smaller(than: 0, rate: 15.5e6, speed: 1e5)) == "360p")
        #expect(Bandwidth.smaller(than: mode("360p"), rate: 0, speed: 1e5) == nil)
        #expect(TranscodeMode.all[mode("360p")].audio(track("eac3", 6)) == "audiocodec=copy")
        #expect(TranscodeMode.all[mode("360p")].audio(track("aac", 6)) == "audiocodec=aac")
        #expect(TranscodeMode.all.last?.audio(track("eac3", 6)) == "audiocodec=eac3")
    }

    @Test func aSlowServerIsRemembered() {
        let now = Date()
        #expect(Bandwidth.startSize(server: "test", rate: 15.5e6, now: now) == nil)
        Bandwidth.remember(server: "test", size: mode("480p"), speed: 2.7e6, now: now)
        #expect(name(Bandwidth.startSize(server: "test", rate: 15.5e6, now: now)) == "480p")
        #expect(Bandwidth.startSize(server: "test", rate: 1.6e6, now: now) == nil) // fits
        #expect(Bandwidth.startSize(server: "other", rate: 15.5e6, now: now) == nil)
        #expect(Bandwidth.startSize(server: "test", rate: 15.5e6, now: now.addingTimeInterval(31 * 60)) == nil)
    }

    @Test func goingBackUp() {
        #expect(Bandwidth.larger(than: mode("480p"), full: 0, rate: 15.5e6, speed: 30e6) == 0)
        #expect(name(Bandwidth.larger(than: mode("480p"), full: 0, rate: 15.5e6, speed: 10e6)) == "1080p")
        #expect(name(Bandwidth.larger(than: mode("360p"), full: 0, rate: 15.5e6, speed: 2.5e6)) == "480p")
        #expect(Bandwidth.larger(than: mode("480p"), full: 0, rate: 15.5e6, speed: 2.5e6) == nil)
        #expect(Bandwidth.larger(than: mode("360p"), full: 1, rate: 1.6e6, speed: 2.5e6) == 1)
        #expect(Bandwidth.larger(than: mode("480p"), full: 1, rate: 0, speed: 20e6) == 1) // not known: 10 Mb/s
    }

    /// Two measurements in a row that agree; sooner when it had played well, later after going up too early.
    @Test func whenToGoBackUp() {
        let t = Date(), small = mode("480p")
        func at(_ s: Double) -> Date { t.addingTimeInterval(s) }
        func measured(_ speed: Double?, _ s: Double) -> Int? {
            Bandwidth.measured(server: "up", current: small, full: 0, rate: 8e6, speed: speed, now: at(s))
        }
        #expect(!Bandwidth.due(server: "up", now: t))
        Bandwidth.remember(server: "up", size: small, speed: 2e6, played: 1200, now: t)
        #expect(!Bandwidth.due(server: "up", now: at(59)) && Bandwidth.due(server: "up", now: at(60)))
        #expect(measured(20e6, 60) == nil) // the first
        #expect(!Bandwidth.due(server: "up", now: at(70)) && Bandwidth.due(server: "up", now: at(75)))
        #expect(measured(2e6, 75) == nil) // not after all
        #expect(!Bandwidth.due(server: "up", now: at(194)) && Bandwidth.due(server: "up", now: at(195)))
        #expect(measured(20e6, 195) == nil)
        #expect(measured(25e6, 210) == 0)
        Bandwidth.remember(server: "up", size: small, speed: 2e6, played: 100, now: at(300)) // too early
        #expect(!Bandwidth.due(server: "up", now: at(599)) && Bandwidth.due(server: "up", now: at(600)))
        Bandwidth.remember(server: "up", size: small, speed: 2e6, played: 100, now: at(2000))
        #expect(!Bandwidth.due(server: "up", now: at(2179)) && Bandwidth.due(server: "up", now: at(2180)))
    }

    /// When the watch says it's too slow, and the ratio, for a player that does `at(time)` (waiting, position, buffered).
    private func run(_ seconds: Double, _ at: (Double) -> (Bool, Double, Double)) -> (Double, Double?)? {
        var watch = SlowWatch()
        for t in stride(from: 0.5, through: seconds, by: 0.5) {
            let (waiting, pos, buffered) = at(t)
            if let slow = watch.tick(now: t, stream: "a", wanted: true, waiting: waiting, pos: pos, buffered: buffered) { return (t, slow.ratio) }
        }
        return nil
    }

    @Test func whatAChangeSays() throws {
        let hd = try #require(TranscodeMode.all.firstIndex { $0.name == "1080p" })
        func note(_ w: Int, _ h: Int, up: Bool = false, mode: Int? = nil) -> String {
            Bandwidth.note(up: up, mode: mode ?? hd, video: VideoCodec(codec: "h264", profile: nil, pixFmt: nil, width: w, height: h))
        }
        #expect(note(1280, 720) == "Slow connection. Switching to a lower bitrate.")
        #expect(note(1280, 720, up: true) == "Faster connection. Switching to a higher bitrate.")
        #expect(note(1920, 800) == "Slow connection. Switching to 1080p.") // cropped
        #expect(note(1280, 720, up: true, mode: 0) == "Faster connection. Switching to Original.")
        #expect(Bandwidth.note(up: false, mode: hd, video: nil) == "Slow connection. Switching to 1080p.")
    }

    @Test func whenItsAboutToRunShort() {
        // (when, ratio) DrainWatch first says so, for video in hand `ahead(t)` seconds, playing in real time
        func drain(loading: Bool = true, _ ahead: (Double) -> Double) -> (Double, Double)? {
            var watch = DrainWatch()
            for i in 0..<240 {
                let t = Double(i) / 2
                if let ratio = watch.tick(now: t, stream: 1, loading: loading, pos: t, arrived: t + ahead(t)) { return (t, ratio) }
            }
            return nil
        }
        #expect(drain { max(0, 50 - $0 * 0.5) }.map { abs($0.0 - 40) <= 1 && abs($0.1 - 0.5) < 0.05 } == true)
        #expect(drain { _ in 12 } == nil)               // it keeps up
        #expect(drain { 24 - $0 * 0.05 } == nil)        // hardly slower
        #expect(drain(loading: false) { max(0, 30 - $0) } == nil) // it has all it asked for
    }

    @Test func theSpeedNowCounts() {
        // 20 seconds in hand that grew until a moment ago, and now runs down by half a second each second
        func ratio(evenly: Bool) -> Double? {
            var watch = DrainWatch()
            for i in 0..<60 {
                let t = Double(i) / 2, ahead = t < 10 ? 10 + t * 0.4 : 14 - (t - 10) * 0.5
                if let r = watch.tick(now: t, stream: 1, loading: true, pos: t, arrived: t + ahead, evenly: evenly) { return r }
            }
            return nil
        }
        #expect(ratio(evenly: true).map { $0 < 0.8 } == true)
        #expect((ratio(evenly: true) ?? 1) < (ratio(evenly: false) ?? 0))
    }

    @Test func whereToJoin() {
        #expect(JoinPoint.down(pos: 100, arrived: 112) == 112)
        #expect(JoinPoint.down(pos: 100, arrived: 103) == 103)
        #expect(JoinPoint.down(pos: 100, arrived: 101) == nil) // too little in hand
    }

    /// A drop while the video still plays asks for more to spare, and the bytes counted come before the ratio.
    @Test func anEarlySizeHasRoom() {
        let stopped = SlowWatch.Slow(ratio: 0.2, played: 0), early = SlowWatch.Slow(ratio: 0.2, played: 0, speed: 2e6, early: true)
        #expect(stopped.speed(rate: 15e6) == 3e6 && stopped.share == 0.8)
        #expect(early.speed(rate: 15e6) == 2e6 && early.share == 0.6)
        #expect(name(Bandwidth.smaller(than: 0, rate: 15e6, speed: 2e6, share: 0.8)) == "480p")
        #expect(name(Bandwidth.smaller(than: 0, rate: 15e6, speed: 2e6, share: 0.6)) == "360p")
    }

    /// The speed is the last seconds' when those were slower.
    @Test func howFastItArrives() {
        var speed = ArrivalSpeed()
        var bytes = 0
        #expect(speed.now == nil)
        for i in 0..<24 {
            bytes += i < 14 ? 500_000 : 50_000
            speed.tick(Double(i) / 2, bytes: bytes)
        }
        #expect(abs((speed.now ?? 0) - 0.8e6) < 0.05e6)
    }

    /// A stream that's to take over is given up when it arrives slower than it plays.
    @Test func whenToGiveUpAJoin() {
        final class Stream {}
        let stream = Stream()
        func gaveUp(_ bitsPerSecond: Double, left: Double = 20, loading: Bool = true) -> Double? {
            var watch = JoinWatch()
            for i in 0..<30 {
                let t = Double(i) / 2
                if let got = watch.tick(t, stream: ObjectIdentifier(stream), loading: loading, bytes: Int(max(0, t - 1) * bitsPerSecond / 8),
                                        rate: 1_456_000, left: left) { return got }
            }
            return nil
        }
        #expect(gaveUp(0.6e6).map { abs($0 - 0.6e6) < 0.1e6 } == true)
        #expect(gaveUp(2e6) == nil)               // fast enough
        #expect(gaveUp(0.6e6, left: 3) == nil)    // too late to change anything
        #expect(gaveUp(0.6e6, loading: false) == nil)
        #expect(gaveUp(0) == 0)                   // nothing arrives at all
    }

    /// Dolby audio stays Dolby at every size, so it doesn't get louder.
    @Test func whatASizeDoesToTheAudio() throws {
        func track(_ codec: String, _ channels: Int) throws -> AudioTrackInfo {
            try JSONDecoder().decode(AudioTrackInfo.self, from: Data(#"{"index":0,"codec":"\#(codec)","channels":\#(channels)}"#.utf8))
        }
        func audio(_ size: String, _ codec: String, _ channels: Int) throws -> String { TranscodeMode.all[mode(size)].audio(try track(codec, channels)) }
        #expect(try audio("720p", "ac3", 6) == "audiocodec=copy")
        #expect(try audio("480p", "ac3", 6) == "audiocodec=copy")
        #expect(try audio("360p", "eac3", 6) == "audiocodec=copy")
        #expect(try audio("360p", "ac3", 2) == "audiocodec=copy")
        #expect(try audio("720p", "flac", 6) == "audiocodec=aac")
        #expect(try audio("Compatibility (Auto)", "flac", 6) == "audiocodec=copy")
        #expect(try audio("Compatibility (Safe)", "ac3", 6) == "audiocodec=aac&channels=2")
    }

    @Test func whenItsTooSlow() {
        #expect(run(600) { (false, $0, $0 + 5) } == nil)
        #expect(run(600) { ($0 < 4, max(0, $0 - 4), $0) } == nil) // slow to start, then fine
        let slow = run(60) { (true, 0, $0 * 0.17) }
        #expect((slow?.0 ?? 99) <= 7 && abs((slow?.1 ?? 0) - 0.17) < 0.02)
        let nothing = run(60) { _ in (true, 0, 0) }
        #expect((nothing?.0 ?? 0) >= 15 && nothing?.1 == nil)
        #expect((run(60) { ($0 > 20, min($0, 20), 20 + max(0, $0 - 20) * 0.8) }?.0 ?? 99) <= 27)
        #expect(run(300) { ($0 > 20 && $0 <= 22, $0 <= 20 ? $0 : $0 <= 22 ? 20 : $0 - 2, 1e6) } == nil) // one short stop
    }
}
