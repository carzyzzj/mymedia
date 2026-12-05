# 菜单设置项：开机自动播放 + 休眠唤醒自动刷新

遥控器 **MENU 键** 弹出的菜单里，画质列表下方加了两个设置项：

- **开机自动播放** —— 开机（`BOOT_COMPLETED`）自动拉起 App 进 CCTV13 直播；默认关。
- **唤醒后自动刷新** —— 盒子按电源键是休眠、再按唤醒，唤醒后自动整页重连当前频道；**默认开**，装上就生效。

---

## 一、交付文件

整文件替换，路径与仓库一致（本目录 `patched-src/` 下按原相对路径存放）：

| 文件 | 类型 | 改动 |
| --- | --- | --- |
| `app/src/main/java/com/cctv/tv/data/AppPreferences.kt` | 新增 | 偏好单一来源：prefs 文件名、画质 key、`auto_start_on_boot`、`refresh_on_wake` |
| `app/src/main/java/com/cctv/tv/BootAutoStartReceiver.kt` | 新增 | 开机广播接收器，读偏好决定是否拉起 MainActivity |
| `app/src/main/AndroidManifest.xml` | 修改 | `RECEIVE_BOOT_COMPLETED` + receiver（含厂商 QUICKBOOT 兜底 action） |
| `app/src/main/res/layout/activity_main.xml` | 修改 | 画质列表下方插入 `bootAutoStartRow` / `wakeRefreshRow` 两行 |
| `app/src/main/res/values/strings.xml` | 修改 | 开关文案、两个设置项标题、提示语 |
| `app/src/main/java/com/cctv/tv/MainActivity.kt` | 修改 | 菜单两项设置、休眠唤醒广播、唤醒后重连、prefs 改用 `AppPreferences`、`EXTRA_LAUNCHED_FROM_BOOT` |

> `patched/` 目录是**上一轮**（播放器桥接修复）的快照，别和 `patched-src/` 混用；最新状态以 `patched-src/` + `apk/` 为准。

---

## 二、菜单长这样

```
画质选择
─────────────
 蓝光 1080P
 高清 540P   当前
 ...
─────────────
 开机自动播放        关
 唤醒后自动刷新       开      ← 默认开
─────────────
▲▼ 选择 · OK 确认/开关 · 返回 关闭
```

- ▲▼ 在画质项与两行设置之间循环（总条目 = `画质数 + 2`，复用 `ChannelNavigator` 取模）。
- OK 的判定走 `focusedMenuSettingIndex()`（看真实焦点），`requestFocus()` 万一没成功也不会把画质项当开关。
- 开关行 `isSelected` 语义与画质项一致：红框 = 已开启；焦点态 `isActivated` 由列表项自己管理。
- 画质列表中途刷新（切台、首帧回报）时，若焦点停在设置行会保持不动。

---

## 三、开机自动播放（默认关）

1. 收 `BOOT_COMPLETED` / `QUICKBOOT_POWERON`（含 HTC 私有 action）。
2. 读 `AppPreferences.isAutoStartEnabled()`，false 直接 return（不改组件 enabled，开关即时生效）。
3. `goAsync()` 撑住广播，延迟 2.5s 再 `startActivity`，避开开机瞬间桌面/存储未就绪。
4. Intent 带 `NEW_TASK | CLEAR_TOP | SINGLE_TOP` + `EXTRA_LAUNCHED_FROM_BOOT`，全部包在 try/catch 里。
5. 想默认开启：把 `isAutoStartEnabled()` 里 `getBoolean(KEY_AUTO_START_ON_BOOT, false)` 改成 `true`。

---

## 四、休眠唤醒自动刷新（默认开）

盒子的"电源键"是休眠不是退出，挂起期间 WebView/GeckoView 里的 `<video>` 基本已经死了，靠页面自己恢复不可靠，所以唤醒后**整页 reload 重新拉流**。

触发条件（任一命中，且偏好为开）：

1. **屏幕广播**：动态注册 `ACTION_SCREEN_OFF` / `ACTION_SCREEN_ON` / `ACTION_USER_PRESENT`。熄屏 ≥ 2s 再亮屏才算"睡过"，避免误触。
2. **生命周期兜底**：`onPause → onResume` 间隔 ≥ 20s（有些盒子不发屏幕广播，或直接冻进程；用 `elapsedRealtime` 计时，深睡时间也算进去）。

唤醒后做什么（`refreshPlaybackAfterWake()`）：

- 4s 去抖，防止 SCREEN_ON 和 USER_PRESENT 连发触发两次重载；
- 关掉画质菜单/频道抽屉、收掉错误层和 OSD；
- `showLoadingOverlay(当前频道)` + `playerController.reload()`（reload 走同一个 `currentUrl`，不会跳回 CCTV13）；
- 顶部提示「已从休眠唤醒，正在重新连接直播…」；
- 还没拿到频道列表时（例如刚启动就熄屏）退回 `startAppWithYangshipinCctv13()`。

两个内核的 `reload()` 都是 `loadFullPage(currentUrl)`，会重新注入桥接脚本，并沿用 `preferredQualityFn` —— 唤醒后仍是你选的那档画质，不会被重置回 fhd。

---

## 五、已知限制

1. **Android 10+ 后台启动 Activity 限制**：`BOOT_COMPLETED` 里 `startActivity` 可能被系统拦（logcat：`Background activity start ... blocked`）。需要机型允许"自启动 / 后台弹出界面"，或把 App 设为**默认桌面**。
2. **首次安装后要先手动启动一次**，否则收不到 `BOOT_COMPLETED`（stopped-state 规则）。
3. **完全不发广播、也不 pause 的深度待机**（少数盒子把进程冻死不出任何回调）：唤醒等于冷启动，走正常启动路径（CCTV13）。若想恢复到上次频道，需要额外持久化 `last_channel_pid`，本轮没做。
4. **画质项很多时面板变高**：面板是 `wrap_content`，两行设置再占约 110dp，真机上如果超屏需要给 `qualityRecyclerView` 加高度上限。

---

## 六、真机验证清单

1. MENU 打开菜单 → ▼ 到底依次停在「开机自动播放」「唤醒后自动刷新」；两行红框/放大动画正常。
2. 两行各自 OK 能切「开/关」，提示语正确；退出重进状态保持。
3. **唤醒刷新**：开着直播 → 按电源键休眠 30s → 再按唤醒 → 应出现 loading + 「已从休眠唤醒，正在重新连接直播…」，随后恢复播放，频道不变。
4. 快速按电源键（休眠 1s 内唤醒）→ 不应触发重连。
5. 关掉「唤醒后自动刷新」→ 重复第 3 步，不重连（仍可能因页面自身状态显示旧帧，属预期）。
6. 从系统设置页返回（后台 ≥ 20s）→ 也会重连一次，属预期设计。
7. 开机自动播放：开启后重启盒子 → 约 2.5s 后进 CCTV13；失败抓 logcat 搜 `BootAutoStart` / `MainActivity`。
8. 唤醒重连后画质保持（例如之前选的 hd，唤醒后仍是 hd）。

---

## 七、编译结果（JDK 17 + SDK 35 实编译）

| 项 | 版本 / 结果 |
| --- | --- |
| JDK | Temurin 17.0.21.1+2 |
| Android SDK | build-tools 35.0.0 / platforms;android-35 / platform-tools 37.0.3 |
| Gradle / AGP / Kotlin | 8.11.1 / 8.10.1 / 2.2.10 |
| `:app:assembleLiteDebug` | **SUCCESSFUL**，0 Kotlin 警告 |
| `:app:testLiteDebugUnitTest` | 7 个用例全过 |
| `:app:assembleCompatDebug -PcompatAbi=arm64-v8a` | **SUCCESSFUL** |
| `:app:assembleLiteRelease` | **SUCCESSFUL**，`lintVital` 通过 |

产物（`apk/`）：`cctv-tv-lite-debug.apk` 4.75 MB、`cctv-tv-compat-arm64-debug.apk` 91.73 MB、`cctv-tv-lite-release.apk` 3.43 MB。

**签名提醒**：三个包都用本机自动生成的 debug 密钥（`CN=Android Debug`）。盒子上若已装用你自己 key 签的包，先 `adb uninstall com.cctv.tv` 再装，或自己本地 `assembleLiteDebug` 出包。
