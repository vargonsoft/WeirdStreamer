import SwiftUI

// Settings' tabs for administrators, as Android's PhoneServerSettings: Server (groups, libraries,
// the server's name and address, streaming, metadata keys), Users, Streams and Jobs.

/// A section heading in the accent color.
struct SectionTitle: View {
    let text: String
    var body: some View {
        Text(text).font(.headline).foregroundStyle(Palette.accent).padding(.top, 16).padding(.bottom, 6)
            .frame(maxWidth: .infinity, alignment: .leading)
    }
}

/// A line of feedback: muted, or in the error color.
struct MessageLine: View {
    let message: (String, Bool)?
    var body: some View {
        if let (text, isError) = message {
            Text(text).font(.footnote).foregroundStyle(isError ? Palette.error : Palette.muted)
        }
    }
}

/// A small card (Material's Card): the raised color with rounded corners.
struct CardBox<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        VStack(alignment: .leading, spacing: 4) { content }
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Palette.raised.opacity(0.6), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// The text of a server error, for the tabs.
func errorText(_ error: Error) -> String {
    if case ServerError.http(let status, let message) = error {
        if status == 403 { return "Only administrators can change these settings." }
        return message ?? "The server said no (\(status))."
    }
    return error.localizedDescription
}

private func pathEscape(_ s: String) -> String {
    s.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? s
}

// MARK: Server

private let libraryTypes = [("", "No type"), ("movie", "Movies"), ("tv", "TV Shows")]
let libraryRowModes = [("on", "Home screen and library"), ("libraryOnly", "Library only"), ("off", "Off")]

/// A library being edited: the server's own entry (kept whole), and what the tab changes.
private struct PathEdit: Identifiable {
    let id = UUID()
    var source: [String: Any]
    var name: String
    var path: String
    var groups: [String]
    var type: String
    var continueWatching: String
    var newAdditions: String
    var editing = false
}

struct ServerSettingsTab: View {
    @Environment(AppModel.self) private var model

    @State private var config: [String: Any]?
    @State private var loadError: String?
    @State private var groups: [String] = []
    @State private var paths: [PathEdit] = []
    @State private var serverName = ""
    @State private var port = ""
    @State private var host = ""
    @State private var http2 = false
    @State private var pauseJobs = false
    // Hardware encoding: what the server found, and the choice ("" the CPU, else "id|device")
    @State private var hardware: HardwareReport? = HardwareReport(checking: true, gpus: nil, encoders: nil, problems: nil)
    @State private var hwEncoder = ""
    @State private var hwDevice = ""
    @State private var hwMax = "0"
    // Backups: the schedule (saved with the rest), and the backups in the folder config.yml names
    @State private var backupSchedule = "daily"
    @State private var backupDay = "sunday"
    @State private var backupTime = "04:00"
    @State private var backupKeep = "7"
    @State private var backups: BackupList?
    @State private var backingUp = false
    @State private var backupMessage: (String, Bool)?
    @State private var tmdbToken = ""
    @State private var openSubtitlesKey = ""
    @State private var language = ""
    @State private var newGroup = ""
    @State private var newPath = ""
    @State private var browsing = false
    @State private var newType = ""
    @State private var renaming: String?
    @State private var renameTo = ""
    @State private var removing: UUID?
    @State private var groupMessage: (String, Bool)?
    @State private var message: (String, Bool)?
    @State private var saving = false

    var body: some View {
        Group {
            if config == nil, let loadError {
                PhoneMessage(text: loadError)
            } else if config == nil {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                form
            }
        }
        .task { await load() }
        .task { await loadHardware() }
        .task { await loadBackups() }
        .overlay { renameDialog }
        .overlay { removeDialog }
    }

    private var form: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                SectionTitle(text: "Media paths")
                Text("The home screen shows the libraries in this order, TV Shows and Movies first; the arrows move one.")
                    .font(.caption).foregroundStyle(Palette.muted)
                ForEach($paths) { $p in libraryCard($p) }
                PhoneTextField(label: "New path on the server", text: $newPath, placeholder: "/path/to/media")
                OptionMenu(label: "Library type", options: libraryTypes, value: $newType)
                HStack(spacing: 8) {
                    // the server's folders, to pick the path from (as the web's Browse…)
                    Button { browsing = true } label: { Label("Browse…", systemImage: "folder") }.buttonStyle(PhoneSecondaryButtonStyle())
                    Button { addPath() } label: { Label("Add path", systemImage: "plus") }.buttonStyle(PhoneSecondaryButtonStyle())
                }
                .sheet(isPresented: $browsing) {
                    FolderPickerSheet(typed: newPath, last: paths.last?.path) { newPath = $0; browsing = false }
                }

                SectionTitle(text: "Groups")
                Text("Each user is in one group, and each library lists the groups that can see it. New users start in the default group (the star makes another one the default). Changes here apply right away.")
                    .font(.caption).foregroundStyle(Palette.muted)
                ForEach(groups, id: \.self) { g in
                    HStack {
                        Text(g)
                        if g == groups.first { Text("default").font(.caption2).foregroundStyle(Palette.accent) }
                        Spacer()
                        if g != groups.first {
                            IconButton(system: "star", label: "Make \(g) the default group") {
                                groupCall("PUT", "/api/groups/\(pathEscape(g))/default", nil, "\(g) is the default group: new users start in it.")
                            }
                        }
                        IconButton(system: "pencil", label: "Rename \(g)") { renaming = g; renameTo = g }
                        IconButton(system: "trash", label: "Remove \(g)", tint: Palette.error) {
                            groupCall("DELETE", "/api/groups/\(pathEscape(g))", nil, "Removed \(g).")
                        }
                    }
                }
                HStack(spacing: 8) {
                    PhoneTextField(label: "New group", text: $newGroup)
                    Button { addGroup() } label: { Label("Add", systemImage: "plus") }.buttonStyle(PhoneSecondaryButtonStyle())
                }
                MessageLine(message: groupMessage)

                SectionTitle(text: "Server")
                PhoneTextField(label: "Name", text: $serverName, hint: "Shown in the apps' server lists")
                HStack(spacing: 12) {
                    PhoneTextField(label: "Port", text: $port, keyboard: .numberPad).frame(maxWidth: 110)
                    PhoneTextField(label: "Host", text: $host, keyboard: .URL)
                }

                SectionTitle(text: "Streaming")
                Toggle("Enable HTTP/2", isOn: $http2)
                Toggle(isOn: $pauseJobs) {
                    VStack(alignment: .leading) {
                        Text("Pause background jobs while anyone is streaming")
                        Text("Finding intros and credits, trickplay frames, cleanup").font(.caption).foregroundStyle(Palette.muted)
                    }
                }
                hardwareSection
                backupSection
                DamagedVideosSection()

                SectionTitle(text: "Metadata")
                Text("TMDB is used for libraries with a Movies or TV Shows type.").font(.caption).foregroundStyle(Palette.muted)
                PhoneTextField(label: "TMDB API read access token", text: $tmdbToken, secure: true)
                PhoneTextField(label: "OpenSubtitles API key", text: $openSubtitlesKey, secure: true, hint: "For searching subtitles online")
                PhoneTextField(label: "Language", text: $language, placeholder: "en-US")

                MessageLine(message: message)
                HStack(spacing: 12) {
                    Button { Task { await save() } } label: {
                        Label(saving ? "Saving…" : "Save settings", systemImage: "square.and.arrow.down").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PhoneButtonStyle())
                    .disabled(saving)
                    Button { Task { await scan() } } label: {
                        Label("Scan media", systemImage: "arrow.clockwise").frame(maxWidth: .infinity)
                    }
                    .buttonStyle(PhoneSecondaryButtonStyle())
                }
                .padding(.top, 8)
            }
            .padding(16)
        }
    }

    /// Moves a library up (-1) or down (1): config.yml's order, the home screen's
    /// (Android's ServerSettingsModel.movePath). Saved with Save.
    private func movePath(_ i: Int, by: Int) {
        let to = i + by
        guard paths.indices.contains(i), paths.indices.contains(to) else { return }
        paths.swapAt(i, to)
        message = ("Moved. Save to apply.", false)
    }

    private func libraryCard(_ p: Binding<PathEdit>) -> some View {
        CardBox {
            if !p.wrappedValue.editing {
                HStack {
                    Text(p.wrappedValue.name.isEmpty ? "(no name)" : p.wrappedValue.name).font(.headline)
                    Spacer()
                    let i = paths.firstIndex { $0.id == p.wrappedValue.id } ?? 0
                    IconButton(system: "chevron.up", label: "Move up") { movePath(i, by: -1) }
                        .disabled(i == 0).opacity(i == 0 ? 0.35 : 1)
                    IconButton(system: "chevron.down", label: "Move down") { movePath(i, by: 1) }
                        .disabled(i == paths.count - 1).opacity(i == paths.count - 1 ? 0.35 : 1)
                    IconButton(system: "pencil", label: "Edit") { p.wrappedValue.editing = true }
                }
                Text(p.wrappedValue.path).font(.caption).foregroundStyle(Palette.muted)
                Divider().overlay(Palette.muted.opacity(0.35)).padding(.vertical, 6)
                summaryRow("Type", libraryTypes.first { $0.0 == p.wrappedValue.type }?.1 ?? "No type")
                summaryRow("Groups", p.wrappedValue.groups.isEmpty ? "None (no one sees it)" : p.wrappedValue.groups.joined(separator: ", "))
                summaryRow("Continue Watching", libraryRowModes.first { $0.0 == p.wrappedValue.continueWatching }?.1 ?? p.wrappedValue.continueWatching)
                summaryRow("Recently Added", libraryRowModes.first { $0.0 == p.wrappedValue.newAdditions }?.1 ?? p.wrappedValue.newAdditions)
            } else {
                VStack(alignment: .leading, spacing: 8) {
                    PhoneTextField(label: "Name", text: p.name)
                    Text("Groups:").font(.subheadline).foregroundStyle(Palette.muted)
                    ForEach(groups, id: \.self) { g in
                        Toggle(g, isOn: Binding(
                            get: { p.wrappedValue.groups.contains(g) },
                            set: { on in
                                if on { p.wrappedValue.groups.append(g) } else { p.wrappedValue.groups.removeAll { $0 == g } }
                            }))
                    }
                    OptionMenu(label: "Library type", options: libraryTypes, value: p.type)
                    OptionMenu(label: "Continue Watching", options: libraryRowModes, value: p.continueWatching)
                    OptionMenu(label: "Recently Added", options: libraryRowModes, value: p.newAdditions)
                    Text(p.wrappedValue.path).font(.caption).foregroundStyle(Palette.muted)
                    HStack {
                        Spacer()
                        IconButton(system: "trash", label: "Remove", tint: Palette.error) { removing = p.wrappedValue.id }
                        Button { p.wrappedValue.editing = false } label: { Label("Done", systemImage: "checkmark") }
                            .buttonStyle(PhoneSecondaryButtonStyle())
                    }
                }
            }
        }
    }

    private func summaryRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(label).font(.subheadline).foregroundStyle(Palette.muted).frame(width: 140, alignment: .leading)
            Text(value).font(.subheadline)
        }
    }

    @ViewBuilder private var renameDialog: some View {
        if let old = renaming {
            PhoneDialog(title: "Rename \(old)", onDismiss: { renaming = nil }) {
                PhoneTextField(label: "New name", text: $renameTo)
            } buttons: {
                Button("Cancel") { renaming = nil }.buttonStyle(PhoneSecondaryButtonStyle())
                Button("Rename") {
                    let name = renameTo.trimmingCharacters(in: .whitespaces)
                    renaming = nil
                    guard !name.isEmpty, name != old else { return }
                    groupCall("PUT", "/api/groups/\(pathEscape(old))", ["name": name], "Renamed \(old) to \(name).")
                }
                .buttonStyle(PhoneButtonStyle())
            }
        }
    }

    @ViewBuilder private var removeDialog: some View {
        if let id = removing, let p = paths.first(where: { $0.id == id }) {
            PhoneDialog(title: "Remove \(p.name.isEmpty ? "this path" : p.name)?", onDismiss: { removing = nil }) {
                Text("It's removed from the server's libraries when you save. The files aren't touched.").font(.subheadline)
            } buttons: {
                Button("Cancel") { removing = nil }.buttonStyle(PhoneSecondaryButtonStyle())
                Button("Remove") {
                    paths.removeAll { $0.id == id }
                    removing = nil
                    message = ("Removed. Save to apply.", false)
                }
                .buttonStyle(PhoneButtonStyle(destructive: true))
            }
        }
    }

    /// Hardware encoding: the server's GPUs, and the encoder and limit when one works.
    @ViewBuilder private var hardwareSection: some View {
        Text("Hardware encoding").font(.subheadline.weight(.semibold)).padding(.top, 8)
        if let report = hardware {
            Text(HardwareSettings.status(report)).font(.caption).foregroundStyle(Palette.muted)
            if !report.checking, !(report.encoders ?? []).isEmpty {
                let chosen = HardwareSettings.chosenKey(report, encoder: hwEncoder, device: hwDevice)
                OptionMenu(label: "Encode transcodes on",
                           options: HardwareSettings.choices(report, encoder: hwEncoder, device: hwDevice),
                           value: Binding(get: { chosen }, set: { value in
                               let parts = value.split(separator: "|", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
                               hwEncoder = parts.first ?? ""
                               hwDevice = value.isEmpty ? "" : (parts.count > 1 ? parts[1] : "")
                           }))
                if !chosen.isEmpty {
                    PhoneTextField(label: "Transcodes on the GPU at once", text: $hwMax, keyboard: .numberPad,
                                   hint: "0: no limit; the rest use the CPU")
                }
                Text(HardwareSettings.note(report, chosen: chosen)).font(.caption).foregroundStyle(Palette.muted)
            }
        } else {
            Text("Couldn't read the server's graphics hardware.").font(.caption).foregroundStyle(Palette.muted)
        }
    }

    /// Backups: the schedule, Back up now, and the backups made.
    @ViewBuilder private var backupSection: some View {
        SectionTitle(text: "Backups")
        Text("Both databases (accounts, watch progress, matches, marked intros and credits) and config.yml. Restore one with bin/cli backup restore, with the server stopped.")
            .font(.caption).foregroundStyle(Palette.muted)
        OptionMenu(label: "Back up", options: BackupSettings.schedules, value: $backupSchedule)
        if backupSchedule == "weekly" {
            OptionMenu(label: "On", options: BackupSettings.days, value: $backupDay)
        }
        if backupSchedule != "off" {
            PhoneTextField(label: "At (24-hour, the server's time)", text: $backupTime, placeholder: "04:00", keyboard: .numbersAndPunctuation,
                           hint: BackupSettings.validTime(backupTime) ? nil : "A time of day, as 04:00")
        }
        PhoneTextField(label: "Backups kept", text: $backupKeep, keyboard: .numberPad, hint: "The newest; the oldest go")
        Text(backups.map(BackupSettings.whereText) ?? "Couldn't read the backups.").font(.caption).foregroundStyle(Palette.muted)
        if let backupMessage {
            Text(backupMessage.0).font(.caption).foregroundStyle(backupMessage.1 ? Palette.error : Palette.accent)
        }
        Button { Task { await backUpNow() } } label: { Text(backingUp ? "Backing up…" : "Back up now") }
            .buttonStyle(PhoneSecondaryButtonStyle()).disabled(backingUp)
        ForEach(backups?.backups ?? [], id: \.name) { b in
            Text("\(BackupSettings.date(b.created ?? "") ?? b.name) · \(formatBytes(b.size))").font(.caption)
        }
    }

    // MARK: Actions

    private func loadBackups() async {
        guard let client = model.client else { return }
        backups = try? await client.get("/api/admin/backups") as BackupList
    }

    private func backUpNow() async {
        guard let client = model.client else { return }
        backingUp = true
        backupMessage = nil
        do {
            let made = try await client.json("POST", "/api/admin/backups") as? [String: Any]
            let size = (made?["size"] as? NSNumber)?.int64Value
            backupMessage = ("Made \(made?["name"] as? String ?? "a backup") (\(formatBytes(size))).", false)
        } catch {
            model.handle(error)
            backupMessage = (errorText(error), true)
        }
        backingUp = false
        await loadBackups()
    }

    /// The server tries its GPUs' encoders at startup: asked again until that's done.
    private func loadHardware() async {
        guard let client = model.client else { return }
        while true {
            let report = try? await client.get("/api/admin/hardware") as HardwareReport
            hardware = report
            guard let report, report.checking else { return }
            try? await Task.sleep(for: .seconds(2))
        }
    }

    private func load() async {
        guard let client = model.client else { return }
        do {
            guard let c = try await client.json("GET", "/api/config") as? [String: Any] else { return }
            adopt(c)
        } catch {
            model.handle(error)
            loadError = errorText(error)
        }
    }

    private func adopt(_ c: [String: Any]) {
        config = c
        groups = c["groups"] as? [String] ?? []
        let media = c["media"] as? [String: Any]
        paths = (media?["paths"] as? [[String: Any]] ?? []).map { o in
            PathEdit(source: o, name: o["name"] as? String ?? "", path: o["path"] as? String ?? "",
                     groups: o["groups"] as? [String] ?? [], type: o["type"] as? String ?? "",
                     continueWatching: o["continueWatchingMode"] as? String ?? "on",
                     newAdditions: o["showNewAdditions"] as? String ?? "off")
        }
        let server = c["server"] as? [String: Any]
        serverName = server?["name"] as? String ?? ""
        port = (server?["port"]).map { "\($0)" } ?? ""
        host = server?["host"] as? String ?? ""
        let streaming = c["streaming"] as? [String: Any]
        http2 = streaming?["enableHTTP2"] as? Bool ?? false
        pauseJobs = streaming?["pauseJobsWhileStreaming"] as? Bool ?? false
        hwEncoder = streaming?["hardwareEncoder"] as? String ?? ""
        hwDevice = streaming?["hardwareDevice"] as? String ?? ""
        hwMax = "\(streaming?["hardwareMaxTranscodes"] as? Int ?? 0)"
        let database = c["database"] as? [String: Any]
        backupSchedule = (database?["backupSchedule"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "daily"
        backupDay = (database?["backupDay"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "sunday"
        backupTime = (database?["backupTime"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? "04:00"
        backupKeep = "\((database?["backupKeep"] as? Int).flatMap { $0 > 0 ? $0 : nil } ?? 7)"
        let metadata = c["metadata"] as? [String: Any]
        tmdbToken = metadata?["tmdbAccessToken"] as? String ?? ""
        openSubtitlesKey = metadata?["openSubtitlesApiKey"] as? String ?? ""
        language = metadata?["language"] as? String ?? ""
    }

    /// The config to send: the server's own, with what the tab changed.
    private func buildConfig() -> [String: Any]? {
        guard var c = config else { return nil }
        var media = c["media"] as? [String: Any] ?? [:]
        media["paths"] = paths.map { p -> [String: Any] in
            var o = p.source
            o["name"] = p.name.trimmingCharacters(in: .whitespaces)
            o["path"] = p.path.trimmingCharacters(in: .whitespaces)
            o["groups"] = p.groups
            if p.type.isEmpty { o.removeValue(forKey: "type") } else { o["type"] = p.type }
            // Only where set before or changed from the default, so config.yml changes only where it was changed.
            if o["continueWatchingMode"] != nil || p.continueWatching != "on" { o["continueWatchingMode"] = p.continueWatching }
            if o["showNewAdditions"] != nil || p.newAdditions != "off" { o["showNewAdditions"] = p.newAdditions }
            return o
        }
        c["media"] = media
        c["groups"] = groups
        var server = c["server"] as? [String: Any] ?? [:]
        server["name"] = serverName.trimmingCharacters(in: .whitespaces)
        if let n = Int(port.trimmingCharacters(in: .whitespaces)) { server["port"] = n }
        server["host"] = host.trimmingCharacters(in: .whitespaces)
        c["server"] = server
        var streaming = c["streaming"] as? [String: Any] ?? [:]
        streaming["enableHTTP2"] = http2
        streaming["pauseJobsWhileStreaming"] = pauseJobs
        if !(hardware?.encoders ?? []).isEmpty {
            streaming["hardwareEncoder"] = hwEncoder
            streaming["hardwareDevice"] = hwEncoder.isEmpty ? "" : hwDevice
            streaming["hardwareMaxTranscodes"] = max(0, Int(hwMax.filter(\.isNumber)) ?? 0)
        }
        c["streaming"] = streaming
        var database = c["database"] as? [String: Any] ?? [:]
        database["backupSchedule"] = backupSchedule
        database["backupDay"] = backupDay
        database["backupTime"] = BackupSettings.time(backupTime)
        database["backupKeep"] = min(365, max(1, Int(backupKeep.filter(\.isNumber)) ?? 7))
        c["database"] = database
        var metadata = c["metadata"] as? [String: Any] ?? [:]
        metadata["tmdbAccessToken"] = tmdbToken.trimmingCharacters(in: .whitespaces)
        metadata["openSubtitlesApiKey"] = openSubtitlesKey.trimmingCharacters(in: .whitespaces)
        metadata["language"] = language.trimmingCharacters(in: .whitespaces)
        c["metadata"] = metadata
        return c
    }

    private func save() async {
        guard let client = model.client, let body = buildConfig() else { return }
        saving = true
        defer { saving = false }
        do {
            let reply = try await client.json("PUT", "/api/config", body: body) as? [String: Any]
            if let c = reply?["config"] as? [String: Any] { adopt(c) }
            message = (reply?["message"] as? String ?? "Settings saved.", false)
            await loadBackups() // the next backup, by the schedule saved
        } catch {
            model.handle(error)
            message = (errorText(error), true)
        }
    }

    private func scan() async {
        guard let client = model.client else { return }
        do {
            _ = try await client.json("POST", "/api/media/scan")
            message = ("Scan started.", false)
        } catch {
            message = (errorText(error), true)
        }
    }

    private func addGroup() {
        let name = newGroup.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        groupCall("POST", "/api/groups", ["name": name], "Added \(name).") { newGroup = "" }
    }

    /// A change to the groups: applies right away, and into the settings a Save sends back.
    private func groupCall(_ method: String, _ path: String, _ body: [String: Any]?, _ done: String, after: (() -> Void)? = nil) {
        guard let client = model.client else { return }
        Task {
            do {
                if let list = try await client.json(method, path, body: body) as? [String] {
                    groups = list
                    config?["groups"] = list
                    groupMessage = (done, false)
                    after?()
                }
            } catch {
                groupMessage = (errorText(error), true)
            }
        }
    }

    private func addPath() {
        let path = newPath.trimmingCharacters(in: .whitespaces)
        if path.isEmpty { message = ("Enter a path", true); return }
        if paths.contains(where: { $0.path == path }) { message = ("That path is already listed", true); return }
        let name = (path.hasSuffix("/") ? String(path.dropLast()) : path).components(separatedBy: "/").last ?? path
        paths.append(PathEdit(source: [:], name: name.isEmpty ? path : name, path: path, groups: [], type: newType,
                              continueWatching: "on", newAdditions: "off"))
        newPath = ""
        newType = ""
        message = ("Added. Save to apply.", false)
    }
}

/// A labeled choice among options (Android's dropdown).
struct OptionMenu: View {
    let label: String
    let options: [(String, String)]
    @Binding var value: String

    var body: some View {
        HStack {
            Text(label).font(.subheadline).foregroundStyle(Palette.muted)
            Spacer()
            Menu {
                ForEach(options, id: \.0) { option in
                    Button { value = option.0 } label: {
                        if option.0 == value { Label(option.1, systemImage: "checkmark") } else { Text(option.1) }
                    }
                }
            } label: {
                HStack(spacing: 4) {
                    Text(options.first { $0.0 == value }?.1 ?? value)
                    Image(systemName: "chevron.up.chevron.down").font(.caption)
                }
            }
        }
    }
}

// MARK: Users

struct UsersTab: View {
    @Environment(AppModel.self) private var model

    @State private var users: [AdminUser]?
    @State private var groups: [String] = []
    @State private var message: (String, Bool)?
    @State private var deleting: AdminUser?
    @State private var newName = ""
    @State private var newPassword = ""
    @State private var newGroup = ""
    @State private var newAdmin = false

    var body: some View {
        let me = model.client?.claims.username
        ScrollView {
            VStack(alignment: .leading, spacing: 8) {
                SectionTitle(text: "Create a user")
                PhoneTextField(label: "Username", text: $newName)
                PhoneTextField(label: "Password", text: $newPassword, secure: true)
                OptionMenu(label: "Group", options: groups.map { ($0, $0) }, value: $newGroup)
                Toggle("Administrator", isOn: $newAdmin)
                Button { Task { await create() } } label: { Label("Create user", systemImage: "person.badge.plus") }
                    .buttonStyle(PhoneButtonStyle())
                MessageLine(message: message)
                SectionTitle(text: "Users")
                if let users {
                    ForEach(users, id: \.username) { user in
                        let isMe = user.username == me
                        CardBox {
                            HStack {
                                Text(user.username).font(.headline)
                                if user.isAdmin == true { Chip(text: "Admin") }
                                if isMe { Chip(text: "You") }
                                Spacer()
                                if !isMe {
                                    IconButton(system: "trash", label: "Delete \(user.username)", tint: Palette.error) { deleting = user }
                                }
                            }
                            HStack {
                                OptionMenu(label: "Group", options: groups.map { ($0, $0) }, value: Binding(
                                    get: { user.group ?? "" }, set: { update(user, ["group": $0]) }))
                                Toggle("Admin", isOn: Binding(get: { user.isAdmin == true }, set: { update(user, ["is_admin": $0]) }))
                                    .disabled(isMe)
                                    .frame(maxWidth: 120)
                            }
                        }
                    }
                } else {
                    ProgressView()
                }
            }
            .padding(16)
        }
        .task { await reload() }
        .overlay {
            if let user = deleting {
                PhoneDialog(title: "Delete \(user.username)?", onDismiss: { deleting = nil }) {
                    Text("They won't be able to sign in any more.").font(.subheadline)
                } buttons: {
                    Button("Cancel") { deleting = nil }.buttonStyle(PhoneSecondaryButtonStyle())
                    Button("Delete") {
                        deleting = nil
                        Task {
                            do {
                                _ = try await model.client?.json("DELETE", "/api/users", query: [("username", user.username)])
                                message = ("Deleted \(user.username).", false)
                            } catch { message = (errorText(error), true) }
                            await reload()
                        }
                    }
                    .buttonStyle(PhoneButtonStyle(destructive: true))
                }
            }
        }
    }

    private func reload() async {
        guard let client = model.client else { return }
        do {
            users = try await client.get("/api/users")
        } catch {
            model.handle(error)
            message = (errorText(error), true)
        }
        groups = (try? await client.json("GET", "/api/groups") as? [String]) ?? groups
        if !groups.contains(newGroup) { newGroup = groups.first ?? "" }
    }

    private func create() async {
        guard let client = model.client else { return }
        let name = newName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty, !newPassword.isEmpty else { message = ("Enter a username and password", true); return }
        guard groups.contains(newGroup) else { message = ("Choose a group for the user", true); return }
        do {
            _ = try await client.json("POST", "/api/users", body: ["username": name, "password": newPassword,
                                                                   "is_admin": newAdmin, "group": newGroup])
            message = ("Created \(name).", false)
            newName = ""; newPassword = ""; newAdmin = false; newGroup = groups.first ?? ""
        } catch {
            message = (errorText(error), true)
        }
        await reload()
    }

    private func update(_ user: AdminUser, _ changes: [String: Any]) {
        guard let client = model.client else { return }
        Task {
            do {
                _ = try await client.json("PUT", "/api/users", query: [("username", user.username)], body: changes)
                message = ("Updated \(user.username).", false)
            } catch { message = (errorText(error), true) }
            await reload()
        }
    }
}

struct Chip: View {
    let text: String
    var body: some View {
        Text(text).font(.caption.weight(.medium)).padding(.horizontal, 8).padding(.vertical, 3)
            .overlay(RoundedRectangle(cornerRadius: 5).stroke(Palette.muted, lineWidth: 1))
    }
}

// MARK: Streams

/// Who's watching what, every 3 seconds.
struct StreamsTab: View {
    @Environment(AppModel.self) private var model
    @State private var streams: [AdminStream]?
    @State private var error: String?

    var body: some View {
        Group {
            if let streams, !streams.isEmpty {
                ScrollView {
                    VStack(spacing: 12) { ForEach(streams) { StreamCard(s: $0) } }.padding(16)
                }
            } else if streams != nil {
                PhoneMessage(text: "Nothing is playing.")
            } else if let error {
                PhoneMessage(text: error)
            } else {
                ProgressView().padding(32).frame(maxWidth: .infinity)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .task {
            while !Task.isCancelled {
                do {
                    streams = try await model.client?.get("/api/admin/streams")
                    error = nil
                } catch { self.error = errorText(error) }
                try? await Task.sleep(for: .seconds(3))
            }
        }
    }
}

private struct StreamCard: View {
    let s: AdminStream

    var body: some View {
        CardBox {
            Text(s.title ?? s.name ?? "").font(.headline)
            let state = s.state ?? ""
            Text("\(state.prefix(1).uppercased() + state.dropFirst()) · \(s.mode == "transcode" ? "Transcoding" : "Direct play")")
                .font(.subheadline.weight(.medium))
                .foregroundStyle(state == "playing" ? Color(hex: 0x2E7D32) : (state == "paused" ? Color(hex: 0xB7791F) : Palette.muted))
            Text("\(s.user ?? "") · \(s.client ?? "") · \(s.clientIp ?? "")").font(.caption).foregroundStyle(Palette.muted)
            let position = s.position ?? s.servedTo ?? 0
            if let d = s.duration, d > 0 {
                ProgressView(value: min(max(position / d, 0), 1)).tint(Palette.accent)
            }
            Text("\(clockText(position)) / \(clockText(s.duration ?? 0))" + (s.position == nil ? " (estimated)" : "")).font(.caption)
            Divider()
            Text(s.name ?? "").font(.caption)
            if let w = s.width, w > 0 { Text("Source \(w)×\(s.height ?? 0)").font(.caption) }
            if let t = s.transcode {
                Text(t.reason ?? "").font(.caption)
                Text("Video: \(t.video ?? "")").font(.caption)
                Text("Audio: \(t.audio ?? "")").font(.caption)
                if let source = t.sourceVideo { Text("Source: \(source)").font(.caption) }
                Text(t.stalled == true ? "Transcoder waiting for the player"
                     : String(format: "Transcoder %.2f× realtime · %.0f fps", t.speed ?? 0, t.fps ?? 0)).font(.caption)
            }
        }
    }
}

// MARK: Jobs

/// The server's background jobs: what each is doing, its last and next run, Run now and Pause;
/// trickplay's settings; and what the server's data folders hold.
struct JobsTab: View {
    @Environment(AppModel.self) private var model
    @State private var data: JobsResponse?
    @State private var error: String?
    @State private var now = Date()

    var body: some View {
        Group {
            if let data {
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text("Jobs run at low priority, so playback gets the CPU and disks first. They wait while a disk, network share or mergerfs pool is busy (or, with the setting under Streaming, while anyone is streaming). Pause holds a job until you resume it, or the server restarts.")
                            .font(.caption).foregroundStyle(Palette.muted)
                        if let load = data.load { Text(loadText(load)).font(.caption).foregroundStyle(Palette.muted) }
                        if let error { Text(error).font(.caption).foregroundStyle(Palette.error) }
                        if let load = data.load, load.defaultLimits != nil { WaitLimitsBox(load: load) { self.data = $0 } }
                        if let tp = data.trickplay { TrickplayBox(settings: tp) { self.data = $0 } }
                        ForEach(data.jobs ?? []) { job in JobCard(job: job, now: now) { control(job.id, $0) } }
                        StorageCard(storage: data.storage ?? [])
                    }
                    .padding(16)
                }
            } else if let error {
                PhoneMessage(text: error)
            } else {
                ProgressView().frame(maxWidth: .infinity, maxHeight: .infinity)
            }
        }
        .task {
            while !Task.isCancelled {
                do {
                    data = try await model.client?.get("/api/admin/jobs")
                    error = nil
                } catch { self.error = errorText(error) }
                try? await Task.sleep(for: .seconds(5))
            }
        }
        .task {
            while !Task.isCancelled {
                now = Date()
                try? await Task.sleep(for: .seconds(1))
            }
        }
    }

    private func control(_ id: String, _ action: String) {
        Task {
            do {
                struct Empty: Encodable {}
                data = try await model.client?.call("POST", "/api/admin/jobs/\(id)/\(action)", body: Empty())
            } catch { self.error = errorText(error) }
        }
    }

    private func loadText(_ l: JobLoad) -> String {
        func pct(_ f: Double?) -> String { "\(Int(((f ?? 0) * 100).rounded()))%" }
        var parts: [String] = []
        if l.available == true {
            parts += ["CPU \(pct(l.cpu))",
                      "Disk \(pct(l.disk)) (jobs wait above \(pct(l.maxDisk)) on a disk someone is playing from, \(pct(l.relaxedDisk)) otherwise)"]
            if let shares = l.shares, !shares.isEmpty {
                // Libraries on network shares or FUSE pools (mergerfs), whose disks can't be told apart
                parts.append("Read times \(shares.map { "\($0.library ?? "") \(Int(($0.ms ?? 0).rounded())) ms" }.joined(separator: ", ")) (above \(Int((l.maxShareMs ?? 0).rounded())) ms where someone is playing, \(Int((l.relaxedShareMs ?? 0).rounded())) ms otherwise)")
            }
        } else {
            parts.append("No load readings: jobs wait while anyone is streaming")
        }
        if l.streaming == true { parts.append("Someone is streaming") }
        if l.pauseWhileStreaming == true { parts.append("Jobs pause while anyone streams") }
        return parts.joined(separator: " · ")
    }
}

private func isoDate(_ s: String?) -> Date? {
    guard let s else { return nil }
    let f = ISO8601DateFormatter()
    f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
    return f.date(from: s) ?? ISO8601DateFormatter().date(from: s)
}

/// A span of time: "2h 05m 09s", "4m 09s", "12s" (days as "3d 4h").
private func jobDuration(_ seconds: TimeInterval) -> String {
    let s = max(0, Int(seconds))
    let d = s / 86400, h = s % 86400 / 3600, m = s % 3600 / 60, sec = s % 60
    if d > 0 { return "\(d)d \(h)h" }
    if h > 0 { return String(format: "%dh %02dm %02ds", h, m, sec) }
    if m > 0 { return String(format: "%dm %02ds", m, sec) }
    return "\(sec)s"
}

private func jobWhen(_ at: Date, _ now: Date) -> String {
    let ago = now.timeIntervalSince(at)
    if ago < 60 { return "just now" }
    if ago < 86400 { return jobDuration(ago).replacingOccurrences(of: #" \d+s$"#, with: "", options: .regularExpression) + " ago" }
    return at.formatted(date: .numeric, time: .shortened)
}

private struct JobCard: View {
    let job: BackgroundJob
    let now: Date
    let control: (String) -> Void

    var body: some View {
        let started = isoDate(job.started)
        CardBox {
            HStack {
                Text(job.name ?? job.id).font(.headline)
                Spacer()
                let state = job.state ?? "idle"
                Text(state.prefix(1).uppercased() + state.dropFirst()).font(.subheadline.weight(.medium))
                    .foregroundStyle(state == "running" ? Color(hex: 0x2E7D32) : state == "waiting" ? Color(hex: 0xB7791F)
                                     : state == "paused" ? Color(hex: 0xC62828) : Palette.muted)
            }
            Text(job.about ?? "").font(.caption).foregroundStyle(Palette.muted)
            if let started {
                if let total = job.total, total > 0 {
                    ProgressView(value: Double(job.done ?? 0) / Double(total)).tint(Palette.accent)
                }
                let count = (job.total ?? 0) > 0 ? "\((job.done ?? 0).formatted()) of \((job.total ?? 0).formatted()) · " : ""
                Text("\(count)running for \(jobDuration(now.timeIntervalSince(started)))").font(.caption)
                if let detail = job.detail, !detail.isEmpty { Text(detail).font(.caption) }
                ForEach(Array((job.runners ?? []).enumerated()), id: \.offset) { i, file in
                    if !file.isEmpty { Text("Runner \(i + 1): \(file)").font(.caption) }
                }
            }
            if job.state == "waiting", let note = job.note, !note.isEmpty {
                Text("Waiting: \(note)").font(.caption.weight(.semibold))
            }
            if let end = isoDate(job.lastEnd) {
                let took = jobDuration(end.timeIntervalSince(isoDate(job.lastStart) ?? end))
                Text("Last run: \(jobWhen(end, now)), took \(took)" + ((job.lastResult?.isEmpty == false) ? " · \(job.lastResult!)" : ""))
                    .font(.caption)
            } else {
                Text("Last run: not since the server started").font(.caption)
            }
            let next = isoDate(job.next)
            let nextText: String = started != nil ? "Next run: after this one"
                : next.map { $0 > now ? "Next run: in \(jobDuration($0.timeIntervalSince(now)))" : "Next run: any moment" }
                ?? "Runs: \(job.schedule ?? "when asked")"
            Text(nextText + (job.paused == true ? " (paused)" : "")).font(.caption)
            HStack(spacing: 8) {
                Button("Run now") { control("run") }.buttonStyle(PhoneButtonStyle())
                    .disabled(job.canRun != true || started != nil)
                Button(job.paused == true ? "Resume" : "Pause") { control(job.paused == true ? "resume" : "pause") }
                    .buttonStyle(PhoneButtonStyle())
            }
            .padding(.top, 4)
        }
    }
}

/// The trickplay memory table: its summary, then a row for the server's memory and one for an NVIDIA card's, with
/// what the settings need with 4K videos, what there is, and whether it fits.
private struct TrickplayMemoryTableView: View {
    let table: TrickplayTable

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(table.summary).font(.caption).foregroundStyle(Palette.muted)
            if !table.rows.isEmpty {
                Grid(alignment: .leading, horizontalSpacing: 10, verticalSpacing: 2) {
                    GridRow {
                        Text("")
                        Text("At once").gridColumnAlignment(.trailing)
                        Text("Needs").gridColumnAlignment(.trailing)
                        Text("Has").gridColumnAlignment(.trailing)
                        Text("")
                    }
                    .fontWeight(.semibold)
                    ForEach(table.rows, id: \.what) { row in
                        GridRow {
                            Text(row.what)
                            Text(row.frames).monospacedDigit()
                            Text(row.needs).monospacedDigit()
                            Text(row.has).monospacedDigit()
                            Text(row.note).foregroundStyle(row.warn ? Color.red : Palette.muted)
                        }
                    }
                }
                .font(.caption).foregroundStyle(Palette.muted)
            }
        }
    }
}

/// When jobs wait for a disk or share: config.yml's limits, an empty field the default (POST
/// /api/admin/jobs/limits). The fields follow the server while they aren't being edited, as trickplay's.
private struct WaitLimitsBox: View {
    @Environment(AppModel.self) private var model
    let load: JobLoad
    let onSaved: (JobsResponse) -> Void

    @State private var values = ["", "", "", ""]
    @State private var edited = false
    @State private var message: (String, Bool)?

    private var fields: [(label: String, set: Int?, def: Int?)] {
        let s = load.limits, d = load.defaultLimits
        return [("Disk, someone playing (%)", s?.diskPercent, d?.diskPercent),
                ("Disk, no one playing (%)", s?.diskIdlePercent, d?.diskIdlePercent),
                ("Share reads, someone playing (ms)", s?.shareMs, d?.shareMs),
                ("Share reads, no one playing (ms)", s?.shareIdleMs, d?.shareIdleMs)]
    }

    var body: some View {
        CardBox {
            Text("When jobs wait").font(.headline)
            ForEach(0..<2, id: \.self) { row in
                HStack(spacing: 8) {
                    ForEach(0..<2, id: \.self) { col in
                        let i = row * 2 + col
                        PhoneTextField(label: fields[i].label,
                                       text: Binding(get: { values[i] }, set: { values[i] = $0.filter(\.isNumber); edited = true }),
                                       placeholder: "Default: \(fields[i].def ?? 0)", keyboard: .numberPad)
                    }
                }
            }
            Text("Every job waits while the disk or share its file is on is busier than these. Disks 5 to 99%, shares (network shares and mergerfs pools) 5 to 10000 ms; the limit where no one plays can't be lower. A job already reading stops further up: a disk at four fifths of the way from its limit to 100%, a share at twice its time or 90 ms more. Empty is the default.")
                .font(.caption).foregroundStyle(Palette.muted)
            HStack(spacing: 12) {
                Button("Save") {
                    Task {
                        do {
                            struct Body: Encodable { let disk_percent, disk_idle_percent, share_ms, share_idle_ms: Int }
                            let n = values.map { Int($0) ?? 0 } // 0: the default
                            if let reply: JobsResponse = try await model.client?.call("POST", "/api/admin/jobs/limits",
                                body: Body(disk_percent: n[0], disk_idle_percent: n[1], share_ms: n[2], share_idle_ms: n[3])) {
                                onSaved(reply)
                            }
                            edited = false
                            message = ("Saved. Applies now.", false)
                        } catch { message = (errorText(error), true) }
                    }
                }
                .buttonStyle(PhoneButtonStyle())
                MessageLine(message: message)
            }
        }
        .onAppear { sync() }
        .onChange(of: load.limits) { sync() }
    }

    private func sync() {
        guard !edited else { return }
        values = fields.map { f in (f.set ?? 0) > 0 ? String(f.set!) : "" }
    }
}

/// Trickplay's runners and frames per runner for each size of video, saved to the server's settings (an empty
/// field is automatic, sent as 0).
private struct TrickplayBox: View {
    @Environment(AppModel.self) private var model
    let settings: TrickplaySettings
    let onSaved: (JobsResponse) -> Void

    @State private var runners = ""
    @State private var frames: [String] = []
    @State private var edited = false
    @State private var message: (String, Bool)?

    private var tiers: [TrickplayTier] { settings.tiers ?? [] }

    var body: some View {
        let r = Int(runners) ?? 0 // 0: automatic
        let (er, ef) = settings.effective(runners, frames)
        let auto = settings.effective(runners, []).1
        CardBox {
            Text("Trickplay").font(.headline)
            PhoneTextField(label: "Runners", text: Binding(get: { runners }, set: { runners = $0.filter(\.isNumber); edited = true }),
                           placeholder: "Auto: \(settings.effective("", []).0)", keyboard: .numberPad)
            Text("Frames per runner, by the video's size").font(.subheadline.weight(.semibold))
            ForEach(Array(stride(from: 0, to: tiers.count, by: 2)), id: \.self) { row in
                HStack(spacing: 8) {
                    ForEach(row..<min(row + 2, tiers.count), id: \.self) { i in
                        PhoneTextField(label: tiers[i].name,
                                       text: Binding(get: { i < frames.count ? frames[i] : "" },
                                                     set: { v in if i < frames.count { frames[i] = v.filter(\.isNumber) }; edited = true }),
                                       placeholder: "Auto: \(i < auto.count ? auto[i] : 0)", keyboard: .numberPad)
                    }
                }
            }
            // Saved at once, apart from the fields.
            if let gpu = settings.gpu, !gpu.isEmpty {
                Toggle(isOn: Binding(get: { settings.useGpu ?? false }, set: { on in save(useGpu: on) })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Decode on the GPU")
                        Text("\(gpu); off, the CPU decodes").font(.caption).foregroundStyle(Palette.muted)
                    }
                }
            }
            TrickplayMemoryTableView(table: trickplayMemoryTable(er, ef, tiers, settings.memory))
            Text("Runners 1 to \(settings.maxRunners ?? 8). Frames per runner: " +
                 tiers.map { "\($0.name) 1 to \($0.maxFrames ?? 50) (at most \($0.maxProduct ?? 100) at once)" }.joined(separator: ", ") +
                 ". Empty is automatic: a runner per disk the libraries are on, and frames filling half the server's memory with videos of that size.")
                .font(.caption).foregroundStyle(Palette.muted)
            HStack(spacing: 12) {
                Button("Save") {
                    Task {
                        do {
                            struct Body: Encodable { let runners: Int; let frames: [String: Int] }
                            var byTier: [String: Int] = [:]
                            for (i, t) in tiers.enumerated() { byTier[t.id] = i < frames.count ? Int(frames[i]) ?? 0 : 0 }
                            if let reply: JobsResponse = try await model.client?.call("POST", "/api/admin/jobs/trickplay/settings",
                                                                                       body: Body(runners: r, frames: byTier)) {
                                onSaved(reply)
                            }
                            edited = false
                            message = ("Saved. Applies from the next batch.", false)
                        } catch { message = (errorText(error), true) }
                    }
                }
                .buttonStyle(PhoneButtonStyle())
                MessageLine(message: message)
            }
        }
        .onAppear { sync() }
        .onChange(of: settings.runners) { sync() }
        .onChange(of: settings.autoRunners) { sync() }
        .onChange(of: tiers.map { "\($0.frames ?? 0)\($0.auto ?? false)" }) { sync() }
    }

    private func save(useGpu: Bool) {
        Task {
            do {
                struct Body: Encodable { let use_gpu: Bool }
                if let reply: JobsResponse = try await model.client?.call("POST", "/api/admin/jobs/trickplay/settings", body: Body(use_gpu: useGpu)) {
                    onSaved(reply)
                }
            } catch { message = (errorText(error), true) }
        }
    }

    private func sync() {
        guard !edited else { return }
        runners = settings.autoRunners == true ? "" : String(settings.runners ?? 1)
        frames = tiers.map { $0.auto == true ? "" : String($0.frames ?? 10) }
    }
}

private struct StorageCard: View {
    let storage: [StorageUse]

    var body: some View {
        CardBox {
            Text("Storage").font(.headline)
            if storage.isEmpty {
                Text("Counting…").font(.caption)
            } else {
                ForEach(storage, id: \.name) { line($0.name, $0.bytes, bold: false) }
                Divider()
                line("Total", storage.reduce(0) { $0 + $1.bytes }, bold: true)
            }
        }
    }

    private func line(_ name: String, _ bytes: Int64, bold: Bool) -> some View {
        HStack {
            Text(name).font(.subheadline.weight(bold ? .bold : .regular))
            Spacer()
            VStack(alignment: .trailing) {
                Text(formatBytes(bytes).isEmpty ? "0 B" : formatBytes(bytes)).font(.subheadline.weight(.semibold))
                Text("\(bytes.formatted()) bytes").font(.caption).foregroundStyle(Palette.muted)
            }
        }
    }
}

/// A folder on the server's disk (Settings' folder picker; GET /api/config/folders): its folders (no hidden ones),
/// what Up opens, whether it's the top, its videos, and the library it already is. Paths are the server's, whole.
struct FolderListing: Decodable, Equatable {
    let path: String
    let parent: String
    let top: Bool
    let folders: [FolderEntry]
    let videos: Int?
    let library: String?
}

struct FolderEntry: Decodable, Equatable {
    let name: String
    let path: String
}

/// The server's folders, to pick a library's (as the web's openFolderPicker and Android's FolderPickerModel): it opens
/// where `typed` points, else beside `last` (the last library's folder), else at the top; Use this folder hands the
/// path back.
private struct FolderPickerSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    let typed: String
    let last: String?
    let onChoose: (String) -> Void
    @State private var listing: FolderListing?
    @State private var error: String?

    var body: some View {
        NavigationStack {
            List {
                if let l = listing {
                    Section {
                        Text(l.path.isEmpty ? "This server's drives" : l.path).font(.subheadline.weight(.semibold))
                        if let note { Text(note).font(.caption).foregroundStyle(Palette.muted) }
                        if let error { Text(error).font(.caption).foregroundStyle(Palette.error) }
                    }
                    Section {
                        if !l.top {
                            Button { Task { await show(l.parent) } } label: { Label("..", systemImage: "arrow.up") }
                        }
                        ForEach(l.folders, id: \.path) { f in
                            Button { Task { await show(f.path) } } label: { Label(f.name, systemImage: "folder") }
                        }
                        if l.folders.isEmpty { Text("No folders in here.").font(.caption).foregroundStyle(Palette.muted) }
                    }
                } else if let error {
                    Text(error).foregroundStyle(Palette.error)
                } else {
                    ProgressView()
                }
            }
            .navigationTitle("Choose a folder")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Use this folder") { if let p = listing?.path, !p.isEmpty { onChoose(p) } }
                        .disabled(listing?.path.isEmpty ?? true)
                }
            }
        }
        .task {
            let t = typed.trimmingCharacters(in: .whitespaces)
            if !t.isEmpty { await show(t, opening: true) }
            else if let last, !last.isEmpty { await show(last, opening: true, parent: true) }
            else { await show("", opening: true) }
        }
    }

    /// What the listing says of the folder: the library it already is, or its videos.
    private var note: String? {
        guard let l = listing else { return nil }
        if let lib = l.library { return "Already the library \u{201C}\(lib)\u{201D}" }
        if let v = l.videos, v > 0 { return "\(v) video\(v == 1 ? "" : "s") in this folder" }
        return nil
    }

    /// Lists `path` ("" the top; its parent with `parent`); one that can't be listed keeps the folder shown (or,
    /// opening, the top).
    private func show(_ path: String, opening: Bool = false, parent: Bool = false) async {
        guard let client = model.client else { return }
        var query: [(String, String)] = []
        if !path.isEmpty { query.append(("path", path)) }
        if parent { query.append(("parent", "1")) }
        do {
            listing = try await client.get("/api/config/folders", query: query)
            error = nil
        } catch {
            if opening && !path.isEmpty { await show(""); return }
            self.error = errorText(error)
        }
    }
}
