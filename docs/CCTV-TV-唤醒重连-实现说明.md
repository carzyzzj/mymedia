# 唤醒重连：让唤醒后播的是"网页端此刻的画面"

按你选的 **B（0~4 层全套）** 落地。核心不是"再调一次 reload"，而是**先盖住僵尸帧 → 绕缓存重连 → 用画面证据确认真的在播 → 不行就重建内核**。

> 已用 JDK 17 + SDK 35 实编译通过（`assembleLiteDebug` 49s / `assembleCompatDebug`+`assembleLiteRelease` 75s，0 Kotlin 警告，单测 7/7，`lintVital` 通过）。产物见 `apk/`。

---

## 一、唤醒后的时序

```
电源键唤醒
   │
   ├─① onResume / SCREEN_ON 命中（熄屏≥2s 或后台≥20s）
   │
   ├─② 立刻 showLoadingOverlay（不透明黑底 + "正在恢复直播画面…"）
   │     ← 僵尸帧在这 100ms 内被彻底盖住，用户不会再看到休眠前那一定格
   │
   ├─③ playerController.reconnect()
   │     · URL 追加 &__wake=<ts> 破缓存（原有 query 保留）
   │     · WebView 额外 cacheMode=LOAD_NO_CACHE + clearCache(false)，15s 后恢复 LOAD_DEFAULT
   │     · 新文档注入看门狗 buildWakeWatchdogJs(gen)
   │
   ├─④ 看门狗每 700ms 采样 <video>：currentTime / seekable.end / readyState
   │     · 落后直播沿 >6s → 自动 seek 到 liveEdge-1（只追一次）
   │     · 推进中且 lag ≤6s → 报 WAKE_READY
   │     · 8s 不动 或 20s 未达标 → 报 WAKE_STALLED
   │
   ├─⑤ WAKE_READY → 撤遮罩 + 顶部提示"直播画面已恢复"
   │
   └─⑥ WAKE_STALLED / 12s 无结论 / 恢复期间报 ERROR
         → destroy() 旧内核 → createPlayerController() 原地重建 → switchToChannel(当前频道)
         → 新内核出 PLAYING 即判定恢复（旧内核已销毁，不会误报）
         → 重建后 20s 仍不行 → 错误页「唤醒后无法重新连接直播」
```

## 二、关键阈值

| 参数 | 值 | 含义 |
| --- | --- | --- |
| `WAKE_MIN_SLEEP_MS` | 2s | 熄屏不足 2s 不算"睡过" |
| `BACKGROUND_REFRESH_MS` | 20s | 没有屏幕广播时的后台兜底 |
| `WAKE_REFRESH_DEBOUNCE_MS` | 4s | SCREEN_ON + USER_PRESENT 连发去抖 |
| `WAKE_RECONNECT_TIMEOUT_MS` | 12s | 重连阶段等看门狗的窗口 |
| `WAKE_REBUILD_TIMEOUT_MS` | 20s | 重建阶段等出画的窗口 |
| 看门狗 frozen | 8s | currentTime 不动多久判死 |
| 看门狗总窗口 | 20s | 超过直接报 STALLED |
| 追帧阈值 | lag > 6s | 落后直播沿多少才 seek |

## 三、逐文件改动（6 个文件，patch 701 行）

**`player/LivePlayerController.kt`**
- 接口新增 `reconnect()`（`reload()` 保留原样，正常重载还走它）。
- `PlayerCallbacks` 新增 `onWakeRecovered` / `onWakeStalled`，都带默认实现，旧调用点不用改。

**`player/YangshipinBridgeScripts.kt`**
- 新增 `WAKE_WATCHDOG_TIMEOUT_MS`、`buildWakeWatchdogJs(generation)`。
- 看门狗是纯 JS、独立注入，**不动原有 core 桥**：core 负责状态机，看门狗只做"画面是否真的在走"的采样与追帧。

**`lite/.../WebViewLivePlayerController.kt`**
- `reconnect()`：破缓存 URL + `LOAD_NO_CACHE` + `clearCache(false)`，15s 后还原 `LOAD_DEFAULT`。
- `injectFullscreenAndBridgeScript()` 在 `wakeRecoveryPending` 时追加看门狗。
- `onPlayerState` 增加 `WAKE_READY` / `WAKE_STALLED` 分支。
- `switchToChannel` 清掉待恢复标记（用户主动切台就不再纠结局）。

**`compat/.../GeckoLivePlayerController.kt`**
- 同上，注入走 `postEval(port, ...)`；破缓存靠 URL 参数 + `session.stop()`，**没用 `LOAD_FLAGS_BYPASS_CACHE` 常量**——那个常量我没在你这份 GeckoView 143 上验证过，避免写一个编不过的 API；如需更强可以后续加一行。

**`MainActivity.kt`**
- `setupPlayer()` 拆出 `createPlayerController()`，重建时直接换实例。
- 新增 `WakeRecoveryState { NONE, RECONNECTING, REBUILDING }` + `armWakeTimeout` / `onWakeRecoveryTimeout` / `rebuildPlayerForWake` / `finishWakeRecovery`。
- `refreshPlaybackAfterWake()` 改为驱动状态机（原来只有一句 `reload()`）。
- `hideLoadingOverlay()` 在恢复期间直接 return —— **这是防僵尸帧的关键闸门**，否则 PLAYING 一来遮罩就撤了。
- `showLoadingOverlay()` 在恢复期把状态文案换成「正在恢复直播画面…」。
- `PLAYING`：REBUILDING 阶段直接判定恢复；正常阶段恢复中不弹 OSD。
- `ERROR`：恢复期间不弹错误页，直接转重建。

**`res/values/strings.xml`**
- 新增 3 条：`wake_recovering_status` / `wake_recovered_notice` / `wake_recover_failed_detail`。

布局没改：`loadingOverlay` 本身就是 `match_parent` + `@color/tv_black` 不透明层，直接复用当遮罩，比新增一个 view 更稳（z 序已在播放器之上）。

## 四、为什么这样能治"还是休眠前的画面"

1. **僵尸帧的本质是 Surface 上没人擦的那一帧**。原来 `reload()` 期间遮罩不留、旧帧继续显示；现在遮罩在 `onResume` 第一时间盖上，并且**只有看门狗确认画面在推进才撤**。
2. **`reload()` 会命中 HTTP 缓存**，醒来拿到的可能是旧清单。现在 URL 带 `__wake=<ts>`、WebView 还关缓存，服务端必然回新清单。
3. **"播了但播的是半小时前"** 用直播沿判定解决：lag > 6s 就 seek 到 edge-1，之后每轮采样都要 lag ≤ 6s 才算 READY。
4. **解码器/renderer 死了** 的极端情况，reload 救不回来；这时重建内核，相当于进程内做了一次干净的播放器初始化。

## 五、真机验证（重点看这几条）

```
adb logcat -s MainActivity WebViewLivePlayer GeckoLivePlayer
```

正常路径应看到：

```
wake: reconnect CCTV13 (600001811)
reconnect after wake: https://www.yangshipin.cn/tv/home?pid=600001811&__wake=1765...
wake watchdog ready (lag=1.3)
wake: recovered, reveal picture
```

异常自愈路径：

```
wake watchdog stalled (frozen lag=42.0 rs=2)
wake: stalled (frozen lag=42.0 rs=2), rebuild kernel
wake: recovered, reveal picture          ← 重建后出画
```

检查清单：

1. 播 5 分钟 → 休眠 1 分钟 → 唤醒：先黑屏 loading「正在恢复直播画面…」，随后恢复；**画面应与手机端央视频同频道基本对齐（差 ≤2s）**。
2. 休眠 10 分钟再唤醒：同上，注意 lag 日志是否被追帧拉到 6s 内。
3. 休眠 1s 内立刻唤醒：不应触发（2s 门槛）。
4. 唤醒后立刻按 OK 开频道列表：恢复状态不应把列表顶掉。
5. 唤醒恢复失败（可拔网线制造）：应出现「唤醒后无法重新连接直播，请按『重新加载』或切换频道」，按重试能恢复。
6. 会员画质/偏好画质：唤醒后仍是原画质（reload 会带 `preferredFn`）。
7. compat 包同 1~2 验一遍（Gecko 重建耗时更长，注意 20s 窗口是否够）。

## 六、可能需要回调的参数

- 低端盒子首帧慢 → 把看门狗 frozen 阈值 8s 调到 10~12s（`buildWakeWatchdogJs`）。
- 重建太慢/太贵 → 把 `WAKE_REBUILD_TIMEOUT_MS` 调大，或干脆关掉重建只保留遮罩+重连。
- 觉得追帧会重新缓冲 → 删掉看门狗里 `if (!seekedOnce && lag > 6)` 那一段，只等它自己追上。
- 唤醒不想每次都重连（有的盒子休眠其实不断网）→ 菜单里关掉「唤醒后自动刷新」即可，本次逻辑全部包在那个开关后面。
