# CCTV-TV 修改说明（对应《CCTV-TV-代码审查.md》）

本次共改 **6 个文件**，全部围绕"失败路径可感知、状态不被污染"。没有改解析器、没有改 UI 布局、没有改包名/版本号。

- 补丁：`CCTV-TV-fix.patch`（unified diff，`a/` `b/` 前缀，可在仓库根目录 `git apply`）
- 整文件：`patched/` 目录，路径与仓库一致，可直接覆盖

---

## 一、先说一处撤销

报告初稿的 **P0-2（compat 切台后 2.2s 强制整页重载）是误判**。落地时逐行核对发现 `onSwitchResult` 分支里已经有：

```kotlin
pendingSwitchFallbackRunnable?.let { mainHandler.removeCallbacks(it) }
```

页内切台一有回执，兜底重载就会被取消，只有"脚本没跑通 / 端口断了、压根收不到回执"时才生效。这个设计是对的，**代码未做改动**。报告已同步标注撤销。

---

## 二、逐文件改动

### 1. `LivePlayerController.kt`

```kotlin
enum class PlaybackState {
    IDLE, LOADING, BUFFERING, PLAYING, VIP_REQUIRED,
    QUALITY_FALLBACK,   // 新增：会员画质自动回落
    ERROR,
}

data class PlayerCallbacks(
    ...
    val onQualityApplyFailed: (option: QualityOption, reason: String) -> Unit = { _, _ -> },
)
```

`onQualityApplyFailed` 带默认实现，任何旧调用点不改也能编译（`MainActivity` 已接上）。

### 2. `YangshipinBridgeScripts.kt`（核心）

**a) 引擎能力自检（P0-1）**
注入脚本启动时检测 `WebAssembly.instantiate`，不支持就 `notifyState('ENGINE_UNSUPPORTED', ...)`。原生把它映射为 `PlaybackState.ERROR`，用户看到的是一句能照做的提示，而不是"直播数据请求失败"。

**b) 列表签名全量化（M-1）**
`长度 + 首项` → `长度 + 全量 pid/name/VIP 位`，中间频道上下线、变成限免都会触发刷新。

**c) 会员画质自动回落（P0-7）**
新增 `vipQualityFallback()`：命中会员墙且当前偏好是 `fhd`/`vr_4k` 时，回落到 `hd`（高清 540P），清掉去重键重试，并上报 `QUALITY_FALLBACK`。原生收到后**同时把 SharedPreferences 里的偏好改回 540P**，避免下次启动再撞一次。

关键点：上报回落消息用的是独立标记 `__yspFallbackReportedGen`，**没有占用 `__yspReportedGen`**——否则后续真正的 `PLAYING` 就发不出来了，加载层会一直挂着直到 28s 超时。

**d) 画质重试模型（P0-5 + P0-6）**

```js
// 旧：activeFn 为空直接短路，偏好画质永远不会应用
if (activeFn && activeFn !== target.fn && ...)

// 新：只有"观察到 activeFn === target.fn"才算成功落盘
if (activeFn === targetFn) { 落盘 switchKey, tries=0 }
else if (未标记失败 && tries < 2 && 距上次尝试 > 5s) { 再试一次 }
else if (tries >= 2 && 距上次尝试 > 5s) { 标记本频道放弃 }
```

`__yspQualityTryCount` / `__yspQualityTriedAt` / `__yspQualityFailedFn` 三个新状态；切台和手动选画质时都会重置。

**e) 闪台修复（M-6）**
`buildSwitchChannelJs` 里记录 `__yspPrevVideo`，时间兜底从"只要过了 2.4s"改成"元素被重建 **且** 过了 2.4s"。站点切台一般复用同一个 `<video>`，只按时间放行会在旧流还在播时误报 `PLAYING`。

**f) 自检上报（报告第 5 节）**
启动 5s 后上报一次 `DIAGNOSTIC`：`vm=1,tabA=36,tabB=31,controlBar=1,quality=3,video=1`。原生只打日志，用于线上区分"网络问题"和"页面改版"。

**g) 其它**
`buildSwitchChannelJs` 里 `'$categoryKey' === 'WEISHI'` 这类字符串比较换成整数 `selectIndex`；DOM 兜底选择器同步用整数判断。

### 3. `WebViewLivePlayerController.kt`

| 改动 | 说明 |
| --- | --- |
| `selectQuality` 读取脚本返回值 | `SWITCHED` 之外的 `NO_PLAYER/NOT_FOUND/FAILED` 回调 `onQualityApplyFailed`，不再假装成功 |
| `armLoadTimeout()` | 统一"先 remove 再 post"，避免多个超时叠在一起 |
| `onPause` / `onResume` | 后台移除计时器；`loadTimeoutPaused` 标记保证**只有真的暂停过**才重建，不会把首次加载的 45s 缩短成 28s |
| `BUFFERING` | 已出过画面 → 取消超时；没出过画面 → 重新计时 |
| 新状态 | `QUALITY_FALLBACK` / `ENGINE_UNSUPPORTED` / `DIAGNOSTIC` |
| `shouldBlockNavigation` | `host == "www.yangshipin.cn"` → `yangshipin.cn` 或 `*.yangshipin.cn` |
| `destroy()` | 先从父容器移除 WebView 与 customView 再 `destroy()` |

### 4. `GeckoLivePlayerController.kt`

除上表同款改动外，另外三处：

| 改动 | 说明 |
| --- | --- |
| `onLoadError` 抑制自伤 | 自己 `session.stop()` 引发的错误也是走 `onLoadError`，用 `lastSelfStopAt` 在 1.5s 内忽略，避免闪一个假的"页面加载失败" |
| `ensureBuiltIn` 失败 | 以前静静继续加载 → 必然 65s 超时；现在直接 `ERROR("内置播放内核初始化失败…")` |
| `selectQuality` 端口为空 | 以前静默 `return`，现在回调 `onQualityApplyFailed(option, "BRIDGE_NOT_READY")` |

### 5. `MainActivity.kt`

**a) 列表刷新后重定位当前频道（P0-3）**

```kotlin
val playing = allChannels.getOrNull(currentChannelIndex)   // 先记身份
allChannels = extracted.map { ... }
currentChannelIndex = indexOfFirst { it.pid == playing.pid }  // 再按 pid 找回
                      ?: indexOfFirst { it.name == playing.name && 同分类 }  // 退化为按名字
                      ?: coerceIn(0, lastIndex)
```

**b) 画质"确认后才算成功"（P0-4）**

新增三个字段：

```kotlin
private var confirmedQualityFn: String = ""            // 页面真实上报的画质
private var pendingQualityOption: QualityOption? = null // 等待确认的切换
private var rollbackQualityOption: QualityOption? = null// 失败时回滚到哪一档
```

- 选画质 → 只更新 UI 并进入 pending，**不写 prefs、不弹"已切换"**
- 页面回报 `activeFn == pending.fn` → 才算成功：写 prefs + 提示"已切换画质：xxx"
- 6s 无确认 → 回滚 UI + 提示"「蓝光 1080P」当前不可用，已切回原画质"
- 原生直接失败（脚本返回 NOT_FOUND / 端口未就绪）→ 立即回滚，不等 6s

**c) `QUALITY_FALLBACK` 分支**
把 `fhd/vr_4k` 偏好改回 `hd` 并持久化，提示"该画质需要会员，已切回 高清 540P"，同时清掉 pending，避免 6s 后再弹一次"不可用"。

### 6. `values/strings.xml`

```xml
<string name="quality_unavailable_format">「%1$s」当前不可用，已切回原画质</string>
<string name="quality_vip_fallback">该画质需要会员，已切回 高清 540P</string>
```

---

## 三、刻意没有改的

| 项 | 原因 |
| --- | --- |
| P0-2 切台兜底 | 初稿误判，现有逻辑正确 |
| M-7 `MIXED_CONTENT_NEVER_ALLOW` / 关 cleartext | 央视频部分 CDN 可能下发 `http` 分片，收紧后可能直接黑屏。必须先在真机抓一次流地址确认全 https 再改，否则是拿播放可用性换一个低收益的安全项。代码里已留注释说明 |
| 频道编号全局/分类内的产品一致性 | 涉及 `resolveChannelNumber` 和 OSD 文案，属于产品决策，不适合我替你定 |
| `lastExtractedSignature` 加 `@Volatile` | 实际是"JS 桥线程读写、UI 线程只读去重后结果"，竞态影响可忽略，改了反而增加噪音 |

---

## 四、验证情况（请注意）

**没有编译过。** 本机没有 JDK，也没有 Android SDK（`java` / `ANDROID_HOME` 都不存在），无法跑 `gradlew`。已做的静态验证：

1. 3 段注入 JS（`buildCoreInjectJs` / `buildSwitchChannelJs` / `buildSelectQualityJs`）从 Kotlin 原始字符串中抽出、替换模板变量后，用 `node --check` 全部通过；
2. 5 个 Kotlin 文件的括号/字符串/原始字符串配平检查通过（跳过字符串与注释的逐字符扫描）；
3. 新增的枚举分支、回调字段、字符串资源 id 逐一比对过调用点。

请在你的机器上先跑：

```powershell
.\gradlew.bat testLiteDebugUnitTest assembleLiteRelease
.\gradlew.bat assembleCompatRelease
```

单测只覆盖解析器与导航器，本次未触碰，应该仍然全绿。

---

## 五、真机验证清单（按优先级）

1. **画质**：菜单键 → 选 720P → OSD 徽标变成"超清 720P"且**不是抢先弹出**；重启后仍是 720P。
2. **会员画质**：非会员选"蓝光 1080P" → 应看到"该画质需要会员，已切回 高清 540P"，然后**换到任意其他频道仍能正常播放**（这是本次最重要的回归点，旧版会全站变 VIP）。
3. **画质不可用**：断网瞬间选画质 → 6s 后应回滚并提示"不可用"，不写 prefs。
4. **老设备（lite）**：Android 5/6 且 WebView 版本低的盒子 → 应直接提示"WebView 版本过低，请安装 compat 兼容版"，而不是"直播数据请求失败"。
5. **闪台**：连续按 ▲▼ 10 次，观察是否出现"上一秒还是上一个台"的画面；`PLAYING` 不应在换源前上报。
6. **长播缓冲**：播放 10 分钟后断网 30s 再恢复 → 不应弹"直播加载超时"全屏错误。
7. **前后台**：切后台 30s 回来 → 直接继续播，不出现错误浮层。
8. **列表刷新**：`adb logcat` 里看到第二次 `onChannelsJson` 后，OSD 显示的仍是当前频道（不是列表里同下标的另一个台）。
9. **自检**：`adb logcat -s WebViewLivePlayer GeckoLivePlayer`，启动 5s 后应有 `bridge diag: vm=1,tabA=..,controlBar=1,quality=..,video=1`。若 `vm=0` 或 `controlBar=0`，说明站点又改版了，按报告第 4 节的对照表去修。
