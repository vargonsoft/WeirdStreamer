// My Playlist: the account's one list of anything playable (videos and songs of any library), a row below
// Continue Watching on the home screen. Entries are added from the cards' and rows' menus and buttons, put in
// order in the row's Edit window, and leave by themselves once finished. Playing one goes on to the next: a
// video through its segments' `next` (getSegments with playlist), songs as the music player's queue, with the
// video after them to follow. Loaded after app.js, using its helpers; js/music.js plays the songs.

const PLAYLIST_ROW = 50; // the row's cards; the Edit window lists every entry

// What's on it, by path: for the buttons' Add or Remove. Kept by every reply about the playlist.
let playlistPaths = new Set();
let playlistLoaded = null; // the first load, once asked for

function keepPlaylistPaths(data) {
    playlistPaths = new Set(data.paths || []);
    return data;
}

// Knows what's on the playlist before a page's buttons are drawn (a server that can't say: nothing is).
function playlistReady() {
    if (!playlistLoaded) {
        playlistLoaded = api.playlist(0).then(keepPlaylistPaths).catch(() => { playlistLoaded = null; });
    }
    return playlistLoaded;
}

function onPlaylist(paths) {
    return paths.length > 0 && paths.every(p => playlistPaths.has(p));
}

// A short message at the bottom of the page.
function toast(text) {
    document.querySelector('.toast')?.remove();
    const box = el('div', 'toast', text);
    box.setAttribute('role', 'status');
    document.body.appendChild(box);
    setTimeout(() => box.remove(), 4000);
}

// Adds or removes a target: { paths } or { library, kind, tmdb_id, season } or { library, album } or { dir }.
// Says what happened, and brings the home screen's row up to date. true when it worked.
async function changePlaylist(target, remove = false) {
    try {
        if (remove) {
            keepPlaylistPaths(await api.removeFromPlaylist(target));
            toast('Removed from My Playlist');
        } else {
            const r = keepPlaylistPaths(await api.addToPlaylist(target));
            const things = r.unwatched ? 'unwatched ' : '';
            toast(r.added === 0 ? 'Already on My Playlist'
                : r.added === 1 ? 'Added to My Playlist' : `Added ${r.added} ${things}to My Playlist`);
        }
    } catch (error) {
        toast(`My Playlist couldn't be changed: ${error.message}`);
        return false;
    }
    document.querySelectorAll('.playlist-toggle').forEach(b => b.refresh?.());
    refreshPlaylistRow();
    return true;
}

// "Add to My Playlist", or "Remove from My Playlist" when all of paths are on it.
function playlistLabel(paths) {
    return onPlaylist(paths) ? 'Remove from My Playlist' : 'Add to My Playlist';
}

// A button that adds a target (its files' paths known: to tell which way it goes). label: text beside the icon.
function createPlaylistToggle(target, paths, className, label = '') {
    const btn = el('button', `${className} playlist-toggle`);
    btn.type = 'button';
    btn.refresh = () => {
        const on = onPlaylist(paths);
        const text = playlistLabel(paths) + (label ? `: ${label}` : '');
        btn.innerHTML = iconSvg(on ? 'playlistRemove' : 'playlistAdd') + (label ? `<span class="season-label"><small>My Playlist</small><span>${escapeHtml(label)}</span></span>` : '');
        btn.title = text;
        btn.setAttribute('aria-label', text);
        btn.classList.toggle('on-playlist', on);
    };
    btn.refresh();
    btn.onclick = async (e) => {
        e.stopPropagation();
        btn.disabled = true;
        await changePlaylist(target, onPlaylist(paths));
        btn.disabled = false;
    };
    return btn;
}

// A card's menu (right-click or the menu key) with only the playlist and slideshows in it: a poster, an album, a folder.
function playlistContextMenu(node, name, target) {
    node.oncontextmenu = (e) => {
        e.preventDefault();
        showCardMenu(name, [['playlistAdd', 'Add to My Playlist', () => changePlaylist(target)],
            ['slideshow', 'Add to slideshow…', () => openAddToSlideshow(target, name)]]);
    };
}

function showCardMenu(title, choices) {
    document.querySelector('.resume-choice')?.remove();
    const overlay = el('div', 'resume-choice');
    const box = el('div', 'resume-choice-box');
    box.setAttribute('role', 'dialog');
    box.setAttribute('aria-label', title);
    box.appendChild(el('div', 'resume-choice-title', title));
    const close = () => { overlay.remove(); document.removeEventListener('keydown', onKey); };
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    document.addEventListener('keydown', onKey);
    choices.forEach(([icon, text, action]) => {
        const b = el('button', 'btn');
        b.type = 'button';
        b.innerHTML = iconSvg(icon) + `<span>${escapeHtml(text)}</span>`;
        b.onclick = () => { close(); action(); };
        box.appendChild(b);
    });
    overlay.onclick = (e) => { if (e.target === overlay) close(); };
    overlay.appendChild(box);
    document.body.appendChild(overlay);
    box.querySelector('.btn')?.focus();
}

// ---------------------------------------------------------------------------------------------
// Playing

// Plays an entry from the playlist, going on to those after it. start: where in a video (its own place by default).
async function playPlaylistItem(item, start = null) {
    if (!item.track) {
        playVideo({ ...item, fromPlaylist: true }, false, start ?? resumePosition(item));
        return;
    }
    let run;
    try {
        run = await api.playlistRun(item.path);
    } catch (error) {
        toast(`Can't play ${item.track.title}: ${error.message}`);
        return;
    }
    const songs = run.items.length ? run.items : [item];
    playPlaylistSongs(songs.map(i => ({ ...i.track, library_id: i.library_id })), songs[0].library_id,
        run.next ? () => playPlaylistItem(run.next) : null);
}

// ---------------------------------------------------------------------------------------------
// The home screen's row

function playlistItemTitle(item) {
    if (!item.track) return continueTitle(item);
    return { title: item.track.title, subtitle: [item.track.artist, item.track.album].filter(Boolean).join(' · ') };
}

async function createPlaylistRow() {
    let data;
    try {
        data = keepPlaylistPaths(await api.playlist(PLAYLIST_ROW));
    } catch (error) {
        return null;
    }
    if (!data.items.length) return null;
    const section = el('section', 'continue-row playlist-row');
    const head = el('div', 'playlist-row-head');
    head.appendChild(el('h2', 'library-section', 'My Playlist'));
    const edit = el('button', 'btn secondary playlist-edit');
    edit.type = 'button';
    edit.innerHTML = iconSvg('edit') + '<span>Edit</span>';
    edit.onclick = openPlaylistEditor;
    head.appendChild(edit);
    section.appendChild(head);
    const row = el('div', 'continue-items');
    data.items.forEach(item => row.appendChild(createContinueCard(item, null, true)));
    const more = data.paths.length - data.items.length;
    if (more > 0) {
        const card = el('button', 'continue-card playlist-more', `${more} more`);
        card.type = 'button';
        card.onclick = openPlaylistEditor;
        row.appendChild(card);
    }
    section.appendChild(withScrollButtons(row));
    return section;
}

// Puts the row as it is now on the home screen, when that's what's showing: the rest of the page stays put.
function refreshPlaylistRow() {
    return refreshHomeRow('.playlist-row', createPlaylistRow, ['.continue-watching']);
}

// The same for any of its rows: one new there goes after the first of `after` that's there, else at the top.
const homeRowLoads = {};
async function refreshHomeRow(row, create, after) {
    const home = () => state.view === 'folders' && !state.currentPath && !directoryList.hidden;
    if (!home()) return;
    const load = homeRowLoads[row] = (homeRowLoads[row] || 0) + 1;
    const fresh = await create();
    if (load !== homeRowLoads[row] || !home()) return;
    const old = directoryList.querySelector(row);
    if (old && fresh) {
        const left = old.querySelector('.continue-items').scrollLeft;
        old.replaceWith(fresh);
        fresh.querySelector('.continue-items').scrollLeft = left;
    } else if (old) {
        old.remove();
    } else if (fresh) {
        const before = after.map(sel => directoryList.querySelector(sel)).find(Boolean);
        if (before) before.after(fresh);
        else directoryList.prepend(fresh);
    }
}

// ---------------------------------------------------------------------------------------------
// The Edit window, My Playlist's and a slideshow's (js/slideshows.js): every entry, dragged by its handle or moved
// with its arrows, or removed. Each change is saved at once.

async function openPlaylistEditor() {
    let data;
    try {
        data = keepPlaylistPaths(await api.playlist());
    } catch (error) {
        toast(`My Playlist couldn't be loaded: ${error.message}`);
        return;
    }
    openEntriesEditor({
        title: 'My Playlist',
        items: data.items,
        itemTitle: playlistItemTitle,
        count: n => n === 0 ? 'Nothing on it. Add videos and songs from their menus.'
            : `${n} ${n === 1 ? 'entry' : 'entries'}, played in this order. Each leaves the list once it's finished.`,
        clearText: 'Remove everything from My Playlist?',
        save: paths => api.orderPlaylist(paths).then(keepPlaylistPaths),
        remove: path => api.removeFromPlaylist({ paths: [path] }).then(keepPlaylistPaths),
        clear: () => api.removeFromPlaylist({ all: true }).then(keepPlaylistPaths),
        failed: error => toast(`My Playlist couldn't be saved: ${error.message}`),
        closed: refreshPlaylistRow,
    });
}

// save saves the paths left, in order; remove and clear, when given, save a removal instead. extra(item, changed)
// makes an entry's own control, which calls changed to save.
function openEntriesEditor({ title: heading, items, itemTitle, count: countText, clearText, save: saveAll, remove: removeOne,
    clear: clearAll, failed, closed, extra }) {
    const modal = el('div', 'modal active');
    modal.innerHTML = `<div class="modal-content playlist-editor" role="dialog" aria-modal="true" aria-label="${escapeHtml(heading)}">
        <span class="match-close" aria-label="Close" role="button" tabindex="0">&times;</span>
        <h2>${escapeHtml(heading)}</h2>
        <p class="playlist-count" role="status"></p>
        <ol class="playlist-entries"></ol>
        <div class="playlist-editor-actions">
            <button type="button" class="btn secondary playlist-clear">Remove all</button>
            <button type="button" class="btn playlist-done">Done</button>
        </div>
    </div>`;
    const list = modal.querySelector('.playlist-entries');
    const close = () => {
        modal.remove();
        document.removeEventListener('keydown', onKey);
        closed();
    };
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    document.addEventListener('keydown', onKey);
    modal.querySelector('.match-close').onclick = close;
    modal.querySelector('.match-close').onkeydown = (e) => { if (e.key === 'Enter') close(); };
    modal.querySelector('.playlist-done').onclick = close;
    modal.addEventListener('click', (e) => { if (e.target === modal) close(); });

    const rows = () => [...list.children];
    const count = () => {
        const n = list.children.length;
        modal.querySelector('.playlist-count').textContent = countText(n);
        modal.querySelector('.playlist-clear').hidden = n === 0;
        rows().forEach((r, i) => {
            r.querySelector('.up').disabled = i === 0;
            r.querySelector('.down').disabled = i === n - 1;
        });
    };
    // Saves run one after another, so the last order asked for is the one kept.
    let saving = Promise.resolve();
    const save = (change) => {
        saving = saving.then(change).catch(failed);
        count();
    };
    const saveOrder = () => {
        const order = rows().map(r => r.dataset.path);
        save(() => saveAll(order));
    };
    const move = (row, by) => {
        const all = rows();
        const to = all.indexOf(row) + by;
        if (to < 0 || to >= all.length) return;
        if (by < 0) all[to].before(row); else all[to].after(row);
        saveOrder();
        row.scrollIntoView({ block: 'nearest' });
    };
    items.forEach(item => {
        const row = el('li', 'playlist-entry');
        row.dataset.path = item.path;
        const { title, subtitle } = itemTitle(item);
        const handle = el('span', 'playlist-handle');
        handle.innerHTML = iconSvg('dragHandle');
        handle.title = 'Drag to move';
        const thumb = el('span', 'playlist-entry-thumb' + (item.track ? ' song' : ''));
        const src = continuePicture(item);
        if (src) {
            const img = document.createElement('img');
            img.src = src;
            img.alt = '';
            img.loading = 'lazy';
            img.draggable = false;
            thumb.appendChild(img);
        } else {
            thumb.innerHTML = placeholderIcon(item.track ? 'musicNote' : 'movie');
        }
        const text = el('span', 'playlist-entry-text');
        text.appendChild(el('span', 'playlist-entry-title', title));
        if (subtitle) text.appendChild(el('span', 'playlist-entry-sub', subtitle));
        const button = (icon, label, cls, action) => {
            const b = el('button', `btn secondary icon-btn ${cls}`);
            b.type = 'button';
            b.innerHTML = iconSvg(icon);
            b.title = label;
            b.setAttribute('aria-label', `${label}: ${title}`);
            b.onclick = action;
            return b;
        };
        const up = button('arrowUpward', 'Move up', 'up', () => { move(row, -1); (up.disabled ? down : up).focus(); });
        const down = button('arrowDownward', 'Move down', 'down', () => { move(row, 1); (down.disabled ? up : down).focus(); });
        const remove = button('close', 'Remove', 'remove', () => {
            const next = row.nextElementSibling || row.previousElementSibling;
            row.remove();
            if (removeOne) save(() => removeOne(item.path));
            else saveOrder();
            (next?.querySelector('.remove') || modal.querySelector('.playlist-done')).focus();
        });
        const own = extra ? extra(item, saveOrder) : null;
        row.append(...[handle, thumb, text, own, up, down, remove].filter(Boolean));
        dragRow(row, handle, list, saveOrder);
        list.appendChild(row);
    });
    modal.querySelector('.playlist-clear').onclick = () => {
        if (!confirm(clearText)) return;
        list.innerHTML = '';
        if (clearAll) save(clearAll);
        else saveOrder();
    };
    document.body.appendChild(modal);
    count();
    modal.querySelector('.playlist-done').focus({ preventScroll: true });
    return modal;
}

// Drags a row by its handle (mouse or finger): it changes places as it passes the others' middles, and the list
// scrolls near its ends.
function dragRow(row, handle, list, done) {
    handle.addEventListener('pointerdown', (e) => {
        if (e.button !== 0) return;
        e.preventDefault();
        handle.setPointerCapture(e.pointerId);
        row.classList.add('dragging');
        const before = [...list.children].indexOf(row);
        let y = e.clientY;
        const place = () => {
            const over = [...list.children].find(r => r !== row && y < r.getBoundingClientRect().top + r.offsetHeight / 2);
            if (over) { if (over.previousElementSibling !== row) over.before(row); }
            else if (list.lastElementChild !== row) list.appendChild(row);
        };
        const scroll = setInterval(() => {
            const box = list.getBoundingClientRect();
            const by = y < box.top + 40 ? -12 : y > box.bottom - 40 ? 12 : 0;
            if (by) { list.scrollTop += by; place(); }
        }, 16);
        const moved = (ev) => { y = ev.clientY; place(); };
        const end = () => {
            clearInterval(scroll);
            handle.removeEventListener('pointermove', moved);
            handle.removeEventListener('pointerup', end);
            handle.removeEventListener('pointercancel', end);
            row.classList.remove('dragging');
            if ([...list.children].indexOf(row) !== before) done();
        };
        handle.addEventListener('pointermove', moved);
        handle.addEventListener('pointerup', end);
        handle.addEventListener('pointercancel', end);
    });
}
