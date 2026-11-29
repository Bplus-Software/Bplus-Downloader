/* B+ Downloader: YouTube content blocking (cosmetic + request-response filtering).
 * Standard content-blocker techniques: trap the page's own player config and
 * strip its ad fields, hide ad-flagged elements, press the Skip button YouTube
 * itself shows. No DRM, login or protection bypass.
 * Fail-safe rule: a response is only altered when it parses as valid JSON,
 * looks like YouTube API data, and actually contains ad fields. Anything else
 * is passed through byte-for-byte. */
(function () {
    'use strict';
    if (window.__bplusYt) return;
    window.__bplusYt = true;

    var AD_FIELDS = ['adPlacements', 'adSlots', 'playerAds',
        'adBreakHeartbeatParams', 'adBreakParams'];
    var AD_KEYS = /"(adPlacements|adSlots|playerAds|adBreakHeartbeatParams|adBreakParams)"/g;

    function stripAds(text) {
        // rename ad fields so the player ignores them (uBO's replace= rules)
        return text.replace(AD_KEYS, '"no_ads"');
    }

    function removeAdFields(o) {
        var changed = false;
        for (var i = 0; i < AD_FIELDS.length; i++) {
            if (o[AD_FIELDS[i]] !== undefined) {
                try { delete o[AD_FIELDS[i]]; changed = true; } catch (e) {}
            }
        }
        return changed;
    }

    /**
     * Parse, validate and clean a YouTube API response body.
     * Returns the cleaned JSON string, or null when the body must be left
     * untouched (not JSON, not a YouTube API shape, or no ad fields present).
     */
    function cleanBody(body) {
        if (typeof body !== 'string') return null;
        if (body.indexOf('"adPlacements"') < 0 && body.indexOf('"playerAds"') < 0
                && body.indexOf('"adSlots"') < 0
                && body.indexOf('"adBreakHeartbeatParams"') < 0) return null;
        var o;
        try { o = JSON.parse(body); } catch (e) { return null; }
        if (!o || typeof o !== 'object' || Array.isArray(o)) return null;
        // only alter objects that look like YouTube API data
        if (o.videoDetails === undefined && o.responseContext === undefined
                && o.contents === undefined && o.streamingData === undefined) return null;
        var changed = removeAdFields(o);
        if (o.playerResponse && typeof o.playerResponse === 'object'
                && !Array.isArray(o.playerResponse)) {
            if (removeAdFields(o.playerResponse)) changed = true;
        }
        if (!changed) return null;
        try { return JSON.stringify(o); } catch (e) { return null; }
    }

    function cleanPlayerConfig(o) {
        if (!o || typeof o !== 'object') return o;
        removeAdFields(o);
        return o;
    }

    // Trap the initial player config: strip ad fields the instant YouTube's own
    // inline script assigns it, before the player can read it.
    (function trapInitialPlayerResponse() {
        var val = window.ytInitialPlayerResponse;
        try {
            Object.defineProperty(window, 'ytInitialPlayerResponse', {
                configurable: true,
                enumerable: true,
                get: function () { return val; },
                set: function (v) { val = cleanPlayerConfig(v); }
            });
        } catch (e) {}
    })();

    function clearPlayerAds() {
        try {
            cleanPlayerConfig(window.ytInitialPlayerResponse);
            var cfg = window.yt && window.yt.config_;
            if (cfg) {
                cleanPlayerConfig(cfg.PLAYER_VARS);
                cleanPlayerConfig(cfg.PLAYER_CONFIG);
            }
        } catch (e) {}
    }

    // Wrap fetch: clean player-API responses before the page sees them.
    // The rebuilt response drops content-encoding/content-length, because the
    // body we hand back is already decoded.
    try {
        var origFetch = window.fetch;
        if (origFetch) {
            window.fetch = function () {
                var p = origFetch.apply(this, arguments);
                return p.then(function (resp) {
                    try {
                        var url = resp.url || '';
                        if (url.indexOf('/youtubei/') < 0) return resp;
                        return resp.clone().text().then(function (body) {
                            var clean = cleanBody(body);
                            if (clean === null) return resp; // fail safe: untouched
                            var headers = new Headers(resp.headers);
                            headers.delete('content-encoding');
                            headers.delete('content-length');
                            return new Response(clean, {
                                status: resp.status,
                                statusText: resp.statusText,
                                headers: headers
                            });
                        }).catch(function () { return resp; });
                    } catch (e) { return resp; }
                }).catch(function (e) { throw e; });
            };
        }
    } catch (e) {}

    // Wrap XMLHttpRequest the same way: both responseText and response must
    // mirror the real values, cleaned only when valid.
    try {
        var origOpen = XMLHttpRequest.prototype.open;
        var origSend = XMLHttpRequest.prototype.send;
        var rtDesc = Object.getOwnPropertyDescriptor(
            XMLHttpRequest.prototype, 'responseText');
        var rDesc = Object.getOwnPropertyDescriptor(
            XMLHttpRequest.prototype, 'response');
        XMLHttpRequest.prototype.open = function (method, url) {
            this.__bplusUrl = url || '';
            return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function () {
            var xhr = this;
            var url = xhr.__bplusUrl || '';
            if (url.indexOf('/youtubei/') >= 0 && rtDesc && rtDesc.get && rDesc && rDesc.get) {
                try {
                    Object.defineProperty(xhr, 'responseText', {
                        get: function () {
                            var t = rtDesc.get.call(xhr);
                            if (typeof t !== 'string') return t;
                            var clean = cleanBody(t);
                            return clean !== null ? clean : t;
                        }
                    });
                    Object.defineProperty(xhr, 'response', {
                        get: function () {
                            var r = rDesc.get.call(xhr);
                            if (typeof r === 'string') {
                                var clean = cleanBody(r);
                                return clean !== null ? clean : r;
                            }
                            if (r && typeof r === 'object' && !Array.isArray(r)) {
                                removeAdFields(r); // parsed JSON object: clean in place
                            }
                            return r;
                        }
                    });
                } catch (e) {}
            }
            return origSend.apply(xhr, arguments);
        };
    } catch (e) {}

    var AD_SEL = [
        '.ytp-ad-module', '.ytp-ad-overlay-container', '.ytp-ad-text-overlay',
        'ytm-promoted-sparkles-web-renderer', 'ytm-display-ad-renderer',
        'ytm-ad-slot-renderer', 'ytm-companion-slot', 'ytm-companion-ad-renderer',
        'ytm-companion-ad-slot', 'ytm-banner-ad-renderer', '.ytm-promoted-video-renderer',
        'ytm-in-feed-ad-layout-renderer', '.compact-ad', 'ytd-display-ad-renderer',
        'ytd-promoted-sparkles-web-renderer', 'ytd-ad-slot-renderer',
        'ytd-in-feed-ad-layout-renderer', 'ytd-companion-slot-renderer',
        'ytd-banner-promo-renderer', 'masthead-ad', '#player-ads', '.ytd-ad-slot-renderer'
    ];

    // Containers that hold a feed/watch card, climbed when the site flags it as an ad
    var CARD_SEL = 'ytm-video-with-context-renderer, ytm-item-section-renderer,'
            + ' ytm-rich-item-renderer, ytm-promoted-video-renderer,'
            + ' ytd-rich-item-renderer, ytd-video-renderer,'
            + ' ytm-companion-ad-renderer, ytm-companion-slot';

    var BADGE_SEL = '.badge-style-type-ad, ytd-ad-badge-renderer, ytm-ad-badge-renderer,'
            + ' [aria-label*="Sponsored"], [aria-label*=" sponsored"]';

    function hideAdUi() {
        try {
            var els = document.querySelectorAll(AD_SEL.join(','));
            for (var i = 0; i < els.length; i++) els[i].style.display = 'none';
        } catch (e) {}
        // hide any card the site itself flags with a Sponsored/Ad badge
        try {
            var badges = document.querySelectorAll(BADGE_SEL);
            for (var j = 0; j < badges.length; j++) {
                var card = badges[j].closest(CARD_SEL);
                if (card) { card.style.display = 'none'; continue; }
                var p = badges[j];
                for (var k = 0; k < 5 && p.parentElement; k++) {
                    p = p.parentElement;
                    if (p.querySelector('a[href*="/watch"], a[href*="googleadservices"]')) {
                        p.style.display = 'none';
                        break;
                    }
                }
            }
        } catch (e) {}
    }

    function clickSkip() {
        // press only the skip button the player itself renders
        try {
            var b = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button,'
                    + ' .ytp-ad-skip-button-modern, button.ytp-ad-survey-interstitial-action-button');
            if (b) b.click();
        } catch (e) {}
    }

    function sweep() {
        clearPlayerAds();
        hideAdUi();
        clickSkip();
    }

    try {
        new MutationObserver(sweep).observe(document.documentElement || document,
            { childList: true, subtree: true });
    } catch (e) {}
    setInterval(sweep, 1000);
    sweep();
})();
