import Foundation
import SwiftData
import Observation

// The app's state and actions, as the Android app's MediaViewModel: the source list (servers and
// their accounts), the open server and folder, Library view and title pages, Continue Watching
// and Recently Added, and what plays. Views read it from the environment.

/// A folder or file in a listing, as Android's FileItem.
struct FileEntry: Identifiable, Hashable {
    let name: String
    let path: String           // the client path ("<library ID>/<path below it>")
    let isDirectory: Bool
    var type: String? = nil    // video, image, document, audio
    var size: Int64 = 0
    var duration: Double? = nil
    var thumbnailUrl: String? = nil
    var playback: Playback? = nil
    var liveVideo: String? = nil   // an Apple Live Photo's .MOV (client path)
    var fixable = false            // a folder standing for one title, whose match an admin can fix
    var format: String? = nil      // a video's: "4K · HEVC · Dolby Vision · TrueHD Atmos 7.1"
    var libraryType: String? = nil // a library on the home screen: "movie" or "tv"
    var libraryOrder = 0           // a library's place in the server's config (the home screen's order for typed libraries)
    var music: AudioTags? = nil    // an audio file's tags

    var id: String { path }
    /// What a folder view calls it: an audio file's song title from its tags, else its name.
    var shownName: String { music?.title.flatMap { $0.isEmpty ? nil : $0 } ?? name }
    /// An audio file's artist and album from its tags ("" none), under its name in a folder view's rows.
    var byline: String { [music?.artist, music?.album].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ") }
    var isVideo: Bool { type == "video" }
    var isImage: Bool { type == "image" }
    var isAudio: Bool { type == "audio" }
    var isPdf: Bool { name.lowercased().hasSuffix(".pdf") }
}

/// Show in a folder: everything, or only videos, audio, images or PDFs (the ⋮ menu's Show).
enum ContentFilter: String, CaseIterable {
    case all, video, audio, image, pdf
    var label: String {
        switch self {
        case .all: return "Everything"
        case .video: return "Videos"
        case .audio: return "Audio"
        case .image: return "Images"
        case .pdf: return "PDFs"
        }
    }
    var icon: String {
        switch self {
        case .all: return "line.3.horizontal.decrease"
        case .video: return "play.rectangle.on.rectangle"
        case .audio: return "music.note"
        case .image: return "photo"
        case .pdf: return "doc.richtext"
        }
    }
}

/// The sign-in dialog: for a new account on a server ("Add user"), or one whose sign-in ran out.
struct AuthRequest: Identifiable {
    let id = UUID()
    let address: String
    let username: String?
    let title: String
}

/// An account chosen on the source list that has a PIN on this phone: asked for before it opens.
/// `relock`: the account open when the app came back from the background, asked for again before it's shown.
struct PinRequest: Identifiable, Equatable {
    var id: String { "\(address)|\(username)" }
    let address: String
    let username: String
    var relock = false
}

/// An account on a server's row: its name, and whether its sign-in is still good here.
struct AccountRow: Identifiable, Hashable {
    let username: String
    let signedIn: Bool
    var id: String { username }
}

@MainActor
@Observable
final class AppModel {
    // ---- Source list ----
    private(set) var servers: [SavedServer] = []
    var authRequest: AuthRequest?
    var authError: String?
    var pinRequest: PinRequest?
    // The account whose PIN was forgotten: its password's sign-in, once it works, clears the PIN.
    private var pinResetFor: PinRequest?

    // ---- The open server ----
    private(set) var currentAddress: String?
    private(set) var currentAccount: String?
    private(set) var client: ServerClient?
    /// The account's slideshows (Views/Slideshows.swift).
    let slideshows = Slideshows()
    private(set) var path = ""
    private(set) var pathDisplayName: String?
    /// The folder `entries` lists: the one before `path` until that has loaded.
    private(set) var listedPath = ""
    /// Where screens were scrolled to, by their key (KeepScroll): kept for going back to them.
    @ObservationIgnored var keptScroll: [String: CGFloat] = [:]
    private(set) var entries: [FileEntry] = []
    private(set) var isLoading = false
    private(set) var errorMessage: String?
    private var libraryTypes: [String: String] = [:]
    private var libraryNames: [String: String] = [:]

    // ---- Library view ----
    private(set) var libraryListing: LibraryListing?
    private(set) var libraryError: String?
    private(set) var openTitle: TitleDetail?
    /// A music library's views, while Library view shows one (docs/MUSIC.md).
    private(set) var music: MusicBrowser?
    // A page to open once a music library's views are open (now playing's Album and Artist)
    @ObservationIgnored private var pendingMusic: ((MusicBrowser) -> Void)?

    // ---- Rows above the list ----
    private(set) var continueItems: [ContinueItem] = []
    private(set) var newRows: [(heading: String, items: [ContinueItem])] = []
    /// The Guide row's: the library whose Guide it opens ("" the home screen's), nil for no row.
    private(set) var guideRow: String?
    /// The page those rows are for: "" the home screen, a library's ID, nil none yet.
    private(set) var rowsPage: String?
    private struct TopRows {
        var continuing: [ContinueItem] = []
        var new: [(heading: String, items: [ContinueItem])] = []
        var guide: String?
    }
    // Each page's rows as they last were: back on it they show at once, and then are asked for again.
    @ObservationIgnored private var rowsOf: [String: TopRows] = [:]
    @ObservationIgnored private var rowsAsked = 0

    // ---- My Playlist (Views/MyPlaylist.swift): the account's own list, a row below Continue Watching ----
    /// Its first entries, for the home screen's row.
    private(set) var playlistItems: [ContinueItem] = []
    /// Every entry's client path.
    private(set) var playlistPaths: Set<String> = []
    /// The whole playlist, while its editor is open.
    var playlistEditing: [ContinueItem]?
    @ObservationIgnored private var playlistTurn: Task<Void, Never>?
    /// A short notice at the bottom of the screen ("Added to My Playlist").
    var notice: String?

    // ---- The Guide (docs/GUIDE.md): live channels the server plans ----
    /// The Guide open: "" the home screen's, a library's ID its own; nil when it's closed.
    var guideOpen: String?

    // ---- Playback ----
    var playing: PlayRequest?
    /// Settings is open: the player opens over it (a download played from its tab) and returns to it.
    var settingsOpen = false
    /// The photo or PDF open over the folder.
    var viewingImage: FileEntry?
    var viewingPdf: FileEntry?
    var resumeChoice: FileEntry?
    /// The file played last, so a show's page opens at its episode.
    private(set) var lastPlayedFile: String?

    var message: String?
    /// Bumped when view choices change, so views re-read them.
    private(set) var settingsVersion = 0

    @ObservationIgnored let context: ModelContext
    @ObservationIgnored private var loadToken = 0

    init(context: ModelContext) {
        self.context = context
        ThemeStore.shared.theme = AppTheme(rawValue: (try? context.fetch(FetchDescriptor<AppSetting>(
            predicate: #Predicate { $0.key == "app_theme" })))?.first?.value ?? "") ?? .default
        restoreFromKeychain()
        reloadServers()
        DownloadManager.shared.attach(self)
        MusicDownloads.shared.start(wifiOnly: DownloadManager.shared.wifiOnly)
    }

    // MARK: Source list

    var isSourceList: Bool { currentAddress == nil }

    func reloadServers() {
        servers = (try? context.fetch(FetchDescriptor<SavedServer>(sortBy: [SortDescriptor(\.addedAt)]))) ?? []
    }

    /// The accounts signed in to a server on this phone, for its row.
    func accounts(of address: String) -> [AccountRow] {
        let saved = (try? context.fetch(FetchDescriptor<SavedAccount>(
            predicate: #Predicate { $0.address == address }, sortBy: [SortDescriptor(\.addedAt)]))) ?? []
        return saved.map { AccountRow(username: $0.username, signedIn: TokenStore.load(address: address, username: $0.username) != nil) }
    }

    /// The server's name (as it last said), else its host and port.
    func serverTitle(_ address: String) -> String {
        if let name = servers.first(where: { $0.address == address })?.name, !name.isEmpty { return name }
        guard let url = URL(string: address), let host = url.host else { return address }
        return url.port.map { "\(host):\($0)" } ?? host
    }

    /// Asks a server for its name (no sign-in needed) and keeps it.
    func refreshServerName(_ address: String) async {
        guard let name = await ServerClient.serverName(at: address),
              let server = servers.first(where: { $0.address == address }), server.name != name else { return }
        server.name = name
        save()
    }

    /// Saves a server without signing in to it; its accounts are added on its row. Without a
    /// scheme, the server is asked which it uses; without a port too, 9000, 443, 80 and 8080 are tried.
    /// Returns why it wasn't saved (the add dialog shows it and stays open), or nil once it is.
    func addServer(_ typed: String) async -> String? {
        let text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let address = await ServerClient.checkAddress(text) else {
            if text.contains("://") || ServerClient.normalized("https://" + text) == nil {
                return "That server address isn't valid."
            }
            return "No server answered at \(text). Check the address and that the phone is online, "
                + "or type it in full (https://\(text):9000) to add it anyway."
        }
        if !servers.contains(where: { $0.address == address }) {
            context.insert(SavedServer(address: address))
            save()
            reloadServers()
        }
        await refreshServerName(address)
        // Its certificate is kept now (the one the address check saw), and a different one is refused.
        TrustPolicy.shared.keepOnAdd(address)
        return nil
    }

    /// Removes a server from this phone, with its accounts' sign-ins and its queued progress.
    func removeServer(_ address: String) {
        for account in accounts(of: address) {
            endSession(address, TokenStore.load(address: address, username: account.username)?.token)
            TokenStore.delete(address: address, username: account.username)
            PinStore.shared.clear(address, account.username)
        }
        TrustPolicy.shared.forget(address)
        deleteAll(SavedAccount.self, matching: #Predicate { $0.address == address })
        deleteAll(LocalProgress.self, matching: #Predicate { $0.address == address })
        deleteAll(SavedServer.self, matching: #Predicate { $0.address == address })
        save()
        reloadServers()
        if currentAddress == address { returnToSourceSelection() }
    }

    /// Opens a server as one of its accounts, or asks for its password when its sign-in has run out.
    /// An account with a PIN on this phone asks for it first (`pinRequest`).
    func chooseAccount(_ address: String, _ username: String) {
        if PinStore.shared.has(address, username) {
            pinRequest = PinRequest(address: address, username: username)
            return
        }
        openAccount(address, username)
    }

    /// Back from the background with an account open that has a PIN on this phone (Android's
    /// `lockIfPinned`): what was open is closed (a video, photo, document or the Guide, which would play
    /// on under the prompt; Settings closes in `RootView`) and the screen covered until its PIN is given
    /// again; Cancel goes back to the source list.
    private func lockIfPinned() {
        guard pinRequest == nil, let address = currentAddress, let username = currentAccount,
              PinStore.shared.has(address, username) else { return }
        playing = nil
        viewingImage = nil
        viewingPdf = nil
        guideOpen = nil
        slideshows.playing = nil
        pinRequest = PinRequest(address: address, username: username, relock: true)
    }

    /// True while the open account waits for its PIN again: nothing of it shows.
    var locked: Bool { pinRequest?.relock == true }

    /// The PIN typed for `pinRequest`: right opens the account (or uncovers it, after the background).
    func pinEntered(_ pin: String) -> PinStore.Check {
        guard let request = pinRequest else { return .right }
        let result = PinStore.shared.check(request.address, request.username, pin: pin)
        if result == .right {
            pinRequest = nil
            if !request.relock { openAccount(request.address, request.username) }
        }
        return result
    }

    /// No PIN: back on the source list (after the background, the open account is closed).
    func cancelPin() {
        guard let request = pinRequest else { return }
        pinRequest = nil
        if request.relock { returnToSourceSelection() }
    }

    /// The PIN is forgotten: the account's password signs it in instead, and clears the PIN.
    func usePasswordInstead() {
        guard let request = pinRequest else { return }
        pinRequest = nil
        if request.relock { returnToSourceSelection() }
        pinResetFor = request
        authRequest = AuthRequest(address: request.address, username: request.username, title: "Sign in again")
    }

    private func openAccount(_ address: String, _ username: String) {
        if let saved = TokenStore.load(address: address, username: username) {
            open(address, username: username, token: saved.token)
        } else {
            authRequest = AuthRequest(address: address, username: username, title: "Sign in again")
        }
    }

    /// Tells a server a sign-in is over, so its token stops working there (best effort: offline, it just expires).
    private func endSession(_ address: String, _ token: String?) {
        guard let token, let client = try? ServerClient(address: address, token: token) else { return }
        Task.detached { try? await client.execute("POST", "/api/auth/logout") }
    }

    /// Signs another account in to a server, then opens it.
    func addAccount(_ address: String) {
        authRequest = AuthRequest(address: address, username: nil, title: "Add user")
    }

    /// Signs an account out of this phone; it stays on the row, marked Signed out.
    func signOut(_ address: String, _ username: String) {
        endSession(address, TokenStore.load(address: address, username: username)?.token)
        TokenStore.delete(address: address, username: username)
        settingsVersion += 1
    }

    /// The sign-in dialog's Login: signs in, saves the account, and opens the server as it.
    func login(_ request: AuthRequest, username: String, password: String) async {
        authError = nil
        do {
            let anonymous = try ServerClient(address: request.address, token: nil)
            let reply = try await anonymous.login(username: username, password: password)
            TokenStore.save(.init(address: request.address, username: username, token: reply.token, expiresAt: reply.expiresAt))
            let key = SavedAccount.key(address: request.address, username: username)
            let account = (try? context.fetch(FetchDescriptor<SavedAccount>(predicate: #Predicate { $0.key == key })))?.first
                ?? { let new = SavedAccount(address: request.address, username: username); context.insert(new); return new }()
            account.isAdmin = reply.user.isAdmin ?? false
            save()
            if let reset = pinResetFor, reset.address == request.address, reset.username == username {
                PinStore.shared.clear(request.address, username)
            }
            pinResetFor = nil
            authRequest = nil
            open(request.address, username: username, token: reply.token)
        } catch ServerError.unauthorized {
            authError = "Wrong username or password."
        } catch {
            authError = error.localizedDescription
        }
    }

    func returnToSourceSelection() {
        music = nil
        currentAddress = nil
        currentAccount = nil
        client = nil
        slideshows.clear()
        path = ""
        pathDisplayName = nil
        entries = []
        errorMessage = nil
        libraryListing = nil
        openTitle = nil
        forgetRows()
        guideOpen = nil
        thumbnailListener?.cancel()
        thumbnailListener = nil
        reloadServers()
    }

    /// The header's line for the open server: its name and the account in use.
    var headerLine: String {
        guard let currentAddress else { return "" }
        return serverTitle(currentAddress) + (currentAccount.map { " · \($0)" } ?? "")
    }

    private func open(_ address: String, username: String, token: String) {
        currentAddress = address
        currentAccount = username
        client = try? ServerClient(address: address, token: token)
        if let server = servers.first(where: { $0.address == address }) { server.accountInUse = username; save() }
        forgetRows() // nor the last account's Guide or playlist
        // A song played leaves the playlist: the row follows
        MusicPlayer.shared.onPlayed = { [weak self] path in
            guard let self, let client = self.client, self.playlistPaths.contains(path) else { return }
            Task { await self.loadPlaylist(client) }
        }
        entries = []
        guideOpen = nil
        libraryTypes = [:]
        Task {
            await refreshServerName(address)
            await flushPendingProgress()
        }
        DownloadManager.shared.run() // downloads waiting for this server and account
        if let client { MusicDownloads.shared.run(client) } // and music, with plays made offline
        listenForThumbnails()
        loadPath("")
    }

    // MARK: Thumbnails

    @ObservationIgnored private var thumbnailListener: Task<Void, Never>?
    /// The ⋮ menu's Regenerate thumbnails was picked: its confirm dialog shows.
    var confirmRegenerate = false

    /// Whether ⋮ offers Regenerate thumbnails: in a folder of a server's library, or on the server's
    /// home screen (the libraries' own pictures), not in Library view or on a title page, for an
    /// administrator, as the server allows it only for them.
    var canRegenerateThumbnails: Bool {
        !isSourceList && !isLibraryView && openTitle == nil && isAdmin
    }

    /// Makes the open folder's thumbnails again. The ones cached on the phone are dropped now;
    /// each new one shows as the server reports it made (`listenForThumbnails`).
    func regenerateThumbnails() {
        guard let client, canRegenerateThumbnails else { return }
        let folder = path
        Task {
            do {
                try await client.regenerateThumbnails(folder)
                for entry in entries where !entry.isDirectory {
                    if let url = client.url(for: entry.thumbnailUrl) { ImageCache.shared.removeObject(forKey: url as NSURL) }
                }
            } catch {
                handle(error)
                if !isUnauthorized(error) { message = "Failed to regenerate thumbnails: \(error.localizedDescription)" }
            }
        }
    }

    /// Listens to the server's thumbnail-ready events while it's open (as Android's
    /// ThumbnailUpdateListener): a file in the folder shown gets its new thumbnail, under an
    /// address of its own so the old picture isn't taken from the cache. Reconnects after a
    /// drop, waiting longer each time (1 s to 30 s).
    private func listenForThumbnails() {
        thumbnailListener?.cancel()
        guard let client else { return }
        thumbnailListener = Task { [weak self] in
            var wait: Double = 1
            while !Task.isCancelled {
                do {
                    for try await update in client.thumbnailUpdates() {
                        wait = 1
                        self?.thumbnailMade(update)
                    }
                } catch {}
                guard !Task.isCancelled else { return }
                try? await Task.sleep(for: .seconds(wait))
                wait = min(wait * 2, 30)
            }
        }
    }

    private func thumbnailMade(_ update: ServerClient.ThumbnailUpdate) {
        guard let i = entries.firstIndex(where: { $0.path == update.path }) else { return }
        let separator = update.thumbnailURL.contains("?") ? "&" : "?"
        entries[i].thumbnailUrl = update.thumbnailURL + separator + "t=\(Int(Date().timeIntervalSince1970 * 1000))"
    }

    // MARK: Folders

    var isServerRoot: Bool { currentAddress != nil && path.isEmpty }

    /// The library the open folder is in, and its type (movie, tv; nil for a plain folder).
    var currentLibraryId: String? { path.isEmpty ? nil : String(path.prefix(while: { $0 != "/" })) }
    var libraryType: String? { currentLibraryId.flatMap { libraryTypes[$0] } }

    /// The title in the bar: the title page's, the library's, else the folder's ("/" at the top).
    var barTitle: String {
        if slideshows.shown { return "Slideshows" }
        if isLibraryView, let music { return music.title }
        if let openTitle { return openTitle.title }
        if let openCollection { return openCollection.name }
        if let openUserCollection { return openUserCollection.name }
        if isUserCollectionsView { return (libraryListing?.libraryName ?? "Library") + " · Collections" }
        if isCollectionsView { return (libraryListing?.libraryName ?? "Library") + " · TMDB Collections" }
        if isLibraryView { return libraryListing?.libraryName ?? "Library" }
        return pathDisplayName ?? (path.isEmpty ? "/" : path)
    }

    func loadPath(_ newPath: String, displayName: String? = nil) {
        guard let client else { return }
        if let music, music.lib != String(newPath.prefix(while: { $0 != "/" })) || music.client !== client { self.music = nil }
        if newPath != path && isLibraryView { entries = [] } // the posters' folder isn't shown on the way out
        path = newPath
        pathDisplayName = displayName ?? (newPath.isEmpty ? nil : libraryNames[newPath] ?? newPath.components(separatedBy: "/").last)
        openTitle = nil
        openCollection = nil
        openUserCollection = nil
        errorMessage = nil
        isLoading = true
        loadToken += 1
        let token = loadToken
        // Its rows come with it, asked for at the same time: the page shows whole, and nothing on it moves
        let early = !newPath.contains("/") && rowsOf[newPath] == nil
            ? Task { await fetchRows(client, library: newPath.isEmpty ? nil : newPath) } : nil
        Task {
            do {
                let directory: Directory = try await client.get("/api/media/browse", query: [("path", newPath)])
                guard token == loadToken else { early?.cancel(); return }
                if newPath.isEmpty {
                    for dir in directory.dirs ?? [] {
                        libraryNames[dir.id] = dir.name
                        if let type = dir.libraryType { libraryTypes[dir.id] = type }
                    }
                } else if let type = directory.libraryType, let lib = currentLibraryId {
                    libraryTypes[lib] = type
                }
                var rows = rowsKey.flatMap { rowsOf[$0] }
                if rows == nil, let key = rowsKey {
                    if let early { rows = await early.value } else { rows = await fetchRows(client, library: key.isEmpty ? nil : key) }
                    guard token == loadToken else { return }
                    rowsOf[key] = rows
                }
                let fresh = early != nil
                showRows(rows ?? TopRows(), page: rowsKey)
                listedPath = newPath
                entries = (directory.dirs ?? []).enumerated().map { i, d in FileEntry(name: d.name, path: d.id, isDirectory: true, thumbnailUrl: d.thumbnailUrl, fixable: d.fixable ?? false,
                                                                 libraryType: newPath.isEmpty ? d.libraryType : nil, libraryOrder: i) }
                    .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                    + (directory.items ?? []).map {
                        FileEntry(name: $0.name, path: $0.path, isDirectory: false, type: $0.type, size: $0.size ?? 0,
                                  duration: $0.duration, thumbnailUrl: $0.thumbnailUrl, playback: $0.playback,
                                  liveVideo: $0.liveVideo, format: $0.format, music: $0.music)
                    }.sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                isLoading = false
                if isLibraryView { loadLibrary() }
                if !fresh { loadContinueWatching() }
            } catch {
                guard token == loadToken else { return }
                isLoading = false
                handle(error)
                if !(error is ServerError && isUnauthorized(error)) { errorMessage = error.localizedDescription }
            }
        }
    }

    /// Whether the open account is an administrator (its sign-in's claims: a change counts from the next sign-in).
    var isAdmin: Bool { client?.claims.isAdmin ?? false }

    // MARK: Fixing TMDB matches (MatchSheet.swift)

    /// The file or folder whose Fix sheet is open, if any.
    var matchTarget: MatchTarget?

    /// Fix is offered: an admin's account, in a library with a type (movies or TV).
    var canFixMatches: Bool { libraryType != nil && isAdmin }

    /// Opens Fix for a file (its client path) or a folder standing for one title; `wholeTitle` for a
    /// title page's whole title (through its first file), without its episode.
    func openMatch(path: String, isDir: Bool, name: String, wholeTitle: Bool = false) {
        matchTarget = MatchTarget(path: path, isDir: isDir, name: name, wholeTitle: wholeTitle)
    }

    /// After a change in Fix: what's on screen is loaded again (a title page that's gone closes).
    func matchChanged() {
        guard let client else { return }
        Task {
            if let title = openTitle, let lib = currentLibraryId {
                let fresh: TitleDetail? = try? await client.get("/api/library/title",
                                                                query: [("lib", lib), ("kind", title.kind), ("id", String(title.tmdbId))])
                if openTitle?.tmdbId == title.tmdbId { openTitle = fresh } // nil: matched to another title
            }
            if isLibraryView {
                loadLibrary()
            } else if openTitle == nil {
                loadPath(path, displayName: pathDisplayName)
            }
        }
    }

    var showHiddenFiles: Bool {
        _ = settingsVersion
        return setting("show_hidden_files") == "true"
    }

    /// The Guide marks a show watched when it plays to its end on the channel you're watching (Settings, off by default).
    var guideMarksWatched: Bool {
        _ = settingsVersion
        return setting("guide_marks_watched") == "true"
    }

    /// Where a slow connection gets a smaller stream by itself (Settings, Guide and videos by default; Bandwidth.swift).
    var adjustBandwidth: AdjustBandwidth {
        _ = settingsVersion
        return setting("adjust_bandwidth").flatMap(AdjustBandwidth.init(rawValue:)) ?? .both
    }

    /// Resuming a paused video goes back 5 seconds first (Settings, off by default).
    var rewindOnResume: Bool {
        _ = settingsVersion
        return setting("rewind_on_resume") == "true"
    }

    /// Minutes without a touch before the screensaver, 0 when off (Settings, off by default; Screensaver.swift).
    var screensaverMinutes: Int {
        _ = settingsVersion
        return setting("screensaver_minutes").flatMap(Int.init) ?? 0
    }

    /// The libraries this phone leaves out of it, by ID, comma separated.
    var screensaverSkipped: String {
        _ = settingsVersion
        return setting("screensaver_skipped") ?? ""
    }

    func screensaverSkips(_ id: String) -> Bool { screensaverSkipped.split(separator: ",").contains(Substring(id)) }

    func setScreensaver(_ id: String, shown: Bool) {
        var ids = screensaverSkipped.split(separator: ",").map(String.init).filter { $0 != id }
        if !shown { ids.append(id) }
        setSetting("screensaver_skipped", ids.joined(separator: ","))
    }

    /// Title pages play their theme music (Settings, on by default), at this volume: "low",
    /// "medium" or "high" (ThemeMusic.swift).
    var themeMusic: Bool {
        _ = settingsVersion
        return setting("theme_music") != "false"
    }

    var themeVolume: String {
        _ = settingsVersion
        let level = setting("theme_volume") ?? "medium"
        return ["low", "medium", "high"].contains(level) ? level : "medium"
    }

    /// The folder's entries, through the Show filter (folders always show) and without hidden
    /// files (names starting with a dot) unless Settings shows them.
    var filteredEntries: [FileEntry] {
        let entries = showHiddenFiles ? self.entries : self.entries.filter { !$0.name.hasPrefix(".") }
        guard !listedPath.isEmpty else { return entries }
        switch contentFilter {
        case .all: return entries
        case .video: return entries.filter { $0.isDirectory || $0.isVideo }
        case .audio: return entries.filter { $0.isDirectory || $0.isAudio }
        case .image: return entries.filter { $0.isDirectory || $0.type == "image" }
        case .pdf: return entries.filter { $0.isDirectory || $0.name.lowercased().hasSuffix(".pdf") }
        }
    }

    /// Folders opened from a folder that isn't their parent, and that folder: a library inside another's folder
    /// opens as that library (its own ID), and going up from it goes back to where it was opened.
    private var openedFrom: [String: String] = [:]

    /// Opens a folder of the listing shown.
    func openFolder(_ folder: String, displayName: String) {
        // gone into, it starts from the top; gone back to, where it was
        if folder.contains("/") { keptScroll["folder:" + folder] = nil } else { enterLibrary(folder) }
        if !path.isEmpty && !folder.hasPrefix(path + "/") { openedFrom[folder] = path } else { openedFrom[folder] = nil }
        loadPath(folder, displayName: displayName)
    }

    /// A library is gone into (not back to): its pages start from the top.
    private func enterLibrary(_ lib: String) {
        for key in keptScroll.keys where key == "folder:\(lib)" || key.hasPrefix("folder:\(lib)/") || key.hasPrefix("library:") {
            keptScroll[key] = nil
        }
    }

    /// An unmatched tile: plays the file, or opens the folder of a show's files (loose in the library, plays the first).
    func openUnmatched(_ f: LibraryFile) {
        guard let dir = f.dir else { playLibraryFile(f); return }
        unmatchedFolder = dir
        keptScroll["folder:" + dir] = nil
        openedFrom[dir] = path // Back: the posters
        loadPath(dir, displayName: f.name)
    }

    /// An unmatched show's folder opened from Library view: a folder, though its library shows posters.
    private var unmatchedFolder: String?
    private var inUnmatchedFolder: Bool { unmatchedFolder.map { path == $0 || path.hasPrefix($0 + "/") } ?? false }

    /// Back: closes a title page, then leaves Library view for the libraries, else goes up.
    func navigateBack() {
        if slideshows.shown { slideshows.shown = false; return }
        if openTitle != nil {
            openTitle = nil
            if libraryStale { libraryStale = false; loadLibrary(); loadContinueWatching() } // played from its page
            return
        }
        if openCollection != nil { openCollection = nil; return }
        if openUserCollection != nil { openUserCollection = nil; return }
        if isLibraryView, music?.back() == true { return }
        if isLibraryView { leaveLibrary(); return }
        guard currentAddress != nil else { return }
        if path.isEmpty { returnToSourceSelection(); return }
        let parent = openedFrom.removeValue(forKey: path) ?? (path.contains("/") ? String(path[..<path.lastIndex(of: "/")!]) : "")
        if parent.isEmpty { openedFrom = [:] }
        loadPath(parent)
    }

    var canGoBack: Bool { currentAddress != nil }

    // MARK: View modes (list, grid, library)

    var isLibraryView: Bool {
        _ = settingsVersion
        guard libraryType != nil, !inUnmatchedFolder, let lib = currentLibraryId, let address = currentAddress else { return false }
        return setting("library_mode_\(address)|\(lib)") != "false"
    }

    var isGridView: Bool {
        _ = settingsVersion
        guard let address = currentAddress else { return false }
        return setting("grid_view_\(address)|\(listedPath)") == "true"
    }

    var contentFilter: ContentFilter {
        _ = settingsVersion
        return ContentFilter(rawValue: setting("content_filter") ?? "") ?? .all
    }

    func chooseContentFilter(_ filter: ContentFilter) {
        setSetting("content_filter", filter.rawValue)
    }

    /// What a movie library's Library view shows: "posters", "collections" (made ones) or "tmdb".
    private var librarySubView: String {
        _ = settingsVersion
        guard isLibraryView, libraryType == "movie", let lib = currentLibraryId, let address = currentAddress else { return "posters" }
        return setting("library_subview_\(address)|\(lib)") ?? "posters"
    }

    /// Library view shows the collections admins made.
    var isUserCollectionsView: Bool { librarySubView == "collections" }

    /// Library view shows TMDB's collections (film series).
    var isCollectionsView: Bool { librarySubView == "tmdb" }

    /// Cycles list → grid → library (movie and TV libraries) → collections → TMDB collections (movie libraries) → list.
    func toggleViewMode() {
        guard let address = currentAddress else { return }
        let libraryKey = "library_mode_\(address)|\(currentLibraryId ?? "")"
        let subViewKey = "library_subview_\(address)|\(currentLibraryId ?? "")"
        let gridKey = "grid_view_\(address)|\(path)"
        if isLibraryView && libraryType == "movie" && librarySubView != "tmdb" {
            setSetting(subViewKey, librarySubView == "posters" ? "collections" : "tmdb")
            openTitle = nil
            openUserCollection = nil
        } else if isLibraryView {
            if libraryType == "movie" { setSetting(subViewKey, "posters") }
            music = nil
            openCollection = nil
            openUserCollection = nil
            setSetting(libraryKey, "false")
            setSetting(gridKey, "false")
        } else if !isGridView {
            setSetting(gridKey, "true")
        } else if libraryType != nil {
            unmatchedFolder = nil
            setSetting(libraryKey, "true")
            loadLibrary()
        } else {
            setSetting(gridKey, "false")
        }
        loadContinueWatching()
    }

    /// The bar's view button shows the mode it switches to.
    var viewModeIcon: String {
        if isLibraryView && libraryType == "movie" && !isUserCollectionsView && !isCollectionsView { return "rectangle.stack" }
        if isUserCollectionsView { return "square.stack.3d.up" }
        if isLibraryView { return "list.bullet" }
        if !isGridView { return "square.grid.2x2" }
        if libraryType == "music" { return "music.note.house" }
        if libraryType != nil { return "film.stack" }
        return "list.bullet"
    }

    // MARK: Library view

    func loadLibrary() {
        guard let client, let lib = currentLibraryId else { return }
        if libraryType == "music" { openMusic(client, lib); return }
        libraryError = nil
        if libraryListing?.libraryId != lib { libraryListing = nil }
        Task {
            do {
                libraryListing = try await client.get("/api/library", query: [("lib", lib)])
            } catch {
                handle(error)
                libraryError = error.localizedDescription
            }
        }
    }

    /// Opens a title page; a show's starts on the episode with the file `focus` (a Jump) when given.
    func openLibraryTitle(kind: String, tmdbId: Int, focus: String? = nil) {
        guard let client, let lib = currentLibraryId else { return }
        titleFocus = focus
        if openTitle?.kind != kind || openTitle?.tmdbId != tmdbId {
            keptScroll["library:title"] = nil
            lastPlayedFile = nil // it opens where the title picks up
        }
        Task {
            do {
                openTitle = try await client.get("/api/library/title",
                                                 query: [("lib", lib), ("kind", kind), ("id", String(tmdbId))])
            } catch {
                handle(error)
                libraryError = error.localizedDescription
            }
        }
    }

    /// The collection page shown (Collection view), if any; a title opened from it shows over it.
    var openCollection: CollectionDetail?

    func openLibraryCollection(id: Int) {
        guard let client, let lib = currentLibraryId else { return }
        keptScroll["library:tmdb"] = nil
        Task {
            do {
                openCollection = try await client.get("/api/library/collection", query: [("lib", lib), ("id", String(id))])
            } catch {
                handle(error)
                libraryError = error.localizedDescription
            }
        }
    }

    // MARK: Collections admins make (a movie library's: a name, a description and its movies)

    /// The made collection page shown, if any; a title opened from it shows over it.
    var openUserCollection: UserCollectionDetail?
    /// The last change to a collection failed: why.
    var collectionError: String?

    /// Admins can make and change collections (in a movie library).
    var canEditCollections: Bool { libraryType == "movie" && isAdmin }

    func showUserCollection(id: Int64) {
        guard let client, let lib = currentLibraryId else { return }
        if openUserCollection?.id != id { keptScroll["library:collection"] = nil }
        Task {
            do {
                openUserCollection = try await client.get("/api/library/usercollection", query: [("lib", lib), ("id", String(id))])
            } catch {
                handle(error)
                libraryError = error.localizedDescription
            }
        }
    }

    private func titlesJSON(_ titles: [CollectionTitle]) -> [[String: Any]] {
        titles.map { ["kind": $0.kind, "tmdb_id": $0.tmdbId] }
    }

    /// Makes a collection with these titles; `open` shows its page after.
    func createUserCollection(name: String, description: String, sort: String = "released", titles: [CollectionTitle], open: Bool = true) {
        guard let client, let lib = currentLibraryId else { return }
        Task {
            do {
                let got: UserCollectionDetail = try await client.sendJSON("POST", "/api/library/usercollections",
                    body: ["lib": lib, "name": name, "description": description, "sort": sort, "titles": titlesJSON(titles)])
                collectionError = nil
                if open { openUserCollection = got }
                loadLibrary()
            } catch {
                collectionError = errorText(error)
            }
        }
    }

    /// Changes a collection: its name, description and order when given, and adds and removes titles.
    func updateUserCollection(id: Int64, name: String? = nil, description: String? = nil, sort: String? = nil,
                              add: [CollectionTitle] = [], remove: [CollectionTitle] = []) {
        guard let client, let lib = currentLibraryId else { return }
        var body: [String: Any] = ["lib": lib, "id": id]
        if let name { body["name"] = name }
        if let description { body["description"] = description }
        if let sort { body["sort"] = sort }
        if !add.isEmpty { body["add"] = titlesJSON(add) }
        if !remove.isEmpty { body["remove"] = titlesJSON(remove) }
        Task {
            do {
                let got: UserCollectionDetail = try await client.sendJSON("PUT", "/api/library/usercollections", body: body)
                collectionError = nil
                if openUserCollection?.id == got.id { openUserCollection = got }
                loadLibrary()
            } catch {
                collectionError = errorText(error)
            }
        }
    }

    func deleteUserCollection(id: Int64) {
        guard let client, let lib = currentLibraryId else { return }
        Task {
            do {
                try await client.execute("DELETE", "/api/library/usercollections", query: [("lib", lib), ("id", String(id))])
                collectionError = nil
                if openUserCollection?.id == id { openUserCollection = nil }
                loadLibrary()
            } catch {
                collectionError = errorText(error)
            }
        }
    }

    func reloadTitle() {
        guard let title = openTitle else { return }
        openLibraryTitle(kind: title.kind, tmdbId: title.tmdbId)
    }

    // MARK: Music libraries (docs/MUSIC.md): Library view is the music views, kept in their own model

    private func openMusic(_ client: ServerClient, _ lib: String) {
        if music?.lib != lib || music?.client !== client {
            music = MusicBrowser(client: client, lib: lib, libraryName: libraryNames[lib] ?? pathDisplayName ?? "Music", admin: isAdmin)
        }
        if let then = pendingMusic, let music {
            pendingMusic = nil
            then(music)
        }
    }

    /// Opens music library `lib`'s views (in Library view) and then `then` on them (now playing's Album and Artist).
    func goToMusic(_ lib: String, then: @escaping (MusicBrowser) -> Void) {
        guard let address = currentAddress else { return }
        if let music, music.lib == lib, isLibraryView {
            music.closePages()
            then(music)
            return
        }
        setSetting("library_mode_\(address)|\(lib)", "true")
        openTitle = nil; openCollection = nil; openUserCollection = nil
        pendingMusic = then
        loadPath(lib)
    }

    /// Folder view: plays a tapped audio file, its folder's audio files as the queue.
    func playAudioFile(_ entry: FileEntry) {
        guard let client else { return }
        let files = filteredEntries.filter { !$0.isDirectory && $0.type == "audio" }
        let cdTrack = try! Regex(#"\.(toc|cue)/\d+$"#).ignoresCase()
        let tracks = files.map { f in
            // a CD image's track (<sheet>/<n>) is raw audio the server sends as FLAC
            let cd = f.path.contains(cdTrack)
            // its tags as the scan read them (any library's), else its name and folder
            let tags = f.music
            var t = MusicTrack(path: f.path, title: tags?.title.flatMap { $0.isEmpty ? nil : $0 }
                                   ?? (cd ? f.name : (f.name as NSString).deletingPathExtension),
                               artist: tags?.artist ?? "", album: tags?.album.flatMap { $0.isEmpty ? nil : $0 } ?? pathDisplayName ?? "",
                               duration: f.duration ?? 0, codec: cd ? "cdda" : tags?.codec)
            t.format = f.format
            t.cover = f.thumbnailUrl // its embedded picture, else its folder's cover.jpg
            t.trackGain = tags?.trackGain
            t.albumGain = tags?.albumGain
            return t
        }
        let start = files.firstIndex { $0.path == entry.path } ?? 0
        MusicPlayer.shared.play(client, library: currentLibraryId, tracks, start: start)
    }

    /// Leaves Library view for the server's list of libraries.
    func leaveLibrary() {
        music = nil
        openTitle = nil
        openCollection = nil
        openUserCollection = nil
        loadPath("")
    }

    func setAutoSkip(tmdbId: Int, on: Bool) {
        guard let client else { return }
        struct Body: Encodable { let tmdb_id: Int; let on: Bool }
        Task {
            do {
                try await client.send("PUT", "/api/library/autoskip", body: Body(tmdb_id: tmdbId, on: on))
                reloadTitle()
            } catch { handle(error) }
        }
    }

    // MARK: Continue Watching and Recently Added

    // (the home screen's Guide is a tile after its typed libraries (TV Shows, Movies and Music); a library's own page has a Guide row)
    var hasTopRows: Bool { !continueItems.isEmpty || (rowsPage == "" && !playlistItems.isEmpty) || !newRows.isEmpty || !(guideRow ?? "").isEmpty }

    func openGuide(_ library: String) {
        MusicPlayer.shared.pause()
        guideOpen = library
    }

    /// The page whose rows the screen shows: a library's own (Library view, or its top folder) shows its own
    /// videos; the server's front page ("") shows every library's (Recently Added a row per library); deeper
    /// folders none (nil).
    private var rowsKey: String? {
        if isLibraryView { return currentLibraryId }
        return path.contains("/") ? nil : path
    }

    /// The rows are this page's: before that it isn't shown, or they'd push it down as they came.
    var rowsReady: Bool { rowsPage == rowsKey }

    private func showRows(_ rows: TopRows, page: String?) {
        rowsPage = page
        continueItems = rows.continuing
        newRows = rows.new
        guideRow = rows.guide
    }

    /// The rows as they are now, after a card left one.
    private func keepRows() {
        if let page = rowsPage { rowsOf[page] = TopRows(continuing: continueItems, new: newRows, guide: guideRow) }
    }

    private func forgetRows() {
        showRows(TopRows(), page: nil)
        rowsOf = [:]
        playlistItems = []
        playlistPaths = []
        playlistEditing = nil
        slideshows.clear()
        keptScroll = [:]
    }

    /// A page's rows, asked for together. What the server doesn't answer stays as it was.
    private func fetchRows(_ client: ServerClient, library: String?) async -> TopRows {
        await flushPendingProgress()
        let known = rowsOf[library ?? ""] ?? TopRows()
        let query = library.map { [("lib", $0)] } ?? []
        async let continuing: [ContinueItem]? = try? client.get("/api/playback/continue", query: query)
        async let guide: GuideAvailable? = try? client.get("/api/guide/available", query: query)
        slideshows.app = self
        async let playlist: Void = loadPlaylist(client)
        async let shows: Void = slideshows.load(client)
        var rows = TopRows()
        if let library {
            let added: [ContinueItem]? = try? await client.get("/api/library/new", query: [("lib", library)])
            rows.new = added.map { $0.isEmpty ? [] : [("Recently Added", $0)] } ?? known.new
        } else {
            let byLibrary: [LibraryAdditions]? = try? await client.get("/api/library/new", query: [("by", "library")])
            rows.new = byLibrary?.compactMap { lib in
                guard let items = lib.items, !items.isEmpty else { return nil }
                return ("Recently Added in \(lib.libraryName)", items)
            } ?? known.new
        }
        rows.continuing = await continuing ?? known.continuing
        // The Guide row: the home screen's Guide, or the library's own
        rows.guide = await guide?.available == true ? (library ?? "") : nil
        await playlist
        await shows
        return rows
    }

    /// Asks for the page's rows again; they change in place.
    func loadContinueWatching() {
        guard let client else { return }
        rowsAsked += 1
        let asked = rowsAsked
        guard let page = rowsKey else { showRows(TopRows(), page: nil); return }
        if let known = rowsOf[page], rowsPage != page { showRows(known, page: page) }
        Task {
            let rows = await fetchRows(client, library: page.isEmpty ? nil : page)
            guard asked == rowsAsked, self.client === client else { return }
            rowsOf[page] = rows
            if page == rowsKey, rowsPage == page || isLibraryView { showRows(rows, page: page) }
        }
    }

    // MARK: My Playlist

    private func loadPlaylist(_ client: ServerClient) async {
        let got: MyPlaylistReply? = try? await client.get("/api/playlist", query: [("limit", "50")])
        guard let got, self.client === client else { return }
        playlistItems = got.items ?? []
        playlistPaths = Set(got.paths ?? [])
    }

    /// Changes go one after another, each followed by the row's entries.
    private func changePlaylist(_ change: @escaping (ServerClient) async throws -> Void) {
        guard let client else { return }
        let before = playlistTurn
        playlistTurn = Task {
            await before?.value
            do { try await change(client) } catch {
                handle(error)
                notice = "My Playlist couldn't be changed: \(error.localizedDescription)"
            }
            await loadPlaylist(client)
        }
    }

    func addToPlaylist(_ target: PlaylistTarget) {
        changePlaylist { [weak self] client in
            let got: MyPlaylistReply = try await client.callSnake("POST", "/api/playlist", body: target)
            switch got.added ?? 0 {
            case 0: self?.notice = "Already on My Playlist"
            case 1: self?.notice = "Added to My Playlist"
            case let n: self?.notice = "Added \(n) \(got.unwatched == true ? "unwatched " : "")to My Playlist"
            }
        }
    }

    func removeFromPlaylist(_ paths: [String]) {
        playlistItems.removeAll { paths.contains($0.path) }
        playlistEditing?.removeAll { paths.contains($0.path) }
        changePlaylist { try await $0.send("POST", "/api/playlist/remove", body: PlaylistTarget.files(paths)) }
    }

    func clearPlaylist() {
        playlistItems = []
        if playlistEditing != nil { playlistEditing = [] }
        changePlaylist { try await $0.send("POST", "/api/playlist/remove", body: PlaylistTarget(all: true)) }
    }

    /// The editor's: the entries in a new order, shown at once and then saved.
    func orderPlaylist(_ items: [ContinueItem]) {
        playlistEditing = items
        changePlaylist { try await $0.send("PUT", "/api/playlist", body: PlaylistTarget.files(items.map(\.path))) }
    }

    func editPlaylist() {
        guard let client else { return }
        Task {
            await playlistTurn?.value
            do {
                let got: MyPlaylistReply = try await client.get("/api/playlist")
                playlistEditing = got.items ?? []
            } catch {
                handle(error)
                notice = "My Playlist couldn't be loaded: \(error.localizedDescription)"
            }
        }
    }

    /// Plays an entry, going on through the playlist: a video in the player, songs as a queue up to the next video.
    func playPlaylistItem(_ item: ContinueItem, ask: Bool = true, fromStart: Bool = false, file: URL? = nil) {
        guard let client else { return }
        guard item.track != nil else {
            let start = fromStart ? 0 : resumeSeconds(item.path, item.playback)
            let name = item.metadata?.playerTitle ?? item.name
            if let file { startPlaying(item.path, name: name, from: start, file: file, onPlaylist: true) }
            else { play(item.path, name: name, from: start, ask: ask, onPlaylist: true) }
            return
        }
        Task {
            var run = PlaylistRun(items: [item])
            do {
                run = try await client.get("/api/playlist/run", query: [("path", ServerClient.encodePath(item.path))])
            } catch {
                handle(error)
                notice = "The rest of My Playlist couldn't be loaded: \(error.localizedDescription)"
            }
            guard self.client === client else { return }
            let player = MusicPlayer.shared
            player.play(client, library: item.libraryId, (run.items ?? []).compactMap(\.track))
            if let next = run.next { player.then = { [weak self] in self?.playPlaylistItem(next, ask: false) } }
        }
    }

    func removeFromContinue(_ item: ContinueItem) {
        guard let client else { return }
        continueItems.removeAll { $0.path == item.path }
        keepRows()
        Task { try? await client.execute("DELETE", "/api/playback/continue", query: [("path", ServerClient.encodePath(item.path))]) }
    }

    /// Leaves a video out of this account's Recently Added; the next arrival fills its row.
    func removeFromNewAdditions(_ item: ContinueItem) {
        guard let client else { return }
        newRows = newRows.compactMap { row in
            let items = row.items.filter { $0.path != item.path }
            return items.isEmpty ? nil : (row.heading, items)
        }
        keepRows()
        Task {
            try? await client.execute("DELETE", "/api/library/new", query: [("path", ServerClient.encodePath(item.path))])
            loadContinueWatching()
        }
    }

    /// A Continue Watching or Recently Added card's Jump: shows the video where its library shows it. In Library
    /// view, its title page (an episode's show on its season, the episode scrolled to; Back goes to the posters
    /// at the title) or, unmatched, the posters at the file; else its folder, scrolled to it.
    func jumpToContinue(_ item: ContinueItem) {
        guard let slash = item.path.lastIndex(of: "/"), let address = currentAddress else { return }
        let folder = String(item.path[..<slash])
        let lib = String(folder.prefix(while: { $0 != "/" }))
        openTitle = nil; openCollection = nil; openUserCollection = nil
        let posters = libraryTypes[lib] != nil && setting("library_mode_\(address)|\(lib)") != "false"
        enterLibrary(lib)
        if let album = item.track?.albumId, !album.isEmpty, posters {
            goToMusic(lib) { $0.openAlbum(album) }
            return
        }
        guard posters else {
            folderScrollTo = item.path
            if path != folder { loadPath(folder) }
            return
        }
        let subViewKey = "library_subview_\(address)|\(lib)"
        if (setting(subViewKey) ?? "posters") != "posters" { setSetting(subViewKey, "posters") }
        if path != lib { loadPath(lib) }
        if let title = item.jumpTitle {
            posterScrollTo = "\(title.kind):\(title.id)"
            openLibraryTitle(kind: title.kind, tmdbId: title.id, focus: item.path)
        } else {
            posterScrollTo = "file:\(item.path)"
        }
    }

    /// The file a title page opens on (a Jump), else nil: it opens where the show picks up.
    private(set) var titleFocus: String?

    /// The video folder view scrolls to once it's listed (a Jump).
    var folderScrollTo: String?

    // MARK: Playing

    /// Folder view: plays a video, first asking whether to resume when it's partly watched.
    func openVideo(_ entry: FileEntry) {
        if resumeSeconds(entry.path, entry.playback) > 0 { resumeChoice = entry } else { play(entry.path, name: entry.name, from: 0) }
    }

    /// Answers the resume choice: resume, start over, or (nil) cancel.
    func chooseResume(fromStart: Bool?) {
        guard let entry = resumeChoice else { return }
        resumeChoice = nil
        guard let fromStart else { return }
        play(entry.path, name: entry.name, from: fromStart ? 0 : resumeSeconds(entry.path, entry.playback))
    }

    func playFromStart(_ entry: FileEntry) {
        play(entry.path, name: entry.name, from: 0)
    }

    /// A Continue Watching entry, or (with `ask` false, going on by itself) the show's next episode.
    func playContinue(_ item: ContinueItem, ask: Bool = true, fromStart: Bool = false) {
        play(item.path, name: item.metadata?.playerTitle ?? item.name,
             from: fromStart ? 0 : resumeSeconds(item.path, item.playback), ask: ask)
    }

    /// The Guide's "Jump to Original" (Android's jumpToOriginal): leaves the Guide and plays the file `path` in the
    /// normal player from `seconds`, opened where its library shows it. A library in Library view opens on its posters
    /// (a movie library showing collections goes back to posters) scrolled to the program's title (`program`: its kind
    /// and TMDB ID) or the unmatched file; else its folder.
    func jumpToOriginal(_ path: String, at seconds: Double, program: ProgramInfo?) {
        guard let slash = path.lastIndex(of: "/"), let address = currentAddress else { return }
        let folder = String(path[..<slash])
        let lib = String(folder.prefix(while: { $0 != "/" }))
        guideOpen = nil
        enterLibrary(lib)
        openTitle = nil; openCollection = nil; openUserCollection = nil
        let posters = libraryTypes[lib] != nil && setting("library_mode_\(address)|\(lib)") != "false"
        if posters {
            // Collections (made or TMDB's) can't show the title: back to posters, as the user will see them next
            let subViewKey = "library_subview_\(address)|\(lib)"
            if (setting(subViewKey) ?? "posters") != "posters" { setSetting(subViewKey, "posters") }
            if let p = program, let id = p.tmdbId, id > 0, let kind = p.kind, kind == "movie" || kind == "show" {
                posterScrollTo = "\(kind):\(id)"
            } else {
                posterScrollTo = "file:\(path)"
            }
            if self.path != lib { loadPath(lib) }
        } else if self.path != folder {
            loadPath(folder)
        }
        startPlaying(path, name: String(path[path.index(after: slash)...]), from: seconds, file: nil)
    }

    /// The poster Library view scrolls to once (Jump to Original): "kind:tmdbId", or "file:<path>" for an unmatched file.
    var posterScrollTo: String?

    /// Plays a library video from the start by its client path (Settings' Damaged videos).
    func playServerFile(_ path: String, name: String) {
        startPlaying(path, name: name, from: 0, file: nil)
    }

    /// A movie title page's person: their scenes in its (first) file, nil for none.
    func titleScenes(_ title: TitleDetail, person id: Int) async -> PersonScenes? {
        guard title.kind == "movie", let file = title.files?.first else { return nil }
        return await fileScenes(file.path, name: title.title, heading: "Scenes in \(title.title)", person: id)
    }

    /// A person's scenes in a file, nil for none; one picked plays it from there, as `name`.
    func fileScenes(_ file: String, name: String, heading: String, person id: Int) async -> PersonScenes? {
        guard let client else { return nil }
        let path = [("path", ServerClient.encodePath(file))]
        guard let found: VideoScenes = try? await client.get("/api/media/scenes", query: path),
              let person = found.people.first(where: { $0.id == id }) else { return nil }
        let frames: TrickplayInfo? = try? await client.get("/api/media/trickplay", query: path)
        return PersonScenes(heading: heading, starts: person.scenes, frames: frames?.frames ?? [],
                            play: { [weak self] in self?.play(file, name: name, from: Double($0), ask: false) })
    }

    /// Whether the library `lib` shows title pages (Library view).
    func opensTitlePages(_ lib: String) -> Bool {
        guard let address = currentAddress else { return false }
        return libraryTypes[lib] != nil && setting("library_mode_\(address)|\(lib)") != "false"
    }

    /// Leaves the player for a title's page in its library (a person's window over the player).
    func jumpToTitle(_ lib: String, kind: String, id: Int) {
        guard let address = currentAddress else { return }
        playing = nil
        openTitle = nil; openCollection = nil; openUserCollection = nil
        enterLibrary(lib)
        let subViewKey = "library_subview_\(address)|\(lib)"
        if (setting(subViewKey) ?? "posters") != "posters" { setSetting(subViewKey, "posters") }
        if path != lib { loadPath(lib) }
        posterScrollTo = "\(kind):\(id)"
        openLibraryTitle(kind: kind, tmdbId: id)
    }

    func playLibraryFile(_ file: LibraryFile, title: String? = nil, fromStart: Bool = false) {
        play(file.path, name: title ?? file.name, from: fromStart ? 0 : resumeSeconds(file.path, file.playback))
    }

    /// A server video that's also downloaded on this phone: play the download or stream it? (Android's sourceChoice)
    struct SourceChoice {
        let path: String
        let name: String
        let start: Double
        let file: URL
        var onPlaylist = false
    }
    var sourceChoice: SourceChoice?

    /// Plays a server video, first asking whether to play its download instead when it has one
    /// (not when going on to the next episode by itself: `ask` false streams, as the last one did).
    private func play(_ path: String, name: String, from start: Double, ask: Bool = true, onPlaylist: Bool = false) {
        if ask, let d = DownloadManager.shared.find(path), d.isDone, let file = d.localURL,
           FileManager.default.fileExists(atPath: file.path) {
            sourceChoice = SourceChoice(path: path, name: name, start: start, file: file, onPlaylist: onPlaylist)
            return
        }
        startPlaying(path, name: name, from: start, file: nil, onPlaylist: onPlaylist)
    }

    /// Answers the source choice: the download (true), the server (false), or (nil) cancel.
    func chooseSource(download: Bool?) {
        guard let c = sourceChoice else { return }
        sourceChoice = nil
        guard let download else { return }
        startPlaying(c.path, name: c.name, from: c.start, file: download ? c.file : nil, onPlaylist: c.onPlaylist)
    }

    private func startPlaying(_ path: String, name: String, from start: Double, file: URL?, onPlaylist: Bool = false) {
        MusicPlayer.shared.pause()
        lastPlayedFile = path
        playing = PlayRequest(path: path, title: name, startAt: start, libraryId: String(path.prefix(while: { $0 != "/" })),
                              localFile: file, onPlaylist: onPlaylist)
    }

    /// Where to resume, in seconds: the newest of the server's position and the phone's.
    func resumeSeconds(_ path: String, _ server: Playback?) -> Double {
        if let local = localProgress(path), local.pendingPush,
           Int64(local.updatedAt.timeIntervalSince1970 * 1000) > (server?.updatedAt ?? 0) {
            return local.ended || local.position < 10 ? 0 : local.position
        }
        return server?.resumeAt ?? 0
    }

    /// Plays a download from this phone, resuming where it was left.
    func playDownload(_ d: Download, file: URL) {
        MusicPlayer.shared.pause()
        lastPlayedFile = d.sourcePath
        playing = PlayRequest(path: d.sourcePath, title: d.title ?? d.name, startAt: resumeSeconds(d.sourcePath, nil),
                              libraryId: String(d.sourcePath.prefix(while: { $0 != "/" })), localFile: file)
    }

    /// Download ahead runs once per episode a viewing reaches two minutes into (or the end of).
    @ObservationIgnored private var aheadDone: Set<String> = []

    /// The app came back from the background (Android's `returnedFromBackground`): what it shows may be
    /// stale (watched elsewhere, the server restarted, the network changed). The session's connections are
    /// dropped, the thumbnail events start again, and the screen is loaded again, in full when it showed an
    /// error. Not while a video, photo or the Guide is open: those keep themselves current.
    func returnedFromBackground() {
        guard let client, currentAddress != nil else { return }
        lockIfPinned()
        Task {
            await client.session.flush() // later requests go on new connections
            listenForThumbnails()
            MusicDownloads.shared.run(client)
            guard playing == nil, viewingImage == nil, guideOpen == nil, slideshows.playing == nil, !isLoading else { return }
            if errorMessage != nil { loadPath(path, displayName: pathDisplayName) }
            else {
                playerClosed()
                if openTitle != nil || isLibraryView { loadContinueWatching() }
            }
        }
    }

    /// Something was played or marked on a title page: the posters behind it are asked for again on the way back.
    @ObservationIgnored private var libraryStale = false

    /// After the player closes: the lists show the new progress.
    func playerClosed() {
        if openTitle != nil { reloadTitle(); libraryStale = true }
        else if isLibraryView { loadLibrary() }
        else if currentAddress != nil { loadPath(path, displayName: pathDisplayName) }
    }

    /// Marks videos (client paths) watched or unwatched, then shows it.
    func setWatched(_ paths: [String], _ watched: Bool) {
        guard let client else { return }
        Task {
            do {
                try await client.send("POST", "/api/playback/watched",
                                      body: WatchedRequest(paths: paths.map(ServerClient.encodePath), watched: watched,
                                                           library: nil, kind: nil, tmdbId: nil))
                playerClosed()
                loadContinueWatching()
            } catch { handle(error) }
        }
    }

    // MARK: Progress

    /// Records where a file was, on the phone first, then tells the server. If that fails the
    /// position stays queued until the server can be reached.
    func recordProgress(path: String, position: Double, duration: Double, paused: Bool, ended: Bool, discTitle: Int = 0) async {
        guard let client, let address = currentAddress, let username = currentAccount else { return }
        // A disc's extras (titles other than the main one) have no progress of their own: the
        // server ignores them, and kept here they'd become the film's resume point (synced later
        // without their title).
        if discTitle != 0 {
            _ = try? await client.send("POST", "/api/streams/progress",
                                       body: StreamProgress(path: ServerClient.encodePath(path), position: position,
                                                            paused: paused, ended: ended, title: discTitle))
            return
        }
        let entry = localProgress(path) ?? {
            let new = LocalProgress(address: address, username: username, path: path)
            context.insert(new)
            return new
        }()
        entry.position = position
        if duration > 0 { entry.duration = duration }
        entry.ended = ended
        entry.updatedAt = Date()
        entry.pendingPush = true
        save()
        if (position >= 120 || ended) && !aheadDone.contains(path) {
            aheadDone.insert(path)
            Task { await DownloadManager.shared.downloadAhead(after: path) }
        }
        do {
            try await client.send("POST", "/api/streams/progress",
                                  body: StreamProgress(path: ServerClient.encodePath(path), position: position,
                                                       paused: paused, ended: ended, title: discTitle))
            entry.pendingPush = false
            save()
        } catch { handle(error) }
    }

    /// Sends progress the server hasn't seen yet (played while it couldn't be reached).
    func flushPendingProgress() async {
        guard let client, let address = currentAddress, let username = currentAccount else { return }
        let pending = (try? context.fetch(FetchDescriptor<LocalProgress>(
            predicate: #Predicate { $0.address == address && $0.username == username && $0.pendingPush }))) ?? []
        guard !pending.isEmpty else { return }
        let items = pending.map {
            SyncedPlayback(path: ServerClient.encodePath($0.path), position: $0.position, ended: $0.ended,
                           updatedAt: Int64($0.updatedAt.timeIntervalSince1970 * 1000))
        }
        do {
            try await client.send("POST", "/api/playback/sync", body: PlaybackSync(items: items))
            pending.forEach { $0.pendingPush = false }
            save()
        } catch { handle(error) }
    }

    private func localProgress(_ path: String) -> LocalProgress? {
        guard let address = currentAddress, let username = currentAccount else { return nil }
        let key = LocalProgress.key(address: address, username: username, path: path)
        return (try? context.fetch(FetchDescriptor<LocalProgress>(predicate: #Predicate { $0.key == key })))?.first
    }

    // MARK: Errors

    /// A request answered "not signed in": the account's sign-in has run out, so ask again.
    func handle(_ error: Error) {
        guard isUnauthorized(error), let address = currentAddress else { return }
        let username = currentAccount
        if let username { TokenStore.delete(address: address, username: username) }
        returnToSourceSelection()
        authRequest = AuthRequest(address: address, username: username, title: "Sign in again")
    }

    private func isUnauthorized(_ error: Error) -> Bool {
        if case ServerError.unauthorized = error { return true }
        return false
    }

    // MARK: Settings store

    func setting(_ key: String) -> String? {
        (try? context.fetch(FetchDescriptor<AppSetting>(predicate: #Predicate { $0.key == key })))?.first?.value
    }

    func setSetting(_ key: String, _ value: String) {
        if let found = (try? context.fetch(FetchDescriptor<AppSetting>(predicate: #Predicate { $0.key == key })))?.first {
            found.value = value
        } else {
            context.insert(AppSetting(key: key, value: value))
        }
        save()
        settingsVersion += 1
    }

    private func save() {
        do { try context.save() } catch { context.rollback() }
    }

    private func deleteAll<T: PersistentModel>(_ type: T.Type, matching predicate: Predicate<T>) {
        let found = (try? context.fetch(FetchDescriptor<T>(predicate: predicate))) ?? []
        found.forEach(context.delete)
    }

    /// A store that had to be reset (or a first launch after one) gets its servers and accounts
    /// back from the sign-ins in the Keychain.
    private func restoreFromKeychain() {
        let known = Set(((try? context.fetch(FetchDescriptor<SavedAccount>())) ?? []).map(\.key))
        var added = false
        for saved in TokenStore.all() where !known.contains(SavedAccount.key(address: saved.address, username: saved.username)) {
            let address = saved.address
            if ((try? context.fetch(FetchDescriptor<SavedServer>(predicate: #Predicate { $0.address == address }))) ?? []).isEmpty {
                context.insert(SavedServer(address: address))
            }
            context.insert(SavedAccount(address: address, username: saved.username))
            added = true
        }
        if added { save() }
    }
}
