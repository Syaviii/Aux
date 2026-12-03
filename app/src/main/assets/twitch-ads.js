// Twitch ad breaks skipped the way SponsorBlock skips sponsors on YouTube. Twitch stitches its ads into the stream's
// own playlists, which its player reads inside a worker, so the worker gets a fetch hook first: a playlist carrying an
// ad is swapped for the same stream asked for as an embedded player, which Twitch often serves without the break,
// and whatever ad segments remain are taken out, so the picture holds on the stream instead of playing the ad
(() => {
    if (window.__auxTwitchAds || !window.Worker) return;
    window.__auxTwitchAds = true;

    function workerHook() {
        if (self.__auxTwitchAds) return;
        self.__auxTwitchAds = true;
        const realFetch = self.fetch.bind(self);
        const CLIENT = 'kimne78kx3ncx6brgo4mv6wki5h1ko';
        const notices = typeof BroadcastChannel === 'function' ? new BroadcastChannel('aux-twitch-ads') : null;
        // The stream's quality ladder from its master playlist, media playlist address to its resolution
        const ladder = new Map();
        let login = null, backup = null, backupFor = null, breakStarted = 0;

        // Only live playlists title their segments live, a past broadcast's untitled segments are never taken for ads
        const hasAd = text => text.includes('stitched-ad') || text.includes('X-TV-TWITCH-AD') || text.includes('twitch-ad-quartile');

        const strip = text => {
            if (!/,live\s*$/m.test(text)) return text;
            const lines = text.split('\n'), out = [];
            for (let i = 0; i < lines.length; i++) {
                const line = lines[i];
                if (line.startsWith('#EXTINF') && !/,live\s*$/.test(line)) { i++; continue; }
                if (line.startsWith('#EXT-X-DATERANGE') && /stitched-ad|twitch-ad|X-TV-TWITCH-AD/.test(line)) continue;
                if (line.startsWith('#EXT-X-TWITCH-PREFETCH')) continue;
                out.push(line);
            }
            return out.join('\n');
        };

        const parseLadder = text => {
            const lines = text.split('\n');
            for (let i = 0; i < lines.length - 1; i++) {
                if (!lines[i].startsWith('#EXT-X-STREAM-INF')) continue;
                const size = /RESOLUTION=(\d+)x(\d+)/.exec(lines[i]);
                const url = lines[i + 1].trim();
                if (url.startsWith('http')) ladder.set(url, size ? Number(size[2]) : 0);
            }
        };

        const pick = (master, height) => {
            const lines = master.split('\n');
            let best = null, bestGap = Infinity;
            for (let i = 0; i < lines.length - 1; i++) {
                if (!lines[i].startsWith('#EXT-X-STREAM-INF')) continue;
                const size = /RESOLUTION=(\d+)x(\d+)/.exec(lines[i]);
                const gap = Math.abs((size ? Number(size[2]) : 0) - height);
                if (gap < bestGap && lines[i + 1].startsWith('http')) { bestGap = gap; best = lines[i + 1].trim(); }
            }
            return best;
        };

        // The same stream as another kind of player sees it. Twitch hands each player type its own playlist and the
        // smaller players are often left without the break, the ones that worked last are tried first
        const playerTypes = ['autoplay', 'picture-by-picture', 'embed', 'popout', 'mobile_web', 'site'];
        const embedMaster = async channel => {
            const query = 'query($login:String!,$playerType:String!){streamPlaybackAccessToken(channelName:$login,params:{platform:"web",playerBackend:"mediaplayer",playerType:$playerType}){value signature}}';
            for (const playerType of playerTypes) {
                try {
                    const reply = await realFetch('https://gql.twitch.tv/gql', {
                        method: 'POST',
                        headers: { 'Client-ID': CLIENT, 'Content-Type': 'application/json' },
                        body: JSON.stringify({ query, variables: { login: channel, playerType } })
                    });
                    const token = (await reply.json())?.data?.streamPlaybackAccessToken;
                    if (!token) continue;
                    const usher = 'https://usher.ttvnw.net/api/channel/hls/' + encodeURIComponent(channel) + '.m3u8?allow_source=true&fast_bread=true'
                        + '&player_backend=mediaplayer&playlist_include_framerate=true&reassignments_supported=true&supported_codecs=avc1'
                        + '&p=' + Math.floor(Math.random() * 1e7) + '&sig=' + encodeURIComponent(token.signature) + '&token=' + encodeURIComponent(token.value);
                    const master = await realFetch(usher);
                    if (!master.ok) continue;
                    const text = await master.text();
                    const first = pick(text, 720);
                    if (!first) continue;
                    // A backup only helps when its own stream has no break right now
                    const media = await realFetch(first);
                    if (media.ok && hasAd(await media.text())) continue;
                    playerTypes.splice(playerTypes.indexOf(playerType), 1);
                    playerTypes.unshift(playerType);
                    return text;
                } catch (offline) { /* the next player type is tried */ }
            }
            return null;
        };

        const withoutAds = async (url, text) => {
            if (breakStarted === 0) {
                breakStarted = Date.now();
                if (notices) notices.postMessage('skipped');
            }
            const height = ladder.get(url) || 720;
            if (login && backupFor !== login + height) {
                backupFor = login + height;
                const master = await embedMaster(login);
                backup = master ? pick(master, height) : null;
            }
            if (backup) {
                try {
                    const reply = await realFetch(backup);
                    const other = reply.ok ? await reply.text() : '';
                    if (other.includes('#EXTINF') && !hasAd(other)) { if (notices) notices.postMessage('method:backup'); return other; }
                } catch (offline) { /* falls back to taking the ad out */ }
            }
            if (notices) notices.postMessage('method:strip');
            return strip(text);
        };

        self.fetch = async function (input, init) {
            const url = typeof input === 'string' ? input : input && input.url ? input.url : String(input);
            if (!/\.m3u8(\?|$)/.test(url) || !/ttvnw\.net|twitch\.tv|live-video\.net/.test(url)) return realFetch(input, init);
            const reply = await realFetch(input, init);
            if (!reply.ok) return reply;
            let text = await reply.text();
            const channel = /\/hls\/([^/.?]+)\.m3u8/.exec(url);
            if (text.includes('#EXT-X-STREAM-INF')) {
                if (channel) login = decodeURIComponent(channel[1]).toLowerCase();
                parseLadder(text);
            } else if (hasAd(text)) {
                text = await withoutAds(url, text);
            } else if (breakStarted) {
                breakStarted = 0;
                backupFor = null;
                backup = null;
            }
            return new Response(text, { status: reply.status, statusText: reply.statusText, headers: reply.headers });
        };
    }

    const Original = window.Worker;
    const source = '(' + workerHook.toString() + ')();';
    class AuxWorker extends Original {
        constructor(url, options) {
            let target = url;
            try {
                // A module worker can't load the original with importScripts, it is left as it is
                if (!options || options.type !== 'module') {
                    const href = new URL(String(url), location.href).href;
                    target = URL.createObjectURL(new Blob([source + 'importScripts(' + JSON.stringify(href) + ');'], { type: 'text/javascript' }));
                }
            } catch (unusual) { target = url; }
            super(target, options);
        }
    }
    window.Worker = AuxWorker;

    if (typeof BroadcastChannel === 'function') {
        new BroadcastChannel('aux-twitch-ads').onmessage = event => {
            if (event.data === 'skipped' && window.tubesegments) window.tubesegments.skipped('twitch_ad');
            // Which way the break was left out goes to the console, where a debug session can read it
            console.info('Aux Twitch ad break: ' + event.data);
        };
    }
})();
