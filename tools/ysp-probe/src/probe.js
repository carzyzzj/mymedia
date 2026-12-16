import { existsSync, readdirSync } from 'node:fs';
import { join } from 'node:path';
import { chromium } from 'playwright-core';
import { HOOK_SCRIPT } from './hooks.js';
import { COLLECT_L3 } from './checks/l3-vue.js';
import { COLLECT_L2 } from './checks/l2-globals.js';
import { collectL1 } from './checks/l1-network.js';

export const DEFAULT_URL = 'https://www.yangshipin.cn/tv/home?pid=600001811';

const DEFAULT_NAV_TIMEOUT = 30000;
const DEFAULT_READY_TIMEOUT = 20000;

/** 页面就绪后的收尾等待上限（等播放器起来，别傻等固定 3 秒） */
const SETTLE_MAX_MS = 3000;
const SETTLE_STEP_MS = 300;

/**
 * UA 用真实浏览器版本拼出来。
 * 之前写死 Chrome/131，而 playwright-core 自带的浏览器早就是 1xx 之后的新版本，
 * UA 和真实内核自相矛盾，反而更容易被判成机器人。
 */
function desktopUA(version) {
  const major = String(version || '').split('.')[0] || '131';
  return (
    'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 ' +
    `(KHTML, like Gecko) Chrome/${major}.0.0.0 Safari/537.36`
  );
}

/** playwright 自己下载的浏览器目录里挑一个可执行文件 */
function findPlaywrightChromium(cacheDir) {
  if (!existsSync(cacheDir)) return null;
  let entries = [];
  try {
    entries = readdirSync(cacheDir);
  } catch {
    return null;
  }
  // 优先纯 chromium-，其次 headless shell
  const rank = (d) => (d.startsWith('chromium-') ? 0 : 1);
  const dirs = entries.filter((d) => d.startsWith('chromium')).sort((a, b) => rank(a) - rank(b));
  const exeNames =
    process.platform === 'win32'
      ? [join('chrome-win64', 'chrome.exe'), join('chrome-win', 'chrome.exe'), 'chrome.exe']
      : null;
  for (const d of dirs) {
    if (exeNames) {
      for (const rel of exeNames) {
        const p = join(cacheDir, d, rel);
        if (existsSync(p)) return p;
      }
    } else {
      for (const rel of ['chrome-linux/chrome', 'chrome-linux/headless_shell', 'chrome-mac/Chromium.app/Contents/MacOS/Chromium']) {
        const p = join(cacheDir, d, rel);
        if (existsSync(p)) return p;
      }
    }
  }
  return null;
}

/** 跨平台找 Chromium：playwright-core 自身不带浏览器，只能自己探测 */
export function resolveChromiumPath() {
  const fromEnv = process.env.CHROMIUM_PATH;
  if (fromEnv && existsSync(fromEnv)) return fromEnv;

  const candidates = [];
  if (process.platform === 'win32') {
    const pf = process.env.ProgramFiles || 'C:\\Program Files';
    const pf86 = process.env['ProgramFiles(x86)'] || 'C:\\Program Files (x86)';
    const local = process.env.LOCALAPPDATA || '';
    candidates.push(
      join(pf, 'Google', 'Chrome', 'Application', 'chrome.exe'),
      join(pf86, 'Google', 'Chrome', 'Application', 'chrome.exe'),
      join(pf, 'Microsoft', 'Edge', 'Application', 'msedge.exe'),
      join(pf86, 'Microsoft', 'Edge', 'Application', 'msedge.exe')
    );
    if (local) {
      candidates.push(join(local, 'Google', 'Chrome', 'Application', 'chrome.exe'));
      const pw = findPlaywrightChromium(join(local, 'ms-playwright'));
      if (pw) candidates.push(pw);
    }
  } else if (process.platform === 'darwin') {
    candidates.push(
      '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
      '/Applications/Chromium.app/Contents/MacOS/Chromium'
    );
    const home = process.env.HOME || '';
    if (home) {
      const pw = findPlaywrightChromium(join(home, 'Library', 'Caches', 'ms-playwright'));
      if (pw) candidates.push(pw);
    }
  } else {
    candidates.push(
      '/usr/local/bin/chromium',
      '/usr/bin/chromium',
      '/usr/bin/chromium-browser',
      '/usr/bin/google-chrome'
    );
    const home = process.env.HOME || '';
    if (home) {
      const pw = findPlaywrightChromium(join(home, '.cache', 'ms-playwright'));
      if (pw) candidates.push(pw);
    }
  }
  return candidates.find((p) => p && existsSync(p)) || null;
}

/**
 * 轮询用的一次性探测：Vue 根缓存一次，后续轮询复用，不再每 500ms 全树 querySelectorAll。
 */
const QUICK_CHECK = `(() => {
  let roots = window.__yspProbeRoots;
  if (!Array.isArray(roots) || roots.length === 0) {
    roots = [];
    const seen = [];
    const all = document.querySelectorAll('*');
    for (let i = 0; i < all.length; i++) {
      const inst = all[i].__vue__;
      if (!inst) continue;
      let r = inst;
      let g = 0;
      while (r.$root && r.$root !== r && g++ < 50) r = r.$root;
      if (seen.indexOf(r) === -1) { seen.push(r); roots.push(r); }
    }
    window.__yspProbeRoots = roots;
  }
  let hasVm = false;
  for (let ri = 0; ri < roots.length && !hasVm; ri++) {
    const q = [roots[ri]];
    let sc = 0;
    while (q.length && sc < 4000) {
      const v = q.shift();
      sc++;
      if (!v) continue;
      if (v.tabA || v.tabB) { hasVm = true; break; }
      if (v.$children && v.$children.length) for (let ci = 0; ci < v.$children.length; ci++) q.push(v.$children[ci]);
    }
  }
  const video = document.querySelector('video');
  return {
    hasVm,
    hasVideo: !!video,
    videoReady: !!video && video.readyState >= 2,
    vueRootCount: roots.length
  };
})()`;

/**
 * 等页面自己重载完。央视频 TV 首页加载完会整页重载一次（URL 不变，docId 才变），
 * 重载后 hook 状态清零 —— 采样太早 L1 会全空。这里用导航事件做"最后一次跳转之后静默"判断。
 */
async function waitNavQuiet(getLastNavAt, maxMs, quietMs = 1200) {
  const start = Date.now();
  while (Date.now() - start < maxMs) {
    if (Date.now() - getLastNavAt() >= quietMs) return Date.now() - start;
    await new Promise((r) => setTimeout(r, 150));
  }
  return maxMs;
}

export async function probe(options = {}) {
  const url = options.url || DEFAULT_URL;
  const navTimeoutMs = options.navTimeoutMs || DEFAULT_NAV_TIMEOUT;
  const readyTimeoutMs = options.readyTimeoutMs || DEFAULT_READY_TIMEOUT;
  const started = Date.now();

  const base = { generatedAt: new Date().toISOString(), url };

  const launchOpts = {
    headless: true,
    args: [
      '--no-sandbox',
      '--disable-dev-shm-usage',
      '--autoplay-policy=no-user-gesture-required',
      '--mute-audio',
      '--disable-blink-features=AutomationControlled'
    ]
  };
  const exe = resolveChromiumPath();
  if (exe) launchOpts.executablePath = exe;

  let browser;
  try {
    browser = await chromium.launch(launchOpts);
  } catch (e) {
    return {
      ...base,
      fatal:
        'browser-launch-failed: ' +
        e.message +
        '（未找到可用 Chromium：设 CHROMIUM_PATH，或 npx playwright-core install chromium）',
      durationMs: Date.now() - started
    };
  }

  // 无论中途哪一步抛错，都要把浏览器进程收掉，避免本地反复跑积累僵尸 chromium
  try {
    const context = await browser.newContext({
      userAgent: desktopUA(browser.version()),
      viewport: { width: 1440, height: 900 },
      locale: 'zh-CN',
      timezoneId: 'Asia/Shanghai'
    });

    const page = await context.newPage();
    const consoleErrors = [];
    page.on('pageerror', (e) => {
      if (consoleErrors.length < 20) consoleErrors.push(String(e.message).slice(0, 200));
    });

    // 记录主框架最后一次跳转时间：页面自己重载时 hook 会清零，必须等它静默后再采样
    let lastNavAt = Date.now();
    let navCount = 0;
    page.on('framenavigated', (f) => {
      if (f === page.mainFrame()) {
        lastNavAt = Date.now();
        navCount++;
      }
    });

    await page.addInitScript(HOOK_SCRIPT);

    const navStart = Date.now();
    let navStatus = 0;
    try {
      const res = await page.goto(url, { waitUntil: 'domcontentloaded', timeout: navTimeoutMs });
      navStatus = res ? res.status() : 0;
    } catch (e) {
      return { ...base, navStatus, fatal: 'navigation-failed: ' + e.message, durationMs: Date.now() - started };
    }
    const navMs = Date.now() - navStart;

    let ready = false;
    let vueRootCount = 0;
    const pollStart = Date.now();
    while (Date.now() - pollStart < readyTimeoutMs) {
      const quick = await page
        .evaluate(QUICK_CHECK)
        .catch(() => ({ hasVm: false, hasVideo: false, vueRootCount: 0 }));
      vueRootCount = quick.vueRootCount || vueRootCount;
      if (quick.hasVm || quick.hasVideo) {
        ready = true;
        break;
      }
      await page.waitForTimeout(750);
    }
    const readyMs = Date.now() - pollStart;

    // 先等页面自己重载完（否则 hook 数据会被重置成空），再等画面起来
    const docStableMs = await waitNavQuiet(() => lastNavAt, 6000);

    // 再等接口录制静默：频道/取流接口在 2.8~5s 才陆续回来，早采会全是空数组
    const l1Start = Date.now();
    let lastReqCount = -1;
    let lastChangeAt = Date.now();
    while (Date.now() - l1Start < 6000) {
      const n = await page
        .evaluate(() => (window.__yspProbe && window.__yspProbe.requests.length) || 0)
        .catch(() => 0);
      if (n !== lastReqCount) {
        lastReqCount = n;
        lastChangeAt = Date.now();
      }
      if (lastReqCount > 0 && Date.now() - lastChangeAt >= 1500) break;
      await page.waitForTimeout(250);
    }
    const l1WaitMs = Date.now() - l1Start;

    // 收尾等待：Vue 树和 <video> 都在就够了，最多 3 秒（原来是死等 3 秒）
    let settleWaitedMs = 0;
    while (settleWaitedMs < SETTLE_MAX_MS) {
      const quick = await page
        .evaluate(QUICK_CHECK)
        .catch(() => ({ hasVm: false, hasVideo: false, videoReady: false }));
      if (quick.videoReady || (quick.hasVm && quick.hasVideo)) break;
      await page.waitForTimeout(SETTLE_STEP_MS);
      settleWaitedMs += SETTLE_STEP_MS;
    }

    const l3 = await page.evaluate(COLLECT_L3).catch((e) => ({ ok: false, items: {}, errors: [String(e.message)] }));
    const l2 = await page.evaluate(COLLECT_L2).catch((e) => ({ ok: false, items: {}, errors: [String(e.message)] }));
    const hookData = await page.evaluate(() => window.__yspProbe || null).catch(() => null);
    const l1 = collectL1(hookData);

    const pageMeta = await page
      .evaluate(() => ({
        title: document.title,
        finalUrl: location.href,
        readyState: document.readyState
      }))
      .catch(() => ({}));

    return {
      ...base,
      finalUrl: pageMeta.finalUrl || url,
      navStatus,
      navMs,
      ready,
      readyMs,
      docStableMs,
      navCount,
      l1WaitMs,
      settleWaitedMs,
      vueRootCount,
      pageMeta,
      consoleErrors,
      layers: { l3, l2, l1 },
      durationMs: Date.now() - started
    };
  } finally {
    await browser.close().catch(() => {});
  }
}
