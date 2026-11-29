/* B+ Downloader: YouTube content blocking (cosmetic + request-response filtering).
 * Standard content-blocker techniques: hide ad elements, strip ad fields from
 * the page's own player data, and press the Skip button YouTube itself shows.
 * No DRM, login or protection bypass. */
(function () {
    'use strict';
    if (window.__bplusYt) return;
    window.__bplusYt = true;

    var AD_KEYS = /"(adPlacements|adSlots|playerAds)"/g;

    function stripAds(text) {
        // rename ad fields so the player ignores them (uBO's replace= rules)
        return text.replace(AD_KEYS, '"no_ads"');
    }

    function clearPlayerAds() {
        try {
            var pr = window.ytInitialPlayerResponse;
            if (pr) {
                if (pr.adPlacements) pr.adPlacements = undefined;
                if (pr.playerAds) pr.playerAds = undefined;
                if (pr.adSlots) pr.adSlots = undefined;
            }
            if (window.yt && window.yt.config_ && window.yt.config_.PLAYER_VARS) {
                var pv = window.yt.config_.PLAYER_VARS;
                if (pv.adPlacements) pv.adPlacements = undefined;
            }
        } catch (e) {}
    }

    // Wrap fetch: rewrite player-API responses before the page sees them.
    try {
        var origFetch = window.fetch;
        if (origFetch) {
            window.fetch = function () {
                var p = origFetch.apply(this, arguments);
                return p.then(function (resp) {
                    try {
                        var url = resp.url || '';
                        if (url.indexOf('/youtubei/') < 0 && url.indexOf('/watch') < 0) return resp;
                        return resp.clone().text().then(function (body) {
                            if (body.indexOf('"adPlacements"') < 0 && body.indexOf('"playerAds"') < 0
                                    && body.indexOf('"adSlots"') < 0) return resp;
                            var clean = stripAds(body);
                            return new Response(clean, {
                                status: resp.status,
                                statusText: resp.statusText,
                                headers: resp.headers
                            });
                        }).catch(function () { return resp; });
                    } catch (e) { return resp; }
                }).catch(function (e) { throw e; });
            };
        }
    } catch (e) {}

    // Wrap XMLHttpRequest the same way.
    try {
        var origOpen = XMLHttpRequest.prototype.open;
        var origSend = XMLHttpRequest.prototype.send;
        XMLHttpRequest.prototype.open = function (method, url) {
            this.__bplusUrl = url || '';
            return origOpen.apply(this, arguments);
        };
        XMLHttpRequest.prototype.send = function () {
            var xhr = this;
            var url = xhr.__bplusUrl || '';
            if (url.indexOf('/youtubei/') >= 0) {
                try {
                    var desc = Object.getOwnPropertyDescriptor(
                        XMLHttpRequest.prototype, 'responseText');
                    Object.defineProperty(xhr, 'responseText', {
                        get: function () {
                            var t = desc.get.call(xhr);
                            return typeof t === 'string' ? stripAds(t) : t;
                        }
                    });
                    Object.defineProperty(xhr, 'response', {
                        get: function () {
                            var r = xhr.__bplusRaw;
                            if (r === undefined) return r;
                            return typeof r === 'string' ? stripAds(r) : r;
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
        'ytm-ad-slot-renderer', 'ytm-companion-slot', '.ytm-promoted-video-renderer',
        'ytm-in-feed-ad-layout-renderer', '.compact-ad', 'ytd-display-ad-renderer',
        'ytd-promoted-sparkles-web-renderer', 'ytd-ad-slot-renderer',
        'ytd-in-feed-ad-layout-renderer', '#player-ads', '.ytd-ad-slot-renderer'
    ];

    function hideAdUi() {
        try {
            var els = document.querySelectorAll(AD_SEL.join(','));
            for (var i = 0; i < els.length; i++) els[i].style.display = 'none';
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
