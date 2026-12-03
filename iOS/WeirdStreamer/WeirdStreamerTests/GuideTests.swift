import Foundation
import Testing
@testable import WeirdStreamer

/// The Guide's replies (handlers/guide.go, guide.ProgramInfo), as the server writes them.
@MainActor
struct GuideTests {

    private func decode<T: Decodable>(_ type: T.Type, _ text: String) throws -> T {
        try ServerClient.decode(type, from: Data(text.utf8))
    }

    /// The Guide tab: GET /api/admin/guide's reply, and PUT's body with the server's keys.
    @Test func guideSettings() throws {
        let g = try decode(GuideAdmin.self, """
        {"prime_time":20,"weather_zip":"10001","libraries":[
          {"id":"a","name":"Shows","type":"tv","groups":["family"],"typed":false},
          {"id":"b","name":"Late Shows","type":"","groups":["night"],"typed":true}],
         "typed_channels":[{"id":"d1","type":"latenight","libraries":["b"],"max":4,"number":100,"groups":["night"],
           "channels":[{"number":100,"name":"WBNQ"},{"number":101,"name":"WPLN"}]}],
         "types":[{"id":"latenight","name":"Late Night"},{"id":"kids","name":"Kids"}],
         "max_channels":4,"max_typed":10,"music_tracks":20,"voice_overs":true}
        """)
        #expect(g.libraries.map(\.id) == ["a", "b"])
        #expect(g.libraries[1].typed)
        #expect(g.typedChannels[0].channels.map(\.number) == [100, 101])
        #expect(g.typedChannels[0].groups == ["night"])
        #expect(g.maxTyped == 10 && g.voiceOvers)

        let body = GuideAdminSave(primeTime: 19, weatherZip: "02139",
                                  typedChannels: [.init(id: "", type: "kids", libraries: ["a"], max: 2)])
        let json = try #require(try JSONSerialization.jsonObject(with: ServerClient.encodeBody(body, snakeCase: true)) as? [String: Any])
        #expect(json["prime_time"] as? Int == 19)
        #expect(json["weather_zip"] as? String == "02139")
        #expect(json["libraries"] == nil) // a library's Guide switches are its dialog's (/api/admin/libraries)
        let typed = try #require((json["typed_channels"] as? [[String: Any]])?.first)
        #expect(typed["id"] as? String == "" && typed["max"] as? Int == 2 && typed["libraries"] as? [String] == ["a"])
    }

    @Test func available() throws {
        #expect(try decode(GuideAvailable.self, #"{"available":true}"#).available == true)
    }

    @Test func listings() throws {
        let g = try decode(GuideListings.self, """
        {"now":1764000000000,"from":1763999100000,"to":1764011700000,"channels":[
          {"number":14,"name":"Movies","genre":"Movies","color":"#6a3a62",
           "logo":"/api/guide/logo?channel=14&v=abc","listings":[
             {"start":1763999100000,"end":1764006300000,
              "info":{"kind":"movie","tmdb_id":812,"library":"01c6653f","title":"Aladdin","year":1992,
                      "rating":"G","genres":["Animation","Family"],"overview":"A street urchin…","poster":"/artwork/movie/812.jpg"}},
             {"start":1764006300000,"end":1764011700000}]},
          {"number":15,"name":"Variety","genre":"Variety","color":"#204060","logo":"/api/guide/logo?channel=15&v=def"}]}
        """)
        #expect(g.from == 1763999100000)
        #expect(g.channels?.map(\.number) == [14, 15])
        let movie = try #require(g.channels?[0].listings?[0].info)
        #expect(movie.tmdbId == 812)
        #expect(movie.year == 1992)
        #expect(movie.genres == ["Animation", "Family"])
        #expect(movie.episodeLabel == nil)
        #expect(g.channels?[0].listings?[1].info == nil) // off the air
        #expect(g.channels?[1].listings == nil)
    }

    /// The program on now that began at the quarter past fills the grid from its left edge once the one before has ended.
    @Test func gridRowStretches() {
        let m: Int64 = 60_000, from: Int64 = 1_764_000_000_000 - 1_764_000_000_000 % GuideModel.halfHour
        let before = GuideListing(start: from - 30 * m, end: from + 15 * m, info: nil)
        let quarter = GuideListing(start: from + 15 * m, end: from + 45 * m, info: nil)
        let next = GuideListing(start: from + 45 * m, end: from + 75 * m, info: nil)
        let rows = [before, quarter, next]
        // 7:10: the one before is still on, and everything is where it is
        #expect(gridRow(rows, from: from, now: from + 10 * m).map(\.shownFrom) == [before.start, quarter.start, next.start])
        // 7:20: the 7:15 program is drawn from 7:00, the ended one not at all, the 7:45 one where it is
        let later = gridRow(rows, from: from, now: from + 20 * m)
        #expect(later.map(\.listing.start) == [quarter.start, next.start])
        #expect(later.map(\.shownFrom) == [from, next.start])
        // a program that began at the grid's edge, or before it, isn't moved
        let whole = [GuideListing(start: from, end: from + 30 * m, info: nil)]
        #expect(gridRow(whole, from: from, now: from + 20 * m).map(\.shownFrom) == [from])
    }

    @Test func listingSpans() throws {
        // The Guide channel's listings: each program clipped to the window, the gaps as spans of their own, a
        // channel of its own's same-titled half hours as one span.
        let c = try decode(GuideChannel.self, #"""
        {"number":50,"name":"Movies","listings":[
         {"start":0,"end":5400000,"info":{"kind":"movie","title":"Annie"}},
         {"start":7200000,"end":9000000,"info":{"kind":"movie","title":"Aladdin"}}]}
        """#)
        let spans = WeirdStreamer.listingSpans(c, from: 1_800_000, to: 7_200_000)
        #expect(spans.map { [$0.start, $0.end] } == [[1_800_000, 5_400_000], [5_400_000, 7_200_000]])
        #expect(spans.map { $0.listing?.info?.title } == ["Annie", nil])
        let weather = try decode(GuideChannel.self, #"""
        {"number":20,"name":"Weather","kind":"weather","listings":[
         {"start":0,"end":1800000,"info":{"kind":"channel","title":"Local Forecast"}},
         {"start":1800000,"end":3600000,"info":{"kind":"channel","title":"Local Forecast"}}]}
        """#)
        #expect(WeirdStreamer.listingSpans(weather, from: 0, to: 5_400_000).map { [$0.start, $0.end] } == [[0, 3_600_000], [3_600_000, 5_400_000]])
    }

    @Test func now() throws {
        let n = try decode(GuideNow.self, """
        {"channel":{"number":15,"name":"Variety","genre":"Variety","color":"#204060","logo":"/api/guide/logo?channel=15"},
         "kind":"program","path":"01c6653f/Spartacus/S01E04.mkv","offset":312.5,"start":1763999100000,"end":1764000900000,
         "program":{"kind":"show","tmdb_id":46296,"library":"01c6653f","title":"Spartacus","season":1,"episode":4,
                    "episode_title":"The Thing in the Pit","episode_overview":"Spartacus fights in the Pits."},
         "next":{"kind":"show","tmdb_id":46296,"library":"01c6653f","title":"Spartacus","season":1,"episode":5},
         "next_start":1764000900000,"server_time":1764000000000}
        """)
        #expect(n.kind == "program")
        #expect(n.offset == 312.5)
        #expect(n.nextStart == 1764000900000)
        #expect(n.serverTime == 1764000000000)
        #expect(n.program?.episodeLabel == "S1E4 · The Thing in the Pit")
        #expect(n.next?.episodeLabel == "S1E5")
    }

    @Test func bumperHasNoPath() throws {
        let n = try decode(GuideNow.self, """
        {"channel":{"number":2,"name":"WKBT","logo":""},"kind":"bumper","offset":4,"start":1,"end":2,"server_time":1}
        """)
        #expect(n.path == nil)
        #expect(n.next == nil)
        #expect(n.nextStart == nil)
    }

    @Test func guideChannelBlock() throws {
        let n = try decode(GuideNow.self, """
        {"channel":{"number":1,"name":"Guide","logo":"/api/guide/logo?channel=1","kind":"guide"},
         "kind":"promo","offset":12,"start":1,"end":2,"server_time":1,
         "program":{"kind":"show","title":"Spartacus","season":1,"episode":3},
         "airs":1764000900000,"airs_on":{"number":15,"name":"Variety","logo":"/api/guide/logo?channel=15"},
         "music":{"url":"/api/guide/music?name=Local%20Forecast.mp3","title":"Local Forecast","credit":"\\"Local Forecast\\" by Kevin MacLeod",
                  "offset":42.5,"start":1,"end":2}}
        """)
        #expect(n.channel.kind == "guide")
        #expect(n.airs == 1764000900000)
        #expect(n.airsOn?.number == 15)
        #expect(n.music?.offset == 42.5)
        #expect(n.music?.credit?.hasPrefix("\"Local Forecast\"") == true)
    }

    @Test func weatherAreas() throws {
        // GET /api/guide/weather's regional and national pages (guide.WeatherArea)
        let w = try decode(GuideWeather.self, #"""
        {"place":"New York, NY","zip":"10001","periods":[],"alerts":[],"radar":true,
         "regional":{"map":"/api/guide/weather/map?region=regional&v=10001","cities":[
          {"name":"New York","state":"NY","x":0.5,"y":0.52,"on_map":true,"temp":54,"conditions":"Partly Cloudy","icon":"cloudsun",
           "wind_dir":"SSW","wind":11,"high":57,"low":45,"forecast":"Chance Rain Showers","day_icon":"rain"}]},
         "national":{"map":"/api/guide/weather/map?region=national","cities":[
          {"name":"Boston","state":"MA","x":0.89,"y":0.27,"on_map":false,"high":60,"low":46,"forecast":"Chance Light Rain","day_icon":"rain"}]}}
        """#)
        let ny = try #require(w.regional?.cities.first)
        #expect(ny.temp == 54 && ny.windDir == "SSW" && ny.dayIcon == "rain" && ny.onMap == true && ny.x == 0.5)
        #expect(w.national?.cities.first?.onMap == false && w.national?.map == "/api/guide/weather/map?region=national")
    }

    @Test func weather() throws {
        let w = try decode(GuideWeather.self, """
        {"place":"New York, NY","zip":"10001","updated":1,"radar":true,
         "current":{"time":1,"station":"Central Park","conditions":"Cloudy","icon":"cloud","temp":43,"feels_like":35,
                    "dewpoint":35,"humidity":73,"wind_dir":"ENE","wind":18,"pressure":30.46,"visibility":10},
         "periods":[{"name":"Tonight","daytime":false,"temp":51,"forecast":"Heavy Rain","detail":"Rain.","icon":"rain","wind":"SE 13 mph","precip":100}],
         "alerts":[{"event":"High Wind Warning","headline":"High Wind Warning until 6 PM","severity":"Severe"}]}
        """)
        #expect(w.current?.feelsLike == 35)
        #expect(w.current?.windDir == "ENE")
        #expect(w.periods?.first?.precip == 100)
        #expect(w.periods?.first?.daytime == false)
        #expect(w.alerts?.first?.headline == "High Wind Warning until 6 PM")
        #expect(w.radar == true)
        let failed = try decode(GuideWeather.self, #"{"zip":"00000","periods":[],"alerts":[],"radar":false,"error":"00000 isn't a US ZIP code"}"#)
        #expect(failed.current == nil && failed.error != nil)
    }

    @Test func voiceOver() throws {
        let n = try decode(GuideNow.self, """
        {"channel":{"number":30,"name":"Variety","logo":"/api/guide/logo?channel=30"},"kind":"program",
         "path":"c05c48ef/Spartacus/S01E01.mp4","offset":12,"start":1,"end":2,"server_time":1,
         "voice_over":{"url":"/api/guide/voiceover?key=5c5234ccc5a2f140ab97f237","at":41,"seconds":5.1,
                       "squeeze_at":40.5,"line":"Stay tuned for Spartacus, next on Channel 30.","announcer":"Ryan"}}
        """)
        #expect(n.voiceOver?.at == 41)
        #expect(n.voiceOver?.squeezeAt == 40.5)
        #expect(n.voiceOver?.announcer == "Ryan")
        let unsqueezed = try decode(GuideVoiceOver.self, #"{"url":"/x","at":50,"seconds":5,"line":"…","announcer":"HFC Female"}"#)
        #expect(unsqueezed.squeezeAt == nil)
    }

    @Test func quarterStarts() throws {
        let base = Calendar.current.date(from: DateComponents(year: 2026, month: 12, day: 5, hour: 20))!
        let ms = { (minutes: Int) in Int64(base.addingTimeInterval(Double(minutes) * 60).timeIntervalSince1970 * 1000) }
        #expect(quarterStart(ms(0)) == nil)
        #expect(quarterStart(ms(30)) == nil)
        #expect(quarterStart(ms(15)) == "(\(guideTime(ms(15))))")
        #expect(quarterStart(ms(45)) != nil)
    }
}
