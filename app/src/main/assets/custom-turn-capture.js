(() => {
    'use strict';
    if (window.__taranTurnCapture || !window.taranTurn) return;
    window.__taranTurnCapture = true;
    const peers = new Set();
    let last = '';
    function publish() {
        const servers = [];
        for (const pc of peers) {
            if (pc.connectionState === 'closed') { peers.delete(pc); continue; }
            try {
                for (const item of pc.getConfiguration().iceServers || []) {
                    const urls = (Array.isArray(item.urls) ? item.urls : [item.urls])
                        .filter(url => typeof url === 'string' && /^turns?:/i.test(url)).slice(0, 32);
                    if (urls.length && typeof item.username === 'string' && typeof item.credential === 'string') {
                        servers.push({urls, username: item.username, credential: item.credential});
                    }
                    if (servers.length >= 32) break;
                }
            } catch (_) { /* Do not disturb the conference. */ }
        }
        if (!servers.length) return;
        const payload = JSON.stringify(servers.slice(0, 32));
        if (payload !== last && payload.length <= 65536) {
            last = payload;
            window.taranTurn.postMessage(payload);
        }
    }
    const Native = window.RTCPeerConnection || window.webkitRTCPeerConnection;
    if (!Native) return;
    const setConfiguration = Native.prototype.setConfiguration;
    Native.prototype.setConfiguration = function (...args) {
        const result = Reflect.apply(setConfiguration, this, args);
        peers.add(this);
        publish();
        return result;
    };
    const Wrapped = new Proxy(Native, {
        construct(target, args, newTarget) {
            const pc = Reflect.construct(target, args, newTarget);
            peers.add(pc);
            pc.addEventListener('icegatheringstatechange', publish);
            publish();
            return pc;
        }
    });
    window.RTCPeerConnection = Wrapped;
    if (window.webkitRTCPeerConnection) window.webkitRTCPeerConnection = Wrapped;
    setInterval(publish, 2000);
})();
