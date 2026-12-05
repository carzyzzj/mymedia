/**
 * 把一次探测报告转换成 App 可直接消费的 profile.json。
 *
 * 设计原则：
 * 1. 只写"实测到的"，不猜。没观测到就不输出该字段。
 * 2. 每个动作都带 confidence 与 source（是命中强特征还是启发式）。
 * 3. 置信度不足的项进入 needsReview，App 侧应降级而不是盲用。
 */

export const PROFILE_SCHEMA_VERSION = 1;

function val(report, layer, key) {
  const item = report.layers?.[layer]?.items?.[key];
  if (!item) return undefined;
  return item.value !== undefined ? item.value : item;
}

/** 按正则给方法名打分 */
function scoreMethods(methods, rules) {
  const hits = [];
  for (const m of methods || []) {
    for (const r of rules) {
      if (r.re.test(m)) {
        hits.push({ method: m, confidence: r.weight, reason: r.why });
        break;
      }
    }
  }
  return hits.sort((a, b) => b.confidence - a.confidence);
}

export function emitProfile(report) {
  const needsReview = [];

  // ---------- 1. 频道容器 ----------
  const tabA = Number(val(report, 'l3', 'tabACount') ?? 0);
  const tabB = Number(val(report, 'l3', 'tabBCount') ?? 0);
  const arrayCandidates = val(report, 'l3', 'arrayCandidates') || [];

  const groups = [];
  if (tabA > 0) groups.push({ key: 'tabA', label: 'CCTV', count: tabA, confidence: 1 });
  if (tabB > 0) groups.push({ key: 'tabB', label: '卫视', count: tabB, confidence: 1 });

  if (!groups.length) {
    // tabA/tabB 没了 —— 靠结构特征找回候选容器
    for (const c of arrayCandidates) {
      const conf = c.hasPid && c.hasName ? 0.75 : c.hasPid || c.hasName ? 0.55 : 0.4;
      groups.push({
        key: c.key,
        label: c.key,
        count: c.len,
        confidence: conf,
        note: '通过数组结构特征推断，非原名'
      });
    }
    if (groups.length) {
      needsReview.push('频道容器键名已变化，以下为结构推断结果，需人工确认分组含义');
    } else {
      needsReview.push('未能识别任何频道容器');
    }
  }

  // ---------- 2. 字段映射 ----------
  const coverage = val(report, 'l3', 'channelFieldCoverage') || {};
  const present = (k) => (coverage[k]?.present ?? 0) > 0;

  const fields = {};
  const semantic = {
    pid: ['pid'],
    name: ['channelName', 'name', 'title'],
    logo: ['tvLogo', 'logo', 'icon'],
    streamId: ['streamId', 'vid'],
    vip: ['isVip', 'vip'],
    free: ['isLimitedFree', 'limitedFree'],
    rights: ['viewRights', 'rights'],
    payType: ['payType']
  };
  for (const [role, candidates] of Object.entries(semantic)) {
    const hit = candidates.find(present);
    if (hit) fields[role] = hit;
  }
  for (const role of ['pid', 'name', 'streamId']) {
    if (!fields[role]) needsReview.push(`核心字段 ${role} 未在频道对象中找到`);
  }

  // ---------- 3. 动作 ----------
  const methods = val(report, 'l3', 'vmMethods') || [];

  const changeHits = scoreMethods(methods, [
    { re: /^changeTV$/, weight: 1.0, why: '原名精确匹配' },
    { re: /^(change|switch|select)[A-Z_]?(tv|channel|tab)/i, weight: 0.8, why: '命名模式匹配（change/switch/select + tv/channel）' },
    { re: /^(tv|channel|tab)[A-Z_]?(change|switch|select)/i, weight: 0.7, why: '命名模式匹配（反向词序）' },
    { re: /^go(Tv|Channel)|^play.*Channel/i, weight: 0.55, why: '弱启发式' }
  ]);
  const replayHits = scoreMethods(methods, [
    { re: /^init$/, weight: 1.0, why: '原名精确匹配' },
    { re: /^(replay|reload|restart|initPlayer|reInit)$/i, weight: 0.7, why: '同义命名' }
  ]);
  const configHits = scoreMethods(methods, [
    { re: /^setTvConfig$/, weight: 1.0, why: '原名精确匹配' },
    { re: /^set.*(config|player|stream)$/i, weight: 0.6, why: '命名模式匹配' }
  ]);

  const actions = {};
  if (changeHits[0]) {
    actions.changeChannel = { ...changeHits[0], alternatives: changeHits.slice(1, 4) };
    if (changeHits[0].confidence < 0.8) needsReview.push('切台方法为启发式推断，需真机验证');
  } else {
    needsReview.push('未找到切台方法，需退回整页 loadUrl 方式');
  }
  if (replayHits[0]) actions.replay = replayHits[0];
  if (configHits[0]) actions.setTvConfig = configHits[0];

  // ---------- 4. 播放器与画质 ----------
  const videoId = String(val(report, 'l3', 'videoId') || '');
  const idPrefix = val(report, 'l3', 'videoIdMatchesPattern') && videoId
    ? videoId.replace(/\d+$/, '')
    : null;
  if (!idPrefix) needsReview.push('video id 不再以 myvideo 开头，选择逻辑需重写');

  const cbMethods = val(report, 'l3', 'controlBarMethods') || [];
  const qSetterCandidates = val(report, 'l3', 'qualitySetterCandidates') || [];
  const qSetterHits = scoreMethods(
    qSetterCandidates.length ? qSetterCandidates : cbMethods,
    [
      { re: /^setQuality$/, weight: 1.0, why: '原名精确匹配' },
      { re: /^(set|change|switch|select).*quality$/i, weight: 0.8, why: '命名模式匹配' },
      { re: /quality$/i, weight: 0.5, why: '弱启发式（名称以 quality 结尾）' }
    ]
  );
  const qKeys = val(report, 'l3', 'qualityItemKeys') || [];

  const player = {
    videoIdPrefix: idPrefix,
    videoIdRegex: idPrefix ? `^${idPrefix}(\\d+)$` : null,
    quality: {
      available: Boolean(val(report, 'l3', 'controlBarFound')),
      path: 'player.myPoster.$refs.controlBar',
      listKey: val(report, 'l3', 'qualityListCount') ? 'qualityList' : null,
      fields: qKeys.length
        ? {
            fn: qKeys.includes('fn') ? 'fn' : undefined,
            cname: qKeys.includes('cname') ? 'cname' : undefined,
            name: qKeys.includes('name') ? 'name' : undefined
          }
        : null,
      activeKey: 'activeFn',
      setter: qSetterHits[0] || null,
      options: (val(report, 'l3', 'qualityListSample') || []).map((q) => ({
        fn: q.fn,
        label: q.name || q.cname
      }))
    }
  };
  if (!player.quality.available) needsReview.push('画质控制入口不可达，画质切换功能应禁用');
  else if (!player.quality.setter) needsReview.push('画质 setter 未识别，需人工确认方法名');

  // ---------- 5. 取流能力 ----------
  const directM3u8 = Boolean(val(report, 'l3', 'qualityUrlIsM3u8'));
  const stream = {
    /** 能否从 qualityList[].url 直接拿到 m3u8 —— 为 true 时可完全绕开网页播放器 */
    directM3u8,
    source: directM3u8 ? 'qualityList[].url' : null,
    host: val(report, 'l3', 'qualityUrlHost') || null,
    signed: Boolean(val(report, 'l3', 'qualityUrlSigned')),
    paramNames: val(report, 'l3', 'qualityUrlParams') || [],
    note: directM3u8
      ? '可直接取流：先读 qualityList 拿 url，再交给本地播放器；url 带时效签名，不可缓存复用'
      : '未能从 qualityList 直接取流，只能沿用网页播放器'
  };
  if (directM3u8 && stream.signed) {
    needsReview.push('取流地址带时效签名，需每次从页面现取，不能落盘缓存');
  }

  // ---------- 6. 节目单 ----------
  const epg = {
    available: Number(val(report, 'l3', 'jiemudanCount') ?? 0) > 0,
    path: 'jiemudanInfo',
    statusKey: 'sta',
    statusMap: { played: 1, live: 2, upcoming: 3 },
    count: val(report, 'l3', 'jiemudanCount') ?? 0
  };
  if (!epg.available) needsReview.push('节目单不可取，EPG 显示应降级');

  // ---------- 7. 组件识别 ----------
  const componentName = val(report, 'l3', 'vmComponentName') || null;

  // ---------- 8. 风险 ----------
  const risk = val(report, 'l2', 'riskSignals') || {};
  if (risk.loginWall) needsReview.push('检测到登录墙：任何适配参数都无意义，只能降级为手动网页模式');
  if (risk.captcha) needsReview.push('检测到人机验证：同上');

  // ---------- 9. 置信度汇总 ----------
  const confScores = [];
  groups.forEach((g) => confScores.push(g.confidence));
  if (actions.changeChannel) confScores.push(actions.changeChannel.confidence);
  if (fields.pid && fields.name && fields.streamId) confScores.push(1);
  else confScores.push(0.3);
  if (player.quality.available) confScores.push(0.9);
  const overall = confScores.length
    ? Math.round((confScores.reduce((a, b) => a + b, 0) / confScores.length) * 100) / 100
    : 0;

  return {
    schemaVersion: PROFILE_SCHEMA_VERSION,
    generatedAt: report.generatedAt,
    url: report.url,
    site: 'yangshipin',
    health: { verdict: report.verdict, score: report.score },
    component: {
      name: componentName,
      detection: 'bfs-from-vue-root',
      predicate: {
        hasAnyKey: ['tabA', 'tabB'],
        fallbackArrayCandidates: arrayCandidates.map((c) => c.key)
      }
    },
    channels: { groups, fields, fieldCoverage: coverage },
    actions,
    player,
    stream,
    epg,
    risks: { loginWall: Boolean(risk.loginWall), captcha: Boolean(risk.captcha) },
    confidence: { overall, needsReview },
    /**
     * 指纹：只放"结构型"特征，用于判断 profile 是否过期。
     * 不含播放进度、blob 地址这类每次都变的值。
     */
    fingerprint: {
      componentName,
      groupKeys: groups.map((g) => g.key),
      groupCounts: groups.map((g) => g.count),
      fieldKeys: Object.keys(fields).sort(),
      videoIdPrefix: idPrefix,
      qualityOptionCount: player.quality.options.length,
      qualitySetter: player.quality.setter?.method ?? null,
      streamDirectM3u8: directM3u8,
      epgCountBucket: epg.count > 0 ? 'non-empty' : 'empty'
    }
  };
}

/** 把 profile 转成可注入的 JS 覆盖对象（供已支持 override 的 App 热更新用） */
export function emitOverridesJs(profile) {
  const o = {
    api: profile.schemaVersion,
    generatedAt: profile.generatedAt,
    componentName: profile.component.name,
    groupKeys: profile.channels.groups.map((g) => g.key),
    fields: profile.channels.fields,
    changeChannelMethod: profile.actions.changeChannel?.method ?? null,
    replayMethod: profile.actions.replay?.method ?? null,
    setTvConfigMethod: profile.actions.setTvConfig?.method ?? null,
    videoIdPrefix: profile.player.videoIdPrefix,
    qualityPath: profile.player.quality.path,
    qualitySetter: profile.player.quality.setter?.method ?? null,
    epgPath: profile.epg.path,
    epgStatusKey: profile.epg.statusKey
  };
  return `/* 由 ysp-probe 自动生成，勿手改；重新生成请运行 npm run probe:profile */\nwindow.__yspProfile = ${JSON.stringify(o, null, 2)};\n`;
}