#!/usr/bin/env node
import { readFileSync, writeFileSync, mkdirSync, existsSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { probe, DEFAULT_URL } from './probe.js';
import { score, diffBaseline, buildBaseline, printHuman } from './report.js';
import { emitProfile, emitOverridesJs } from './emit-profile.js';

const __dirname = dirname(fileURLToPath(import.meta.url));
const ROOT = join(__dirname, '..');
const OUT_DIR = join(ROOT, 'out');
const BASELINE_PATH = join(ROOT, 'baseline.json');

const argv = process.argv.slice(2);
const flag = (n) => argv.includes(n);
const opt = (n, d) => {
  const i = argv.indexOf(n);
  return i >= 0 && argv[i + 1] ? argv[i + 1] : d;
};

const url = opt('--url', process.env.PROBE_URL || DEFAULT_URL);
const updateBaseline = flag('--update-baseline');
const jsonOnly = flag('--json-only');

console.log(`[probe] 目标: ${url}`);
console.log('[probe] 启动无头浏览器…（首次运行约 15~40s）');

const report = await probe({ url, maxWaitMs: Number(opt('--timeout', 30000)) });

if (report.fatal) {
  console.error(`[probe] 致命错误: ${report.fatal}`);
  process.exit(2);
}

mkdirSync(OUT_DIR, { recursive: true });

let baseline = null;
if (existsSync(BASELINE_PATH)) {
  try {
    baseline = JSON.parse(readFileSync(BASELINE_PATH, 'utf8'));
  } catch {
    baseline = null;
  }
}

const diff = diffBaseline(report, baseline);
const sc = score(report);
const finalReport = { ...report, ...sc, diff };

const stamp = report.generatedAt.replace(/[:.]/g, '-');
writeFileSync(join(OUT_DIR, `report-${stamp}.json`), JSON.stringify(finalReport, null, 2));
writeFileSync(join(OUT_DIR, 'latest.json'), JSON.stringify(finalReport, null, 2));

// ---- 生成 App 可消费的 profile ----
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

if (updateBaseline) {
  const b = buildBaseline(report);
  writeFileSync(BASELINE_PATH, JSON.stringify(b, null, 2));
  console.log(`[probe] 基线已更新: ${BASELINE_PATH} (score=${b.score})`);
}

if (!jsonOnly) {
  console.log(printHuman(report, diff));
} else {
  console.log(JSON.stringify({ score: sc.score, verdict: sc.verdict, failed: sc.failed }, null, 2));
}

// 退出码：给 CI 用来做失败告警
// 0 = 健康；1 = 退化（需要关注）；3 = 已坏（必须改 App）
if (sc.verdict === 'BROKEN' || sc.verdict === 'BLOCKED_BY_SITE') process.exit(3);
if (sc.verdict === 'DEGRADED') process.exit(1);
process.exit(0);