export const COLLECT_L3 = `
(function () {
  var R = { ok: false, items: {}, errors: [] };

  function push(k, v, note) { R.items[k] = { value: v, note: note || '' }; }

  // 1) __vue__ 挂载点
  var vueNodes = [];
  try {
    var all = document.querySelectorAll('*');
    for (var i = 0; i < all.length && vueNodes.length < 30; i++) {
      if (all[i].__vue__) {
        vueNodes.push({
          tag: all[i].tagName,
          cls: String(all[i].className || '').slice(0, 80),
          id: all[i].id || ''
        });
      }
    }
  } catch (e) { R.errors.push('vue-scan: ' + e.message); }
  push('vueNodeCount', vueNodes.length, '带 __vue__ 的节点数（0 = 挂了）');
  push('vueNodesSample', vueNodes.slice(0, 8));

  // 2) 找到带 tabA/tabB 的 vm
  // 策略：从所有 __vue__ 节点回溯到 $root，再对每棵组件树做 BFS。
  // 不依赖任何 DOM 选择器 —— 站点改 class 名也不会瞎。
  var vm = null, vmKey = null, vmName = null, scannedTotal = 0;
  try {
    var roots = [];
    var seenRoot = [];
    var nodes = document.querySelectorAll('*');
    for (var ni = 0; ni < nodes.length; ni++) {
      var inst = nodes[ni].__vue__;
      if (!inst) continue;
      var r = inst;
      var guard = 0;
      while (r.$root && r.$root !== r && guard++ < 50) r = r.$root;
      if (seenRoot.indexOf(r) === -1) { seenRoot.push(r); roots.push(r); }
    }
    push('vueRootCount', roots.length, '独立的 Vue 应用根实例数');

    for (var ri = 0; ri < roots.length; ri++) {
      var queue = [roots[ri]];
      var scanned = 0;
      while (queue.length && scanned < 4000) {
        var node = queue.shift();
        scanned++;
        if (!node) continue;
        if (node.tabA || node.tabB) {
          vm = node;
          vmName = (node.$options && (node.$options.name || node.$options._componentTag)) || '(anonymous)';
          vmKey = 'root#' + ri + ' bfs@' + scanned;
          break;
        }
        if (node.$children && node.$children.length) {
          for (var ci = 0; ci < node.$children.length; ci++) queue.push(node.$children[ci]);
        }
      }
      scannedTotal += scanned;
      if (vm) break;
    }
  } catch (e) { R.errors.push('vm-find: ' + e.message); }
  push('vmFound', !!vm, 'BFS 组件树找 tabA/tabB；路径：' + (vmKey || '-'));
  push('vmComponentName', vmName, '持有频道数据的组件名（改版时通常先变这里）');
  push('componentsScanned', scannedTotal);

  if (vm) {
    R.ok = true;

    // 3) 频道数组
    var tabA = vm.tabA || [], tabB = vm.tabB || [];
    push('tabACount', Array.isArray(tabA) ? tabA.length : 'not-array', 'CCTV 频道数');
    push('tabBCount', Array.isArray(tabB) ? tabB.length : 'not-array', '卫视频道数');

    // 与 App 完全一致的付费判定：isVip / isLimitedFree 字段，或名字里带 (VIP)/(限免) 标记。
    // 只数总数会漏掉"某个台被改成付费"这种真实变化 —— App 会静默少台，probe 却仍报健康。
    var VIP_TAG = /[(（]\s*VIP\s*[)）]/i;
    var FREE_TAG = /[(（]\s*限免\s*[)）]/;
    var isPaid = function (c) {
      if (!c) return true;
      var nm = String(c.channelName || c.name || '');
      return !!c.isVip || !!c.isLimitedFree || VIP_TAG.test(nm) || FREE_TAG.test(nm);
    };
    var freeCount = function (arr) {
      var n = 0;
      if (!Array.isArray(arr)) return 0;
      for (var fi = 0; fi < arr.length; fi++) if (!isPaid(arr[fi])) n++;
      return n;
    };
    var freeA = freeCount(tabA), freeB = freeCount(tabB);
    push('tabAFreeCount', freeA, '按 App 过滤规则后 CCTV 可播数');
    push('tabBFreeCount', freeB, '按 App 过滤规则后卫视可播数');
    push('freeChannelTotal', freeA + freeB, 'App 实际会展示的频道总数');

    var first = (tabA && tabA[0]) || (tabB && tabB[0]) || null;
    if (first) {
      // 字段覆盖率：只看第一个频道会误判 —— 免费频道本来就没有 isVip/isLimitedFree
      var want = ['pid','channelName','tvLogo','streamId','isVip','isLimitedFree','viewRights','payType'];
      var core = ['pid','channelName','streamId'];
      var allCh = [].concat(Array.isArray(tabA) ? tabA : [], Array.isArray(tabB) ? tabB : []);
      var cover = {};
      for (var wi = 0; wi < want.length; wi++) {
        var kk = want[wi];
        var cnt = 0;
        for (var ci2 = 0; ci2 < allCh.length; ci2++) {
          if (allCh[ci2] && Object.prototype.hasOwnProperty.call(allCh[ci2], kk)) cnt++;
        }
        cover[kk] = { present: cnt, total: allCh.length, ratio: allCh.length ? Math.round(cnt / allCh.length * 100) : 0 };
      }
      var coreMissing = core.filter(function (k) { return !cover[k] || cover[k].present === 0; });
      push('channelFieldCoverage', cover, '字段在全部频道中的出现率；isVip/isLimitedFree 只存在于付费频道，属正常');
      push('channelCoreFieldsOk', coreMissing.length === 0, coreMissing.length ? '核心字段缺失：' + coreMissing.join(',') : '核心字段 pid/channelName/streamId 齐全');
      push('channelFields', cover.pid, '兼容旧字段名，指向 pid 覆盖率');
      push('firstChannelSample', {
        pid: first.pid, name: first.channelName, streamId: first.streamId,
        isVip: first.isVip, viewRights: first.viewRights
      });
      push('vidEqualsStreamId', first.streamId != null && first.pid != null,
           'App 假设 <video id="myvideo"+streamId>');
    } else {
      push('channelFields', null, '频道数组为空');
    }

    // 4) changeTV（切台入口）
    push('changeTVType', typeof vm.changeTV, '必须是 function 才能页内切台');
    push('initType', typeof vm.init, '同 pid 重播要调 vm.init()');

    // 4b) 方法清单 —— 用于自动推荐适配参数
    var methodNames = [];
    try {
      var optM = vm.$options && vm.$options.methods;
      if (optM) methodNames = Object.keys(optM);
    } catch (e) {}
    if (!methodNames.length) {
      try {
        for (var mk in vm) {
          if (mk.charAt(0) === '$' || mk.charAt(0) === '_') continue;
          if (typeof vm[mk] === 'function') methodNames.push(mk);
        }
      } catch (e) {}
    }
    push('vmMethodCount', methodNames.length);
    push('vmMethods', methodNames.slice(0, 100), '组件方法全集，供动作参数推断');

    // 4c) 数组候选 —— 频道容器可能改名（tabA → 别的），靠结构特征找回来
    // 注意：用 Object.keys 而不是 for...in，后者会遍历到 Vue 原型链上
    var arrayCandidates = [];
    try {
      var vmOwnKeys = Object.keys(vm);
      for (var ai = 0; ai < vmOwnKeys.length; ai++) {
        var ak = vmOwnKeys[ai];
        if (ak.charAt(0) === '$' || ak.charAt(0) === '_') continue;
        var av;
        try { av = vm[ak]; } catch (e) { continue; }
        if (!Array.isArray(av) || av.length < 5) continue;
        var s0 = av[0];
        if (!s0 || typeof s0 !== 'object') continue;
        var hasPid = Object.prototype.hasOwnProperty.call(s0, 'pid');
        var hasName = Object.prototype.hasOwnProperty.call(s0, 'channelName') ||
                      Object.prototype.hasOwnProperty.call(s0, 'name');
        var hasStream = Object.prototype.hasOwnProperty.call(s0, 'streamId');
        if (!hasPid && !hasName && !hasStream) continue;
        arrayCandidates.push({
          key: ak, len: av.length, hasPid: hasPid, hasName: hasName, hasStream: hasStream,
          keys: Object.keys(s0).slice(0, 12)
        });
      }
      // 有 pid 的优先，长度大的优先 —— 让 fallback 顺序更靠谱
      arrayCandidates.sort(function (a, b) {
        var sa = (a.hasPid ? 4 : 0) + (a.hasName ? 2 : 0) + (a.hasStream ? 1 : 0);
        var sb = (b.hasPid ? 4 : 0) + (b.hasName ? 2 : 0) + (b.hasStream ? 1 : 0);
        return sb - sa || b.len - a.len;
      });
    } catch (e) { R.errors.push('array-candidates: ' + e.message); }
    push('arrayCandidates', arrayCandidates, '具备频道对象特征的数组属性（容器改名时靠这个找回来）');

    // 5) 播放器与画质
    var tr = vm.tvIndex || {};
    push('tvIndexPid', tr.pid || null, '当前频道 pid');
    var player = vm.player || (vm.$refs && vm.$refs.player) || null;
    push('playerFound', !!player);
    var cb = player && player.myPoster && player.myPoster.$refs && player.myPoster.$refs.controlBar;
    push('controlBarFound', !!cb, '切画质入口 myPoster.$refs.controlBar');
    if (cb && Array.isArray(cb.qualityList)) {
      push('qualityListCount', cb.qualityList.length);
      push('qualityListSample', cb.qualityList.slice(0, 6).map(function (q) {
        return { fn: q.fn, cname: q.cname, name: q.name };
      }));
      push('qualityActiveFn', cb.activeFn || null);
      push('qualityItemKeys', cb.qualityList[0] ? Object.keys(cb.qualityList[0]) : []);
    } else {
      push('qualityListCount', 0, '拿不到 qualityList');
    }
    // 4d) controlBar 方法（用 $options.methods + Object.keys，不用 for...in）
    if (cb) {
      var cbMethods = [];
      try {
        if (cb.$options && cb.$options.methods) cbMethods = Object.keys(cb.$options.methods);
      } catch (e) {}
      if (!cbMethods.length) {
        try {
          var cbOwn = Object.keys(cb);
          for (var cbi = 0; cbi < cbOwn.length; cbi++) {
            var ck = cbOwn[cbi];
            if (ck.charAt(0) === '_' || ck.charAt(0) === '$') continue;
            if (typeof cb[ck] === 'function') cbMethods.push(ck);
          }
        } catch (e) {}
      }
      push('controlBarComponentName', (cb.$options && cb.$options.name) || null);
      push('controlBarMethods', cbMethods.slice(0, 60), '画质控制对象上的方法（取自 $options.methods）');
      push('qualitySetterFound', typeof cb.setQuality === 'function',
           'setQuality 是切画质入口；改名后靠 controlBarMethods 里的 quality 相关项找回');
      push('qualitySetterCandidates',
           cbMethods.filter(function (m) { return /qual/i.test(m); }).slice(0, 12));
    } else {
      push('controlBarMethods', []);
      push('qualitySetterFound', false);
    }

    // 4e) 关键：qualityList[].url 里是否直接躺着 m3u8（可绕开网页播放器）
    if (cb && Array.isArray(cb.qualityList) && cb.qualityList[0]) {
      var q0 = cb.qualityList[0];
      var qUrl = typeof q0.url === 'string' ? q0.url : '';
      var isM3u8 = /\.m3u8/i.test(qUrl);
      var host = '';
      if (isM3u8) { try { host = new URL(qUrl).host; } catch (e) { host = ''; } }
      push('qualityUrlIsM3u8', isM3u8, 'qualityList[].url 直接是 m3u8 地址则可不经网页自行播放');
      push('qualityUrlHost', host, '仅记录域名，不含签名参数');
      push('qualityUrlSigned', isM3u8 && /[?&](token|sign|svrtime|auth)/i.test(qUrl),
           '带时效签名 → 地址不可长期缓存，每次需现取');
      push('qualityUrlParams',
           isM3u8 ? (qUrl.split('?')[1] || '').split('&').map(function (kv) { return kv.split('=')[0]; }).slice(0, 10) : [],
           '参数名清单（不含值）');
    } else {
      push('qualityUrlIsM3u8', false);
    }

    // 6) 节目单
    var np = vm.nowPlayItem;
    push('nowPlayItemFound', !!np);
    if (np) {
      push('nowPlayItemKind', Array.isArray(np) ? 'array(len=' + np.length + ')' : typeof np,
           'App 若按对象取字段，这里是数组就会取错');
      if (Array.isArray(np) && np[0]) push('nowPlayItemKeys', Object.keys(np[0]).slice(0, 12));
      else if (typeof np === 'object') push('nowPlayItemKeys', Object.keys(np).slice(0, 12));
    }
    var jm = vm.jiemudanInfo;
    if (Array.isArray(jm)) {
      var sta = {};
      for (var j = 0; j < jm.length; j++) {
        var s = jm[j] && jm[j].sta;
        sta[s] = (sta[s] || 0) + 1;
      }
      push('jiemudanCount', jm.length);
      push('jiemudanStaDist', sta, 'App 用 1=已播 2=在播 3=未播');
    } else {
      push('jiemudanCount', 0, 'jiemudanInfo 不是数组');
    }
  }

  // 7) video 元素（独立于 vm，避免 vm 找不到就全瞎）
  var vs = document.querySelectorAll('video');
  push('videoCount', vs.length);
  if (vs.length) {
    var v0 = vs[0];
    push('videoId', v0.id || '(无 id)', 'App 假设 myvideo<vid>');
    push('videoIdMatchesPattern', /^myvideo/.test(v0.id || ''), '是否仍以 myvideo 开头');
    push('videoReadyState', v0.readyState);
    push('videoCurrentTime', Math.round(v0.currentTime * 100) / 100);
    push('videoPaused', v0.paused);
    push('videoSrc', (v0.currentSrc || v0.src || '').slice(0, 200));
    try {
      var sk = v0.seekable;
      push('videoSeekableEnd', sk && sk.length ? Math.round(sk.end(sk.length - 1) * 100) / 100 : null);
    } catch (e) { push('videoSeekableEnd', null); }
  }

  return R;
})();
`;
