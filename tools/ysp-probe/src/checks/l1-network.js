/**
 * L1：接口层（最稳定的一层）
 * 不是自己去请求，而是把页面自己发出去的请求记录下来 —— 接口改版时前端自己先挂，
 * 所以这层的字段变化是最早、最准的改版信号。
 */

export function collectL1(hookData) {
  const reqs = (hookData && hookData.requests) || [];

  const byKind = { channelList: [], epg: [], playurl: [], hls: [], other: [] };
  for (const r of reqs) {
    const k = byKind[r.kind] ? r.kind : 'other';
    byKind[k].push(r);
  }

  const pick = (arr) =>
    arr.slice(0, 5).map((r) => {
      let path = r.url;
      try {
        const u = new URL(r.url, 'https://www.yangshipin.cn');
        path = u.origin + u.pathname;
      } catch {}
      return { path, status: r.status, isJson: r.isJson, topKeys: r.topKeys, size: r.size };
    });

  const hlsUrls = [];
  for (const s of (hookData && hookData.mediaSrcs) || []) {
    if (/\.m3u8/i.test(s)) {
      try {
        const u = new URL(s, 'https://www.yangshipin.cn');
        hlsUrls.push(u.origin + u.pathname + (u.search ? '?…' : ''));
      } catch {
        hlsUrls.push(s.slice(0, 120));
      }
    }
  }

  const items = {
    totalRequests: { value: reqs.length, note: '页面自身发出的全部请求数' },
    channelListApis: { value: pick(byKind.channelList), note: '能拿频道列表的接口（L1 主力）' },
    epgApis: { value: pick(byKind.epg), note: '节目单接口' },
    playurlApis: { value: pick(byKind.playurl), note: '取流地址接口' },
    hlsSeen: {
      value: hlsUrls.slice(0, 5),
      note: hlsUrls.length ? '已捕获 m3u8（说明可直接接 ExoPlayer 兜底）' : '未捕获 m3u8'
    },
    mseMimes: { value: (hookData && hookData.mseUrls) || [], note: 'MSE mime，判 DRM/编码' }
  };

  return {
    ok: byKind.channelList.length > 0 || byKind.epg.length > 0,
    items,
    errors: []
  };
}