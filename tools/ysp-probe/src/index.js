#!/usr/bin/env node
import { readFileSync, writeFileSync, mkdirSync, existsSync, readdirSync, unlinkSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { probe, DEFAULT_URL } from './probe.js';
import { score, diffBaseline, buildBaseline, printHuman } from './report.js';
import { emitProfile, emitOverridesJs } from './emit-profile.js';

const __dirname = dirname(fileURLToPath(import.meta.url));
const ROOT = join(__dirname, '..');
const OUT_DIR = join(ROOT, 'out');
const BASELINE_PATH = join(ROOT, 'baseline.json');

/** 本地反复跑时 out/ 里的历史报告只留最近这么多份 */
const KEEP_REPORTS = 5;

const argv = process.argv.slice(2);
const flag = (n) => argv.includes(n);
const opt = (n, d) => {
  const i = argv.indexOf(n);
  return i >= 0 && argv[i + 1] ? argv[i + 1] : d;
};

function readBaseline() {
  if (!existsSync(BASELINE_PATH)) return null;
  try {
    return JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
  } catch {
    return null;
  }
}

/** 只留最近 N 份带时间戳的报告，避免 out/ 无限膨胀 */
function pruneReports() {
  try {
    const files = readdirSync(OUT_DIR)
      .filter((f) => /^report-.*\.json$/.test(f))
      .sort();
    for (const f of files.slice(0, Math.max(0, files.length - KEEP_REPORTS))) {
      unlinkSync(join(OUT_DIR, f));
    }
  } catch {
    /* 清理失败不影响主流程 */
  }
}

async function main() {
  const url = opt('--url', process.env.PROBE_URL || DEFAULT_URL);
  // 导航与"等 Vue 就绪"拆成两个超时：原来一个 --timeout 同时管两段，最坏要串行等两遍
  const navTimeoutMs = Number(opt('--nav-timeout', opt('--timeout', 30000)));
  const readyTimeoutMs = Number(opt('--ready-timeout', 20000));
  const forceBaseline = flag('--update-baseline');
  const noBaseline = flag('--no-baseline');
  const jsonOnly = flag('--json-only');

  console.log(`[probe] 目标: ${url}`);
  console.log('[probe] 启动无头浏览器…（首次运行约 15~40s）');

  const report = await probe({ url, navTimeoutMs, readyTimeoutMs });

  if (report.fatal) {
    console.error(`[probe] 致命错误: ${report.fatal}`);
    return 2;
  }

  mkdirSync(OUT_DIR, { recursive: true });

  const baseline = readBaseline();
  const diff = diffBaseline(report, baseline);
  const sc = score(report);
  const finalReport = { ...report, ...sc, diff };

  const stamp = report.generatedAt.replace(/[:.]/g, '-');
  writeFileSync(join(OUT_DIR, `report-${stamp}.json`), JSON.stringify(finalReport, null, 2));
  writeFileSync(join(OUT_DIR, 'latest.json'), JSON.stringify(finalReport, null, 2));

  const profile = emitProfile(finalReport);
  writeFileSync(join(OUT_DIR, 'profile.json'), JSON.stringify(profile, null, 2));
  writeFileSync(join(OUT_DIR, 'profile.js'), emitOverridesJs(profile));

  if (!jsonOnly) {
    console.log('');
    console.log(`[profile] 已生成 out/profile.json  置信度 ${Math.round(profile.confidence.overall * 100)}%`);
    if (profile.confidence.needsReview.length) {
      console.log('[profile] 需人工确认:');
      for (const n of profile.confidence.needsReview) console.log(`  ! ${n}`);
    }
  }

  // 基线策略：健康时自动更新，否则 diff 会一直挂着同一批旧变化当噪音；显式 --update-baseline 强制更新
  const shouldUpdate = forceBaseline || (!noBaseline && sc.verdict === 'HEALTHY');
  if (shouldUpdate) {
    const b = buildBaseline(report);
    writeFileSync(BASELINE_PATH, JSON.stringify(b, null, 2));
    console.log(`[probe] 基线已更新: ${BASELINE_PATH} (score=${b.score}${forceBaseline ? ', 手动' : ', 自动'})`);
  } else if (!jsonOnly) {
    console.log('[probe] 未更新基线（非 HEALTHY）');
  }

  pruneReports();

  if (!jsonOnly) {
    console.log(printHuman(report, diff));
  } else {
    console.log(JSON.stringify({ score: sc.score, verdict: sc.verdict, failed: sc.failed }, null, 2));
  }

  if (sc.verdict === 'BROKEN' || sc.verdict === 'BLOCKED_BY_SITE') return 3;
  if (sc.verdict === 'DEGRADED') return 1;
  return 0;
}

main()
  .then((code) => {
    // 用 exitCode 而不是 process.exit()：后者会打断管道里未 flush 的 stdout，
    // CI 里要 tee 日志再 tail 进 fatal.txt，长输出被截断就白丢信息
    process.exitCode = code;
  })
  .catch((e) => {
    console.error('[probe] 未捕获异常: ' + ((e && e.stack) || e));
    process.exitCode = 2;
  });
