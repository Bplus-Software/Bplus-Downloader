/* B+ Downloader: YouTube content blocking (cosmetic + request-response filtering).
 * Standard content-blocker techniques: trap the page's own player config and
 * strip its ad fields, hide ad-flagged elements, press the Skip button YouTube
 * itself shows. No DRM, login or protection bypass. */
(function () {
    'use strict';
    if (window.__bplusYt) return;
    window.__bplusYt = true;

    var AD_KEYS = /"(adPlacements|adSlots|playerAds|adBreakHeartbeatParams|adBreakParams)"/g;

    function stripAds(text) {
        // rename ad fields so the player ignores them (uBO's replace= rules)
        return text.replace(AD_KEYS, '"no_ads"');
    }

    function cleanPlayerConfig(o) {
        if (!o || typeof o !== 'object') return o;
        try {
            delete o.adPlacements;
            delete o.playerAds;
            delete o.adSlots;
            delete o.adBreakHeartbeatParams;
            delete o.adBreakParams;
        } catch (e) {}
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
            if (window.ytplayer && window.ytplayer.config && window.ytplayer.config.args) {
                cleanPlayerConfig(window.ytplayer.config.args);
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
