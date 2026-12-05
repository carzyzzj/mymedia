/**
 * L2：全局状态与框架指纹
 * 用来判断"页面是不是还是同一个前端"，以及有没有更稳定的数据入口。
 */

export const COLLECT_L2 = `
(function () {
  var items = {};
  function p(k, v, n) { items[k] = { value: v, note: n || '' }; }

  // 常见 SSR/状态注入点
  var globals = ['__NUXT__', '__INITIAL_STATE__', '__PINIA__', '__VUE__', '__VUE_DEVTOOLS_GLOBAL_HOOK__'];
  var found = {};
  for (var i = 0; i < globals.length; i++) {
    try { found[globals[i]] = typeof window[globals[i]] !== 'undefined'; } catch (e) { found[globals[i]] = false; }
  }
  p('globalStates', found, '可作为 L2 数据入口的全局对象');

  // 框架指纹
  var fp = {};
  try { fp.vue = !!(window.Vue || (window.__VUE_DEVTOOLS_GLOBAL_HOOK__)); } catch (e) { fp.vue = false; }
  try { fp.react = !!(window.React || document.querySelector('[data-reactroot]')); } catch (e) { fp.react = false; }
  try { fp.nuxt = !!window.__NUXT__; } catch (e) { fp.nuxt = false; }
  try {
    var app = document.querySelector('#app');
    fp.appAttrs = app ? Array.prototype.slice.call(app.attributes).map(function (a) { return a.name; }) : [];
  } catch (e) {}
  p('framework', fp);

  // 页面规模指纹（改版时这些数通常都会变）
  p('scriptCount', document.scripts.length);
  p('styleCount', document.styleSheets.length);
  p('nodeCount', document.querySelectorAll('*').length);
  try {
    var urls = Array.prototype.map.call(document.scripts, function (s) { return s.src; })
      .filter(Boolean)
      .map(function (u) { try { var x = new URL(u); return x.pathname; } catch (e) { return u.slice(0, 80); } });
    p('scriptPaths', urls.slice(0, 15), '脚本路径变了，通常意味着重新打包');
  } catch (e) {}

  p('title', document.title);
  try {
    var meta = document.querySelector('meta[name=description]');
    p('metaDescription', meta ? meta.getAttribute('content') : null);
  } catch (e) {}

  // 是否出现登录/风控相关信号 —— 这类变化远端方案救不了，必须提前告知
  var body = (document.body && document.body.innerText || '').slice(0, 5000);
  var risk = {
    loginWall: /登录后|请先登录|扫码登录/.test(body),
    captcha: /验证码|人机验证|安全验证/.test(body)
  };
  p('riskSignals', risk, '登录墙/验证码一旦为 true，任何适配方案都会失效，只能降级为手动网页模式');

  p('emeCapability', {
    requestMediaKeySystemAccess: typeof navigator.requestMediaKeySystemAccess === 'function',
    mediaSource: typeof MediaSource !== 'undefined',
    webassembly: typeof WebAssembly !== 'undefined'
  }, '浏览器能力基线（存在≠被使用；App 侧 ENGINE_UNSUPPORTED 自检看的就是这三项）');

  return { ok: true, items: items, errors: [] };
})();
`;