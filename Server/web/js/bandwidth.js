// Slow connections: a video that keeps stopping to load goes on as a smaller stream (TRANSCODE_MODES' sizes,
// each held to a bitrate), and for a while what's opened next starts as one that fits. While one plays, the
// connection is measured now and then, and once it's fast enough again the video goes back up. The apps
// (Android's Bandwidth.kt, the iPhone's Bandwidth.swift) do the same with the same numbers: a change goes in all three.

const BANDWIDTH_KEPT_MS = 30 * 60000; // then the full quality is tried again
const BANDWIDTH_SHARE = 0.8; // of the speed measured: it goes up and down
const BANDWIDTH_UP_SHARE = 0.65; // going back up asks for more to spare, so it doesn't go up and down
const BANDWIDTH_UNKNOWN_RATE = 10e6; // what a file whose rate isn't known is taken to need
const BANDWIDTH_SPARE_MS = 15000; // the least video that has to have arrived ahead for measuring beside it
const BANDWIDTH_SMOOTH_MS = 30000; // or this long without a stop: Chrome shows only seconds of a stream as arrived
const BANDWIDTH_WORTH_MS = 60000; // nothing goes up with less than this left to play
// What it managed when it was last too slow: speed (bits a second) and until when that counts; and for going back
// up: downAt, wait (how long after going down it's first measured), tryAt, good (the last measurement, when it was
// enough to go up: a second one has to agree) and roseAt.
let slowConnection = null;

// Settings › My Account › Playback, "Automatically adjust for low bandwidth" (this browser's): off, videos,
// guide or both (the default). where: 'videos' or 'guide'.
function bandwidthSetting() {
    let saved = null;
    try { saved = localStorage.getItem('adjustBandwidth'); } catch (e) { /* the default */ }
    return ['off', 'videos', 'guide', 'both'].includes(saved) ? saved : 'both';
}

function adjustsBandwidth(where) {
    const setting = bandwidthSetting();
    return setting === 'both' || setting === where;
}

// What a change of size says: the size's name, but a video smaller than that keeps its own size at another bitrate.
// video: the codecs report's (a cropped film counts by its width).
function sizeNote(up, mode, video) {
    const own = video ? Math.max(video.height || 0, (video.width || 0) * 9 / 16) : 0;
    const to = mode.rate && own && own < Number(mode.resolution) ? `a ${up ? 'higher' : 'lower'} bitrate` : mode.name;
    return `${up ? 'Faster' : 'Slow'} connection. Switching to ${to}.`;
}

// The size (an entry of modes) to go down to from mode current (its id), for a connection of speed bits a second
// (null: not known). rate is what the stream now takes (0: not known): only a size well under it helps. null: none.
function smallerSize(modes, current, rate, speed) {
    const at = modes.findIndex(m => m.id === current), now = modes[at] || {};
    const sizes = modes.filter((m, i) => m.rate && (!now.rate || i > at) && (!(rate > 0) || m.rate < rate * BANDWIDTH_SHARE));
    if (speed) return sizes.find(m => m.rate <= speed * BANDWIDTH_SHARE) || sizes[sizes.length - 1] || null;
    return sizes.find(m => now.rate || m.id !== '1080') || null;
}

// The size a file of rate bits a second (0: not known) starts as; null: as it is.
function startingSize(modes, rate, now = Date.now()) {
    if (!slowConnection || now > slowConnection.until) return null;
    if ((rate > 0 ? rate : BANDWIDTH_UNKNOWN_RATE) <= slowConnection.speed * BANDWIDTH_SHARE) return null;
    return smallerSize(modes, 'original', rate, slowConnection.speed);
}

// What the size current (its id) can go back up to with speed: the mode full (its id, what played before it was made
// smaller) when the file's rate (0: not known) fits, else the largest size that does. null: none is larger.
function largerSize(modes, current, full, rate, speed) {
    const room = speed * BANDWIDTH_UP_SHARE;
    if ((rate > 0 ? rate : BANDWIDTH_UNKNOWN_RATE) <= room) return modes.find(m => m.id === full);
    const at = modes.findIndex(m => m.id === current);
    return modes.find((m, i) => i < at && m.rate && m.rate <= room && (!(rate > 0) || m.rate < rate * BANDWIDTH_SHARE)) || null;
}

// played: how long the stream that was too slow had played (ms). One that played well for a while is likely to be only
// briefly slow, so it's measured again after a minute, others after 3; one that had just gone up waits longer each time.
function rememberSlowConnection(size, speed, played = 0, now = Date.now()) {
    const was = slowConnection;
    const wait = was && was.roseAt && now - was.roseAt < 10 * 60000 ? Math.min(Math.max(was.wait * 2, 5 * 60000), 30 * 60000)
        : was && now - was.downAt < 2 * 60000 ? was.wait // another step down
        : played >= 5 * 60000 ? 60000 : 3 * 60000;
    slowConnection = { speed: speed || size.rate / BANDWIDTH_SHARE + 1, until: now + BANDWIDTH_KEPT_MS,
        downAt: now, wait, tryAt: now + wait, good: 0, roseAt: 0 };
}

// The connection managed speed (0: it couldn't be measured) beside a stream of size current: what to go up to (as
// largerSize), once two measurements in a row agree; else null.
function connectionMeasured(modes, current, full, rate, speed, now = Date.now()) {
    const k = slowConnection;
    if (!k) return null;
    if (speed) {
        k.speed = speed;
        k.until = now + BANDWIDTH_KEPT_MS;
    }
    const first = k.good;
    k.good = 0;
    k.tryAt = now + 2 * 60000;
    const size = speed ? largerSize(modes, current, full, rate, first ? Math.min(first, speed) : speed) : null;
    if (!size) return null;
    if (!first) {
        k.good = speed;
        k.tryAt = now + 15000;
        return null;
    }
    k.roseAt = now;
    k.tryAt = now + k.wait;
    return size;
}

// The bits a second the server sends this browser now: up to 5 seconds of /api/media/speed, without the first (a
// connection starts slowly). 0 when it can't be told.
async function measureConnection() {
    const stop = new AbortController();
    const timer = setTimeout(() => stop.abort(), 10000);
    try {
        const reply = await fetch('/api/media/speed', { headers: api.authHeaders(), credentials: 'same-origin', cache: 'no-store', signal: stop.signal });
        if (!reply.ok) return 0;
        const reader = reply.body.getReader();
        const began = performance.now();
        let bytes = 0, skipped = 0, from = began, now = began;
        while (now - began < 5000) {
            const { done, value } = await reader.read();
            now = performance.now();
            if (done) break;
            bytes += value.length;
            if (from === began && now - began >= 1000) {
                from = now;
                skipped = bytes;
            }
        }
        if (now - from < 500) { // all of it came at once
            from = began;
            skipped = 0;
        }
        return bytes > skipped ? (bytes - skipped) * 8000 / Math.max(now - from, 1) : 0;
    } catch (error) {
        return 0;
    } finally {
        clearTimeout(timer);
        stop.abort();
    }
}

// Watches a player for a connection that can't keep up.
class SlowWatch {
    constructor() {
        this.key = null;
        this.lastAt = this.lastPos = this.played = 0;
        this.startOver();
    }

    startOver() {
        this.started = false; // it has played since it was opened or sought in
        this.waitingSince = 0; // 0: not waiting
        this.smooth = 0; // how long it has played since it last waited
        this.stops = [];
    }

    // Called about twice a second. key names what plays (another one starts over), wanted whether it should be
    // playing, waiting whether it's stopped to load; pos and buffered are where it plays and what has arrived, in
    // milliseconds. Returns the answer once, when it's too slow: it took 15 seconds to start or stopped for 6 (6 to
    // start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes. Its ratio is the seconds
    // of video that arrived each second while it waited, null when none did; its played how long the stream had played.
    tick(now, key, wanted, waiting, pos, buffered) {
        const since = now - this.lastAt;
        if (key !== this.key || pos < this.lastPos - 1500 || pos > this.lastPos + since + 3000) this.startOver();
        if (key !== this.key) this.played = 0;
        this.key = key;
        this.lastAt = now;
        this.lastPos = pos;
        if (!wanted) { this.waitingSince = 0; return null; }
        if (!waiting) {
            this.started = true;
            this.waitingSince = 0;
            const step = Math.min(Math.max(since, 0), 2000);
            this.played += step;
            this.smooth += step;
            return null;
        }
        this.smooth = 0;
        if (!this.waitingSince) {
            this.waitingSince = now;
            this.bufferedThen = buffered;
            this.arrivingSince = 0;
            if (this.started) this.stops.push(now);
        }
        this.stops = this.stops.filter(t => now - t <= 120000);
        const waited = now - this.waitingSince;
        // measured from when video first arrives: opening the stream isn't the connection's speed
        if (!this.arrivingSince && buffered > this.bufferedThen) {
            this.arrivingSince = now;
            this.bufferedThen = buffered;
        }
        const arriving = this.arrivingSince ? now - this.arrivingSince : 0;
        const ratio = arriving >= 3000 && buffered > this.bufferedThen ? (buffered - this.bufferedThen) / arriving : null;
        const slow = this.started ? waited >= 6000 || (this.stops.length >= 3 && waited >= 3000)
            : waited >= 15000 || (waited >= 6000 && ratio !== null && ratio < 0.6);
        if (!slow) return null;
        this.startOver();
        return { ratio, played: this.played };
    }
}

// Has onSlow called when video can't keep up with what it plays; and, while that's a stream made smaller by itself
// (smaller() gives its size current and the mode before it, full (ids), the file's rate (0: not known) and the ms
// left to play; null when it isn't), onFaster with the mode to go up to once the connection allows it.
function watchBandwidth(video, onSlow, smaller, onFaster) {
    const watch = new SlowWatch();
    let measuring = false;
    const measure = async (src, small) => {
        measuring = true;
        const speed = await measureConnection();
        measuring = false;
        const still = smaller();
        if (video.getAttribute('src') !== src || !still || still.current !== small.current) return;
        const mode = connectionMeasured(TRANSCODE_MODES, still.current, still.full, still.rate, speed);
        if (mode) onFaster(mode);
    };
    setInterval(() => {
        const src = video.getAttribute('src');
        const at = video.currentTime || 0;
        let end = at;
        for (let i = 0; i < video.buffered.length; i++) {
            if (video.buffered.start(i) <= at + 0.5 && video.buffered.end(i) > end) end = video.buffered.end(i);
        }
        // sped up, it needs more than the connection was asked for: not the connection's doing
        const wanted = !!src && !video.error && !video.ended && video.playbackRate <= 1 &&
            (!video.paused || video.readyState < 1); // a video still opening counts as paused
        const slow = watch.tick(performance.now(), src, wanted, video.readyState < 3, at * 1000, end * 1000);
        if (slow) {
            onSlow(slow);
            return;
        }
        if (measuring || !wanted || video.readyState < 3) return;
        if ((end - at) * 1000 < BANDWIDTH_SPARE_MS && watch.smooth < BANDWIDTH_SMOOTH_MS) return;
        if (!slowConnection || Date.now() < slowConnection.tryAt) return;
        const small = smaller();
        if (small && small.left >= BANDWIDTH_WORTH_MS) measure(src, small);
    }, 500);
}
