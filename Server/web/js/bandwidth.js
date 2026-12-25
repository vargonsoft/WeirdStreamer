// Slow connections: a video that keeps stopping to load goes on as a smaller stream (TRANSCODE_MODES' sizes,
// each held to a bitrate), and for a while what's opened next starts as one that fits. The apps (Android's
// Bandwidth.kt, the iPhone's Bandwidth.swift) do the same with the same numbers: a change goes in all three.

const BANDWIDTH_KEPT_MS = 30 * 60000; // then the full quality is tried again
const BANDWIDTH_SHARE = 0.8; // of the speed measured: it goes up and down
let slowConnection = null; // { speed (bits a second), until }: what it managed when it was last too slow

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
    if (rate > 0 && rate <= slowConnection.speed * BANDWIDTH_SHARE) return null;
    return smallerSize(modes, 'original', rate, slowConnection.speed);
}

function rememberSlowConnection(size, speed, now = Date.now()) {
    slowConnection = { speed: speed || size.rate / BANDWIDTH_SHARE + 1, until: now + BANDWIDTH_KEPT_MS };
}

// Watches a player for a connection that can't keep up.
class SlowWatch {
    constructor() {
        this.key = null;
        this.lastAt = this.lastPos = 0;
        this.startOver();
    }

    startOver() {
        this.started = false; // it has played since it was opened or sought in
        this.waitingSince = 0; // 0: not waiting
        this.stops = [];
    }

    // Called about twice a second. key names what plays (another one starts over), wanted whether it should be
    // playing, waiting whether it's stopped to load; pos and buffered are where it plays and what has arrived, in
    // milliseconds. Returns the answer once, when it's too slow: it took 15 seconds to start or stopped for 6 (6 to
    // start too, when what arrives is clearly too little), or stopped 3 times in 2 minutes. Its ratio is the seconds
    // of video that arrived each second while it waited, null when none did.
    tick(now, key, wanted, waiting, pos, buffered) {
        const since = now - this.lastAt;
        if (key !== this.key || pos < this.lastPos - 1500 || pos > this.lastPos + since + 3000) this.startOver();
        this.key = key;
        this.lastAt = now;
        this.lastPos = pos;
        if (!wanted) { this.waitingSince = 0; return null; }
        if (!waiting) { this.started = true; this.waitingSince = 0; return null; }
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
        return { ratio };
    }
}

// Has onSlow called when video can't keep up with what it plays.
function watchBandwidth(video, onSlow) {
    const watch = new SlowWatch();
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
        if (slow) onSlow(slow);
    }, 500);
}
