(function () {
    'use strict';

    function injectInitialHideStyle() {
        try {
            var root = document.head || document.documentElement;
            if (!root) {
                setTimeout(injectInitialHideStyle, 16);
                return;
            }
            if (document.getElementById('ysp-tv-initial-hide')) return;
            var style = document.createElement('style');
            style.id = 'ysp-tv-initial-hide';
            style.textContent = [
                'html, body { margin: 0 !important; padding: 0 !important; background: #000 !important; overflow: hidden !important; }',
                'body > *:not(#app), header, .header, .top-nav, .nav, .ysp-header, .header-box, .pc-header,',
                '.tv-main-con-r, .tv-zhan, .footer, footer, .own-toast, .tv-home-list > div:not(:first-child) {',
                '  display: none !important; opacity: 0 !important; visibility: hidden !important;',
                '}'
            ].join('\n');
            root.appendChild(style);
        } catch (e) {}
    }
    injectInitialHideStyle();

    function execInPageWorld(code) {
        if (!code) return;
        try {
            var root = document.head || document.documentElement;
            if (!root) {
                setTimeout(function () { execInPageWorld(code); }, 30);
                return;
            }
            var script = document.createElement('script');
            script.textContent = code;
            root.appendChild(script);
            if (script.parentNode) {
                script.parentNode.removeChild(script);
            }
        } catch (e) {}
    }

    var port = null;
    try {
        port = browser.runtime.connectNative('yspBridge');
    } catch (e) {
        return;
    }

    port.onMessage.addListener(function (msg) {
        if (!msg || typeof msg !== 'object') return;
        if (msg.type === 'EVAL' && typeof msg.code === 'string') {
            execInPageWorld(msg.code);
        }
    });

    window.addEventListener('message', function (event) {
        if (event.source !== window) return;
        var data = event.data;
        if (!data || typeof data !== 'object' || data.__yspFromPage !== true) return;
        try {
            port.postMessage(data);
        } catch (e) {}
    });

    try {
        port.postMessage({
            __yspFromPage: true,
            method: 'onBridgeReady',
            url: String(window.location.href || '')
        });
    } catch (e) {}
})();
