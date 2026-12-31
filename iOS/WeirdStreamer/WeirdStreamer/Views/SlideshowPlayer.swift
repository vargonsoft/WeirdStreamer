import AVFoundation
import SwiftUI

/// A slideshow playing: each item in turn, a photo for its time, a video or song to its end; it closes after the last.
/// A swipe goes to the previous or next item, a tap pauses. Nothing skips within a video, no progress is saved, and
/// nothing leaves the slideshow. As Android's SlideshowPlayer.kt.
@MainActor @Observable
final class SlideshowPlayback {
    let items: [ContinueItem]
    private let usual: Int
    private let client: ServerClient
    private let close: (String?) -> Void
    let player = AVPlayer()

    private(set) var at = 0
    private(set) var paused = false
    /// The item is on screen.
    private(set) var ready = false
    private(set) var photo: UIImage?
    var item: ContinueItem { items[at] }

    @ObservationIgnored private var way = 1 // the way it last moved: an item that can't be shown is passed over
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var clock: Task<Void, Never>?
    @ObservationIgnored private var left = 0.0 // of a photo's time
    @ObservationIgnored private var relay: HLSRelay?
    @ObservationIgnored private var ahead: (path: String, load: Task<UIImage?, Never>)?
    @ObservationIgnored private var closed = false

    init(_ show: Slideshow, client: ServerClient, close: @escaping (String?) -> Void) {
        items = show.items ?? []
        usual = max(show.defaultSeconds ?? 0, 1)
        self.client = client
        self.close = close
    }

    func start() {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        UIApplication.shared.isIdleTimerDisabled = true // photos wouldn't keep the screen on
        Screensaver.shared.slideshow = self
        go(0)
    }

    func stop() {
        closed = true
        task?.cancel(); clock?.cancel(); ahead?.load.cancel()
        dropMedia()
        UIApplication.shared.isIdleTimerDisabled = false
    }

    func move(_ by: Int) { failures = 0; go(at + by) }

    func toggle() {
        paused.toggle()
        if item.isPhoto { if ready { runClock() } } else if paused { player.pause() } else { player.play() }
    }

    private func go(_ to: Int) {
        guard !closed else { return }
        guard to < items.count else { close(nil); return }
        way = to < at ? -1 : 1
        task?.cancel(); clock?.cancel()
        dropMedia()
        at = max(to, 0)
        ready = false
        task = Task { await show() }
    }

    private func failed() {
        failures += 1
        if failures >= items.count { close("Nothing in this slideshow can be shown"); return }
        if at + way < 0 { way = 1 }
        go(at + way)
    }

    private func shown() { ready = true; failures = 0 }

    private func dropMedia() {
        player.pause()
        player.replaceCurrentItem(with: nil)
        if let relay { HLSServer.shared.remove(relay) }
        relay = nil
    }

    private func show() async {
        let item = item
        if item.isPhoto {
            let image = await (ahead?.path == item.path ? ahead!.load : load(item.path)).value
            guard !Task.isCancelled else { return }
            guard let image else { ahead = nil; failed(); return }
            photo = image // the one before stayed until now
            shown()
            left = Double(item.seconds.flatMap { $0 > 0 ? $0 : nil } ?? usual)
            runClock()
        } else {
            if item.track != nil { photo = nil; shown() } // its card doesn't wait for the sound
            guard await play(item) else { if !Task.isCancelled { failed() }; return }
        }
        // The next photo is fetched ahead
        if at + 1 < items.count, items[at + 1].isPhoto, ahead?.path != items[at + 1].path {
            ahead = (items[at + 1].path, load(items[at + 1].path))
        }
        guard !item.isPhoto else { return }
        guard await ended() else { if !Task.isCancelled { failed() }; return }
        if !Task.isCancelled { go(at + 1) }
    }

    /// A photo's time, which stands still while paused.
    private func runClock() {
        clock?.cancel()
        guard !paused else { return }
        clock = Task {
            let from = Date()
            try? await Task.sleep(for: .seconds(left))
            if Task.isCancelled { left = max(left - Date().timeIntervalSince(from), 0) } else { go(at + 1) }
        }
    }

    private func load(_ path: String) -> Task<UIImage?, Never> {
        Task {
            guard let data = try? await client.image(at: client.streamURL(for: path)) else { return nil }
            if let image = UIImage(data: data) { return await image.byPreparingForDisplay() ?? image }
            // ImageIO can refuse a JPEG with a motion clip after it: then just the picture part
            return embeddedVideo(in: data).flatMap { UIImage(data: data[..<pictureEnd(data, before: $0.lowerBound)]) }
        }
    }

    /// Plays a video or song by its streams in turn, each tried when the one before fails.
    private func play(_ item: ContinueItem) async -> Bool {
        let codecs: CodecsInfo? = item.track != nil || isDiscPath(item.path) ? nil
            : try? await client.get("/api/media/codecs", query: [("path", ServerClient.encodePath(item.path))])
        for query in Self.streams(item, codecs, server: client.baseURL.absoluteString) {
            guard !Task.isCancelled else { return false }
            dropMedia()
            let next: AVPlayerItem
            do {
                if query.isEmpty {
                    next = AVPlayerItem(asset: OriginalLoader.asset(for: client.streamURL(for: item.path), token: client.token))
                } else if item.track != nil {
                    next = AVPlayerItem(url: try await MusicCache.shared.file(client, path: item.path, query: query))
                } else {
                    let (relayed, relay) = try await SeamlessStreams.relayed(client.streamURL(for: item.path, query: query), token: client.token,
                                                                             length: codecs?.duration ?? item.duration ?? 0)
                    guard !Task.isCancelled else { HLSServer.shared.remove(relay); return false }
                    self.relay = relay
                    next = relayed
                }
            } catch { continue }
            guard !Task.isCancelled else { return false }
            player.replaceCurrentItem(with: next)
            if !paused { player.play() }
            while next.status == .unknown {
                try? await Task.sleep(for: .milliseconds(100))
                if Task.isCancelled { return false }
            }
            if next.status == .readyToPlay { photo = nil; shown(); return true }
        }
        return false
    }

    /// Waits for what plays to end; false when it fails on the way.
    private func ended() async -> Bool {
        guard let playing = player.currentItem else { return false }
        let finished = Task { for await _ in NotificationCenter.default.notifications(named: .AVPlayerItemDidPlayToEndTime, object: playing) { return } }
        defer { finished.cancel() }
        return await withTaskGroup(of: Bool.self) { group in
            group.addTask { await finished.value; return !finished.isCancelled }
            group.addTask {
                while !Task.isCancelled {
                    try? await Task.sleep(for: .seconds(1))
                    if await playing.status == .failed { return false }
                }
                return false
            }
            let first = await withTaskCancellationHandler { await group.next() ?? false } onCancel: { finished.cancel() }
            finished.cancel()
            group.cancelAll()
            return first
        }
    }

    /// A video's or song's streams (URL parameters, "" the file itself), best first. The last converts everything.
    static func streams(_ item: ContinueItem, _ codecs: CodecsInfo?, server: String) -> [String] {
        if let track = item.track { return [MusicPlayer.conversion(for: track.codec ?? "", quality: "original"), MusicPlayer.fallback(for: track)] }
        let last = "transcode=1&audiocodec=aac&channels=2"
        if isDiscPath(item.path) { return [last] }
        let track = codecs?.audio?.first { $0.default == true } ?? codecs?.audio?.first
        // A connection too slow for the file a while ago: a size that fits
        let mode = TranscodeMode.all[Bandwidth.startSize(server: server, rate: codecs?.bitrate ?? 0, sound: TranscodeMode.dolbyRate(track)) ?? 0]
        let size = mode.bitrate.flatMap { b in mode.resolution.map { "&bitrate=\(b)&resolution=\($0)" } } ?? ""
        let video = codecs?.video
        let copy = mode.rate == 0 && video?.codec == "h264" && ["yuv420p", "yuvj420p"].contains(video?.pixFmt ?? "")
        let original = mode.rate == 0 && codecs.map { OfflinePlayback.of($0, path: item.path).plays } == true
        return (original ? [""] : []) + [(copy ? "transcode=audio" : "transcode=1" + size) + "&" + mode.audio(track), last + size]
    }
}

struct SlideshowScreen: View {
    @Environment(AppModel.self) private var model
    @Environment(\.scenePhase) private var scenePhase
    @State private var playback: SlideshowPlayback?
    @State private var controls = true
    @State private var touched = 0
    @State private var waiting = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if let p = playback { content(p) }
        }
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .task {
            guard playback == nil, let show = model.slideshows.playing, let client = model.client else { return }
            let p = SlideshowPlayback(show, client: client) { message in
                if let message { model.notice = message }
                model.slideshows.playing = nil
            }
            playback = p
            p.start()
        }
        .onDisappear { playback?.stop() }
        .onChange(of: scenePhase) { _, phase in
            if phase == .background, let p = playback, !p.paused { p.toggle() }
        }
    }

    @ViewBuilder private func content(_ p: SlideshowPlayback) -> some View {
        let item = p.item
        ZStack {
            VideoLayerView(player: p.player, aspect: nil).ignoresSafeArea()
                .opacity(item.isPhoto || item.track != nil || !p.ready ? 0 : 1)
            if let photo = p.photo {
                Image(uiImage: photo).resizable().scaledToFit().ignoresSafeArea()
                    .id(ObjectIdentifier(photo)).transition(.opacity)
                    .accessibilityLabel(item.name)
            }
            if let track = item.track, p.ready { song(item, track) }
            if waiting && !p.ready && !p.paused { ProgressView().controlSize(.large).tint(.white) }
        }
        .animation(.easeInOut(duration: 0.35), value: p.photo.map(ObjectIdentifier.init))
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .contentShape(Rectangle())
        .onTapGesture { p.toggle(); touched += 1 }
        .gesture(DragGesture(minimumDistance: 24).onEnded { drag in
            let d = drag.translation
            if abs(d.width) > 48, abs(d.width) > abs(d.height) { p.move(d.width < 0 ? 1 : -1); touched += 1 }
        })
        .overlay {
            if p.paused {
                Image(systemName: "pause.fill").font(.system(size: 40)).foregroundStyle(.white)
                    .padding(20).background(.black.opacity(0.55), in: Circle()).allowsHitTesting(false)
            }
        }
        .overlay(alignment: .top) { if controls { topBar(p, item) } }
        .overlay(alignment: .bottom) { if controls { bottomBar(p) } }
        .task(id: "\(p.at)-\(p.ready)") { // for more than a moment
            waiting = false
            try? await Task.sleep(for: .milliseconds(700))
            if !Task.isCancelled { waiting = true }
        }
        .task(id: "\(touched)-\(p.paused)") {
            controls = true
            guard !p.paused else { return }
            try? await Task.sleep(for: .seconds(3))
            if !Task.isCancelled { withAnimation { controls = false } }
        }
    }

    private func song(_ item: ContinueItem, _ track: MusicTrack) -> some View {
        VStack(spacing: 10) {
            if track.cover != nil { MusicCover(cover: track.cover).frame(maxWidth: 320, maxHeight: 320).aspectRatio(1, contentMode: .fit) }
            else { Image(systemName: "music.note").font(.system(size: 90)) }
            Text(item.titleLines.0).font(.title2.weight(.semibold)).multilineTextAlignment(.center)
            if let line = item.titleLines.1 { Text(line).opacity(0.75).multilineTextAlignment(.center) }
        }
        .foregroundStyle(.white).padding(24)
    }

    private func topBar(_ p: SlideshowPlayback, _ item: ContinueItem) -> some View {
        HStack(spacing: 12) {
            Text(item.titleLines.0).font(.headline).lineLimit(1)
            Spacer()
            Text("\(p.at + 1) of \(p.items.count)").font(.subheadline)
            PlayerIcon(system: "xmark", label: "Close") { model.slideshows.playing = nil }
        }
        .foregroundStyle(.white).padding(.leading, 16).padding(.trailing, 4).padding(.vertical, 4)
        .background(LinearGradient(colors: [.black.opacity(0.7), .clear], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }

    private func bottomBar(_ p: SlideshowPlayback) -> some View {
        HStack(spacing: 32) {
            PlayerIcon(system: "backward.end.fill", label: "Previous") { p.move(-1); touched += 1 }
            PlayerIcon(system: p.paused ? "play.fill" : "pause.fill", label: p.paused ? "Play" : "Pause") { p.toggle(); touched += 1 }
            PlayerIcon(system: "forward.end.fill", label: "Next") { p.move(1); touched += 1 }
        }
        .foregroundStyle(.white).frame(maxWidth: .infinity).padding(.vertical, 8)
        .background(LinearGradient(colors: [.clear, .black.opacity(0.7)], startPoint: .top, endPoint: .bottom).ignoresSafeArea())
    }
}
