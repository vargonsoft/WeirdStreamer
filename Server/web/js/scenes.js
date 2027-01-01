// Who's on screen (libraries with Recognize actors on; GET /api/media/scenes): while a video is paused, the
// actors recognised around that moment lie over the picture, each opening their window, which lists their
// scenes in the video. Loaded after app.js, whose helpers it uses.

// The preview frames actors are recognised in are 10 seconds apart: someone seen in the one before or after
// this moment counts as in the scene.
const SCENE_NEAR = 12;

async function loadScenes(p) {
    try {
        const scenes = await api.getScenes(p.item.path);
        if ((player || disc) !== p) return;
        p.scenes = scenes;
        updateScenePeople();
    } catch (e) { /* nobody to show */ }
}

function updateScenePeople() {
    const box = document.getElementById('player-scene');
    // A disc's are in one title (its preview frames'): nobody while another plays.
    const p = player || (disc && disc.scenes && disc.scenes.title === disc.title ? disc : null);
    const all = (p && p.scenes && p.scenes.people) || [];
    const shown = all.length > 0 && videoPlayer.paused && !videoPlayer.ended && !skipHold && videoPlayer.readyState >= 2;
    const at = shown ? playerPosition() : 0;
    const here = shown ? all.filter(c => c.times.some(t => Math.abs(t - at) <= SCENE_NEAR)) : [];
    const key = here.map(c => c.id).join();
    box.hidden = !here.length;
    if (!here.length || box.dataset.key === key) return;
    box.dataset.key = key;
    box.innerHTML = '';
    box.appendChild(el('div', 'player-scene-title', 'In this scene'));
    here.forEach(c => {
        const b = el('button', 'player-scene-person');
        b.type = 'button';
        b.title = `About ${c.name}`;
        const face = el('span', 'cast-face');
        if (c.photo) {
            const img = el('img');
            img.src = API_BASE + c.photo;
            img.alt = '';
            face.appendChild(img);
        } else face.textContent = c.name.charAt(0);
        const text = el('span', 'player-scene-text');
        text.append(el('strong', '', c.name), el('span', '', c.character || ''));
        b.append(face, text);
        b.onpointerdown = (e) => e.stopPropagation(); // not a drag of a zoomed picture
        b.onclick = (e) => {
            e.stopPropagation();
            openPersonDialog(p.scenes.library_id, { tmdb_id: c.id, name: c.name, profile: c.photo }, {
                heading: 'Scenes in this video', starts: c.scenes, frames: p.frames,
                play: t => {
                    if ((player || disc) !== p) return;
                    seekTo(t);
                    if (skipHold) skipHold.plays = true; // once it's there
                    else videoPlayer.play().catch(() => {});
                    updatePlayerButtons();
                },
                leave: () => playerModal.querySelector('.close').click(),
            });
        };
        box.appendChild(b);
    });
}

// A person's scenes for their window, opened from a movie's title page; null without any.
async function scenesOfPerson(title, id) {
    const file = title.kind === 'movie' && (title.files || [])[0];
    return file ? scenesInFile(file, id, `Scenes in ${title.title}`) : null;
}

// A person's scenes in a title page's file (null: none), for their window.
async function scenesInFile(file, id, heading) {
    try {
        const person = (await api.getScenes(file.path)).people.find(c => c.id === id);
        if (!person) return null;
        const frames = await api.request(`/api/media/trickplay?path=${encodeURIComponent(api.encodePath(file.path))}`).catch(() => ({}));
        return { heading, starts: person.scenes, frames: frames.frames,
            play: t => playVideo(libraryFileItem(file), false, t) };
    } catch (e) {
        return null;
    }
}

// The scenes as a row of preview frames with their times; onPick(seconds).
function sceneRow(scenes, onPick) {
    const row = el('div', 'person-scenes');
    scenes.starts.forEach(t => {
        const b = el('button', 'person-scene');
        b.type = 'button';
        b.setAttribute('aria-label', `Play from ${clock(t)}`);
        const frame = (scenes.frames || []).find(f => f.time === t);
        if (frame) {
            const img = el('img');
            img.src = API_BASE + frame.url;
            img.alt = '';
            img.loading = 'lazy';
            b.appendChild(img);
        }
        b.appendChild(el('span', '', clock(t)));
        b.onclick = () => onPick(t);
        row.appendChild(b);
    });
    return withScrollButtons(row);
}
