import SwiftUI

// Lyrics in now playing (docs/MUSIC.md, Lyrics; Android's MusicLyricsView): a downloaded track's saved ones, else the
// server's (its .lrc, its tags or LRCLIB). Timed lines follow the song, the one sung marked; a tap on a line jumps
// there, and a scroll by hand holds the following for a few seconds.

/// The last few tracks' lyrics, so going back to one doesn't ask again.
@MainActor private var lyricsCache: [String: MusicLyrics] = [:]

struct MusicLyricsView: View {
    let entry: MusicPlayer.Entry
    @State private var lyrics: MusicLyrics?
    @State private var failure: String?
    @State private var touchedAt = Date.distantPast
    private var player: MusicPlayer { MusicPlayer.shared }

    var body: some View {
        Group {
            if let failure {
                message("Couldn't load the lyrics: \(failure)")
            } else if let lyrics {
                if let lines = lyrics.lines, !lines.isEmpty {
                    timed(lines, source: lyrics.source)
                } else if let plain = lyrics.plain, !plain.isEmpty {
                    ScrollView {
                        Text(plain + (lyrics.source == "lrclib" ? "\n\nLyrics from LRCLIB" : ""))
                            .font(.title3).frame(maxWidth: .infinity, alignment: .leading).padding(.vertical, 16)
                    }
                } else {
                    message(lyrics.instrumental == true ? "Instrumental" : "No lyrics for this song")
                }
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task(id: entry.track.path) { await load() }
    }

    private func message(_ text: String) -> some View {
        Text(text).foregroundStyle(Palette.muted).multilineTextAlignment(.center).frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func load() async {
        lyrics = nil
        failure = nil
        guard let client = player.client else { failure = "Not connected"; return }
        let path = entry.track.path
        let key = "\(client.baseURL.absoluteString)|\(path)"
        if let cached = lyricsCache[key] ?? MusicDownloads.shared.localLyrics(client, path: path) {
            lyrics = cached
            return
        }
        do {
            let found = try await client.lyrics(path)
            if lyricsCache.count > 12 { lyricsCache.removeAll() }
            lyricsCache[key] = found
            if path == entry.track.path { lyrics = found }
        } catch {
            if path == entry.track.path { failure = error.localizedDescription }
        }
    }

    private func timed(_ lines: [LyricLine], source: String?) -> some View {
        let current = (lyrics ?? MusicLyrics()).lineAt(player.position)
        return ScrollViewReader { reader in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 0) {
                    ForEach(Array(lines.enumerated()), id: \.offset) { i, line in
                        Text(line.text.isEmpty ? "♪" : line.text)
                            .font(.title3.weight(i == current ? .bold : .regular))
                            .foregroundStyle(i == current ? Palette.accent : Palette.text)
                            .opacity(i < current ? 0.5 : i == current ? 1 : 0.8)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.vertical, 8)
                            .contentShape(Rectangle())
                            .onTapGesture { player.seek(to: line.at) }
                            .id(i)
                    }
                    if source == "lrclib" {
                        Text("Lyrics from LRCLIB").font(.caption2).foregroundStyle(Palette.muted).padding(.top, 16)
                    }
                }
                .padding(.vertical, 24)
            }
            .simultaneousGesture(DragGesture(minimumDistance: 8).onChanged { _ in touchedAt = Date() })
            .onAppear { if current >= 0 { reader.scrollTo(current, anchor: UnitPoint(x: 0.5, y: 0.33)) } }
            .onChange(of: current) { _, i in
                // The line sung a third of the way down, unless a scroll by hand is being read
                guard i >= 0, Date().timeIntervalSince(touchedAt) > 4 else { return }
                withAnimation(.easeInOut(duration: 0.4)) { reader.scrollTo(i, anchor: UnitPoint(x: 0.5, y: 0.33)) }
            }
        }
    }
}
