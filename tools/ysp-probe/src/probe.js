import { existsSync } from 'node:fs';
import { chromium } from 'playwright-core';
import { HOOK_SCRIPT } from './hooks.js';
import { COLLECT_L3 } from './checks/l3-vue.js';
import { COLLECT_L2 } from './checks/l2-globals.js';
import { collectL1 } from './checks/l1-network.js';

export const DEFAULT_URL = 'https://www.yangshipin.cn/tv/home?pid=600001811';

const DESKTOP_UA =
  'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36';

/**
 * 找浏览器：优先环境变量，其次常见系统路径，最后退回 playwright 自带。
 */
function resolveChromiumPath() {
  const candidates = [
    process.env.CHROMIUM_PATH,
    '/usr/local/bin/chromium',
    '/usr/bin/chromium',
    '/usr/bin/chromium-browser',
    '/usr/bin/google-chrome'
  ].filter(Boolean);
  return candidates.find((p) => existsSync(p));
}

export async function probe(options = {}) {
  const url = options.url || DEFAULT_URL;
  const maxWaitMs = options.maxWaitMs || 30000;
  const started = Date.now();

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

  const browser = await chromium.launch(launchOpts);
  const context = await browser.newContext({
    userAgent: DESKTOP_UA,
    viewport: { width: 1440, height: 900 },
    locale: 'zh-CN',
    timezoneId: 'Asia/Shanghai'
  });

  const page = await context.newPage();
  const consoleErrors = [];
  page.on('pageerror', (e) => {
    if (consoleErrors.length < 20) consoleErrors.push(String(e.message).slice(0, 200));
  });

  await page.addInitScript(HOOK_SCRIPT);

  const navStart = Date.now();
  let navStatus = 0;
  try {
    const res = await page.goto(url, { waitUntil: 'domcontentloaded', timeout: maxWaitMs });
    navStatus = res ? res.status() : 0;
  } catch (e) {
    await browser.close();
    return {
      generatedAt: new Date().toISOString(),
      url,
      fatal: 'navigation-failed: ' + e.message,
      durationMs: Date.now() - started
    };
  }
  const navMs = Date.now() - navStart;

  // 轮询等 Vue 树就绪（页面是异步渲染的，goto 返回时 vm 通常还没有）
  let ready = false;
  const pollStart = Date.now();
  while (Date.now() - pollStart < maxWaitMs) {
    const quick = await page
      .evaluate(() => {
        const nodes = document.querySelectorAll('*');
        let hasVm = false;
        const seen = [];
        for (const n of nodes) {
          const inst = n.__vue__;
          if (!inst) continue;
          let r = inst;
          let g = 0;
          while (r.$root && r.$root !== r && g++ < 50) r = r.$root;
          if (seen.includes(r)) continue;
          seen.push(r);
          const q = [r];
          let sc = 0;
          while (q.length && sc < 4000) {
            const v = q.shift();
            sc++;
            if (!v) continue;
            if (v.tabA || v.tabB) {
              hasVm = true;
              break;
            }
            if (v.$children && v.$children.length) for (const c of v.$children) q.push(c);
          }
          if (hasVm) break;
        }
        const hasVideo = !!document.querySelector('video');
        return { hasVm, hasVideo };
      })
      .catch(() => ({ hasVm: false, hasVideo: false }));
    if (quick.hasVm || quick.hasVideo) {
      ready = true;
      break;
    }
    await page.waitForTimeout(500);
  }
  // 再多等一会儿，让接口请求和节目单都发完
  await page.waitForTimeout(3000);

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

  await browser.close();

  return {
    generatedAt: new Date().toISOString(),
    url,
    finalUrl: pageMeta.finalUrl || url,
    navStatus,
    navMs,
    ready,
    pageMeta,
    consoleErrors,
    layers: { l3, l2, l1 },
    durationMs: Date.now() - started
  };
}