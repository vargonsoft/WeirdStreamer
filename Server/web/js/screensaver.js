// The screensaver (the same on the TV and phones: Screensaver.kt, Screensaver.swift): after the minutes this browser's
// Settings say without a key, click or move of the mouse, and with nothing playing, pictures of the server's libraries
// drift over the page, each with its title and year. What ends it does nothing else. The server gives the pictures
// (GET /api/screensaver), from the libraries an admin lets it show and this browser doesn't leave out; with none
// there's no screensaver. The page never keeps the computer's screen on for it. Loaded last.
(() => {

const PICTURE_MS = 14000; // each picture's time alone
const FADE_MS = 1500;
const ZOOM = 1.14;        // how much larger than the screen a picture is drawn, which gives it room to drift
const DEFAULT_MINUTES = 10;

let last = Date.now();
let timer = null;
let box = null;       // the screensaver, while it shows
let libraries = [];
let swallowing = 0;   // until when the rest of what ended it (a key's release, a click) is swallowed
let pointer = null;   // where the mouse was when it started: a nudge of a pixel or two doesn't end it

function minutes() {
    let m = null;
    try { m = localStorage.getItem('screensaverMinutes'); } catch (e) { /* default */ }
    return m === null || !(Number(m) >= 0) ? DEFAULT_MINUTES : Number(m);
}

function skipped() {
    try { return (localStorage.getItem('screensaverSkipped') || '').split(',').filter(Boolean); } catch (e) { return []; }
}

// Something's playing: a video or music (not a Live Photo's loop), a slideshow, or the Guide, which always has something on.
function busy() {
    return guideScreen.classList.contains('active') || !!document.querySelector('.slideshow:not([data-paused])')
        || !!window.musicPlaying?.() || [...document.querySelectorAll('video, audio')].some(m => !m.paused && !m.ended && !m.loop);
}

function wait() {
    clearTimeout(timer);
    if (box || !minutes()) return;
    timer = setTimeout(check, Math.max(last + minutes() * 60000 - Date.now(), 1000));
}

async function check() {
    if (box) return;
    if (busy() || document.hidden || !api.isAuthenticated()) last = Date.now(); // counted from when that ends
    if (minutes() && Date.now() - last >= minutes() * 60000) {
        const asked = last;
        const pictures = await load();
        if (pictures.length && asked === last && !busy()) { show(pictures); return; }
        if (asked === last) last = Date.now();
    }
    // While something plays, look often enough to start on time after it stops
    if (busy()) { clearTimeout(timer); timer = setTimeout(check, 5000); } else wait();
}

async function load() {
    try {
        const reply = await api.screensaver(skipped());
        libraries = reply.libraries;
        return reply.pictures;
    } catch (e) {
        return []; // the server's gone: not now
    }
}

// Where a picture is drawn: its size, and its corner at the start and end of its time. It covers the screen and drifts
// over it, a tall or wide one along its length, each turn another way. A small one floats across the middle.
function drift(iw, ih, w, h, small, turn) {
    const scale = small ? Math.min(w * 0.6 / iw, h * 0.5 / ih) : Math.max(w / iw, h / ih) * ZOOM;
    const pw = iw * scale, ph = ih * scale;
    const travelX = small ? w * 0.16 : Math.min(pw - w, w * 0.4);
    const travelY = small ? h * 0.12 : Math.min(ph - h, h * 0.4);
    const cx = (w - pw) / 2;
    // A tall photo's subject is mostly above its middle
    const cy = small || ph < h * 1.5 ? (h - ph) / 2 : Math.min(Math.max((h - ph) * 0.4, h - ph + travelY / 2), -travelY / 2);
    const dx = turn % 2 ? -travelX / 2 : travelX / 2, dy = (turn >> 1) % 2 ? -travelY / 2 : travelY / 2;
    return { width: pw, height: ph, from: [cx + dx, cy + dy], to: [cx - dx, cy - dy] };
}

function loadImage(url) {
    return new Promise(resolve => {
        const img = new Image();
        img.alt = '';
        img.onload = () => img.decode().then(() => resolve(img), () => resolve(img));
        img.onerror = () => resolve(null);
        img.src = API_BASE + url;
    });
}

async function show(pictures) {
    const mine = box = el('div', 'screensaver');
    mine.setAttribute('aria-hidden', 'true');
    document.body.appendChild(mine);
    // The top layer: over a player that fills the screen too
    if (mine.showPopover) { mine.popover = 'manual'; mine.showPopover(); }
    pointer = null;
    const pause = (ms) => new Promise(r => setTimeout(r, ms));
    let at = 0, turn = 0, failures = 0, before = null;
    while (box === mine) {
        if (at >= pictures.length) { // all seen: others
            const more = await load();
            if (more.length) pictures = more;
            at = 0;
        }
        const picture = pictures[at++];
        const asked = Date.now();
        const img = await loadImage(picture.image);
        if (box !== mine) return;
        if (!img) {
            if (++failures >= Math.min(pictures.length, 10)) { stop(); return; }
            continue;
        }
        failures = 0;
        if (before) await pause(PICTURE_MS - (Date.now() - asked)); // loaded during the one before
        if (box !== mine) return;
        const slide = el('div', 'screensaver-slide');
        const d = drift(img.naturalWidth, img.naturalHeight, mine.clientWidth, mine.clientHeight, picture.small, turn);
        img.style.width = `${d.width}px`;
        img.style.height = `${d.height}px`;
        const text = el('div', turn % 2 ? 'screensaver-title right' : 'screensaver-title');
        text.appendChild(el('div', 'screensaver-name', picture.title));
        if (picture.year) text.appendChild(el('div', 'screensaver-year', String(picture.year)));
        slide.append(img, text);
        mine.appendChild(slide);
        slide.animate([{ opacity: 0 }, { opacity: 1 }], { duration: FADE_MS, fill: 'both' });
        img.animate([d.from, d.to].map(([x, y]) => ({ transform: `translate(${x}px, ${y}px)` })),
            { duration: PICTURE_MS + 2 * FADE_MS, fill: 'both' });
        await pause(FADE_MS);
        before?.remove();
        before = slide;
        turn++;
    }
}

function stop() {
    box?.remove();
    box = null;
    last = Date.now();
    wait();
}

function onInput(e) {
    const down = e.type === 'keydown' || e.type === 'pointerdown' || e.type === 'wheel';
    if (e.type === 'pointermove' && box) {
        pointer ??= [e.screenX, e.screenY];
        if (Math.hypot(e.screenX - pointer[0], e.screenY - pointer[1]) < 8) return;
    }
    last = Date.now();
    if (box) {
        stop();
        swallowing = e.type === 'pointermove' ? 0 : Date.now() + 1000;
    } else if (Date.now() > swallowing || (down && !e.repeat && e.type !== 'wheel')) {
        swallowing = 0;
        return;
    }
    e.stopImmediatePropagation();
    if (e.cancelable && e.type !== 'wheel') e.preventDefault();
}

['keydown', 'keyup', 'pointerdown', 'pointerup', 'pointermove', 'click', 'dblclick']
    .forEach(type => window.addEventListener(type, onInput, true));
window.addEventListener('wheel', onInput, { capture: true, passive: true }); // or every scroll would wait for this
document.addEventListener('visibilitychange', () => { if (box) stop(); else { last = Date.now(); wait(); } });

// Settings › My Account › Playback: its minutes, and the libraries it shows
(function setup() {
    const select = document.getElementById('screensaver-minutes');
    [0, 1, 2, 3, 5, 10, 15, 20, 30, 45, 60].forEach(m =>
        select.appendChild(new Option(m === 0 ? 'Off' : m === 1 ? '1 minute' : `${m} minutes`, m)));
    select.value = String(minutes());
    select.onchange = () => {
        try { localStorage.setItem('screensaverMinutes', select.value); } catch (e) { /* not kept */ }
        window.showScreensaverLibraries();
        wait();
    };
})();

window.showScreensaverLibraries = async () => {
    const list = document.getElementById('screensaver-libraries');
    list.hidden = !minutes();
    if (list.hidden) return;
    await load();
    list.innerHTML = '';
    if (!libraries.length) {
        list.textContent = 'The screensaver has no libraries yet. An admin turns on “Show in screensaver” in each library’s settings (Server tab).';
        return;
    }
    list.appendChild(el('span', '', 'Screensaver libraries:'));
    libraries.forEach(lib => {
        const label = el('label', 'path-group');
        const check = el('input');
        check.type = 'checkbox';
        check.checked = !skipped().includes(lib.id);
        check.onchange = () => {
            const skip = skipped().filter(id => id !== lib.id);
            if (!check.checked) skip.push(lib.id);
            try { localStorage.setItem('screensaverSkipped', skip.join(',')); } catch (e) { /* not kept */ }
        };
        label.append(check, document.createTextNode(' ' + lib.name));
        list.appendChild(label);
    });
};

wait();

})();
