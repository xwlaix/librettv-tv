# 接入自己的 LibreTV 实例（动态数据源与代理）

> 适用客户端版本：`v1.2`（`versionCode 3` / `versionName 1.2`）

上游把 29 个采集源写死在 `Sources.java` 里，电视直接连采集站。当前版本在保留内置源兜底的基础上，支持接入自己部署的 LibreTV 实例：

1. **点播与直播源来自动态发布的清单**：启动时按顺序读取配置的 `tv-sources.json` 清单地址（公开接口、不需要登录；推荐配置为 `http://<局域网地址>/tv-sources-lan.json,https://<外网地址>/tv-sources.json` 两条地址，实现家内含成人源二合一、出门回落公网主清单）。
   清单支持 `ETag`（`If-None-Match` / `304 Not Modified`）与 `staleAfterMinutes` 缓存有效期内免重复全量拉取（抽屉「同步数据源」支持强制刷新）；支持消费源条目里的稳定 `key`/`id`（缺失时按源名称生成稳定标识，避免域名/镜像轮换重置开关）、`quality`（支持服务端 `landscape` + `score` 或清晰度字符串排序与角标）、`health.failStreak`（`>= 3` 自动置灰降权）以及 `mirrorOf`（抽屉默认折叠备用镜像）。
   清单里的 `instance.lan` / `instance.wan` 会自动更新本地记录的实例地址，因此网关更换地址也不用重装 App（若用户在设置中手动保存过地址，则以手动配置为准）；清单中的 `liveSources` 也会一并同步至电视直播频道，并与用户自定义的 M3U/TXT 直播源合并去重。
   清单读不到时退回实例自身的 `/api/status`（`DEFAULT_SOURCES` + `DEFAULT_SUBSCRIPTIONS`），再不行用本地缓存的源列表，最后兜底内置 29 个源。
2. **聚合搜索、详情补全、豆瓣、直播解析与通用代理经实例优先**：开启「采集请求经实例代理」（默认开）且已登录时：
   - 聚合搜片与详情页「全源重搜」优先调用单次 `POST /api/search` 完成服务端并发聚合，接口不可用时无缝退回逐源请求；
   - 详情页剧集与简介/导演/主演/封面优先调用 `GET /api/detail?id=&source=`，兼容 HTML 提取与 `videoInfo` 异步补充；
   - 豆瓣热门榜单优先调用 `GET /api/douban`，不可用时自动退回直连与 `/api/proxy`；
   - 电视直播歌单优先调用 `GET /api/live/playlist?url=`，失败或内网/TXT 源时回退直接拉取并支持 UTF-8 / GBK 自动解码；
   - 其余采集请求走 `GET /api/proxy?url=`；当代理返回非 2xx（如内网地址被 SSRF 拦截返回 `400` 等 `4xx`/`5xx`）或网络错误时自动回退电视直连（注：`/api/proxy` 当前不支持额外 `referer=` 传参，直连与播放均会自动携带源站 `Referer`）。
3. **播放以电视直连为主，失败多底座代理回退**：点播与直播均优先直连播放；遇到失败/断流时，若开启代理回退可按「当前活跃 → 局域网 → 外网」顺序轮询实例 `/api/proxy` 地址重试（并携带 `Cookie` 与 `Referer`），避免离开家后因记住局域网底座而无法代理播放。

---

## 默认配置与凭据注入（`local.properties` → `BuildConfig`）

为了不在源码中硬编码任何私有域名或明文密码，`Server.java` 中的默认值均已置空，改为**在编译期从根目录 `local.properties`（已被 `.gitignore` 忽略）读取并注入 `BuildConfig`**，进程启动时由 `AppInit.ensure()` 写入 `Server.setDefaults(...)`。

`app/build.gradle` 支持以下 4 个可选字段：

```properties
# local.properties（不会被 git 提交）
librettv.defaultUrl=https://your-instance.example.com
librettv.defaultAlt=http://192.168.x.x:8000
librettv.defaultSourcesUrls=http://192.168.x.x:8000/tv-sources-lan.json,https://your-instance.example.com/tv-sources.json
librettv.defaultPassword=
```

- `librettv.defaultUrl`：实例外网地址（对应 `BuildConfig.DEFAULT_URL`）
- `librettv.defaultAlt`：实例局域网地址，填写后会优先尝试局域网（对应 `BuildConfig.DEFAULT_ALT`）
- `librettv.defaultSourcesUrls`：源清单地址列表，英文逗号分隔，按顺序尝试；最近一次成功拉取的地址下次会自动排到最前（对应 `BuildConfig.DEFAULT_SOURCES_URLS`）
- `librettv.defaultPassword`：实例访问密码（对应 `BuildConfig.DEFAULT_PASSWORD`）

> **安全说明**：如果 `librettv.defaultPassword` **留空**，App 首次启动且需要代理访问受密码保护的实例时会自动弹出登录框；输入的密码与会话 Cookie 会优先经 `AndroidKeyStore`（AES-256-GCM）加密后保存在电视本机私有存储（`SharedPreferences`）中（老版本明文会在读取时自动兼容），设置弹窗密码框默认留空且不回显明文密码。
> 如果在编译时填入了 `librettv.defaultPassword`，它仍会被编译进 `BuildConfig`，只适合本人或家庭内网自用构建，**切勿将含默认密码的 APK 对外分发**。

---

## 界面与交互

- **全宽片库与桌面兼容**：片库海报墙占满全屏（列数随屏幕宽度自适应），状态文字位于底部；同时兼容 Android TV（`LEANBACK_LAUNCHER`）与普通手机/平板桌面（`LAUNCHER`）。
- **豆瓣热门默认首页**：启动后默认展示「热门剧集 / 热门电影 / 热门动漫 / 热门综艺」豆瓣榜单海报（每页 20 部，滚动触底自动加载更多），点海报一键全网聚合找片（返回键可退回豆瓣首页）；若豆瓣暂不可用则无缝回退合并片库。
- **跨源同名聚合与 0 秒换源**：聚合搜索按规范化片名合并同名多源卡片（显示 `N 个源`，不同 4 位年份分开）；详情页「换源 (N)」直接秒弹已预加载的全源列表，并提供「全源重搜」向其余启用源补查；进入详情页默认自动落焦「继续播放」或第 1 集。
- **电视直播（IPTV / M3U）**：抽屉「📺 电视直播」直接盘活网关下发的 `liveSources` 以及设置/扫码传入的自定义 M3U/TXT 源（支持严格 UTF-8 与 GBK 编码自动回退），支持切换直播源、按 `group-title` 分组过滤与 `★ 收藏`（行内右键或点 `★/☆` 切换）。注：清单中的 `epg` 字段仅做解析保留，当前客户端暂不支持 EPG 节目单展示。
- **iPhone 扫码助手**：抽屉「📱 手机扫码（搜片/配源）」启动局域网轻量 HTTP 服务并生成带一次性随机鉴权令牌（`?t=...`）的二维码（`LanHelperServer` 对所有页面与 `POST /api/search` / `POST /api/config` 校验令牌），同 Wi-Fi 下 iPhone 相机扫码即开网页，可远程推送搜片关键词与实例/直播源配置（密码框始终留空、不回显明文），免去遥控器输入。
- **右侧滑出抽屉**：右上角「采集源 X/Y」按钮、遥控器 `MENU` 键、以及网格最右列或末尾条目按「右键」均可呼出右侧抽屉；抽屉内含「豆瓣热门」「电视直播」「继续观看」「影视分类」「手机扫码（搜片/配源）」「同步数据源」「实例设置」「全部采集站（合并）」「全部启用 / 全部关闭」以及各源单独开关。在抽屉任意行按「左键」可关闭抽屉并回到主视图。
- **自动分页**：浏览豆瓣榜单、单源片库或分类片单时，滚动到底部两行以内自动加载下一页，单源/分类顶栏亦保留「更多」按钮。
- **详情页**：
  - 搜索/目录条目缺少播放链接时，自动调用 `detail` 接口补拉完整剧集与简介；
  - 优先秒弹已聚合的同名镜像源，也支持「全源重搜」并发查询全部启用源；
  - 从播放器返回详情页时，自动刷新「继续播放」按钮及当前在看集数高亮。

## 播放

- **直连优先 + 失败代理回退**：播放地址默认由电视直连 CDN；开启「播放直连失败时改走实例代理」（默认开）后，点播遇到报错会自动通过 `open(..., true)` 改走 `/api/proxy?url=` 重试一次（含分享页解析），由实例改写播放列表并附带会话 Cookie。
- **直播断流自愈与切台**：
  - 直播模式隐藏 VOD 进度条，遥控器 `UP` / `DOWN` / `CHANNEL_UP` / `CHANNEL_DOWN` 直接循环上下换台，按 `MENU` 呼出「频道列表 / 重新连接当前频道」；
  - 直播流报错或意外结束时自动延迟 1.5 秒重连，最多重试 **8 次**；若开启失败代理回退且已登录，从**第 2 次重试起自动切换 NAS 代理兜底**；稳定播放 10 秒后重置重试计数。
- **始终经实例代理**（默认关）：电视完全连不上播放 CDN 时可在设置中开启。会占用 NAS 带宽，仅建议在直连确实不可用时使用。
- **自签 HTTPS 证书支持**：若实例使用自签证书，打开设置中的「信任实例证书」，不仅采集与登录请求生效，代理播放时播放器也会自动切换为内置 `TrustAllHttpDataSource` 信任该证书（仅作用于实例自身，不影响直连采集站）。
- **播放菜单与控制**：
  - 进入播放器自动启用沉浸全屏；
  - 一集播完自动无缝连播同一线路的下一集；
  - 点播模式按遥控器**菜单键（`MENU`）**呼出播放菜单：支持**选集**、**换线路**、**倍速选择（`0.75x` / `1.0x` / `1.25x` / `1.5x` / `2.0x`）**；
  - 换线路时会自动匹配对应剧集，若当前已播放超过 5 秒则尽量保持原进度继续播放；
  - 播放出错时展示「重试」与「换线路」（多线路片源可用）；通过 `Log.d("LibreTV", ...)` 输出状态便于排查。

## 服务端 / NAS 侧要求

如果网关已发布 `/tv-sources.json`，App 启动后会直接读取该清单（包含点播采集源与 `liveSources` 直播源）；同时实例本身需要配置 `PASSWORD` 环境变量，否则 `/api/proxy` 等数据接口会返回 `503`。

若不发布 `/tv-sources.json`、让 App 直接退回读取实例自身的 `/api/status`，则需要在服务端环境变量中配置默认源与订阅（LibreTV 服务端无法读取仅保存在浏览器本地的勾选列表）：

```yaml
environment:
  - PASSWORD=你的密码
  - DEFAULT_SOURCES=[{"name":"360资源","url":"https://360zy.com/api.php/provide/vod"}]
  - DEFAULT_SUBSCRIPTIONS=["https://example.com/sources.json"]
```

## 实例设置里有什么

通过右侧抽屉「实例设置」打开（由 `InstanceDialogs` 承载），包含：

- **5 个开关**：
  1. 采集请求经实例代理（电视连不上的源由 NAS 代抓）
  2. 播放直连失败时改走实例代理
  3. 播放始终经实例代理（占 NAS 带宽）
  4. 同时保留内置 29 个源
  5. 信任实例证书（实例用自签证书时打开）
- **5 个配置项**：
  1. 源清单地址（逗号分隔，按顺序尝试）
  2. 实例外网地址（代理与登录用）
  3. 实例局域网地址（填了就优先走它）
  4. 访问密码（可留空，保存后需要时会再问）
  5. 自定义 M3U 直播源（逗号或换行分隔，支持 `名称,URL`）
- **底部操作**：「保存并同步」「清除登录」（会清除 Cookie 并停用默认密码自动登录，之后需要时再弹登录框）、「取消」。

## 编译与测试

Windows PowerShell 示例：

```powershell
# gradle-wrapper.jar 由 base64 还原（仓库里只存了 .b64）
[IO.File]::WriteAllBytes('gradle\wrapper\gradle-wrapper.jar', [Convert]::FromBase64String(([IO.File]::ReadAllText('gradle\wrapper\gradle-wrapper.jar.b64') -replace '\s','')))

# 运行单元测试并构建 Debug / Release APK
cmd /c "gradlew.bat --no-daemon testDebugUnitTest assembleDebug assembleRelease"
# 产物：
#   app\build\outputs\apk\debug\app-debug.apk
#   app\build\outputs\apk\release\app-release.apk
```

macOS / Linux 下先执行 `bash tools/restore-wrapper.sh`，再执行 `bash gradlew testDebugUnitTest assembleDebug assembleRelease`。

安装到电视：`adb connect <电视IP>:5555` 后 `adb install -r app/build/outputs/apk/debug/app-debug.apk`（或安装 `app-release.apk`，Release 构建默认使用 debug 签名以便直接侧载）。

## 实例接入相关文件与职责

| 文件 | 职责与改动 |
| --- | --- |
| `app/build.gradle` | 版本 `versionCode 3` / `versionName 1.2`；从 `.gitignore` 忽略的 `local.properties` 读取 `librettv.*` 字段注入 `BuildConfig`；引入 `io.nayuki:qrcodegen:1.8.0`、启用 `testDebugUnitTest` 与 Release 混淆压缩 |
| `AppInit.java` | 进程级幂等初始化：将 `BuildConfig` 默认值注入 `Server`，加载缓存点播/直播源列表并初始化海报磁盘缓存 |
| `AppExecutors.java` | 统一管理网络（6 线程）、图片（4 线程）、磁盘（单线程）线程池与主线程调度 |
| `Server.java` | 源清单拉取（`/tv-sources.json` → `/api/status` + 订阅，含 `liveSources`）、实例登录与会话管理、`/api/proxy` 代理与直连回退、自签证书信任配置（纯 Java 无 Android 框架依赖） |
| `InstanceDialogs.java` | 从 `MainActivity` 拆出的登录弹窗与实例设置弹窗（含自定义 M3U 直播源输入） |
| `Sources.java` | 运行时动态替换点播源列表、合并/兜底内置源、`vodUrl()` 兼容域名与完整接口并清理多余 `ac=` 参数、订阅兜底解析 |
| `LiveSources.java` | 直播源合并去重、自定义地址解析与标准 M3U / 国内 TXT（`#genre#`）播放列表解析（纯 Java 无 Android 框架依赖） |
| `DoubanApi.java` | 豆瓣热门榜单（剧集/电影/动漫/综艺）分页拉取与解析，支持直连优先与实例代理兜底（纯 Java 无 Android 框架依赖） |
| `LanHelperServer.java` | 局域网轻量 HTTP/1.1 服务（默认端口 `8899`），为 iPhone 扫码提供移动端网页并接收搜片（`/api/search`）与配源（`/api/config`）请求（纯 Java） |
| `QrCodeUtil.java` | 基于 `io.nayuki:qrcodegen` 生成带 4 模块白边留白的二维码 `Bitmap` |
| `Api.java` | 所有接口走 `Server.fetch()`，携带失败原因与 HTTP 状态码；提供 `normalizeTitle()`、`encodeMirrors()`/`decodeMirrors()` 与 `detail` 补拉详情 |
| `Prefs.java` | 持久化实例设置、会话 Cookie、远程点播/直播源缓存、直播收藏与分类树缓存；新同步源默认启用（成人源除外） |
| `ImageLoader.java` | 海报加载走 `Server.fetch()`（支持自定义 `Referer`），支持内存 LRU 与 40 MB 磁盘缓存 |
| `MovieExtras.java` | 统一详情页与播放器 `Intent` 参数读写，及镜像源列表、同线路剧集与直播频道列表附带 |
| `MainActivity.java` & 6 个 Adapter | 豆瓣热门默认首页（`DoubanAdapter`）、电视直播频道列表与收藏（`LiveChannelAdapter`）、同名聚合片库（`PosterAdapter`）、右侧功能与源抽屉（`SourceAdapter`）、分类（`CategoryAdapter`）、历史（`HistoryAdapter`）、扫码助手与触底自动分页 |
| `DetailActivity.java` | 0 秒弹出预加载同名镜像源并支持「全源重搜」、自动落焦主操作按钮、缺少剧集自动补拉 `detail`、返回自动刷新已看集数高亮 |
| `PlayerActivity.java` | 沉浸全屏、点播代理重试/始终代理/同页连播/换线路保持进度/`MENU` 播放菜单；直播 `UP`/`DOWN`/`CHANNEL_UP`/`CHANNEL_DOWN` 换台、`MENU` 频道列表、最多 8 次断流自动重连（第 2 次起可切代理）及 `TrustAllHttpDataSource` 自签证书支持 |
| `AndroidManifest.xml` | 同时声明 `LAUNCHER` 与 `LEANBACK_LAUNCHER`，兼容 TV 与手机/平板 |

## 已知限制

- 经实例代理播放时，实例的 `/api/proxy` 单次上游超时受服务端配置限制（如默认 8 秒 `REQUEST_TIMEOUT`），大分片或慢源可能卡顿，也较占用 NAS 带宽与 CPU，能直连时建议保持「始终经实例代理」关闭。
- 服务端实例通常只放行公网采集站/订阅地址，在实例侧订阅里填写内网地址可能被实例拒绝（若电视在局域网内且代理返回 4xx/5xx，客户端会自动回退直连）。
- 直播清单虽解析并保留 `epg` 字段，但客户端当前**暂不支持 EPG 节目单展示**。
- 「iPhone 扫码助手」依赖手机与电视处于同一局域网 Wi-Fi 且未开启 AP/客户端隔离，若电视无局域网 IPv4 地址则无法从手机直连。
