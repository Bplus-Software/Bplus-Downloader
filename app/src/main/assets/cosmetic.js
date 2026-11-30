/* B+ Downloader: cosmetic filtering from the filter lists. Hides elements the
 * lists mark as ads. Runs at document start. Content hiding only. */
(function () {
    'use strict';
    if (window.__bplusCos) return;
    var CFG = window.__bplusCfg;
    if (!CFG) return;
    var host = location.hostname;
    try { if (!CFG.on(host)) return; } catch (e) { return; }
    var sels;
    try { sels = JSON.parse(CFG.cosmetic(host)); } catch (e) { return; }
    if (!sels || !sels.length) return;
    window.__bplusCos = { selectors: sels.length, rules: 0, bad: 0 };
    var diag = window.__bplusCos;
    var sheet = null;
    try {
        sheet = new CSSStyleSheet();
        document.adoptedStyleSheets = (document.adoptedStyleSheets || []).concat([sheet]);
    } catch (e) { sheet = null; }
    var DECL = '{display:none!important}';
    var pending = [];
    function addGroup(list) {
        var css = list.join(',') + DECL;
        if (sheet) {
            try { sheet.insertRule(css, sheet.cssRules.length); diag.rules++; return true; } catch (e) {}
            return false;
        }
        pending.push(css);
        return true;
    }
    for (var i = 0; i < sels.length; i += 25) {
        var group = sels.slice(i, i + 25);
        if (!addGroup(group)) {
            // one bad selector invalidates a group: retry one by one
            for (var j = 0; j < group.length; j++) if (!addGroup([group[j]])) diag.bad++;
        }
    }
    if (!sheet && pending.length) {
        var put = function () {
            try {
                var st = document.createElement('style');
                st.textContent = pending.join('\n');
                (document.head || document.documentElement).appendChild(st);
                diag.rules = pending.length;
            } catch (e) {}
        };
        if (document.documentElement) put();
        else document.addEventListener('DOMContentLoaded', put);
    }
})();
