// Music libraries (docs/MUSIC.md): their views (Albums, Artists, Genres, Songs; Folders is app.js's
// folder view) and the music player, a bar along the bottom of the page that keeps playing while
// the library is browsed, with its queue. Loaded after app.js and using its helpers (el, iconSvg,
// formatDuration, setView, libraryBreadcrumb, pushLibraryHistory, withScrollButtons, setAzIndex).

(() => {
'use strict';

// app.js calls these
window.showMusic = showMusic;
window.playFolderAudio = playFolderAudio;
window.playPlaylistSongs = (tracks, lib, then) => { playTracks(tracks, 0, { lib }); player.then = then; };
window.musicAlbumRow = (lib, heading, albums) => albumRow(lib, heading, albums);
window.musicTrackUrl = (t, start) => trackUrl(t, start); // the Guide's music channels
window.musicPlaying = () => player.queue.length > 0 && !audioEl().paused;
window.pauseMusicPlayer = () => { if (player.queue.length && !audioEl().paused) togglePlayback(); };

// ---------------------------------------------------------------------------------------------
// Views

// showMusic shows one of a music library's views: musicalbums, musicartists, musicgenres, musicsongs,
// musicplaylists, or one album, artist, genre or playlist (musicalbum, musicartist, musicgenre,
// musicplaylist, with its id). keepScroll
// re-renders in place.
async function showMusic(libId, view = 'musicalbums', id = null, push = true, keepScroll = false) {
    const container = document.getElementById('library-view');
    const scroll = window.scrollY;
    if (push) rememberScroll(); // before this page replaces it
    const navigation = ++navigations;
    setView(view);
    state.libraryId = libId;
    state.libraryType = 'music';
    state.musicId = id;
    state.titleRef = null;
    if (push) pushLibraryHistory(id ? { view, lib: libId, id } : { view, lib: libId });
    if (!keepScroll) {
        container.innerHTML = '<p class="library-empty">Loading…</p>';
        window.scrollTo(0, 0);
    }
    let page;
    try {
        [page] = await Promise.all([MUSIC_PAGES[view](libId, id), playlistReady()]);
    } catch (error) {
        if (navigation === navigations) container.textContent = 'Could not load the library: ' + error.message;
        return;
    }
    if (navigation !== navigations) return; // another view was asked for meanwhile
    state.libraryName = page.libraryName || state.libraryName;
    libraryBreadcrumb(page.title || null, () => showMusic(libId, 'musicalbums'));
    container.innerHTML = '';
    container.append(...page.parts.filter(Boolean));
    setAzIndex(page.az || []);
    markPlayingTrack();
    if (keepScroll) window.scrollTo(0, scroll);
    else if (push) window.scrollTo(0, 0);
    restorePendingScroll();
}

const MUSIC_PAGES = {
    musicalbums: albumsPage,
    musicartists: artistsPage,
    musicgenres: genresPage,
    musicsongs: songsPage,
    musicalbum: albumPage,
    musicartist: artistPage,
    musicgenre: genrePage,
    musicplaylists: playlistsPage,
    musicplaylist: playlistPage,
};

// An album's cover at size (300, 600 or 1200), "" when it has none.
function coverUrl(cover, size = 300) {
    if (!cover) return '';
    if (!cover.startsWith('/api/music/cover')) return api.getThumbnailUrl(cover); // a folder's audio file's picture
    return `${API_BASE}${cover}&size=${size}`;
}

function coverBox(cover, size, icon = 'album') {
    const box = el('div', 'music-cover');
    if (cover) {
        const img = el('img');
        img.src = coverUrl(cover, size);
        img.alt = '';
        img.loading = 'lazy';
        img.onerror = () => { box.classList.add('no-cover'); box.innerHTML = placeholderIcon(icon); };
        box.appendChild(img);
    } else {
        box.classList.add('no-cover');
        box.innerHTML = placeholderIcon(icon);
    }
    return box;
}

// A card: a square cover, a title and a line under it; a click opens it.
function musicCard(cover, title, line, open, { icon = 'album', round = false } = {}) {
    const card = el('button', 'poster-card music-card' + (round ? ' round' : ''));
    card.type = 'button';
    card.title = title;
    card.appendChild(coverBox(cover, 300, icon));
    card.appendChild(el('div', 'poster-title', title));
    card.appendChild(el('div', 'poster-year', line));
    card.onclick = open;
    return card;
}

function albumCard(lib, a, line = null) {
    const card = musicCard(a.cover, a.title, line ?? [a.artist, a.year].filter(Boolean).join(' · '),
        () => showMusic(lib, 'musicalbum', a.id));
    playlistContextMenu(card, a.title, { library: lib, album: a.id });
    return card;
}

function albumGrid(lib, albums, line = null) {
    const grid = el('div', 'poster-grid music-grid');
    albums.forEach(a => grid.appendChild(albumCard(lib, a, line ? line(a) : null)));
    return grid;
}

function albumRow(lib, heading, albums) {
    if (!albums || !albums.length) return null;
    const section = el('section', 'continue-row music-row');
    section.appendChild(el('h2', 'library-section', heading));
    const row = el('div', 'continue-items');
    albums.forEach(a => row.appendChild(albumCard(lib, a)));
    section.appendChild(withScrollButtons(row));
    return section;
}

// A row of buttons above a list: Play, Shuffle and the like.
function musicActions(...buttons) {
    const bar = el('div', 'music-actions');
    buttons.filter(Boolean).forEach(([icon, label, onClick, secondary]) => {
        const b = el('button', 'btn' + (secondary ? ' btn-secondary' : ''));
        b.type = 'button';
        b.innerHTML = iconSvg(icon) + `<span>${escapeHtml(label)}</span>`;
        b.onclick = onClick;
        bar.appendChild(b);
    });
    return bar;
}

function sortSelect(options, value, onChange) {
    const select = el('select', 'settings-input music-sort');
    select.setAttribute('aria-label', 'Sort by');
    options.forEach(([v, label]) => select.appendChild(Object.assign(el('option', '', label), { value: v })));
    select.value = value;
    select.onchange = () => onChange(select.value);
    return select;
}

function musicSort(view, fallback) {
    try { return localStorage.getItem(`musicSort:${view}`) || fallback; } catch (e) { return fallback; }
}

function setMusicSort(view, value) {
    try { localStorage.setItem(`musicSort:${view}`, value); } catch (e) { /* not kept */ }
}

async function shuffleFrom(lib, scope = 'library', id = '') {
    const data = await api.music('shuffle', lib, { scope, id, count: 200 });
    playTracks(data.tracks, 0, { lib });
}

// Albums: Recently Played and Recently Added rows, then every album.
async function albumsPage(lib) {
    const sort = musicSort('albums', 'title'); // Artists lists them by artist
    const [all, recent] = await Promise.all([api.music('albums', lib, { sort }), api.music('recent', lib).catch(() => null)]);
    const added = [...all.albums].sort((a, b) => (b.added_at || 0) - (a.added_at || 0)).slice(0, 15);
    const grid = albumGrid(lib, all.albums);
    const label = { artist: a => azLabel(a.artist, true), title: a => azLabel(a.title, true) }[sort];
    return {
        libraryName: all.library_name,
        parts: [
            albumRow(lib, 'Recently Played', recent?.albums),
            albumRow(lib, 'Recently Added', added),
            el('h2', 'library-section', `Albums (${all.albums.length})`),
            musicActions(['shuffle', 'Shuffle all', () => shuffleFrom(lib)]),
            sortSelect([['title', 'Title'], ['artist', 'Artist'], ['year', 'Year'], ['added', 'Recently added']], sort,
                v => { setMusicSort('albums', v); showMusic(lib, 'musicalbums', null, false); }),
            grid,
        ],
        az: label ? [...grid.children].map((card, i) => ({ el: card, label: label(all.albums[i]), run: 0 })) : [],
    };
}

async function artistsPage(lib) {
    const data = await api.music('artists', lib);
    const grid = el('div', 'poster-grid music-grid');
    data.artists.forEach(ar => grid.appendChild(musicCard(ar.cover, ar.name,
        `${ar.album_count} album${ar.album_count === 1 ? '' : 's'}`, () => showMusic(lib, 'musicartist', ar.id),
        { icon: 'person', round: true })));
    return {
        libraryName: data.library_name,
        parts: [el('h2', 'library-section', `Artists (${data.artists.length})`), grid],
        az: [...grid.children].map((card, i) => ({ el: card, label: azLabel(data.artists[i].name, true), run: 0 })),
    };
}

async function genresPage(lib) {
    const data = await api.music('genres', lib);
    const grid = el('div', 'poster-grid music-grid');
    data.genres.forEach(g => grid.appendChild(musicCard(g.cover, g.name,
        `${g.album_count} album${g.album_count === 1 ? '' : 's'}`, () => showMusic(lib, 'musicgenre', g.id), { icon: 'category' })));
    return {
        libraryName: data.library_name,
        parts: [el('h2', 'library-section', `Genres (${data.genres.length})`), grid],
        az: [...grid.children].map((card, i) => ({ el: card, label: azLabel(data.genres[i].name), run: 0 })),
    };
}

// Songs: every track, 500 at a time ("Show more" loads the next).
async function songsPage(lib) {
    const sort = musicSort('songs', 'title');
    const first = await api.music('songs', lib, { sort, limit: 500 });
    const tracks = [...first.tracks];
    const list = trackList(tracks, { lib, showAlbum: true, showArtist: true });
    const more = el('button', 'btn btn-secondary music-more', 'Show more');
    more.type = 'button';
    more.hidden = tracks.length >= first.total;
    more.onclick = async () => {
        more.disabled = true;
        const next = await api.music('songs', lib, { sort, offset: tracks.length, limit: 500 });
        const rows = trackList(next.tracks, { lib, showAlbum: true, showArtist: true, queue: tracks, offset: tracks.length });
        tracks.push(...next.tracks);
        list.append(...rows.children);
        more.disabled = false;
        more.hidden = tracks.length >= next.total;
    };
    return {
        libraryName: first.library_name,
        parts: [
            el('h2', 'library-section', `Songs (${first.total})`),
            musicActions(['shuffle', 'Shuffle all', () => shuffleFrom(lib)]),
            sortSelect([['title', 'Title'], ['artist', 'Artist'], ['album', 'Album'], ['added', 'Recently added'], ['plays', 'Most played']], sort,
                v => { setMusicSort('songs', v); showMusic(lib, 'musicsongs', null, false); }),
            list, more,
        ],
    };
}

async function albumPage(lib, id) {
    const data = await api.music('album', lib, { id });
    const a = data.album;
    const head = el('div', 'music-head');
    head.appendChild(coverBox(a.cover, 600));
    const info = el('div', 'music-head-info');
    info.appendChild(el('div', 'music-kind', a.compilation ? 'Compilation' : 'Album'));
    info.appendChild(el('h1', 'music-title', a.title));
    const artist = el('a', 'music-artist-link', a.artist);
    artist.href = '#';
    artist.onclick = (e) => { e.preventDefault(); showMusic(lib, 'musicartist', a.artist_id); };
    info.appendChild(artist);
    const facts = [a.year, `${a.track_count} track${a.track_count === 1 ? '' : 's'}`, formatLength(a.duration), (a.genres || []).join(', ')];
    info.appendChild(el('div', 'music-facts', facts.filter(Boolean).join(' · ')));
    info.appendChild(musicActions(
        ['play', 'Play', () => playTracks(data.tracks, 0, { lib })],
        ['shuffle', 'Shuffle', () => playTracks(shuffled(data.tracks), 0, { lib }), true],
        ['playlistAdd', 'Add to queue', () => addToQueue(data.tracks), true],
        ['add', 'Add to playlist', () => openAddToPlaylist(data.tracks), true],
        ['playlistAdd', 'Add to My Playlist', () => changePlaylist({ library: lib, album: a.id }), true],
        ['slideshow', 'Add to slideshow', () => openAddToSlideshow({ library: lib, album: a.id }, a.title), true],
        isAdminUser() && ['edit', 'Fix match', () => openMusicFix(lib, a), true]));
    if (isAdminUser() && a.match !== 'matched') {
        info.appendChild(el('div', 'music-match-note', a.match === 'tags' ? 'Names from the files\' tags'
            : a.match === 'none' ? 'Not found on MusicBrainz' : 'Not looked up on MusicBrainz yet'));
    }
    head.appendChild(info);
    const discs = new Set(data.tracks.map(t => t.disc || 1)).size > 1;
    return {
        libraryName: data.library_name,
        title: a.title,
        parts: [
            head,
            trackList(data.tracks, { lib, discs, showArtist: data.tracks.some(t => t.artist && t.artist !== a.artist), numbers: true }),
            data.more_by_artist?.length ? el('h2', 'library-section', `More by ${a.artist}`) : null,
            data.more_by_artist?.length ? albumGrid(lib, data.more_by_artist) : null,
        ],
    };
}

async function artistPage(lib, id) {
    const data = await api.music('artist', lib, { id });
    const ar = data.artist;
    const head = el('div', 'music-head');
    const cover = coverBox(ar.cover, 600, 'person');
    cover.classList.add('round');
    head.appendChild(cover);
    const info = el('div', 'music-head-info');
    info.appendChild(el('div', 'music-kind', 'Artist'));
    info.appendChild(el('h1', 'music-title', ar.name));
    info.appendChild(el('div', 'music-facts', `${ar.album_count} album${ar.album_count === 1 ? '' : 's'}`));
    if (ar.photo_credit) info.appendChild(el('div', 'music-credit', ar.photo_credit)); // Wikimedia Commons' licences want it
    info.appendChild(musicActions(['shuffle', 'Shuffle', () => shuffleFrom(lib, 'artist', ar.id)]));
    head.appendChild(info);
    return {
        libraryName: data.library_name,
        title: ar.name,
        parts: [
            head,
            el('h2', 'library-section', 'Albums'),
            albumGrid(lib, data.albums, a => [a.year, `${a.track_count} tracks`].filter(Boolean).join(' · ')),
            data.appears_on?.length ? el('h2', 'library-section', 'Appears on') : null,
            data.appears_on?.length ? trackList(data.appears_on, { lib, showAlbum: true }) : null,
        ],
    };
}

async function genrePage(lib, id) {
    const [data, genres] = await Promise.all([api.music('albums', lib, { genre: id }), api.music('genres', lib)]);
    const name = genres.genres.find(g => g.id === id)?.name || 'Genre';
    return {
        libraryName: data.library_name,
        title: name,
        parts: [
            el('h2', 'library-section', `${name} (${data.albums.length} album${data.albums.length === 1 ? '' : 's'})`),
            musicActions(['shuffle', 'Shuffle', () => shuffleFrom(lib, 'genre', id)]),
            albumGrid(lib, data.albums),
        ],
    };
}

function isAdminUser() {
    try { return !!JSON.parse(localStorage.getItem('user') || '{}').is_admin; } catch (e) { return false; }
}

// ---------------------------------------------------------------------------------------------
// Playlists: the account's own, of tracks from any music library it can open (docs/MUSIC.md). Their
// tracks are listed in order, those the account can't open now shown as missing; a drag or the ⋮'s
// Move up and Move down reorder them.

// A playlist's picture: its first albums' covers, one filling it, two side by side, three one tall and
// two stacked, four 2×2.
function playlistCover(covers, size = 300) {
    const list = (covers || []).slice(0, 4);
    if (!list.length) return coverBox('', size, 'queueMusic');
    const box = el('div', `music-cover collage collage-${list.length}`);
    list.forEach(c => {
        const img = el('img');
        img.src = coverUrl(c, list.length === 1 ? size : Math.round(size / 2) >= 300 ? 600 : 300);
        img.alt = '';
        img.loading = 'lazy';
        box.appendChild(img);
    });
    return box;
}

function playlistLine(p) {
    return [`${p.track_count} track${p.track_count === 1 ? '' : 's'}`, formatLength(p.duration)].filter(Boolean).join(' · ');
}

async function playlistsPage(lib) {
    const [data, library] = await Promise.all([api.request('/api/music/playlists'), api.music('genres', lib)]);
    const grid = el('div', 'poster-grid music-grid');
    data.playlists.forEach(p => {
        const card = musicCard('', p.name, playlistLine(p), () => showMusic(lib, 'musicplaylist', String(p.id)));
        card.replaceChild(playlistCover(p.covers), card.querySelector('.music-cover'));
        grid.appendChild(card);
    });
    return {
        libraryName: library.library_name,
        parts: [
            musicActions(['add', 'New playlist', async () => {
                const id = await newPlaylist([]);
                if (id) showMusic(lib, 'musicplaylist', String(id));
            }]),
            data.playlists.length ? grid : el('p', 'library-empty',
                'No playlists yet. Make one here, or add songs to one from an album or a song\'s ⋮.'),
        ],
    };
}

async function playlistPage(lib, id) {
    const [data, library] = await Promise.all([api.request(`/api/music/playlist?id=${encodeURIComponent(id)}`), api.music('genres', lib)]);
    const p = data.playlist;
    const tracks = data.tracks;
    const playable = () => tracks.filter(t => !t.missing);
    const save = async (body) => {
        try {
            await api.request('/api/music/playlists', { method: 'PUT', body: JSON.stringify({ id: p.id, ...body }) });
        } catch (error) {
            alert(error.message);
        }
        showMusic(lib, 'musicplaylist', id, false, true);
    };
    const keep = (order) => save({ order });
    const positions = () => tracks.map((_, i) => i);

    const head = el('div', 'music-head');
    head.appendChild(playlistCover(p.covers, 600));
    const info = el('div', 'music-head-info');
    info.appendChild(el('div', 'music-kind', 'Playlist'));
    info.appendChild(el('h1', 'music-title', p.name));
    if (p.description) info.appendChild(el('div', 'music-playlist-description', p.description));
    const missing = tracks.length - playable().length;
    info.appendChild(el('div', 'music-facts', [playlistLine(p), missing ? `${missing} missing` : ''].filter(Boolean).join(' · ')));
    info.appendChild(musicActions(
        playable().length && ['play', 'Play', () => playTracks(playable(), 0, { lib })],
        playable().length && ['shuffle', 'Shuffle', () => playTracks(shuffled(playable()), 0, { lib }), true],
        playable().length && ['playlistAdd', 'Add to queue', () => addToQueue(playable()), true],
        ['edit', 'Rename', async () => {
            const result = await playlistDialog('Rename playlist', p.name, p.description, 'Save');
            if (result) save({ name: result.name, description: result.description });
        }, true],
        ['delete', 'Delete', async () => {
            if (!confirm(`Delete the playlist "${p.name}"? The songs stay in the library.`)) return;
            try {
                await api.request(`/api/music/playlists?id=${encodeURIComponent(p.id)}`, { method: 'DELETE' });
            } catch (error) {
                alert(error.message);
                return;
            }
            showMusic(lib, 'musicplaylists');
        }, true]));
    head.appendChild(info);

    const list = trackList(tracks, {
        lib, showArtist: true, showAlbum: true,
        onPlay: (i) => {
            if (tracks[i].missing) return;
            const queue = playable();
            playTracks(queue, queue.indexOf(tracks[i]), { lib });
        },
        extraMenu: (t, i) => [
            i > 0 && ['Move up', () => { const o = positions(); [o[i - 1], o[i]] = [o[i], o[i - 1]]; keep(o); }],
            i < tracks.length - 1 && ['Move down', () => { const o = positions(); [o[i], o[i + 1]] = [o[i + 1], o[i]]; keep(o); }],
            ['Remove from playlist', () => keep(positions().filter(j => j !== i))],
        ].filter(Boolean),
    });
    // Dragging a row moves it
    let dragged = -1;
    list.querySelectorAll('.music-track').forEach((row, i) => {
        if (tracks[i].missing) {
            row.classList.add('missing');
            row.title = 'Not in a library you can open now';
            row.querySelector('.music-track-time').textContent = '';
        }
        row.draggable = true;
        row.ondragstart = (e) => { dragged = i; row.classList.add('dragging'); e.dataTransfer.effectAllowed = 'move'; };
        row.ondragend = () => row.classList.remove('dragging');
        row.ondragover = (e) => { if (dragged >= 0) { e.preventDefault(); row.classList.add('drop-target'); } };
        row.ondragleave = () => row.classList.remove('drop-target');
        row.ondrop = (e) => {
            e.preventDefault();
            row.classList.remove('drop-target');
            if (dragged < 0 || dragged === i) return;
            const o = positions();
            o.splice(i, 0, ...o.splice(dragged, 1));
            dragged = -1;
            keep(o);
        };
    });
    return {
        libraryName: library.library_name,
        title: p.name,
        parts: [head, tracks.length ? list : el('p', 'library-empty', 'No songs yet: add them from an album or a song\'s ⋮.')],
    };
}

// playlistDialog asks for a playlist's name and description: {name, description}, or null.
function playlistDialog(heading, name = '', description = '', okLabel = 'Create') {
    return new Promise(resolve => {
        const modal = el('div', 'modal active');
        modal.innerHTML = `<div class="modal-content music-playlist-dialog" role="dialog" aria-modal="true">
            <h2></h2>
            <form>
                <label>Name <input class="settings-input" name="name" maxlength="200" required></label>
                <label>Description <textarea class="settings-input" name="description" rows="2"></textarea></label>
                <div class="music-actions">
                    <button class="btn" type="submit"></button>
                    <button class="btn btn-secondary" type="button" data-cancel>Cancel</button>
                </div>
            </form>
        </div>`;
        const $ = sel => modal.querySelector(sel);
        $('h2').textContent = heading;
        $('[type=submit]').textContent = okLabel;
        $('[name=name]').value = name;
        $('[name=description]').value = description;
        const done = (value) => { modal.remove(); document.removeEventListener('keydown', onKey); resolve(value); };
        const onKey = (e) => { if (e.key === 'Escape') done(null); };
        document.addEventListener('keydown', onKey);
        $('[data-cancel]').onclick = () => done(null);
        modal.addEventListener('click', (e) => { if (e.target === modal) done(null); });
        $('form').onsubmit = (e) => {
            e.preventDefault();
            const n = $('[name=name]').value.trim();
            if (n) done({ name: n, description: $('[name=description]').value.trim() });
        };
        document.body.appendChild(modal);
        $('[name=name]').focus();
    });
}

// newPlaylist asks for a name and makes a playlist of tracks, giving its ID (null when cancelled).
async function newPlaylist(tracks) {
    const result = await playlistDialog('New playlist');
    if (!result) return null;
    try {
        const made = await api.request('/api/music/playlists', { method: 'POST',
            body: JSON.stringify({ ...result, paths: tracks.map(t => api.encodePath(t.path)) }) });
        return made.id;
    } catch (error) {
        alert(error.message);
        return null;
    }
}

// openAddToPlaylist adds tracks to a playlist picked from the account's, or to a new one.
async function openAddToPlaylist(tracks) {
    tracks = tracks.filter(t => !t.missing);
    if (!tracks.length) return;
    let data;
    try {
        data = await api.request('/api/music/playlists');
    } catch (error) {
        alert(error.message);
        return;
    }
    const modal = el('div', 'modal active');
    modal.innerHTML = `<div class="modal-content music-playlist-dialog" role="dialog" aria-modal="true" aria-label="Add to playlist">
        <span class="match-close" aria-label="Close" role="button" tabindex="0">&times;</span>
        <h2>Add to playlist</h2>
        <p class="music-track-sub"></p>
        <div class="music-playlist-picks"></div>
        <p class="music-fix-message" role="status"></p>
    </div>`;
    const $ = sel => modal.querySelector(sel);
    const close = () => { modal.remove(); document.removeEventListener('keydown', onKey); };
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    document.addEventListener('keydown', onKey);
    $('.match-close').onclick = close;
    modal.addEventListener('click', (e) => { if (e.target === modal) close(); });
    $('.music-track-sub').textContent = tracks.length === 1 ? tracks[0].title : `${tracks.length} songs`;
    const picks = $('.music-playlist-picks');
    const pick = (cover, label, line, onClick) => {
        const b = el('button', 'music-playlist-pick');
        b.type = 'button';
        b.appendChild(cover);
        const text = el('span', 'music-track-main');
        text.appendChild(el('span', 'music-track-title', label));
        if (line) text.appendChild(el('span', 'music-track-sub', line));
        b.appendChild(text);
        b.onclick = onClick;
        picks.appendChild(b);
    };
    pick(coverBox('', 300, 'add'), 'New playlist', '', async () => {
        close();
        await newPlaylist(tracks);
    });
    data.playlists.forEach(p => pick(playlistCover(p.covers), p.name, playlistLine(p), async () => {
        try {
            await api.request('/api/music/playlists', { method: 'PUT',
                body: JSON.stringify({ id: p.id, add: tracks.map(t => api.encodePath(t.path)) }) });
        } catch (error) {
            $('.music-fix-message').textContent = error.message;
            return;
        }
        close();
        if (state.view === 'musicplaylist' && state.musicId === String(p.id)) showMusic(state.libraryId, 'musicplaylist', String(p.id), false, true);
    }));
    document.body.appendChild(modal);
    picks.querySelector('button')?.focus();
}

// ---------------------------------------------------------------------------------------------
// Fix match (admins): the album's MusicBrainz match, a search, a release group's other editions, the
// Cover Art Archive's pictures, the files' own tags.

async function openMusicFix(lib, album) {
    const modal = el('div', 'modal active');
    modal.innerHTML = `<div class="modal-content music-fix" role="dialog" aria-modal="true" aria-label="Fix match">
        <span class="match-close" aria-label="Close" role="button" tabindex="0">&times;</span>
        <h2>Fix match</h2>
        <p class="music-fix-album"></p>
        <div class="music-fix-current"></div>
        <form class="music-fix-search">
            <input class="settings-input" name="album" placeholder="Album" aria-label="Album">
            <input class="settings-input" name="artist" placeholder="Artist" aria-label="Artist">
            <button class="btn" type="submit">Search MusicBrainz</button>
            <button class="btn btn-secondary music-fix-fingerprint" type="button" hidden>Match by fingerprint</button>
        </form>
        <p class="music-fix-message" role="status"></p>
        <div class="music-fix-results"></div>
        <details class="music-fix-tags"><summary>The files' tags</summary><ol></ol></details>
    </div>`;
    const $ = sel => modal.querySelector(sel);
    let changed = false;
    const close = () => {
        modal.remove();
        document.removeEventListener('keydown', onKey);
        if (changed) showMusic(lib, 'musicalbum', album.id, false, true);
    };
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    document.addEventListener('keydown', onKey);
    $('.match-close').onclick = close;
    modal.addEventListener('click', (e) => { if (e.target === modal) close(); });
    document.body.appendChild(modal);
    $('.music-fix-album').textContent = [album.title, album.artist].filter(Boolean).join(' · ');
    const message = (text) => { $('.music-fix-message').textContent = text; };

    const save = async (body, doneText) => {
        message('Saving…');
        try {
            await api.request('/api/music/match', { method: 'POST', body: JSON.stringify({ lib, id: album.id, ...body }) });
        } catch (error) {
            message(error.message);
            return;
        }
        changed = true;
        message(doneText);
        await load();
    };

    let info = null;
    const load = async () => {
        try {
            info = await api.music('match', lib, { id: album.id });
        } catch (error) {
            message(error.message);
            return;
        }
        renderCurrent();
        const tags = $('.music-fix-tags ol');
        tags.innerHTML = '';
        info.tags.forEach(t => {
            const li = el('li');
            li.appendChild(el('span', '', [t.disc > 1 ? `${t.disc}-` : '', t.track ? `${t.track}. ` : '', t.title].join('')));
            if (t.artist) li.appendChild(el('span', 'music-track-sub', ` · ${t.artist}`));
            li.appendChild(el('span', 'music-track-sub', ` · ${formatDuration(t.duration)}`));
            if (t.release_title && t.release_title !== t.title) li.appendChild(el('span', 'music-fix-paired', ` → ${t.release_title}`));
            tags.appendChild(li);
        });
    };

    const renderCurrent = () => {
        const box = $('.music-fix-current');
        box.innerHTML = '';
        const m = info.match;
        const how = { ids: 'by the MusicBrainz IDs in its tags', tags: 'by a search', fingerprint: 'by its tracks\' fingerprints', fix: 'by hand' };
        let text = 'Not looked up yet.';
        const scored = m?.source === 'tags' || m?.source === 'fingerprint';
        if (m?.state === 'matched' && m.release) text = `Matched ${how[m.source] || ''}${scored ? ` (${Math.round(m.score * 100)}%)` : ''}:`;
        else if (m?.state === 'tags') text = 'Shows the names in its files\' tags' + (m.release ? ', with the art of:' : '.');
        else if (m?.state === 'none') text = m.by_hand ? 'Set to no match.' : 'Not found on MusicBrainz.';
        box.appendChild(el('p', '', text));
        if (m?.release) box.appendChild(releaseRow(m.release, false));
        const buttons = el('div', 'music-actions');
        const button = (label, onClick) => {
            const b = el('button', 'btn btn-secondary', label);
            b.type = 'button';
            b.onclick = onClick;
            buttons.appendChild(b);
        };
        if (m?.release) button('Pick a cover', () => showCovers(m.release.id));
        if (m?.release && m.release.group_id) button('Other editions', () => showGroup(m.release.group_id));
        if (m?.state !== 'tags') button('Use the files\' tags', () => save({ action: 'tags' }, 'Its files\' tags are shown.'));
        if (m?.state !== 'none') button('No match', () => save({ action: 'none' }, 'Left unmatched.'));
        if (m?.by_hand) button('Reset to automatic', () => save({ action: 'reset' }, 'It will be looked up again shortly.'));
        box.appendChild(buttons);
    };

    // A release: its cover, names and facts, and (in results) Match.
    const releaseRow = (r, matchable) => {
        const row = el('div', 'music-fix-release');
        const cover = el('div', 'music-cover music-fix-cover no-cover');
        cover.innerHTML = placeholderIcon('album');
        if (r.cover) {
            const img = el('img');
            img.alt = '';
            img.loading = 'lazy';
            img.onload = () => { cover.classList.remove('no-cover'); cover.querySelector('.placeholder-icon')?.remove(); };
            img.onerror = () => img.remove();
            img.src = r.cover;
            cover.appendChild(img);
        }
        row.appendChild(cover);
        const text = el('div', 'music-fix-release-text');
        const title = el('a', 'music-fix-title', r.title);
        title.href = `https://musicbrainz.org/release/${r.id}`;
        title.target = '_blank';
        title.rel = 'noopener';
        text.appendChild(title);
        if (r.note) text.appendChild(el('span', 'music-track-sub', ` (${r.note})`));
        text.appendChild(el('div', '', r.artist));
        text.appendChild(el('div', 'music-track-sub', [r.date, r.country, r.label, r.formats,
            `${r.track_count} track${r.track_count === 1 ? '' : 's'}`].filter(Boolean).join(' · ')));
        row.appendChild(text);
        if (matchable) {
            if (r.score >= 0) row.appendChild(el('span', 'music-fix-score' + (r.score >= 0.75 ? ' good' : ''), `${Math.round(r.score * 100)}%`));
            const b = el('button', 'btn', 'Match');
            b.type = 'button';
            b.onclick = () => save({ action: 'release', release: r.id }, `Matched to ${r.title}.`);
            row.appendChild(b);
        }
        return row;
    };

    const showReleases = (heading, releases) => {
        const box = $('.music-fix-results');
        box.innerHTML = '';
        box.appendChild(el('h3', '', heading));
        if (!releases.length) box.appendChild(el('p', '', 'Nothing found.'));
        releases.forEach(r => box.appendChild(releaseRow(r, true)));
    };

    const search = async () => {
        message('Searching… (MusicBrainz takes a second a request)');
        $('.music-fix-results').innerHTML = '';
        try {
            const data = await api.music('match/search', lib, { id: album.id, album: $('[name=album]').value, artist: $('[name=artist]').value });
            message('');
            showReleases('Results', data.releases);
        } catch (error) {
            message(error.message);
        }
    };

    const byFingerprint = async () => {
        message('Fingerprinting its tracks and asking AcoustID… (a second or two a track)');
        $('.music-fix-results').innerHTML = '';
        try {
            const data = await api.music('match/fingerprint', lib, { id: album.id });
            message('');
            showReleases('By fingerprint', data.releases);
        } catch (error) {
            message(error.message);
        }
    };

    const showGroup = async (group) => {
        message('Loading the album\'s editions…');
        try {
            const data = await api.music('match/group', lib, { id: album.id, group });
            message('');
            showReleases('Editions of this album', data.releases);
        } catch (error) {
            message(error.message);
        }
    };

    const showCovers = async (release) => {
        message('Loading the Cover Art Archive\'s pictures…');
        const box = $('.music-fix-results');
        box.innerHTML = '';
        let data;
        try {
            data = await api.music('match/covers', lib, { id: album.id, release });
        } catch (error) {
            message(error.message);
            return;
        }
        message(data.covers.length ? '' : 'The Cover Art Archive has no pictures of this release.');
        box.appendChild(el('h3', '', 'Pick a cover'));
        const grid = el('div', 'music-fix-covers');
        data.covers.forEach(c => {
            const b = el('button', 'music-fix-cover-pick' + (c.id === info.match?.cover || (!info.match?.cover && c.front) ? ' current' : ''));
            b.type = 'button';
            b.title = (c.types || []).join(', ');
            const img = el('img');
            img.alt = b.title;
            img.loading = 'lazy';
            img.src = c.thumb;
            b.appendChild(img);
            b.appendChild(el('span', 'music-track-sub', b.title));
            b.onclick = () => save({ action: 'cover', cover: c.front ? '' : c.id }, 'Cover saved.');
            grid.appendChild(b);
        });
        box.appendChild(grid);
    };

    $('.music-fix-search').onsubmit = (e) => { e.preventDefault(); search(); };
    $('.music-fix-fingerprint').onclick = byFingerprint;
    await load();
    if (!info) return;
    $('.music-fix-fingerprint').hidden = !info.fingerprint;
    $('[name=album]').value = info.search_album || '';
    $('[name=artist]').value = info.search_artist || '';
    if (info.match?.state !== 'matched') search();
}

// A list of tracks: a click plays the list from that track. queue and offset: the list the rows belong
// to (Songs shows it a page at a time).
// onPlay, when given, plays the row at i instead; extraMenu(t, i) adds to its ⋮ ([label, action] pairs).
function trackList(tracks, { lib, discs = false, showArtist = false, showAlbum = false, numbers = false, queue = tracks, offset = 0,
    onPlay = null, extraMenu = null } = {}) {
    const list = el('ol', 'music-tracks');
    let disc = null;
    tracks.forEach((t, i) => {
        if (discs && (t.disc || 1) !== disc) {
            disc = t.disc || 1;
            list.appendChild(el('li', 'music-disc', `Disc ${disc}`));
        }
        const row = el('li', 'music-track');
        row.dataset.path = t.path;
        row.tabIndex = 0;
        row.appendChild(el('span', 'music-track-no', numbers && t.track ? String(t.track) : String(offset + i + 1)));
        const main = el('span', 'music-track-main');
        main.appendChild(el('span', 'music-track-title', t.title));
        const sub = [showArtist ? t.artist : '', showAlbum ? t.album : ''].filter(Boolean).join(' · ');
        if (sub) main.appendChild(el('span', 'music-track-sub', sub));
        row.appendChild(main);
        row.appendChild(el('span', 'music-track-format', t.format));
        row.appendChild(el('span', 'music-track-time', formatDuration(t.duration || 0)));
        const menu = el('button', 'music-track-menu');
        menu.type = 'button';
        menu.innerHTML = iconSvg('moreVert');
        menu.setAttribute('aria-label', 'More');
        menu.onclick = (e) => { e.stopPropagation(); trackMenu(menu, t, lib, extraMenu ? extraMenu(t, i) : []); };
        row.appendChild(menu);
        const play = onPlay ? () => onPlay(i) : () => playTracks(queue, offset + i, { lib });
        row.onclick = play;
        row.onkeydown = (e) => { if (e.key === 'Enter') play(); };
        list.appendChild(row);
    });
    return list;
}

// A track's ⋮: Play next, Add to queue, Add to playlist, Go to album, and the list's own (extra).
function trackMenu(anchor, t, lib, extra = []) {
    document.querySelector('.music-menu')?.remove();
    const menu = el('div', 'music-menu');
    const item = (label, action) => {
        const b = el('button', '', label);
        b.type = 'button';
        b.onclick = () => { menu.remove(); action(); };
        menu.appendChild(b);
    };
    item('Play next', () => playNext([t]));
    item('Add to queue', () => addToQueue([t]));
    item('Add to playlist…', () => openAddToPlaylist([t]));
    item(playlistLabel([t.path]), () => changePlaylist({ paths: [t.path] }, onPlaylist([t.path])));
    item('Add to slideshow…', () => openAddToSlideshow({ paths: [t.path] }, t.title));
    if (t.album_id) item('Go to album', () => showMusic(t.library_id || lib, 'musicalbum', t.album_id));
    extra.forEach(([label, action]) => item(label, action));
    document.body.appendChild(menu);
    const r = anchor.getBoundingClientRect();
    menu.style.top = `${Math.min(r.bottom + window.scrollY, window.scrollY + window.innerHeight - menu.offsetHeight - 80)}px`;
    menu.style.left = `${Math.max(8, r.right - menu.offsetWidth)}px`;
    setTimeout(() => document.addEventListener('click', () => menu.remove(), { once: true }));
}

function formatLength(seconds) {
    if (!seconds) return '';
    const m = Math.round(seconds / 60);
    return m >= 60 ? `${Math.floor(m / 60)} hr ${m % 60} min` : `${m} min`;
}

function shuffled(list) {
    const out = [...list];
    for (let i = out.length - 1; i > 0; i--) {
        const j = Math.floor(Math.random() * (i + 1));
        [out[i], out[j]] = [out[j], out[i]];
    }
    return out;
}

// Folder view: an audio file plays with the folder's audio files after it as the queue.
function playFolderAudio(item) {
    const files = state.mediaItems.filter(i => i.type === 'audio');
    // A CD image's tracks ("01 Title", no extension) come as FLAC
    const cd = f => /^CD\b/.test(f.format || '');
    // Each file's tags as the scan read them (any library's), else its name
    const tracks = files.map(f => ({ path: f.path, title: f.music?.title || (cd(f) ? f.name : f.name.replace(/\.[^.]+$/, '')),
        duration: f.duration, format: f.format, codec: cd(f) ? 'cdda' : f.music?.codec, cover: f.thumbnail_url || '',
        artist: f.music?.artist || '', album: f.music?.album || '' }));
    playTracks(tracks, Math.max(0, files.indexOf(item)), { lib: state.libraryId });
}

// ---------------------------------------------------------------------------------------------
// The player

// Two <audio> elements: one plays, the other loads the next track during the last seconds of this one,
// so the next starts as soon as this one ends.
const player = {
    queue: [],       // tracks
    unshuffled: null, // the queue before Shuffle, to go back to
    index: -1,
    repeat: 'off',   // off, all, one
    elements: [new Audio(), new Audio()],
    active: 0,
    preloaded: -1,   // the queue index the other element holds
    offset: 0,       // where in the track a transcode's time 0 is (a seek restarts it there)
    transcoded: false,
    reported: false, // this play counted (api.musicPlayed)
    lib: '',
    seeking: false,
    then: null,      // what plays after the queue: My Playlist's next video
};

function audioEl() { return player.elements[player.active]; }
function currentTrack() { return player.queue[player.index] || null; }

// The types the browser is asked about, by ffprobe's codec name. Anything else is sent as AAC.
const MUSIC_TYPES = {
    mp3: 'audio/mpeg', aac: 'audio/mp4; codecs="mp4a.40.2"', alac: 'audio/mp4; codecs="alac"', flac: 'audio/flac',
    opus: 'audio/ogg; codecs="opus"', vorbis: 'audio/ogg; codecs="vorbis"', pcm_s16le: 'audio/wav', pcm_s24le: 'audio/wav',
};

function musicQuality() {
    try { return localStorage.getItem('musicQuality') || 'original'; } catch (e) { return 'original'; }
}

// Whether t plays as it is here: its codec is one the browser plays (unknown codecs, from folder view, are tried).
function playsOriginal(t) {
    if (musicQuality() !== 'original') return false;
    if (!t.codec) return !t.failed;
    const type = MUSIC_TYPES[t.codec];
    return !!type && audioEl().canPlayType(type) !== '' && !t.failed;
}

function trackUrl(t, start = 0) {
    let url = `${API_BASE}/api/media/stream?path=${encodeURIComponent(api.encodePath(t.path))}&auto-transcode=0`;
    const q = musicQuality();
    if (t.codec === 'cdda' && q === 'original' && !t.failed && audioEl().canPlayType('audio/flac') !== '') {
        // A CD image's track has no file of its own: it comes as FLAC, seeked by restarting
        url += '&audiocodec=flac';
        if (start > 0) url += `&start=${start.toFixed(3)}`;
        return { url, transcoded: true };
    }
    if (playsOriginal(t)) return { url, transcoded: false };
    url += `&audiocodec=aac&bitrate=${q === 'original' ? '256k' : q}`;
    if (start > 0) url += `&start=${start.toFixed(3)}`;
    return { url, transcoded: true };
}

// playTracks plays tracks from index, replacing the queue.
function playTracks(tracks, index = 0, { lib = state.libraryId } = {}) {
    if (!tracks || !tracks.length) return;
    player.queue = [...tracks];
    player.unshuffled = null;
    player.then = null;
    player.lib = lib;
    renderShuffleButton();
    playIndex(index);
}

function playNext(tracks) {
    if (!player.queue.length) return playTracks(tracks);
    player.queue.splice(player.index + 1, 0, ...tracks);
    player.preloaded = -1;
    renderQueue();
}

function addToQueue(tracks) {
    if (!player.queue.length) return playTracks(tracks);
    player.queue.push(...tracks);
    renderQueue();
}

// gapless: the hand-off at a track's end, where the finishing track plays out its last milliseconds.
function playIndex(index, start = 0, gapless = false) {
    const t = player.queue[index];
    if (!t) return;
    if (typeof stopThemeMusic === 'function') stopThemeMusic();
    clearTimeout(player.handoff);
    player.handoff = null;
    player.index = index;
    player.reported = false;
    if (player.preloaded === index && start === 0) {
        if (!gapless) audioEl().pause();
        player.active = 1 - player.active; // the element that loaded it takes over
        player.transcoded = player.nextTranscoded;
        player.offset = 0;
    } else {
        const audio = audioEl();
        audio.pause();
        const { url, transcoded } = trackUrl(t, start);
        player.transcoded = transcoded;
        player.offset = transcoded ? start : 0;
        audio.src = url;
        if (!transcoded && start > 0) audio.addEventListener('loadedmetadata', () => { audio.currentTime = start; }, { once: true });
    }
    player.preloaded = -1;
    audioEl().volume = playerVolume();
    audioEl().play().catch(() => {});
    showBar();
    updateNowPlaying();
}

function next(byUser = true) {
    if (player.repeat === 'one' && !byUser) return playIndex(player.index);
    if (player.index + 1 < player.queue.length) return playIndex(player.index + 1);
    if (player.repeat === 'all' || (player.repeat === 'one' && byUser)) return playIndex(0);
    if (player.then) {
        const then = player.then;
        closePlayer();
        then();
        return;
    }
    // The end of the queue: stopped, ready to play it again
    audioEl().pause();
    if (byUser) playIndex(0);
    updateNowPlaying();
}

function previous() {
    // Back to this track's start, unless it has only just begun
    if (position() > 3 || player.index === 0) return seekTo(0);
    playIndex(player.index - 1);
}

function position() {
    return player.offset + (audioEl().currentTime || 0);
}

function trackLength() {
    const t = currentTrack();
    const d = audioEl().duration;
    return t?.duration || (isFinite(d) ? d : 0);
}

// A transcode can't seek past what has arrived: it starts again there.
function seekTo(seconds) {
    clearTimeout(player.handoff);
    player.handoff = null;
    const audio = audioEl();
    if (!player.transcoded) {
        audio.currentTime = seconds;
        return;
    }
    const local = seconds - player.offset;
    const buffered = audio.buffered;
    for (let i = 0; i < buffered.length; i++) {
        if (local >= buffered.start(i) && local <= buffered.end(i)) {
            audio.currentTime = local;
            return;
        }
    }
    const wasPaused = audio.paused;
    playIndex(player.index, seconds);
    if (wasPaused) audioEl().pause();
}

function togglePlayback() {
    const audio = audioEl();
    if (audio.paused) audio.play().catch(() => {});
    else audio.pause();
}

function toggleShuffle() {
    const t = currentTrack();
    if (player.unshuffled) {
        // Back to the order it had, at the track playing
        player.queue = player.unshuffled;
        player.unshuffled = null;
        player.index = Math.max(0, player.queue.indexOf(t));
    } else {
        player.unshuffled = [...player.queue];
        const rest = shuffled(player.queue.filter((_, i) => i !== player.index));
        player.queue = t ? [t, ...rest] : rest;
        player.index = 0;
    }
    player.preloaded = -1;
    renderShuffleButton();
    renderQueue();
}

function cycleRepeat() {
    player.repeat = { off: 'all', all: 'one', one: 'off' }[player.repeat];
    renderRepeatButton();
}

function playerVolume() {
    try { return Number(localStorage.getItem('musicVolume') ?? 1); } catch (e) { return 1; }
}

// Each element's events: only the active one's count.
player.elements.forEach((audio, n) => {
    audio.preload = 'auto';
    audio.addEventListener('timeupdate', () => {
        if (n !== player.active) return;
        updateProgress();
        const t = currentTrack();
        const at = position();
        const length = trackLength();
        // A play counts once half of it (or 4 minutes) has played
        if (t && !player.reported && length && at >= Math.min(length / 2, 240)) {
            player.reported = true;
            api.musicPlayed(t.path).then(() => { // which takes it off My Playlist
                if (playlistPaths.delete(t.path)) refreshPlaylistRow();
            }).catch(() => {});
        }
        // The next track loads in the other element during the last 20 seconds
        const following = player.repeat === 'one' ? -1 : (player.index + 1 < player.queue.length ? player.index + 1 : (player.repeat === 'all' ? 0 : -1));
        if (following >= 0 && player.preloaded !== following && length && length - at < 20) {
            const other = player.elements[1 - player.active];
            const { url, transcoded } = trackUrl(player.queue[following]);
            other.src = url;
            other.load();
            player.preloaded = following;
            player.nextTranscoded = transcoded;
        }
        // Gapless: 'ended' comes up to 250 ms late, so the next track starts by a timer set in the last
        // second, from the element's own end where it knows it (an original), else the track's length
        const other = player.elements[1 - player.active];
        const end = isFinite(audio.duration) ? player.offset + audio.duration : length;
        const left = end - at;
        if (following >= 0 && player.preloaded === following && !player.handoff && !audio.paused && left < 1 && other.readyState >= 3) {
            const from = player.index;
            player.handoff = setTimeout(() => {
                player.handoff = null;
                if (player.index === from && !audioEl().paused) playIndex(following, 0, true);
            }, Math.max(0, left * 1000)); // measured in Chromium: about 30 ms before the end
        }
    });
    audio.addEventListener('ended', () => { if (n === player.active) next(false); });
    audio.addEventListener('play', () => { if (n === player.active) updatePlayButton(); });
    audio.addEventListener('pause', () => {
        if (n !== player.active) return;
        clearTimeout(player.handoff);
        player.handoff = null;
        updatePlayButton();
    });
    audio.addEventListener('error', () => {
        if (n !== player.active || !audio.src) return;
        const t = currentTrack();
        if (!t) return;
        if (!player.transcoded && musicQuality() === 'original') {
            t.failed = true; // the browser can't play it after all: the server converts it
            playIndex(player.index, position());
            return;
        }
        showBarMessage(`Can't play ${t.title}`);
        setTimeout(() => next(false), 1500);
    });
});

// The video player and the Guide take over: music pauses
['video-player', 'guide-video'].forEach(id => document.getElementById(id)?.addEventListener('play', () => audioEl().pause()));

// ---------------------------------------------------------------------------------------------
// The bar and the queue

const bar = document.getElementById('music-bar');
const queuePanel = document.getElementById('music-queue');
const lyricsPanel = document.getElementById('music-lyrics');

function barButton(icon, label, onClick, cls = '') {
    const b = el('button', 'music-bar-btn ' + cls);
    b.type = 'button';
    b.innerHTML = iconSvg(icon);
    b.setAttribute('aria-label', label);
    b.title = label;
    b.onclick = onClick;
    return b;
}

function buildBar() {
    bar.innerHTML = '';
    const now = el('div', 'music-now');
    now.appendChild(el('div', 'music-cover music-bar-cover'));
    const text = el('div', 'music-now-text');
    text.appendChild(el('div', 'music-now-title'));
    text.appendChild(el('div', 'music-now-artist'));
    now.appendChild(text);
    now.onclick = () => {
        const t = currentTrack();
        if (t?.album_id) showMusic(player.lib, 'musicalbum', t.album_id);
    };
    const controls = el('div', 'music-controls');
    controls.append(
        barButton('shuffle', 'Shuffle', toggleShuffle, 'music-shuffle'),
        barButton('skipPrevious', 'Previous', previous),
        barButton('play', 'Play', togglePlayback, 'music-play'),
        barButton('skipNext', 'Next', () => next(true)),
        barButton('repeat', 'Repeat', cycleRepeat, 'music-repeat'));
    const seek = el('div', 'music-seek');
    const range = el('input', 'music-seek-range');
    Object.assign(range, { type: 'range', min: 0, max: 1000, value: 0 });
    range.setAttribute('aria-label', 'Position');
    range.oninput = () => { player.seeking = true; seek.querySelector('.music-time').textContent = formatDuration(range.value / 1000 * trackLength()); };
    range.onchange = () => { player.seeking = false; seekTo(range.value / 1000 * trackLength()); };
    seek.append(el('span', 'music-time', '0:00'), range, el('span', 'music-length', '0:00'));
    const center = el('div', 'music-center');
    center.append(controls, seek);
    const side = el('div', 'music-side');
    const volume = el('input', 'music-volume');
    Object.assign(volume, { type: 'range', min: 0, max: 1, step: 0.01, value: playerVolume() });
    volume.setAttribute('aria-label', 'Volume');
    volume.oninput = () => {
        player.elements.forEach(a => { a.volume = Number(volume.value); });
        try { localStorage.setItem('musicVolume', volume.value); } catch (e) { /* not kept */ }
    };
    side.append(barButton('lyrics', 'Lyrics', toggleLyrics, 'music-lyrics-btn'), barButton('queueMusic', 'Queue', toggleQueue, 'music-queue-btn'), volume,
        barButton('close', 'Stop and close', closePlayer));
    bar.append(now, center, side);
    renderShuffleButton();
    renderRepeatButton();
}

function showBar() {
    if (!bar.childElementCount) buildBar();
    bar.hidden = false;
    document.body.classList.add('has-music-bar');
}

function closePlayer() {
    player.elements.forEach(a => { a.pause(); a.removeAttribute('src'); a.load(); });
    player.queue = [];
    player.index = -1;
    player.then = null;
    player.preloaded = -1;
    bar.hidden = true;
    queuePanel.hidden = true;
    lyricsPanel.hidden = true;
    document.body.classList.remove('has-music-bar');
    if ('mediaSession' in navigator) navigator.mediaSession.metadata = null;
    markPlayingTrack();
}

function showBarMessage(text) {
    const title = bar.querySelector('.music-now-artist');
    if (title) title.textContent = text;
}

function updatePlayButton() {
    const b = bar.querySelector('.music-play');
    if (!b) return;
    const playing = !audioEl().paused;
    b.innerHTML = iconSvg(playing ? 'pause' : 'play');
    b.setAttribute('aria-label', playing ? 'Pause' : 'Play');
    b.title = playing ? 'Pause' : 'Play';
    if ('mediaSession' in navigator) navigator.mediaSession.playbackState = playing ? 'playing' : 'paused';
}

function renderShuffleButton() {
    bar.querySelector('.music-shuffle')?.classList.toggle('on', !!player.unshuffled);
}

function renderRepeatButton() {
    const b = bar.querySelector('.music-repeat');
    if (!b) return;
    b.innerHTML = iconSvg(player.repeat === 'one' ? 'repeatOne' : 'repeat');
    b.classList.toggle('on', player.repeat !== 'off');
    b.title = { off: 'Repeat', all: 'Repeat all', one: 'Repeat one' }[player.repeat];
}

function updateProgress() {
    if (player.seeking) return;
    const length = trackLength();
    const at = position();
    const range = bar.querySelector('.music-seek-range');
    if (!range) return;
    range.value = length ? Math.round(at / length * 1000) : 0;
    bar.querySelector('.music-time').textContent = formatDuration(at);
    bar.querySelector('.music-length').textContent = formatDuration(length);
    followLyrics(at);
    if ('mediaSession' in navigator && length && navigator.mediaSession.setPositionState) {
        try { navigator.mediaSession.setPositionState({ duration: length, position: Math.min(at, length), playbackRate: 1 }); } catch (e) { /* ignored */ }
    }
}

function updateNowPlaying() {
    const t = currentTrack();
    if (!t) return;
    const cover = bar.querySelector('.music-bar-cover');
    cover.innerHTML = '';
    cover.classList.toggle('no-cover', !t.cover);
    if (t.cover) {
        const img = el('img');
        img.src = coverUrl(t.cover, 300);
        img.alt = '';
        cover.appendChild(img);
    } else {
        cover.innerHTML = placeholderIcon('musicNote');
    }
    bar.querySelector('.music-now-title').textContent = t.title;
    bar.querySelector('.music-now-artist').textContent = [t.artist, t.album].filter(Boolean).join(' · ');
    document.title = `${t.title}${t.artist ? ' · ' + t.artist : ''}`;
    updatePlayButton();
    updateProgress();
    renderQueue();
    loadLyrics();
    markPlayingTrack();
    if ('mediaSession' in navigator) {
        navigator.mediaSession.metadata = new MediaMetadata({
            title: t.title, artist: t.artist || '', album: t.album || '',
            artwork: t.cover ? [300, 600].map(size => ({ src: coverUrl(t.cover, size), sizes: `${size}x${size}`, type: 'image/jpeg' })) : [],
        });
    }
}

// The rows of the track playing, wherever they're shown, are marked.
function markPlayingTrack() {
    const path = currentTrack()?.path;
    document.querySelectorAll('.music-track.playing').forEach(r => r.classList.remove('playing'));
    if (!path) return;
    document.querySelectorAll('.music-track').forEach(r => { if (r.dataset.path === path) r.classList.add('playing'); });
}

function toggleQueue() {
    queuePanel.hidden = !queuePanel.hidden;
    if (!queuePanel.hidden && !lyricsPanel.hidden) toggleLyrics();
    bar.querySelector('.music-queue-btn')?.classList.toggle('on', !queuePanel.hidden);
    renderQueue();
}

// ---------------------------------------------------------------------------------------------
// Lyrics (GET /api/music/lyrics), in a panel where the queue's is: timed lines follow the song (a click jumps
// to one), plain ones scroll by hand.

const lyrics = { path: null, data: null, error: null, line: -1, scrolledAt: 0 };

function toggleLyrics() {
    lyricsPanel.hidden = !lyricsPanel.hidden;
    if (!lyricsPanel.hidden && !queuePanel.hidden) toggleQueue();
    bar.querySelector('.music-lyrics-btn')?.classList.toggle('on', !lyricsPanel.hidden);
    loadLyrics();
}

// A scroll by hand holds the following for a few seconds
['wheel', 'touchmove', 'keydown'].forEach(e => lyricsPanel.addEventListener(e, () => { lyrics.scrolledAt = Date.now(); }, { passive: true }));

async function loadLyrics() {
    const t = currentTrack();
    if (lyricsPanel.hidden || !t) return;
    if (lyrics.path === t.path) return renderLyrics();
    Object.assign(lyrics, { path: t.path, data: null, error: null, line: -1 });
    renderLyrics();
    try {
        const data = await api.musicLyrics(t.path);
        if (lyrics.path === t.path) lyrics.data = data || {};
    } catch (e) {
        if (lyrics.path === t.path) lyrics.error = e.message;
    }
    if (lyrics.path === t.path) renderLyrics();
}

function renderLyrics() {
    const t = currentTrack();
    lyricsPanel.innerHTML = '';
    lyrics.line = -1;
    const head = el('div', 'music-queue-head');
    const title = el('div');
    title.appendChild(el('h2', '', 'Lyrics'));
    if (t) title.appendChild(el('div', 'music-track-sub', [t.title, t.artist].filter(Boolean).join(' · ')));
    head.appendChild(title);
    lyricsPanel.appendChild(head);
    const d = lyrics.data;
    if (lyrics.error) {
        lyricsPanel.appendChild(el('p', 'music-lyrics-note', `Couldn't load the lyrics: ${lyrics.error}`));
    } else if (!d) {
        lyricsPanel.appendChild(el('p', 'music-lyrics-note', 'Loading…'));
    } else if (d.lines?.length) {
        const list = el('ol', 'music-lyrics-lines');
        d.lines.forEach(line => {
            const row = el('li', 'music-lyric', line.text || '♪');
            row.onclick = () => seekTo(line.at);
            list.appendChild(row);
        });
        lyricsPanel.appendChild(list);
        followLyrics(position());
    } else if (d.plain) {
        lyricsPanel.appendChild(el('div', 'music-lyrics-plain', d.plain));
    } else {
        lyricsPanel.appendChild(el('p', 'music-lyrics-note', d.instrumental ? 'Instrumental' : 'No lyrics for this song'));
    }
    if (d?.source === 'lrclib') lyricsPanel.appendChild(el('p', 'music-lyrics-source', 'Lyrics from LRCLIB'));
}

// Marks the timed line being sung and keeps it in view.
function followLyrics(at) {
    const lines = lyrics.data?.lines;
    if (lyricsPanel.hidden || !lines?.length || lyrics.path !== currentTrack()?.path) return;
    let i = -1;
    while (i + 1 < lines.length && lines[i + 1].at <= at + 0.2) i++;
    if (i === lyrics.line) return;
    lyrics.line = i;
    const rows = lyricsPanel.querySelectorAll('.music-lyric');
    rows.forEach((r, n) => { r.classList.toggle('current', n === i); r.classList.toggle('past', n < i); });
    if (i >= 0 && Date.now() - lyrics.scrolledAt > 4000) rows[i].scrollIntoView({ block: 'center', behavior: 'smooth' });
}

function renderQueue() {
    if (queuePanel.hidden) return;
    queuePanel.innerHTML = '';
    const head = el('div', 'music-queue-head');
    head.appendChild(el('h2', '', 'Queue'));
    const clear = el('button', 'btn btn-secondary', 'Clear upcoming');
    clear.type = 'button';
    clear.onclick = () => { player.queue.splice(player.index + 1); player.preloaded = -1; renderQueue(); };
    head.appendChild(clear);
    queuePanel.appendChild(head);
    const list = el('ol', 'music-queue-list');
    player.queue.forEach((t, i) => {
        const row = el('li', 'music-queue-item' + (i === player.index ? ' current' : '') + (i < player.index ? ' played' : ''));
        const text = el('span', 'music-queue-text');
        text.appendChild(el('span', 'music-track-title', t.title));
        if (t.artist) text.appendChild(el('span', 'music-track-sub', t.artist));
        row.appendChild(text);
        row.appendChild(el('span', 'music-track-time', formatDuration(t.duration || 0)));
        row.onclick = () => playIndex(i);
        if (i !== player.index) {
            const remove = el('button', 'music-track-menu');
            remove.type = 'button';
            remove.innerHTML = iconSvg('close');
            remove.setAttribute('aria-label', 'Remove from the queue');
            remove.onclick = (e) => {
                e.stopPropagation();
                player.queue.splice(i, 1);
                if (i < player.index) player.index--;
                player.preloaded = -1;
                renderQueue();
            };
            row.appendChild(remove);
        }
        list.appendChild(row);
    });
    queuePanel.appendChild(list);
    list.querySelector('.current')?.scrollIntoView({ block: 'nearest' });
}

// The keyboard's media keys and the system's media controls
if ('mediaSession' in navigator) {
    const actions = {
        play: () => audioEl().play().catch(() => {}),
        pause: () => audioEl().pause(),
        previoustrack: previous,
        nexttrack: () => next(true),
        seekto: (d) => seekTo(d.seekTime),
    };
    Object.entries(actions).forEach(([action, handler]) => {
        try { navigator.mediaSession.setActionHandler(action, handler); } catch (e) { /* not supported */ }
    });
}

// Settings › My Account › Playback: Music stream quality (this browser's)
(function setupMusicSettings() {
    const select = document.getElementById('music-quality');
    if (!select) return;
    select.value = musicQuality();
    select.onchange = () => {
        try { localStorage.setItem('musicQuality', select.value); } catch (e) { /* not kept */ }
    };
})();

})();
