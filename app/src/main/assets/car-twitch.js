// Twitch's mobile site laid out for the car screen: its logo bar and bottom tabs fold into one row at the top, so
// Browse, Activity, Profile and Log In stay one tap away and the streams get the height back. Twitch's class names
// change with every release, so its bars are found by the links inside them
(() => {
    if (window.__auxTwitchCar) return;
    window.__auxTwitchCar = true;
    // Hidden chat still took every message and laid it out where nobody saw it, while chat is hidden the chat messages are
    // dropped as they arrive and the connection itself stays up, so showing chat again picks up with the next message
    const NativeSocket = window.WebSocket;
    const CHAT_LINE = /^(@\S+ )?:\S+ (PRIVMSG|USERNOTICE) /;
    const AuxSocket = function (url, protocols) {
        const socket = protocols === undefined ? new NativeSocket(url) : new NativeSocket(url, protocols);
        if (!/^wss?:\/\/irc-ws\.chat\.twitch\.tv/.test(String(url))) return socket;
        socket.addEventListener('message', e => {
            if (typeof e.data !== 'string' || !document.documentElement.classList.contains('aux-nochat')) return;
            const lines = e.data.split('\r\n');
            const kept = lines.filter(line => !CHAT_LINE.test(line));
            if (kept.length === lines.length) return;
            e.stopImmediatePropagation();
            if (kept.join('').trim()) socket.dispatchEvent(new MessageEvent('message', { data: kept.join('\r\n') }));
        });
        return socket;
    };
    AuxSocket.prototype = NativeSocket.prototype;
    for (const key of ['CONNECTING', 'OPEN', 'CLOSING', 'CLOSED']) AuxSocket[key] = NativeSocket[key];
    window.WebSocket = AuxSocket;
    const css = `
[data-aux=logo-row]{display:none!important}
/* Twitch slides its header away and back as the page scrolls, with the car's bursty touches that shows as the bar
   jumping up and down, the header stays put and solid instead */
[data-aux=head]{transform:none!important;transition:none!important;background:#0e0e10!important}
html,body{overflow-anchor:none!important}
[data-aux=nav]{top:0!important;bottom:auto!important;left:auto!important;right:12px!important;width:auto!important;height:53px!important;background:none!important;box-shadow:none!important;border:0!important;display:flex!important;align-items:center!important;gap:8px!important;z-index:3000!important;transform:none!important}
[data-aux=nav] > *{flex:none!important;width:auto!important}
[data-aux=nav] a{display:flex!important;flex-direction:row!important;align-items:center!important;gap:6px!important;height:38px!important;padding:0 16px 0 12px!important;border-radius:19px!important;background:#26262c!important;color:#efeff1!important;text-decoration:none!important}
[data-aux=nav] a > div,[data-aux=nav] a > div > div{display:flex!important;flex-direction:row!important;align-items:center!important;gap:6px!important;height:auto!important}
[data-aux=nav] a p,[data-aux=nav] a span{margin:0!important;font-size:15px!important;font-weight:600!important}
[data-aux=nav] a svg{width:20px!important;height:20px!important}
[data-aux=nav] a[href="/"]{display:none!important}
[data-aux=nav] a[data-aux-login]{background:#9146ff!important;font-size:15px!important;font-weight:600!important;padding:0 18px!important}
[aria-label^="Tag, "]{display:none!important}
/* Twitch's own search box is hidden, Aux's Search button searches Twitch */
header:has(input[type=search],input[placeholder=Search]) > div > div:has(input){visibility:hidden!important}
*:has(> * > [aria-label^="Tag, "]){display:none!important}
`;
    const add = () => {
        if (document.getElementById('aux-twitch-car')) return;
        const style = document.createElement('style');
        style.id = 'aux-twitch-car';
        style.textContent = css;
        (document.head || document.documentElement).appendChild(style);
    };
    const fixedOf = el => {
        for (let e = el; e && e !== document.body; e = e.parentElement) if (getComputedStyle(e).position === 'fixed') return e;
        return null;
    };
    const tidy = () => {
        add();
        const activity = document.querySelector('a[href="/activity"]');
        const logo = document.querySelector('a[aria-label="Go to the Twitch home page"]');
        const nav = activity && fixedOf(activity), head = logo && fixedOf(logo);
        if (!nav || !head || head === nav || head.children.length < 2) return;
        nav.dataset.aux = 'nav';
        head.dataset.aux = 'head';
        document.documentElement.style.setProperty('--aux-nav-w', (nav.offsetWidth + 24) + 'px');
        const row = head.children[0];
        if (!row.contains(logo)) return;
        const rowHeight = row.dataset.aux === 'logo-row' ? Number(row.dataset.auxHeight || 0) : row.offsetHeight;
        row.dataset.auxHeight = rowHeight;
        row.dataset.aux = 'logo-row';
        // The page keeps room above itself for the hidden logo row, that room goes back to the content
        const main = document.querySelector('main');
        if (main) {
            if (!main.dataset.auxPad) main.dataset.auxPad = parseFloat(getComputedStyle(main).paddingTop) || 0;
            main.style.setProperty('padding-top', Math.max(0, main.dataset.auxPad - rowHeight) + 'px', 'important');
        }
        // Signed out, the hidden row held Sign Up, Log In takes its place in the top row
        const signedOut = [...row.querySelectorAll('button,a')].some(b => /^(Sign Up|Log In)$/i.test((b.innerText || '').trim()));
        let login = nav.querySelector('a[data-aux-login]');
        if (signedOut && !login) {
            login = document.createElement('a');
            login.dataset.auxLogin = '1';
            login.href = '/login';
            login.textContent = 'Log In';
            nav.appendChild(login);
        } else if (!signedOut && login) login.remove();
    };
    // Chat sits in a column beside the player on the wide car screen, Aux's chat button folds it away and the
    // stream takes the whole width. The column is found once by its place next to the video and marked, since the
    // player then fills the row and the width test would no longer tell them apart
    const chatHidden = () => { try { return localStorage.getItem('auxChatHidden') === '1'; } catch (e) { return false; } };
    const chatStyle = `html.aux-nochat [data-aux-chat]{display:none!important}
html.aux-nochat [data-aux-row]{display:block!important}
html.aux-nochat [data-aux-player]{width:100%!important;max-width:100%!important;height:100%!important;flex:1 1 auto!important}`;
    const markChat = () => {
        const v = document.querySelector('video');
        if (!v) return false;
        const marked = document.querySelector('[data-aux-player]');
        if (marked && marked.isConnected && marked.contains(v)) return !!document.querySelector('[data-aux-chat]');
        document.querySelectorAll('[data-aux-player],[data-aux-chat],[data-aux-row]').forEach(e => { delete e.dataset.auxPlayer; delete e.dataset.auxChat; delete e.dataset.auxRow; });
        for (let e = v; e && e.parentElement && e !== document.body; e = e.parentElement) {
            const row = e.parentElement;
            const box = e.getBoundingClientRect();
            if (row.getBoundingClientRect().width < innerWidth - 2 || box.width >= innerWidth - 2) continue;
            // The chat's header and its messages sit to the right of the player in the same grid, both fold away
            const beside = [...row.children].filter(c => {
                if (c === e) return false;
                const r = c.getBoundingClientRect();
                return r.width === 0 || r.left >= box.right - 4;
            });
            if (!beside.some(c => c.querySelector('[data-a-target=chat-scroller],.chat-line__message,[class*=chat-room],[class*=chat-scrollable],[data-a-target=chat-input]'))) return false;
            e.dataset.auxPlayer = '1';
            row.dataset.auxRow = '1';
            beside.forEach(c => { c.dataset.auxChat = '1'; });
            return true;
        }
        return false;
    };
    const applyChat = () => {
        if (!document.getElementById('aux-twitch-chat')) {
            const style = document.createElement('style');
            style.id = 'aux-twitch-chat';
            style.textContent = chatStyle;
            (document.head || document.documentElement).appendChild(style);
        }
        const has = markChat();
        document.documentElement.classList.toggle('aux-nochat', has && chatHidden());
        return has;
    };
    /** 'none' when the page has no chat beside the stream, otherwise whether it is shown or hidden */
    window.__auxChatState = () => applyChat() ? (chatHidden() ? 'hidden' : 'shown') : 'none';
    window.__auxToggleChat = () => {
        try { localStorage.setItem('auxChatHidden', chatHidden() ? '0' : '1'); } catch (e) { /* stays as it was */ }
        return window.__auxChatState();
    };

    // A past broadcast's chapters, one per game it switched to, drawn as small gaps on Twitch's own seek bar the way
    // YouTube marks chapters. Aux hands the starts over, Twitch redraws its bar often so the marks are put back each time
    let chapterStarts = [];
    window.__auxSetChapters = starts => { chapterStarts = Array.isArray(starts) ? starts : []; applyTicks(); };
    const applyTicks = () => {
        const bar = document.querySelector('[data-a-target=player-seekbar] .seekbar-bar');
        const v = document.querySelector('video');
        if (!bar || !v || !isFinite(v.duration) || v.duration <= 0) return;
        const key = chapterStarts.join(',') + '|' + Math.round(v.duration);
        if (bar.dataset.auxTicks === key) return;
        bar.querySelectorAll('.aux-tick').forEach(t => t.remove());
        bar.dataset.auxTicks = key;
        if (getComputedStyle(bar).position === 'static') bar.style.position = 'relative';
        for (const ms of chapterStarts) {
            if (ms <= 0) continue;
            const tick = document.createElement('span');
            tick.className = 'aux-tick';
            tick.style.cssText = 'position:absolute;top:0;bottom:0;width:3px;margin-left:-1px;background:#0e0e10;z-index:2;pointer-events:none;left:'
                + Math.min(100, ms / 10 / v.duration) + '%';
            bar.appendChild(tick);
        }
    };

    let queued = false;
    const soon = () => { if (queued) return; queued = true; setTimeout(() => { queued = false; tidy(); applyChat(); applyTicks(); }, 400); };
    const start = () => { tidy(); applyChat(); new MutationObserver(soon).observe(document.body, { childList: true, subtree: true }); };
    if (document.body) start(); else document.addEventListener('DOMContentLoaded', start);
})();
