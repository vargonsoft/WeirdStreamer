import ImageIO
import SwiftUI
import UIKit

// The screensaver, as Android's Screensaver.kt and the web's js/screensaver.js: after the minutes this phone's Settings
// say without a touch, and with nothing playing, pictures of the open server's libraries pan and zoom over whatever is on
// screen, each with its title and year. The touch that ends it does nothing else. The server gives the pictures
// (GET /api/screensaver), from the libraries an admin lets it show and this phone doesn't leave out. It keeps the
// screen on to run, so it's off until turned on, and lets the phone sleep once it has run its time.

/// The minutes to choose from; 0 is off.
let screensaverMinutes = [0, 1, 2, 5, 10, 15, 20, 30, 60]

struct ScreensaverPicture: Decodable, Equatable {
    let title: String
    let year: Int?
    let image: String
    let small: Bool? // too small to fill a screen
}

struct ScreensaverLibrary: Decodable, Equatable, Identifiable {
    let id: String
    let name: String
}

struct ScreensaverReply: Decodable {
    let libraries: [ScreensaverLibrary]
    let pictures: [ScreensaverPicture]
}

/// How a picture moves in its time: its largest size, and its scale and corner at the start and the end.
struct Drift: Equatable {
    /// How far a picture is zoomed, and the least room it has to pan in.
    static let zoom: CGFloat = 1.18
    struct End: Equatable { let scale: CGFloat; let x: CGFloat; let y: CGFloat }
    let size: CGSize
    let from: End
    let to: End

    /// One plain move each: zoomed in, panned, zoomed out, panned, by `turn`. It always covers the screen. A pan is
    /// straight across or straight up or down: along a picture longer than the screen, else each in turn. One much longer
    /// is only panned, as a zoom would leave most of it out. A small one does the same in the middle, at half the
    /// screen's height.
    init(_ image: CGSize, on screen: CGSize, small: Bool, turn: Int) {
        let w = screen.width, h = screen.height
        let fit = small ? min(w * 0.6 / image.width, h * 0.5 / image.height) : max(w / image.width, h / image.height)
        let overX = image.width * fit / w, overY = image.height * fit / h
        let wide = overX > 1.05, tall = overY > 1.05, long = max(overX, overY) > 1.5
        let pan = turn / 2
        let across = wide || (!tall && pan % 2 == 0)
        let zooms = turn % 2 == 0 && !long
        let room: CGFloat = small ? 1 : zooms ? Self.zoom : max(1, Self.zoom / (across ? overX : overY))
        let pw = image.width * fit * room, ph = image.height * fit * room
        let middle: CGFloat = tall ? 0.4 : 0.5 // a tall photo's subject is mostly above its middle
        size = CGSize(width: pw, height: ph)
        if zooms {
            let far = 1 / Self.zoom
            let whole = End(scale: far, x: (w - pw * far) / 2, y: (h - ph * far) * middle)
            let close = End(scale: 1, x: (w - pw) / 2, y: (h - ph) * middle)
            from = turn % 4 == 0 ? whole : close
            to = turn % 4 == 0 ? close : whole
            return
        }
        let travel = across ? (small ? w * 0.16 : min(pw - w, w * 0.4)) : (small ? h * 0.12 : min(ph - h, h * 0.4))
        let back = (long ? turn : wide || tall ? pan : pan / 2) % 2 == 1
        let half = back ? -travel / 2 : travel / 2
        let x = (w - pw) / 2
        var y = (h - ph) * middle
        if !across && !small { y = min(max(y, h - ph + travel / 2), -travel / 2) }
        from = End(scale: 1, x: across ? x + half : x, y: across ? y : y + half)
        to = End(scale: 1, x: across ? x - half : x, y: across ? y : y - half)
    }
}

@MainActor @Observable
final class Screensaver {
    static let shared = Screensaver()
    static let pictureTime = 14.0 // each picture's time alone
    static let fade = 1.5
    /// The screen is kept on for it this long, then left to the phone's own sleep.
    private static let awake = 15 * 60.0

    /// Libraries an admin lets screensavers show, that the account can open.
    private(set) var libraries: [ScreensaverLibrary] = []
    @ObservationIgnored private var pictures: [ScreensaverPicture] = []
    /// What plays: they say whether they're paused.
    @ObservationIgnored weak var video: PlaybackModel?
    @ObservationIgnored weak var slideshow: SlideshowPlayback?

    @ObservationIgnored private var last = Date()
    @ObservationIgnored private var startedAt: Date?
    @ObservationIgnored private var window: UIWindow?
    @ObservationIgnored private var watch: Task<Void, Never>?
    @ObservationIgnored private weak var watched: UIWindow?
    @ObservationIgnored private var keepsOn = false
    @ObservationIgnored private var loadedFor = ""
    @ObservationIgnored private var loadedAt = Date.distantPast

    func touched() { last = Date() }

    func stop() {
        touched()
        startedAt = nil
        window?.isHidden = true
        window = nil
    }

    private func busy(_ model: AppModel) -> Bool {
        MusicPlayer.shared.playing || model.guideOpen != nil // the Guide always has something on
            || (model.playing != nil && video.map { $0.plays && $0.failure == nil } == true)
            || (model.slideshows.playing != nil && slideshow?.paused == false)
    }

    /// Looks every other second whether it's time, while the app is in front.
    func run(_ model: AppModel) {
        guard watch == nil else { return }
        touched()
        let typing = [UITextField.textDidChangeNotification, UITextView.textDidChangeNotification].map {
            NotificationCenter.default.addObserver(forName: $0, object: nil, queue: .main) { _ in
                MainActor.assumeIsolated { Screensaver.shared.touched() }
            }
        }
        watch = Task {
            while !Task.isCancelled {
                await look(model)
                try? await Task.sleep(for: .seconds(2))
            }
            typing.forEach { NotificationCenter.default.removeObserver($0) }
        }
    }

    /// The app went to the background, or its account is locked.
    func end() {
        watch?.cancel(); watch = nil
        stop()
        keepOn(false)
    }

    private func look(_ model: AppModel) async {
        watchTouches()
        let minutes = model.screensaverMinutes
        guard minutes > 0, !model.locked, let client = model.client, model.currentAddress != nil else {
            if window != nil { stop() }
            if loadedFor != "" { loadedFor = ""; libraries = []; pictures = [] }
            keepOn(false)
            return
        }
        if busy(model) {
            touched() // counted from when it's paused
            if window != nil { stop() }
            if model.slideshows.playing == nil { keepOn(false) } // a slideshow keeps the screen on itself
            return
        }
        let wanted = "\(client.baseURL.absoluteString) \(client.token ?? "") \(model.screensaverSkipped)"
        // Asked again each minute while there are none (a library just turned on)
        if loadedFor != wanted || pictures.isEmpty && Date().timeIntervalSince(loadedAt) > 60 {
            await load(model)
            loadedFor = wanted
            loadedAt = Date()
        }
        if let startedAt {
            if Date().timeIntervalSince(startedAt) > Self.awake { keepOn(false) } // it stays until the phone sleeps
            return
        }
        keepOn(!pictures.isEmpty)
        if !pictures.isEmpty, Date().timeIntervalSince(last) >= Double(minutes) * 60 { start(client, model) }
    }

    func load(_ model: AppModel) async {
        let reply: ScreensaverReply? = try? await model.client?.get("/api/screensaver", query: [("skip", model.screensaverSkipped)])
        libraries = reply?.libraries ?? []
        pictures = reply?.pictures ?? []
    }

    fileprivate func more(_ model: AppModel) async -> [ScreensaverPicture] {
        await load(model)
        return pictures
    }

    private func keepOn(_ on: Bool) {
        guard on != keepsOn || on && !UIApplication.shared.isIdleTimerDisabled else { return }
        keepsOn = on
        UIApplication.shared.isIdleTimerDisabled = on
    }

    private func start(_ client: ServerClient, _ model: AppModel) {
        guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first(where: { $0.activationState == .foregroundActive })
        else { return }
        startedAt = Date()
        // A window of its own, over the player, sheets and alerts
        let w = UIWindow(windowScene: scene)
        w.windowLevel = .alert + 1
        w.rootViewController = UIHostingController(rootView: ScreensaverView(client: client, model: model, pictures: pictures))
        w.isHidden = false
        window = w
    }

    private func watchTouches() {
        guard let main = UIApplication.shared.connectedScenes.compactMap({ ($0 as? UIWindowScene)?.windows.first { $0.windowLevel == .normal } }).first,
              main !== watched else { return }
        main.addGestureRecognizer(TouchWatcher())
        watched = main
    }
}

/// Sees every touch in the app's window and takes none.
private final class TouchWatcher: UIGestureRecognizer {
    init() {
        super.init(target: nil, action: nil)
        cancelsTouchesInView = false
        delaysTouchesEnded = false
    }
    override func touchesBegan(_ touches: Set<UITouch>, with event: UIEvent) { Screensaver.shared.touched() }
    override func touchesMoved(_ touches: Set<UITouch>, with event: UIEvent) { Screensaver.shared.touched() }
    override func touchesEnded(_ touches: Set<UITouch>, with event: UIEvent) { Screensaver.shared.touched(); state = .failed }
    override func touchesCancelled(_ touches: Set<UITouch>, with event: UIEvent) { state = .failed }
    override func canPrevent(_ other: UIGestureRecognizer) -> Bool { false }
    override func canBePrevented(by other: UIGestureRecognizer) -> Bool { false }
}

private struct ScreensaverView: View {
    let client: ServerClient
    let model: AppModel
    @State var pictures: [ScreensaverPicture]

    private struct Slide: Identifiable {
        let id: Int
        let picture: ScreensaverPicture
        let image: UIImage
    }
    @State private var slides: [Slide] = [] // the one before, while the next fades in, and the one now

    var body: some View {
        GeometryReader { geo in
            ZStack {
                Color.black
                ForEach(slides) { SlideView(picture: $0.picture, image: $0.image, turn: $0.id, screen: geo.size) }
            }
            .task { await run(geo.size) }
        }
        .ignoresSafeArea()
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .contentShape(Rectangle())
        .gesture(DragGesture(minimumDistance: 0).onEnded { _ in Screensaver.shared.stop() })
        .accessibilityLabel("Screensaver")
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { Screensaver.shared.stop() }
    }

    private func run(_ size: CGSize) async {
        let pixels = max(size.width, size.height) * UITraitCollection.current.displayScale * Drift.zoom
        var at = 0, turn = 0, failures = 0
        while !Task.isCancelled {
            if at >= pictures.count { // all seen: others
                let more = await Screensaver.shared.more(model)
                if !more.isEmpty { pictures = more }
                at = 0
            }
            let picture = pictures[at]
            at += 1
            let asked = Date()
            guard let image = await load(picture, pixels) else {
                failures += 1
                if Task.isCancelled { return }
                if failures >= min(pictures.count, 10) { Screensaver.shared.stop(); return } // the server's gone
                continue
            }
            failures = 0
            if !slides.isEmpty { // loaded during the one before
                try? await Task.sleep(for: .seconds(max(Screensaver.pictureTime - Date().timeIntervalSince(asked), 0)))
            }
            if Task.isCancelled { return }
            slides = slides.suffix(1) + [Slide(id: turn, picture: picture, image: image)]
            turn += 1
            try? await Task.sleep(for: .seconds(Screensaver.fade))
            slides = slides.suffix(1)
        }
    }

    /// The picture, no larger than it's drawn (a photo can be 48 megapixels).
    private func load(_ picture: ScreensaverPicture, _ pixels: CGFloat) async -> UIImage? {
        guard let url = client.url(for: picture.image), let data = try? await client.image(at: url) else { return nil }
        return await Task.detached { () -> UIImage? in
            guard let source = CGImageSourceCreateWithData(data as CFData, nil),
                  let props = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any],
                  let w = props[kCGImagePropertyPixelWidth] as? CGFloat, let h = props[kCGImagePropertyPixelHeight] as? CGFloat, w > 0, h > 0
            else { return UIImage(data: data) }
            // Its short side fills the screen's long side at most
            let options: [CFString: Any] = [kCGImageSourceCreateThumbnailFromImageAlways: true, kCGImageSourceCreateThumbnailWithTransform: true,
                                            kCGImageSourceShouldCacheImmediately: true,
                                            kCGImageSourceThumbnailMaxPixelSize: min(max(w, h), pixels * max(w, h) / min(w, h))]
            return CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary).map { UIImage(cgImage: $0) } ?? UIImage(data: data)
        }.value
    }
}

private struct SlideView: View {
    let picture: ScreensaverPicture
    let image: UIImage
    let turn: Int
    let screen: CGSize
    @State private var shown = false
    @State private var moved = false

    var body: some View {
        let d = Drift(image.size, on: screen, small: picture.small == true, turn: turn)
        let right = turn % 2 == 1
        ZStack(alignment: .topLeading) {
            Color.black
            Image(uiImage: image).resizable().frame(width: d.size.width, height: d.size.height)
                .scaleEffect(moved ? d.to.scale : d.from.scale, anchor: .topLeading)
                .offset(x: moved ? d.to.x : d.from.x, y: moved ? d.to.y : d.from.y)
        }
        .frame(width: screen.width, height: screen.height, alignment: .topLeading)
        .clipped()
        // The title takes turns at the bottom corners, so that nothing stays in one place
        .overlay(alignment: right ? .bottomTrailing : .bottomLeading) {
            VStack(alignment: right ? .trailing : .leading, spacing: 2) {
                Text(picture.title).font(.title.weight(.semibold)).lineLimit(2).multilineTextAlignment(right ? .trailing : .leading)
                if let year = picture.year, year > 0 { Text(String(year)).font(.title3).opacity(0.85) }
            }
            .foregroundStyle(.white).shadow(color: .black, radius: 6, y: 1)
            .frame(maxWidth: screen.width * 0.75, alignment: right ? .trailing : .leading)
            .padding(.horizontal, 28).padding(.vertical, 36)
        }
        .opacity(shown ? 1 : 0)
        .onAppear {
            withAnimation(.easeInOut(duration: Screensaver.fade)) { shown = true }
            withAnimation(.linear(duration: Screensaver.pictureTime + 2 * Screensaver.fade)) { moved = true }
        }
    }
}

/// Settings › App: its minutes, and the libraries it shows.
struct ScreensaverSettings: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        SettingsRow(title: "Screensaver",
                    detail: "Shows library pictures after this long without a touch, when nothing is playing. It keeps the screen on, which uses the battery.") {
            Picker("Screensaver", selection: Binding(get: { model.screensaverMinutes },
                                                     set: { model.setSetting("screensaver_minutes", String($0)) })) {
                ForEach(screensaverMinutes, id: \.self) { Text($0 == 0 ? "Off" : $0 == 1 ? "1 minute" : "\($0) minutes").tag($0) }
            }
            .labelsHidden()
        }
        if model.screensaverMinutes > 0 {
            let libraries = Screensaver.shared.libraries
            if libraries.isEmpty {
                Text(model.currentAddress == nil ? "Open a server to choose the screensaver libraries."
                     : "The screensaver has no libraries yet. An admin turns on Show in screensaver in each library\u{2019}s settings (Server).")
                    .font(.footnote).foregroundStyle(Palette.muted).padding(.horizontal, 16).padding(.bottom, 8)
            }
            ForEach(libraries) { lib in
                Toggle("Screensaver: \(lib.name)", isOn: Binding(
                    get: { !model.screensaverSkips(lib.id) }, set: { model.setScreensaver(lib.id, shown: $0) }))
                    .padding(.horizontal, 16).padding(.vertical, 6)
            }
        }
    }
}
