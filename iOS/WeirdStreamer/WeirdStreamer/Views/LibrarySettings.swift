import SwiftUI

// Settings' libraries (admins; the Server tab), as Android's LibrariesModel and PhoneLibraryDialog: a card per
// library (its folders, what's wrong with them, its settings; the arrows move it), each opened in its own sheet to
// edit (name, type, folders added typed or picked and moved or removed, groups, its rows, the Guide's switches).
// Every change is saved on the server at once (/api/admin/libraries), which answers with every library.

let libraryTypes = [("", "No type"), ("movie", "Movies"), ("tv", "TV Shows"), ("music", "Music")]

/// A library being edited: `source` is the library as the server has it (nil for a new one).
struct LibraryDraft: Identifiable {
    let id = UUID()
    let source: AdminLibrary?
    var name: String
    var folders: [LibraryFolder]
    var type: String
    var groups: [String]
    var continueWatching: String
    var newAdditions: String
    var showInGuide: String
    var guideFiller: Bool
    var recognizeActors: Bool
    var showInScreensaver: Bool
    /// Movie and TV libraries have a cast to recognize.
    var hasCast: Bool { type == "movie" || type == "tv" }

    /// `lib` to edit, or a new library seen by every one of `allGroups`.
    init(_ lib: AdminLibrary?, allGroups: [String]) {
        source = lib
        name = lib?.name ?? ""
        folders = lib?.paths ?? []
        type = lib?.type ?? ""
        groups = lib?.groups ?? allGroups
        continueWatching = lib?.continueWatchingMode.flatMap { $0.isEmpty ? nil : $0 } ?? "on"
        newAdditions = lib?.showNewAdditions.flatMap { $0.isEmpty ? nil : $0 } ?? "off"
        showInGuide = lib?.showInGuide.flatMap { $0.isEmpty ? nil : $0 } ?? "off"
        guideFiller = lib?.guideFiller ?? false
        recognizeActors = lib?.recognizeActors ?? false
        showInScreensaver = lib?.showInScreensaver ?? false
    }

    var body: LibrarySave {
        LibrarySave(id: source?.id ?? "", name: name.trimmingCharacters(in: .whitespaces),
                    paths: folders.map { LibraryFolder(path: $0.path, asFolder: $0.asFolder,
                                                       name: $0.asFolder ? $0.name.trimmingCharacters(in: .whitespaces) : "") },
                    type: type,
                    groups: groups, continueWatchingMode: continueWatching, showNewAdditions: newAdditions,
                    showInGuide: showInGuide == "off" ? "" : showInGuide, guideFiller: guideFiller,
                    recognizeActors: recognizeActors && hasCast, showInScreensaver: showInScreensaver)
    }

    /// The Guide note in place of Show in Guide, or nil when the library has the choice.
    var guideNote: String? {
        if source?.typed == true { return "A typed channel uses this library, so the library is in no other channel. See the Guide tab." }
        if type != "movie" && type != "tv" {
            return "Only Movies and TV libraries get their own channels. Typed channels can use any library. See the Guide tab."
        }
        return nil
    }

    /// Adds `path` (not saved yet): why not, or nil when added.
    mutating func addFolder(_ path: String) -> String? {
        let p = path.trimmingCharacters(in: .whitespaces)
        if p.isEmpty { return "Enter a folder" }
        if folders.contains(where: { $0.path == p }) { return "That folder is already listed" }
        // a library's first folder is its contents; one added after it is a folder of its own, by default
        folders.append(LibraryFolder(path: p, asFolder: !folders.isEmpty))
        if name.trimmingCharacters(in: .whitespaces).isEmpty {
            let trimmed = p.hasSuffix("/") ? String(p.dropLast()) : p
            name = trimmed.components(separatedBy: "/").last.flatMap { $0.isEmpty ? nil : $0 } ?? p
        }
        return nil
    }
}

/// The Server tab's Libraries: the cards and Add a library. `groups` are the server's; a change to them reloads.
struct LibrariesSection: View {
    @Environment(AppModel.self) private var model
    let groups: [String]
    @State private var list: [AdminLibrary] = []
    @State private var facesReady = false // the server can recognize actors
    @State private var message: (String, Bool)?
    @State private var editing: LibraryDraft?

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            SectionTitle(text: "Libraries")
            Text("Libraries appear on the home screen in this order, with TV Shows, Movies and Music first. The arrows change the order. A library can have several folders. Each folder shows separately or merges with the others.")
                .font(.caption).foregroundStyle(Palette.muted)
            MessageLine(message: message)
            ForEach(Array(list.enumerated()), id: \.element.id) { i, l in card(l, index: i) }
            Button { editing = LibraryDraft(nil, allGroups: groups) } label: { Label("Add a library", systemImage: "plus") }
                .buttonStyle(PhoneSecondaryButtonStyle())
        }
        .task(id: groups) { await load() }
        .sheet(item: $editing) { draft in
            LibraryEditorSheet(draft: draft, groups: groups, facesReady: facesReady, current: { id in list.first { $0.id == id } }) { saved in
                list = saved.libraries
                editing = nil
            }
        }
    }

    private func card(_ l: AdminLibrary, index i: Int) -> some View {
        CardBox {
            HStack {
                Text(l.name.isEmpty ? "(no name)" : l.name).font(.headline)
                Spacer()
                IconButton(system: "chevron.up", label: "Move up") { move(l, by: -1) }
                    .disabled(i == 0).opacity(i == 0 ? 0.35 : 1)
                IconButton(system: "chevron.down", label: "Move down") { move(l, by: 1) }
                    .disabled(i == list.count - 1).opacity(i == list.count - 1 ? 0.35 : 1)
                IconButton(system: "pencil", label: "Edit") { editing = LibraryDraft(l, allGroups: groups) }
            }
            ForEach(l.paths, id: \.self) { f in
                Text(f.asFolder ? "\(f.path) (the folder \u{201C}\(f.shownName)\u{201D})" : f.path).font(.caption).foregroundStyle(Palette.muted)
            }
            ForEach(l.problems, id: \.self) { p in
                Label(p, systemImage: "exclamationmark.triangle").font(.caption).foregroundStyle(Palette.error).padding(.top, 4)
            }
            Divider().overlay(Palette.muted.opacity(0.35)).padding(.vertical, 6)
            summaryRow("Type", libraryTypes.first { $0.0 == (l.type ?? "") }?.1 ?? "No type")
            summaryRow("Groups", l.groups.isEmpty ? "None (no one sees it)" : l.groups.joined(separator: ", "))
            summaryRow("Continue Watching", label(libraryRowModes, l.continueWatchingMode, "on"))
            summaryRow("Recently Added", label(libraryRowModes, l.showNewAdditions, "off"))
            if l.type == "movie" || l.type == "tv" {
                summaryRow("Guide", l.typed ? "In Typed channels" : label(libraryRowModes, l.showInGuide, "off"))
            }
            if l.showInScreensaver == true { summaryRow("Screensaver", "On") }
            if l.recognizeActors == true { summaryRow("Recognize Actors", "On") }
            if l.guideFiller == true { summaryRow("Guide Filler", "On") }
        }
        .contentShape(Rectangle())
        .onTapGesture { editing = LibraryDraft(l, allGroups: groups) }
    }

    private func label(_ options: [(String, String)], _ value: String?, _ fallback: String) -> String {
        let v = value.flatMap { $0.isEmpty ? nil : $0 } ?? fallback
        return options.first { $0.0 == v }?.1 ?? v
    }

    private func summaryRow(_ label: String, _ value: String) -> some View {
        HStack(alignment: .top) {
            Text(label).font(.subheadline).foregroundStyle(Palette.muted).frame(width: 140, alignment: .leading)
            Text(value).font(.subheadline)
        }
    }

    private func load() async {
        guard let client = model.client else { return }
        do {
            let l: AdminLibraries = try await client.get("/api/admin/libraries")
            list = l.libraries
            facesReady = l.facesReady == true
        } catch {
            model.handle(error)
            message = (errorText(error), true)
        }
    }

    /// Moves a library up (-1) or down (1): config.yml's order, the home screen's. Saved at once.
    private func move(_ lib: AdminLibrary, by: Int) {
        guard let client = model.client, let i = list.firstIndex(where: { $0.id == lib.id }), list.indices.contains(i + by) else { return }
        list.swapAt(i, i + by)
        let ids = list.map(\.id)
        Task {
            do {
                let l: AdminLibraries = try await client.sendJSON("POST", "/api/admin/libraries/order", body: ["ids": ids])
                list = l.libraries
                facesReady = l.facesReady == true
            } catch {
                message = (errorText(error), true)
                await load()
            }
        }
    }
}

/// A library's settings in a sheet: Save sends them all (adding a new library), Remove takes it out (asked first).
private struct LibraryEditorSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State var draft: LibraryDraft
    let groups: [String]
    let facesReady: Bool // the server can recognize actors
    let current: (String) -> AdminLibrary?
    let onSaved: (AdminLibraries) -> Void
    @State private var newFolder = ""
    @State private var browsing = false
    @State private var removing = false
    @State private var saving = false
    @State private var message: (String, Bool)?

    private var isNew: Bool { draft.source == nil }

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 10) {
                    PhoneTextField(label: "Name", text: $draft.name)
                    OptionMenu(label: "Library type", options: libraryTypes, value: $draft.type)
                    folders
                    Text("Groups that can see it").font(.subheadline.weight(.semibold)).padding(.top, 6)
                    if groups.isEmpty { Text("None defined (add one under Groups)").font(.caption).foregroundStyle(Palette.muted) }
                    ForEach(groups, id: \.self) { g in
                        Toggle(g, isOn: Binding(
                            get: { draft.groups.contains(g) },
                            set: { on in
                                if on { draft.groups.append(g) } else { draft.groups.removeAll { $0 == g } }
                                draft.groups = groups.filter { draft.groups.contains($0) } // in the groups' order
                            }))
                    }
                    OptionMenu(label: "Continue Watching", options: libraryRowModes, value: $draft.continueWatching)
                    OptionMenu(label: "Recently Added", options: libraryRowModes, value: $draft.newAdditions)
                    if let note = draft.guideNote {
                        Text(note).font(.caption).foregroundStyle(Palette.muted)
                    } else {
                        OptionMenu(label: "Show in Guide", options: libraryRowModes, value: $draft.showInGuide)
                    }
                    Toggle(isOn: $draft.guideFiller) {
                        VStack(alignment: .leading) {
                            Text("Use for Guide Filler")
                            Text("Uses videos of 15 minutes or less from this library as filler between Guide programs")
                                .font(.caption).foregroundStyle(Palette.muted)
                        }
                    }
                    Toggle(isOn: $draft.showInScreensaver) {
                        VStack(alignment: .leading) {
                            Text("Show in screensaver")
                            Text("Lets devices\u{2019} screensavers show its pictures, to accounts that can open it.")
                                .font(.caption).foregroundStyle(Palette.muted)
                        }
                    }
                    if draft.hasCast {
                        Toggle(isOn: $draft.recognizeActors) {
                            VStack(alignment: .leading) {
                                Text("Recognize actors")
                                Text(facesReady ? "Finds each title\u{2019}s cast in the preview frames, to show who\u{2019}s in a scene. Only names and times are kept, on the server."
                                     : "Face matching isn\u{2019}t installed on the server. Its setup has a step for it: setup.sh faces.")
                                    .font(.caption).foregroundStyle(Palette.muted)
                            }
                        }
                        .disabled(!facesReady && !draft.recognizeActors)
                    }
                    MessageLine(message: message)
                    if !isNew {
                        Button(role: .destructive) { removing = true } label: { Label("Remove this library", systemImage: "trash") }
                            .foregroundStyle(Palette.error).padding(.top, 8)
                    }
                }
                .padding(20)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .navigationTitle(isNew ? "Add a library" : (draft.name.isEmpty ? "Library" : draft.name))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button(saving ? "Saving…" : "Save") { Task { await save() } }.disabled(saving)
                }
            }
            .sheet(isPresented: $browsing) {
                FolderPickerSheet(typed: newFolder, last: draft.folders.last?.path) { path in
                    browsing = false
                    add(path)
                }
            }
            .alert("Remove \(draft.name.isEmpty ? "this library" : draft.name)?", isPresented: $removing) {
                Button("Remove", role: .destructive) { Task { await remove() } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("The library is removed from the server. Files on disk aren't changed.")
            }
        }
        .presentationBackground(Palette.panel)
        .themed()
    }

    /// The folders: each with its problem (in red), arrows and remove; then a field, Browse… and Add folder.
    @ViewBuilder private var folders: some View {
        Text("Folders").font(.subheadline.weight(.semibold)).padding(.top, 6)
        if draft.folders.count > 1 {
            Text("Each folder either shows as a folder at the library top level or merges into the top level with the other merged folders. When two merged folders have a file at the same path, the file from the first folder is shown.")
                .font(.caption).foregroundStyle(Palette.muted)
        }
        if draft.folders.isEmpty { Text("No folders yet: add one below.").font(.caption).foregroundStyle(Palette.muted) }
        let now = draft.source.flatMap { current($0.id) } ?? draft.source
        ForEach(Array(draft.folders.enumerated()), id: \.element.path) { i, f in
            let problem = now?.missing.first { $0.folder == f.path }?.reason
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(f.path).font(.subheadline).foregroundStyle(problem == nil ? Palette.text : Palette.error)
                    if let problem { Text(problem).font(.caption).foregroundStyle(Palette.error) }
                }
                Spacer()
                IconButton(system: "chevron.up", label: "Move up") { draft.folders.swapAt(i, i - 1) }
                    .disabled(i == 0).opacity(i == 0 ? 0.35 : 1)
                IconButton(system: "chevron.down", label: "Move down") { draft.folders.swapAt(i, i + 1) }
                    .disabled(i == draft.folders.count - 1).opacity(i == draft.folders.count - 1 ? 0.35 : 1)
                IconButton(system: "trash", label: "Remove the folder", tint: Palette.error) { draft.folders.remove(at: i) }
            }
            // how it's shown: a folder at the library's top level, or its contents merged into it
            Picker("In the library", selection: $draft.folders[i].asFolder) {
                Text("Show as a folder at the library\u{2019}s top level").tag(true)
                Text("Merge into the library\u{2019}s top level").tag(false)
            }
            .pickerStyle(.menu).font(.subheadline)
            if f.asFolder {
                PhoneTextField(label: "Folder name in the library", text: $draft.folders[i].name, placeholder: f.baseName)
            }
        }
        PhoneTextField(label: "A folder on the server", text: $newFolder, placeholder: "/path/to/media")
        HStack(spacing: 8) {
            // the server's folders, to pick one from (as the web's Browse…)
            Button { browsing = true } label: { Label("Browse…", systemImage: "folder") }.buttonStyle(PhoneSecondaryButtonStyle())
            Button { add(newFolder) } label: { Label("Add folder", systemImage: "plus") }.buttonStyle(PhoneSecondaryButtonStyle())
        }
        if let now, now.hidden > 0, let line = now.problems.last {
            Text(line).font(.caption).foregroundStyle(Palette.error)
            ForEach(now.hiddenFiles, id: \.self) { h in
                Text("\(h.path) (shown: \(h.by))").font(.caption2).foregroundStyle(Palette.muted)
            }
            if now.hidden > now.hiddenFiles.count {
                Text("and \(now.hidden - now.hiddenFiles.count) more").font(.caption2).foregroundStyle(Palette.muted)
            }
        }
    }

    private func add(_ path: String) {
        if let why = draft.addFolder(path) { message = (why, true) } else { newFolder = ""; message = nil }
    }

    private func save() async {
        guard let client = model.client else { return }
        if draft.name.trimmingCharacters(in: .whitespaces).isEmpty { message = ("A library needs a name", true); return }
        if draft.folders.isEmpty { message = ("A library needs a folder", true); return }
        saving = true
        defer { saving = false }
        do {
            let saved: AdminLibraries = try await client.call(isNew ? "POST" : "PUT", "/api/admin/libraries", body: draft.body)
            onSaved(saved)
        } catch {
            model.handle(error)
            message = (errorText(error), true)
        }
    }

    private func remove() async {
        guard let client = model.client, let id = draft.source?.id else { return }
        do {
            let left: AdminLibraries = try await client.fetch("DELETE", "/api/admin/libraries", query: [("id", id)])
            onSaved(left)
        } catch {
            model.handle(error)
            message = (errorText(error), true)
        }
    }
}
