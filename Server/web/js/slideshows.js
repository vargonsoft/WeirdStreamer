// Slideshows: the account's own named lists of photos, videos and songs, on a page of their own that a
// tile after the Guide's opens, each played as a whole. Items are added from the same menus as My Playlist's, and from photos'; the Edit
// window puts them in order and gives a photo a time of its own (0, shown empty: the server's default). Playing
// one shows each item in turn over the page: a photo for its time, a video or song to its end. Left and Right (a
// swipe on a touch screen) go to the previous or next item; nothing skips within a video, no progress is saved,
// and nothing leaves the list. Loaded after playlist.js, using its helpers and app.js's.

function pictureUrl(path) {
    return path.startsWith('/api/music/cover') ? `${API_BASE}${path}&size=300` : api.getThumbnailUrl(path);
}

function slideshowItemTitle(item) {
    return item.type === 'image' ? { title: item.name, subtitle: 'Photo' } : playlistItemTitle(item);
}

// ---------------------------------------------------------------------------------------------
// Adding

// A button that adds a target (changePlaylist's) to a slideshow. targets: several, as [label, target], asks which.
function createSlideshowButton(target, name, className, targets = null) {
    const btn = el('button', className);
    btn.type = 'button';
    btn.title = 'Add to slideshow';
    btn.setAttribute('aria-label', `Add to slideshow: ${name}`);
    btn.innerHTML = iconSvg('slideshow') + (targets ? '<span>Add to slideshow</span>' : '');
    btn.onclick = (e) => {
        e.stopPropagation();
        if (targets) showCardMenu('Add to slideshow', targets.map(([label, t]) => ['slideshow', label, () => openAddToSlideshow(t, label, name)]));
        else openAddToSlideshow(target, name);
    };
    return btn;
}

// Asks which slideshow a target goes to, or a new one's name: at first a folder's, show's or album's own (suggested).
async function openAddToSlideshow(target, name, suggested = target.paths ? '' : name) {
    let data;
    try {
        data = await api.slideshows();
    } catch (error) {
        toast(`The slideshows couldn't be loaded: ${error.message}`);
        return;
    }
    const modal = el('div', 'modal active');
    modal.innerHTML = `<div class="modal-content music-playlist-dialog" role="dialog" aria-modal="true" aria-label="Add to slideshow">
        <span class="match-close" aria-label="Close" role="button" tabindex="0">&times;</span>
        <h2>Add to slideshow</h2>
        <p class="music-track-sub"></p>
        <form class="slideshow-new"><label>New slideshow <input class="settings-input" name="name" maxlength="200" placeholder="Name" autocomplete="off"></label>
            <button type="submit" class="btn">Create</button></form>
        <div class="music-playlist-picks"></div>
        <p class="music-fix-message" role="status"></p>
    </div>`;
    const $ = sel => modal.querySelector(sel);
    const close = () => { modal.remove(); document.removeEventListener('keydown', onKey); };
    const onKey = (e) => { if (e.key === 'Escape') close(); };
    document.addEventListener('keydown', onKey);
    $('.match-close').onclick = close;
    $('.match-close').onkeydown = (e) => { if (e.key === 'Enter') close(); };
    modal.addEventListener('click', (e) => { if (e.target === modal) close(); });
    $('.music-track-sub').textContent = `Adding: ${name}`;
    $('[name=name]').value = suggested;
    const add = async (to) => {
        modal.querySelectorAll('button').forEach(b => { b.disabled = true; });
        try {
            const r = await api.addToSlideshow(to, target);
            close();
            toast(r.added === 0 ? `Already in ${r.name}` : r.added === 1 ? `Added to ${r.name}` : `Added ${r.added} items to ${r.name}`);
            refreshSlideshows();
        } catch (error) {
            $('.music-fix-message').textContent = error.message;
            modal.querySelectorAll('button').forEach(b => { b.disabled = false; });
        }
    };
    $('form').onsubmit = (e) => {
        e.preventDefault();
        const text = $('[name=name]').value.trim();
        if (text) add({ name: text });
    };
    data.slideshows.forEach(s => {
        const b = el('button', 'music-playlist-pick');
        b.type = 'button';
        const cover = slideshowCollage(s);
        cover.classList.add('slideshow-pick-cover');
        const text = el('span', 'music-track-main');
        text.append(el('span', 'music-track-title', s.name), el('span', 'music-track-sub', itemCount(s.count)));
        b.append(cover, text);
        b.onclick = () => add({ id: s.id });
        $('.music-playlist-picks').appendChild(b);
    });
    document.body.appendChild(modal);
    (modal.querySelector('.music-playlist-pick') || $('[name=name]')).focus();
}

function itemCount(n) {
    return n === 1 ? '1 item' : `${n} items`;
}

// ---------------------------------------------------------------------------------------------
// The page of them

// Its first four items' pictures: one fills it, two side by side, three one tall and two stacked, four 2×2.
function slideshowCollage(s) {
    const pictures = s.pictures || [];
    const box = el('div', `continue-thumb slideshow-collage of-${pictures.length}`);
    if (!pictures.length) box.innerHTML = placeholderIcon('slideshow');
    pictures.forEach(p => {
        const img = document.createElement('img');
        img.src = pictureUrl(p);
        img.alt = '';
        img.loading = 'lazy';
        box.appendChild(img);
    });
    return box;
}

// The home screen's Slideshows tile, after the Guide's: opens the page of them.
function createSlideshowsTile() {
    const div = el('div', 'media-item directory-item guide-tile');
    div.onclick = () => showSlideshows();
    const thumbnail = el('div', 'media-thumbnail folder-thumbnail');
    thumbnail.innerHTML = placeholderIcon('slideshow');
    div.append(thumbnail, el('div', 'media-name', 'Slideshows'));
    return div;
}

const slideshowsScreen = document.getElementById('slideshows-screen');
document.getElementById('close-slideshows-btn').onclick = () => closeScreen('slideshows');

async function showSlideshows(pushHistory = true) {
    if (pushHistory) pushScreenHistory('slideshows');
    mainScreen.classList.remove('active');
    slideshowsScreen.classList.add('active');
    window.scrollTo(0, 0);
    await refreshSlideshows();
}

function hideSlideshows() {
    slideshowsScreen.classList.remove('active');
    mainScreen.classList.add('active');
}

// The page's cards, when it's open.
async function refreshSlideshows() {
    if (!slideshowsScreen.classList.contains('active')) return;
    const grid = slideshowsScreen.querySelector('.slideshows-grid');
    let data;
    try {
        data = await api.slideshows();
    } catch (error) {
        grid.replaceChildren(el('p', 'slideshows-empty', `The slideshows couldn't be loaded: ${error.message}`));
        return;
    }
    grid.replaceChildren(...(data.slideshows.length ? data.slideshows.map(createSlideshowCard)
        : [el('p', 'slideshows-empty', 'No slideshows yet. Add photos, videos, songs and folders to one from their menus (right-click).')]));
}

function createSlideshowCard(s) {
    const card = el('div', 'continue-card');
    card.tabIndex = 0;
    const thumb = slideshowCollage(s);
    const menu = () => showCardMenu(s.name, [
        ['play', 'Play', () => playSlideshow(s.id)],
        ['edit', 'Edit', () => openSlideshowEditor(s.id)],
        ['delete', 'Delete', () => deleteSlideshow(s)],
    ]);
    const more = el('button', 'card-action continue-more');
    more.type = 'button';
    more.title = 'More';
    more.setAttribute('aria-label', 'More');
    more.innerHTML = iconSvg('moreVert');
    more.onclick = (e) => { e.stopPropagation(); menu(); };
    thumb.appendChild(more);
    card.oncontextmenu = (e) => { e.preventDefault(); menu(); };
    card.append(thumb, el('div', 'continue-title', s.name), el('div', 'continue-subtitle', itemCount(s.count)));
    card.onclick = () => playSlideshow(s.id);
    card.onkeydown = (e) => {
        if (e.target !== card) return;
        if (e.key === 'Enter') playSlideshow(s.id);
        else if (e.key === 'ContextMenu' || (e.key === 'F10' && e.shiftKey)) { e.preventDefault(); menu(); }
    };
    return card;
}

async function deleteSlideshow(s) {
    if (!confirm(`Delete the slideshow "${s.name}"? Its photos, videos and songs stay in their libraries.`)) return;
    try {
        await api.deleteSlideshow(s.id);
    } catch (error) {
        toast(`${s.name} couldn't be deleted: ${error.message}`);
    }
    refreshSlideshows();
}

// ---------------------------------------------------------------------------------------------
// The Edit window

async function openSlideshowEditor(id) {
    let data;
    try {
        data = await api.slideshow(id);
    } catch (error) {
        toast(`The slideshow couldn't be loaded: ${error.message}`);
        return;
    }
    let name = data.name;
    const seconds = new Map(data.items.map(i => [i.path, i.seconds]));
    const editor = openEntriesEditor({
        title: name,
        items: data.items,
        itemTitle: slideshowItemTitle,
        count: n => n === 0 ? 'Nothing in it. Add photos, videos and songs from their menus.'
            : `${itemCount(n)}, shown in this order. A photo without a time is shown for ${data.default_seconds} seconds.`,
        clearText: `Remove everything from ${name}?`,
        save: paths => api.changeSlideshow({ id, items: paths.map(path => ({ path, seconds: seconds.get(path) || 0 })) }),
        failed: error => toast(`${name} couldn't be saved: ${error.message}`),
        closed: refreshSlideshows,
        extra: (item, changed) => {
            if (item.type !== 'image') return null;
            const label = el('label', 'slideshow-seconds');
            const input = el('input', 'settings-input');
            input.type = 'number';
            input.min = 1;
            input.max = 3600;
            input.placeholder = data.default_seconds;
            input.value = item.seconds || '';
            input.setAttribute('aria-label', `Seconds for ${item.name}`);
            input.onchange = () => {
                const n = Math.min(Math.max(Math.round(Number(input.value)) || 0, 0), 3600);
                input.value = n || '';
                seconds.set(item.path, n);
                changed();
            };
            label.append(input, el('span', '', 's'));
            return label;
        },
    });
    // Its name, changed in place
    const head = editor.querySelector('h2');
    const input = el('input', 'settings-input slideshow-name');
    input.value = name;
    input.maxLength = 200;
    input.setAttribute('aria-label', 'Name');
    head.replaceWith(input);
    input.onchange = async () => {
        const text = input.value.trim();
        if (!text) { input.value = name; return; }
        try {
            await api.changeSlideshow({ id, name: text });
            name = text;
        } catch (error) {
            toast(`The name couldn't be saved: ${error.message}`);
        }
    };
}

// ---------------------------------------------------------------------------------------------
// Playing

const SLIDESHOW_CONTROLS_MS = 3000;

async function playSlideshow(id) {
    let data;
    try {
        data = await api.slideshow(id);
    } catch (error) {
        toast(`The slideshow couldn't be loaded: ${error.message}`);
        return;
    }
    if (!data.items.length) {
        toast(`${data.name} has nothing in it`);
        return;
    }
    stopThemeMusic(400);
    window.pauseMusicPlayer?.();
    const { items, default_seconds: usual } = data;
    const box = el('div', 'slideshow');
    box.tabIndex = -1;
    box.setAttribute('role', 'dialog');
    box.setAttribute('aria-modal', 'true');
    box.setAttribute('aria-label', data.name);
    box.innerHTML = `<div class="slideshow-stage"></div>
        <div class="slideshow-bar slideshow-top"><span class="slideshow-title"></span><span class="slideshow-count"></span>
            <button type="button" data-do="fullscreen"></button><button type="button" data-do="close"></button></div>
        <div class="slideshow-bar slideshow-bottom"><button type="button" data-do="previous"></button>
            <button type="button" data-do="pause"></button><button type="button" data-do="next"></button></div>`;
    const $ = sel => box.querySelector(sel);
    const button = (what, icon, text) => {
        const b = $(`[data-do=${what}]`);
        b.innerHTML = iconSvg(icon);
        b.title = text;
        b.setAttribute('aria-label', text);
        return b;
    };
    const stage = $('.slideshow-stage');
    let at = -1, paused = false, showing = 0, failures = 0, closed = false;
    let media = null; // the video or song playing
    let timer = null, due = 0, left = 0; // a photo's time: when it ends, or what's left while paused

    const stopTimer = () => { clearTimeout(timer); timer = null; };
    const runTimer = (ms) => {
        stopTimer();
        left = ms;
        if (paused) return;
        due = Date.now() + ms;
        timer = setTimeout(() => go(at + 1), ms);
    };
    const dropMedia = () => {
        if (!media) return;
        const m = media;
        media = null;
        m.onended = m.onerror = m.onplaying = null;
        m.pause();
        m.removeAttribute('src');
        m.load(); // ends its request
    };
    // The screen stays on (photos alone wouldn't keep it so); the browser lets go of it when the page is hidden
    let awake = null;
    const keepAwake = () => {
        if (closed || document.hidden) return;
        navigator.wakeLock?.request('screen').then(lock => { if (closed) lock.release(); else awake = lock; }).catch(() => {});
    };
    document.addEventListener('visibilitychange', keepAwake);
    keepAwake();
    const showControls = () => {
        box.classList.add('controls');
        clearTimeout(box.hide);
        if (!paused) box.hide = setTimeout(() => box.classList.remove('controls'), SLIDESHOW_CONTROLS_MS);
    };
    const setPaused = (on) => {
        if (paused === on) return;
        box.toggleAttribute('data-paused', on);
        paused = on;
        button('pause', on ? 'play' : 'pause', on ? 'Play (Space)' : 'Pause (Space)');
        if (media) { if (on) media.pause(); else media.play().catch(() => {}); }
        else if (on) { stopTimer(); left = Math.max(due - Date.now(), 0); }
        else if (left) runTimer(left);
        showControls();
    };
    const close = () => {
        if (closed) return;
        closed = true;
        showing++;
        stopTimer();
        clearTimeout(box.hide);
        dropMedia();
        document.removeEventListener('visibilitychange', keepAwake);
        awake?.release().catch(() => {});
        document.removeEventListener('keydown', onKey, true);
        if (document.fullscreenElement === box) document.exitFullscreen().catch(() => {});
        box.remove();
        refreshSlideshows(); // an item gone meanwhile
    };
    // An item that can't be shown is passed over; when none can, the slideshow closes.
    const failed = (request, step) => {
        if (request !== showing) return;
        if (++failures >= items.length) {
            toast(`Nothing in ${data.name} can be shown`);
            close();
            return;
        }
        go(at + step, step);
    };
    // The previous picture stays up until the next one is there.
    const put = (node) => {
        stage.querySelectorAll('.shown').forEach(old => {
            old.classList.remove('shown');
            setTimeout(() => old.remove(), 450);
        });
        stage.appendChild(node);
        node.offsetWidth; // so it fades in from nothing
        node.classList.add('shown');
        failures = 0;
    };
    const photoUrl = (item) => api.getStreamUrl(item.path);
    const showPhoto = (item, request, step) => {
        const img = new Image();
        img.alt = item.name;
        img.className = 'slideshow-item';
        img.onload = () => {
            if (request !== showing) return;
            put(img);
            runTimer((item.seconds || usual) * 1000);
        };
        img.onerror = () => failed(request, step);
        img.src = photoUrl(item);
    };
    const playMedia = (m, request, urls, step) => {
        let next = 0;
        const load = () => {
            if (request !== showing) return;
            if (next >= urls.length) { failed(request, step); return; }
            m.src = urls[next++];
            if (!paused) m.play().catch(() => {});
        };
        media = m;
        m.onended = () => { if (request === showing) go(at + 1); };
        m.onerror = () => { if (m.getAttribute('src')) load(); };
        load();
    };
    const showVideo = async (item, request, step) => {
        const urls = [];
        const converted = '&audiocodec=aac&channels=2';
        if (!isDiscImage(item)) {
            const codecs = await api.getCodecs(item.path).catch(error => (error.unreadable ? false : null));
            if (request !== showing) return;
            if (codecs === false) { failed(request, step); return; }
            const track = codecs ? defaultAudioTrack(codecs) : null;
            if (codecs && !originalProblem(codecs) && (!track || browserPlaysAudio(track))) urls.push(api.getStreamUrl(item.path));
            if (browserVideo(codecs)) urls.push(api.getStreamUrl(item.path, 'audio') + converted);
        }
        urls.push(api.getStreamUrl(item.path, true) + converted);
        const v = el('video', 'slideshow-item');
        v.playsInline = true;
        v.onplaying = v.onloadeddata = () => { if (request === showing && !v.classList.contains('shown')) put(v); };
        playMedia(v, request, urls, step);
    };
    const showSong = (item, request, step) => {
        const t = item.track;
        const card = el('div', 'slideshow-item slideshow-song');
        if (t.cover) {
            const img = document.createElement('img');
            img.src = t.cover.startsWith('/api/music/cover') ? `${API_BASE}${t.cover}&size=600` : api.getThumbnailUrl(t.cover);
            img.alt = '';
            card.appendChild(img);
        } else {
            card.innerHTML = placeholderIcon('musicNote');
        }
        card.append(el('div', 'slideshow-song-title', t.title), el('div', 'slideshow-song-line', [t.artist, t.album].filter(Boolean).join(' · ')));
        put(card);
        playMedia(new Audio(), request, [window.musicTrackUrl(t).url, window.musicTrackUrl({ ...t, failed: true }).url], step);
    };
    // step: which way a failed item is passed over
    const go = (to, step = 1) => {
        if (closed) return;
        if (to >= items.length) { close(); return; }
        const request = ++showing;
        at = Math.max(to, 0);
        if (to < 0) step = 1;
        stopTimer();
        left = 0;
        dropMedia();
        const item = items[at];
        $('.slideshow-title').textContent = slideshowItemTitle(item).title;
        $('.slideshow-count').textContent = `${at + 1} of ${items.length}`;
        if (item.type === 'image') showPhoto(item, request, step);
        else if (item.track) showSong(item, request, step);
        else showVideo(item, request, step);
        const after = items[at + 1];
        if (after && after.type === 'image') new Image().src = photoUrl(after); // ready when its turn comes
    };
    const move = (by) => { failures = 0; go(at + by, by); showControls(); };
    const fullscreen = () => {
        if (document.fullscreenElement) document.exitFullscreen().catch(() => {});
        else box.requestFullscreen?.().catch(() => {});
    };
    const onKey = (e) => {
        if (e.ctrlKey || e.metaKey || e.altKey) return;
        const key = e.key.toLowerCase();
        const pressed = e.target instanceof Element && e.target.closest('.slideshow button');
        if (key === 'escape') close();
        else if (key === 'arrowleft') move(-1);
        else if (key === 'arrowright') move(1);
        else if ((key === ' ' || key === 'k') && !pressed) setPaused(!paused);
        else if (key === 'f') fullscreen();
        else { if (key === 'tab') showControls(); e.stopPropagation(); return; }
        e.preventDefault();
        e.stopPropagation(); // the page's own keys stay out of it
    };
    document.addEventListener('keydown', onKey, true);
    button('previous', 'skipPrevious', 'Previous (←)').onclick = () => move(-1);
    button('next', 'skipNext', 'Next (→)').onclick = () => move(1);
    button('pause', 'pause', 'Pause (Space)').onclick = () => setPaused(!paused);
    button('close', 'close', 'Close (Esc)').onclick = close;
    const full = button('fullscreen', 'fullscreen', 'Fullscreen (F)');
    full.onclick = fullscreen;
    box.addEventListener('fullscreenchange', () => button('fullscreen', document.fullscreenElement ? 'fullscreenExit' : 'fullscreen', 'Fullscreen (F)'));
    box.addEventListener('mousemove', showControls);
    // A swipe goes to the previous or next item, a tap or click pauses.
    let from = null;
    stage.addEventListener('pointerdown', (e) => { from = { x: e.clientX, y: e.clientY }; });
    stage.addEventListener('pointerup', (e) => {
        if (!from) return;
        const dx = e.clientX - from.x, dy = e.clientY - from.y;
        from = null;
        if (Math.abs(dx) > 50 && Math.abs(dx) > Math.abs(dy)) move(dx < 0 ? 1 : -1);
        else if (Math.abs(dx) < 10 && Math.abs(dy) < 10) setPaused(!paused);
    });
    stage.addEventListener('pointercancel', () => { from = null; });
    document.body.appendChild(box);
    box.focus();
    showControls();
    go(0);
}
