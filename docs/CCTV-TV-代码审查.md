# CCTV-TV 代码审查：播放器桥接 / 频道解析

审查对象：`choumine/CCTV-TV` @ main（2 commits，v1.1.0）
审查范围：`YangshipinBridgeScripts.kt`、`WebViewLivePlayerController.kt`、`GeckoLivePlayerController.kt`、`YangshipinChannelParser.kt`、`ysp_bridge/content.js`、`MainActivity.kt`（仅桥接与解析相关路径）

同时做了线上契约核验：抓取 `https://www.yangshipin.cn/tv/home` 的 HTML 与全部 33 个 JS 包（`chunk-1ea03fe6.*` = TV 页组件，`chunk-vendors.*` = 播放器），逐一确认代码里依赖的 VM 字段、方法签名、DOM 类名当前是否存在。结论见第 4 节——**当前全部命中，没有失效的耦合点**。

> **复核更正（2026-12-05，落地修改时发现）**：本报告初稿的 **P0-2 是误判**，结论撤销。
> `onSwitchResult` 的处理里已经有 `pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }`，也就是说页内切台一回执，2.2s 兜底重载就会被取消，并不存在"每次切台都多加载一次整页"。
> 兜底只在"脚本没跑通/端口断开、根本收不到回执"时生效，这个设计是对的，因此**没有改动**这部分逻辑。
> 其余 P0 项均已核实成立并已按第 2 节方案落地，见文末"实施记录"。

---

## 1. 先说值得保留的设计

- **双内核 + 同一套注入脚本**：`YangshipinBridgeScripts` 只产出 JS 字符串，WebView 走 `addJavascriptInterface`，Gecko 走"WebExtension 内容脚本 → postMessage → nativeMessaging port"转发，两条链路的语义完全一致。这个抽象层次是对的。
- **generation 机制**：切台/重载时 `loadGeneration++`，页面脚本上报时带上 `window.__yspGen`，原生侧 `if (generation != loadGeneration) return`。这是防"旧页面的定时器污染新页面状态"的正确做法，很多同类项目都栽在这里。
- **`__yspFindTvVm()` 找不到 VM 时降级到 DOM 解析**，且 `categoryIndex` 始终保留原始 `domIndex`，所以过滤掉 VIP 频道后 DOM 点击仍然对得上。这个细节做得比大多数同类实现严谨。
- **黑遮罩 + 出帧后再上报 PLAYING**：`matchesNewChannel && !paused && readyState>=2 && videoWidth>0` 才隐藏加载层，避免网页闪现。
- 解析层是纯函数 + 单测（`YangshipinChannelParserTest`），这点很关键，改版时能第一时间发现解析挂掉。

---

## 2. 高优先级（建议优先修）

### P0-1 lite 版在不支持 WASM 的 WebView 上必然失败，但错误文案指向"网络问题"

证据：站点播放器 `getLiveUrlsByVid` 里第一件事就是能力检测——

```js
if (r.isWasmSupported()) { i.next = 7; break }
return r.errorInfos = { errCode: "100_wasm" }, i.abrupt("return")
```

也就是说 **WebView < Chromium 57 一定拿不到流**，页面只会显示"点击重试 / 请求数据错误"。而 `checkPlayerRetryError()`（`YangshipinBridgeScripts.kt:227-260`）连点 3 次后会报：

> 央视频直播数据请求失败，请按确认键重新加载或切换其他频道

用户会以为是网络问题，反复重试或换台，永远好不了——真实原因是系统 WebView 太旧，该装 `compat` 包。这正是 README 里分两个 flavor 的原因，但**运行时没把结论告诉用户**。

修法（改动很小，收益最大）：在注入脚本里先探测能力，直接给出可行动文案。

```js
function detectEngineProblem() {
    try {
        var c = document.createElement('canvas');
        var ok = !!(window.WebAssembly && typeof WebAssembly.instantiate === 'function');
        if (!ok) return '当前设备系统 WebView 版本过低（不支持 WebAssembly），请改装 compat 兼容版';
        var v = document.createElement('video');
        if (!v.canPlayType('application/vnd.apple.mpegurl') && !window.MediaSource) {
            return '当前设备不支持 HLS 播放，请改装 compat 兼容版';
        }
    } catch (e) {
        return '当前设备播放内核不可用，请改装 compat 兼容版';
    }
    return '';
}
```

把结果在 `enforceVideoFullscreen` 首次执行时 `notifyState('ENGINE_UNSUPPORTED', msg)` 一次，原生侧映射成 `PlaybackState.ERROR` 并把文案原样展示。顺带在 `lite` 的 `MainActivity` 里保留一个"我需要兼容版"的提示位。

### P0-2 ~~compat 版切台后 2.2s 强制整页重载~~ （已撤销：初稿误判，见开头的复核更正）

`GeckoLivePlayerController.kt:314-321`：

```kotlin
val fallback = Runnable {
    pendingSwitchFallbackRunnable = null
    if (gen == loadGeneration && !hasReportedPlayingForGen) {
        loadFullPage(channel.liveUrl, incrementGeneration = false)
    }
}
mainHandler.postDelayed(fallback, 2200L)
```

问题：`hasReportedPlayingForGen` 只有在**画面已经出帧**时才为 true，而 `matchesNewChannel` 最快也要 `elapsed >= 450ms` 且要等 `readyState >= 2`，900ms 轮询下实际能上报的时间点通常落在 1.8s～4s。老盒子上起播 2.2s 完全不够，于是：

in-page 切台成功 → 2.2s 后被判定"没起来" → **整页重载** → 重新拉 SPA、重新解析 HLS → 用户看到 10～20s 黑屏，比不做兜底还慢。而且 `buildSwitchChannelJs` 在**同步**末尾就 post 了 `onSwitchResult`，脚本只要跑通，2.2s 后这个兜底基本是纯负担。

修法：`IN_PAGE` 一旦回执，立刻取消这个兜底，只保留 28s 的 `loadTimeoutRunnable`；兜底只服务于"脚本压根没执行/port 断了"这一种情况。

```kotlin
"onSwitchResult" -> {
    ...
    if (result != "IN_PAGE") {
        loadFullPage(currentUrl, incrementGeneration = false)
    } else {
        pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }  // ← 补这一行
        pendingSwitchFallbackRunnable = null
        mainHandler.postDelayed(loadTimeoutRunnable, YangshipinBridgeScripts.LOAD_TIMEOUT_MS)
    }
}
```

如果还想保留"切台成功但流坏了"的自动重试，把它改成 12～15s 的一次性看门狗，并且只在**画面源确实没换**时才重载（让 JS 侧判断 `video.currentSrc` 是否变化后回报，比原生盲猜可靠）。

### P0-3 频道列表刷新后 `currentChannelIndex` 不重算，OSD / 重试 / 切台会指到别的频道

`MainActivity.kt:234-265`：`allChannels` 被整体替换，但 `currentChannelIndex` 还是旧下标。

触发路径是真实存在的：第一次抓取如果走的是 DOM 兜底（`pid` 为空、`name` 带换行、`(限免)` 过滤后条数不同），随后 Vue 数据到位，`pushChannelsIfReady` 的 signature 变了（`pid` 从空变成真值），第二次上报会用**新列表**整体覆盖，而两个列表长度很可能不同。此时 `currentChannelIndex` 指向的已经是另一个频道，后果：

- `showOsdBanner(allChannels[currentChannelIndex])` 显示错的台标/节目名；
- 错误浮层的"重试"按钮重连的是错的频道；
- `stepChannel` 从错误位置开始上下切。

修法：替换后按"正在播的频道身份"重新定位，再退化为按名字。

```kotlin
private fun handleChannelsExtracted(extracted: List<TvChannel>) {
    if (extracted.isEmpty()) return
    val playing = allChannels.getOrNull(currentChannelIndex)

    val existingPrograms = allChannels
        .filter { !it.nowPlaying.isNullOrBlank() && it.pid.isNotBlank() }
        .associate { it.pid to it.nowPlaying }

    allChannels = extracted.map { ch ->
        existingPrograms[ch.pid]?.let { ch.copy(nowPlaying = it) } ?: ch
    }

    if (playing != null && currentChannelIndex >= 0) {
        val reResolved = if (playing.pid.isNotBlank()) {
            allChannels.indexOfFirst { it.pid == playing.pid }
        } else {
            allChannels.indexOfFirst { it.name == playing.name && it.category == playing.category }
        }
        currentChannelIndex = if (reResolved >= 0) {
            reResolved
        } else {
            currentChannelIndex.coerceIn(0, allChannels.lastIndex)
        }
        channelAdapter.updatePlayingChannel(allChannels[currentChannelIndex])
    }

    updateCategoryTabLabels()
    // ... 其余逻辑不变
}
```

### P0-4 画质切换是"乐观提示"，失败无感知，还可能把偏好写坏

三处叠加：

1. `MainActivity.applyQualitySelection`（`:355-375`）先 `showNotice("已切换至 高清 540P")` 并**立刻写 SharedPreferences**，然后才调 `selectQuality`。
2. `WebViewLivePlayerController.selectQuality`（`:208-212`）把 `buildSelectQualityJs` 的返回值直接丢掉：`evaluateJavascript(js, null)`。而那个脚本明确定义了 `SWITCHED / NO_PLAYER / NOT_FOUND / FAILED` 四种返回值。
3. `GeckoLivePlayerController.selectQuality`（`:324-329`）在 `activePort == null` 时 `return`，连日志都没有。

所以只要站点改了 `controlBar` 结构、或用户在画质列表还没 ready 时就点了蓝光，用户看到的是"已切换成功"，画面毫无变化，且**这个错误的 fn 已经落盘**，下次启动还会继续用它。

修法：给 `PlayerCallbacks` 加一个回执，成功才提示。

```kotlin
// LivePlayerController.kt
data class PlayerCallbacks(
    ...,
    val onQualityApplyFailed: (option: QualityOption, reason: String) -> Unit,
)
```

```kotlin
// WebView
webView.evaluateJavascript(YangshipinBridgeScripts.buildSelectQualityJs(option)) { raw ->
    val result = raw?.trim('"').orEmpty()
    if (result != "SWITCHED") callbacks.onQualityApplyFailed(option, result)
}
```

```kotlin
// Gecko：postEval 支持回执，脚本尾部追加 bridge.onQualityResult(expectFn, result)
```

`MainActivity` 里改成"失败则回滚 `activeQualityFn` 并提示『该画质当前不可用』，不写 prefs"。Gecko 侧 `activePort == null` 时也应触发同一个失败回调，而不是静默 return。

### P0-5 `enforcePreferredQuality` 在 `activeFn` 为空时永远不切换

`YangshipinBridgeScripts.kt:323-343`：

```js
var activeFn = String((controlBar && controlBar.qualityNum) || player.currDef || '');
...
if (activeFn && activeFn !== String(target.fn) && window.__yspQualitySwitchedKey !== switchKey) {
```

`player.currDef` 的初值就是 `""`（见站点 `data`：`currDef:""`），`controlBar.qualityNum` 在起播前也常为空。这时 `activeFn` 是空串，`if (activeFn && ...)` 直接短路——**偏好画质永远不会被应用**，用户设了 720P 也一直停在默认 540P，而且这种"静默不生效"从日志里完全看不出来（所有异常都被 `catch (e) {}` 吞了）。

修法：把"未知"当成"需要切换"，而不是"不需要"。

```js
var needSwitch = !activeFn || activeFn !== String(target.fn);
if (needSwitch && window.__yspQualitySwitchedKey !== switchKey) { ... }
```

### P0-6 一次切换失败后，该频道永久不会再尝试（`__yspQualitySwitchedKey` 落盘太早）

`:330-342` 的 `__yspQualitySwitchedKey = switchKey` 写在**调用 `setQuality` 之前**，之后判据里又用它去重。于是只要 `setQuality` 那一次没生效（controlBar 未 ready、目标画质临时不可用、`setQuality` 抛异常被吞），这个频道在本次页面生命周期内就再也不会自动切画质了——而 `waitingQuality` 只等 5.5s，之后正常上报 PLAYING，用户看到的是"永远是 540P"。

修法：以"**观察到 `activeFn` 真的变成目标值**"作为成功标志，失败留给有限次重试。

```js
var switchKey = curPid + ':' + target.fn;
if (activeFn === String(target.fn)) {
    window.__yspQualitySwitchedKey = switchKey;   // 已达成，落盘
    window.__yspQualityTryCount = 0;
} else {
    if (window.__yspQualitySwitchedKey !== switchKey) {
        window.__yspQualitySwitchedKey = switchKey;
        window.__yspQualityTryCount = 0;
    }
    var tries = window.__yspQualityTryCount || 0;
    var stale = Date.now() - (window.__yspQualityTriedAt || 0) > 5000;
    if (tries < 2 && stale) {
        window.__yspQualityTryCount = tries + 1;
        window.__yspQualityTriedAt = Date.now();
        window.__yspPendingQualityFn = String(target.fn);
        window.__yspPendingQualityAt = Date.now();
        if (controlBar && typeof controlBar.setQuality === 'function') controlBar.setQuality(target);
        else if (typeof player.onChangeQuality === 'function') player.onChangeQuality(target);
        return true;
    }
}
```

### P0-7 蓝光 1080P 是会员画质，选中会把用户送进 VIP 墙，且连累所有频道

站点模板里写得很清楚：

```js
"fhd" != n.fn && "vr_4k" != n.fn || !t.showVipClock ? ... : e("span",{staticClass:"vip-tip"},[t._v("会员")])
```

即 `fhd`（蓝光 1080P）/ `vr_4k` 带"会员"角标。一旦用户在画质菜单里选了蓝光：

1. `__yspPreferredFn` 变成 `fhd`；
2. `enforcePreferredQuality` 里那段 `getLiveUrlsByVid` 猴补丁 `if ((!chosenDefn || chosenDefn === 'fhd') && __yspPreferredFn) chosenDefn = __yspPreferredFn` 会让**之后每个频道**都按 fhd 请求；
3. 非会员 → 触发会员校验 → `checkVipOverlay` 报 `VIP_REQUIRED`，文案是"该频道为央视频 VIP 会员专享频道"；
4. 用户于是认为"所有频道都变成 VIP 了"。同时 `applyQualitySelection` 已经把 `fhd` 写进 prefs，下次启动继续复现。

这是我最担心的一个失败模式：一个画质选项能把整个 app 变成不可用，而且重启不自愈。

修法（三选一，建议全做前两条）：

- 画质列表上报时带上会员标记，`QualityOption` 加 `val vipOnly: Boolean = false`，菜单里对 `fhd/vr_4k` 显示"会员"角标；
- `checkVipOverlay` 命中且 `__yspPreferredFn` 属于 `fhd/vr_4k` 时，**自动回落**到 540P 并重试一次，同时上报"该画质需会员，已切回高清"，而不是当成频道锁死；
- 原生侧"画质偏好"只在确认切换成功后才持久化（同 P0-4）。

---

## 3. 中优先级

### M-1 频道列表 signature 太弱，中间项变化不会刷新

`YangshipinBridgeScripts.kt:167-171`：

```js
var sig = cctv.length + ':' + weishi.length + ':'
        + (cctv[0] ? (cctv[0].pid || cctv[0].name) : '') + ':'
        + (weishi[0] ? (weishi[0].pid || weishi[0].name) : '');
```

只取了长度 + 首项。中间某个频道下线 / 新增 / 从免费变限免（长度不变、首项不变）时，列表永远不会更新，用户会看到一个点了没反应的频道。改成 pid 全量拼接即可（60 项 ≈ 600 字节，且只在变化时跨桥）：

```js
var sig = [cctv, weishi].map(function (list) {
    return list.map(function (x) { return x.pid || x.name; }).join(',');
}).join('|');
```

### M-2 超时不区分"正在播"和"正在起播"，直播中途缓冲会误报错误

`loadTimeoutRunnable` 只在 `PLAYING / VIP_REQUIRED / ERROR` 时被移除（两个 controller 都一样）。`BUFFERING` 不移除也不重置，所以直播看了半小时后网络抖动 28s，就会弹"直播加载超时"全屏错误浮层——但流其实还在。同理 `onPause` 时 WebView 的页面定时器停了，native 的 Handler 还在走，切回来后一进来就是错误浮层。

建议：

- `BUFFERING` 分支里重置计时器（`removeCallbacks` + `postDelayed`）；
- `onPause` 移除 `loadTimeoutRunnable`，`onResume` 且未 PLAYING 时重新计时；
- 错误态渲染时，如果 `hasReportedPlayingForGen == true`，只弹提示条不遮全屏。

### M-3 导航白名单是精确 host，任何 apex / 子域跳转都会白屏

`WebViewLivePlayerController.shouldBlockNavigation`（`:167-174`）与 `GeckoLivePlayerController.onLoadRequest`（`:79-92`）都是 `host == "www.yangshipin.cn"` 才放行。目前 `www.yangshipin.cn/tv/home` 不跳转（我实测确认），所以现在没问题；但站点只要有一次 302 到 `yangshipin.cn` 或 `m.yangshipin.cn`，App 就直接白屏且没有任何提示。

改成后缀匹配更稳：

```kotlin
val host = uri.host?.lowercase().orEmpty()
return !(host == "yangshipin.cn" || host.endsWith(".yangshipin.cn"))
```

### M-4 Gecko 的 `onLoadError` 会把"我们自己 stop 掉"的加载报成错误

`loadFullPage` 里先 `session.stop()` 再 `loadUri`（`GeckoLivePlayerController.kt:345-349`），而 `onLoadError`（`:95-108`）对任何错误都直接 `PlaybackState.ERROR`。切台时先 stop 旧加载是常规操作，容易闪一个"页面加载失败（错误码 x）"再被下一个 LOADING 覆盖。

建议过滤掉中断类错误（`WebRequestError.ERROR_NET_ABORT` / 类似 code），或加一个 `expectingAbort` 标志位。

### M-5 `ensureBuiltIn` 失败时静默降级，用户只会看到 65s 后"加载超时"

`GeckoLivePlayerController.kt:185-193`：`ensureBuiltIn` 的失败回调里同样 `extensionReady = true` 并继续 `loadUri`。可是桥接扩展没装上 = `content.js` 不执行 = 没有 `__yspBridge` = 永远收不到 `PLAYING` = 65s 后通用超时文案。

这里应该直接把原因告诉用户：

```kotlin
{ error ->
    Log.e(TAG, "Failed to install built-in bridge extension", error)
    extensionReady = true
    callbacks.onStateChanged(
        PlaybackState.ERROR,
        "内置播放内核初始化失败，请重启应用或改用 lite 轻量版",
    )
    pendingLoadUrl = null
}
```

### M-6 画面切换的 `elapsed >= 2400` 兜底会让旧频道"闪现"

`YangshipinBridgeScripts.kt:393-396`：

```js
var matchesNewChannel = (window.__yspSwitchAt === 0)
    || (window.__yspExpectedStreamId && video.id === ('myvideo' + window.__yspExpectedStreamId))
    || (curSrc && curSrc !== window.__yspPrevSrc && elapsed >= 450)
    || (elapsed >= 2400);
```

最后一条是无条件放行。站点切台时 `<video>` 元素是**复用**的（只是 `src` 变），所以存在"旧流还在播、新 src 还没挂上"的窗口，2.4s 一到就上报 PLAYING、隐藏加载层，用户看到上一秒还是上一个台。

建议把无条件的那条改成"元素身份变了才放行"：

```js
// buildSwitchChannelJs 里记录
window.__yspPrevVideo = curVideo;
// enforceVideoFullscreen 里
var videoRecreated = window.__yspPrevVideo && video !== window.__yspPrevVideo;
var matchesNewChannel = (window.__yspSwitchAt === 0)
    || (window.__yspExpectedStreamId && video.id === ('myvideo' + window.__yspExpectedStreamId))
    || (curSrc && curSrc !== window.__yspPrevSrc && elapsed >= 450)
    || (videoRecreated && elapsed >= 2400);
```

### M-7 安全配置放得太开

`WebViewLivePlayerController.configureWebView`（`:65`）`MIXED_CONTENT_ALWAYS_ALLOW`，加上 manifest 的 `usesCleartextTraffic="true"` 和 `network_security_config.xml` 的 `cleartextTrafficPermitted="true"`。播放链路全程 https（`yangshipin.cn`、`sapi.yangshipin.cn`），没有明文需求。建议收到 `MIXED_CONTENT_NEVER_ALLOW` + 关掉 cleartext，减少被中间人注入脚本（进而调用 `AndroidTvBridge`）的面。

---

## 4. 线上契约核验结果（今天实测）

| 代码依赖 | 实际站点 | 结论 |
| --- | --- | --- |
| `vm.tabA` / `vm.tabB` 为数组、项含 `pid/channelName/tvLogo/streamId/isVip/isLimitedFree` | `tabA:n[0],tabB:n[1]`，模板里 `n.channelName`、`n.isVip`、`n.isLimitedFree`、`n.tvLogo`；`setTvConfig(tvIndex.pid, tvIndex.streamId, tvIndex.coverUrl, tvIndex.viewRights, tvIndex.payType, tvIndex)` | ✅ 完全一致 |
| `vm.changeTV(item)`，同 pid 需调 `vm.init()` | `changeTV:function(t){t.pid!==this.tvIndex.pid&&(...t.tvIndex=t;...this.init())}` | ✅ 同 pid 会直接 return，代码里特判 `init()` 是必要的 |
| `vm.tvIndex / vm.nowPlayItem / vm.jiemudanInfo[].sta / .startTime` | `nowPlayItem` 由 `u()` 计算出的 `nowJiemu`；`sta` 语义 1=已播 2=在播 3=未播 | ✅ `sta === '2'` 正确 |
| `player.getLiveUrlsByVid(pid, vid, defn = 'fhd', adjust = 1)` | `getLiveUrlsByVid:function(t,e){var o=n[2]||"fhd", a=n[3]||1}` | ✅ 猴补丁改默认画质能生效 |
| `player.myPoster.$refs.controlBar`，含 `qualityList[].fn/cname/name`、`qualityNum`、`setQuality()` | `<contro-bar-pc ref="controlBar">`；模板 `t.qualityNum==n.fn`、`t._l(t.qualityList,...)`、`click:t.setQuality(n)` | ✅ |
| `<video id="myvideo"+videoConfig.vid>`，且 `vid === tvIndex.streamId` | `attrs:{id:"myvideo"+t.videoConfig.vid}`，`setTvConfig(tvIndex.pid, tvIndex.streamId, ...)` | ✅ |
| CSS `.tv-main-con-r-list-left-imga/-imgb`、`-tag`、`.tv-zhan-title` | 均在模板中 | ✅ |
| 页面 CSP 允许内联脚本（compat 用 `<script>.textContent` 注入） | 响应头只有 `Content-Security-Policy: frame-ancestors 'self'`，无 `script-src` | ✅ 当前可用（CDN 策略变更风险需留意） |
| `www.yangshipin.cn/tv/home` 不跳转到 apex | 200，无重定向 | ✅ |

一句话：**桥上依赖的东西今天都还成立，问题不在"耦合点失效"，而在失败路径的处理**。

---

## 5. 建议补一个"运行时自检"

这是本仓库最需要的一层防护：所有耦合点（VM 字段、方法名、DOM 类名）都是无提示的软依赖，站点一次改版，表现是"黑屏/一直加载"，排查成本极高。

建议在 `buildCoreInjectJs` 结尾加一个一次性自检，把结果上报给原生（日志 + 可选上报）：

```js
function selfTest() {
    var r = { vm: false, tabA: 0, tabB: 0, controlBar: false, video: false, quality: 0 };
    try {
        var vm = window.__yspFindTvVm();
        r.vm = !!vm;
        if (vm) { r.tabA = (vm.tabA || []).length; r.tabB = (vm.tabB || []).length;
                  var p = vm.$refs && vm.$refs.player;
                  var cb = p && p.myPoster && p.myPoster.$refs && p.myPoster.$refs.controlBar;
                  r.controlBar = !!cb;
                  r.quality = (cb && cb.qualityList || []).length; }
        r.video = !!document.querySelector('video[id^="myvideo"]');
    } catch (e) {}
    return r;
}
```

启动 5s 后跑一次，`vm && tabA > 0 && video` 全部命中才打 `BRIDGE_OK`，否则 `BRIDGE_DEGRADED` + 具体缺哪项。配合一个"站点资源版本号"（把 `app.xxxx.js` 的 hash 也带出来），以后线上反馈"打不开"时可以一秒区分是网络问题还是页面改版。

---

## 6. 低优先级

- `WebViewLivePlayerController.destroy()`（`:242-249`）`webView.destroy()` 前没有从父容器移除，`fullscreenContainer` 里的 customView 同理；建议 `(webView.parent as? ViewGroup)?.removeView(webView)`。
- `lastExtractedSignature` 在 JS 桥线程读写、未标 `@Volatile`（理论竞态，实际影响小），或干脆整体 `mainHandler.post` 后再比较。
- `checkPlayerRetryError` 命中后 `return true`（`:236`、`:257`）会连带跳过 `video.controls = false` 等全屏维护 2 秒，可能闪出原生控制条。建议只跳过与重试相关的分支。
- 频道编号是**全局连续**（CCTV 在前、卫视在后），而抽屉按分类展示，于是卫视 tab 里第一项显示"21 北京卫视"。数字键直达用的也是全局号，逻辑自洽但对用户不直观；如果打算保持，建议在 OSD 里明确"全局频道号"，否则改成分类内独立编号（需同时改 `resolveChannelNumber`）。
- `buildSwitchChannelJs` 里 `'$categoryKey' === 'WEISHI'` 这种"把 Kotlin 常量插进 JS 再比较字符串"的写法，可读性差且容易被误改，建议直接插 `selectIndex` 的整数值。
- `mainHandler.postDelayed({ injectFullscreenAndBridgeScript() }, 800L/2000L)` 没有对应的 `removeCallbacks`，快速连续切台时会重复注入（脚本幂等，无害，但可以省）。

---

## 7. 修改优先级建议

1. **P0-7 + P0-4**：画质相关的"会员墙 / 假成功 / 坏偏好落盘"，这是唯一能让 App 整体不可用的路径。
2. **P0-1**：lite 版在老设备上的错误文案，改造成本最低、用户收益最直接。
3. **P0-2**：compat 切台二次加载，直接影响老盒子体验。
4. **P0-3 + M-1**：列表刷新与索引/签名的一致性。
5. **P0-5 + P0-6**：画质偏好真正生效、失败可重试。
6. 其余按 M / 低优先级排。
