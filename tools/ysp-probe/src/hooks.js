export const HOOK_SCRIPT = `
(function () {
  if (window.__yspProbeHooked) return;
  window.__yspProbeHooked = true;

  var P = {
    docId: (function () { return Math.random().toString(36).slice(2) + Date.now().toString(36); })(),
    requests: [],      // { url, method, status, isJson, topKeys, size, kind }
    mediaSrcs: [],     // 视频 src 赋值记录
    mseUrls: []        // addSourceBuffer 收到的 mime
  };
  window.__yspProbe = P;

  var MAX = 300;
  var MAX_BODY = 262144; // 256KB 以上的响应体不读，别为了探测把首屏拖慢

  function shouldReadBody(contentType, contentLength) {
    if (contentLength && Number(contentLength) > MAX_BODY) return false;
    var ct = String(contentType || '').toLowerCase();
    // 空 content-type 时保守放行（部分 XHR 不带），但明确是图片/视频/字体的直接跳过。
    // 注意这里是注入到页面里的字符串，别写带转义的正则，最省事
    if (!ct) return true;
    if (ct.indexOf('json') !== -1) return true;
    if (ct.indexOf('text/') === 0) return true;
    if (ct.indexOf('application/javascript') === 0) return true;
    return false;
  }

  function classify(url) {
    var u = String(url || '').toLowerCase();
    // data:/blob: 是内嵌资源，不是接口，跳过（否则 wasm base64 会污染分类）
    if (!u || u === 'null' || u.indexOf('data:') === 0 || u.indexOf('blob:') === 0) return 'other';
    if (/m3u8/.test(u)) return 'hls';
    // 实测：取流走 player-api 的 get_live_info / player/auth，URL 里并没有 playurl
    // 注意：整段是注入到页面的字符串，反斜杠要写两遍（\\/），否则退化成 / 把正则截断
    if (/get_live_info|player\\/auth|\\/v1\\/player\\//.test(u)) return 'playurl';
    if (/playurl|play_url|live\\/url|\\/stream/.test(u)) return 'playurl';
    // 实测：频道/页面数据来自 capi 的 oms/pc/page，URL 里没有 channel
    if (/\\/oms\\/pc\\/page|\\/oms\\/pc\\/config|\\/oms\\/pc\\/navigation/.test(u)) return 'channelList';
    if (/channel|tabs|live\\/list/.test(u)) return 'channelList';
    if (/yspepg|\\/program|epg|jiemu|schedule/.test(u)) return 'epg';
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
          var ct = '', cl = '';
          try { ct = res.headers.get('content-type') || ''; cl = res.headers.get('content-length') || ''; } catch (e) {}
          if (!shouldReadBody(ct, cl)) return res;
          var clone = res.clone();
          clone.text().then(function (t) { record(url, method, res.status, t); }).catch(function () {});
        } catch (e) {}
        return res;
      });
    };
    // 伪装成原生函数，降低被指纹检测的概率
    try {
      var nativeToString = Function.prototype.toString;
      Object.defineProperty(window.fetch, 'toString', {
        value: function () { return nativeToString.call(origFetch); },
        configurable: true
      });
    } catch (e) {}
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
      try {
        var rt = self.responseType;
        if (rt && rt !== 'text' && rt !== 'json') return;
        var ct = '', cl = '';
        try { ct = self.getResponseHeader('content-type') || ''; cl = self.getResponseHeader('content-length') || ''; } catch (e) {}
        if (!shouldReadBody(ct, cl)) return;
        var body = rt === 'json' ? JSON.stringify(self.response) : self.responseText;
        record(self.__yspUrl, self.__yspMethod, self.status, body);
      } catch (e) {}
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
