import SwiftUI

/// "2009-03-02 · GB · Parlophone · CD · 12 tracks · 92% fit".
func releaseDetails(_ r: MusicRelease) -> String {
    [r.date, r.country, r.label, r.formats, "\(r.trackCount) tracks", r.note,
     (r.score ?? -1) >= 0 ? "\(Int((r.score ?? 0) * 100))% fit" : nil]
        .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
}

/// What an album's match is now.
func matchSummary(_ match: MusicMatchState?) -> String {
    guard let m = match else { return "Not looked up yet" }
    let byHand = m.byHand == true
    switch m.state {
    case "matched":
        return (m.release.map { "\($0.title) · \($0.artist)" } ?? "Matched")
            + ((m.source ?? "").isEmpty ? "" : " (by \(m.source!)\(byHand ? ", by hand" : ""))")
    case "tags": return "Its files' tags, by hand"
    case "none": return "No match" + (byHand ? ", by hand" : "")
    default: return m.state
    }
}

/// Fix an album's MusicBrainz match (admins; Android's PhoneMusicFixSheet, the web's Fix dialog): the match now,
/// a search by album and artist or by fingerprint, a release's other editions, the matched release's covers,
/// and using the files' tags, no match, or matching again by itself.
struct MusicFixSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var fix: MusicFix
    @State private var confirming: MusicRelease?

    init(fix: MusicFix) {
        _fix = State(initialValue: fix)
    }

    var body: some View {
        NavigationStack {
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 10) {
                    Text("Now: " + matchSummary(fix.info?.match)).font(.subheadline)
                    if let tags = fix.info?.tags, !tags.isEmpty {
                        Text("\(tags.count) files" + (tags.first?.artist.map { " · \($0)" } ?? ""))
                            .font(.caption).foregroundStyle(Palette.muted)
                    }
                    PhoneTextField(label: "Album", text: $fix.albumQuery)
                    PhoneTextField(label: "Artist", text: $fix.artistQuery)
                    HStack(spacing: 8) {
                        Button("Search") { fix.search() }.buttonStyle(PhoneButtonStyle())
                        if fix.info?.fingerprint == true {
                            Button("By fingerprint") { fix.fingerprint() }.buttonStyle(PhoneSecondaryButtonStyle())
                        }
                        if fix.info?.match?.release != nil {
                            Button("Choose cover") { fix.loadCovers() }.buttonStyle(PhoneSecondaryButtonStyle())
                        }
                    }
                    .disabled(fix.busy)
                    ViewThatFits {
                        HStack(spacing: 16) { saveButtons }
                        VStack(alignment: .leading, spacing: 8) { saveButtons }
                    }
                    .font(.subheadline)
                    .disabled(fix.busy)
                    if fix.busy { ProgressView().padding(8) }
                    if let error = fix.error { Text(error).foregroundStyle(Palette.error) }
                    Divider()
                    if let covers = fix.covers { coverChoices(covers) }
                    if let results = fix.results {
                        Text(fix.resultsTitle).font(.headline)
                        if results.isEmpty { Text("Nothing found.") }
                        ForEach(results) { r in release(r) }
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .background(Palette.background)
            .navigationTitle("Fix \(fix.album.title)")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
        }
        .task { await fix.load() }
        .alert("Match to \(confirming?.title ?? "")?", isPresented: Binding(get: { confirming != nil }, set: { if !$0 { confirming = nil } })) {
            Button("Cancel", role: .cancel) {}
            Button("Match") { if let r = confirming { fix.save("release", release: r.id) } }
        } message: {
            Text(confirming.map { "\($0.artist)\n\(releaseDetails($0))" } ?? "")
        }
    }

    @ViewBuilder private var saveButtons: some View {
        Button("Use the files' tags") { fix.save("tags") }
        Button("No match") { fix.save("none") }
        Button("Match again by itself") { fix.save("reset") }
    }

    private func coverChoices(_ covers: [MusicCoverChoice]) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Choose a cover").font(.headline)
            if covers.isEmpty { Text("The Cover Art Archive has no pictures of this release.") }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 8)], spacing: 8) {
                ForEach(covers) { c in
                    Button { fix.save("cover", cover: c.id) } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            WebImage(url: c.thumb).aspectRatio(1, contentMode: .fit).clipShape(RoundedRectangle(cornerRadius: 6))
                            Text(c.front == true ? "Front" : (c.types ?? []).joined(separator: ", ")).font(.caption2).lineLimit(1)
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
        }
    }

    private func release(_ r: MusicRelease) -> some View {
        HStack(alignment: .top, spacing: 12) {
            ZStack {
                Palette.raised
                Image(systemName: "opticaldisc").foregroundStyle(Palette.muted)
                WebImage(url: r.cover)
            }
            .frame(width: 64, height: 64)
            .clipShape(RoundedRectangle(cornerRadius: 6))
            VStack(alignment: .leading, spacing: 2) {
                Text(r.title).font(.body).lineLimit(2)
                Text(r.artist).font(.subheadline)
                Text(releaseDetails(r)).font(.caption).foregroundStyle(Palette.muted)
                if let g = r.groupId, !g.isEmpty {
                    Button("Other editions") { fix.editions(r) }.font(.subheadline).disabled(fix.busy).padding(.top, 2)
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.vertical, 6)
        .contentShape(Rectangle())
        .onTapGesture { confirming = r }
    }
}
