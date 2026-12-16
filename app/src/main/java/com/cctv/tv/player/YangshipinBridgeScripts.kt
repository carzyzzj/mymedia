package com.cctv.tv.player

import com.cctv.tv.data.BridgeProfileStore
import com.cctv.tv.model.ChannelCategory
import com.cctv.tv.model.QualityOption
import com.cctv.tv.model.TvChannel
import org.json.JSONObject

object YangshipinBridgeScripts {

    const val INITIAL_LOAD_TIMEOUT_MS = 45_000L
    const val LOAD_TIMEOUT_MS = 28_000L

    const val WAKE_WATCHDOG_TIMEOUT_MS = 20_000L

    fun buildCoreInjectJs(
        generation: Int,
        preferredFn: String,
        preferredLabel: String,
    ): String {
        val prefFnJson = JSONObject.quote(preferredFn)
        val prefLabelJson = JSONObject.quote(preferredLabel)
        val profileJs = BridgeProfileStore.currentJsLiteral()
        return """            (function() {
                var P = window.__yspProfile || $profileJs;
                window.__yspProfile = P;
                var GA = P.g[0], GB = P.g[1], FA = P.f, QA = P.q, EA = P.epg;
                window.__yspGen = $generation;
                if (typeof window.__yspSwitchAt === 'undefined') window.__yspSwitchAt = 0;
                if (typeof window.__yspPrevSrc === 'undefined') window.__yspPrevSrc = '';
                if (typeof window.__yspExpectedStreamId === 'undefined') window.__yspExpectedStreamId = '';
                if (typeof window.__yspReportedGen === 'undefined') window.__yspReportedGen = -1;
                if (typeof window.__yspFallbackReportedGen === 'undefined') window.__yspFallbackReportedGen = -1;
                if (typeof window.__yspAutoRetries === 'undefined') window.__yspAutoRetries = 0;
                if (typeof window.__yspLastRetryAt === 'undefined') window.__yspLastRetryAt = 0;
                if (typeof window.__yspPreferredFn === 'undefined') window.__yspPreferredFn = $prefFnJson;
                if (typeof window.__yspPreferredLabel === 'undefined') window.__yspPreferredLabel = $prefLabelJson;
                if (typeof window.__yspQualitySwitchedKey === 'undefined') window.__yspQualitySwitchedKey = '';
                if (typeof window.__yspPendingQualityFn === 'undefined') window.__yspPendingQualityFn = '';
                if (typeof window.__yspPendingQualityAt === 'undefined') window.__yspPendingQualityAt = 0;
                if (typeof window.__yspLastQualityStateKey === 'undefined') window.__yspLastQualityStateKey = '';
                if (typeof window.__yspQualityTryCount === 'undefined') window.__yspQualityTryCount = 0;
                if (typeof window.__yspQualityTriedAt === 'undefined') window.__yspQualityTriedAt = 0;
                if (typeof window.__yspQualityFailedFn === 'undefined') window.__yspQualityFailedFn = '';
                if (typeof window.__yspPrevVideo === 'undefined') window.__yspPrevVideo = null;
                if (typeof window.__yspEngineChecked === 'undefined') window.__yspEngineChecked = false;

                var STYLE_ID = 'ysp-tv-fullscreen-style';
                if (!document.getElementById(STYLE_ID)) {
                    var style = document.createElement('style');
                    style.id = STYLE_ID;
                    style.textContent = [
                        'html, body, #app, .tv-home, .tv-home-list, .tv, .tv-main, .tv-main-con, .tv-main-con-l {',
                        '  margin: 0 !important; padding: 0 !important;',
                        '  width: 100vw !important; height: 100vh !important;',
                        '  max-width: none !important; max-height: none !important;',
                        '  overflow: hidden !important; background: #000 !important;',
                        '}',
                        'body > *:not(#app), .own-toast,',
                        'header, .header, .top-nav, .nav, .ysp-header, .header-box, .pc-header,',
                        '.tv-main-con-r, .tv-zhan, .footer, footer, .el-message, .ant-message,',
                        '.tv-home-list > div:not(:first-child),',
                        '.y-full, .y-full-control, .y-full-bg, .video-status-tip,',
                        '.volume-muted-tip-container, .loading.black-bg,',
                        '.vjs-control-bar, .vjs-big-play-button, .vjs-loading-spinner, .vjs-text-track-display {',
                        '  display: none !important; opacity: 0 !important; visibility: hidden !important; pointer-events: none !important;',
                        '}',
                        '.loading1.black-bg {',
                        '  opacity: 0 !important; visibility: hidden !important; pointer-events: none !important;',
                        '}',
                        '.tv-main-con-l-vid {',
                        '  position: fixed !important; top: 0 !important; left: 0 !important;',
                        '  right: 0 !important; bottom: 0 !important;',
                        '  width: 100vw !important; height: 100vh !important;',
                        '  z-index: 2147483640 !important; background: #000 !important;',
                        '  margin: 0 !important; padding: 0 !important;',
                        '}',
                        '.tv-main-con-l-vid .c-container, .tv-main-con-l-vid .video-con {',
                        '  position: fixed !important; top: 0 !important; left: 0 !important;',
                        '  width: 100vw !important; height: 100vh !important;',
                        '  background: #000 !important; margin: 0 !important; padding: 0 !important;',
                        '}',
                        '.tv-main-con-l-vid video, video[id^="myvideo"] {',
                        '  position: fixed !important; top: 0 !important; left: 0 !important;',
                        '  width: 100vw !important; height: 100vh !important;',
                        '  max-width: none !important; max-height: none !important;',
                        '  object-fit: contain !important; background: #000 !important;',
                        '  z-index: 2147483641 !important;',
                        '}'
                    ].join('\n');
                    (document.head || document.documentElement).appendChild(style);
                }

                window.__yspFindTvVm = function() {
                    var cached = window.__yspTvVmCache;
                    if (cached && cached[GA] && cached[GA].length) return cached;
                    var roots = [], all = document.querySelectorAll('*'), i;
                    for (i = 0; i < all.length; i++) {
                        var v = all[i].__vue__;
                        if (!v) continue;
                        var root = v;
                        for (var hop = 0; hop < 50 && root.${'$'}root && root.${'$'}root !== root; hop++) root = root.${'$'}root;
                        if (roots.indexOf(root) < 0) roots.push(root);
                    }
                    for (i = 0; i < roots.length; i++) {
                        var queue = [roots[i]], seen = [];
                        while (queue.length) {
                            var cur = queue.shift();
                            if (!cur || seen.indexOf(cur) >= 0) continue;
                            seen.push(cur);
                            if (Array.isArray(cur[GA]) || Array.isArray(cur[GB])) {
                                window.__yspTvVmCache = cur;
                                return cur;
                            }
                            var kids = cur.${'$'}children || [];
                            for (var c = 0; c < kids.length; c++) queue.push(kids[c]);
                        }
                    }
                    window.__yspTvVmCache = null;
                    return null;
                };

                function getBridge() {
                    return window.__yspBridge || window.AndroidTvBridge || null;
                }

                function notifyState(state, detail) {
                    try {
                        var bridge = getBridge();
                        if (bridge && bridge.onPlayerState) {
                            bridge.onPlayerState(window.__yspGen, state, detail || '');
                        }
                    } catch (e) {}
                }

                function pushChannelsIfReady() {
                    try {
                        var bridge = getBridge();
                        if (!bridge || !bridge.onChannelsJson) return;
                        var vm = window.__yspFindTvVm();
                        var cctv = [];
                        var weishi = [];

                        if (vm && ((vm[GA] && vm[GA].length) || (vm[GB] && vm[GB].length))) {
                            var mapVmItem = function(item, idx) {
                                return {
                                    pid: String(item[FA.pid] || ''),
                                    name: String(item[FA.name] || ''),
                                    logo: String(item[FA.logo] || ''),
                                    streamId: String(item[FA.streamId] || ''),
                                    isVip: !!item[FA.vip],
                                    isLimitedFree: !!item[FA.free],
                                    domIndex: idx
                                };
                            };
                            cctv = (vm[GA] || []).map(mapVmItem);
                            weishi = (vm[GB] || []).map(mapVmItem);
                        } else {
                            var parseDomList = function(sel) {
                                var nodes = document.querySelectorAll(sel);
                                var out = [];
                                for (var i = 0; i < nodes.length; i++) {
                                    var el = nodes[i];
                                    var tagEl = el.querySelector('.tv-main-con-r-list-left-tag');
                                    var tagText = tagEl ? (tagEl.textContent || '') : '';
                                    var fullText = (el.textContent || '').trim();
                                    if (!fullText) continue;
                                    out.push({
                                        pid: '',
                                        name: fullText,
                                        logo: '',
                                        streamId: '',
                                        isVip: tagText.indexOf('VIP') >= 0,
                                        isLimitedFree: tagText.indexOf('限免') >= 0,
                                        domIndex: i
                                    });
                                }
                                return out;
                            };
                            cctv = parseDomList('.tv-main-con-r-list-left-imga');
                            weishi = parseDomList('.tv-main-con-r-list-left-imgb');
                        }

                        if (cctv.length === 0 && weishi.length === 0) return;

                        var buildSigPart = function(list) {
                            var parts = [];
                            for (var s = 0; s < list.length; s++) {
                                parts.push(
                                    (list[s][FA.pid] || '') + '/' + (list[s][FA.name] || '')
                                    + '/' + (list[s][FA.vip] ? 1 : 0)
                                    + (list[s][FA.free] ? 1 : 0)
                                );
                            }
                            return parts.join(',');
                        };
                        var sig = cctv.length + ':' + buildSigPart(cctv) + '|' + weishi.length + ':' + buildSigPart(weishi);
                        if (window.__yspLastChanSig === sig) return;
                        window.__yspLastChanSig = sig;
                        bridge.onChannelsJson(sig, JSON.stringify({ cctv: cctv, weishi: weishi }));
                    } catch (e) {}
                }

                function pushNowPlaying() {
                    try {
                        var bridge = getBridge();
                        if (!bridge || !bridge.onNowPlaying) return;
                        var vm = window.__yspFindTvVm();
                        if (!vm || !vm[EA.index]) return;
                        var pid = String(vm[EA.index][FA.pid] || '');
                        if (!pid) return;
                        var title = String(vm[EA.now] || '').trim();
                        var startTime = '';
                        if (Array.isArray(vm[EA.path])) {
                            for (var i = 0; i < vm[EA.path].length; i++) {
                                if (String(vm[EA.path][i][EA.status]) === '2') {
                                    startTime = String(vm[EA.path][i][EA.start] || '').trim();
                                    if (!title && vm[EA.path][i][EA.title]) {
                                        title = String(vm[EA.path][i][EA.title]).trim();
                                    }
                                    break;
                                }
                            }
                        }
                        if (!title) {
                            var domTitle = document.querySelector('.tv-zhan-title');
                            if (domTitle) title = (domTitle.textContent || '').trim();
                        }
                        if (!title || title === String(vm[EA.index][FA.name] || '').trim()) return;
                        var formatted = startTime ? (startTime + '  ' + title) : title;
                        var key = pid + '|' + formatted;
                        if (window.__yspLastEpgKey === key) return;
                        window.__yspLastEpgKey = key;
                        bridge.onNowPlaying(pid, formatted);
                    } catch (e) {}
                }

                function vipQualityFallback() {
                    var pref = String(window.__yspPreferredFn || '');
                    if (pref !== 'fhd' && pref !== 'vr_4k') return false;
                    window.__yspPreferredFn = 'hd';
                    window.__yspPreferredLabel = '高清 540P';
                    window.__yspQualitySwitchedKey = '';
                    window.__yspQualityTryCount = 0;
                    window.__yspQualityFailedFn = '';
                    window.__yspPendingQualityFn = '';
                    return true;
                }

                function checkVipOverlay() {
                    try {
                        var vipEl = document.querySelector('.loading1.black-bg');
                        if (vipEl && vipEl.style.display !== 'none') {
                            var txt = (vipEl.textContent || '').trim();
                            if (txt.indexOf('VIP') >= 0 || txt.indexOf('会员') >= 0 || txt.indexOf('版权') >= 0) {

                                if (vipQualityFallback()) {
                                    if (window.__yspFallbackReportedGen !== window.__yspGen) {
                                        window.__yspFallbackReportedGen = window.__yspGen;
                                        notifyState('QUALITY_FALLBACK', '该画质需要会员，已切回 高清 540P');
                                    }
                                    return false;
                                }
                                if (window.__yspReportedGen !== window.__yspGen) {
                                    window.__yspReportedGen = window.__yspGen;
                                    notifyState('VIP_REQUIRED', txt.indexOf('版权') >= 0 ? '该时段暂无网络直播版权' : '该频道为央视频 VIP 会员专享频道');
                                }
                                return true;
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function checkPlayerRetryError() {
                    try {
                        var root = document.querySelector('.tv-main-con-l-vid');
                        if (!root) return false;
                        var rootText = root.textContent || '';
                        if (rootText.indexOf('点击重试') < 0 && rootText.indexOf('请求数据错误') < 0) {
                            return false;
                        }
                        var now = Date.now();
                        if (now - (window.__yspLastRetryAt || 0) < 2000) return true;
                        window.__yspLastRetryAt = now;
                        window.__yspAutoRetries = (window.__yspAutoRetries || 0) + 1;

                        if (window.__yspAutoRetries <= 3) {
                            var nodes = root.querySelectorAll('div, button, span, a');
                            for (var i = 0; i < nodes.length; i++) {
                                var el = nodes[i];
                                if (el.children.length === 0 && (el.textContent || '').trim() === '点击重试') {
                                    try { el.click(); } catch (e) {}
                                    break;
                                }
                            }
                            try {
                                var vm = window.__yspFindTvVm ? window.__yspFindTvVm() : null;
                                if (vm && typeof vm.init === 'function') vm.init();
                            } catch (e2) {}
                        } else if (window.__yspReportedGen !== window.__yspGen) {
                            window.__yspReportedGen = window.__yspGen;
                            notifyState('ERROR', '央视频直播数据请求失败，请按确认键重新加载或切换其他频道');
                        }
                        return true;
                    } catch (e) {}
                    return false;
                }

                function findTargetQualityItem(list) {
                    if (!Array.isArray(list) || list.length === 0) return null;
                    if (window.__yspPreferredFn) {
                        for (var a = 0; a < list.length; a++) {
                            if (String(list[a][QA.fn]) === window.__yspPreferredFn) return list[a];
                        }
                    }
                    if (window.__yspPreferredLabel) {
                        var wantUpper = String(window.__yspPreferredLabel).trim().toUpperCase();
                        for (var b = 0; b < list.length; b++) {
                            var full = (String(list[b][QA.cname] || '') + ' ' + String(list[b][QA.name] || '')).trim().toUpperCase();
                            if (full === wantUpper) return list[b];
                        }
                    }
                    // 默认档位：720P（2GB 盒子上 1080P 会反复缓冲，540P 又偏糊）
                    for (var m = 0; m < list.length; m++) {
                        var combined720 = (String(list[m].cname || '') + ' ' + String(list[m][QA.name] || '')).toUpperCase();
                        if (combined720.indexOf('720') >= 0) return list[m];
                    }
                    for (var i = 0; i < list.length; i++) {
                        var cn = String(list[i].cname || '').trim();
                        var nm = String(list[i][QA.name] || '').trim().toUpperCase();
                        if (cn.indexOf('高清') >= 0 && nm.indexOf('540') >= 0) return list[i];
                    }
                    for (var j = 0; j < list.length; j++) {
                        var combined = (String(list[j][QA.cname] || '') + ' ' + String(list[j][QA.name] || '')).toUpperCase();
                        if (combined.indexOf('540') >= 0) return list[j];
                    }
                    for (var k = 0; k < list.length; k++) {
                        var combined3 = (String(list[k][QA.cname] || '') + ' ' + String(list[k][QA.name] || '')).toUpperCase();
                        if (combined3.indexOf('标清') >= 0 || combined3.indexOf('480') >= 0) return list[k];
                    }
                    for (var n = 0; n < list.length; n++) {
                        if (String(list[n].cname || '').indexOf('高清') >= 0) return list[n];
                    }
                    return null;
                }

                function enforcePreferredQuality() {
                    try {
                        var vm = window.__yspFindTvVm ? window.__yspFindTvVm() : null;
                        var player = vm && vm.${'$'}refs ? vm.${'$'}refs[P.q.player] : null;
                        if (!player) return false;

                        if (!player.__yspQualityPatched && typeof player.getLiveUrlsByVid === 'function') {
                            player.__yspQualityPatched = true;
                            var origGetLiveUrls = player.getLiveUrlsByVid;
                            player.getLiveUrlsByVid = function(pid, vid, defn, adjust) {
                                var chosenDefn = defn;
                                var chosenAdjust = adjust;
                                if ((!chosenDefn || chosenDefn === 'fhd') && window.__yspPreferredFn) {
                                    chosenDefn = window.__yspPreferredFn;
                                    if (typeof chosenAdjust === 'undefined') chosenAdjust = 1;
                                }
                                return origGetLiveUrls.call(this, pid, vid, chosenDefn, chosenAdjust);
                            };
                        }

                        var controlBar = player[QA.poster] && player[QA.poster].${'$'}refs
                            ? player[QA.poster].${'$'}refs[QA.bar]
                            : null;
                        var qList = (controlBar && Array.isArray(controlBar[QA.list]) && controlBar[QA.list].length > 0)
                            ? controlBar[QA.list]
                            : (player.videoInfo && Array.isArray(player.videoInfo.definition) ? player.videoInfo.definition : null);
                        if (!qList || qList.length === 0) return false;

                        var qActiveKey = (controlBar && typeof controlBar[QA.active] !== 'undefined') ? QA.active : 'qualityNum';
                        var activeFn = String((controlBar && controlBar[qActiveKey]) || player.currDef || '');
                        var target = findTargetQualityItem(qList);
                        if (target && target[QA.fn]) {
                            var targetFn = String(target[QA.fn]);
                            if (!window.__yspPreferredFn) {
                                window.__yspPreferredFn = targetFn;
                            }
                            var curPid = String((vm[EA.index] && vm[EA.index][FA.pid]) || '');
                            var switchKey = curPid + ':' + targetFn;

                            if (activeFn === targetFn) {

                                window.__yspQualitySwitchedKey = switchKey;
                                window.__yspQualityTryCount = 0;
                                window.__yspQualityFailedFn = '';
                            } else if (window.__yspQualityFailedFn !== switchKey) {
                                if (window.__yspQualitySwitchedKey !== switchKey) {
                                    window.__yspQualitySwitchedKey = switchKey;
                                    window.__yspQualityTryCount = 0;
                                }
                                var qualityTries = window.__yspQualityTryCount || 0;
                                var qualityStale = (Date.now() - (window.__yspQualityTriedAt || 0)) > 5000;

                                if (qualityTries < 2 && qualityStale) {
                                    window.__yspQualityTryCount = qualityTries + 1;
                                    window.__yspQualityTriedAt = Date.now();
                                    window.__yspPendingQualityFn = targetFn;
                                    window.__yspPendingQualityAt = Date.now();
                                    var qualityIssued = false;
                                    if (controlBar && typeof controlBar[QA.setter] === 'function') {
                                        controlBar[QA.setter](target);
                                        qualityIssued = true;
                                    } else if (typeof player.onChangeQuality === 'function') {
                                        player.onChangeQuality(target);
                                        qualityIssued = true;
                                    }
                                    if (qualityIssued) return true;
                                }
                                if (qualityTries >= 2 && qualityStale) {

                                    window.__yspQualityFailedFn = switchKey;
                                    window.__yspPendingQualityFn = '';
                                }
                            }
                        }

                        if (window.__yspPendingQualityFn && activeFn === window.__yspPendingQualityFn) {
                            window.__yspPendingQualityFn = '';
                        }

                        var serialized = [];
                        var activeLabel = '';
                        for (var m = 0; m < qList.length; m++) {
                            var fnStr = String(qList[m][QA.fn] || '').trim();
                            var lbl = (String(qList[m][QA.cname] || '') + ' ' + String(qList[m][QA.name] || '')).trim();
                            if (!fnStr || !lbl) continue;
                            serialized.push({ fn: fnStr, label: lbl });
                            if (fnStr === activeFn) activeLabel = lbl;
                        }
                        var bridge = getBridge();
                        if (serialized.length > 0 && bridge && bridge.onQualityState) {
                            var stateKey = activeFn + '|' + activeLabel + '|' + serialized.map(function(x){ return x[QA.fn] + ':' + x.label; }).join(',');
                            if (window.__yspLastQualityStateKey !== stateKey) {
                                window.__yspLastQualityStateKey = stateKey;
                                bridge.onQualityState(activeFn, activeLabel, JSON.stringify(serialized));
                            }
                        }
                    } catch (e) {}
                    return false;
                }

                function enforceVideoFullscreen() {
                    pushChannelsIfReady();
                    pushNowPlaying();
                    var justSwitchedQuality = enforcePreferredQuality();
                    if (checkVipOverlay()) return;
                    if (checkPlayerRetryError()) return;

                    var video = document.querySelector('.tv-main-con-l-vid video')
                        || document.querySelector('video[id^="' + P.vid + '"]')
                        || document.querySelector('video');
                    if (!video) return;

                    video.controls = false;
                    video.setAttribute('playsinline', 'true');
                    video.setAttribute('webkit-playsinline', 'true');

                    var waitingQuality = justSwitchedQuality || (
                        window.__yspPendingQualityFn && (Date.now() - (window.__yspPendingQualityAt || 0) < 5500)
                    );
                    if (waitingQuality) return;

                    var curSrc = video.currentSrc || video.src || '';
                    var elapsed = Date.now() - (window.__yspSwitchAt || 0);
                    var videoRecreated = !!window.__yspPrevVideo && video !== window.__yspPrevVideo;
                    var matchesNewChannel = (window.__yspSwitchAt === 0)
                        || (window.__yspExpectedStreamId && video.id === (P.vid + window.__yspExpectedStreamId))
                        || (curSrc && curSrc !== window.__yspPrevSrc && elapsed >= 450)

                        || (videoRecreated && elapsed >= 2400);

                    if (!video.__yspTvBound) {
                        video.__yspTvBound = true;
                        video.addEventListener('playing', function() {
                            if (video.muted) {
                                try { video.muted = false; video.volume = 1.0; } catch (e) {}
                            }
                        });
                        video.addEventListener('waiting', function() {
                            notifyState('BUFFERING', 'waiting');
                        });
                    }

                    if (matchesNewChannel && !video.paused && video.readyState >= 2 && video.videoWidth > 0) {
                        if (video.muted) {
                            try { video.muted = false; video.volume = 1.0; } catch (e) {}
                        }
                        if (window.__yspReportedGen !== window.__yspGen) {
                            window.__yspReportedGen = window.__yspGen;
                            notifyState('PLAYING', video.videoWidth + 'x' + video.videoHeight);
                        }
                    } else if (matchesNewChannel && video.paused && video.readyState >= 2) {
                        try {
                            video.muted = false;
                            video.volume = 1.0;
                            var p = video.play();
                            if (p && p.catch) {
                                p.catch(function() {
                                    video.muted = true;
                                    video.play().then(function() {
                                        setTimeout(function() {
                                            try { video.muted = false; video.volume = 1.0; } catch (e) {}
                                        }, 400);
                                    }).catch(function() {});
                                });
                            }
                        } catch (e) {}
                    }
                }

                if (!window.__yspEngineChecked) {
                    window.__yspEngineChecked = true;
                    var engineProblem = '';
                    try {
                        if (!(window.WebAssembly && typeof WebAssembly.instantiate === 'function')) {
                            engineProblem = '当前设备系统 WebView 版本过低（不支持 WebAssembly），请安装 compat 兼容版';
                        }
                    } catch (eEngine) {
                        engineProblem = '当前设备播放内核不可用，请安装 compat 兼容版';
                    }
                    if (engineProblem) {
                        notifyState('ENGINE_UNSUPPORTED', engineProblem);
                    }
                }

                if (!window.__yspDiagSent) {
                    window.__yspDiagSent = true;
                    setTimeout(function() {
                        try {
                            var dvm = window.__yspFindTvVm ? window.__yspFindTvVm() : null;
                            var dplayer = dvm && dvm.${'$'}refs ? dvm.${'$'}refs[QA.player] : null;
                            var dcb = dplayer && dplayer[QA.poster] && dplayer[QA.poster].${'$'}refs
                                ? dplayer[QA.poster].${'$'}refs[QA.bar]
                                : null;
                            var diag = [
                                'vm=' + (dvm ? 1 : 0),
                                'tabA=' + (dvm && dvm[GA] ? dvm[GA].length : 0),
                                'tabB=' + (dvm && dvm[GB] ? dvm[GB].length : 0),
                                'controlBar=' + (dcb ? 1 : 0),
                                'quality=' + (dcb && dcb[QA.list] ? dcb[QA.list].length : 0),
                                'video=' + (document.querySelector('video[id^="' + P.vid + '"]') ? 1 : 0)
                            ].join(',');
                            notifyState('DIAGNOSTIC', diag);
                        } catch (eDiag) {}
                    }, 5000);
                }

                enforceVideoFullscreen();

                if (!window.__yspTvWatcherStarted) {
                    window.__yspTvWatcherStarted = true;
                    window.__yspTvTimer = setInterval(enforceVideoFullscreen, 900);
                }
            })();
""".trimIndent()
    }

    fun buildWakeWatchdogJs(generation: Int): String = """        (function() {
            var gen = $generation;
            if (window.__yspWakeGen === gen) return;
            window.__yspWakeGen = gen;

            var startedAt = Date.now();
            var lastTime = -1;
            var lastAdvanceAt = Date.now();
            var seekedOnce = false;
            var playedOnce = false;
            var finished = false;

            function getBridge() {
                return window.__yspBridge || window.AndroidTvBridge || null;
            }

            function notify(state, detail) {
                try {
                    var b = getBridge();
                    if (b && b.onPlayerState) {
                        b.onPlayerState(window.__yspGen || gen, state, String(detail || ''));
                    }
                } catch (e) {}
            }

            function pickVideo() {
                var list = document.getElementsByTagName('video');
                var best = null;
                for (var i = 0; i < list.length; i++) {
                    var v = list[i];
                    if (!v) continue;
                    if (v.readyState >= 2 && (!best || v.currentTime > best.currentTime)) best = v;
                }
                if (best) return best;
                return list.length ? list[0] : null;
            }

            function liveEdge(v) {
                try {
                    if (v.seekable && v.seekable.length) {
                        return v.seekable.end(v.seekable.length - 1);
                    }
                } catch (e) {}
                return -1;
            }

            function fmtLag(lag) {
                return lag < 0 ? 'na' : lag.toFixed(1);
            }

            function tick() {
                if (finished) return;
                var now = Date.now();
                var v = pickVideo();
                if (!v) {
                    if (now - startedAt > 20000) {
                        finished = true;
                        notify('WAKE_STALLED', 'no-video');
                        return;
                    }
                    setTimeout(tick, 500);
                    return;
                }

                if (!playedOnce && v.paused) {
                    playedOnce = true;
                    try {
                        var p = v.play();
                        if (p && p.catch) p.catch(function() {});
                    } catch (e) {}
                }

                var t = Number(v.currentTime || 0);
                if (t > lastTime + 0.05) {
                    lastTime = t;
                    lastAdvanceAt = now;
                }

                var edge = liveEdge(v);
                var lag = edge >= 0 ? edge - t : -1;

                if (!seekedOnce && lag > 6) {
                    seekedOnce = true;
                    try { v.currentTime = edge - 1; } catch (e) {}
                    lastAdvanceAt = now;
                    setTimeout(tick, 800);
                    return;
                }

                var advancing = (now - lastAdvanceAt) < 2000;
                var nearEdge = (lag < 0) || (lag <= 6);
                if (advancing && nearEdge && v.readyState >= 2) {
                    finished = true;
                    notify('WAKE_READY', 'lag=' + fmtLag(lag));
                    return;
                }
                if ((now - lastAdvanceAt) > 8000) {
                    finished = true;
                    notify('WAKE_STALLED', 'frozen lag=' + fmtLag(lag) + ' rs=' + v.readyState);
                    return;
                }
                if ((now - startedAt) > 20000) {
                    finished = true;
                    notify('WAKE_STALLED', 'timeout lag=' + fmtLag(lag) + ' rs=' + v.readyState);
                    return;
                }
                setTimeout(tick, 700);
            }

            setTimeout(tick, 400);
        })();
""".trimIndent()

    fun buildSwitchChannelJs(
        generation: Int,
        channel: TvChannel,
        notifyViaBridge: Boolean = false,
    ): String {
        val selectIndex = if (channel.category == ChannelCategory.WEISHI) 1 else 0
        val pidJson = JSONObject.quote(channel.pid)
        val streamIdJson = JSONObject.quote(channel.streamId.orEmpty())
        val profileJs = BridgeProfileStore.currentJsLiteral()
        val bridgeCallback = if (notifyViaBridge) {
            """                try {
                    var bridge = window.__yspBridge || window.AndroidTvBridge || null;
                    if (bridge && bridge.onSwitchResult) {
                        bridge.onSwitchResult($generation, switched ? 'IN_PAGE' : 'RELOAD');
                    }
                } catch (e3) {}
""".trimIndent()
        } else {
            ""
        }

        return """            (function() {
                var P = window.__yspProfile || $profileJs;
                window.__yspProfile = P;
                var GA = P.g[0], GB = P.g[1], FA = P.f, QA = P.q, EA = P.epg;
                window.__yspGen = $generation;
                window.__yspSwitchAt = Date.now();
                window.__yspExpectedPid = $pidJson;
                window.__yspExpectedStreamId = $streamIdJson;
                var curVideo = document.querySelector('video');
                window.__yspPrevSrc = curVideo ? (curVideo.currentSrc || curVideo.src || '') : '';
                window.__yspPrevVideo = curVideo || null;
                window.__yspReportedGen = -1;
                window.__yspFallbackReportedGen = -1;
                window.__yspAutoRetries = 0;
                window.__yspLastRetryAt = 0;
                window.__yspQualitySwitchedKey = '';
                window.__yspPendingQualityFn = '';
                window.__yspQualityTryCount = 0;
                window.__yspQualityFailedFn = '';

                var switched = false;
                try {
                    var vm = window.__yspFindTvVm ? window.__yspFindTvVm() : null;
                    if (vm && Array.isArray(vm[GA]) && Array.isArray(vm[GB])) {
                        var list = ($selectIndex === 1) ? vm[GB] : vm[GA];
                        var target = null;
                        if ($pidJson) {
                            for (var i = 0; i < list.length; i++) {
                                if (String(list[i][FA.pid]) === $pidJson) { target = list[i]; break; }
                            }
                        }
                        if (!target && ${channel.categoryIndex} >= 0 && ${channel.categoryIndex} < list.length) {
                            target = list[${channel.categoryIndex}];
                        }
                        if (target && typeof vm[P.a.change] === 'function') {
                            vm.selectIndex = $selectIndex;
                            if (vm[EA.index] && String(vm[EA.index][FA.pid]) === String(target[FA.pid])) {
                                if (typeof vm[P.a.replay] === 'function') vm[P.a.replay]();
                            } else {
                                vm[P.a.change](target);
                            }
                            switched = true;
                        }
                    }
                } catch (e) {}

                if (!switched) {
                    try {
                        var tabs = document.querySelectorAll('.tv-main-con-r-tab > .tv-main-con-r-tab-img');
                        var tabIdx = $selectIndex;
                        if (tabs && tabs[tabIdx]) tabs[tabIdx].click();
                        var sel = ($selectIndex === 1)
                            ? '.tv-main-con-r-list-left-imgb'
                            : '.tv-main-con-r-list-left-imga';
                        var items = document.querySelectorAll(sel);
                        if (items && items[${channel.categoryIndex}]) {
                            items[${channel.categoryIndex}].click();
                            switched = true;
                        }
                    } catch (e2) {}
                }

                $bridgeCallback
                return switched ? 'IN_PAGE' : 'RELOAD';
            })();
""".trimIndent()
    }

    fun buildSelectQualityJs(option: QualityOption): String {
        val fnJson = JSONObject.quote(option.fn)
        val labelJson = JSONObject.quote(option.label)
        val profileJs = BridgeProfileStore.currentJsLiteral()
        return """            (function() {
                var P = window.__yspProfile || $profileJs;
                window.__yspProfile = P;
                var GA = P.g[0], GB = P.g[1], FA = P.f, QA = P.q, EA = P.epg;
                window.__yspPreferredFn = $fnJson;
                window.__yspPreferredLabel = $labelJson;
                window.__yspLastQualityStateKey = '';

                window.__yspQualitySwitchedKey = '';
                window.__yspQualityTryCount = 0;
                window.__yspQualityTriedAt = 0;
                window.__yspQualityFailedFn = '';
                window.__yspFallbackReportedGen = -1;
                try {
                    var vm = window.__yspFindTvVm ? window.__yspFindTvVm() : null;
                    var player = vm && vm.${'$'}refs ? vm.${'$'}refs[P.q.player] : null;
                    if (!player) return 'NO_PLAYER';
                    var controlBar = player[QA.poster] && player[QA.poster].${'$'}refs
                        ? player[QA.poster].${'$'}refs[QA.bar]
                        : null;
                    var qList = (controlBar && Array.isArray(controlBar[QA.list]) && controlBar[QA.list].length > 0)
                        ? controlBar[QA.list]
                        : (player.videoInfo && Array.isArray(player.videoInfo.definition) ? player.videoInfo.definition : []);
                    var target = null;
                    for (var i = 0; i < qList.length; i++) {
                        if (String(qList[i][QA.fn]) === $fnJson) { target = qList[i]; break; }
                    }
                    if (!target) return 'NOT_FOUND';
                    var curPid = String((vm[EA.index] && vm[EA.index][FA.pid]) || '');
                    window.__yspQualitySwitchedKey = curPid + ':' + target[QA.fn];
                    window.__yspPendingQualityFn = String(target[QA.fn]);
                    window.__yspPendingQualityAt = Date.now();
                    if (controlBar && typeof controlBar[QA.setter] === 'function') {
                        controlBar[QA.setter](target);
                        return 'SWITCHED';
                    }
                    if (typeof player.onChangeQuality === 'function') {
                        player.onChangeQuality(target);
                        return 'SWITCHED';
                    }
                } catch (e) {}
                return 'FAILED';
            })();
""".trimIndent()
    }
}
