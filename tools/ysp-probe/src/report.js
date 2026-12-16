const CRITICAL = [
  { path: 'l3.items.vmFound.value', label: 'Vue 树可达（tabA/tabB）', weight: 25 },
  { path: 'l3.items.channelCoreFieldsOk.value', label: '频道核心字段齐全（pid/channelName/streamId）', weight: 20 },
  { path: 'l3.items.changeTVType.value', check: (v) => v === 'function', label: 'changeTV 可调用', weight: 15 },
  { path: 'l3.items.videoCount.value', check: (v) => Number(v) > 0, label: '<video> 存在', weight: 15 }
];

const IMPORTANT = [
  { path: 'l3.items.controlBarFound.value', label: '画质控制入口', weight: 10 },
  { path: 'l3.items.tabBFreeCount.value', check: (v) => Number(v) > 0, label: '卫视频道过滤后仍有可播频道', weight: 5 },
  { path: 'l3.items.videoIdMatchesPattern.value', label: 'video id 仍为 myvideo*', weight: 5 },
  { path: 'l3.items.jiemudanCount.value', check: (v) => Number(v) > 0, label: '节目单可取', weight: 5 },
  { path: 'l3.items.initType.value', check: (v) => v === 'function', label: 'init() 可调用（同频道重播）', weight: 5 }
];

function get(obj, path) {
  return path.split('.').reduce((a, k) => (a == null ? undefined : a[k]), obj);
}

export function score(report) {
  const flat = { l3: report.layers.l3, l2: report.layers.l2, l1: report.layers.l1 };
  let total = 0;
  let got = 0;
  const failed = [];

  const run = (list) => {
    for (const item of list) {
      total += item.weight;
      const raw = get(flat, item.path);
      const pass = item.check ? item.check(raw) : Boolean(raw);
      if (pass) got += item.weight;
      else failed.push({ label: item.label, weight: item.weight, actual: raw });
    }
  };
  run(CRITICAL);
  run(IMPORTANT);

  const s = total ? Math.round((got / total) * 100) : 0;
  let verdict = 'HEALTHY';
  if (s < 60) verdict = 'BROKEN';
  else if (s < 90) verdict = 'DEGRADED';

  // 页面根本没正常返回时，L3 大概率全空，别把它当成"结构降级"含糊过去
  const nav = Number(report.navStatus || 0);
  if (nav >= 400) {
    verdict = 'BLOCKED_BY_SITE';
    failed.push({ label: `页面 HTTP ${nav}`, weight: 0, actual: report.finalUrl || report.url });
  }

  const risk = get(flat, 'l2.items.riskSignals.value');
  if (risk && (risk.loginWall || risk.captcha)) verdict = 'BLOCKED_BY_SITE';

  return { score: s, verdict, failed };
}

function flattenItems(layerObj, prefix) {
  const out = {};
  const items = (layerObj && layerObj.items) || {};
  for (const [k, v] of Object.entries(items)) {
    out[`${prefix}.${k}`] = v && typeof v === 'object' && 'value' in v ? v.value : v;
  }
  return out;
}

const VOLATILE_KEYS = [
  /^l3\.videoCurrentTime$/,
  /^l3\.videoSeekableEnd$/,
  /^l3\.videoSrc$/,
  /^l3\.videoReadyState$/,
  /^l3\.videoPaused$/,
  /^l3\.videoId$/,
  /^l3\.firstChannelSample$/,
  /^l3\.qualityActiveFn$/,
  /^l3\.nowPlayItemKeys$/,
  /^l3\.tvIndexPid$/,
  /^l3\.channelFieldCoverage$/,
  /^l2\.nodeCount$/,
  /^l1\.totalRequests$/,
  /^l1\.channelListApis$/,
  /^l1\.epgApis$/,
  /^l1\.playurlApis$/
];

const isVolatile = (key) => VOLATILE_KEYS.some((re) => re.test(key));

export function diffBaseline(report, baseline) {
  if (!baseline) return { hasBaseline: false, changes: [] };

  const cur = {
    ...flattenItems(report.layers.l3, 'l3'),
    ...flattenItems(report.layers.l2, 'l2'),
    ...flattenItems(report.layers.l1, 'l1')
  };
  const old = baseline.flat || {};

  const changes = [];
  const keys = new Set([...Object.keys(old), ...Object.keys(cur)]);
  for (const k of keys) {
    if (isVolatile(k)) continue;
    const a = JSON.stringify(old[k]);
    const b = JSON.stringify(cur[k]);
    if (a === b) continue;
    let kind = 'changed';
    if (!(k in old)) kind = 'added';
    else if (!(k in cur)) kind = 'removed';
    changes.push({ key: k, kind, before: old[k], after: cur[k] });
  }
  return { hasBaseline: true, changeCount: changes.length, changes: changes.slice(0, 60) };
}

export function buildBaseline(report) {
  return {
    createdAt: report.generatedAt,
    url: report.url,
    score: score(report).score,
    flat: {
      ...flattenItems(report.layers.l3, 'l3'),
      ...flattenItems(report.layers.l2, 'l2'),
      ...flattenItems(report.layers.l1, 'l1')
    }
  };
}

export function printHuman(report, diff) {
  const sc = score(report);
  const lines = [];
  const L = (s = '') => lines.push(s);

  L('');
  L('='.repeat(64));
  L(`央视频 TV 页结构探测  ${report.generatedAt}`);
  L('='.repeat(64));
  L(`URL        : ${report.url}`);
  L(`HTTP 状态  : ${report.navStatus}   导航耗时 ${report.navMs}ms   就绪耗时 ${report.readyMs ?? '-'}ms   总耗时 ${report.durationMs}ms`);
  L(`Vue 树就绪 : ${report.ready ? '是' : '否（等待超时）'}`);
  L('');
  L(`结论: ${sc.verdict}    健康分: ${sc.score}/100`);
  if (sc.failed.length) {
    L('未通过项:');
    for (const f of sc.failed) L(`  - ${f.label}  实际值=${JSON.stringify(f.actual)}  (权重 ${f.weight})`);
  }

  const l3 = report.layers.l3;
  L('');
  L('--- L3 Vue 私有实现（App 当前主力依赖）---');
  for (const [k, v] of Object.entries(l3.items || {})) {
    const val = v && typeof v === 'object' && 'value' in v ? v.value : v;
    const note = v && v.note ? `   // ${v.note}` : '';
    let disp;
    try {
      disp = JSON.stringify(val);
    } catch {
      disp = String(val);
    }
    if (disp && disp.length > 160) disp = disp.slice(0, 160) + '…';
    L(`  ${k.padEnd(26)} ${disp}${note}`);
  }

  const l1 = report.layers.l1;
  L('');
  L('--- L1 接口层（最稳定，改版时最先变）---');
  L(`  总请求数        ${l1.items.totalRequests.value}`);
  L(`  频道列表接口    ${JSON.stringify(l1.items.channelListApis.value)}`);
  L(`  节目单接口      ${JSON.stringify(l1.items.epgApis.value)}`);
  L(`  取流接口        ${JSON.stringify(l1.items.playurlApis.value)}`);
  L(`  m3u8 捕获       ${JSON.stringify(l1.items.hlsSeen.value)}`);

  const l2 = report.layers.l2;
  L('');
  L('--- L2 全局状态 / 风控信号 ---');
  L(`  全局状态        ${JSON.stringify(l2.items.globalStates.value)}`);
  L(`  框架指纹        ${JSON.stringify(l2.items.framework.value)}`);
  L(`  脚本数/节点数   ${l2.items.scriptCount.value} / ${l2.items.nodeCount.value}`);
  L(`  风控信号        ${JSON.stringify(l2.items.riskSignals.value)}`);

  if (report.consoleErrors && report.consoleErrors.length) {
    L('');
    L('--- 页面 JS 报错（前 5 条）---');
    for (const e of report.consoleErrors.slice(0, 5)) L('  ' + e);
  }

  if (diff && diff.hasBaseline) {
    L('');
    L('--- 与基线对比 ---');
    if (!diff.changeCount) {
      L('  无变化');
    } else {
      L(`  共 ${diff.changeCount} 项变化:`);
      for (const c of diff.changes) {
        const b = JSON.stringify(c.before);
        const a = JSON.stringify(c.after);
        const cut = (s) => (s && s.length > 90 ? s.slice(0, 90) + '…' : s);
        L(`  [${c.kind}] ${c.key}`);
        L(`      ${cut(b)}  ->  ${cut(a)}`);
      }
    }
  } else if (diff) {
    L('');
    L('--- 未找到基线，本次不对比（用 npm run baseline 生成）---');
  }

  L('');
  L('='.repeat(64));
  return lines.join('\n');
}
