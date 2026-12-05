/**
 * 在 document-start 注入的钩子脚本。
 * 目的：在页面自己的 JS 跑起来之前，把"数据入口"接住 ——
 * 这样即使 DOM/Vue 结构全变了，只要页面还从接口拿数据，我们仍能拿到线索。
 */

export const HOOK_SCRIPT = `
(function () {
  if (window.__yspProbeHooked) return;
  window.__yspProbeHooked = true;

  var P = {
    requests: [],      // { url, method, status, isJson, topKeys, size, kind }
    mediaSrcs: [],     // 视频 src 赋值记录
    mseUrls: []        // addSourceBuffer 收到的 mime
  };
  window.__yspProbe = P;

  var MAX = 300;

  function classify(url) {
    var u = String(url || '').toLowerCase();
    // data:/blob: 是内嵌资源，不是接口，跳过（否则 wasm base64 会污染分类）
    if (!u || u === 'null' || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0) return 'other';
    if (/m3u8/.test(u)) return 'hls';
    if (/playurl|play_url|live\\/url|\\/stream/.test(u)) return 'playurl';
    if (/channel|tabs|live\\/list/.test(u)) return 'channelList';
    if (/program|epg|jiemu|schedule/.test(u)) return 'epg';
    return 'other';
  }

  function safeKeys(obj) {
    try {
      if (!obj || typeof obj !== 'object') return null;
      var ks = Object.keys(obj);
      return ks.slice(0, 12);
    } catch (e) { return null; }
  }

  function record(url, method, status, body) {
    if (P.requests.length >= MAX) return;
    var u = String(url || '');
    if (!u || u === 'null' || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0) return;
    var isJson = false, keys = null, size = 0;
    try {
      if (typeof body === 'string') {
        size = body.length;
        var t = body.trim();
        if (t.charAt(0) === '{' || t.charAt(0) === '[') {
          var parsed = JSON.parse(t);
          isJson = true;
          keys = Array.isArray(parsed) ? ['[array] len=' + parsed.length] : safeKeys(parsed);
        }
      }
    } catch (e) { /* 非 JSON，忽略 */ }
    P.requests.push({
      url: String(url).slice(0, 300),
      method: method || 'GET',
      status: status || 0,
      isJson: isJson,
      topKeys: keys,
      size: size,
      kind: classify(url)
    });
  }

  // ---- fetch ----
  var origFetch = window.fetch;
  if (origFetch) {
    window.fetch = function (input, init) {
      var url = (typeof input === 'string') ? input : (input && input.url) || '';
      var method = (init && init.method) || 'GET';
      return origFetch.apply(this, arguments).then(function (res) {
        try {
          var clone = res.clone();
          clone.text().then(function (t) { record(url, method, res.status, t); }).catch(function () {});
        } catch (e) {}
        return res;
      });
    };
  }

  // ---- XHR ----
  var XO = XMLHttpRequest.prototype.open;
  var XS = XMLHttpRequest.prototype.send;
  XMLHttpRequest.prototype.open = function (m, u) {
    this.__yspUrl = u; this.__yspMethod = m;
    return XO.apply(this, arguments);
  };
  XMLHttpRequest.prototype.send = function () {
    var self = this;
    this.addEventListener('load', function () {
      try { record(self.__yspUrl, self.__yspMethod, self.status, self.responseText); } catch (e) {}
    });
    return XS.apply(this, arguments);
  };

  // ---- 视频 src 赋值（拿带鉴权的真实地址） ----
  try {
    var d = Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype, 'src');
    if (d && d.set) {
      Object.defineProperty(HTMLMediaElement.prototype, 'src', {
        configurable: true,
        get: d.get,
        set: function (v) {
          try {
            if (P.mediaSrcs.length < 50) P.mediaSrcs.push(String(v).slice(0, 400));
          } catch (e) {}
          return d.set.call(this, v);
        }
      });
    }
  } catch (e) {}

  // ---- MediaSource ----
  try {
    var ASB = MediaSource.prototype.addSourceBuffer;
    if (ASB) {
      MediaSource.prototype.addSourceBuffer = function (mime) {
        try { if (P.mseUrls.length < 20) P.mseUrls.push(String(mime)); } catch (e) {}
        return ASB.apply(this, arguments);
      };
    }
  } catch (e) {}

  // ---- 顺带记录 document-start 时的框架指纹 ----
  P.hasMediaSource = typeof MediaSource !== 'undefined';
  P.hasWasm = typeof WebAssembly !== 'undefined';
})();
`;