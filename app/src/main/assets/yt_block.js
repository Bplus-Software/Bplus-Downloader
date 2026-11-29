/* B+ Downloader: YouTube cosmetic content blocking (fail-safe mode).
 * Only hides elements the site itself marks as ads and presses the Skip
 * button the player itself shows. No request rewriting, no page-config
 * changes: playback code paths are never touched. */
(function () {
    'use strict';
    if (window.__bplusYt) return;
    window.__bplusYt = true;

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

    // Feed card containers the badge sweep may climb to
    var CARD_SEL = 'ytm-video-with-context-renderer, ytm-item-section-renderer,'
            + ' ytm-rich-item-renderer, ytm-promoted-video-renderer,'
            + ' ytd-rich-item-renderer, ytd-video-renderer';

    var BADGE_SEL = '.badge-style-type-ad, ytd-ad-badge-renderer, ytm-ad-badge-renderer,'
            + ' [aria-label*="Sponsored"], [aria-label*=" sponsored"]';

    // Never hide anything that is or contains the video player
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
        // hide feed cards the site itself flags with a Sponsored/Ad badge;
        // climb at most 3 levels and never touch the player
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
        // press only the skip button the player itself renders
        try {
            var b = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button,'
                    + ' .ytp-ad-skip-button-modern, button.ytp-ad-survey-interstitial-action-button');
            if (b) b.click();
        } catch (e) {}
    }

    function sweep() {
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
