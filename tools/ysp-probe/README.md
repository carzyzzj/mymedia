# ysp-probe

央视频 TV 页（`yangshipin.cn/tv/home`）**结构探测器** —— 用来回答一个问题：

> CCTV-TV App 里那些写死的私有实现（`__vue__` / `tabA` / `myvideo<vid>` / `$refs.controlBar` / `jiemudanInfo[].sta`）**现在还能用吗？**

它不模拟点播、不下载视频，只做两件事：**把页面真实结构抓下来 → 跟基线比一遍**，然后给一句结论：`HEALTHY` / `DEGRADED` / `BROKEN`。

## 为什么需要它

CCTV-TV 这类"寄生网页"的 App，脆弱的不是 Kotlin 代码，而是**对站点私有实现的假设**。央视频前端一改版、App 就全废，而你在用户投诉前毫不知情。

这个工具把那套"手动开 DevTools、Console 里贴一段脚本、看输出对不对"的流程自动化了，还能挂 CI 每天跑。

## 三层检测

检测顺序刻意从**最脆**到**最稳**，因为 App 当前站在最脆的那一层。

| 层 | 检测什么 | 对应 App 代码 | 稳定性 |
|---|---|---|---|
| **L3 Vue 私有** | `__vue__` 挂载点、持有 `tabA/tabB` 的组件（实测为 `TVA`）、频道字段覆盖率、`changeTV`/`init`、`$refs.controlBar`、`qualityList`、`jiemudanInfo[].sta`、`<video id="myvideo*">` | `YangshipinBridgeScripts.kt` | 低（改版必挂） |
| **L2 全局状态** | `__NUXT__` / `__INITIAL_STATE__` 等入口、框架指纹、脚本路径、风控信号（登录墙 / 验证码） | 无（备用路线） | 中 |
| **L1 接口层** | 页面自己发出的所有 XHR/fetch（频道列表、EPG、playurl）、m3u8 捕获、MSE mime | 无（备用路线） | 高（接口一改前端先挂） |

**L1 的价值**：如果将来 L3 全废，还能不能救取决于 L1 —— 只要接口还在，就能改成"hook 请求拿数据"的方案，比解析 Vue 树稳得多。

## 快速开始

```bash
npm install
node src/index.js          # 跑一次，出人类可读报告
node src/index.js --update-baseline   # 页面正常时存一份基线
```

可用参数：

```bash
node src/index.js --url "https://www.yangshipin.cn/tv/home?pid=600001811" \
                  --timeout 30000 \
                  --json-only \
                  --update-baseline
```

浏览器查找顺序：`CHROMIUM_PATH` 环境变量 → `/usr/local/bin/chromium` → `/usr/bin/chromium` → `/usr/bin/google-chrome` → Playwright 自带。

## 输出

- `out/latest.json`：最近一次的完整结构化报告
- `out/report-<时间戳>.json`：历史留档
- `baseline.json`：基线快照（提交进仓库，diff 靠它）

退出码（给 CI 用）：

| 码 | 含义 |
|---|---|
| 0 | `HEALTHY` |
| 1 | `DEGRADED` —— 部分能力退化，还能用但要关注 |
| 3 | `BROKEN` / `BLOCKED_BY_SITE` —— App 大概率已不可用，必须处理 |

## 生成 App 可消费的参数（profile）

```bash
node src/index.js            # 每次运行都会产出 out/profile.json
```

`profile.json` 是把"这次探测到的结构"翻译成 App 可直接读的配置：容器键名、字段映射、动作方法名、画质 setter、取流能力，每项带 `confidence` 和 `source`。

```json
{
  "component": { "name": "TVA" },
  "channels": { "groups": [{"key":"tabA","count":40},{"key":"tabB","count":24}],
                "fields": { "pid":"pid","name":"channelName","streamId":"streamId" } },
  "actions": { "changeChannel": {"method":"changeTV","confidence":1.0} },
  "player": { "quality": { "setter": {"method":"setQuality","confidence":1.0} } },
  "stream": { "directM3u8": true, "signed": true },
  "confidence": { "overall": 0.98, "needsReview": [...] }
}
```

怎么接到 App 里，见 **[docs/AppProfile接入.md](docs/AppProfile接入.md)** —— 里面给了三种用法（直取 m3u8 / profile 驱动桥接 / 运行时拉取）和 Kotlin 解析示例。

同时会产出 `out/profile.js`，是一个可直接注入的 `window.__yspProfile = {...}`。

## 报告怎么读

出问题就看两处：**结论块**（哪项没过、实际值是什么）和**与基线对比**（哪一项从什么变成了什么）。

一次正常运行（2026-12）长这样：

```
结论: HEALTHY    健康分: 100/100

vmFound              true     // BFS 组件树找 tabA/tabB；路径：root#0 bfs@11
vmComponentName      "TVA"
tabACount            40       // CCTV 频道数
tabBCount            24       // 卫视频道数
channelCoreFieldsOk  true
changeTVType         "function"
qualityListCount     3
qualityListSample    [{"fn":"fhd","cname":"蓝光"},{"fn":"shd","cname":"超清"},{"fn":"hd","cname":"高清"}]
jiemudanStaDist      {"1":8,"2":1,"3":25}   // 1=已播 2=在播 3=未播
videoId              "myvideo2029797201"    // myvideo<streamId>
```

## 失败项 → 该改哪里

这是这个工具最实用的部分：**看到哪项红，就知道动哪个文件。**

| 失败项 | 说明 | 修改位置 |
|---|---|---|
| `vmFound: false` | 组件树里找不到带 `tabA/tabB` 的实例 | `YangshipinBridgeScripts.kt` 的 `findTvVm` 逻辑 —— 先看 `vmComponentName` 是不是变了（如 `TVA` → 别的），再调整探测条件 |
| `tabACount` / `tabBCount` 变 0 | 数组换了名字（如 `tabA` → `channelList`） | 同上，改读取的键名 |
| `channelCoreFieldsOk: false` | `pid` / `channelName` / `streamId` 缺了 | 看 `channelFieldCoverage` 哪个字段 ratio 掉了，改字段映射 |
| `changeTVType` 不是 function | 切台方法改名或改签名 | 找 `vm.$options.methods` 里的新名字，或退回整页 `loadUrl` 方式 |
| `initType` 不是 function | 同频道重播入口没了 | 同上；注意它对"点到当前频道没反应"很关键 |
| `controlBarFound: false` | 画质控制入口移动了 | 改 `player.myPoster.$refs.controlBar` 路径 |
| `qualityListCount: 0` | 画质列表拿不到 | 同上 |
| `qualitySetterFound: false` | `setQuality` 改名 | 看 `qualitySetterCandidates` 里的 `*quality*` 方法 |
| `qualityUrlIsM3u8: false` | `qualityList[].url` 不再是 m3u8 | 取流方式变了，"直取流"方案失效，须退回网页播放器 |
| `videoIdMatchesPattern: false` | `<video>` id 不再以 `myvideo` 开头 | 改 `myvideo + vid` 的选择逻辑 |
| `jiemudanCount: 0` | 节目单字段改名 | 改 `jiemudanInfo` / `sta` 的读取 |
| `riskSignals.loginWall: true` | 出现登录墙 | **任何适配方案都失效**，只能降级为手动网页模式 |
| `riskSignals.captcha: true` | 出现人机验证 | 同上 |

## CI：每天自动检测

`.github/workflows/probe.yml` 每天定时跑，页面结构跟基线不一致或直接判坏时，自动开 issue。

需要在仓库里加一个 `GH_TOKEN`（或直接用默认 `GITHUB_TOKEN` 并有 `issues: write` 权限）。

本地也可以手动触发一次：

```bash
gh workflow run probe.yml
```

## 设计要点

**1. 用 BFS 遍历组件树，不依赖 DOM 选择器**

最初的实现是从 `.tv` 节点顺着 `$parent` 往上找，结果 `vmFound: false` —— 但页面其实是好的。真实的数据在**根组件的子分支**上（组件名 `TVA`，BFS 第 11 个节点）。

现在改成：收集所有 `__vue__` 节点 → 回溯到各自的 `$root` → 对每棵树 BFS 找 `tabA/tabB`。这样站点改 class 名、调整 DOM 层级都不影响。

**2. 字段检测看覆盖率，不看第一个频道**

第一版只看 `tabA[0]`，报"缺 `isVip`/`isLimitedFree`"判成 DEGRADED。其实 CCTV1 是免费频道，本来就没这两个字段。改成统计全部 64 个频道的字段出现率后，`pid/channelName/tvLogo/streamId/viewRate/payType` 都是 100%，`isVip` 只出现在付费频道 —— 这才是正常形态。

**3. diff 排除易变字段**

`videoCurrentTime`、`blob:` 地址、当前频道 pid 这类每次都在变，不排除的话每天的报告全是噪音，真正的结构变化会被埋掉。

**4. 在 document-start 注入钩子**

`addInitScript` 在页面自己的 JS 之前执行，所以能接住所有 XHR/fetch 和 `src` 赋值。等页面加载完再注入就晚了。

## 已知限制

- **无头环境下视频不会真正播放**，`videoReadyState` 常为 0、`currentTime` 为 0。这是预期的 —— 本工具只验结构，不验播放。
- **频道数据不是走 XHR 拿的**：实测页面发出 20 个请求，L1 的 `channelListApis` 为空、`__INITIAL_STATE__` 也不存在，说明频道列表是随 HTML/JS 直接下发的。所以"hook 接口拿频道列表"这条路**不适用**；L1 的价值主要在 playurl 和改版信号。
- **m3u8 不在网络请求里，但在 Vue 里**：视频走 `blob:` + MSE（`avc1.640029` + `mp4a.40.2`，普通 H.264/AAC、无 Widevine），所以抓请求抓不到明文地址。但 `controlBar.qualityList[].url` **就是完整带签名的 m3u8**。这一条被探测器的 `qualityUrlIsM3u8` 盯着，一旦变 false 说明取流路径变了。
- **两个易踩的坑**：`vm.player` 不存在，真正的播放器在 `vm.$refs.player`（组件名 `livePlayer`）；用 `for...in` 扫 Vue 实例会遍历到原型链上的全局 mixin 方法（`ifLogin`、`gotoLogin` 之类），必须用 `Object.keys` + `$options.methods`。

## 目录

```
src/
├── index.js              # CLI 入口、退出码
├── probe.js              # Playwright 编排：启动、等待、采集
├── hooks.js              # document-start 钩子（XHR/fetch/media src/MSE）
├── report.js             # 评分、基线 diff、人类可读输出
└── checks/
    ├── l3-vue.js         # Vue 私有结构检测
    ├── l2-globals.js     # 全局状态 / 框架指纹 / 风控信号
    └── l1-network.js     # 接口层整理
```

## 边界

这是**只读**工具：只打开页面、读结构、记请求，不发评论、不登录、不提交任何东西。也**不绕过**任何付费或权限限制 —— 它连播放都不触发。