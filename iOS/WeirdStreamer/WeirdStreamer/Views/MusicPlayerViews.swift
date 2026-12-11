import SwiftUI

// The iPhone's music player (docs/MUSIC.md, Clients; Android's PhoneMusicPlayer.kt): the mini player docked
// under every screen while the queue has music, and the now-playing screen it opens, with the queue.

/// The track playing: cover, title, artist, play/pause and next, a progress line along its top. A tap opens
/// now playing.
struct MiniPlayer: View {
    private var player: MusicPlayer { MusicPlayer.shared }

    var body: some View {
        if let e = player.current {
            let t = e.track
            VStack(spacing: 0) {
                GeometryReader { geo in
                    Rectangle().fill(Palette.accent)
                        .frame(width: t.duration > 0 ? geo.size.width * min(max(player.position / t.duration, 0), 1) : 0)
                }
                .frame(height: 2)
                HStack(spacing: 10) {
                    MusicCover(cover: e.cover, placeholder: "music.note").frame(width: 44, height: 44)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(t.title).font(.subheadline.weight(.semibold)).lineLimit(1)
                        if !t.artist.isEmpty { Text(t.artist).font(.caption).foregroundStyle(Palette.muted).lineLimit(1) }
                    }
                    Spacer(minLength: 4)
                    if player.loading { ProgressView().frame(width: 32) }
                    Button { player.toggle() } label: {
                        Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.system(size: 22)).frame(width: 44, height: 44)
                    }
                    .accessibilityLabel(player.playing ? "Pause" : "Play")
                    Button { player.next() } label: {
                        Image(systemName: "forward.fill").font(.system(size: 20)).frame(width: 44, height: 44)
                    }
                    .disabled(!player.hasNext)
                    .accessibilityLabel("Next")
                }
                .foregroundStyle(Palette.text)
                .padding(.horizontal, 8).padding(.vertical, 6)
            }
            .background(Palette.panel)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
            .onTapGesture { player.nowPlayingOpen = true }
            .padding(.horizontal, 8).padding(.bottom, 4)
        }
    }
}

/// Now playing: the cover, the seek bar and the controls, or the queue; Add to playlist, and Go to album or artist.
struct NowPlayingView: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var showQueue = false
    @State private var showLyrics = false
    @State private var adding: [MusicTrack]?
    @State private var savingQueue = false
    @State private var name = ""
    @State private var seeking: Double?
    @State private var notice: String?
    private var player: MusicPlayer { MusicPlayer.shared }

    var body: some View {
        ZStack {
            ThemeBackground()
            VStack(spacing: 8) {
                HStack {
                    Button { dismiss() } label: { Image(systemName: "chevron.down").font(.system(size: 20)).frame(width: 44, height: 44) }
                        .accessibilityLabel("Close")
                    Spacer()
                    Text(showQueue ? "Queue" : showLyrics ? "Lyrics" : "Now playing").font(.headline)
                    Spacer()
                    Button { showLyrics.toggle(); showQueue = false } label: {
                        Image(systemName: "quote.bubble").font(.system(size: 20)).frame(width: 44, height: 44)
                            .foregroundStyle(showLyrics && !showQueue ? Palette.accent : Palette.text)
                    }
                    .accessibilityLabel(showLyrics ? "Hide the lyrics" : "Lyrics")
                    Button { showQueue.toggle() } label: {
                        Image(systemName: showQueue ? "opticaldisc" : "list.bullet").font(.system(size: 20)).frame(width: 44, height: 44)
                    }
                    .accessibilityLabel(showQueue ? "Now playing" : "Queue")
                }
                if let e = player.current {
                    if showQueue {
                        QueueView { name = ""; savingQueue = true }
                    } else {
                        playingNow(e)
                    }
                }
            }
            .foregroundStyle(Palette.text)
            .padding(.horizontal, 16)
            if let notice {
                VStack {
                    Spacer()
                    Text(notice).font(.subheadline).padding(.horizontal, 16).padding(.vertical, 10)
                        .background(Palette.raised, in: Capsule()).padding(.bottom, 24)
                }
                .task(id: notice) { try? await Task.sleep(for: .seconds(3)); self.notice = nil }
            }
        }
        .themed()
        .onChange(of: player.current == nil) { _, gone in if gone { dismiss() } }
        .sheet(isPresented: Binding(get: { adding != nil }, set: { if !$0 { adding = nil } })) {
            if let client = player.client {
                AddToPlaylistSheet(client: client, tracks: adding ?? []) { message in
                    notice = message
                    model.music?.load(.playlists)
                }
            }
        }
        .alert("Save the queue as a playlist", isPresented: $savingQueue) {
            TextField("Name", text: $name)
            Button("Cancel", role: .cancel) {}
            Button("Save") {
                guard let client = player.client, !name.trimmingCharacters(in: .whitespaces).isEmpty else { return }
                let tracks = player.queue.map(\.track)
                Task {
                    notice = await MusicPlaylists.create(client, name, tracks)
                    model.music?.load(.playlists)
                }
            }
        }
    }

    @ViewBuilder private func playingNow(_ e: MusicPlayer.Entry) -> some View {
        let t = e.track
        let length = max(t.duration, 1)
        if showLyrics {
            // The lyrics in the cover's place, the track's names above the seek bar
            MusicLyricsView(entry: e).frame(maxWidth: .infinity, maxHeight: .infinity)
            VStack(alignment: .leading, spacing: 2) {
                Text(t.title).font(.headline).lineLimit(1)
                if !t.artist.isEmpty { Text(t.artist).font(.caption).foregroundStyle(Palette.muted).lineLimit(1) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
        VStack(spacing: 6) {
            Spacer(minLength: 0)
            MusicCover(cover: e.cover, size: 1200, placeholder: "music.note").frame(maxWidth: 420)
            Text(t.title).font(.title2.weight(.semibold)).multilineTextAlignment(.center).lineLimit(2).padding(.top, 16)
            let sub = [t.artist, t.album].filter { !$0.isEmpty }.joined(separator: " · ")
            if !sub.isEmpty { Text(sub).font(.subheadline).foregroundStyle(Palette.muted).lineLimit(1) }
            if let format = t.format, !format.isEmpty {
                Text(format + (e.conversion.isEmpty ? "" : " · converted")).font(.caption2).foregroundStyle(Palette.muted)
            }
            Spacer(minLength: 0)
        }
        .frame(maxWidth: .infinity)
        }
        Slider(value: Binding(get: { seeking ?? min(player.position, length) }, set: { seeking = $0 }), in: 0...length, onEditingChanged: { editing in
            if !editing, let s = seeking { player.seek(to: s); seeking = nil }
        })
        .tint(Palette.accent)
        HStack {
            Text(musicTime(seeking ?? player.position))
            Spacer()
            if player.loading { ProgressView().controlSize(.small) }
            Spacer()
            Text(musicTime(t.duration))
        }
        .font(.caption.monospacedDigit()).foregroundStyle(Palette.muted)
        HStack {
            Button { player.toggleShuffle() } label: { Image(systemName: "shuffle").font(.system(size: 20)) }
                .foregroundStyle(player.shuffled ? Palette.accent : Palette.muted).accessibilityLabel("Shuffle")
            Spacer()
            Button { player.previous() } label: { Image(systemName: "backward.fill").font(.system(size: 30)) }
                .accessibilityLabel("Previous")
            Spacer()
            Button { player.toggle() } label: {
                Image(systemName: player.playing ? "pause.fill" : "play.fill").font(.system(size: 34))
                    .foregroundStyle(Palette.onAccent)
                    .frame(width: 72, height: 72).background(Palette.accent, in: Circle())
            }
            .accessibilityLabel(player.playing ? "Pause" : "Play")
            Spacer()
            Button { player.next() } label: { Image(systemName: "forward.fill").font(.system(size: 30)) }
                .disabled(!player.hasNext).accessibilityLabel("Next")
            Spacer()
            Button { player.cycleRepeat() } label: {
                Image(systemName: player.repeatMode == .one ? "repeat.1" : "repeat").font(.system(size: 20))
            }
            .foregroundStyle(player.repeatMode != .off ? Palette.accent : Palette.muted)
            .accessibilityLabel(player.repeatMode == .all ? "Repeat all" : player.repeatMode == .one ? "Repeat one" : "Repeat off")
        }
        .padding(.vertical, 8)
        HStack(spacing: 20) {
            Button { adding = [t] } label: { Label("Add to playlist", systemImage: "text.badge.plus") }
            if let lib = player.libraryId, !t.albumId.isEmpty {
                Button { dismiss(); model.goToMusic(lib) { $0.openAlbum(t.albumId) } } label: { Label("Album", systemImage: "square.stack") }
                Button { dismiss(); model.goToMusic(lib) { $0.openArtistOfAlbum(t.albumId) } } label: { Label("Artist", systemImage: "person") }
            }
        }
        .font(.subheadline)
        .padding(.bottom, 8)
        if let error = player.error {
            Text(error).font(.caption).foregroundStyle(Palette.error).padding(.bottom, 8)
        }
    }
}

/// The queue: the track playing marked, a tap plays one, each has Move up, Move down, Play next and Remove.
private struct QueueView: View {
    let onSave: () -> Void
    private var player: MusicPlayer { MusicPlayer.shared }

    var body: some View {
        let queue = player.queue
        HStack {
            Text("\(queue.count) songs").font(.caption).foregroundStyle(Palette.muted)
            Spacer()
            Button("Save as playlist", action: onSave).font(.subheadline)
            Button("Clear") { player.clearAfterCurrent() }.font(.subheadline).disabled(player.index >= queue.count - 1)
        }
        ScrollViewReader { proxy in
            List {
                ForEach(Array(queue.enumerated()), id: \.element.key) { i, e in
                    let now = i == player.index
                    HStack(spacing: 12) {
                        ZStack {
                            MusicCover(cover: e.cover, placeholder: "music.note")
                            if now {
                                Color.black.opacity(0.5)
                                Image(systemName: "speaker.wave.2.fill").foregroundStyle(.white)
                            }
                        }
                        .frame(width: 44, height: 44)
                        .clipShape(RoundedRectangle(cornerRadius: 6))
                        VStack(alignment: .leading, spacing: 2) {
                            Text(e.track.title).font(.body.weight(now ? .semibold : .regular)).lineLimit(1)
                                .foregroundStyle(now ? Palette.accent : Palette.text)
                            if !e.track.artist.isEmpty { Text(e.track.artist).font(.caption).foregroundStyle(Palette.muted).lineLimit(1) }
                        }
                        Spacer(minLength: 4)
                        Text(musicTime(e.track.duration)).font(.caption).foregroundStyle(Palette.muted)
                    }
                    .contentShape(Rectangle())
                    .onTapGesture { player.skipTo(i) }
                    .contextMenu {
                        if i > 0 { Button { player.move(i, i - 1) } label: { Label("Move up", systemImage: "arrow.up") } }
                        if i < queue.count - 1 { Button { player.move(i, i + 1) } label: { Label("Move down", systemImage: "arrow.down") } }
                        if i > player.index + 1 {
                            Button { player.move(i, player.index + 1) } label: { Label("Play next", systemImage: "text.line.first.and.arrowtriangle.forward") }
                        }
                        Button(role: .destructive) { player.remove(i) } label: { Label("Remove", systemImage: "xmark") }
                    }
                    .listRowBackground(Color.clear)
                    .id(e.key)
                }
                .onDelete { rows in rows.sorted(by: >).forEach { player.remove($0) } }
            }
            .listStyle(.plain)
            .scrollContentBackground(.hidden)
            .onAppear { if let k = player.current?.key { proxy.scrollTo(k, anchor: .top) } }
        }
    }
}
