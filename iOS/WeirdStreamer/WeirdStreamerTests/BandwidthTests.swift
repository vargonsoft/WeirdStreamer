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
