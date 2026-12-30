import SwiftUI

// Who's on screen (libraries with Recognize actors on; Android's SceneCast.kt): while a video is paused, the
// player shows the actors recognised around that moment. Each opens their window (PersonSheet), which lists
// their scenes in the video.

/// A person's scenes in a video, for their window: where each starts (seconds), the video's preview frames, and
/// what picking one does. From a player, `libraryId` is its video's library, and `openTitle` leaves the player for
/// a title's page (nil: titles don't open from there).
struct PersonScenes {
    let heading: String
    let starts: [Int]
    let frames: [TrickplayFrame]
    let play: (Int) -> Void
    var libraryId: String?
    var openTitle: ((String, Int) -> Void)?

    func frame(_ at: Int) -> String? { frames.first { $0.time == at }?.url }
}

extension ScenePerson {
    var credit: CreditInfo { CreditInfo(tmdbId: id, name: name, character: character, profile: photo) }
}

/// The row of who's in the paused scene: a tap opens one.
struct SceneRow: View {
    let people: [ScenePerson]
    let onChosen: (ScenePerson) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(alignment: .top, spacing: 4) {
                ForEach(people) { p in
                    Button { onChosen(p) } label: {
                        VStack(spacing: 4) {
                            ZStack {
                                Color.white.opacity(0.2)
                                Text(String(p.name.prefix(1))).font(.title3)
                                RemoteImage(relative: p.photo)
                            }
                            .frame(width: 48, height: 48)
                            .clipShape(Circle())
                            Text(p.name).font(.caption2.weight(.semibold)).lineLimit(2).multilineTextAlignment(.center)
                        }
                        .foregroundStyle(.white)
                        .frame(width: 76)
                        .padding(4)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("About \(p.name)")
                }
            }
            .padding(6)
        }
        .fixedSize(horizontal: false, vertical: true)
        .frame(maxWidth: CGFloat(people.count) * 88 + 12)
        .background(.black.opacity(0.6), in: RoundedRectangle(cornerRadius: 12))
    }
}
