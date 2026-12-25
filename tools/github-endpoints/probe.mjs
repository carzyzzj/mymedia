// GitHub 加速前缀实测：对同一个下载地址逐个前缀打多轮，校验内容后按中位耗时排序。
//
// 输入：proxies.txt（每行一个前缀，direct 表示直连）
// 输出：out/endpoints.json + 运行摘要里的一张排序表
//
// 注意：这里测的是「从 GitHub Runner 到这个代理」的速度，只能证明代理活着、大致快慢；
// 家里电视的实际链路由 App 自己并发竞速决定，这里的排序只作为候选池和优先级提示。

import { readFileSync, writeFileSync, mkdirSync, appendFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const HERE = dirname(fileURLToPath(import.meta.url));
const TARGET =
  process.env.TARGET ||
  'https://gist.githubusercontent.com/carzyzzj/913ccdde3a4de09c7743e08fc9b6c265/raw/profile.json';
const ROUNDS = Number(process.env.ROUNDS || 5);
const TIMEOUT_MS = Number(process.env.TIMEOUT_MS || 8000);
const MIN_SUCCESS = Number(process.env.MIN_SUCCESS || Math.ceil(ROUNDS / 2));

function loadProxies() {
  const raw = readFileSync(join(HERE, 'proxies.txt'), 'utf8');
  return raw
    .split(/\r?\n/)
    .map((line) => line.trim())
    .filter((line) => line && !line.startsWith('#'))
    .map((line) => (line === 'direct' ? '' : line.endsWith('/') ? line : line + '/'))
    .filter((line, i, arr) => arr.indexOf(line) === i);
}

function hostOf(prefix) {
  if (!prefix) return 'direct';
  try {
    return new URL(prefix).host;
  } catch {
    return prefix;
  }
}

function urlFor(prefix) {
  const sep = TARGET.includes('?') ? '&' : '?';
  return `${prefix}${TARGET}${sep}t=${Date.now()}_${Math.random().toString(36).slice(2, 8)}`;
}

async function hit(prefix) {
  const started = performance.now();
  const ac = new AbortController();
  const timer = setTimeout(() => ac.abort(), TIMEOUT_MS);
  try {
    const res = await fetch(urlFor(prefix), {
      signal: ac.signal,
      redirect: 'follow',
      headers: { 'Cache-Control': 'no-cache', Accept: 'application/json,text/plain,*/*' },
    });
    const body = await res.text();
    const ms = performance.now() - started;
    if (!res.ok) return { ok: false, ms, reason: 'http ' + res.status, bytes: body.length };
    let parsed = null;
    try {
      parsed = JSON.parse(body);
    } catch {
      return { ok: false, ms, reason: 'not json', bytes: body.length };
    }
    if (!parsed || parsed.schemaVersion === undefined) {
      // 很多公益代理挂了会返回自己的首页 HTML（状态 200），必须靠内容兜住
      return { ok: false, ms, reason: 'schema missing', bytes: body.length };
    }
    return { ok: true, ms, bytes: body.length };
  } catch (e) {
    return { ok: false, ms: performance.now() - started, reason: (e && e.name === 'AbortError' ? 'timeout' : String(e.message || e)) };
  } finally {
    clearTimeout(timer);
  }
}

const median = (nums) => {
  if (!nums.length) return null;
  const s = [...nums].sort((a, b) => a - b);
  const mid = s.length >> 1;
  return s.length % 2 ? s[mid] : (s[mid - 1] + s[mid]) / 2;
};

async function main() {
  const proxies = loadProxies();
  const stats = new Map(proxies.map((p) => [p, { times: [], oks: 0, fails: 0, reasons: new Set(), bytes: 0 }]));

  for (let round = 1; round <= ROUNDS; round++) {
    const results = await Promise.all(proxies.map(async (p) => [p, await hit(p)]));
    for (const [p, r] of results) {
      const s = stats.get(p);
      if (r.ok) {
        s.oks++;
        s.times.push(r.ms);
        s.bytes = Math.max(s.bytes, r.bytes || 0);
      } else {
        s.fails++;
        if (r.reason) s.reasons.add(r.reason);
      }
    }
    process.stderr.write(`round ${round}/${ROUNDS} done\n`);
  }

  const rows = proxies.map((p) => {
    const s = stats.get(p);
    const ok = s.oks >= MIN_SUCCESS;
    return {
      prefix: p,
      host: hostOf(p),
      ok,
      medianMs: ok ? Math.round(median(s.times)) : null,
      bestMs: s.times.length ? Math.round(Math.min(...s.times)) : null,
      success: s.oks,
      fail: s.fails,
      bytes: s.bytes,
      reason: ok ? '' : [...s.reasons].join('|') || 'failed',
    };
  });

  const ranked = rows.filter((r) => r.ok).sort((a, b) => a.medianMs - b.medianMs);
  const payload = {
    schemaVersion: 1,
    generatedAt: new Date().toISOString(),
    target: TARGET,
    rounds: ROUNDS,
    timeoutMs: TIMEOUT_MS,
    minSuccess: MIN_SUCCESS,
    best: ranked.length ? ranked[0].prefix : '',
    ranked: ranked.map((r) => r.prefix),
    proxies: rows,
  };

  const outDir = join(HERE, 'out');
  mkdirSync(outDir, { recursive: true });
  writeFileSync(join(outDir, 'endpoints.json'), JSON.stringify(payload, null, 2) + '\n');

  const table = [
    '| # | 前缀 | 中位 | 最快 | 成功/轮数 | 备注 |',
    '|---|---|---|---|---|---|',
    ...rows
      .slice()
      .sort((a, b) => (a.ok === b.ok ? (a.medianMs ?? 1e9) - (b.medianMs ?? 1e9) : a.ok ? -1 : 1))
      .map((r, i) => `| ${i + 1} | ${r.prefix || 'direct'} | ${r.ok ? r.medianMs + 'ms' : '-'} | ${r.bestMs ?? '-'} | ${r.success}/${ROUNDS} | ${r.ok ? '' : r.reason} |`),
  ].join('\n');

  console.log(table);
  if (process.env.GITHUB_STEP_SUMMARY) {
    appendFileSync(
      process.env.GITHUB_STEP_SUMMARY,
      `\n### GitHub 加速前缀实测（${new Date().toISOString()}）\n\n可用 ${ranked.length}/${rows.length}，最优：${payload.best || '无'}\n\n${table}\n`
    );
  }
  console.log(JSON.stringify({ best: payload.best, ok: ranked.length, total: rows.length }));
}

main().catch((e) => {
  console.error('probe failed:', e);
  process.exit(1);
});
