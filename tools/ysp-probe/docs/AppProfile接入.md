# App 侧如何消费 profile.json

`out/profile.json` 是给 App 读的。它有四个字段是"现在就能用"的，剩下的是"改版时才需要看"的。

## 一、profile 长什么样（节选实测值）

```json
{
  "schemaVersion": 1,
  "component": { "name": "TVA", "detection": "bfs-from-vue-root" },
  "channels": {
    "groups": [{ "key": "tabA", "label": "CCTV", "count": 40 },
               { "key": "tabB", "label": "卫视", "count": 24 }],
    "fields": { "pid": "pid", "name": "channelName", "streamId": "streamId", "vip": "isVip" }
  },
  "actions": {
    "changeChannel": { "method": "changeTV", "confidence": 1.0 },
    "replay":        { "method": "init",     "confidence": 1.0 }
  },
  "player": {
    "videoIdPrefix": "myvideo",
    "quality": { "path": "player.myPoster.$refs.controlBar",
                 "setter": { "method": "setQuality", "confidence": 1.0 } }
  },
  "stream": {
    "directM3u8": true,
    "source": "qualityList[].url",
    "host": "hlslive-tx-cdn.ysp.cctv.cn",
    "signed": true
  },
  "confidence": { "overall": 0.98, "needsReview": ["取流地址带时效签名…"] }
}
```

## 二、三种用法，按收益排序

### 用法 A：直取 m3u8，绕开网页播放器（**推荐先做**）

`stream.directM3u8 == true` 意味着 `qualityList[].url` 里就是完整的 m3u8。这条路只依赖两件事：页面能打开、能读到 `controlBar.qualityList`。

**不再依赖**：`<video id="myvideo*">`、`setQuality` 调用、视频元素的 readyState 采样、MSE 相关的一切。

实测拿到的地址形如：

```
https://hlslive-tx-cdn.ysp.cctv.cn/A38865…/2029797203_web.m3u8?from=player&svrtime=…&pid=600001811&cdn=5510
```

注意 `svrtime` 是时效参数，**不能缓存复用**，每次切台/恢复都要重新从页面取一次。

注入脚本（只读，不控制播放器）：

```javascript
(function () {
  function findVm() {
    var roots = [];
    var nodes = document.querySelectorAll('*');
    for (var i = 0; i < nodes.length; i++) {
      var inst = nodes[i].__vue__;
      if (!inst) continue;
      var r = inst, g = 0;
      while (r.$root && r.$root !== r && g++ < 50) r = r.$root;
      if (roots.indexOf(r) === -1) roots.push(r);
    }
    for (var ri = 0; ri < roots.length; ri++) {
      var q = [roots[ri]], sc = 0;
      while (q.length && sc < 4000) {
        var v = q.shift(); sc++;
        if (!v) continue;
        if (v[PROFILE_GROUP_KEY_0] || v[PROFILE_GROUP_KEY_1]) return v;
        if (v.$children) for (var c = 0; c < v.$children.length; c++) q.push(v.$children[c]);
      }
    }
    return null;
  }

  var vm = findVm();
  if (!vm) { AndroidTvBridge.onStreamFailed('VM_NOT_FOUND'); return; }

  var player = vm.player || (vm.$refs && vm.$refs.player);
  var cb = player && player.myPoster && player.myPoster.$refs && player.myPoster.$refs.controlBar;
  if (!cb || !cb.qualityList || !cb.qualityList.length) {
    AndroidTvBridge.onStreamFailed('QUALITY_LIST_MISSING'); return;
  }

  var list = cb.qualityList.map(function (q) {
    return { fn: q.fn, label: q.name || q.cname, url: q.url };
  });
  AndroidTvBridge.onStreams(JSON.stringify({ pid: vm.tvIndex && vm.tvIndex.pid, list: list }));
})();
```

其中 `PROFILE_GROUP_KEY_0/1` 由 Kotlin 从 profile 的 `channels.groups[].key` 填进去 —— 这样容器改名后 App 不用改代码。

拿到 url 后交给 ExoPlayer/Media3 播放即可，**页面可以完全隐藏**（`visibility=GONE` 但不 destroy，因为还要靠它取下一次的地址）。

### 用法 B：profile 驱动桥接脚本（改版后不用重编）

把 `YangshipinBridgeScripts` 里写死的名字替换成 profile 里的值：

| 现在写死的 | 改成读 profile |
|---|---|
| `vm.tabA` / `vm.tabB` | `channels.groups[].key` |
| `item.pid` / `item.channelName` | `channels.fields.pid` / `.name` |
| `vm.changeTV(...)` | `actions.changeChannel.method` |
| `vm.init()` | `actions.replay.method` |
| `myvideo + vid` | `player.videoIdPrefix` |
| `controlBar.setQuality(...)` | `player.quality.setter.method` |
| `jiemudanInfo[].sta` | `epg.path` / `epg.statusKey` |

改法不是字符串替换，而是**注入前把 profile 序列化成 JS 常量**：

```kotlin
val prefix = "window.__yspProfile=" + profileJson + ";\n"
webView.evaluateJavascript(prefix + bridgeScript, null)
```

桥接脚本里所有名字改成 `var P = window.__yspProfile;` 然后 `vm[P.channels.groups[0].key]`。

### 用法 C：运行时拉取 profile（完整远端方案）

App 启动时请求 `https://<你的域名>/profile.json` → 校验 → 存本地 → 注入时用。**这是"改版不用发版"的完整形态**，但要配套：

- 签名校验（profile 会被用来决定注入逻辑，属可信输入）
- 拉取失败回落到 APK 内置的 `assets/profile.json`
- `fingerprint` 不一致时提示"适配参数可能过期"

## 三、安全提醒

- profile **只放结构描述，不放取流地址** —— m3u8 带签名且有时效，落盘既没用又是泄露。
- 如果走用法 C，profile 要被当作可执行配置对待（它决定 JS 里访问哪些属性名），必须签名。
- 不要接受 profile 里出现任意 JS 代码字段。

## 四、Kotlin 读取示例

```kotlin
import org.json.JSONObject

data class QualityOption(val fn: String, val url: String, val label: String)

data class BridgeProfile(
    val schemaVersion: Int,
    val componentName: String?,
    val groupKeys: List<String>,
    val fieldPid: String,
    val fieldName: String,
    val fieldStreamId: String,
    val changeChannelMethod: String?,
    val replayMethod: String?,
    val videoIdPrefix: String?,
    val qualitySetter: String?,
    val epgPath: String?,
    val directM3u8: Boolean,
    val generatedAt: String
) {
    companion object {
        fun parse(json: String): BridgeProfile? = try {
            val o = JSONObject(json)
            val groups = o.getJSONObject("channels").getJSONArray("groups")
            val keys = (0 until groups.length()).map { groups.getJSONObject(it).getString("key") }
            val f = o.getJSONObject("channels").getJSONObject("fields")
            val q = o.getJSONObject("player").getJSONObject("quality")
            BridgeProfile(
                schemaVersion = o.getInt("schemaVersion"),
                componentName = o.getJSONObject("component").optString("name").ifEmpty { null },
                groupKeys = keys,
                fieldPid = f.optString("pid", "pid"),
                fieldName = f.optString("name", "channelName"),
                fieldStreamId = f.optString("streamId", "streamId"),
                changeChannelMethod = o.getJSONObject("actions").optJSONObject("changeChannel")?.optString("method"),
                replayMethod = o.getJSONObject("actions").optJSONObject("replay")?.optString("method"),
                videoIdPrefix = o.getJSONObject("player").optString("videoIdPrefix").ifEmpty { null },
                qualitySetter = q.optJSONObject("setter")?.optString("method"),
                epgPath = o.optJSONObject("epg")?.optString("path"),
                directM3u8 = o.optJSONObject("stream")?.optBoolean("directM3u8") ?: false,
                generatedAt = o.optString("generatedAt")
            )
        } catch (e: Exception) {
            null
        }
    }
}
```

## 五、建议的落地顺序

1. **先做用法 A**：CI 每天跑 probe，`stream.directM3u8` 一直是 true 就说明取流路径有效。App 加一条"直取 m3u8"分支，作为网页播放器失败时的兜底。
2. 稳定后再做用法 B：把硬编码换成 profile 驱动。
3. 最后才做用法 C（远端拉取）。

理由：用法 A 的收益最大且风险最低 —— 它不要求你重构桥接逻辑，只是多了一条更可靠的取流路径。

## 六、已知边界

- profile 只能描述"结构是什么"，不能描述"怎么操作"。切台方法改名后，`actions.changeChannel.confidence` 会掉到 0.8 以下，此时必须人工确认或退回整页 `loadUrl`。
- 如果央视频把 `qualityList` 改成异步加载、或 `url` 字段改名，`stream.directM3u8` 会变 false，这时用法 A 失效，退回网页播放器。
- 登录墙/验证码一旦出现，profile 里的 `risks` 会亮红，此时任何参数都没意义。