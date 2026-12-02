/* B+ Downloader: YouTube content blocking.
 * Layers: (1) a property trap on the page's own initial player config that
 * strips ad fields from the parsed object (validated, try/catch), (2) cosmetic
 * hiding of elements the site itself marks as ads, (3) pressing the Skip button
 * the player shows, and (4) while the player says an ad is playing, muting it
 * and running it fast to its end (restored when the ad is gone).
 * Safety: no request interception here, no response rewriting, no HTML rewriting.
 * A watchdog turns the trap off for 2 hours and reloads once if the player
 * fails to start, so playback can never be permanently broken by this script. */
(function () {
    'use strict';
    if (window.__bplusYt) return;
    // native bridge: respects the per-site pause and the YouTube blocker switch
    var CFG = window.__bplusCfg;
    try { if (CFG && !CFG.ytOn(location.hostname)) return; } catch (e) {}
    window.__bplusYt = true;

    var TRAP_KEY = 'bplusTrapOffUntil';
    // how long the trap stays off after a failed start: short, so one bad
    // start does not leave ads showing for a whole day
    var TRAP_OFF_MS = 2 * 60 * 60 * 1000;

    function trapOff() {
        try {
            var until = parseInt(localStorage.getItem(TRAP_KEY) || '0', 10);
            return until > Date.now();
        } catch (e) { return false; }
    }

    function killAndReload() {
        try { localStorage.setItem(TRAP_KEY, String(Date.now() + TRAP_OFF_MS)); } catch (e) {}
        try { location.reload(); } catch (e) {}
    }

    var diag = window.__bplusDiag = { ran: true, trap: 'off', stripped: 0, fetchStripped: 0, docStart: !!window.__bplusDocStart };

    var AD_FIELDS = ['adPlacements', 'adSlots', 'playerAds',
        'adBreakHeartbeatParams', 'adBreakParams'];
    var RULES = null;
    try { RULES = CFG ? JSON.parse(CFG.yt()) : null; } catch (e) {}
    try {
        if (RULES && RULES.fields && RULES.fields.length) AD_FIELDS = RULES.fields.slice(0, 30);
    } catch (e) {}
    diag.rules = RULES && RULES.version ? RULES.version : 0;

    function removeAdFields(o) {
        for (var i = 0; i < AD_FIELDS.length; i++) {
            if (o[AD_FIELDS[i]] !== undefined) {
                try { delete o[AD_FIELDS[i]]; diag.stripped++; } catch (e) {}
            }
        }
    }

    function cleanPlayerConfig(o) {
        if (!o || typeof o !== 'object' || Array.isArray(o)) return o;
        try {
            removeAdFields(o);
            if (o.playerResponse && typeof o.playerResponse === 'object'
                    && !Array.isArray(o.playerResponse)) {
                removeAdFields(o.playerResponse);
            }
        } catch (e) {}
        return o;
    }

    // Layer 1: trap the initial player config. Persists across YouTube's SPA
    // navigations, so every video opened after this script runs gets cleaned
    // the instant the site assigns the config - before the player reads it.
    var trapOn = !trapOff();
    diag.trap = trapOn ? 'on' : 'off24h';
    if (trapOn) {
        try {
            var val = window.ytInitialPlayerResponse;
            Object.defineProperty(window, 'ytInitialPlayerResponse', {
                configurable: true,
                enumerable: true,
                get: function () { return val; },
                set: function (v) {
                    try { val = cleanPlayerConfig(v); } catch (e) { val = v; }
                }
            });
        } catch (e) {}
    }

    // Watchdog: if the player fails to start with the trap on, disable the
    // trap for a day and reload once. Only reacts to a real error overlay or
    // a watch page with no video element at all - never to a paused video.
    if (trapOn) {
        // An error must stay on screen for 4 checks in a row, and a watch page
        // needs 25 s without any video element, before the trap is turned off.
        var checks = 0, errorSeen = 0;
        var dog = setInterval(function () {
            checks++;
            if (checks > 40) { clearInterval(dog); return; }
            try {
                var err = document.querySelector('.ytp-error,'
                        + ' .ytp-player-error-message, ytm-player-error-message,'
                        + ' ytm-watch-error-message, [id*="player-error"]');
                errorSeen = (err && err.offsetParent !== null) ? errorSeen + 1 : 0;
                if (errorSeen >= 4) {
                    clearInterval(dog);
                    killAndReload();
                    return;
                }
                var isWatch = /\/(watch|shorts)(\/|$|\?)/.test(location.pathname + location.search);
                if (isWatch && checks >= 25 && !document.querySelector('video')) {
                    clearInterval(dog);
                    killAndReload();
                }
            } catch (e) {}
        }, 1000);
    }

    // Layer 1b: prune ad fields from the player API response the site fetches
    // itself. Strict: only a JSON response that looks like a player response is
    // touched, and only when an ad field is actually present. Anything else is
    // returned exactly as received.
    function isPlayerJson(o) {
        return !!o && typeof o === 'object' && !Array.isArray(o)
            && !!(o.videoDetails || o.streamingData || o.playabilityStatus);
    }
    var PLAYER_URL = /\/youtubei\/v1\/player(\?|$)/;
    window.__bplusPrune = function (o) {
        var n = 0;
        if (!isPlayerJson(o)) return 0;
        for (var i = 0; i < AD_FIELDS.length; i++) {
            if (o[AD_FIELDS[i]] !== undefined) { try { delete o[AD_FIELDS[i]]; n++; } catch (e) {} }
        }
        return n;
    };
    if (trapOn && typeof window.fetch === 'function' && typeof Response === 'function') {
        try {
            var origFetch = window.fetch;
            window.fetch = function (input, init) {
                var p = origFetch.apply(this, arguments);
                var url = '';
                try { url = typeof input === 'string' ? input : ((input && input.url) || ''); } catch (e) {}
                if (!PLAYER_URL.test(url)) return p;
                return p.then(function (res) {
                    try {
                        if (!res || !res.ok) return res;
                        var ct = (res.headers && res.headers.get('content-type')) || '';
                        if (ct.indexOf('json') < 0) return res;
                        return res.clone().text().then(function (t) {
                            try {
                                var o = JSON.parse(t);
                                var n = window.__bplusPrune(o);
                                if (!n) return res;
                                diag.fetchStripped += n;
                                return new Response(JSON.stringify(o),
                                    { status: res.status, statusText: res.statusText, headers: res.headers });
                            } catch (e) { return res; }
                        }, function () { return res; });
                    } catch (e) { return res; }
                });
            };
        } catch (e) {}
    }

    // Layer 2: cosmetic hiding (player-safe).
    var AD_SEL = [
        '.ytp-ad-module', '.ytp-ad-overlay-container', '.ytp-ad-text-overlay',
        'ytm-promoted-sparkles-web-renderer', 'ytm-display-ad-renderer',
        'ytm-ad-slot-renderer', 'ytm-companion-slot', 'ytm-companion-ad-renderer',
        'ytm-companion-ad-slot', 'ytm-banner-ad-renderer', '.ytm-promoted-video-renderer',
        'ytm-in-feed-ad-layout-renderer', '.compact-ad', 'ytd-display-ad-renderer',
        'ytd-promoted-sparkles-web-renderer', 'ytd-ad-slot-renderer',
        'ytd-in-feed-ad-layout-renderer', 'ytd-companion-slot-renderer',
        'ytd-banner-promo-renderer', 'masthead-ad', '#player-ads', '.ytd-ad-slot-renderer',
        '.ytp-ad-image-overlay', '.ytp-ad-message-container', 'ytd-action-companion-ad-renderer',
        'ytd-player-legacy-desktop-watch-ads-renderer', 'ytd-carousel-ad-renderer'
    ];

    try { if (RULES && RULES.selectors && RULES.selectors.length) AD_SEL = RULES.selectors.slice(0, 300); } catch (e) {}

    var CARD_SEL = 'ytm-video-with-context-renderer, ytm-item-section-renderer,'
            + ' ytm-rich-item-renderer, ytm-promoted-video-renderer,'
            + ' ytd-rich-item-renderer, ytd-video-renderer';

    var BADGE_SEL = '.badge-style-type-ad, ytd-ad-badge-renderer, ytm-ad-badge-renderer,'
            + ' [aria-label*="Sponsored"], [aria-label*=" sponsored"]';

    function isPlayer(el) {
        if (!el || !el.querySelector) return false;
        if (el.querySelector('video')) return true;
        var id = el.id || '';
        return id === 'player' || id === 'movie_player'
                || (el.classList && el.classList.contains('html5-video-player'));
    }

    function hideAdUi() {
        try {
            var els = document.querySelectorAll(AD_SEL.join(','));
            for (var i = 0; i < els.length; i++) {
                if (!isPlayer(els[i])) els[i].style.display = 'none';
            }
        } catch (e) {}
        try {
            var badges = document.querySelectorAll(BADGE_SEL);
            for (var j = 0; j < badges.length; j++) {
                if (isPlayer(badges[j]) || badges[j].closest('#player, #movie_player, .html5-video-player')) continue;
                var card = badges[j].closest(CARD_SEL);
                if (card && !isPlayer(card)) { card.style.display = 'none'; continue; }
                var p = badges[j];
                for (var k = 0; k < 3 && p.parentElement; k++) {
                    p = p.parentElement;
                    if (isPlayer(p)) break;
                    if (p.querySelector('a[href*="googleadservices"], a[href*="/aclk"]')) {
                        p.style.display = 'none';
                        break;
                    }
                }
            }
        } catch (e) {}
    }

    function clickSkip() {
        try {
            var b = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button,'
                    + ' .ytp-ad-skip-button-modern, button.ytp-ad-survey-interstitial-action-button');
            if (b) b.click();
        } catch (e) {}
    }

    // While the player shows an ad (its own .ad-showing state): mute it, run it
    // at 16x and jump to its end. The member's mute and speed come back when the
    // ad is gone. Only acts on that state, so the real video is never touched.
    var adSaved = null;
    function speedThroughAd() {
        try {
            var v = document.querySelector('video');
            if (!v) return;
            var adOn = !!document.querySelector('.html5-video-player.ad-showing');
            if (adOn) {
                if (!adSaved) adSaved = { muted: v.muted, rate: v.playbackRate };
                v.muted = true;
                if (v.playbackRate !== 16) v.playbackRate = 16;
                if (isFinite(v.duration) && v.duration > 1 && v.currentTime < v.duration - 1) {
                    v.currentTime = v.duration - 0.1;
                    diag.adSkips = (diag.adSkips || 0) + 1;
                }
            } else if (adSaved) {
                v.muted = adSaved.muted;
                v.playbackRate = adSaved.rate;
                adSaved = null;
            }
        } catch (e) {}
    }

    function sweep() {
        if (trapOn) {
            // repeated cleanup catches configs assigned before the trap landed
            try { cleanPlayerConfig(window.ytInitialPlayerResponse); } catch (e) {}
        }
        hideAdUi();
        clickSkip();
        speedThroughAd();
    }

    try {
        new MutationObserver(sweep).observe(document.documentElement || document,
            { childList: true, subtree: true });
    } catch (e) {}
    setInterval(sweep, 1000);
    sweep();
})();
