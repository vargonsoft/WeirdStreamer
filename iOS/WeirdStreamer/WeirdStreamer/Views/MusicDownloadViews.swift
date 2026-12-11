import SwiftUI

// Music downloads on screen (docs/MUSIC.md, Phase 7; Android's PhoneMusicDownloads.kt): the Download button of
// an album's, artist's and playlist's page, the quality choice, the mark on downloaded songs, and the Music
// section of Settings › Downloads.

/// Download, then its progress; once downloaded (or failed), a tap offers Remove download and Try again.
struct MusicDownloadButton: View {
    let music: MusicBrowser
    let group: MusicDownloadGroup
    let ask: () -> Void
    @State private var managing = false

    var body: some View {
        let downloads = MusicDownloads.shared
        let state = downloads.state(group.id, music.client)
        Button {
            if state.group == nil { ask() } else { managing = true }
        } label: {
            if state.group == nil {
                Image(systemName: "arrow.down.circle").font(.system(size: 20))
            } else if state.downloading {
                ProgressView(value: Double(state.done), total: Double(max(state.total, 1))).progressViewStyle(.circular).tint(Palette.accent)
            } else if state.failed > 0 {
                Image(systemName: "exclamationmark.circle").font(.system(size: 20)).foregroundStyle(Palette.error)
            } else {
                Image(systemName: "arrow.down.circle.fill").font(.system(size: 20)).foregroundStyle(Palette.accent)
            }
        }
        .foregroundStyle(Palette.text)
        .frame(width: 44, height: 44)
        .accessibilityLabel(state.group == nil ? "Download" : state.text)
        .confirmationDialog(group.name, isPresented: $managing, titleVisibility: .visible) {
            if let g = state.group {
                if state.failed > 0 { Button("Try again") { downloads.retry(g, client: music.client) } }
                Button("Remove download", role: .destructive) { downloads.remove(g) }
            }
            Button("Close", role: .cancel) {}
        } message: {
            Text([state.text, quality(state.group?.quality)].joined(separator: "\n")
                 + "\nRemoving it deletes its songs from this phone, except those another download has.")
        }
    }

    private func quality(_ q: String?) -> String {
        "Quality: " + (MusicDownloads.qualities.first { $0.0 == q }?.1 ?? "Original")
    }
}

/// The quality choice for `music.downloadAsk`.
struct MusicDownloadChoice: ViewModifier {
    let music: MusicBrowser

    func body(content: Content) -> some View {
        content.confirmationDialog(music.downloadAsk.map { "Download \($0.group.name)" } ?? "",
                                   isPresented: Binding(get: { music.downloadAsk != nil }, set: { if !$0 { music.downloadAsk = nil } }),
                                   titleVisibility: .visible) {
            if let ask = music.downloadAsk {
                let last = MusicDownloads.shared.lastQuality
                ForEach(MusicDownloads.qualities, id: \.0) { q in
                    Button(q.0 == last ? "\(q.1) ✓" : q.1) { music.download(ask, quality: q.0) }
                }
            }
            Button("Cancel", role: .cancel) { music.downloadAsk = nil }
        } message: {
            Text("Original keeps the files as they are (songs this phone can't play are converted). High is about 2 MB a minute, Low about 1."
                 + (DownloadManager.shared.wifiOnly ? "\nDownloads use Wi-Fi only. You can change this in Settings › Downloads." : ""))
        }
    }
}

/// A downloaded song's mark, before its length.
struct MusicDownloadedMark: View {
    let client: ServerClient
    let path: String

    var body: some View {
        if let d = MusicDownloads.shared.find(client, path: path) {
            Image(systemName: d.isDone ? "arrow.down.circle.fill" : d.state == "failed" ? "exclamationmark.circle" : "arrow.down.circle")
                .font(.caption).foregroundStyle(d.state == "failed" ? Palette.error : Palette.accent)
                .accessibilityLabel(d.isDone ? "Downloaded" : d.state == "failed" ? "Download failed" : "Downloading")
        }
    }
}

/// Settings › Downloads' Music: the open account's downloaded albums, artists and playlists; a tap plays one.
struct MusicDownloadsSection: View {
    let client: ServerClient
    @State private var removing: MusicDownloadGroup?

    var body: some View {
        let downloads = MusicDownloads.shared
        let groups = downloads.groups(of: client)
        if !groups.isEmpty {
            VStack(alignment: .leading, spacing: 0) {
                Text("Music").font(.subheadline.weight(.medium)).foregroundStyle(Palette.accent)
                    .padding(.horizontal, 16).padding(.top, 16).padding(.bottom, 4)
                ForEach(groups) { g in
                    let state = downloads.state(of: g)
                    HStack(spacing: 12) {
                        Button { play(g) } label: {
                            ZStack {
                                Palette.raised
                                Image(systemName: g.kind == "artist" ? "person.fill" : g.kind == "playlist" ? "music.note.list" : "square.stack")
                                    .font(.system(size: 22)).foregroundStyle(Palette.muted)
                                RemoteImage(relative: g.coverFile.map { MusicDownloads.folder.appendingPathComponent("covers").appendingPathComponent($0).absoluteString })
                            }
                            .frame(width: 63, height: 63)
                            .clipShape(RoundedRectangle(cornerRadius: g.kind == "artist" ? 32 : 6))
                        }
                        .buttonStyle(.plain)
                        .disabled(state.done == 0)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(g.name).font(.subheadline.weight(.medium)).lineLimit(2)
                            Text([g.detail, state.text].joined(separator: " · ")).font(.caption2)
                                .foregroundStyle(state.downloading ? Palette.accent : state.failed > 0 ? Palette.error : Palette.muted)
                            if state.downloading {
                                ProgressView(value: Double(state.done), total: Double(max(state.total, 1))).tint(Palette.accent)
                            }
                        }
                        Spacer(minLength: 0)
                        if state.failed > 0 {
                            IconButton(system: "arrow.clockwise", label: "Try again", tint: Palette.text) { downloads.retry(g, client: client) }
                        }
                        IconButton(system: "xmark", label: "Remove download", tint: Palette.text) { removing = g }
                    }
                    .padding(.horizontal, 16).padding(.vertical, 8)
                }
            }
            .alert("Remove \(removing?.name ?? "")?", isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } })) {
                Button("Remove download", role: .destructive) { if let g = removing { downloads.remove(g) } }
                Button("Keep", role: .cancel) {}
            } message: {
                Text("Its songs are deleted from this phone, except those another download has.")
            }
        }
    }

    /// Plays the group's downloaded songs, from their files.
    private func play(_ g: MusicDownloadGroup) {
        let tracks = MusicDownloads.shared.tracks(in: g).filter(\.isDone).map(\.track)
        if !tracks.isEmpty { MusicPlayer.shared.play(client, library: g.library, tracks) }
    }
}
